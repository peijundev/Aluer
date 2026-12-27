package com.aluer.desktop.ui

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 展示层格式化与严重度判定工具。
 *
 * WHY：这些函数被多个页面复用且不依赖 Compose 运行时，单独抽成纯函数后可在无图形环境下单测；
 * 所有“阈值 → 语义色”的判断集中于此，避免总览、网络、审计等页面对同一指标给出不同颜色。
 */
object Format {
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** 数值保留指定小数位；非有限值显示 `-`，防止 NaN/Infinity 进入界面。 */
    fun decimal(value: Double, digits: Int = 1): String {
        if (!value.isFinite()) return "-"
        return String.format(Locale.ROOT, "%.${digits.coerceIn(0, 4)}f", value)
    }

    /** TPS 保留两位小数。 */
    fun tps(value: Double): String = decimal(value, 2)

    /** 百分比数值，例如 `72.4%`。 */
    fun percent(value: Double, digits: Int = 1): String = "${decimal(value, digits)}%"

    /** 整数百分比，用于风险分/信号强度等 0–100 分值。 */
    fun score(value: Int): String = "${value.coerceIn(0, 100)}%"

    /** 毫秒/秒耗时展示；小于 1 秒显示毫秒。 */
    fun durationMs(millis: Long): String = when {
        millis < 0 -> "-"
        millis < 1000 -> "$millis ms"
        millis < 60_000 -> "${decimal(millis / 1000.0, 1)} s"
        else -> "${millis / 60_000} 分 ${(millis % 60_000) / 1000} 秒"
    }

    /** 将秒级运行时长格式化为“X 天 X 小时 X 分”。 */
    fun durationSeconds(seconds: Long): String {
        if (seconds <= 0) return "0 秒"
        val days = seconds / 86_400
        val hours = (seconds % 86_400) / 3_600
        val minutes = (seconds % 3_600) / 60
        val secs = seconds % 60
        return buildString {
            if (days > 0) append("${days}天 ")
            if (hours > 0 || days > 0) append("${hours}小时 ")
            if (minutes > 0 || hours > 0 || days > 0) append("${minutes}分 ")
            append("${secs}秒")
        }.trim()
    }

    /** epoch 毫秒转本地时间字符串；0 或负数显示 `-`。 */
    fun timestamp(epochMillis: Long?): String {
        if (epochMillis == null || epochMillis <= 0) return "-"
        return Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(dateTimeFormatter)
    }

    /** 审计事件时间可能是 LocalDateTime JSON 字符串、ISO 或 epoch 毫秒，尽量归一化展示。 */
    fun auditTimestamp(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return "-"
        value.toLongOrNull()?.let { return timestamp(it) }
        runCatching {
            val cleaned = value.substringBefore('.').replace('T', ' ')
            if (cleaned.length >= 19) return cleaned.substring(0, 19)
            if (cleaned.length >= 16) return "$cleaned:00"
        }
        return value.take(24)
    }

    /** 相对时间（刚刚 / N 秒前 / N 分钟前…）；未来时间显示“刚刚”。 */
    fun relativeTime(epochMillis: Long?, now: Long = System.currentTimeMillis()): String {
        if (epochMillis == null || epochMillis <= 0) return "-"
        val diff = now - epochMillis
        if (diff < 0) return "刚刚"
        if (diff < 1_000) return "刚刚"
        if (diff < 60_000) return "${diff / 1000} 秒前"
        if (diff < 3_600_000) return "${diff / 60_000} 分钟前"
        if (diff < 86_400_000) return "${diff / 3_600_000} 小时前"
        if (diff < 30L * 86_400_000) return "${diff / 86_400_000} 天前"
        return timestamp(epochMillis)
    }

    /** 截断过长文本，保留单行表格可读性。 */
    fun truncate(text: String, max: Int = 80): String {
        val clean = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').trim()
        return if (clean.length <= max) clean else clean.take(max - 1) + "…"
    }

