package com.aluer.server.setup

import com.aluer.server.hooks.HookService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption

/**
 * 与桌面端/Web Hooks 页面等价的 Spring Shell 命令（列表、历史、测试、删除）。
 * 新增或修改 Hook 定义可复用通用 `api POST /api/hooks` / `api PUT /api/hooks/{id}` 命令。
 */
@ShellComponent
class HookShellCommands(
    private val hookService: HookService,
    private val objectMapper: ObjectMapper,
) {
    @ShellMethod(key = ["hook list"], value = "列出全部 ACP Hook 定义与启用状态")
    fun list(): String = runCatching {
        val definitions = hookService.listDefinitions()
        val payload = linkedMapOf(
            "status" to hookService.statusSummary(),
            "items" to definitions,
        )
        objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload)
    }.getOrElse { "列出 Hook 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["hook history"], value = "查看近期 Hook 运行历史")
    fun history(@ShellOption(defaultValue = "20", help = "返回条数") limit: Int = 20): String = runCatching {
        val runs = hookService.recentRuns(limit.coerceIn(1, 200))
        if (runs.isEmpty()) return@runCatching "暂无 Hook 运行历史"
        runs.joinToString("\n") { record ->
            "${record.id.take(8)} hook=${record.hookId} point=${record.point.id} agent=${record.agentId} " +
                "success=${record.success} durationMs=${record.durationMs}" +
                (record.error?.takeIf { it.isNotBlank() }?.let { " error=$it" } ?: "") +
                (record.skippedReason?.takeIf { it.isNotBlank() }?.let { " skipped=$it" } ?: "")
        }
    }.getOrElse { "读取 Hook 历史失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["hook test"], value = "测试触发指定 Hook（绑定 ACP Agent 执行）")
    fun test(@ShellOption(help = "Hook ID") id: String): String = runCatching {
        val record = hookService.testHook(id)
        buildString {
            appendLine("Hook 测试: hook=${record.hookId} success=${record.success} durationMs=${record.durationMs}")
            record.error?.takeIf { it.isNotBlank() }?.let { appendLine("error: $it") }
            record.skippedReason?.takeIf { it.isNotBlank() }?.let { appendLine("skipped: $it") }
            record.rawResponse?.takeIf { it.isNotBlank() }?.let { appendLine("rawResponse: ${it.take(2000)}") }
        }.trimEnd()
    }.getOrElse { "测试 Hook 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["hook delete"], value = "删除指定 ACP Hook 定义")
    fun delete(@ShellOption(help = "Hook ID") id: String): String = runCatching {
        if (hookService.deleteDefinition(id)) "已删除 Hook $id" else "未找到 Hook: $id"
    }.getOrElse { "删除 Hook 失败：${it.message ?: it.javaClass.simpleName}" }
}
