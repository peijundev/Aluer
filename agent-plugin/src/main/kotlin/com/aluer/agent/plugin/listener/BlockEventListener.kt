package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.SignChangeEvent

/** 方块事件监听器（协议 v2 Bukkit 适配层），载荷由 [AgentEventPayloads] 统一构造。 */
class BlockEventListener(private val client: AgentClient) : Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockBreak(event: BlockBreakEvent) {
        client.sendEvent(AgentEvents.BLOCK_BREAK, buildBlockData(event.player.name, event.block))
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockPlace(event: BlockPlaceEvent) {
        client.sendEvent(AgentEvents.BLOCK_PLACE, buildBlockData(event.player.name, event.block))
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onSignChange(event: SignChangeEvent) {
        val playerName = event.player.name
        for (index in 0 until 4) {
            if (AgentEventPayloads.isSignLineTooLong(event.getLine(index))) {
                event.isCancelled = true
                client.sendAlert("SECURITY_SIGN_EXPLOIT", "即时拦截：玩家 $playerName 告示牌文本异常长", 0.9, playerName)
                return
            }
        }
    }

    private fun buildBlockData(playerName: String, block: Block) = AgentEventPayloads.blockChange(
        playerName = playerName,
        material = block.type.name,
        x = block.x,
        y = block.y,
        z = block.z,
        world = block.world.name,
    )

    companion object {
        const val MAX_SIGN_LINE_LENGTH: Int = AgentEventPayloads.MAX_SIGN_LINE_LENGTH
    }
}
