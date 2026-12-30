package com.aluer.agent.plugin

import com.aluer.protocol.agent.AgentCommandPayload
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 引擎下发命令参数的纯逻辑校验器。
 *
 * 抽成独立 object 的原因：
 * 1. 命令参数来自网络，必须在执行前做防御性校验（控制字符、换行、长度、目标格式），
 *    这些规则不应散落在依赖 Bukkit 的命令桥中，否则无法在无服务端环境下单元测试；
 * 2. 校验失败原因需要明确回传给引擎，作为 COMMAND_RESULT.details 的可读说明；
 * 3. 保证任何校验通过的命令都不会通过 dispatchCommand 注入额外命令或换行。
 */
object CommandInputValidator {

    /** CONSOLE 命令最大长度；超过该长度的输入直接拒绝，避免超长命令导致服务端异常或日志刷屏 */
    const val MAX_EXECUTE_COMMAND_LENGTH: Int = 256

    /** 玩家名 / IP 等目标标识最大长度 */
    const val MAX_TARGET_LENGTH: Int = 128

    /** 踢出/封禁理由最大长度（写入 ban 命令时避免整条命令过长） */
    const val MAX_REASON_LENGTH: Int = 256

    /** 广播消息最大长度，避免一次广播占用过多网络与客户端显示资源 */
    const val MAX_BROADCAST_LENGTH: Int = 1024

    /** 生物生成速率默认值（与旧版 Agent 行为保持一致） */
    const val DEFAULT_SPAWN_RATE: Int = 5

    /** 生物生成速率允许下限 */
    const val MIN_SPAWN_RATE: Int = 0

    /** 生物生成速率允许上限；以及避免误设过高导致服务端瞬间卡顿 */
    const val MAX_SPAWN_RATE: Int = 100

    /** 默认封禁理由 */
    const val DEFAULT_BAN_REASON: String = "Banned by Aluer ServerUtility"

    /** 默认踢出理由 */
    const val DEFAULT_KICK_REASON: String = "Kicked by Aluer ServerUtility"

    /** EXECUTE 命令校验结果：Valid 携带归一化后的可执行命令，Invalid 携带拒绝原因 */
    sealed interface ExecuteValidation {
        data class Valid(val command: String) : ExecuteValidation
        data class Invalid(val reason: String) : ExecuteValidation
    }

