package com.aluer.agent.plugin.common

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * 平台无关的事件字段构造与即时拦截规则。
 *
 * Bukkit/Fabric/Forge/NeoForge 适配器统一调用这里构造协议 v2 载荷，保证同一游戏事件
 * 在不同服务端实现上产生完全一致的 JSON 字段；阈值常量也集中在此，便于契约测试锁定行为。
 */
object AgentEventPayloads {
    const val MAX_SIGN_LINE_LENGTH: Int = 128
    const val CHAT_BURST_WINDOW_MS: Long = 2000L
    const val CHAT_BURST_THRESHOLD: Int = 4
    const val MAX_INSTANT_SPEED: Double = 1.2
    const val NOFALL_DISTANCE_THRESHOLD: Double = 4.0
    const val NOFALL_DAMAGE_THRESHOLD: Double = 1.0
    const val INSTANT_BLOCK_DISTANCE: Double = 5.0
    const val AUTO_CLICKER_CPS_THRESHOLD: Double = 25.0

    val IP_PATTERN: Pattern = Pattern.compile("(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})(:\\d{1,5})?")
    val URL_PATTERN: Pattern = Pattern.compile(
        "https?://[^\\s]+|bit\\.ly/[^\\s]+|discord\\.gg/[^\\s]+",
        Pattern.CASE_INSENSITIVE,
    )
    val BLOCKED_COMMAND_PATTERNS: List<String> = listOf(
        "\${", "`", "&& rm ", "|| rm ", "; rm ", "\$((", "eval ", "exec(",
    )

    fun isIpAdvertisement(message: String): Boolean = IP_PATTERN.matcher(message).find()
    fun isExternalUrl(message: String): Boolean = URL_PATTERN.matcher(message).find()
    fun isBlockedCommand(rawMessage: String): Boolean {
        val lowered = rawMessage.lowercase().trim()
        return BLOCKED_COMMAND_PATTERNS.any { lowered.contains(it) }
    }
    fun isSignLineTooLong(line: String?): Boolean = line != null && line.length > MAX_SIGN_LINE_LENGTH
    fun isReach(distance: Double): Boolean = distance > INSTANT_BLOCK_DISTANCE
    fun isAutoClicker(estimatedCps: Double): Boolean = estimatedCps > AUTO_CLICKER_CPS_THRESHOLD
    fun isNoFall(fallDistance: Double, damage: Double): Boolean =
        fallDistance > NOFALL_DISTANCE_THRESHOLD && damage < NOFALL_DAMAGE_THRESHOLD

