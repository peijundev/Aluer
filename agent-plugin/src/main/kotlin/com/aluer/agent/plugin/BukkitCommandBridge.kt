package com.aluer.agent.plugin

import com.aluer.platform.BukkitCompat
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload
import com.aluer.protocol.agent.AgentCommands
import org.bukkit.Bukkit
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.logging.Logger

/**
 * Bukkit 命令执行桥：把引擎下发的协议 v2 命令翻译为 Bukkit API 操作。
 *
 * 线程安全设计：
 * - WebSocket 接收线程调用 [handle] 时，绝大多数 Bukkit API 不允许在主线程之外调用，
 *   因此所有实际操作统一通过 [callOnMain] 调度到服务端主线程执行并等待结果；
 * - 心跳/重连任务运行在独立调度线程，但命令执行仍然回到主线程，保证与游戏 tick 一致；
 * - 若等待主线程超时（例如服务器主线程卡死），返回失败结果而不是永久挂住 WebSocket 线程。
 *
 * 安全设计：
 * - 所有来自网络的目标/理由/命令文本先经 [CommandInputValidator] 校验，拒绝换行/控制字符与超长命令；
 * - 控制台命令一律通过 `dispatchCommand(consoleSender)` 执行，与旧版 InternalCommandExecutor 语义一致；
 * - 每次执行都记录中文日志，便于审计引擎下发了什么、执行结果如何。
 *
 * @param plugin 所属插件实例，用于调度主线程任务与记录日志
 */