    /**
     * 校验控制台 EXECUTE 命令。
     *
     * 规则（按顺序）：
     * 1. 原始文本中出现任何 ISO 控制字符（含 \n / \r / \t / NUL）或 Unicode 行分隔符即拒绝，
     *    在 trim 之前检查，确保首尾换行也无法绕过；
     * 2. 去除首尾空白并剥离可选的单个前导 '/'（控制台 dispatchCommand 不需要斜杠）；
     * 3. 归一化后为空直接拒绝；
     * 4. 归一化后长度超过 [MAX_EXECUTE_COMMAND_LENGTH] 拒绝。
     */
    fun validateExecuteCommand(raw: String): ExecuteValidation {
        if (raw.any { isForbiddenControl(it) }) {
            return ExecuteValidation.Invalid("Command contains control characters or newlines")
        }
        var normalized = raw.trim()
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1).trim()
        }
        if (normalized.isEmpty()) {
            return ExecuteValidation.Invalid("Command is empty")
        }
        if (normalized.length > MAX_EXECUTE_COMMAND_LENGTH) {
            return ExecuteValidation.Invalid(
                "Command exceeds maximum length of $MAX_EXECUTE_COMMAND_LENGTH"
            )
        }
        return ExecuteValidation.Valid(normalized)
    }

    /**
     * 从命令载荷中提取并校验 EXECUTE 命令文本。
     *
     * 优先使用 target（与旧版协议习惯一致）；target 为空白时回退读取 parameters.command，
     * 便于新版引擎以结构化参数下发命令。
     */
    fun extractExecuteCommand(payload: AgentCommandPayload): ExecuteValidation {
        val raw = if (payload.target.isNotBlank()) {
            payload.target
        } else {
            jsonString(payload.parameters["command"]) ?: ""
        }
        return validateExecuteCommand(raw)
    }

    /**
     * 校验并归一化玩家名 / IP 目标。
     *
     * 禁止控制字符与任何空白字符（玩家名与 IP 都不含空格），防止在拼接 `ban <target>` 等
     * 控制台命令时被注入额外参数或第二个命令；非法时返回 null。
     */
    fun normalizeTarget(raw: String): String? {
        if (raw.any { isForbiddenControl(it) }) {
            return null
        }
        val normalized = raw.trim()
        if (normalized.isEmpty() || normalized.length > MAX_TARGET_LENGTH) {
            return null
        }
        if (normalized.any { it.isWhitespace() }) {
            return null
        }
        return normalized
    }

    /**
     * 清洗封禁/踢出理由：将控制字符替换为空格、去首尾空白，为空时回退默认理由，并限制长度。
     * 理由允许包含空格（Minecraft ban 命令语法支持剩余参数作为理由）。
     */
    fun sanitizeReason(raw: String, defaultReason: String): String {
        val cleaned = raw.map { if (isForbiddenControl(it)) ' ' else it }
            .joinToString("")
            .trim()
        val chosen = cleaned.ifEmpty { defaultReason }
        return if (chosen.length > MAX_REASON_LENGTH) chosen.substring(0, MAX_REASON_LENGTH) else chosen
    }

    /**
     * 解析 SET_SPAWN_RATE 的目标速率。
     *
     * 取值优先级：parameters.rate → target 中的数字 → 默认值 5；
     * 解析出的数值会被限制在 [MIN_SPAWN_RATE, MAX_SPAWN_RATE] 区间内，避免误传负数或超大值。
     */
    fun parseSpawnRate(
        payload: AgentCommandPayload,
        defaultRate: Int = DEFAULT_SPAWN_RATE,
        minRate: Int = MIN_SPAWN_RATE,
        maxRate: Int = MAX_SPAWN_RATE
    ): Int {
        val fromParameters = parseJsonInt(payload.parameters["rate"])
        val fromTarget = parseIntString(payload.target)
        val rawRate = fromParameters ?: fromTarget ?: defaultRate
        return rawRate.coerceIn(minRate, maxRate)
    }

    /**
     * 提取 BROADCAST 广播文本。
     *
     * 优先使用 target（旧版协议把广播内容放在 target），target 为空时读取 parameters.message；
     * 清洗控制字符并限制长度，内容为空时返回 null 表示拒绝执行。
     */
    fun extractBroadcastMessage(target: String, parameters: JsonObject): String? {
        val fromTarget = sanitizeBroadcastText(target)
        val candidate = fromTarget.ifEmpty {
            sanitizeBroadcastText(jsonString(parameters["message"]) ?: "")
        }
        if (candidate.isEmpty()) {
            return null
        }
        return if (candidate.length > MAX_BROADCAST_LENGTH) {
            candidate.substring(0, MAX_BROADCAST_LENGTH)
        } else {
            candidate
        }
    }

    /** 广播文本清洗：控制字符替换为空格，压缩首尾空白但保留中间空格。 */
    private fun sanitizeBroadcastText(raw: String): String {
        return raw.map { if (isForbiddenControl(it)) ' ' else it }
            .joinToString("")
            .trim()
    }

    /** 判断字符是否属于禁止出现在控制台命令/目标中的控制字符集合。 */
    private fun isForbiddenControl(ch: Char): Boolean {
        return ch.isISOControl() || ch == '\u2028' || ch == '\u2029'
    }

    /** 从 JsonElement 提取数字整数（兼容整数、浮点整数值与数字字符串）。 */
    private fun parseJsonInt(element: JsonElement?): Int? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull || primitive.isString && primitive.content.isBlank()) {
            return null
        }
        return parseIntString(primitive.content)
    }

    /** 解析字符串形式的整数；浮点数仅在小数为 0 时接受，避免 "5.7" 被静默截断。 */
    private fun parseIntString(text: String): Int? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        trimmed.toIntOrNull()?.let { return it }
        val asDouble = trimmed.toDoubleOrNull() ?: return null
        if (!asDouble.isFinite() || asDouble % 1.0 != 0.0) {
            return null
        }
        if (asDouble < Int.MIN_VALUE.toDouble() || asDouble > Int.MAX_VALUE.toDouble()) {
            return null
        }
        return asDouble.toInt()
    }

    /** 从 JsonElement 安全提取字符串内容；JSON null 或非基本类型返回 null。 */
    private fun jsonString(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull) {
            return null
        }
        return primitive.content
    }
}
