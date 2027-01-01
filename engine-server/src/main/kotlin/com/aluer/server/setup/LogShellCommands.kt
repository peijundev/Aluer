package com.aluer.server.setup

import com.aluer.protocol.log.LogEntry
import com.aluer.server.logs.LogHub
import com.aluer.server.logs.LogLevelService
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 与桌面端/Web 日志页面等价的 Spring Shell 命令：
 * 历史日志查询（级别/来源/实例/任务/游标/关键字过滤）、实时 tail 与 Verbose/Debug 开关。
 */
@ShellComponent
class LogShellCommands(
    private val logHub: LogHub,
    private val logLevelService: LogLevelService,
) {
    @ShellMethod(key = ["log history"], value = "查看引擎日志历史（支持级别/来源/实例/任务/游标/关键字过滤）")
    fun history(
        @ShellOption(defaultValue = "50", help = "返回条数（1-5000）") limit: Int = 50,
        @ShellOption(defaultValue = "", help = "最低级别：DEBUG / INFO / WARN / ERROR") level: String = "",
        @ShellOption(defaultValue = "", help = "日志来源 source 精确过滤") source: String = "",
        @ShellOption(defaultValue = "", help = "实例 ID 过滤（实例控制台日志）") instance: String = "",
        @ShellOption(defaultValue = "", help = "任务 ID 过滤（日志字段 jobId）") jobId: String = "",
        @ShellOption(defaultValue = "", help = "只返回 seq 小于该值的历史（分页/续传）") beforeSeq: String = "",
        @ShellOption(defaultValue = "", help = "消息/logger 关键字过滤") query: String = "",
    ): String = runCatching {
        val page = logHub.history(
            limit = limit.coerceIn(1, LogHub.MAX_HISTORY_LIMIT),
            beforeSeq = parseBeforeSeq(beforeSeq),
            minLevel = level.trim().takeIf { it.isNotEmpty() },
            source = source.trim().takeIf { it.isNotEmpty() },
            jobId = jobId.trim().takeIf { it.isNotEmpty() },
            instanceId = instance.trim().takeIf { it.isNotEmpty() },
            query = query.trim().takeIf { it.isNotEmpty() },
        )
        if (page.items.isEmpty()) return@runCatching "没有匹配的日志"
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS")
        page.items.joinToString("\n") { formatEntry(it, format) }
    }.getOrElse { "读取日志历史失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["log tail"], value = "实时跟随引擎日志（基于内存日志总线订阅，指定秒数后自动结束）")
    fun tail(
        @ShellOption(defaultValue = "20", help = "启动时显示的最近日志条数（0-5000）") initial: Int = 20,
        @ShellOption(defaultValue = "30", help = "持续跟随秒数（1-3600）") seconds: Int = 30,
        @ShellOption(defaultValue = "", help = "最低级别：DEBUG / INFO / WARN / ERROR") level: String = "",
        @ShellOption(defaultValue = "", help = "日志来源 source 精确过滤") source: String = "",
        @ShellOption(defaultValue = "", help = "实例 ID 过滤（实例控制台日志）") instance: String = "",
        @ShellOption(defaultValue = "", help = "任务 ID 过滤（日志字段 jobId）") jobId: String = "",
    ): String = runCatching {
        val duration = seconds.coerceIn(1, 3600)
        val minLevel = level.trim().takeIf { it.isNotEmpty() }
        val sourceFilter = source.trim().takeIf { it.isNotEmpty() }
        val instanceFilter = instance.trim().takeIf { it.isNotEmpty() }
        val jobFilter = jobId.trim().takeIf { it.isNotEmpty() }
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS")
        val subscription = logHub.subscribe(
            minLevel = minLevel,
            source = sourceFilter,
            jobId = jobFilter,
            instanceId = instanceFilter,
        )
        try {
            var cursor = logHub.latestSeq()
            if (initial > 0) {
                val page = logHub.history(
                    limit = initial.coerceIn(1, LogHub.MAX_HISTORY_LIMIT),
                    minLevel = minLevel,
                    source = sourceFilter,
                    jobId = jobFilter,
                    instanceId = instanceFilter,
                )
                page.items.forEach { println(formatEntry(it, format)) }
                cursor = maxOf(page.latestSeq, page.items.lastOrNull()?.seq ?: 0L)
            }
            println("[log tail] 已连接日志流，持续 ${duration}s；新日志将实时输出（等待中…）")
            val deadline = System.currentTimeMillis() + duration * 1000L
            var printed = 0
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) break
                val entry: LogEntry? = try {
                    subscription.poll(remaining.coerceAtMost(500L))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                if (entry != null && entry.seq > cursor) {
                    println(formatEntry(entry, format))
                    cursor = entry.seq
                    printed += 1
                }
            }
            "日志跟随结束：新增 $printed 条（持续 ${duration} 秒）"
        } finally {
            subscription.close()
        }
    }.getOrElse { "跟随日志失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["log verbose"], value = "查看或设置 Verbose/Debug 全量日志（on / off）")
    fun verbose(
        @ShellOption(defaultValue = "", help = "on 或 off；留空查看当前设置") action: String = "",
    ): String = runCatching {
        when (action.trim().lowercase()) {
            "" -> "Verbose: ${logLevelService.isVerbose()} · 设置: ${logLevelService.effectiveSettings()}"
            "on", "true", "1", "enable", "debug" -> {
                val settings = logLevelService.setVerbose(true)
                "已开启 Verbose/Debug 全量日志：$settings"
            }
            "off", "false", "0", "disable", "info" -> {
                val settings = logLevelService.setVerbose(false)
                "已关闭 Verbose（INFO）：$settings"
            }
            else -> "用法: log verbose [on|off]"
        }
    }.getOrElse { "设置 Verbose 失败：${it.message ?: it.javaClass.simpleName}" }

    private fun parseBeforeSeq(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return text.toLongOrNull() ?: throw IllegalArgumentException("beforeSeq 必须为整数")
    }

    private fun formatEntry(entry: LogEntry, format: SimpleDateFormat): String {
        val time = format.format(Date(entry.timestamp))
        val instancePart = entry.fields["instanceId"]?.let { " [$it]" }.orEmpty()
        val trace = entry.throwable?.let { "\n$it" }.orEmpty()
        return "$time ${entry.level.padEnd(5)} [${entry.source}]$instancePart ${entry.logger.ifBlank { "-" }} - ${entry.message}$trace"
    }
}
