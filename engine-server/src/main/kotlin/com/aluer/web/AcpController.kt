package com.aluer.web

import com.aluer.env.SecretRedactor
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.server.acp.AcpEngineService
import com.aluer.server.acp.AcpIntegrationService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * ACP Agent 与环境 Profile 管理接口。
 *
 * <p>WHY：M3 阶段 ACP Agent 由 Environment Profile 配置（命令、权限、环境变量、工作区），
 * 管理界面需要读取脱敏后的 Profile、启停 Agent 并向会话发送 prompt；本接口提供这些操作，
 * 所有 Profile 返回均经过 [SecretRedactor] 脱敏，禁止回显明文密钥。</p>
 */
@RestController
@RequestMapping("/api/acp")
class AcpController(
    private val acpEngineService: AcpEngineService,
    private val acpIntegrationService: AcpIntegrationService = AcpIntegrationService(acpEngineService),
) {
    private val redactor = SecretRedactor()

    /** prompt 请求体。 */
    data class PromptRequest(
        val prompt: String = "",
        val timeoutSeconds: Long = 45
    )

    /** 一键连接请求体。 */
    data class QuickConnectRequest(
        val kind: String = "",
        val permissionMode: String? = null,
        val workspaceDir: String? = null,
        val profileId: String? = null,
        val agentId: String? = null,
    )

    @GetMapping("/integrations")
    fun integrations(): Map<String, Any?> = linkedMapOf(
        "items" to acpIntegrationService.listIntegrations(),
    )

    @PostMapping("/quick-connect")
    fun quickConnect(@RequestBody request: QuickConnectRequest): ResponseEntity<Map<String, Any?>> {
        if (request.kind.isBlank()) {
            return failure(HttpStatus.BAD_REQUEST, "kind 不能为空（支持 CLAUDE_CODE / CODEX）")
        }
        return try {
            val result = acpIntegrationService.quickConnect(
                kind = request.kind,
                permissionMode = request.permissionMode,
                workspaceDir = request.workspaceDir,
                profileId = request.profileId,
                agentId = request.agentId,
            )
            ResponseEntity.ok(result)
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.BAD_REQUEST, e.message ?: "一键连接参数不合法")
        } catch (e: IllegalStateException) {
            failure(HttpStatus.BAD_GATEWAY, e.message ?: "ACP Agent 启动失败")
        } catch (e: Exception) {
            failure(HttpStatus.BAD_GATEWAY, "一键连接失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @GetMapping("/profiles")
    fun listProfiles(): Map<String, Any?> {
        val items = acpEngineService.listProfiles().map { redactor.redactProfile(it) }
        return linkedMapOf("count" to items.size, "items" to items)
    }

    @GetMapping("/profiles/{profileId}")
    fun getProfile(@PathVariable profileId: String): ResponseEntity<Map<String, Any?>> {
        val profile = acpEngineService.loadProfile(profileId)
            ?: return failure(HttpStatus.NOT_FOUND, "未找到 Environment Profile: $profileId")
        return ResponseEntity.ok(linkedMapOf("status" to "ok", "profile" to redactor.redactProfile(profile)))
    }

    @PostMapping("/profiles")
    fun saveProfile(@RequestBody profile: EnvironmentProfile): ResponseEntity<Map<String, Any?>> {
        if (profile.id.isBlank()) {
            return failure(HttpStatus.BAD_REQUEST, "Profile id 不能为空")
        }
        return try {
            val saved = acpEngineService.saveProfile(profile)
            ResponseEntity.ok(linkedMapOf("status" to "saved", "profile" to redactor.redactProfile(saved)))
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.BAD_REQUEST, e.message ?: "Profile 不合法")
        }
    }

    @DeleteMapping("/profiles/{profileId}")
    fun deleteProfile(@PathVariable profileId: String): ResponseEntity<Map<String, Any?>> {
        return try {
            if (!acpEngineService.deleteProfile(profileId)) {
                failure(HttpStatus.NOT_FOUND, "未找到 Environment Profile: $profileId")
            } else {
                ResponseEntity.ok(linkedMapOf("status" to "deleted", "id" to profileId))
            }
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.BAD_REQUEST, e.message ?: "Profile id 不合法")
        }
    }

    @GetMapping("/agents")
    fun listAgents(): Map<String, Any?> = linkedMapOf(
        "running" to acpEngineService.runningAgentCount(),
        "items" to acpEngineService.listAgents()
    )

    @GetMapping("/agents/{agentId}")
    fun getAgentStatus(@PathVariable agentId: String): ResponseEntity<Map<String, Any?>> {
        val status = acpEngineService.agentStatus(agentId)
            ?: return failure(HttpStatus.NOT_FOUND, "ACP Agent 未运行: $agentId")
        return ResponseEntity.ok(status)
    }

    @PostMapping("/profiles/{profileId}/agents/{agentId}/start")
    fun startAgent(@PathVariable profileId: String, @PathVariable agentId: String): ResponseEntity<Map<String, Any?>> {
        return try {
            val status = acpEngineService.startAgent(profileId, agentId)
            ResponseEntity.ok(linkedMapOf("status" to "started", "agent" to status))
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.BAD_REQUEST, e.message ?: "启动参数不合法")
        } catch (e: IllegalStateException) {
            failure(HttpStatus.BAD_GATEWAY, e.message ?: "启动失败")
        }
    }

    @PostMapping("/agents/{agentId}/stop")
    fun stopAgent(@PathVariable agentId: String): ResponseEntity<Map<String, Any?>> {
        if (!acpEngineService.stopAgent(agentId)) {
            return failure(HttpStatus.NOT_FOUND, "ACP Agent 未运行: $agentId")
        }
        return ResponseEntity.ok(linkedMapOf("status" to "stopped", "agentId" to agentId))
    }

    @PostMapping("/agents/{agentId}/prompt")
    fun prompt(@PathVariable agentId: String, @RequestBody request: PromptRequest): ResponseEntity<Map<String, Any?>> {
        if (request.prompt.isBlank()) {
            return failure(HttpStatus.BAD_REQUEST, "prompt 不能为空")
        }
        return try {
            val outcome = acpEngineService.runPrompt(agentId, request.prompt, request.timeoutSeconds)
            ResponseEntity.ok(
                linkedMapOf(
                    "status" to "ok",
                    "agentId" to outcome.agentId,
                    "sessionId" to outcome.sessionId,
                    "text" to outcome.text,
                    "stopReason" to outcome.stopReason,
                    "eventCount" to outcome.eventCount,
                    "toolCallCount" to outcome.toolCallCount
                )
            )
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.BAD_REQUEST, e.message ?: "请求不合法")
        } catch (e: IllegalStateException) {
            failure(HttpStatus.CONFLICT, e.message ?: "Agent 不可用")
        } catch (e: Exception) {
            failure(HttpStatus.BAD_GATEWAY, "ACP 调用失败: ${e.message}")
        }
    }

    private fun failure(status: HttpStatus, message: String): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(status).body(linkedMapOf("status" to "error", "message" to message))
}
