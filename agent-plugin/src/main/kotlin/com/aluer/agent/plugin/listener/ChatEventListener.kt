package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.agent.plugin.common.ChatDecision
import com.aluer.agent.plugin.common.ChatGuard
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.AsyncPlayerChatEvent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 聊天事件监听器（协议 v2 Bukkit 适配层），即时拦截规则由 [ChatGuard] 统一实现。
 *
 * 现代 Paper 服务端会触发 [AsyncChatEvent]，旧版/Spigot 触发 [AsyncPlayerChatEvent]；
 * 同时兼容两条路径，并对短时间内同一玩家的同一消息去重，避免重复上报与误判刷屏。
 */
class ChatEventListener(private val client: AgentClient) : Listener {
    private val guard = ChatGuard()
    private val recentMessages = ConcurrentHashMap<UUID, Pair<Long, String>>()

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onAsyncPlayerChat(event: AsyncPlayerChatEvent) {
        val player = event.player
        if (!process(player, event.message)) {
            event.isCancelled = true
        }
    }

    /** @return true 表示允许继续，false 表示已拦截并取消事件。 */
    internal fun process(player: Player, message: String): Boolean {
        val now = System.currentTimeMillis()
        val previous = recentMessages.put(player.uniqueId, now to message)
        if (previous != null && previous.second == message && now - previous.first <= DEDUP_WINDOW_MS) {
            return true
        }
        val playerName = player.name
        when (guard.inspect(player.uniqueId, message)) {
            ChatDecision.IP_ADVERTISEMENT -> {
                client.sendAlert("CHAT_ADVERTISEMENT", "即时拦截：玩家 $playerName 发送疑似IP地址", 0.9, playerName)
                return false
            }
            ChatDecision.PHISHING -> {
                client.sendAlert("CHAT_PHISHING", "即时拦截：玩家 $playerName 发送外部链接", 0.85, playerName)
                return false
            }
            ChatDecision.FLOOD -> {
                client.sendAlert("CHAT_FLOOD", "即时拦截：玩家 $playerName 聊天刷屏", 0.8, playerName)
                return false
            }
            ChatDecision.ALLOW -> Unit
        }
        client.sendEvent(
            AgentEvents.PLAYER_CHAT,
            AgentEventPayloads.playerChat(playerName, player.uniqueId.toString(), message),
        )
        return true
    }

    companion object {
        const val CHAT_BURST_WINDOW_MS: Long = AgentEventPayloads.CHAT_BURST_WINDOW_MS
        const val CHAT_BURST_THRESHOLD: Int = AgentEventPayloads.CHAT_BURST_THRESHOLD
        private const val DEDUP_WINDOW_MS: Long = 150L
    }
}
