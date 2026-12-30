package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.protocol.agent.AgentEvents
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import java.util.Locale

/** 战斗事件监听器（协议 v2 Bukkit 适配层），阈值与载荷由 [AgentEventPayloads] 统一实现。 */
class CombatEventListener(private val client: AgentClient) : Listener {
    private val attackTracker = AgentEventPayloads.AttackTracker()

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityDamageByEntity(event: EntityDamageByEntityEvent) {
        val attacker = event.damager as? Player ?: return
        val victim = event.entity
        val attackerLocation = attacker.location
        val victimLocation = victim.location
        val distance = attackerLocation.distance(victimLocation)
        val attackerAngle = Math.toDegrees(
            Math.atan2(victimLocation.z - attackerLocation.z, victimLocation.x - attackerLocation.x),
        )
        if (AgentEventPayloads.isReach(distance)) {
            event.isCancelled = true
            client.sendAlert(
                "SECURITY_REACH",
                "即时拦截：玩家 ${attacker.name} 攻击距离 ${String.format(Locale.ROOT, "%.2f", distance)} 方块",
                0.95,
                attacker.name,
            )
            return
        }
        val estimatedCps = attackTracker.record(attacker.uniqueId)
        val victimName = victim.name ?: victim.type.name
        val victimUuid = (victim as? Player)?.uniqueId?.toString() ?: ""
        client.sendEvent(
            AgentEvents.COMBAT_ATTACK,
            AgentEventPayloads.combatAttack(
                attackerName = attacker.name,
                attackerUUID = attacker.uniqueId.toString(),
                victimName = victimName,
                victimType = victim.type.name,
                victimUUID = victimUuid,
                distance = distance,
                angle = attackerAngle,
                damage = event.damage,
                estimatedCPS = estimatedCps,
            ),
        )
        if (AgentEventPayloads.isAutoClicker(estimatedCps)) {
            client.sendAlert(
                "SECURITY_AUTO_CLICKER",
                "Agent 检测：玩家 ${attacker.name} CPS ≈ ${String.format(Locale.ROOT, "%.0f", estimatedCps)}",
                0.75,
                attacker.name,
            )
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onEntityDeath(event: EntityDeathEvent) {
        val killer = event.entity.killer ?: return
        val victim: LivingEntity = event.entity
        client.sendEvent(
            AgentEvents.COMBAT_DEATH,
            AgentEventPayloads.combatDeath(killer.name, victim.name ?: victim.type.name, victim.type.name),
        )
    }

    companion object {
        const val INSTANT_BLOCK_DISTANCE: Double = AgentEventPayloads.INSTANT_BLOCK_DISTANCE
        const val AUTO_CLICKER_CPS_THRESHOLD: Double = AgentEventPayloads.AUTO_CLICKER_CPS_THRESHOLD
    }
}
