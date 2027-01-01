package com.aluer.server.setup

import com.aluer.console.AluerOperationsCenterService
import com.aluer.network.NetworkThreatFusionService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption

/**
 * 与 Web/GUI 网络、模块与审计页面对齐的 Spring Shell 专用命令。
 *
 * `api` 命令仍作为全部 `/api/` 接口的兜底入口。
 */
@ShellComponent
class OperationsShellCommands(
    private val operationsCenterService: AluerOperationsCenterService,
    private val networkThreatFusionService: NetworkThreatFusionService,
    private val objectMapper: ObjectMapper,
) {
    // ─── 网络 ──────────────────────────────────────────

    @ShellMethod(key = ["network posture"], value = "查看网络威胁融合态势")
    fun networkPosture(): String = runCatching {
        pretty(networkThreatFusionService.getPosture())
    }.getOrElse { "读取网络态势失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["network offenders"], value = "列出高风险 IP（按风险分排序）")
    fun networkOffenders(
        @ShellOption(defaultValue = "10", help = "返回条数（1-200）") limit: Int = 10,
    ): String = runCatching {
        val safeLimit = limit.coerceIn(1, 200)
        val items = networkThreatFusionService.getTopRiskIPs(safeLimit)
        pretty(linkedMapOf("count" to items.size, "items" to items))
    }.getOrElse { "列出高风险 IP 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["network incidents"], value = "查看近期网络事件")
    fun networkIncidents(
        @ShellOption(defaultValue = "20", help = "返回条数（1-200）") limit: Int = 20,
    ): String = runCatching {
        val safeLimit = limit.coerceIn(1, 200)
        val items = networkThreatFusionService.getRecentIncidents(safeLimit)
        pretty(linkedMapOf("count" to items.size, "items" to items))
    }.getOrElse { "读取网络事件失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["network inspect"], value = "检查指定 IP 的风险、隔离与关联事件")
    fun networkInspect(@ShellOption(help = "目标 IP") ip: String): String = runCatching {
        val target = ip.trim()
        if (target.isEmpty()) return@runCatching "IP 不能为空"
        pretty(networkThreatFusionService.inspectIP(target))
    }.getOrElse { "检查 IP 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["network quarantine"], value = "隔离指定 IP（加入防火墙/威胁处置）")
    fun networkQuarantine(
        @ShellOption(help = "目标 IP") ip: String,
        @ShellOption(defaultValue = "cli", help = "操作者（写审计）") actor: String = "cli",
        @ShellOption(defaultValue = "Manual CLI quarantine", help = "原因") reason: String = "Manual CLI quarantine",
    ): String = runCatching {
        val target = ip.trim()
        if (target.isEmpty()) return@runCatching "IP 不能为空"
        pretty(networkThreatFusionService.quarantineIP(target, actor.trim().ifEmpty { "cli" }, reason.trim().ifEmpty { "Manual CLI quarantine" }))
    }.getOrElse { "隔离 IP 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["network release"], value = "解除指定 IP 隔离")
    fun networkRelease(
        @ShellOption(help = "目标 IP") ip: String,
        @ShellOption(defaultValue = "cli", help = "操作者（写审计）") actor: String = "cli",
        @ShellOption(defaultValue = "Manual CLI release", help = "原因") reason: String = "Manual CLI release",
    ): String = runCatching {
        val target = ip.trim()
        if (target.isEmpty()) return@runCatching "IP 不能为空"
        pretty(networkThreatFusionService.releaseIP(target, actor.trim().ifEmpty { "cli" }, reason.trim().ifEmpty { "Manual CLI release" }))
    }.getOrElse { "解除隔离失败：${it.message ?: it.javaClass.simpleName}" }

    // ─── 模块与审计 ────────────────────────────────────

    @ShellMethod(key = ["module", "module list"], value = "列出 Aluer 模块目录（Mirage Shield、内核与扩展模块）")
    fun modules(): String = runCatching {
        pretty(operationsCenterService.buildModuleCatalog())
    }.getOrElse { "读取模块目录失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["module show"], value = "按模块 ID/名称筛选模块目录")
    fun moduleShow(@ShellOption(help = "模块 ID 或名称关键字") name: String): String = runCatching {
        val needle = name.trim()
        if (needle.isEmpty()) return@runCatching "模块关键字不能为空"
        val all = operationsCenterService.buildModuleCatalog()
        val matched = all.filter { item ->
            item.values.any { value -> value?.toString()?.contains(needle, ignoreCase = true) == true }
        }
        pretty(linkedMapOf("query" to needle, "count" to matched.size, "items" to matched))
    }.getOrElse { "查询模块失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["audit", "audit list"], value = "查看近期审计事件")
    fun audit(
        @ShellOption(defaultValue = "20", help = "返回条数（4-200）") limit: Int = 20,
    ): String = runCatching {
        pretty(operationsCenterService.buildAuditFeed(limit.coerceIn(4, 200)))
    }.getOrElse { "读取审计事件失败：${it.message ?: it.javaClass.simpleName}" }

    private fun pretty(value: Any?): String =
        objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value)
}
