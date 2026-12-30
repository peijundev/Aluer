package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.agent.plugin.common.ChatDecision
import com.aluer.agent.plugin.common.ChatGuard
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.AsyncPlayerChatEvent

/** 聊天事件监听器（协议 v2 Bukkit 适配层），即时拦截规则由 [ChatGuard] 统一实现。 */
class ChatEventListener(private val client: AgentClient) : Listener {
    private val guard = ChatGuard()

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onAsyncPlayerChat(event: AsyncPlayerChatEvent) {
        val message = event.message
        val player = event.player
        val playerName = player.name
        when (guard.inspect(player.uniqueId, message)) {
            ChatDecision.IP_ADVERTISEMENT -> {
                event.isCancelled = true
                client.sendAlert("CHAT_ADVERTISEMENT", "即时拦截：玩家 $playerName 发送疑似IP地址", 0.9, playerName)
                return
            }
            ChatDecision.PHISHING -> {
                event.isCancelled = true
                client.sendAlert("CHAT_PHISHING", "即时拦截：玩家 $playerName 发送外部链接", 0.85, playerName)
                return
            }
            ChatDecision.FLOOD -> {
                event.isCancelled = true
                client.sendAlert("CHAT_FLOOD", "即时拦截：玩家 $playerName 聊天刷屏", 0.8, playerName)
                return
            }
            ChatDecision.ALLOW -> Unit
        }
        client.sendEvent(
            AgentEvents.PLAYER_CHAT,
            AgentEventPayloads.playerChat(playerName, player.uniqueId.toString(), message),
        )
    }

    companion object {
        const val CHAT_BURST_WINDOW_MS: Long = AgentEventPayloads.CHAT_BURST_WINDOW_MS
        const val CHAT_BURST_THRESHOLD: Int = AgentEventPayloads.CHAT_BURST_THRESHOLD
    }
}