class BukkitCommandBridge(
    private val plugin: JavaPlugin
) {

    private val log: Logger = plugin.logger

    private val server
        get() = Bukkit.getServer()

    /**
     * 执行一条引擎下发的命令载荷，返回可与 requestId 关联的结果载荷。
     *
     * 任何未捕获异常都会转换为失败结果，保证 WebSocket 线程永远能拿到回执。
     */
    fun handle(payload: AgentCommandPayload): AgentCommandResultPayload {
        return try {
            callOnMain { dispatch(payload) }
        } catch (e: Throwable) {
            log.warning("[命令执行] 命令 ${payload.command} 执行异常: ${e.message}")
            AgentCommandResultPayload(
                command = payload.command,
                success = false,
                details = "Error: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /**
     * 在主线程上按命令类型分发。调用方必须已处于主线程（由 [handle] 保证）。
     */
    private fun dispatch(payload: AgentCommandPayload): AgentCommandResultPayload {
        val command = payload.command.trim().uppercase()
        log.info(
            "[命令执行] 收到引擎命令: $command target='${payload.target}' reason='${payload.reason}'"
        )
        return when (command) {
            AgentCommands.BAN_IP -> handleBanIp(command, payload)
            AgentCommands.BAN_PLAYER -> handleBanPlayer(command, payload)
            AgentCommands.KICK -> handleKick(command, payload)
            AgentCommands.CLEAR_LAG -> handleClearLag(command)
            AgentCommands.SET_SPAWN_RATE -> handleSetSpawnRate(command, payload)
            AgentCommands.ENABLE_WHITELIST -> handleWhitelist(command, enabled = true)
            AgentCommands.DISABLE_WHITELIST -> handleWhitelist(command, enabled = false)
            AgentCommands.BROADCAST -> handleBroadcast(command, payload)
            AgentCommands.SAVE_ALL -> handleSaveAll(command)
            AgentCommands.EXECUTE -> handleExecute(command, payload)
            else -> fail(command, "Unknown command: ${payload.command}")
        }
    }

    private fun handleBanIp(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val target = CommandInputValidator.normalizeTarget(payload.target)
            ?: return fail(command, "Invalid IP target")
        val reason = CommandInputValidator.sanitizeReason(
            payload.reason,
            CommandInputValidator.DEFAULT_BAN_REASON
        )
        val ok = banIP(target, reason)
        return if (ok) {
            succeed(command, "IP banned: $target")
        } else {
            fail(command, "Failed to ban IP: $target")
        }
    }

    private fun handleBanPlayer(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val target = CommandInputValidator.normalizeTarget(payload.target)
            ?: return fail(command, "Invalid player target")
        val reason = CommandInputValidator.sanitizeReason(
            payload.reason,
            CommandInputValidator.DEFAULT_BAN_REASON
        )
        val ok = banPlayer(target, reason)
        return if (ok) {
            succeed(command, "Player banned: $target")
        } else {
            fail(command, "Failed to ban player: $target")
        }
    }

    private fun handleKick(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val target = CommandInputValidator.normalizeTarget(payload.target)
            ?: return fail(command, "Invalid player target")
        val reason = CommandInputValidator.sanitizeReason(
            payload.reason,
            CommandInputValidator.DEFAULT_KICK_REASON
        )
        val player = server.getPlayerExact(target)
        if (player == null || !player.isOnline) {
            log.warning("[命令执行] 无法踢出 $target：玩家不在线")
            return fail(command, "Player not online: $target")
        }
        val ok = BukkitCompat.kick(player, reason)
        return if (ok) {
            log.info("[命令执行] 玩家 $target 已被踢出，原因: $reason")
            succeed(command, "Player kicked: $target")
        } else {
            fail(command, "Failed to kick player: $target")
        }
    }

    private fun handleClearLag(command: String): AgentCommandResultPayload {
        val removed = clearDroppedItems()
        return succeed(command, "Removed $removed dropped items")
    }

    private fun handleSetSpawnRate(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val rate = CommandInputValidator.parseSpawnRate(payload)
        val ok = setSpawnRate(rate)
        return if (ok) {
            succeed(command, "Spawn rate set to $rate")
        } else {
            fail(command, "Failed to set spawn rate to $rate")
        }
    }

    private fun handleWhitelist(command: String, enabled: Boolean): AgentCommandResultPayload {
        val ok = if (enabled) enableWhitelist() else disableWhitelist()
        val label = if (enabled) "enabled" else "disabled"
        return if (ok) {
            succeed(command, "Whitelist $label")
        } else {
            fail(command, "Failed to set whitelist $label")
        }
    }

    private fun handleBroadcast(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val message = CommandInputValidator.extractBroadcastMessage(payload.target, payload.parameters)
            ?: return fail(command, "Missing broadcast message")
        broadcast(message)
        return succeed(command, "Broadcast sent")
    }

    private fun handleSaveAll(command: String): AgentCommandResultPayload {
        val ok = saveAllWorlds()
        return if (ok) {
            succeed(command, "Worlds saved")
        } else {
            fail(command, "Failed to save worlds")
        }
    }

    private fun handleExecute(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        return when (val validation = CommandInputValidator.extractExecuteCommand(payload)) {
            is CommandInputValidator.ExecuteValidation.Invalid -> {
                log.warning("[命令执行] 拒绝非法 EXECUTE 输入: ${validation.reason}")
                fail(command, "Invalid command: ${validation.reason}")
            }
            is CommandInputValidator.ExecuteValidation.Valid -> {
                val ok = executeConsoleCommand(validation.command)
                if (ok) {
                    succeed(command, "Command executed: ${validation.command}")
                } else {
                    fail(command, "Failed to execute command: ${validation.command}")
                }
            }
        }
    }

    // ─── 供插件命令执行器复用的操作（均保证在主线程执行） ──────────────

    /**
     * 以控制台身份执行任意 Minecraft 命令（经过安全校验）。
     *
     * 校验不通过直接拒绝并返回 false；适用于 /aluer 手工命令或 EXECUTE。
     */
    fun executeCommand(command: String): Boolean {
        return when (val validation = CommandInputValidator.validateExecuteCommand(command)) {
            is CommandInputValidator.ExecuteValidation.Invalid -> {
                log.warning("[命令执行] 拒绝非法命令输入: ${validation.reason}")
                false
            }
            is CommandInputValidator.ExecuteValidation.Valid -> {
                callOnMain { executeConsoleCommand(validation.command) }
            }
        }
    }

    /** 封禁玩家名（通过 `ban` 命令持久化到服务端封禁列表）。 */
    fun banPlayer(playerName: String, reason: String): Boolean = callOnMain {
        val target = CommandInputValidator.normalizeTarget(playerName)
        if (target == null) {
            log.warning("[命令执行] 封禁失败：非法玩家名 '$playerName'")
            return@callOnMain false
        }
        val safeReason = CommandInputValidator.sanitizeReason(
            reason,
            CommandInputValidator.DEFAULT_BAN_REASON
        )
        val ok = dispatchRaw("ban $target $safeReason")
        if (ok) {
            log.info("[命令执行] 玩家 $target 已封禁，原因: $safeReason")
        } else {
            log.warning("[命令执行] 封禁玩家 $target 失败")
        }
        ok
    }

    /** 解除玩家封禁（通过 `pardon` 命令）。 */
    fun unbanPlayer(playerName: String): Boolean = callOnMain {
        val target = CommandInputValidator.normalizeTarget(playerName)
        if (target == null) {
            log.warning("[命令执行] 解封失败：非法玩家名 '$playerName'")
            return@callOnMain false
        }
        val ok = dispatchRaw("pardon $target")
        if (ok) {
            log.info("[命令执行] 玩家 $target 已解封")
        } else {
            log.warning("[命令执行] 解封玩家 $target 失败")
        }
        ok
    }

    /**
     * 封禁 IP：执行 `ban-ip` 并踢出当前同 IP 的所有在线玩家。
     *
     * 仅执行 `ban-ip` 不会立刻断开已在线连接，因此额外扫描在线玩家列表做即时踢出，
     * 与旧版 InternalCommandExecutor.banIP 行为一致。
     */
    fun banIP(ip: String, reason: String): Boolean = callOnMain {
        val target = CommandInputValidator.normalizeTarget(ip)
        if (target == null) {
            log.warning("[命令执行] 封禁 IP 失败：非法 IP '$ip'")
            return@callOnMain false
        }
        val safeReason = CommandInputValidator.sanitizeReason(
            reason,
            CommandInputValidator.DEFAULT_BAN_REASON
        )
        val ok = dispatchRaw("ban-ip $target $safeReason")
        if (!ok) {
            log.warning("[命令执行] 封禁 IP $target 失败")
            return@callOnMain false
        }
        var kicked = 0
        for (player: Player in server.onlinePlayers) {
            val playerIp = player.address?.address?.hostAddress ?: ""
            if (playerIp == target) {
                if (BukkitCompat.kick(player, safeReason)) {
                    kicked++
                }
            }
        }
        log.info("[命令执行] IP $target 已封禁，原因: $safeReason，踢出在线玩家 $kicked 名")
        true
    }

    /** 解除 IP 封禁（通过 `pardon-ip` 命令）。 */
    fun unbanIP(ip: String): Boolean = callOnMain {
        val target = CommandInputValidator.normalizeTarget(ip)
        if (target == null) {
            log.warning("[命令执行] 解封 IP 失败：非法 IP '$ip'")
            return@callOnMain false
        }
        val ok = dispatchRaw("pardon-ip $target")
        if (ok) {
            log.info("[命令执行] IP $target 已解封")
        } else {
            log.warning("[命令执行] 解封 IP $target 失败")
        }
        ok
    }

    /**
     * 清理所有世界的掉落物实体，返回移除数量。
     *
     * 对应 CLEAR_LAG 快速缓解实体堆积导致的 TPS 下降。
     */
    fun clearDroppedItems(): Int = callOnMain {
        var removed = 0
        for (world in server.worlds) {
            for (entity in world.entities) {
                if (entity is Item) {
                    entity.remove()
                    removed++
                }
            }
        }
        if (removed > 0) {
            log.info("[命令执行] 已清理所有世界掉落物 $removed 个")
        } else {
            log.info("[命令执行] 未发现需要清理的掉落物")
        }
        removed
    }

    /**
     * 设置所有世界的生物生成上限（怪物与动物）。
     *
     * 参数会被限制在合理范围，防止误操作传入负数或极大值拖垮服务端。
     */
    fun setSpawnRate(rate: Int): Boolean = callOnMain {
        val safeRate = rate.coerceIn(
            CommandInputValidator.MIN_SPAWN_RATE,
            CommandInputValidator.MAX_SPAWN_RATE
        )
        val worlds = server.worlds
        for (world in worlds) {
            world.setMonsterSpawnLimit(safeRate)
            world.setAnimalSpawnLimit(safeRate)
        }
        log.info("[命令执行] 已将 ${worlds.size} 个世界的生物生成上限设置为 $safeRate")
        true
    }

    /** 启用白名单模式。 */
    fun enableWhitelist(): Boolean = callOnMain {
        server.setWhitelist(true)
        log.warning("[命令执行] 白名单已启用 —— 仅白名单玩家可加入")
        true
    }

    /** 禁用白名单模式。 */
    fun disableWhitelist(): Boolean = callOnMain {
        server.setWhitelist(false)
        log.info("[命令执行] 白名单已关闭")
        true
    }

    /** 查询白名单当前状态。 */
    fun isWhitelistEnabled(): Boolean = callOnMain {
        server.hasWhitelist()
    }

    /** 执行 `save-all` 保存所有世界数据。 */
    fun saveAllWorlds(): Boolean = callOnMain {
        val ok = dispatchRaw("save-all")
        if (ok) {
            log.info("[命令执行] 已执行 save-all 保存全部世界")
        }
        ok
    }

    /** 向全服玩家广播消息（兼容 Adventure 与传统 broadcastMessage）。 */
    fun broadcast(message: String) {
        callOnMain {
            BukkitCompat.broadcast(server, message)
            log.info("[命令执行] 已广播消息: $message")
        }
    }

    // ─── 内部辅助 ────────────────────────────────────────────────

    /**
     * 直接以控制台身份执行已校验/已生成的命令。
     *
     * 该函数不做二次输入校验，只允许内部拼装的安全命令（ban/kick/save-all 等）与
     * 已通过 [CommandInputValidator] 的命令调用。
     */
    private fun executeConsoleCommand(command: String): Boolean {
        val ok = dispatchRaw(command)
        if (ok) {
            log.info("[命令执行] 控制台命令执行成功: $command")
        } else {
            log.warning("[命令执行] 控制台命令执行失败: $command")
        }
        return ok
    }

    /** 调用 Bukkit Server.dispatchCommand 的底层封装，吞掉异常并记录。 */
    private fun dispatchRaw(command: String): Boolean {
        return try {
            server.dispatchCommand(server.consoleSender, command)
        } catch (e: Throwable) {
            log.warning("[命令执行] 执行命令 '$command' 异常: ${e.message}")
            false
        }
    }

    /**
     * 将任务调度到服务端主线程执行并同步等待结果。
     *
     * 已经在主线程时直接执行，避免不必要的调度开销与潜在死锁；
     * 非主线程（WebSocket 线程）通过 Bukkit 调度器提交任务，最多等待 15 秒。
     */
    private fun <T> callOnMain(block: () -> T): T {
        if (Bukkit.isPrimaryThread()) {
            return block()
        }
        val future = CompletableFuture<T>()
        try {
            server.scheduler.runTask(
                plugin,
                Runnable {
                    try {
                        future.complete(block())
                    } catch (t: Throwable) {
                        future.completeExceptionally(t)
                    }
                }
            )
        } catch (e: Throwable) {
            // Folia：BukkitScheduler#runTask 不可用，尝试 GlobalRegionScheduler，失败则直接执行
            val scheduled = runCatching {
                val scheduler = server.javaClass.getMethod("getGlobalRegionScheduler").invoke(server)
                val method = scheduler.javaClass.methods.firstOrNull {
                    it.name == "run" && it.parameterCount == 2 &&
                        java.util.function.Consumer::class.java.isAssignableFrom(it.parameterTypes[1])
                } ?: return@runCatching false
                method.invoke(scheduler, plugin, java.util.function.Consumer<Any?> {
                    try {
                        future.complete(block())
                    } catch (t: Throwable) {
                        future.completeExceptionally(t)
                    }
                })
                true
            }.getOrDefault(false)
            if (!scheduled) {
                return try {
                    block()
                } catch (t: Throwable) {
                    throw t
                }
            }
        }
        return try {
            future.get(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while waiting for main thread command execution", e)
        } catch (e: TimeoutException) {
            throw IllegalStateException(
                "Timed out after ${COMMAND_TIMEOUT_SECONDS}s waiting for main thread",
                e
            )
        }
    }

    private fun succeed(command: String, details: String): AgentCommandResultPayload =
        AgentCommandResultPayload(command = command, success = true, details = details)

    private fun fail(command: String, details: String): AgentCommandResultPayload {
        log.warning("[命令执行] $command 失败: $details")
        return AgentCommandResultPayload(command = command, success = false, details = details)
    }

    companion object {
        /** 等待主线程执行命令的超时时间（秒）；服务器主线程严重卡顿时避免 WebSocket 线程永久阻塞 */
        private const val COMMAND_TIMEOUT_SECONDS: Long = 15
    }
}
