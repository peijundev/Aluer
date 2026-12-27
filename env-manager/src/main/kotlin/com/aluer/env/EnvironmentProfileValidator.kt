package com.aluer.env

import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.HookBinding
import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.McpTransport
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Profile 校验结果。
 *
 * @property errors 阻止 Profile 使用的致命问题
 * @property warnings 不阻塞使用但建议修正的问题（空名称、空版本等）
 */
data class ProfileValidationResult(
    val errors: List<String>,
    val warnings: List<String>
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Environment Profile 结构校验器。
 *
 * WHY：Profile 通常由人工手写 YAML 或在 UI 中编辑，字段间存在若干一致性约束（例如认证方式
 * 非 NONE 时必须提供 tokenRef、STDIO 类型 MCP 必须有 command、Hook 必须绑定到已存在的
 * ACP Agent）。在真正解析环境变量或启动 Agent 之前先做纯结构校验，可以一次性把所有配置问题
 * 反馈给用户，而不是在运行到一半时失败。
 *
 * 设计原则：
 * - 只做静态校验（不访问文件系统/网络），文件存在性交给 WorkspaceContextLoader、
 *   MinecraftEnvironmentLoader 与就绪检查；
 * - 凭据引用字段（tokenRef / passwordRef）必须是合法环境变量名，防止用户把明文令牌直接填进去
 *   （例如填成 `Bearer sk-xxx` 会被拒绝）。
 */
class EnvironmentProfileValidator {

    companion object {
        /** 与 EnvironmentProfileStore 一致的 Profile id 规则。 */
        private val PROFILE_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

        /** 合法环境变量名：字母/下划线开头，后续字母、数字、下划线。 */
        private val ENV_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

        /** 允许的 URL 协议：HTTP 控制面与 WebSocket 通道。 */
        private val ALLOWED_URL_SCHEMES = setOf("http", "https", "ws", "wss")
    }

    /** 校验 Profile 并返回错误/警告列表（均去重且保持发现顺序）。 */
    fun validate(profile: EnvironmentProfile): ProfileValidationResult {
        val errors = LinkedHashSet<String>()
        val warnings = LinkedHashSet<String>()

        validateIdentity(profile, errors, warnings)
        validateEngine(profile, errors, warnings)
        validateWorkspace(profile, errors, warnings)
        validateEnv(profile, errors, warnings)
        validateMcpServers(profile.mcpServers, errors, warnings)
        val agentIds = validateAcpAgents(profile.acpAgents, errors, warnings)
        validateMinecraft(profile, errors, warnings)
        validateHooks(profile.hooks, agentIds, errors, warnings)
        validateUi(profile, errors, warnings)

        return ProfileValidationResult(errors = errors.toList(), warnings = warnings.toList())
    }

    /** 校验 id / name / description / version 等基础标识信息。 */
    private fun validateIdentity(
        profile: EnvironmentProfile,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        if (profile.id.isBlank()) {
            errors.add("Profile id 不能为空")
        } else if (!PROFILE_ID_REGEX.matches(profile.id)) {
            errors.add("Profile id 不合法：'${profile.id}'，只允许字母数字开头并包含字母数字、点、下划线、连字符（最长 128 字符）")
        }
        if (profile.name.isBlank()) warnings.add("Profile name 为空，建议填写可读名称")
        if (profile.version.isBlank()) warnings.add("Profile version 为空")
    }

    /** 校验引擎地址、认证方式与 token 引用名。 */
    private fun validateEngine(
        profile: EnvironmentProfile,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val engine = profile.engine
        validateUrl(engine.baseUrl, "engine.baseUrl", errors)

        val tokenRef = engine.tokenRef.trim()
        if (engine.authMode != EngineAuthMode.NONE && tokenRef.isEmpty()) {
            errors.add("engine.authMode=${engine.authMode.name} 时必须配置 engine.tokenRef（环境变量名，而非令牌明文）")
        }
        if (tokenRef.isNotEmpty() && !ENV_NAME_REGEX.matches(tokenRef)) {
            // 防止把 `Bearer sk-xxx` 之类的明文令牌直接写进 tokenRef 字段。
            errors.add("engine.tokenRef 必须是合法的环境变量名（字母/下划线开头，仅含字母数字下划线）：'${engine.tokenRef}'")
        }
        if (engine.timeoutSeconds <= 0) {
            errors.add("engine.timeoutSeconds 必须为正整数，实际为 ${engine.timeoutSeconds}")
        }
    }

    /** 校验工作区 cwd 与附加目录的静态合法性（绝对路径、路径语法）。 */
    private fun validateWorkspace(
        profile: EnvironmentProfile,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val workspace = profile.workspaces
        val cwdRaw = workspace.cwd.trim()
        if (cwdRaw.isEmpty()) {
            errors.add("workspaces.cwd 未配置（必须为绝对路径）")
        } else {
            val path = parsePath(cwdRaw, "workspaces.cwd", errors)
            if (path != null && !path.isAbsolute) {
                errors.add("workspaces.cwd 必须为绝对路径：$cwdRaw")
            }
        }
        for ((index, raw) in workspace.additionalDirectories.withIndex()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                errors.add("workspaces.additionalDirectories[$index] 为空")
                continue
            }
            val path = parsePath(trimmed, "workspaces.additionalDirectories[$index]", errors)
            if (path != null && !path.isAbsolute) {
                errors.add("workspaces.additionalDirectories[$index] 必须为绝对路径：$trimmed")
            }
        }
        if (workspace.ruleFiles.any { it.isBlank() }) {
            warnings.add("workspaces.ruleFiles 包含空白项，将被忽略")
        }
    }

    /** 校验 dotenv 路径、内联变量键名与 secretRefs。 */
    private fun validateEnv(
        profile: EnvironmentProfile,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val env = profile.env
        for ((index, raw) in env.dotenvFiles.withIndex()) {
            if (raw.isBlank()) {
                warnings.add("env.dotenvFiles[$index] 为空白，将被忽略")
            }
        }
        for (key in env.vars.keys) {
            if (key.isBlank()) {
                errors.add("env.vars 包含空白变量名")
            }
        }
        for ((index, ref) in env.secretRefs.withIndex()) {
            val trimmed = ref.trim()
            if (trimmed.isEmpty()) {
                warnings.add("env.secretRefs[$index] 为空白，将被忽略")
            } else if (!ENV_NAME_REGEX.matches(trimmed)) {
                warnings.add("env.secretRefs[$index] 不是标准环境变量名：'$ref'")
            }
        }
    }

    /** 校验 MCP 服务器：名称唯一、按 transport 检查 command/url、env 键非空。 */
    private fun validateMcpServers(
        servers: List<McpServerConfig>,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val names = mutableSetOf<String>()
        for ((index, server) in servers.withIndex()) {
            val label = "mcpServers[$index]" + if (server.name.isNotBlank()) "(${server.name})" else ""
            if (server.name.isBlank()) {
                errors.add("$label.name 不能为空")
            } else if (!names.add(server.name.trim())) {
                errors.add("MCP 服务器名称重复：${server.name}")
            }
            when (server.transport) {
                McpTransport.STDIO -> {
                    if (server.command.isBlank()) {
                        errors.add("$label 使用 STDIO 传输时必须配置 command")
                    }
                    if (server.url.isNotBlank()) {
                        warnings.add("$label 使用 STDIO 传输但配置了 url，url 将被忽略")
                    }
                }
                McpTransport.SSE, McpTransport.HTTP -> {
                    if (server.url.isBlank()) {
                        errors.add("$label 使用 ${server.transport.name} 传输时必须配置 url")
                    } else {
                        validateUrl(server.url, "$label.url", errors)
                    }
                }
            }
            for (key in server.env.keys) {
                if (key.isBlank()) errors.add("$label.env 包含空白变量名")
            }
        }
    }

    /** 校验 ACP Agent：id 唯一非空、effectiveCommand 非空、路径语法合法；返回全部合法/已声明 id 集合。 */
    private fun validateAcpAgents(
        agents: List<AcpAgentConfig>,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ): Set<String> {
        val ids = LinkedHashSet<String>()
        for ((index, agent) in agents.withIndex()) {
            val label = "acpAgents[$index]" + if (agent.id.isNotBlank()) "(${agent.id})" else ""
            if (agent.id.isBlank()) {
                errors.add("$label.id 不能为空")
            } else if (!ids.add(agent.id.trim())) {
                errors.add("ACP Agent id 重复：${agent.id}")
            }
            if (agent.name.isBlank()) {
                warnings.add("$label.name 为空，将使用 id 作为展示名")
            }
            // 预设命令回退：CLAUDE_CODE/CODEX 允许省略 command，CUSTOM 必须显式配置。
            if (agent.effectiveCommand().isBlank()) {
                errors.add("$label 缺少 command（CUSTOM 预设必须显式配置可执行文件）")
            }
            val cwd = agent.cwd.trim()
            if (cwd.isNotEmpty()) {
                parsePath(cwd, "$label.cwd", errors)
            }
            for (key in agent.envVars.keys) {
                if (key.isBlank()) errors.add("$label.envVars 包含空白变量名")
            }
        }
        return ids
    }

    /** 校验 Minecraft 配置：serverDir 绝对路径、端口范围、RCON 密码引用名。 */
    private fun validateMinecraft(
        profile: EnvironmentProfile,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val minecraft = profile.minecraft
        val serverDir = minecraft.serverDir.trim()
        if (serverDir.isEmpty()) {
            errors.add("minecraft.serverDir 未配置（必须为绝对路径）")
        } else {
            val path = parsePath(serverDir, "minecraft.serverDir", errors)
            if (path != null && !path.isAbsolute) {
                errors.add("minecraft.serverDir 必须为绝对路径：$serverDir")
            }
        }
        if (minecraft.port !in 1..65535) {
            errors.add("minecraft.port 必须在 1..65535 范围内，实际为 ${minecraft.port}")
        }
        if (minecraft.rcon.port !in 1..65535) {
            errors.add("minecraft.rcon.port 必须在 1..65535 范围内，实际为 ${minecraft.rcon.port}")
        }
        val passwordRef = minecraft.rcon.passwordRef.trim()
        if (passwordRef.isNotEmpty() && !ENV_NAME_REGEX.matches(passwordRef)) {
            errors.add("minecraft.rcon.passwordRef 必须是合法的环境变量名：'${minecraft.rcon.passwordRef}'")
        }
        if (minecraft.pluginsDir.isBlank()) warnings.add("minecraft.pluginsDir 为空，扫描时回退为 plugins")
        if (minecraft.logPath.isBlank()) warnings.add("minecraft.logPath 为空，扫描时回退为 logs/latest.log")
        if (minecraft.worldDirs.isEmpty()) warnings.add("minecraft.worldDirs 为空，将不会检查任何世界目录")
        if (minecraft.worldDirs.any { it.isBlank() }) warnings.add("minecraft.worldDirs 包含空白项")
    }

    /** 校验 Hook 绑定：id 唯一非空、hookPoint 非空、agentId 引用已声明的 ACP Agent。 */
    private fun validateHooks(
        hooks: List<HookBinding>,
        agentIds: Set<String>,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        val ids = mutableSetOf<String>()
        for ((index, hook) in hooks.withIndex()) {
            val label = "hooks[$index]" + if (hook.id.isNotBlank()) "(${hook.id})" else ""
            if (hook.id.isBlank()) {
                errors.add("$label.id 不能为空")
            } else if (!ids.add(hook.id.trim())) {
                errors.add("Hook id 重复：${hook.id}")
            }
            if (hook.hookPoint.isBlank()) {
                errors.add("$label.hookPoint 不能为空")
            }
            if (hook.agentId.isBlank()) {
                errors.add("$label.agentId 不能为空")
            } else if (hook.agentId.trim() !in agentIds) {
                // 已禁用的 Hook 不参与运行，引用缺失的 Agent 只提示不阻塞就绪；启用的 Hook 必须能解析到目标。
                if (hook.enabled) {
                    errors.add("$label 引用了不存在的 ACP Agent：${hook.agentId}")
                } else {
                    warnings.add("$label 已禁用，但引用了不存在的 ACP Agent：${hook.agentId}")
                }
            }
            if (!hook.enabled) {
                warnings.add("$label 处于禁用状态")
            }
        }
    }

    /** 校验 UI 偏好：刷新间隔必须为正，主题/密度非空。 */
    private fun validateUi(
        profile: EnvironmentProfile,
        errors: MutableSet<String>,
        warnings: MutableSet<String>
    ) {
        if (profile.ui.theme.isBlank()) warnings.add("ui.theme 为空")
        if (profile.ui.density.isBlank()) warnings.add("ui.density 为空")
        if (profile.ui.refreshIntervalSeconds <= 0) {
            warnings.add("ui.refreshIntervalSeconds 应大于 0，实际为 ${profile.ui.refreshIntervalSeconds}")
        }
    }

    /** 校验 URL 语法与协议（http/https/ws/wss）并要求存在主机名。 */
    private fun validateUrl(raw: String, fieldName: String, errors: MutableSet<String>) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            errors.add("$fieldName 不能为空")
            return
        }
        val uri = try {
            URI(trimmed)
        } catch (ex: URISyntaxException) {
            errors.add("$fieldName 不是合法 URL：$trimmed（${ex.message}）")
            return
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme !in ALLOWED_URL_SCHEMES) {
            errors.add("$fieldName 必须使用 http/https/ws/wss 协议：$trimmed")
            return
        }
        if (uri.host.isNullOrBlank()) {
            errors.add("$fieldName 缺少主机名：$trimmed")
        }
    }

    /** 解析路径并把 InvalidPathException 转为可读错误信息。 */
    private fun parsePath(raw: String, fieldName: String, errors: MutableSet<String>): Path? {
        return try {
            Path.of(raw)
        } catch (ex: InvalidPathException) {
            errors.add("$fieldName 路径非法：$raw（${ex.message}）")
            null
        }
    }
}
