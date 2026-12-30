package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.event.world.ChunkUnloadEvent

/** 世界区块事件监听器（协议 v2 Bukkit 适配层）。 */
class WorldEventListener(private val client: AgentClient) : Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkLoad(event: ChunkLoadEvent) {
        client.sendEvent(
            AgentEvents.CHUNK_LOAD,
            AgentEventPayloads.chunkLoad(event.world.name, event.chunk.x, event.chunk.z, event.isNewChunk),
        )
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkUnload(event: ChunkUnloadEvent) {
        client.sendEvent(
            AgentEvents.CHUNK_UNLOAD,
            AgentEventPayloads.chunkUnload(event.world.name, event.chunk.x, event.chunk.z),
        )
    }
}
