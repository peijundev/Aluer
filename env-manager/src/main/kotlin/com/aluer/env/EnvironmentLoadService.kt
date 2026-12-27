package com.aluer.env

import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EnvironmentProfile

/** 就绪检查项状态。 */
enum class CheckStatus {
    /** 该项已就绪。 */
    READY,
    /** 该项存在非阻塞问题或尚未配置，但不影响整体使用（例如未配置 Hook）。 */
    WARNING,
    /** 该项存在阻塞问题，环境未就绪。 */
    ERROR
}

/**
 * 单项就绪检查结果。
 *
 * @property id 稳定的检查项标识（engine / minecraft-server / agent / acp-agent / workspace / hook）
 * @property label 人类可读名称
 * @property status 检查状态
 * @property reason 状态原因说明（面向用户，中文）
 * @property details 附加结构化信息（如 JAR 路径、端口、SHA-256），均为非敏感数据
 */
data class ReadinessCheck(
    val id: String,
    val label: String,
    val status: CheckStatus,
    val reason: String,
    val details: Map<String, String> = emptyMap()
)

/**
 * 就绪检查清单。
 *
 * WHY：把六类检查收敛为统一列表，整体是否就绪只取决于是否出现 ERROR；
 * WARNING（如未配置 Hook / 未配置 ACP Agent）不影响可用性但需要提示用户。
 */
data class ReadinessReport(
    val checks: List<ReadinessCheck>
) {
    /** 没有任何 ERROR 项即视为就绪。 */
    val ready: Boolean get() = checks.none { it.status == CheckStatus.ERROR }

    /** 按 id 查找检查项。 */
    fun check(id: String): ReadinessCheck? = checks.firstOrNull { it.id == id }
}

/** 就绪检查项 id 常量，避免测试与调用方硬编码字符串。 */
object ReadinessCheckIds {
    const val ENGINE = "engine"
    const val MINECRAFT_SERVER = "minecraft-server"
    const val AGENT = "agent"
    const val ACP_AGENT = "acp-agent"
    const val WORKSPACE = "workspace"
    const val HOOK = "hook"
}

/**
 * 环境载入结果。
 *
 * WHY：
 * - 保留原始 [profile] 供调用方继续读取配置，但覆写 [toString] 避免调试打印泄露明文变量；
 * - [environment] 同时提供明文注入 Map 与脱敏视图（其自身 toString 也已脱敏）；
 * - [redactedEnvironment] 是脱敏后的环境变量，可直接用于展示/日志；
 * - [sessionContext] 为 ACP session/new 所需上下文，工作区校验失败时为 null。
 */
data class EnvironmentLoadResult(
    val profile: EnvironmentProfile,
    val validation: ProfileValidationResult,
    val environment: ResolvedEnvironment,
    /** 脱敏后的环境变量视图（可直接用于日志/UI）。 */
    val redactedEnvironment: Map<String, String>,
    val workspace: WorkspaceContext,
    val sessionContext: AcpSessionContext?,
    val minecraft: MinecraftServerSnapshot,
    val readiness: ReadinessReport,
    val errors: List<String>,
    val warnings: List<String>
) {
    /** 整体是否就绪：无任何错误且就绪清单无 ERROR。 */
    val ready: Boolean get() = errors.isEmpty() && readiness.ready

    /** 返回注入子进程/引擎使用的明文环境变量（注意：不应写入日志）。 */
    fun injectionEnvironment(): Map<String, String> = environment.toInjectionMap()

    /**
     * 安全字符串表示：不包含 Profile 内联明文或注入用明文环境变量。
     * WHY：data class 默认 toString 会把 profile 与 environment 全部展开，存在凭据泄露风险。
     */
    override fun toString(): String =
        "EnvironmentLoadResult(ready=$ready, profileId=${profile.id}, " +
            "checks=${readiness.checks.map { "${it.id}:${it.status}" }}, " +
            "redactedEnvironment=$redactedEnvironment)"
}