    fun playerJoin(
        playerName: String, uuid: String, ip: String, world: String,
        x: Double, y: Double, z: Double, isOp: Boolean, ping: Int,
    ): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("uuid", uuid)
        put("ip", ip)
        put("world", world)
        put("x", x)
        put("y", y)
        put("z", z)
        put("isOp", isOp)
        put("ping", ping)
    }

    fun playerQuit(playerName: String, uuid: String): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("uuid", uuid)
    }

    fun playerMove(
        playerName: String, uuid: String,
        fromX: Double, fromY: Double, fromZ: Double,
        toX: Double, toY: Double, toZ: Double,
        dx: Double, dy: Double, dz: Double, horizontal: Double,
        yaw: Float, pitch: Float,
        isFlying: Boolean, isGliding: Boolean, isSprinting: Boolean, isSneaking: Boolean, isInWater: Boolean,
        isOnGround: Boolean, gameMode: String, inVehicle: Boolean,
    ): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("uuid", uuid)
        put("fromX", fromX)
        put("fromY", fromY)
        put("fromZ", fromZ)
        put("toX", toX)
        put("toY", toY)
        put("toZ", toZ)
        put("dx", dx)
        put("dy", dy)
        put("dz", dz)
        put("horizontal", horizontal)
        put("yaw", yaw)
        put("pitch", pitch)
        put("isFlying", isFlying)
        put("isGliding", isGliding)
        put("isSprinting", isSprinting)
        put("isSneaking", isSneaking)
        put("isInWater", isInWater)
        put("isOnGround", isOnGround)
        put("gameMode", gameMode)
        put("inVehicle", inVehicle)
    }

    fun playerTeleport(
        playerName: String,
        fromX: Double, fromY: Double, fromZ: Double,
        toX: Double, toY: Double, toZ: Double,
        cause: String,
    ): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("fromX", fromX)
        put("fromY", fromY)
        put("fromZ", fromZ)
        put("toX", toX)
        put("toY", toY)
        put("toZ", toZ)
        put("cause", cause)
    }

    fun playerDamage(playerName: String, cause: String, damage: Double, fallDistance: Double): JsonObject =
        buildJsonObject {
            put("playerName", playerName)
            put("cause", cause)
            put("damage", damage)
            put("fallDistance", fallDistance)
        }

    fun playerChat(playerName: String, uuid: String, message: String): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("uuid", uuid)
        put("message", message)
    }

    fun playerCommand(playerName: String, command: String, isOp: Boolean): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("command", command)
        put("isOp", isOp)
    }

    fun combatAttack(
        attackerName: String, attackerUUID: String,
        victimName: String, victimType: String, victimUUID: String,
        distance: Double, angle: Double, damage: Double, estimatedCPS: Double,
    ): JsonObject = buildJsonObject {
        put("attackerName", attackerName)
        put("attackerUUID", attackerUUID)
        put("victimName", victimName)
        put("victimType", victimType)
        put("victimUUID", victimUUID)
        put("distance", distance)
        put("angle", angle)
        put("damage", damage)
        put("estimatedCPS", estimatedCPS)
    }

    fun combatDeath(killerName: String, victimName: String, victimType: String): JsonObject = buildJsonObject {
        put("killerName", killerName)
        put("victimName", victimName)
        put("victimType", victimType)
    }

    fun blockChange(playerName: String, material: String, x: Int, y: Int, z: Int, world: String): JsonObject =
        buildJsonObject {
            put("playerName", playerName)
            put("material", material)
            put("x", x)
            put("y", y)
            put("z", z)
            put("world", world)
        }

    fun inventoryClick(
        playerName: String, inventoryType: String, action: String,
        slot: Int, currentItem: String, cursorItem: String,
    ): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("inventoryType", inventoryType)
        put("action", action)
        put("slot", slot)
        put("currentItem", currentItem)
        put("cursorItem", cursorItem)
    }

    fun inventoryDrag(playerName: String, slotsCount: Int): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("slotsCount", slotsCount)
    }

    fun entitySpawn(entityType: String, world: String): JsonObject = buildJsonObject {
        put("entityType", entityType)
        put("world", world)
    }

    fun playerFish(playerName: String, state: String): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("state", state)
    }

    fun entityPickup(playerName: String, itemType: String): JsonObject = buildJsonObject {
        put("playerName", playerName)
        put("itemType", itemType)
    }

    fun chunkLoad(world: String, chunkX: Int, chunkZ: Int, isNew: Boolean): JsonObject = buildJsonObject {
        put("world", world)
        put("chunkX", chunkX)
        put("chunkZ", chunkZ)
        put("isNew", isNew)
    }

    fun chunkUnload(world: String, chunkX: Int, chunkZ: Int): JsonObject = buildJsonObject {
        put("world", world)
        put("chunkX", chunkX)
        put("chunkZ", chunkZ)
    }

    /** 计算玩家攻击间隔估算 CPS；首次攻击返回 0.0。 */
    class AttackTracker(
        private val clock: () -> Long = { System.currentTimeMillis() },
    ) {
        private val lastAttack = ConcurrentHashMap<UUID, Long>()

        @JvmOverloads
        fun record(playerId: UUID, now: Long = clock()): Double {
            val previous = lastAttack.put(playerId, now)
            return if (previous != null && previous > 0L) {
                val interval = now - previous
                if (interval > 0L) 1000.0 / interval else 0.0
            } else {
                0.0
            }
        }

        fun clear(playerId: UUID) {
            lastAttack.remove(playerId)
        }
    }
}

/** 聊天即时拦截判定结果。 */
enum class ChatDecision { ALLOW, IP_ADVERTISEMENT, PHISHING, FLOOD }

/** 跨平台一致的聊天广告/钓鱼/刷屏拦截器。 */
class ChatGuard(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lastChatTime = ConcurrentHashMap<UUID, Long>()
    private val burstCount = ConcurrentHashMap<UUID, Int>()

    @JvmOverloads
    fun inspect(playerId: UUID, message: String, now: Long = clock()): ChatDecision {
        if (AgentEventPayloads.isIpAdvertisement(message)) return ChatDecision.IP_ADVERTISEMENT
        if (AgentEventPayloads.isExternalUrl(message)) return ChatDecision.PHISHING
        val last = lastChatTime[playerId]
        if (last != null && (now - last) < AgentEventPayloads.CHAT_BURST_WINDOW_MS) {
            val count = burstCount.merge(playerId, 1) { old, value -> old + value } ?: 1
            if (count >= AgentEventPayloads.CHAT_BURST_THRESHOLD) return ChatDecision.FLOOD
        } else {
            burstCount[playerId] = 1
        }
        lastChatTime[playerId] = now
        return ChatDecision.ALLOW
    }

    fun clear(playerId: UUID) {
        lastChatTime.remove(playerId)
        burstCount.remove(playerId)
    }
}