    /** 最多保留小数位但去掉无意义尾零，用于置信度输入框回显。 */
    fun compactDouble(value: Double): String {
        if (!value.isFinite()) return "0"
        val rounded = (value * 1000).roundToInt() / 1000.0
        return if (abs(rounded - rounded.toLong()) < 1e-9) rounded.toLong().toString() else rounded.toString()
    }

    // ─── 指标严重度判定 ─────────────────────────────────

    /** TPS：>=18 健康，>=15 警告，否则严重。 */
    fun tpsSeverity(tps: Double): String = when {
        tps >= 18.0 -> "success"
        tps >= 15.0 -> "warning"
        else -> "critical"
    }

    /** CPU 使用率：<70 健康，<85 警告，否则严重。 */
    fun cpuSeverity(cpu: Double): String = when {
        cpu < 70.0 -> "success"
        cpu < 85.0 -> "warning"
        else -> "critical"
    }

    /** 内存使用率：<75 健康，<85 警告，否则严重。 */
    fun memorySeverity(memory: Double): String = when {
        memory < 75.0 -> "success"
        memory < 85.0 -> "warning"
        else -> "critical"
    }

    /** 风险分：<35 健康，<65 警告，否则严重。 */
    fun riskSeverity(score: Int): String = when {
        score < 35 -> "success"
        score < 65 -> "warning"
        else -> "critical"
    }

    /** 网络威胁等级字符串归一化到语义色。 */
    fun threatSeverity(level: String): String = when (level.trim().lowercase()) {
        "low", "safe", "normal" -> "success"
        "medium", "elevated", "moderate" -> "warning"
        "high", "critical", "severe" -> "critical"
        "unknown", "" -> "unknown"
        else -> "info"
    }

    /** 引擎/组件状态（UP/HEALTHY/DEGRADED/DOWN/DISABLED）映射到语义色。 */
    fun statusSeverity(status: String): String = when (status.trim().uppercase()) {
        "UP", "HEALTHY", "READY", "ONLINE", "RUNNING", "ACTIVE", "SUCCESS", "ENGAGED", "OK" -> "success"
        "DEGRADED", "WARNING", "PENDING", "QUEUED", "CONNECTING" -> "warning"
        "DOWN", "ERROR", "FAILED", "OFFLINE", "CRITICAL", "DISABLED", "NOT_READY" -> "critical"
        "UNKNOWN", "" -> "unknown"
        else -> "info"
    }

    /** Agent 在线状态映射。 */
    fun agentStatusSeverity(status: String): String = when (status.trim().uppercase()) {
        "ONLINE" -> "success"
        "ERROR" -> "critical"
        "OFFLINE" -> "warning"
        else -> "unknown"
    }

    /** Shield 模式对应语义色：OBSERVE 中性，FORTIFY 信息，MIRAGE 警告，SHELTER 严重，RECOVERY 成功。 */
    fun shieldModeSeverity(mode: String): String = when (mode.trim().uppercase()) {
        "OBSERVE" -> "info"
        "FORTIFY" -> "info"
        "MIRAGE" -> "warning"
        "SHELTER" -> "critical"
        "RECOVERY" -> "success"
        else -> "unknown"
    }

    /** 审计类别映射到语义色，便于分类徽标快速识别。 */
    fun auditCategorySeverity(category: String): String {
        val upper = category.uppercase()
        return when {
            upper.contains("ALERT") || upper.contains("CRITICAL") || upper.contains("BLOCK") -> "critical"
            upper.contains("SUSPICIOUS") || upper.contains("SHIELD") || upper.contains("AGENT") -> "warning"
            upper.contains("LOGIN") || upper.contains("COMMAND") || upper.contains("AUDIT") -> "info"
            upper.contains("HOOK") || upper.contains("HEAL") || upper.contains("BACKUP") -> "success"
            else -> "unknown"
        }
    }
}
