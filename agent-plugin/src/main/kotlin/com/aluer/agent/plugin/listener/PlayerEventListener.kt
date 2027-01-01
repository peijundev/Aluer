package com.aluer.agent.plugin.listener

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.platform.BukkitCompat
import com.aluer.protocol.agent.AgentEvents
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

/** 玩家事件监听器（协议 v2 Bukkit 适配层），载荷与阈值由 [AgentEventPayloads] 统一实现。 */
class PlayerEventListener(private val client: AgentClient) : Listener {
    private val lastLocations = ConcurrentHashMap<UUID, Location>()

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        val player = event.player
        val location = player.location
        client.sendEvent(
            AgentEvents.PLAYER_JOIN,
            AgentEventPayloads.playerJoin(
                playerName = player.name,
                uuid = player.uniqueId.toString(),
                ip = playerIp(player),
                world = player.world.name,
                x = location.x,
                y = location.y,
                z = location.z,
                isOp = player.isOp,
                ping = BukkitCompat.getPing(player),
            ),
        )
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerQuit(event: PlayerQuitEvent) {
        val player = event.player
        lastLocations.remove(player.uniqueId)
        client.sendEvent(AgentEvents.PLAYER_QUIT, AgentEventPayloads.playerQuit(player.name, player.uniqueId.toString()))
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPlayerMove(event: PlayerMoveEvent) {
        val player = event.player
        val from = event.from
        val to = event.to ?: return
        if (from.x == to.x && from.y == to.y && from.z == to.z) return
        val dx = to.x - from.x
        val dz = to.z - from.z
        val dy = to.y - from.y
        val horizontal = Math.sqrt(dx * dx + dz * dz)
        if (horizontal > AgentEventPayloads.MAX_INSTANT_SPEED &&
            player.gameMode == GameMode.SURVIVAL &&
            !player.isGliding &&
            !player.isInsideVehicle
        ) {
            event.isCancelled = true
            client.sendAlert(
                "SECURITY_SPEED",
                "即时拦截：玩家 ${player.name} 水平速度 ${String.format(Locale.ROOT, "%.3f", horizontal)} blocks/tick",
                0.95,
                player.name,
            )
            return
        }
        client.sendEvent(
            AgentEvents.PLAYER_MOVE,
            AgentEventPayloads.playerMove(
                playerName = player.name,
                uuid = player.uniqueId.toString(),
                fromX = from.x, fromY = from.y, fromZ = from.z,
                toX = to.x, toY = to.y, toZ = to.z,
                dx = dx, dy = dy, dz = dz, horizontal = horizontal,
                yaw = to.yaw, pitch = to.pitch,
                isFlying = player.isFlying,
                isGliding = player.isGliding,
                isSprinting = player.isSprinting,
                isSneaking = player.isSneaking,
                isInWater = player.isInWater,
                isOnGround = (player as LivingEntity).isOnGround,
                gameMode = player.gameMode.name,
                inVehicle = player.isInsideVehicle,
            ),
        )
        lastLocations[player.uniqueId] = to.clone()
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerTeleport(event: PlayerTeleportEvent) {
        val to = event.to ?: return
        val from = event.from
        client.sendEvent(
            AgentEvents.PLAYER_TELEPORT,
            AgentEventPayloads.playerTeleport(
                event.player.name,
                from.x, from.y, from.z, to.x, to.y, to.z, event.cause.name,
            ),
        )
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerDamage(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        if (event.cause == EntityDamageEvent.DamageCause.FALL) {
            client.sendEvent(
                AgentEvents.PLAYER_DAMAGE,
                AgentEventPayloads.playerDamage(player.name, event.cause.name, event.damage.toDouble(), player.fallDistance.toDouble()),
            )
            if (AgentEventPayloads.isNoFall(player.fallDistance.toDouble(), event.damage.toDouble())) {
                client.sendAlert(
                    "SECURITY_NOFALL",
                    "玩家 ${player.name} 坠落 ${String.format(Locale.ROOT, "%.1f", player.fallDistance)} 方块但伤害仅 ${String.format(Locale.ROOT, "%.1f", event.damage)}",
                    0.85,
                    player.name,
                )
            }
        }
    }

    companion object {
        const val MAX_INSTANT_SPEED: Double = AgentEventPayloads.MAX_INSTANT_SPEED
        const val NOFALL_DISTANCE_THRESHOLD: Double = AgentEventPayloads.NOFALL_DISTANCE_THRESHOLD
        const val NOFALL_DAMAGE_THRESHOLD: Double = AgentEventPayloads.NOFALL_DAMAGE_THRESHOLD
        internal fun playerIp(player: Player): String = player.address?.address?.hostAddress ?: "unknown"
    }
}
