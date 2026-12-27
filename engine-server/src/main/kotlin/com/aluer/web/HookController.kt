package com.aluer.web

import com.aluer.hooks.HookDefinition
import com.aluer.hooks.HookMode
import com.aluer.hooks.HookPoint
import com.aluer.hooks.HookPolicy
import com.aluer.server.hooks.HookService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * ACP Hooks 管理接口。
 *
 * <p>WHY：原内置模型调用场景已迁移为可配置 Hook；管理界面通过本接口维护 Hook 定义、
 * 绑定 ACP Agent、执行测试触发并查看运行历史，替代原先静态的 内置大模型 配置。</p>
 */
@RestController
@RequestMapping("/api/hooks")
class HookController(
    private val hookService: HookService
) {

    /** Hook 策略请求体；字段默认值与 [HookPolicy] 保持一致。 */
    data class HookPolicyRequest(
        val mode: String = "SUGGEST_ONLY",
        val minConfidenceForAutoApply: Double = 0.88,
        val minSeverityForAutoApply: String = "high",
        val timeoutSeconds: Long = 45,
        val cooldownSeconds: Long = 30,
        val maxConcurrentRuns: Int = 2
    )

    /** Hook 定义请求体。 */
    data class HookUpsertRequest(
        val id: String = "",
        val name: String = "",
        val point: String = "",
        val enabled: Boolean = true,
        val agentId: String = "",
        val promptTemplate: String = "",
        val description: String = "",
        val policy: HookPolicyRequest = HookPolicyRequest()
    )

    @GetMapping
    fun listHooks(): Map<String, Any?> = linkedMapOf(
        "points" to HookPoint.entries.map { linkedMapOf("id" to it.id, "title" to it.title) },
        "modes" to HookMode.entries.map { it.name },
        "status" to hookService.statusSummary(),
        "items" to hookService.listDefinitions()
    )

    @GetMapping("/history")
    fun history(@RequestParam(defaultValue = "50") limit: Int): Map<String, Any?> {
        val items = hookService.recentRuns(limit).map { record ->
            linkedMapOf(
                "id" to record.id,
                "hookId" to record.hookId,
                "point" to record.point.id,
                "agentId" to record.agentId,
                "sessionId" to record.sessionId,
                "success" to record.success,
                "rawResponse" to record.rawResponse,
                "error" to record.error,
                "skippedReason" to record.skippedReason,
                "startedAt" to record.startedAt,
                "durationMs" to record.durationMs,
                "stopReason" to record.stopReason
            )
        }
        return linkedMapOf("count" to items.size, "items" to items)
    }

    @GetMapping("/{id}")
    fun getHook(@PathVariable id: String): ResponseEntity<Map<String, Any?>> {
        val definition = hookService.getDefinition(id)
            ?: return failure(HttpStatus.NOT_FOUND, "未找到 Hook: $id")
        return ResponseEntity.ok(linkedMapOf("status" to "ok", "hook" to definition))
    }

    @PostMapping
    fun createHook(@RequestBody request: HookUpsertRequest): ResponseEntity<Map<String, Any?>> {
        return saveHook(request.id.ifBlank { "hook-${UUID.randomUUID().toString().take(8)}" }, request)
    }

    @PutMapping("/{id}")
    fun updateHook(@PathVariable id: String, @RequestBody request: HookUpsertRequest): ResponseEntity<Map<String, Any?>> {
        return saveHook(id, request)
    }

    @DeleteMapping("/{id}")
    fun deleteHook(@PathVariable id: String): ResponseEntity<Map<String, Any?>> {
        if (!hookService.deleteDefinition(id)) {
            return failure(HttpStatus.NOT_FOUND, "未找到 Hook: $id")
        }
        return ResponseEntity.ok(linkedMapOf("status" to "deleted", "id" to id))
    }

    @PostMapping("/{id}/test")
    fun testHook(@PathVariable id: String): ResponseEntity<Map<String, Any?>> {
        return try {
            val record = hookService.testHook(id)
            ResponseEntity.ok(
                linkedMapOf(
                    "status" to if (record.success) "ok" else "failed",
                    "runId" to record.id,
                    "hookId" to record.hookId,
                    "success" to record.success,
                    "rawResponse" to record.rawResponse,
                    "error" to record.error,
                    "skippedReason" to record.skippedReason,
                    "durationMs" to record.durationMs
                )
            )
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.NOT_FOUND, e.message ?: "未找到 Hook")
        }
    }

    private fun saveHook(id: String, request: HookUpsertRequest): ResponseEntity<Map<String, Any?>> {
        val point = HookPoint.fromId(request.point.trim())
            ?: return failure(HttpStatus.BAD_REQUEST, "未知 Hook 触发点: ${request.point}")
        val mode = HookMode.entries.firstOrNull { it.name.equals(request.policy.mode.trim(), ignoreCase = true) }
            ?: return failure(HttpStatus.BAD_REQUEST, "未知策略模式: ${request.policy.mode}")
        val policy = HookPolicy(
            mode = mode,
            minConfidenceForAutoApply = request.policy.minConfidenceForAutoApply,
            minSeverityForAutoApply = request.policy.minSeverityForAutoApply,
            timeoutSeconds = request.policy.timeoutSeconds,
            cooldownSeconds = request.policy.cooldownSeconds,
            maxConcurrentRuns = request.policy.maxConcurrentRuns
        )
        val definition = HookDefinition(
            id = id,
            name = request.name.ifBlank { point.title },
            point = point,
            enabled = request.enabled,
            agentId = request.agentId.trim(),
            promptTemplate = request.promptTemplate,
            policy = policy,
            description = request.description
        )
        return try {
            val saved = hookService.saveDefinition(definition)
            ResponseEntity.ok(linkedMapOf("status" to "saved", "hook" to saved))
        } catch (e: IllegalArgumentException) {
            failure(HttpStatus.BAD_REQUEST, e.message ?: "Hook 定义不合法")
        }
    }

    private fun failure(status: HttpStatus, message: String): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(status).body(linkedMapOf("status" to "error", "message" to message))
}
