package com.aluer.server.setup

import com.aluer.server.logs.LogHub
import com.aluer.server.logs.LogLevelService
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 与桌面端/Web 日志页面等价的 Spring Shell 命令：
 * 历史日志查询（级别/来源/实例/关键字过滤）与 Verbose/Debug 开关。
 * 实时日志由 Spring Boot 控制台日志直接输出到当前终端。
 */
@ShellComponent
class LogShellCommands(
    private val logHub: LogHub,
    private val logLevelService: LogLevelService,
) {
    @ShellMethod(key = ["log history"], value = "查看引擎日志历史（支持级别/来源/实例/关键字过滤）")
    fun history(
        @ShellOption(defaultValue = "50", help = "返回条数（1-1000）") limit: Int = 50,
        @ShellOption(defaultValue = "", help = "最低级别：DEBUG / INFO / WARN / ERROR") level: String = "",
        @ShellOption(defaultValue = "", help = "日志来源 source 精确过滤") source: String = "",
        @ShellOption(defaultValue = "", help = "实例 ID 过滤（实例控制台日志）") instance: String = "",
        @ShellOption(defaultValue = "", help = "消息/logger 关键字过滤") query: String = "",
    ): String = runCatching {
        val page = logHub.history(
            limit = limit.coerceIn(1, 1000),
            minLevel = level.trim().takeIf { it.isNotEmpty() },
            source = source.trim().takeIf { it.isNotEmpty() },
            instanceId = instance.trim().takeIf { it.isNotEmpty() },
            query = query.trim().takeIf { it.isNotEmpty() },
        )
        if (page.items.isEmpty()) return@runCatching "没有匹配的日志"
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS")
        page.items.joinToString("\n") { entry ->
            val time = format.format(Date(entry.timestamp))
            val instancePart = entry.fields["instanceId"]?.let { " [$it]" }.orEmpty()
            val trace = entry.throwable?.let { "\n$it" }.orEmpty()
            "$time ${entry.level.padEnd(5)} [${entry.source}]$instancePart ${entry.logger.ifBlank { "-" }} - ${entry.message}$trace"
        }
    }.getOrElse { "读取日志历史失败：${it.message ?: it.javaClass.simpleName}" }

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
}
