package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.SignChangeEvent

/**
 * 方块事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 采集方块破坏/放置事件供引擎做 Nuker、Xray 等行为分析；
 * 同时对告示牌文本做长度检查（任意一行超过 128 字符即取消并告警 SignExploit）。
 *
 * @param client 协议 v2 Agent 客户端
 */
class BlockEventListener(
    private val client: AgentClient
) : Listener {

    /**
     * 方块破坏事件（已被取消的事件不上报，避免重复/无效数据）。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockBreak(event: BlockBreakEvent) {
        val block = event.block
        val data = buildBlockData(event.player.name, block)
        client.sendEvent(AgentEvents.BLOCK_BREAK, data)
    }

    /**
     * 方块放置事件。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockPlace(event: BlockPlaceEvent) {
        val block = event.block
        val data = buildBlockData(event.player.name, block)
        client.sendEvent(AgentEvents.BLOCK_PLACE, data)
    }

    /**
     * 告示牌修改事件：检查 4 行文本长度，超过 128 字符直接取消并发送高置信度告警。
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onSignChange(event: SignChangeEvent) {
        val playerName = event.player.name
        for (index in 0 until 4) {
            val line = event.getLine(index)
            if (line != null && line.length > MAX_SIGN_LINE_LENGTH) {
                event.isCancelled = true
                client.sendAlert(
                    "SECURITY_SIGN_EXPLOIT",
                    "即时拦截：玩家 $playerName 告示牌文本异常长",
                    0.9,
                    playerName
                )
                return
            }
        }
    }

    /** 统一构造破坏/放置事件字段：playerName、material、坐标与世界名。 */
    private fun buildBlockData(playerName: String, block: Block) = buildJsonObject {
        put("playerName", playerName)
        put("material", block.type.name)
        put("x", block.x)
        put("y", block.y)
        put("z", block.z)
        put("world", block.world.name)
    }

    companion object {
        /** 告示牌单行允许的最大字符数 */
        const val MAX_SIGN_LINE_LENGTH: Int = 128
    }
}
