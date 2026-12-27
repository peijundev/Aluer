package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent

/**
 * 物品栏事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 采集点击与拖拽操作，供引擎识别物品复制、异常点击序列等作弊行为。
 * 仅在点击者为玩家时上报，避免漏斗/箱子矿车等非玩家容器操作污染数据。
 *
 * @param client 协议 v2 Agent 客户端
 */
class InventoryEventListener(
    private val client: AgentClient
) : Listener {

    /**
     * 物品栏点击事件：上报容器类型、动作、槽位与当前物品/光标物品。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        val data = buildJsonObject {
            put("playerName", player.name)
            put("inventoryType", event.inventory.type.name)
            put("action", event.action.name)
            put("slot", event.slot)
            put("currentItem", event.currentItem?.type?.name ?: "AIR")
            put("cursorItem", event.cursor?.type?.name ?: "AIR")
        }
        client.sendEvent(AgentEvents.INVENTORY_CLICK, data)
    }

    /**
     * 物品栏拖拽事件：上报涉及槽位数量。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        val data = buildJsonObject {
            put("playerName", player.name)
            put("slotsCount", event.inventorySlots.size)
        }
        client.sendEvent(AgentEvents.INVENTORY_DRAG, data)
    }
}
