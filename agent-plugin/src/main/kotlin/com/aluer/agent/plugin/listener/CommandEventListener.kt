package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent

/** 玩家命令预处理监听器（协议 v2 Bukkit 适配层）。 */
class CommandEventListener(private val client: AgentClient) : Listener {

    @EventHandler(priority = EventPriority.LOWEST)
    fun onPlayerCommand(event: PlayerCommandPreprocessEvent) {
        val rawMessage = event.message
        val player = event.player
        if (AgentEventPayloads.isBlockedCommand(rawMessage)) {
            event.isCancelled = true
            client.sendAlert("COMMAND_ABUSE", "即时拦截：玩家 ${player.name} 命令注入尝试", 0.95, player.name)
            return
        }
        client.sendEvent(
            AgentEvents.PLAYER_COMMAND,
            AgentEventPayloads.playerCommand(player.name, rawMessage, player.isOp),
        )
    }
}
