package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.event.world.ChunkUnloadEvent

/**
 * 世界区块事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 采集区块加载/卸载事件，供引擎分析区块加载速率、异常区块扫描（Xray/区块轰炸）等行为。
 *
 * @param client 协议 v2 Agent 客户端
 */
class WorldEventListener(
    private val client: AgentClient
) : Listener {

    /**
     * 区块加载事件：附带是否为新区块标记。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkLoad(event: ChunkLoadEvent) {
        val chunk = event.chunk
        val data = buildJsonObject {
            put("world", event.world.name)
            put("chunkX", chunk.x)
            put("chunkZ", chunk.z)
            put("isNew", event.isNewChunk)
        }
        client.sendEvent(AgentEvents.CHUNK_LOAD, data)
    }

    /**
     * 区块卸载事件。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkUnload(event: ChunkUnloadEvent) {
        val chunk = event.chunk
        val data = buildJsonObject {
            put("world", event.world.name)
            put("chunkX", chunk.x)
            put("chunkZ", chunk.z)
        }
        client.sendEvent(AgentEvents.CHUNK_UNLOAD, data)
    }
}