/**
 * 环境载入编排服务。
 *
 * WHY：把一次完整的环境载入拆成有序流水线并统一收敛结果，调用方（引擎启动、桌面端、CLI）
 * 只需调用 [load] 就能得到：
 * 1. Profile 结构校验结果；
 * 2. 按优先级合并并脱敏的环境变量；
 * 3. 工作区校验结果与 ACP session/new 上下文；
 * 4. Minecraft 服务端目录只读快照；
 * 5. 六项就绪检查清单（引擎、Minecraft 服务端、Agent、ACP Agent、工作区、Hook）。
 *
 * 各阶段彼此独立、失败不抛异常（通过 validation/errors/warnings 体现在结果中），确保即使
 * Minecraft 目录暂时不可用，调用方仍能拿到环境变量、工作区上下文与明确的原因说明。
 */
class EnvironmentLoadService(
    private val validator: EnvironmentProfileValidator = EnvironmentProfileValidator(),
    private val resolver: EnvironmentVariableResolver = EnvironmentVariableResolver(),
    private val workspaceLoader: WorkspaceContextLoader = WorkspaceContextLoader(),
    private val minecraftLoader: MinecraftEnvironmentLoader = MinecraftEnvironmentLoader()
) {

    /**
     * 载入环境。
     *
     * @param profile 待载入的 Environment Profile
     * @param processEnvironment 进程环境（默认取当前 JVM 环境；测试可注入受控 Map）
     */
    fun load(
        profile: EnvironmentProfile,
        processEnvironment: Map<String, String> = System.getenv()
    ): EnvironmentLoadResult {
        // 1) 纯结构校验：尽早发现字段缺失/格式错误，后续步骤仍会继续以获得尽可能完整的上下文。
        val validation = validator.validate(profile)

        // 2) 解析环境变量（进程环境 < dotenv 文件顺序 < 内联 vars），并生成脱敏视图。
        val environment = resolver.resolve(profile, processEnvironment)

        // 3) 工作区校验 + 规则文件收集 + ACP 会话上下文。
        val workspace = workspaceLoader.load(profile)
        val sessionContext = workspace.toSessionContext()

        // 4) Minecraft 服务端目录只读快照。
        val minecraft = minecraftLoader.load(profile)

        // 5) 生成六项就绪检查清单。
        val checks = listOf(
            checkEngine(profile, validation),
            checkMinecraftServer(minecraft),
            checkAgent(minecraft),
            checkAcpAgents(profile, validation),
            checkWorkspace(workspace),
            checkHooks(profile, validation)
        )
        val readiness = ReadinessReport(checks)

        // 6) 汇总错误与警告（去重并保持顺序）。
        val errors = LinkedHashSet<String>()
        errors.addAll(validation.errors)
        errors.addAll(workspace.errors)
        for (check in checks.filter { it.status == CheckStatus.ERROR }) {
            errors.add("${check.label}：${check.reason}")
        }

        val warnings = LinkedHashSet<String>()
        warnings.addAll(validation.warnings)
        warnings.addAll(environment.warnings)
        warnings.addAll(workspace.warnings)
        warnings.addAll(minecraft.warnings)
        for (check in checks.filter { it.status == CheckStatus.WARNING }) {
            warnings.add("${check.label}：${check.reason}")
        }

        return EnvironmentLoadResult(
            profile = profile,
            validation = validation,
            environment = environment,
            redactedEnvironment = environment.redactedVariables,
            workspace = workspace,
            sessionContext = sessionContext,
            minecraft = minecraft,
            readiness = readiness,
            errors = errors.toList(),
            warnings = warnings.toList()
        )
    }

    /** 引擎检查：复用结构校验中 engine.* 的错误；无错误时 READY。 */
    private fun checkEngine(
        profile: EnvironmentProfile,
        validation: ProfileValidationResult
    ): ReadinessCheck {
        val engineErrors = validation.errors.filter { it.startsWith("engine.") }
        if (engineErrors.isNotEmpty()) {
            return ReadinessCheck(
                id = ReadinessCheckIds.ENGINE,
                label = "引擎",
                status = CheckStatus.ERROR,
                reason = engineErrors.joinToString("；"),
                details = mapOf("baseUrl" to profile.engine.baseUrl)
            )
        }
        val authDescription = when (profile.engine.authMode) {
            EngineAuthMode.NONE -> "无认证"
            else -> "${profile.engine.authMode.name}（tokenRef=${profile.engine.tokenRef}）"
        }
        return ReadinessCheck(
            id = ReadinessCheckIds.ENGINE,
            label = "引擎",
            status = CheckStatus.READY,
            reason = "引擎地址 ${profile.engine.baseUrl} 可用，认证方式：$authDescription",
            details = mapOf(
                "baseUrl" to profile.engine.baseUrl,
                "authMode" to profile.engine.authMode.name,
                "tokenRef" to profile.engine.tokenRef
            )
        )
    }

    /** Minecraft 服务端检查：目录存在且找到服务端 JAR 才算就绪。 */
    private fun checkMinecraftServer(snapshot: MinecraftServerSnapshot): ReadinessCheck {
        if (!snapshot.serverDirExists) {
            val detailReason = snapshot.warnings.firstOrNull()
            val reason = buildString {
                append("Minecraft 服务端目录不可用：${snapshot.serverDir}")
                if (detailReason != null) append("（$detailReason）")
            }
            return ReadinessCheck(
                id = ReadinessCheckIds.MINECRAFT_SERVER,
                label = "Minecraft 服务器",
                status = CheckStatus.ERROR,
                reason = reason,
                details = mapOf("serverDir" to snapshot.serverDir.toString())
            )
        }
        val serverJar = snapshot.selectedServerJar
        if (serverJar == null) {
            return ReadinessCheck(
                id = ReadinessCheckIds.MINECRAFT_SERVER,
                label = "Minecraft 服务器",
                status = CheckStatus.ERROR,
                reason = "服务端目录存在但未找到服务端 JAR 候选：${snapshot.serverDir}",
                details = mapOf("serverDir" to snapshot.serverDir.toString())
            )
        }
        val existingWorlds = snapshot.worldDirectories.count { it.exists }
        val logState = if (snapshot.latestLog != null) "已发现" else "未发现"
        return ReadinessCheck(
            id = ReadinessCheckIds.MINECRAFT_SERVER,
            label = "Minecraft 服务器",
            status = CheckStatus.READY,
            reason = "服务端 JAR ${serverJar.name}，端口 ${snapshot.port ?: "未知"}，" +
                "世界目录 $existingWorlds/${snapshot.worldDirectories.size}，日志$logState",
            details = mapOf(
                "serverDir" to snapshot.serverDir.toString(),
                "serverJar" to serverJar.path.toString(),
                "port" to (snapshot.port?.toString() ?: ""),
                "pluginCount" to snapshot.pluginJarCount.toString(),
                "worldCount" to snapshot.worldDirectories.size.toString(),
                "latestLog" to (snapshot.latestLog?.path?.toString() ?: "")
            )
        )
    }

    /** Agent 检查：插件目录存在且包含 serverguard-agent.jar 才算就绪。 */
    private fun checkAgent(snapshot: MinecraftServerSnapshot): ReadinessCheck {
        if (!snapshot.pluginsDirExists) {
            return ReadinessCheck(
                id = ReadinessCheckIds.AGENT,
                label = "Agent",
                status = CheckStatus.ERROR,
                reason = "插件目录不存在：${snapshot.pluginsDir}",
                details = mapOf("pluginsDir" to snapshot.pluginsDir.toString())
            )
        }
        val agent = snapshot.agentJar
        if (!agent.exists) {
            return ReadinessCheck(
                id = ReadinessCheckIds.AGENT,
                label = "Agent",
                status = CheckStatus.ERROR,
                reason = "插件目录中未找到 Agent JAR：${agent.path}",
                details = mapOf("expectedAgentJar" to agent.path.toString())
            )
        }
        val hash = agent.sha256 ?: ""
        val hashShort = if (hash.length >= 12) hash.substring(0, 12) else hash
        return ReadinessCheck(
            id = ReadinessCheckIds.AGENT,
            label = "Agent",
            status = CheckStatus.READY,
            reason = "Agent JAR 已就绪：${agent.path.fileName}（${agent.sizeBytes ?: 0} 字节，SHA-256 ${hashShort}…）",
            details = mapOf(
                "path" to agent.path.toString(),
                "sizeBytes" to (agent.sizeBytes ?: 0).toString(),
                "sha256" to hash
            )
        )
    }

    /** ACP Agent 检查：未配置为 WARNING；配置了但存在结构错误为 ERROR；否则 READY。 */
    private fun checkAcpAgents(
        profile: EnvironmentProfile,
        validation: ProfileValidationResult
    ): ReadinessCheck {
        val agents = profile.acpAgents
        if (agents.isEmpty()) {
            return ReadinessCheck(
                id = ReadinessCheckIds.ACP_AGENT,
                label = "ACP Agent",
                status = CheckStatus.WARNING,
                reason = "未配置 ACP Agent，无法启动自动会话"
            )
        }
        val agentErrors = validation.errors.filter { it.startsWith("acpAgents") }
        if (agentErrors.isNotEmpty()) {
            return ReadinessCheck(
                id = ReadinessCheckIds.ACP_AGENT,
                label = "ACP Agent",
                status = CheckStatus.ERROR,
                reason = agentErrors.joinToString("；"),
                details = mapOf("agentCount" to agents.size.toString())
            )
        }
        val autoStartCount = agents.count { it.autoStart }
        val commandSummary = agents.joinToString(", ") { agent ->
            "${agent.id}->${agent.effectiveCommand()}(${agent.permissionMode.name})"
        }
        return ReadinessCheck(
            id = ReadinessCheckIds.ACP_AGENT,
            label = "ACP Agent",
            status = CheckStatus.READY,
            reason = "已配置 ${agents.size} 个 ACP Agent（$autoStartCount 个自动启动）",
            details = mapOf(
                "agentCount" to agents.size.toString(),
                "autoStartCount" to autoStartCount.toString(),
                "commands" to commandSummary
            )
        )
    }

    /** 工作区检查：以 WorkspaceContextLoader 的 errors 为准。 */
    private fun checkWorkspace(workspace: WorkspaceContext): ReadinessCheck {
        if (!workspace.isValid) {
            return ReadinessCheck(
                id = ReadinessCheckIds.WORKSPACE,
                label = "工作区",
                status = CheckStatus.ERROR,
                reason = workspace.errors.joinToString("；"),
                details = mapOf("cwd" to (workspace.cwd?.toString() ?: ""))
            )
        }
        val existingRuleFiles = workspace.ruleFiles.count { it.exists }
        return ReadinessCheck(
            id = ReadinessCheckIds.WORKSPACE,
            label = "工作区",
            status = CheckStatus.READY,
            reason = "工作区 cwd=${workspace.cwd}，规则文件 $existingRuleFiles/${workspace.ruleFiles.size} 存在，" +
                "附加目录 ${workspace.additionalDirectories.size} 个",
            details = mapOf(
                "cwd" to (workspace.cwd?.toString() ?: ""),
                "ruleFiles" to workspace.ruleFiles.joinToString(",") { "${it.name}:${it.exists}" },
                "additionalDirectories" to workspace.additionalDirectories.joinToString(",")
            )
        )
    }

    /** Hook 检查：未配置为 WARNING；配置了但存在结构/引用错误为 ERROR；否则 READY。 */
    private fun checkHooks(
        profile: EnvironmentProfile,
        validation: ProfileValidationResult
    ): ReadinessCheck {
        val hooks = profile.hooks
        if (hooks.isEmpty()) {
            return ReadinessCheck(
                id = ReadinessCheckIds.HOOK,
                label = "Hook",
                status = CheckStatus.WARNING,
                reason = "未配置 Hook 绑定"
            )
        }
        val hookErrors = validation.errors.filter { it.startsWith("hooks") }
        if (hookErrors.isNotEmpty()) {
            return ReadinessCheck(
                id = ReadinessCheckIds.HOOK,
                label = "Hook",
                status = CheckStatus.ERROR,
                reason = hookErrors.joinToString("；"),
                details = mapOf("hookCount" to hooks.size.toString())
            )
        }
        val enabledCount = hooks.count { it.enabled }
        return ReadinessCheck(
            id = ReadinessCheckIds.HOOK,
            label = "Hook",
            status = CheckStatus.READY,
            reason = "已配置 ${hooks.size} 个 Hook 绑定（$enabledCount 个启用）",
            details = mapOf(
                "hookCount" to hooks.size.toString(),
                "enabledCount" to enabledCount.toString()
            )
        )
    }
}
