package com.aluer.server.acp

import com.aluer.acp.AcpClient
import com.aluer.acp.AcpClientConfig
import com.aluer.acp.AcpEvent
import com.aluer.acp.AcpProcessConfig
import com.aluer.acp.AcpProcessManager
import com.aluer.acp.AcpPromptResult
import com.aluer.acp.DefaultPermissionHandler
import com.aluer.acp.FsHandler
import com.aluer.acp.PathSandbox
import com.aluer.acp.PermissionMode
import com.aluer.acp.PermissionRule
import com.aluer.acp.StdioJsonRpcTransport
import com.aluer.acp.TerminalHandler
import com.aluer.config.ServerGuardConfig
import com.aluer.env.EnvironmentLoadService
import com.aluer.env.EnvironmentProfileStore
import com.aluer.env.SecretRedactor
import com.aluer.protocol.acp.AcpEnvVariable
import com.aluer.protocol.acp.ContentBlock
import com.aluer.protocol.acp.McpServerConfig as AcpMcpServerConfig
import com.aluer.protocol.acp.ToolKind
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.AcpPermissionMode
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.McpTransport
import com.aluer.server.AgentRegistry
import com.aluer.server.logs.EngineLogHub
import com.aluer.server.logs.LogHub
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/** 一次 ACP prompt 执行的结果摘要。 */
data class AcpPromptOutcome(
    val agentId: String,
    val sessionId: String,
    val text: String,
    val stopReason: String,
    val eventCount: Int,
    val toolCallCount: Int
)

/**
 * 引擎侧 ACP Agent 生命周期与 prompt 调用服务。
 *
 * <p>WHY：M3 阶段移除 内置大模型 后，AI 能力统一经本机 ACP Agent 执行。本服务负责：
 * 1. 从 Environment Profile 读取 ACP Agent 配置（命令、参数、工作区、环境变量、权限模式）；
 * 2. 以独立子进程启动 Agent，建立 stdio JSON-RPC 会话，配置路径沙箱与权限策略；
 * 3. 为 Hooks 与后续管理界面提供同步/异步 prompt 调用入口，并汇总流式事件结果；
 * 4. 把 ACP Agent 注册进统一 [AgentRegistry]，供管理接口展示。</p>
 *
 * <p>安全约束：默认只读权限模式只自动允许 read/search/think 类工具调用；工作区写模式拒绝
 * execute 类工具；文件与终端回调统一受工作区 [PathSandbox] 限制，越界请求由 agent-acp 返回错误。</p>
 */
