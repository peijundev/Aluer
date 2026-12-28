package com.aluer.desktop.ui.log

import androidx.compose.ui.graphics.Color
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources

/** 日志文本语义角色，决定最终前景色/字重。 */
enum class LogRole {
    DEFAULT,
    TRACE,
    DEBUG,
    INFO,
    WARN,
    ERROR,
    SUCCESS,
    LINK,
    BRAND,
    STACK,
    MATCH,
    TIMESTAMP,
    MUTED,
}

/** 高亮后的文本片段。 */
data class LogSegment(val text: String, val role: LogRole)

/** 日志控制台调色板：固定深色终端风格（与 Material 主题明暗无关）。 */
object LogPalette {
    val consoleBackground = Color(0xFF07090C)
    val consoleSurface = Color(0xFF0D1117)
    val consoleBorder = Color(0xFF2A3038)
    val defaultText = Color(0xFFD7DEE8)
    val muted = Color(0xFF7D8590)
    val timestamp = Color(0xFF6E7681)
    val trace = Color(0xFFB39DDB)
    val debug = Color(0xFF79C0FF)
    val info = Color(0xFFE6EDF3)
    val warn = Color(0xFFFFC66D)
    val error = Color(0xFFFF7B72)
    val success = Color(0xFF7EE787)
    val link = Color(0xFF56D4DD)
    val brand = Color(0xFFFFB86C)
    val match = Color(0xFFFFD33D)
    val matchBackground = Color(0x553D2E00)
    val stack = Color(0xFFE5837B)

    fun levelColor(level: String): Color = when (LogLevels.normalize(level)) {
        LogLevels.TRACE -> trace
        LogLevels.DEBUG -> debug
        LogLevels.INFO -> info
        LogLevels.WARN -> warn
        LogLevels.ERROR -> error
        else -> defaultText
    }

    fun sourceColor(source: String): Color = when (source) {
        LogSources.ENGINE -> Color(0xFF8AB4F8)
        LogSources.MINECRAFT -> Color(0xFF7EE787)
        LogSources.INSTALLER -> Color(0xFFD2A8FF)
        LogSources.ACP -> Color(0xFFFFA657)
        LogSources.DESKTOP -> Color(0xFF9AA5B1)
        else -> muted
    }

    fun roleColor(role: LogRole): Color = when (role) {
        LogRole.DEFAULT, LogRole.INFO -> defaultText
        LogRole.TRACE -> trace
        LogRole.DEBUG -> debug
        LogRole.WARN -> warn
        LogRole.ERROR -> error
        LogRole.SUCCESS -> success
        LogRole.LINK -> link
        LogRole.BRAND -> brand
        LogRole.STACK -> stack
        LogRole.MATCH -> match
        LogRole.TIMESTAMP -> timestamp
        LogRole.MUTED -> muted
    }
}

object LogHighlighter {
    private val ansiRegex = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val errorPattern = Regex("(?i)\\b(ERROR|FATAL|Exception|Caused by:|Failed|FAILED|失败|错误)\\b")
    private val warnPattern = Regex("(?i)\\b(WARN|WARNING|警告)\\b")
    private val successPattern = Regex("(?i)(Done \\(|SUCCESS|成功|校验通过|已接管|ONLINE|READY|PASS)")
    private val linkPattern = Regex("https?://[^\\s]+|\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?\\b")
    private val brandPattern = Regex("\\[Aluer(?:ServerGuard)?[^\\]]*\\]")
    private val stackPattern = Regex("^\\s+(at |\\.\\.\\. \\d+ more|\\.\\.\\.)")

    /** 去除 ANSI 控制序列（Paper/Spring 控制台颜色码）。 */
    fun stripAnsi(raw: String): String = ansiRegex.replace(raw, "")

    /**
     * 将日志消息拆分为带角色的片段。
     *
     * 规则优先级：搜索词 > 异常/错误 > 警告 > 成功 > 链接/IP > 品牌前缀；其余为默认文本。
     * 纯函数，便于单元测试。
     */
    fun highlight(rawMessage: String, search: String = ""): List<LogSegment> {
        val text = stripAnsi(rawMessage)
        if (text.isEmpty()) return emptyList()
        val spans = ArrayList<Triple<Int, Int, LogRole>>()
        if (stackPattern.containsMatchIn(text)) {
            return listOf(LogSegment(text, LogRole.STACK))
        }
        collect(text, errorPattern, LogRole.ERROR, spans)
        collect(text, warnPattern, LogRole.WARN, spans)
        collect(text, successPattern, LogRole.SUCCESS, spans)
        collect(text, linkPattern, LogRole.LINK, spans)
        collect(text, brandPattern, LogRole.BRAND, spans)
        val needle = search.trim()
        if (needle.isNotEmpty()) {
            var index = text.indexOf(needle, ignoreCase = true)
            while (index >= 0) {
                spans.add(Triple(index, index + needle.length, LogRole.MATCH))
                index = text.indexOf(needle, index + needle.length, ignoreCase = true)
            }
        }
        if (spans.isEmpty()) return listOf(LogSegment(text, LogRole.DEFAULT))
        // 按起点排序；同起点高优先级先占位（搜索 > error > warn > success > link > brand）。
        val priority = mapOf(
            LogRole.MATCH to 0,
            LogRole.ERROR to 1,
            LogRole.WARN to 2,
            LogRole.SUCCESS to 3,
            LogRole.LINK to 4,
            LogRole.BRAND to 5,
        )
        spans.sortWith(compareBy<Triple<Int, Int, LogRole>> { it.first }.thenBy { priority[it.third] ?: 9 })
        val accepted = ArrayList<Triple<Int, Int, LogRole>>()
        var cursor = 0
        for (span in spans) {
            val start = maxOf(span.first, cursor)
            val end = span.second
            if (end <= start) continue
            accepted.add(Triple(start, end, span.third))
            cursor = end
        }
        val result = ArrayList<LogSegment>()
        var pos = 0
        for (span in accepted) {
            if (span.first > pos) result.add(LogSegment(text.substring(pos, span.first), LogRole.DEFAULT))
            result.add(LogSegment(text.substring(span.first, span.second), span.third))
            pos = span.second
        }
        if (pos < text.length) result.add(LogSegment(text.substring(pos), LogRole.DEFAULT))
        return result.ifEmpty { listOf(LogSegment(text, LogRole.DEFAULT)) }
    }

    /** 组合日志消息+异常栈（异常栈按行拆分后保留整段堆叠样式）。 */
    fun messageLines(entry: LogEntry): List<String> {
        val base = stripAnsi(entry.message).split('\n')
        val stack = entry.throwable?.takeIf { it.isNotBlank() }?.let { stripAnsi(it).split('\n') }.orEmpty()
        return base + stack
    }

    /** 启发式解析 Paper/Bukkit 行级别（仅用于展示辅助）。 */
    fun inferLevel(line: String, fallback: String): String {
        val upper = line.uppercase()
        return when {
            upper.contains("/ERROR]") || upper.contains(" ERROR") || upper.contains("SEVERE") -> LogLevels.ERROR
            upper.contains("/WARN]") || upper.contains(" WARNING") -> LogLevels.WARN
            upper.contains("/DEBUG]") -> LogLevels.DEBUG
            upper.contains("/TRACE]") -> LogLevels.TRACE
            else -> fallback
        }
    }

    private fun collect(text: String, regex: Regex, role: LogRole, target: MutableList<Triple<Int, Int, LogRole>>) {
        regex.findAll(text).forEach { match ->
            if (match.range.last >= match.range.first) {
                target.add(Triple(match.range.first, match.range.last + 1, role))
            }
        }
    }
}
