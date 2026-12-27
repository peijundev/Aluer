package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent

/**
 * 玩家命令事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 对包含 Shell 注入特征片段的命令立即取消并发送 COMMAND_ABUSE 告警（高置信度），
 * 其余命令原样以 PLAYER_COMMAND 上报引擎做行为分析。
 * 使用 LOWEST 优先级，确保在命令真正执行前完成拦截。
 *
 * @param client 协议 v2 Agent 客户端
 */
class CommandEventListener(
    private val client: AgentClient
) : Listener {

    /**
     * 玩家命令预处理事件。
     */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onPlayerCommand(event: PlayerCommandPreprocessEvent) {
        val rawMessage = event.message
        val player = event.player
        val lowered = rawMessage.lowercase().trim()

        // 旧版 BLOCKED_PATTERNS 语义：覆盖 Shell 变量展开、命令替换、链式删除与代码执行特征
        for (pattern in BLOCKED_PATTERNS) {
            if (lowered.contains(pattern)) {
                event.isCancelled = true
                client.sendAlert(
                    "COMMAND_ABUSE",
                    "即时拦截：玩家 ${player.name} 命令注入尝试",
                    0.95,
                    player.name
                )
                return
            }
        }

        val data = buildJsonObject {
            put("playerName", player.name)
            put("command", rawMessage)
            put("isOp", player.isOp)
        }
        client.sendEvent(AgentEvents.PLAYER_COMMAND, data)
    }

    companion object {
        /** 与旧版 CommandEventListener 保持一致的注入特征片段列表 */
        private val BLOCKED_PATTERNS: List<String> = listOf(
            "\${",
            "`",
            "&& rm ",
            "|| rm ",
            "; rm ",
            "\$((",
            "eval ",
            "exec("
        )
    }
}
