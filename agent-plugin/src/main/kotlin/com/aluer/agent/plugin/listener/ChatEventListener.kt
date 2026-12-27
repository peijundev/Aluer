package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.AsyncPlayerChatEvent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * 聊天事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 按优先级依次执行 Agent 端即时拦截：IP 广告 → 外部链接钓鱼 → 2 秒内刷屏；
 * 命中即取消聊天事件并发送对应告警，不向引擎上报该条消息。未命中的正常聊天以
 * PLAYER_CHAT 事件上报，附带玩家名、UUID 与原始消息。
 * 使用 LOWEST 优先级确保在其它插件格式化或取消聊天之前完成拦截判断。
 *
 * @param client 协议 v2 Agent 客户端
 */
class ChatEventListener(
    private val client: AgentClient
) : Listener {

    /** 每个玩家最近一次通过拦截的聊天时间（毫秒） */
    private val lastChatTime = ConcurrentHashMap<UUID, Long>()

    /** 每个玩家在刷屏统计窗口内的消息计数 */
    private val chatBurstCount = ConcurrentHashMap<UUID, Int>()

    /**
     * 异步玩家聊天事件。
     *
     * 注意该事件在异步线程触发，因此所有状态都使用 ConcurrentHashMap 保存。
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onAsyncPlayerChat(event: AsyncPlayerChatEvent) {
        val message = event.message
        val player = event.player
        val playerName = player.name
        val uuid = player.uniqueId

        // 1) 拦截疑似 IP 地址（含端口）广告
        if (IP_PATTERN.matcher(message).find()) {
            event.isCancelled = true
            client.sendAlert(
                "CHAT_ADVERTISEMENT",
                "即时拦截：玩家 $playerName 发送疑似IP地址",
                0.9,
                playerName
            )
            return
        }

        // 2) 拦截外部链接（http/https/bit.ly/discord.gg）
        if (URL_PATTERN.matcher(message).find()) {
            event.isCancelled = true
            client.sendAlert(
                "CHAT_PHISHING",
                "即时拦截：玩家 $playerName 发送外部链接",
                0.85,
                playerName
            )
            return
        }

        // 3) 刷屏检测：2 秒窗口内第 4 条消息触发拦截
        val now = System.currentTimeMillis()
        val last = lastChatTime[uuid]
        if (last != null && (now - last) < CHAT_BURST_WINDOW_MS) {
            val count = chatBurstCount.merge(uuid, 1) { old, value -> old + value } ?: 1
            if (count >= CHAT_BURST_THRESHOLD) {
                event.isCancelled = true
                client.sendAlert(
                    "CHAT_FLOOD",
                    "即时拦截：玩家 $playerName 聊天刷屏",
                    0.8,
                    playerName
                )
                return
            }
        } else {
            // 超出窗口重新计数，当前消息作为新窗口的第 1 条
            chatBurstCount[uuid] = 1
        }
        lastChatTime[uuid] = now

        val data = buildJsonObject {
            put("playerName", playerName)
            put("uuid", uuid.toString())
            put("message", message)
        }
        client.sendEvent(AgentEvents.PLAYER_CHAT, data)
    }

    companion object {
        /** IPv4 地址（可选端口）匹配模式 */
        private val IP_PATTERN: Pattern = Pattern.compile(
            "(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})(:\\d{1,5})?"
        )

        /** 外部链接匹配模式（忽略大小写） */
        private val URL_PATTERN: Pattern = Pattern.compile(
            "https?://[^\\s]+|bit\\.ly/[^\\s]+|discord\\.gg/[^\\s]+",
            Pattern.CASE_INSENSITIVE
        )

        /** 刷屏统计时间窗口（毫秒） */
        const val CHAT_BURST_WINDOW_MS: Long = 2000L

        /** 窗口内触发刷屏拦截的消息条数阈值 */
        const val CHAT_BURST_THRESHOLD: Int = 4
    }
}
