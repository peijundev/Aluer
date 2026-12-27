package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.platform.BukkitCompat
import com.aluer.protocol.agent.AgentEvents
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerTeleportEvent
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 玩家事件监听器（协议 v2 Bukkit 适配层）。
 *
 * 采集登录/退出/移动/传送/摔伤事件并推送至引擎；对极端水平速度与 NoFall 做 Agent 端即时拦截。
 * 深度模式识别（Fly/Speed/NoFall 轨迹分析）仍由引擎侧完成，插件端只负责低延迟阻断明显异常，
 * 以及把原始字段完整上报，保持与旧版 PlayerEventListener 的字段语义一致。
 *
 * @param client 协议 v2 Agent 客户端
 */
class PlayerEventListener(
    private val client: AgentClient
) : Listener {

    /** 玩家上次位置记录，供后续扩展或排查使用；退出时清理避免内存泄漏 */
    private val lastLocations = ConcurrentHashMap<UUID, Location>()

    /**
     * 登录事件：上报玩家名、UUID、IP、位置、OP 状态与延迟。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        val player = event.player
        val location = player.location
        val data = buildJsonObject {
            put("playerName", player.name)
            put("uuid", player.uniqueId.toString())
            put("ip", playerIp(player))
            put("world", player.world.name)
            put("x", location.x)
            put("y", location.y)
            put("z", location.z)
            put("isOp", player.isOp)
            put("ping", BukkitCompat.getPing(player))
        }
        client.sendEvent(AgentEvents.PLAYER_JOIN, data)
    }

    /**
     * 退出事件：清理位置缓存并上报玩家名与 UUID。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerQuit(event: PlayerQuitEvent) {
        val player = event.player
        lastLocations.remove(player.uniqueId)
        val data = buildJsonObject {
            put("playerName", player.name)
            put("uuid", player.uniqueId.toString())
        }
        client.sendEvent(AgentEvents.PLAYER_QUIT, data)
    }

    /**
     * 移动事件：采集完整位移与姿态字段，并对超过阈值的水平移动做即时拦截。
     *
     * 忽略仅视角变化（xyz 未变）的事件，避免高频无意义上报把队列打满。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerMove(event: PlayerMoveEvent) {
        val player = event.player
        val from = event.from
        val to = event.to ?: return
        if (from.x == to.x && from.y == to.y && from.z == to.z) {
            return
        }

        val dx = to.x - from.x
        val dz = to.z - from.z
        val dy = to.y - from.y
        val horizontal = Math.sqrt(dx * dx + dz * dz)

        // Agent 端即时拦截：生存模式非滑翔非载具状态下水平位移超过 1.2 格/刻，明显超出正常移动上限
        if (horizontal > MAX_INSTANT_SPEED &&
            player.gameMode == GameMode.SURVIVAL &&
            !player.isGliding &&
            !player.isInsideVehicle
        ) {
            event.isCancelled = true
            client.sendAlert(
                "SECURITY_SPEED",
                "即时拦截：玩家 ${player.name} 水平速度 ${
                    String.format(Locale.ROOT, "%.3f", horizontal)
                } blocks/tick",
                0.95,
                player.name
            )
            return
        }

        val data = buildJsonObject {
            put("playerName", player.name)
            put("uuid", player.uniqueId.toString())
            put("fromX", from.x)
            put("fromY", from.y)
            put("fromZ", from.z)
            put("toX", to.x)
            put("toY", to.y)
            put("toZ", to.z)
            put("dx", dx)
            put("dy", dy)
            put("dz", dz)
            put("horizontal", horizontal)
            put("yaw", to.yaw)
            put("pitch", to.pitch)
            put("isFlying", player.isFlying)
            put("isGliding", player.isGliding)
            put("isSprinting", player.isSprinting)
            put("isSneaking", player.isSneaking)
            put("isInWater", player.isInWater)
            // 旧版通过 LivingEntity#isOnGround 获取落地状态，这里保持同一来源以兼容各服务端版本
            put("isOnGround", (player as LivingEntity).isOnGround)
            put("gameMode", player.gameMode.name)
            put("inVehicle", player.isInsideVehicle)
        }
        client.sendEvent(AgentEvents.PLAYER_MOVE, data)
        lastLocations[player.uniqueId] = to.clone()
    }

    /**
     * 传送事件：上报起止坐标与传送原因，供引擎区分正常传送与异常位移。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerTeleport(event: PlayerTeleportEvent) {
        val to = event.to ?: return
        val from = event.from
        val data = buildJsonObject {
            put("playerName", event.player.name)
            put("fromX", from.x)
            put("fromY", from.y)
            put("fromZ", from.z)
            put("toX", to.x)
            put("toY", to.y)
            put("toZ", to.z)
            put("cause", event.cause.name)
        }
        client.sendEvent(AgentEvents.PLAYER_TELEPORT, data)
    }

    /**
     * 伤害事件：只关注坠落伤害（FALL）。
     *
     * 当坠落距离大于 4 格但伤害小于 1 点时，高度怀疑 NoFall 作弊，立即发送高置信度告警；
     * 同时无论是否告警都上报 PLAYER_DAMAGE 供引擎做长期模式分析。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerDamage(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        val data = buildJsonObject {
            put("playerName", player.name)
            put("cause", event.cause.name)
            put("damage", event.damage)
            put("fallDistance", player.fallDistance)
        }
        if (event.cause == EntityDamageEvent.DamageCause.FALL) {
            client.sendEvent(AgentEvents.PLAYER_DAMAGE, data)
            if (player.fallDistance > NOFALL_DISTANCE_THRESHOLD &&
                event.damage < NOFALL_DAMAGE_THRESHOLD
            ) {
                client.sendAlert(
                    "SECURITY_NOFALL",
                    "玩家 ${player.name} 坠落 ${
                        String.format(Locale.ROOT, "%.1f", player.fallDistance)
                    } 方块但伤害仅 ${String.format(Locale.ROOT, "%.1f", event.damage)}",
                    0.85,
                    player.name
                )
            }
        }
    }

    companion object {
        /** 单刻水平位移即时拦截阈值（blocks/tick） */
        const val MAX_INSTANT_SPEED: Double = 1.2

        /** NoFall 判定：坠落距离阈值（格） */
        const val NOFALL_DISTANCE_THRESHOLD: Double = 4.0

        /** NoFall 判定：伤害阈值（点） */
        const val NOFALL_DAMAGE_THRESHOLD: Double = 1.0

        /** 获取玩家 IP 字符串；地址缺失时返回 "unknown"，与旧版行为一致 */
        internal fun playerIp(player: Player): String {
            return player.address?.address?.hostAddress ?: "unknown"
        }
    }
}
