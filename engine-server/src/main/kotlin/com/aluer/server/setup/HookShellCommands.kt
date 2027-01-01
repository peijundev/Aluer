package com.aluer.server.setup

import com.aluer.hooks.HookDefinition
import com.aluer.hooks.HookMode
import com.aluer.hooks.HookPoint
import com.aluer.hooks.HookPolicy
import com.aluer.server.hooks.HookService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption
import java.util.UUID

/**
 * 与桌面端/Web Hooks 页面等价的 Spring Shell 命令（列表、创建、更新、历史、测试、删除）。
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

    @ShellMethod(key = ["hook create"], value = "创建 ACP Hook 定义（策略默认 SUGGEST_ONLY）")
    fun create(
        @ShellOption(help = "触发点：alert.analyze / health.report / autonomy.plan / alert.autoAction / custom.ask / diagnostics.test") point: String,
        @ShellOption(defaultValue = "", help = "Hook ID（留空自动生成）") id: String = "",
        @ShellOption(defaultValue = "", help = "展示名称（留空使用触发点标题）") name: String = "",
        @ShellOption(defaultValue = "", help = "绑定 ACP Agent ID") agentId: String = "",
        @ShellOption(defaultValue = "", help = "提示模板（留空使用默认模板）") promptTemplate: String = "",
        @ShellOption(defaultValue = "", help = "说明") description: String = "",
        @ShellOption(defaultValue = "true", help = "是否启用：true/false") enabled: String = "true",
        @ShellOption(defaultValue = "SUGGEST_ONLY", help = "策略模式：SUGGEST_ONLY / AUTO_APPLY") mode: String = "SUGGEST_ONLY",
        @ShellOption(defaultValue = "0.88", help = "自动执行最低置信度（0.0-1.0）") minConfidence: Double = 0.88,
        @ShellOption(defaultValue = "high", help = "自动执行最低严重级别：info/low/medium/high/critical") minSeverity: String = "high",
        @ShellOption(defaultValue = "45", help = "单次调用超时秒数（5-600）") timeoutSeconds: Long = 45,
        @ShellOption(defaultValue = "30", help = "冷却秒数（0-3600）") cooldownSeconds: Long = 30,
        @ShellOption(defaultValue = "2", help = "最大并发运行数（1-16）") maxConcurrentRuns: Int = 2,
    ): String = runCatching {
        val resolvedPoint = resolvePoint(point)
        val resolvedMode = resolveMode(mode)
        val resolvedId = id.trim().ifEmpty { "hook-${UUID.randomUUID().toString().take(8)}" }
        val definition = HookDefinition(
            id = resolvedId,
            name = name.trim().ifEmpty { resolvedPoint.title },
            point = resolvedPoint,
            enabled = parseBoolean(enabled, "enabled"),
            agentId = agentId.trim(),
            promptTemplate = promptTemplate,
            policy = HookPolicy(
                mode = resolvedMode,
                minConfidenceForAutoApply = minConfidence,
                minSeverityForAutoApply = minSeverity.trim().lowercase(),
                timeoutSeconds = timeoutSeconds,
                cooldownSeconds = cooldownSeconds,
                maxConcurrentRuns = maxConcurrentRuns,
            ),
            description = description.trim(),
        )
        val saved = hookService.saveDefinition(definition)
        "已创建 Hook ${saved.id}（${saved.name}，触发点 ${saved.point.id}，模式 ${saved.policy.mode}）"
    }.getOrElse { "创建 Hook 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["hook update"], value = "更新 ACP Hook 定义（留空字段保持原值；agent-id 传 - 可清空）")
    fun update(
        @ShellOption(help = "Hook ID") id: String,
        @ShellOption(defaultValue = "", help = "新名称（留空不变）") name: String = "",
        @ShellOption(defaultValue = "", help = "新触发点（留空不变）") point: String = "",
        @ShellOption(defaultValue = "", help = "绑定 ACP Agent ID（留空不变；传 - 清空）") agentId: String = "",
        @ShellOption(defaultValue = "", help = "提示模板（留空不变；传 - 清空为默认模板）") promptTemplate: String = "",
        @ShellOption(defaultValue = "", help = "说明（留空不变；传 - 清空）") description: String = "",
        @ShellOption(defaultValue = "", help = "是否启用：true/false（留空不变）") enabled: String = "",
        @ShellOption(defaultValue = "", help = "策略模式：SUGGEST_ONLY/AUTO_APPLY（留空不变）") mode: String = "",
        @ShellOption(defaultValue = "-1", help = "自动执行最低置信度（0.0-1.0；-1 保持不变）") minConfidence: Double = -1.0,
        @ShellOption(defaultValue = "", help = "自动执行最低严重级别（留空不变）") minSeverity: String = "",
        @ShellOption(defaultValue = "-1", help = "超时秒数（5-600；-1 保持不变）") timeoutSeconds: Long = -1,
        @ShellOption(defaultValue = "-1", help = "冷却秒数（0-3600；-1 保持不变）") cooldownSeconds: Long = -1,
        @ShellOption(defaultValue = "-1", help = "最大并发（1-16；-1 保持不变）") maxConcurrentRuns: Int = -1,
    ): String = runCatching {
        val existing = hookService.getDefinition(id.trim())
            ?: throw IllegalArgumentException("未找到 Hook: $id")
        val updated = existing.copy(
            name = name.trim().ifEmpty { existing.name },
            point = if (point.isBlank()) existing.point else resolvePoint(point),
            enabled = if (enabled.isBlank()) existing.enabled else parseBoolean(enabled, "enabled"),
            agentId = when {
                agentId.isBlank() -> existing.agentId
                agentId.trim() == "-" -> ""
                else -> agentId.trim()
            },
            promptTemplate = when {
                promptTemplate.isBlank() -> existing.promptTemplate
                promptTemplate.trim() == "-" -> ""
                else -> promptTemplate
            },
            description = when {
                description.isBlank() -> existing.description
                description.trim() == "-" -> ""
                else -> description.trim()
            },
            policy = existing.policy.copy(
                mode = if (mode.isBlank()) existing.policy.mode else resolveMode(mode),
                minConfidenceForAutoApply = if (minConfidence >= 0) minConfidence else existing.policy.minConfidenceForAutoApply,
                minSeverityForAutoApply = minSeverity.trim().lowercase().ifEmpty { existing.policy.minSeverityForAutoApply },
                timeoutSeconds = if (timeoutSeconds >= 0) timeoutSeconds else existing.policy.timeoutSeconds,
                cooldownSeconds = if (cooldownSeconds >= 0) cooldownSeconds else existing.policy.cooldownSeconds,
                maxConcurrentRuns = if (maxConcurrentRuns >= 0) maxConcurrentRuns else existing.policy.maxConcurrentRuns,
            ),
        )
        val saved = hookService.saveDefinition(updated)
        "已更新 Hook ${saved.id}（${saved.name}，触发点 ${saved.point.id}，启用=${saved.enabled}，模式 ${saved.policy.mode}）"
    }.getOrElse { "更新 Hook 失败：${it.message ?: it.javaClass.simpleName}" }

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

    private fun resolvePoint(raw: String): HookPoint =
        HookPoint.fromId(raw.trim()) ?: throw IllegalArgumentException(
            "未知 Hook 触发点: $raw（可选：${HookPoint.entries.joinToString(" / ") { it.id }}）",
        )

    private fun resolveMode(raw: String): HookMode =
        HookMode.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("未知策略模式: $raw（可选：${HookMode.entries.joinToString(" / ")}）")

    private fun parseBoolean(raw: String, name: String): Boolean = when (raw.trim().lowercase()) {
        "true", "1", "yes", "on", "enable", "enabled" -> true
        "false", "0", "no", "off", "disable", "disabled" -> false
        else -> throw IllegalArgumentException("$name 必须为 true/false")
    }
}
