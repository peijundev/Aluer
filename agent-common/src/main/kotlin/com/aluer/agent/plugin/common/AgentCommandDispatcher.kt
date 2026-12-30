package com.aluer.agent.plugin.common

import com.aluer.agent.plugin.CommandInputValidator
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload
import com.aluer.protocol.agent.AgentCommands

/**
 * 平台无关的服务端命令后端。
 *
 * Fabric/Forge/NeoForge 适配器只需实现这些操作；校验、命令分发与回执文案由
 * [AgentCommandDispatcher] 统一负责，保证与 Bukkit Agent 的命令行为一致。
 */
interface ServerCommandBackend {
    /** 封禁玩家名（持久化到封禁列表）。 */
    fun banPlayer(target: String, reason: String): Boolean

    /** 封禁 IP 并踢出同 IP 的在线玩家。 */
    fun banIp(target: String, reason: String): Boolean

    /** 踢出在线玩家；玩家不在线返回 false。 */
    fun kickPlayer(target: String, reason: String): Boolean

    /** 清理全部世界的掉落物并返回数量。 */
    fun clearDroppedItems(): Int

    /** 设置世界生物生成上限。 */
    fun setSpawnRate(rate: Int): Boolean

    /** 启用/禁用白名单。 */
    fun setWhitelist(enabled: Boolean): Boolean

    /** 查询白名单是否启用。 */
    fun isWhitelistEnabled(): Boolean

    /** 向全服广播。 */
    fun broadcast(message: String)

    /** 保存全部世界。 */
    fun saveAllWorlds(): Boolean

    /** 以控制台身份执行已经校验的命令（不含前导斜杠）。 */
    fun executeConsoleCommand(command: String): Boolean

    fun logInfo(message: String) {}
    fun logWarning(message: String) {}
}

/**
 * 协议 v2 受控命令分发器（与 BukkitCommandBridge 语义对齐）。
 */
