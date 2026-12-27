package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.EntitySpawnEvent
import org.bukkit.event.player.PlayerFishEvent

/**
 * 实体与钓鱼事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 采集实体生成、玩家钓鱼收杆与物品拾取事件，供引擎分析刷怪异常、自动钓鱼与自动拾取等行为。
 *
 * @param client 协议 v2 Agent 客户端
 */
class EntityEventListener(
    private val client: AgentClient
) : Listener {

    /**
     * 实体生成事件：上报实体类型与所在世界。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onEntitySpawn(event: EntitySpawnEvent) {
        val data = buildJsonObject {
            put("entityType", event.entity.type.name)
            put("world", event.location.world?.name ?: "")
        }
        client.sendEvent(AgentEvents.ENTITY_SPAWN, data)
    }

    /**
     * 玩家钓鱼事件：仅在钓到鱼或实体时上报，忽略抛竿/收空竿等中间状态。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerFish(event: PlayerFishEvent) {
        if (event.state == PlayerFishEvent.State.CAUGHT_FISH ||
            event.state == PlayerFishEvent.State.CAUGHT_ENTITY
        ) {
            val data = buildJsonObject {
                put("playerName", event.player.name)
                put("state", event.state.name)
            }
            client.sendEvent(AgentEvents.PLAYER_FISH, data)
        }
    }

    /**
     * 实体拾取物品事件：仅上报玩家拾取，忽略其它生物拾取。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityPickup(event: EntityPickupItemEvent) {
        val player = event.entity as? Player ?: return
        val data = buildJsonObject {
            put("playerName", player.name)
            put("itemType", event.item.itemStack.type.name)
        }
        client.sendEvent(AgentEvents.ENTITY_PICKUP, data)
    }
}
