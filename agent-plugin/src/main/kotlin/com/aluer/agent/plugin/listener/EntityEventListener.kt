package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.EntitySpawnEvent
import org.bukkit.event.player.PlayerFishEvent

/** 实体与钓鱼事件监听器（协议 v2 Bukkit 适配层）。 */
class EntityEventListener(private val client: AgentClient) : Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    fun onEntitySpawn(event: EntitySpawnEvent) {
        client.sendEvent(
            AgentEvents.ENTITY_SPAWN,
            AgentEventPayloads.entitySpawn(event.entity.type.name, event.location.world?.name ?: ""),
        )
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerFish(event: PlayerFishEvent) {
        if (event.state == PlayerFishEvent.State.CAUGHT_FISH || event.state == PlayerFishEvent.State.CAUGHT_ENTITY) {
            client.sendEvent(
                AgentEvents.PLAYER_FISH,
                AgentEventPayloads.playerFish(event.player.name, event.state.name),
            )
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityPickup(event: EntityPickupItemEvent) {
        val player = event.entity as? Player ?: return
        client.sendEvent(
            AgentEvents.ENTITY_PICKUP,
            AgentEventPayloads.entityPickup(player.name, event.item.itemStack.type.name),
        )
    }
}
