package com.aluer.server.setup

import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommands
import com.aluer.server.AgentRegistry
import com.aluer.server.MinecraftAgentGateway
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption

/**
 * 与桌面端 Agents 页面等价的 Spring Shell 命令：列表/详情/事件/下发受控命令。
 */
@ShellComponent
class AgentShellCommands(
    private val registry: AgentRegistry,
    private val gateway: MinecraftAgentGateway,
    private val objectMapper: ObjectMapper,
) {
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
        AgentCommands.EXECUTE,
    )

    @ShellMethod(key = ["agent list"], value = "列出全部 Minecraft 插件 Agent 与 ACP Agent 状态")
    fun list(): String = runCatching {
        val agents = registry.listAgents()
        val payload = linkedMapOf(
            "count" to agents.size,
            "connected" to gateway.getConnectedAgentCount(),
            "connectedIds" to gateway.connectedAgentIds(),
            "items" to agents,
        )
        pretty(payload)
    }.getOrElse { "列出 Agent 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["agent show"], value = "查看指定 Agent 详情（含在线状态与近期事件）")
    fun show(@ShellOption(help = "Agent ID") agentId: String): String = runCatching {
        val agent = registry.getAgent(agentId)
            ?: return@runCatching "未找到 Agent: $agentId"
        val detail = LinkedHashMap<String, Any?>(agent)
        detail["connected"] = gateway.isAgentConnected(agentId)
        detail["events"] = registry.getAgentEvents(agentId, 50)
        pretty(detail)
    }.getOrElse { "读取 Agent 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["agent events"], value = "查看指定 Agent 的近期事件")
    fun events(
        @ShellOption(help = "Agent ID") agentId: String,
        @ShellOption(defaultValue = "50", help = "返回条数") limit: Int = 50,
    ): String = runCatching {
        if (registry.getAgent(agentId) == null) return@runCatching "未找到 Agent: $agentId"
        pretty(linkedMapOf("agentId" to agentId, "items" to registry.getAgentEvents(agentId, limit.coerceIn(1, 200))))
    }.getOrElse { "读取 Agent 事件失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["agent command"], value = "向 Minecraft 插件 Agent 下发受控命令")
    fun command(
        @ShellOption(help = "Agent ID") agentId: String,
        @ShellOption(help = "命令：BAN_IP/BAN_PLAYER/KICK/CLEAR_LAG/SET_SPAWN_RATE/ENABLE_WHITELIST/DISABLE_WHITELIST/BROADCAST/SAVE_ALL/EXECUTE") command: String,
        @ShellOption(defaultValue = "", help = "目标（玩家/IP 等）") target: String = "",
        @ShellOption(defaultValue = "", help = "原因") reason: String = "",
        @ShellOption(defaultValue = "", help = "扩展参数 JSON 对象（可选）") paramsJson: String = "",
    ): String = runCatching {
        val normalized = command.trim().uppercase()
        if (normalized.isEmpty() || normalized !in allowedCommands) {
            return@runCatching "不支持的命令: $command（允许: ${allowedCommands.sorted().joinToString(", ")}）"
        }
        if (target.length > 256 || reason.length > 512) return@runCatching "target 或 reason 超出长度限制"
        if (registry.getAgent(agentId) == null) return@runCatching "未找到 Agent: $agentId"
        if (!gateway.isAgentConnected(agentId)) return@runCatching "Agent 未连接: $agentId"
        val params = if (paramsJson.isBlank()) {
            JsonObject(emptyMap())
        } else {
            val parsed = runCatching { Json.parseToJsonElement(paramsJson) }.getOrElse {
                return@runCatching "paramsJson 不是合法 JSON: ${it.message}"
            }
            parsed as? JsonObject ?: return@runCatching "paramsJson 必须为 JSON 对象"
        }
        val requestId = gateway.sendCommandWithRequestId(
            agentId,
            AgentCommandPayload(command = normalized, target = target, reason = reason, parameters = params),
        ) ?: return@runCatching "命令发送失败: $agentId"
        pretty(linkedMapOf("status" to "sent", "agentId" to agentId, "requestId" to requestId, "command" to normalized))
    }.getOrElse { "下发命令失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["agent config-sync"], value = "向已连接 Agent 下发 CONFIG_SYNC 热配置 JSON")
    fun configSync(
        @ShellOption(help = "Agent ID") agentId: String,
        @ShellOption(help = "配置 JSON 对象，例如 {\"log-outbound\":false,\"heartbeat-seconds\":15}") settingsJson: String,
    ): String = runCatching {
        if (registry.getAgent(agentId) == null) return@runCatching "未找到 Agent: $agentId"
        if (!gateway.isAgentConnected(agentId)) return@runCatching "Agent 未连接: $agentId"
        val parsed = runCatching { Json.parseToJsonElement(settingsJson) }.getOrElse {
            return@runCatching "settingsJson 不是合法 JSON: ${it.message}"
        }
        val settings = parsed as? JsonObject ?: return@runCatching "settingsJson 必须为 JSON 对象"
        if (settings.isEmpty()) return@runCatching "settingsJson 不能为空对象"
        if (settings.size > 64 || settings.values.any { it.toString().length > 2048 }) {
            return@runCatching "settingsJson 超过大小限制"
        }
        if (!gateway.sendConfigSync(agentId, settings)) return@runCatching "配置同步发送失败: $agentId"
        pretty(linkedMapOf("status" to "sent", "agentId" to agentId, "settingsKeys" to settings.keys.sorted()))
    }.getOrElse { "发送配置同步失败：${it.message ?: it.javaClass.simpleName}" }

    private fun pretty(value: Any?): String = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value)
}
