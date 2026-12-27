package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 战斗事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 采集玩家攻击/击杀数据并上报引擎做 KillAura / Reach / AutoClicker 模式识别；
 * 同时保留 Agent 端即时拦截：攻击距离 > 5 格直接取消，并依据相邻攻击间隔估算 CPS，
 * 超过 25 时发送 AutoClicker 告警（低置信度标记，最终决策由引擎确认）。
 *
 * @param client 协议 v2 Agent 客户端
 */
class CombatEventListener(
    private val client: AgentClient
) : Listener {

    /** 记录每个玩家上一次攻击时间戳，用于简化 CPS 估算 */
    private val lastAttackTime = ConcurrentHashMap<UUID, Long>()

    /**
     * 实体受到玩家攻击事件：计算距离、朝向角度、伤害与估算 CPS。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityDamageByEntity(event: EntityDamageByEntityEvent) {
        val attacker = event.damager as? Player ?: return
        val victim = event.entity

        val attackerLocation = attacker.location
        val victimLocation = victim.location
        val distance = attackerLocation.distance(victimLocation)
        val attackerAngle = Math.toDegrees(
            Math.atan2(
                victimLocation.z - attackerLocation.z,
                victimLocation.x - attackerLocation.x
            )
        )

        // Agent 端即时拦截：极端距离直接取消攻击，阻止 Reach 外挂生效
        if (distance > INSTANT_BLOCK_DISTANCE) {
            event.isCancelled = true
            client.sendAlert(
                "SECURITY_REACH",
                "即时拦截：玩家 ${attacker.name} 攻击距离 ${
                    String.format(Locale.ROOT, "%.2f", distance)
                } 方块",
                0.95,
                attacker.name
            )
            return
        }

        // 根据相邻攻击间隔估算 CPS（1000ms / 间隔）；首次攻击无法估算记为 0
        val now = System.currentTimeMillis()
        val previous = lastAttackTime.put(attacker.uniqueId, now)
        val estimatedCps = if (previous != null && previous > 0L) {
            val interval = now - previous
            if (interval > 0L) 1000.0 / interval else 0.0
        } else {
            0.0
        }

        val victimName = victim.name ?: victim.type.name
        val victimUuid = (victim as? Player)?.uniqueId?.toString() ?: ""
        val data = buildJsonObject {
            put("attackerName", attacker.name)
            put("attackerUUID", attacker.uniqueId.toString())
            put("victimName", victimName)
            put("victimType", victim.type.name)
            put("victimUUID", victimUuid)
            put("distance", distance)
            put("angle", attackerAngle)
            put("damage", event.damage)
            put("estimatedCPS", estimatedCps)
        }
        client.sendEvent(AgentEvents.COMBAT_ATTACK, data)

        if (estimatedCps > AUTO_CLICKER_CPS_THRESHOLD) {
            client.sendAlert(
                "SECURITY_AUTO_CLICKER",
                "Agent 检测：玩家 ${attacker.name} CPS ≈ ${
                    String.format(Locale.ROOT, "%.0f", estimatedCps)
                }",
                0.75,
                attacker.name
            )
        }
    }

    /**
     * 实体死亡事件：仅在上报有击杀者时发送 COMBAT_DEATH。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onEntityDeath(event: EntityDeathEvent) {
        val killer = event.entity.killer ?: return
        val victim: LivingEntity = event.entity
        val data = buildJsonObject {
            put("killerName", killer.name)
            put("victimName", victim.name ?: victim.type.name)
            put("victimType", victim.type.name)
        }
        client.sendEvent(AgentEvents.COMBAT_DEATH, data)
    }

    companion object {
        /** 即时拦截攻击距离阈值（方块） */
        const val INSTANT_BLOCK_DISTANCE: Double = 5.0

        /** CPS 告警阈值 */
        const val AUTO_CLICKER_CPS_THRESHOLD: Double = 25.0
    }
}