@Service
open class AcpEngineService(
    private val config: ServerGuardConfig,
    private val registry: AgentRegistry,
    private val logHub: LogHub = EngineLogHub.hub,
) {
    private val logger = LoggerFactory.getLogger(AcpEngineService::class.java)
    private val profileStore = EnvironmentProfileStore()
    private val loadService = EnvironmentLoadService()

    /** agentId → 已启动的 ACP Agent 句柄。 */
    private val handles = ConcurrentHashMap<String, AgentHandle>()

    /** 正在启动过程中的 Agent 占位，避免并发重复启动同一 Agent。 */
    private val startLock = Any()

    /** 单个 ACP Agent 运行句柄。 */
    inner class AgentHandle(
        val profileId: String,
        val agentConfig: AcpAgentConfig,
        val processManager: AcpProcessManager,
        val client: AcpClient,
        val terminalHandler: TerminalHandler?,
        val cwd: Path,
        val mcpServers: List<AcpMcpServerConfig>,
        val additionalDirectories: List<Path>,
        val systemPrompt: String?,
        val startedAt: Long = System.currentTimeMillis()
    ) {
        val sessionMutex = Mutex()
        @Volatile
        var sessionId: String? = null
        @Volatile
        var lastError: String? = null

        /** 获取或创建该 Agent 的复用会话（同一 Agent 的 Hook 调用共享一个会话）。 */
        suspend fun ensureSession(): String {
            sessionId?.let { return it }
            return sessionMutex.withLock {
                sessionId?.let { return@withLock it }
                val created = client.newSession(
                    cwd = cwd,
                    mcpServers = mcpServers,
                    additionalDirectories = additionalDirectories.takeIf { it.isNotEmpty() },
                    systemPrompt = systemPrompt
                )
                sessionId = created
                created
            }
        }

        /** 关闭客户端、终端与子进程，忽略重复关闭异常。 */
        fun close() {
            runCatching { runBlocking { client.closeGracefully(3.seconds) } }
            runCatching { terminalHandler?.close() }
            runCatching { runBlocking { processManager.stop(2.seconds) } }
        }
    }

    // ─── Profile 管理 ──────────────────────────────────

    /** 引擎使用的项目目录（用于读取/保存项目级 .aluer/env.yaml）。 */
    private fun projectDir(): Path =
        Path.of(config.minecraft.workingDir.ifBlank { System.getProperty("user.dir") })
            .toAbsolutePath().normalize()

    /** 列出全部可用 Environment Profile（用户级目录 + 当前项目 Profile，按 id 去重）。 */
    open fun listProfiles(): List<EnvironmentProfile> {
        val result = LinkedHashMap<String, EnvironmentProfile>()
        for (id in profileStore.listUserProfileIds()) {
            runCatching { profileStore.loadUserProfile(id) }.getOrNull()?.let { result[it.id] = it }
        }
        runCatching { profileStore.loadProjectProfile(projectDir()) }.getOrNull()?.let { result[it.id] = it }
        return result.values.sortedBy { it.id }
    }

    /** 读取指定 id 的 Profile；不存在返回 null。 */
    open fun loadProfile(profileId: String): EnvironmentProfile? {
        return runCatching { profileStore.load(profileId, projectDir()) }.getOrNull()
    }

    /**
     * 保存用户级 Profile。
     *
     * WHY：管理端读到的 Profile 已脱敏，编辑后保存会把 `***REDACTED***` 掩码原样回传；
     * 若直接落盘会把真实密钥覆盖掉，因此保存前与磁盘旧值合并，掩码位置沿用旧值。
     */
    open fun saveProfile(profile: EnvironmentProfile): EnvironmentProfile {
        val existing = profileStore.loadUserProfile(profile.id)
        val merged = SecretRedactor().mergeRedactedProfile(profile, existing)
        profileStore.saveUserProfile(merged)
        return merged
    }

    /** 删除用户级 Profile；不存在返回 false。 */
    fun deleteProfile(profileId: String): Boolean {
        val path = profileStore.userProfilePath(profileId)
        return Files.deleteIfExists(path)
    }

    // ─── ACP Agent 生命周期 ────────────────────────────

    /** 列出 Profile 中配置的全部 ACP Agent 及其运行状态。 */
    fun listAgents(): List<Map<String, Any?>> {
        val items = mutableListOf<Map<String, Any?>>()
        for (profile in listProfiles()) {
            for (agent in profile.acpAgents) {
                val handle = handles[agent.id]
                items.add(
                    linkedMapOf(
                        "agentId" to agent.id,
                        "name" to agent.name.ifBlank { agent.id },
                        "profileId" to profile.id,
                        "adapterPreset" to agent.adapterPreset.name,
                        "permissionMode" to agent.permissionMode.name,
                        "running" to (handle != null),
                        "sessionId" to handle?.sessionId,
                        "lastError" to handle?.lastError,
                        "startedAt" to handle?.startedAt
                    )
                )
            }
        }
        // 兼容通过非 Profile 方式注册的 ACP Agent 状态查询
        return items.sortedBy { it["agentId"].toString() }
    }

    /** 查询指定 agentId 的运行状态；未运行返回空 Map。 */
    fun agentStatus(agentId: String): Map<String, Any?>? {
        val handle = handles[agentId] ?: return null
        return linkedMapOf(
            "agentId" to agentId,
            "name" to handle.agentConfig.name.ifBlank { agentId },
            "profileId" to handle.profileId,
            "running" to true,
            "sessionId" to handle.sessionId,
            "cwd" to handle.cwd.toString(),
            "permissionMode" to handle.agentConfig.permissionMode.name,
            "startedAt" to handle.startedAt
        )
    }

    /**
     * 启动指定 Profile 中的 ACP Agent；重复启动会先关闭旧句柄。
     *
     * @throws IllegalArgumentException Profile 或 Agent 不存在、必要命令缺失
     * @throws IllegalStateException 子进程启动或 initialize 握手失败
     */
    open fun startAgent(profileId: String, agentId: String): Map<String, Any?> {
        synchronized(startLock) {
            val profile = loadProfile(profileId)
                ?: throw IllegalArgumentException("未找到 Environment Profile: $profileId")
            val agentConfig = profile.acpAgents.firstOrNull { it.id == agentId }
                ?: throw IllegalArgumentException("Profile $profileId 中未找到 ACP Agent: $agentId")

            val command = resolveCommand(agentConfig)
            require(command.isNotBlank()) {
                "ACP Agent $agentId 缺少启动命令：CUSTOM 预设必须配置 command"
            }

            val loaded = loadService.load(profile)
            val env = LinkedHashMap<String, String>()
            env.putAll(loaded.injectionEnvironment())
            env.putAll(agentConfig.envVars)

            val context = loaded.sessionContext
            val workspaceRoot = chooseWorkspaceRoot(profile, context?.cwd, agentConfig)
            val additionalDirectories = context?.additionalDirectories.orEmpty()
                .mapNotNull { it.takeIf(String::isNotBlank)?.let { dir -> Path.of(dir).toAbsolutePath().normalize() } }
                .filter { it != workspaceRoot && Files.exists(it) }

            val processConfig = AcpProcessConfig(
                command = command,
                args = agentConfig.args,
                cwd = workspaceRoot,
                env = env
            )
            val processManager = AcpProcessManager(processConfig)
            val process = processManager.start()
            val transport = StdioJsonRpcTransport(
                childStdout = process.inputStream,
                childStdin = process.outputStream,
                childStderr = process.errorStream,
                onCloseAction = { runCatching { process.destroy() } },
                stderrLineHandler = { line ->
                    val upper = line.uppercase()
                    val level = when {
                        upper.contains("ERROR") || upper.contains("FATAL") || upper.contains("EXCEPTION") -> LogLevels.ERROR
                        upper.contains("WARN") -> LogLevels.WARN
                        upper.contains("DEBUG") || upper.contains("TRACE") -> LogLevels.DEBUG
                        else -> LogLevels.INFO
                    }
                    logHub.publish(
                        LogEntry(
                            level = level,
                            source = LogSources.ACP,
                            logger = "acp:$agentId",
                            thread = "acp-stderr",
                            message = line,
                            fields = mapOf("agentId" to agentId, "profileId" to profileId),
                        )
                    )
                }
            )
            val permissionHandler = buildPermissionHandler(agentConfig.permissionMode)
            val sandbox = PathSandbox(workspaceRoot)
            val fsHandler = FsHandler(sandbox)
            // 终端回调（terminal/*）不经过 session/request_permission 审核，只限制 cwd 而不限制命令；
            // 因此仅 FULL_ACCESS 才注入 TerminalHandler，其余模式不声明 terminal 能力，避免只读 Agent 执行任意本地命令。
            val terminalHandler = if (agentConfig.permissionMode == AcpPermissionMode.FULL_ACCESS) {
                TerminalHandler(sandbox)
            } else {
                null
            }
            val client = AcpClient(
                transport = transport,
                permissionHandler = permissionHandler,
                fsHandler = fsHandler,
                terminalHandler = terminalHandler,
                config = AcpClientConfig(
                    log = { message -> logger.debug("[ACP:{}] {}", agentId, message) }
                ),
                processManager = processManager
            )

            try {
                runBlocking { client.initialize() }
            } catch (e: Exception) {
                runCatching { client.close() }
                runCatching { terminalHandler?.close() }
                runCatching { runBlocking { processManager.stop(2.seconds) } }
                throw IllegalStateException("ACP Agent $agentId 初始化失败: ${e.message}", e)
            }

            val handle = AgentHandle(
                profileId = profileId,
                agentConfig = agentConfig,
                processManager = processManager,
                client = client,
                terminalHandler = terminalHandler,
                cwd = workspaceRoot,
                mcpServers = toAcpMcpServers(profile),
                additionalDirectories = additionalDirectories,
                systemPrompt = buildSystemPrompt(loaded)
            )
            handles.put(agentId, handle)?.close()
            registry.registerAcp(
                agentId = agentId,
                displayName = agentConfig.name.ifBlank { agentId },
                version = client.agentInfo?.version.orEmpty(),
                capabilities = buildList {
                    add("acp")
                    add("fs")
                    if (terminalHandler != null) add("terminal")
                    add("hooks")
                }
            )
            logger.info(
                "ACP Agent {} 已启动: profile={}, command={}, cwd={}, permission={}",
                agentId, profileId, command, workspaceRoot, agentConfig.permissionMode
            )
            return agentStatus(agentId)!!
        }
    }

    /** 停止指定 ACP Agent 并释放子进程与回调资源。 */
    open fun stopAgent(agentId: String): Boolean {
        val handle = handles.remove(agentId) ?: return false
        handle.close()
        registry.markOffline(agentId, "ACP Agent stopped")
        logger.info("ACP Agent {} 已停止", agentId)
        return true
    }

    /** 返回当前已启动的 ACP Agent 数量。 */
    fun runningAgentCount(): Int = handles.size

    /**
     * 执行一次 prompt 调用（阻塞等待本轮完成）。
     *
     * 若指定 Agent 尚未启动，会尝试从已配置 Profile 中按 agentId 自动查找并启动，
     * 使 Hook 在首次触发时无需手工预启动。
     *
     * @param agentId ACP Agent 标识
     * @param prompt 提示文本
     * @param timeoutSeconds 本轮超时时间（秒）
     */
    fun runPrompt(agentId: String, prompt: String, timeoutSeconds: Long = 45): AcpPromptOutcome {
        val handle = handles[agentId] ?: autoStartAgent(agentId)
            ?: throw IllegalStateException("ACP Agent 未运行且未在 Profile 中找到配置: $agentId")
        require(prompt.isNotBlank()) { "prompt 不能为空" }
        return try {
            runBlocking {
                val sessionId = handle.ensureSession()
                val result: AcpPromptResult = handle.client.promptWithResult(
                    sessionId = sessionId,
                    prompt = listOf(ContentBlock.Text(prompt)),
                    timeout = timeoutSeconds.coerceIn(5, 600).seconds
                )
                val text = result.events.filterIsInstance<AcpEvent.MessageChunk>()
                    .mapNotNull { (it.content as? ContentBlock.Text)?.text }
                    .joinToString("")
                val toolCalls = result.events.count { it is AcpEvent.ToolCallStarted }
                AcpPromptOutcome(
                    agentId = agentId,
                    sessionId = sessionId,
                    text = text,
                    stopReason = result.stopReason.value,
                    eventCount = result.events.size,
                    toolCallCount = toolCalls
                )
            }
        } catch (e: Exception) {
            handle.lastError = e.message
            registry.recordError(agentId, "prompt 失败: ${e.message}")
            throw e
        }
    }

    /** 按 agentId 在所有 Profile 中查找配置并启动 Agent；找不到返回 null。 */
    private fun autoStartAgent(agentId: String): AgentHandle? {
        for (profile in listProfiles()) {
            if (profile.acpAgents.any { it.id == agentId }) {
                return try {
                    startAgent(profile.id, agentId)
                    handles[agentId]
                } catch (e: Exception) {
                    logger.warn("自动启动 ACP Agent {} 失败: {}", agentId, e.message)
                    null
                }
            }
        }
        return null
    }

    /** 应用关闭时停止所有 ACP Agent 子进程，避免遗留孤儿进程。 */
    @PreDestroy
    fun shutdown() {
        for (agentId in handles.keys.toList()) {
            runCatching { stopAgent(agentId) }
        }
    }

    // ─── 内部工具 ──────────────────────────────────────

    /** 解析 Agent 实际启动命令：显式 command 优先，其次按预设回退到适配器命令。 */
    private fun resolveCommand(agent: AcpAgentConfig): String {
        val explicit = agent.command.trim()
        if (explicit.isNotEmpty()) return explicit
        return when (agent.adapterPreset) {
            AcpAdapterPreset.CLAUDE_CODE -> "claude-code-acp"
            AcpAdapterPreset.CODEX -> "codex-acp"
            AcpAdapterPreset.CUSTOM -> ""
        }
    }

    /** 决定工作区根目录：Agent 配置 cwd → Profile 工作区 cwd → 项目目录 → JVM 工作目录。 */
    private fun chooseWorkspaceRoot(profile: EnvironmentProfile, sessionCwd: String?, agent: AcpAgentConfig): Path {
        val raw = agent.cwd.trim().ifEmpty { sessionCwd?.trim().orEmpty() }
            .ifEmpty { profile.workspaces.cwd.trim() }
            .ifEmpty { projectDir().toString() }
        return Path.of(raw).toAbsolutePath().normalize()
    }

    /** 按 Profile 权限模式构造权限代理：只读模式仅自动允许读/搜索/思考类工具。 */
    private fun buildPermissionHandler(mode: AcpPermissionMode): DefaultPermissionHandler = when (mode) {
        AcpPermissionMode.READ_ONLY -> DefaultPermissionHandler(
            mode = PermissionMode.AUTO_DENY,
            allowRules = listOf(PermissionRule(toolKinds = setOf(ToolKind.READ, ToolKind.SEARCH, ToolKind.THINK)))
        )
        AcpPermissionMode.WORKSPACE_WRITE -> DefaultPermissionHandler(
            mode = PermissionMode.AUTO_ALLOW,
            denyRules = listOf(PermissionRule(toolKinds = setOf(ToolKind.EXECUTE)))
        )
        AcpPermissionMode.FULL_ACCESS -> DefaultPermissionHandler(mode = PermissionMode.AUTO_ALLOW)
    }

    /** 将 Profile 中启用的 MCP Server 配置转换为 ACP session/new 所需格式。 */
    private fun toAcpMcpServers(profile: EnvironmentProfile): List<AcpMcpServerConfig> =
        profile.mcpServers.filter { it.enabled && it.name.isNotBlank() }.map { server ->
            when (server.transport) {
                McpTransport.STDIO -> AcpMcpServerConfig(
                    name = server.name,
                    type = "stdio",
                    command = server.command,
                    args = server.args,
                    env = server.env.map { (key, value) -> AcpEnvVariable(key, value) }
                )
                McpTransport.SSE -> AcpMcpServerConfig(name = server.name, type = "sse", url = server.url)
                McpTransport.HTTP -> AcpMcpServerConfig(name = server.name, type = "http", url = server.url)
            }
        }

    /** 汇总工作区规则文件内容作为会话 systemPrompt 附加说明（限制总长度避免超长提示）。 */
    private fun buildSystemPrompt(loaded: com.aluer.env.EnvironmentLoadResult): String? {
        val rules = loaded.workspace.ruleFiles.filter { it.exists && it.content.isNotBlank() }
        if (rules.isEmpty()) return null
        val builder = StringBuilder("以下是当前工作区规则文件摘要，请遵循其中约定：\n")
        var budget = 8000
        for (rule in rules) {
            if (budget <= 0) break
            val content = rule.content.take(budget)
            builder.append("\n### ").append(rule.name).append('\n').append(content).append('\n')
            budget -= content.length
        }
        return builder.toString()
    }
}
