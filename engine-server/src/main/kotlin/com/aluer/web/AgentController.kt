package com.aluer.web

import com.aluer.audit.SecurityAuditService
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommands
import com.aluer.server.AgentRegistry
import com.aluer.server.MinecraftAgentGateway
import kotlinx.serialization.json.JsonObject as KJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Agent 管理接口。
 *
 * <p>WHY：M2 统一 Agent 抽象后，管理界面需要通过 REST 查看所有 Minecraft/ACP Agent 的状态、
 * 近期事件，并向指定 Minecraft 插件 Agent 下发受控命令（命令会写审计日志并可经
 * COMMAND_RESULT 回执确认）。</p>
 */
@RestController
@RequestMapping("/api/agents")
class AgentController(
    private val registry: AgentRegistry,
    private val gateway: MinecraftAgentGateway
) {

    @field:Autowired(required = false)
    private var auditService: SecurityAuditService? = null

    /** 可远程下发的命令白名单；未在白名单内的命令一律拒绝，防止任意命令执行。 */
    private val allowedCommands: Set<String> = setOf(
        AgentCommands.BAN_IP,
        AgentCommands.BAN_PLAYER,
        AgentCommands.KICK,
        AgentCommands.CLEAR_LAG,
        AgentCommands.SET_SPAWN_RATE,
        AgentCommands.ENABLE_WHITELIST,
        AgentCommands.DISABLE_WHITELIST,
        AgentCommands.BROADCAST,
        AgentCommands.SAVE_ALL,
        AgentCommands.EXECUTE
    )

    /** 请求体：向指定 Agent 下发命令。 */
    data class AgentCommandRequest(
        val command: String = "",
        val target: String = "",
        val reason: String = "",
        val parameters: Map<String, Any?> = emptyMap()
    )

    /** 请求体：向指定 Agent 下发 CONFIG_SYNC 热配置。 */
    data class AgentConfigSyncRequest(
        val settings: Map<String, Any?> = emptyMap()
    )

    @GetMapping
    fun listAgents(): Map<String, Any?> {
        val agents = registry.listAgents()
        return linkedMapOf(
            "count" to agents.size,
            "connected" to gateway.getConnectedAgentCount(),
            "connectedIds" to gateway.connectedAgentIds(),
            "items" to agents
        )
    }

    @GetMapping("/{agentId}")
    fun getAgent(@PathVariable agentId: String): ResponseEntity<Map<String, Any?>> {
        val agent = registry.getAgent(agentId)
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).body(
                linkedMapOf("status" to "error", "message" to "未找到 Agent: $agentId")
            )
        val detail = LinkedHashMap<String, Any?>(agent)
        detail["connected"] = gateway.isAgentConnected(agentId)
        detail["events"] = registry.getAgentEvents(agentId, 50)
        return ResponseEntity.ok(detail)
    }

    @GetMapping("/{agentId}/events")
    fun getAgentEvents(
        @PathVariable agentId: String,
        @RequestParam(defaultValue = "50") limit: Int
    ): ResponseEntity<Map<String, Any?>> {
        if (registry.getAgent(agentId) == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(
                linkedMapOf("status" to "error", "message" to "未找到 Agent: $agentId")
            )
        }
        val events = registry.getAgentEvents(agentId, limit)
        return ResponseEntity.ok(linkedMapOf("agentId" to agentId, "count" to events.size, "items" to events))
    }

    @PostMapping("/{agentId}/command")
    fun sendCommand(
        @PathVariable agentId: String,
        @RequestBody request: AgentCommandRequest
    ): ResponseEntity<Map<String, Any?>> {
        val command = request.command.trim().uppercase()
        if (command.isEmpty() || command !in allowedCommands) {
            return failure(HttpStatus.BAD_REQUEST, "不支持的命令: ${request.command}")
        }
        if (request.target.length > 256 || request.reason.length > 512) {
            return failure(HttpStatus.BAD_REQUEST, "target 或 reason 超出长度限制")
        }
        if (registry.getAgent(agentId) == null) {
            return failure(HttpStatus.NOT_FOUND, "未找到 Agent: $agentId")
        }
        if (!gateway.isAgentConnected(agentId)) {
            return failure(HttpStatus.CONFLICT, "Agent 未连接: $agentId")
        }

        val payload = AgentCommandPayload(
            command = command,
            target = request.target,
            reason = request.reason,
            parameters = toJsonObject(request.parameters)
        )
        val requestId = gateway.sendCommandWithRequestId(agentId, payload)
            ?: return failure(HttpStatus.BAD_GATEWAY, "命令发送失败: $agentId")
        return ResponseEntity.ok(
            linkedMapOf(
                "status" to "sent",
                "agentId" to agentId,
                "requestId" to requestId,
                "command" to command
            )
        )
    }

    @PostMapping("/{agentId}/config-sync")
    fun sendConfigSync(
        @PathVariable agentId: String,
        @RequestBody request: AgentConfigSyncRequest
    ): ResponseEntity<Map<String, Any?>> {
        if (request.settings.isEmpty()) {
            return failure(HttpStatus.BAD_REQUEST, "settings 不能为空")
        }
        if (request.settings.size > 64 || request.settings.values.any { it.toString().length > 2048 }) {
            return failure(HttpStatus.BAD_REQUEST, "settings 超过大小限制")
        }
        if (registry.getAgent(agentId) == null) {
            return failure(HttpStatus.NOT_FOUND, "未找到 Agent: $agentId")
        }
        if (!gateway.isAgentConnected(agentId)) {
            return failure(HttpStatus.CONFLICT, "Agent 未连接: $agentId")
        }
        val settings = toJsonObject(request.settings)
        if (!gateway.sendConfigSync(agentId, settings)) {
            return failure(HttpStatus.BAD_GATEWAY, "配置同步发送失败: $agentId")
        }
        return ResponseEntity.ok(
            linkedMapOf(
                "status" to "sent",
                "agentId" to agentId,
                "settingsKeys" to settings.keys.sorted()
            )
        )
    }

    private fun toJsonObject(parameters: Map<String, Any?>): KJsonObject = buildJsonObject {
        for ((key, value) in parameters) {
            when (value) {
                null -> {}
                is Boolean -> put(key, JsonPrimitive(value))
                is Number -> put(key, JsonPrimitive(value))
                is String -> put(key, JsonPrimitive(value))
                else -> put(key, JsonPrimitive(value.toString()))
            }
        }
    }

    private fun failure(status: HttpStatus, message: String): ResponseEntity<Map<String, Any?>> {
        auditService?.logEvent("AGENT_API", "api", "COMMAND_REJECTED", message)
        return ResponseEntity.status(status).body(linkedMapOf("status" to "error", "message" to message))
    }
}
