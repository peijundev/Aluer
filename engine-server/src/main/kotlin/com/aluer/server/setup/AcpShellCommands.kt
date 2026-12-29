package com.aluer.server.setup

import com.aluer.env.SecretRedactor
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.server.acp.AcpEngineService
import com.aluer.server.acp.AcpIntegrationService
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption

/**
 * 与桌面端 ACP 页面等价的 Spring Shell 命令：
 * 系统 Agent 检测与一键连接、Profile 管理、Agent 启停与 Prompt 调用。
 */
@ShellComponent
class AcpShellCommands(
    private val acpEngineService: AcpEngineService,
    private val acpIntegrationService: AcpIntegrationService,
    private val objectMapper: ObjectMapper,
) {
    private val redactor = SecretRedactor()
    private val profileJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @ShellMethod(key = ["acp integrations"], value = "检测本机 Claude Code / Codex 及 ACP 适配器（一键连接可用性）")
    fun integrations(): String = runCatching {
        val items = acpIntegrationService.listIntegrations()
        if (items.isEmpty()) return@runCatching "未检测到可用的系统 Agent"
        buildString {
            appendLine("系统 ACP Agent 集成：")
            items.forEach { item ->
                appendLine("  ${item["displayName"]} (${item["kind"]})")
                appendLine("    CLI: ${item["cliName"]} · installed=${item["cliInstalled"]} · version=${item["cliVersion"] ?: "-"}")
                appendLine("    Adapter: installed=${item["adapterInstalled"]} · path=${item["adapterPath"] ?: "-"}")
                appendLine("    npx: installed=${item["npxInstalled"]} · launchMode=${item["launchMode"]}")
                appendLine("    command: ${item["command"]} ${(item["args"] as? List<*>)?.joinToString(" ").orEmpty()}".trimEnd())
                appendLine("    ready=${item["ready"]} · hint=${item["hint"]}")
            }
        }.trimEnd()
    }.getOrElse { "检测系统 Agent 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp connect"], value = "一键连接并启动系统 ACP Agent（CLAUDE_CODE 或 CODEX）")
    fun connect(
        @ShellOption(help = "CLAUDE_CODE 或 CODEX") kind: String,
        @ShellOption(defaultValue = "READ_ONLY", help = "权限模式：READ_ONLY / WORKSPACE_WRITE / FULL_ACCESS") permissionMode: String = "READ_ONLY",
        @ShellOption(defaultValue = "", help = "工作目录（留空使用已有 Profile 或当前目录）") workspaceDir: String = "",
        @ShellOption(defaultValue = "", help = "目标 Profile ID（默认 system-agents）") profileId: String = "",
        @ShellOption(defaultValue = "", help = "目标 Agent ID（默认 claude-code / codex）") agentId: String = "",
    ): String = runCatching {
        val result = acpIntegrationService.quickConnect(
            kind = kind,
            permissionMode = permissionMode,
            workspaceDir = workspaceDir.trim().takeIf { it.isNotEmpty() },
            profileId = profileId.trim().takeIf { it.isNotEmpty() },
            agentId = agentId.trim().takeIf { it.isNotEmpty() },
        )
        buildString {
            appendLine("系统 ACP Agent 已连接并启动：")
            appendLine("  kind: ${result["kind"]} (${result["displayName"]})")
            appendLine("  profile: ${result["profileId"]}  agent: ${result["agentId"]}")
            appendLine("  launchMode: ${result["launchMode"]}  command: ${result["command"]}")
            appendLine("  状态: ${compact(result["agent"])}")
        }.trimEnd()
    }.getOrElse { "一键连接失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp profiles"], value = "列出 Environment Profiles（密钥已脱敏）")
    fun profiles(): String = runCatching {
        val items = acpEngineService.listProfiles().map { redactor.redactProfile(it) }
        if (items.isEmpty()) return@runCatching "暂无 Environment Profile"
        buildString {
            appendLine("Environment Profiles（${items.size} 个）：")
            items.forEach { profile ->
                appendLine("  ${profile.id} · ${profile.name.ifBlank { "-" }} · agents=${profile.acpAgents.joinToString(",") { it.id }.ifBlank { "无" }}")
            }
            appendLine()
            append(profileJson.encodeToString(ListSerializer(EnvironmentProfile.serializer()), items))
        }.trimEnd()
    }.getOrElse { "列出 Profile 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp profile"], value = "查看指定 Environment Profile（JSON，密钥已脱敏）")
    fun profile(@ShellOption(help = "Profile ID") profileId: String): String = runCatching {
        val profile = acpEngineService.loadProfile(profileId)
            ?: return@runCatching "未找到 Environment Profile: $profileId"
        profileJson.encodeToString(EnvironmentProfile.serializer(), redactor.redactProfile(profile))
    }.getOrElse { "读取 Profile 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp profile-save"], value = "保存 Environment Profile（传入 JSON，字段同 EnvironmentProfile）")
    fun saveProfile(@ShellOption(help = "Profile JSON，如 {\"id\":\"my-env\",\"name\":\"My Env\"}") rawJson: String): String = runCatching {
        val profile = profileJson.decodeFromString(EnvironmentProfile.serializer(), rawJson)
        if (profile.id.isBlank()) throw IllegalArgumentException("Profile id 不能为空")
        val saved = acpEngineService.saveProfile(profile)
        "已保存 Profile ${saved.id}（${saved.name}）"
    }.getOrElse { "保存 Profile 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp profile-delete"], value = "删除用户级 Environment Profile")
    fun deleteProfile(@ShellOption(help = "Profile ID") profileId: String): String = runCatching {
        if (acpEngineService.deleteProfile(profileId)) "已删除 Profile $profileId"
        else "未找到 Environment Profile: $profileId"
    }.getOrElse { "删除 Profile 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp agents"], value = "列出 ACP Agent 及其运行状态")
    fun agents(): String = runCatching {
        val agents = acpEngineService.listAgents()
        buildString {
            appendLine("ACP Agent（运行中 ${acpEngineService.runningAgentCount()}/${agents.size}）：")
            if (agents.isEmpty()) appendLine("  （无）")
            agents.forEach { agent ->
                appendLine(
                    "  ${agent["agentId"]} · profile=${agent["profileId"]} · running=${agent["running"]}" +
                        " · mode=${agent["permissionMode"]} · session=${agent["sessionId"] ?: "-"}" +
                        (agent["lastError"]?.let { " · lastError=$it" } ?: ""),
                )
            }
        }.trimEnd()
    }.getOrElse { "列出 ACP Agent 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp agent-start"], value = "启动指定 Profile 中的 ACP Agent")
    fun startAgent(
        @ShellOption(help = "Profile ID") profileId: String,
        @ShellOption(help = "Agent ID") agentId: String,
    ): String = runCatching {
        val status = acpEngineService.startAgent(profileId, agentId)
        "ACP Agent 已启动：${compact(status)}"
    }.getOrElse { "启动 ACP Agent 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp agent-stop"], value = "停止运行中的 ACP Agent")
    fun stopAgent(@ShellOption(help = "Agent ID") agentId: String): String = runCatching {
        if (acpEngineService.stopAgent(agentId)) "已停止 ACP Agent $agentId"
        else "ACP Agent 未运行: $agentId"
    }.getOrElse { "停止 ACP Agent 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["acp prompt"], value = "向 ACP Agent 发送 Prompt 并等待回复")
    fun prompt(
        @ShellOption(help = "Agent ID") agentId: String,
        @ShellOption(help = "Prompt 文本（含空格请加引号）") prompt: String,
        @ShellOption(defaultValue = "45", help = "超时秒数（5-600）") timeoutSeconds: Long = 45,
    ): String = runCatching {
        val outcome = acpEngineService.runPrompt(agentId, prompt, timeoutSeconds)
        buildString {
            appendLine("Agent: ${outcome.agentId}  session: ${outcome.sessionId}  stopReason: ${outcome.stopReason}")
            appendLine("events=${outcome.eventCount} toolCalls=${outcome.toolCallCount}")
            appendLine("----------------------------------------")
            append(outcome.text.ifBlank { "（空回复）" })
        }.trimEnd()
    }.getOrElse { "ACP Prompt 失败：${it.message ?: it.javaClass.simpleName}" }

    private fun compact(value: Any?): String = runCatching {
        objectMapper.writeValueAsString(value)
    }.getOrDefault(value?.toString() ?: "-")
}