class AgentCommandDispatcher(
    private val backend: ServerCommandBackend,
) {
    fun handle(payload: AgentCommandPayload): AgentCommandResultPayload =
        try {
            dispatch(payload)
        } catch (e: Throwable) {
            backend.logWarning("[命令执行] 命令 ${payload.command} 执行异常: ${e.message}")
            fail(payload.command, "Error: ${e.message ?: e.javaClass.simpleName}")
        }

    private fun dispatch(payload: AgentCommandPayload): AgentCommandResultPayload {
        val command = payload.command.trim().uppercase()
        backend.logInfo("[命令执行] 收到引擎命令: $command target='${payload.target}' reason='${payload.reason}'")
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
        val reason = CommandInputValidator.sanitizeReason(payload.reason, CommandInputValidator.DEFAULT_BAN_REASON)
        val ok = backend.banIp(target, reason)
        return if (ok) succeed(command, "IP banned: $target") else fail(command, "Failed to ban IP: $target")
    }

    private fun handleBanPlayer(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val target = CommandInputValidator.normalizeTarget(payload.target)
            ?: return fail(command, "Invalid player target")
        val reason = CommandInputValidator.sanitizeReason(payload.reason, CommandInputValidator.DEFAULT_BAN_REASON)
        val ok = backend.banPlayer(target, reason)
        return if (ok) succeed(command, "Player banned: $target") else fail(command, "Failed to ban player: $target")
    }

    private fun handleKick(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val target = CommandInputValidator.normalizeTarget(payload.target)
            ?: return fail(command, "Invalid player target")
        val reason = CommandInputValidator.sanitizeReason(payload.reason, CommandInputValidator.DEFAULT_KICK_REASON)
        val ok = backend.kickPlayer(target, reason)
        return if (ok) {
            backend.logInfo("[命令执行] 玩家 $target 已被踢出，原因: $reason")
            succeed(command, "Player kicked: $target")
        } else {
            backend.logWarning("[命令执行] 无法踢出 $target：玩家不在线")
            fail(command, "Player not online: $target")
        }
    }

    private fun handleClearLag(command: String): AgentCommandResultPayload {
        val removed = backend.clearDroppedItems()
        return succeed(command, "Removed $removed dropped items")
    }

    private fun handleSetSpawnRate(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val rate = CommandInputValidator.parseSpawnRate(payload)
        val ok = backend.setSpawnRate(rate)
        return if (ok) succeed(command, "Spawn rate set to $rate") else fail(command, "Failed to set spawn rate to $rate")
    }

    private fun handleWhitelist(command: String, enabled: Boolean): AgentCommandResultPayload {
        val ok = backend.setWhitelist(enabled)
        val label = if (enabled) "enabled" else "disabled"
        return if (ok) succeed(command, "Whitelist $label") else fail(command, "Failed to set whitelist $label")
    }

    private fun handleBroadcast(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        val message = CommandInputValidator.extractBroadcastMessage(payload.target, payload.parameters)
            ?: return fail(command, "Missing broadcast message")
        backend.broadcast(message)
        return succeed(command, "Broadcast sent")
    }

    private fun handleSaveAll(command: String): AgentCommandResultPayload {
        val ok = backend.saveAllWorlds()
        return if (ok) succeed(command, "Worlds saved") else fail(command, "Failed to save worlds")
    }

    private fun handleExecute(command: String, payload: AgentCommandPayload): AgentCommandResultPayload {
        return when (val validation = CommandInputValidator.extractExecuteCommand(payload)) {
            is CommandInputValidator.ExecuteValidation.Invalid -> {
                backend.logWarning("[命令执行] 拒绝非法 EXECUTE 输入: ${validation.reason}")
                fail(command, "Invalid command: ${validation.reason}")
            }
            is CommandInputValidator.ExecuteValidation.Valid -> {
                val ok = backend.executeConsoleCommand(validation.command)
                if (ok) succeed(command, "Command executed: ${validation.command}")
                else fail(command, "Failed to execute command: ${validation.command}")
            }
        }
    }

    /** 执行经安全校验的控制台命令（/aluer 手工命令与 EXECUTE 共用）。 */
    fun executeCommand(raw: String): Boolean {
        return when (val validation = CommandInputValidator.validateExecuteCommand(raw)) {
            is CommandInputValidator.ExecuteValidation.Invalid -> {
                backend.logWarning("[命令执行] 拒绝非法命令输入: ${validation.reason}")
                false
            }
            is CommandInputValidator.ExecuteValidation.Valid -> backend.executeConsoleCommand(validation.command)
        }
    }

    fun banPlayer(playerName: String, reason: String): Boolean {
        val target = CommandInputValidator.normalizeTarget(playerName)
            ?: return false.also { backend.logWarning("[命令执行] 封禁失败：非法玩家名 '$playerName'") }
        val safeReason = CommandInputValidator.sanitizeReason(reason, CommandInputValidator.DEFAULT_BAN_REASON)
        return backend.banPlayer(target, safeReason)
    }

    fun unbanPlayer(playerName: String): Boolean {
        val target = CommandInputValidator.normalizeTarget(playerName)
            ?: return false.also { backend.logWarning("[命令执行] 解封失败：非法玩家名 '$playerName'") }
        return backend.executeConsoleCommand("pardon $target")
    }

    fun banIP(ip: String, reason: String): Boolean {
        val target = CommandInputValidator.normalizeTarget(ip)
            ?: return false.also { backend.logWarning("[命令执行] 封禁 IP 失败：非法 IP '$ip'") }
        val safeReason = CommandInputValidator.sanitizeReason(reason, CommandInputValidator.DEFAULT_BAN_REASON)
        return backend.banIp(target, safeReason)
    }

    fun unbanIP(ip: String): Boolean {
        val target = CommandInputValidator.normalizeTarget(ip)
            ?: return false.also { backend.logWarning("[命令执行] 解封 IP 失败：非法 IP '$ip'") }
        return backend.executeConsoleCommand("pardon-ip $target")
    }

    private fun succeed(command: String, details: String): AgentCommandResultPayload =
        AgentCommandResultPayload(command = command, success = true, details = details)

    private fun fail(command: String, details: String): AgentCommandResultPayload {
        backend.logWarning("[命令执行] $command 失败: $details")
        return AgentCommandResultPayload(command = command, success = false, details = details)
    }
}
