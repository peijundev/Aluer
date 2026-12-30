package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent

/** 物品栏事件监听器（协议 v2 Bukkit 适配层）。 */
class InventoryEventListener(private val client: AgentClient) : Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        client.sendEvent(
            AgentEvents.INVENTORY_CLICK,
            AgentEventPayloads.inventoryClick(
                playerName = player.name,
                inventoryType = event.inventory.type.name,
                action = event.action.name,
                slot = event.slot,
                currentItem = event.currentItem?.type?.name ?: "AIR",
                cursorItem = event.cursor?.type?.name ?: "AIR",
            ),
        )
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        client.sendEvent(
            AgentEvents.INVENTORY_DRAG,
            AgentEventPayloads.inventoryDrag(player.name, event.inventorySlots.size),
        )
    }
}
