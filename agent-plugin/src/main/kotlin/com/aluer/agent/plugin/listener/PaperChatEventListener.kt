package com.aluer.agent.plugin.listener

import io.papermc.paper.event.player.AsyncChatEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener

/**
 * 现代 Paper `AsyncChatEvent` 适配；仅在服务端存在该事件类时注册，
 * 旧 Spigot 仍由 [ChatEventListener] 的 AsyncPlayerChatEvent 路径处理。
 */
class PaperChatEventListener(
    private val delegate: ChatEventListener,
) : Listener {
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onAsyncChat(event: AsyncChatEvent) {
        val message = PlainTextComponentSerializer.plainText().serialize(event.message())
        if (!delegate.process(event.player, message)) {
            event.isCancelled = true
        }
    }
}
