package com.aluer.desktop.state

import androidx.compose.runtime.Stable
import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.OnboardingState
import com.aluer.desktop.config.OnboardingStore
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.data.AcpAgentInfo
import com.aluer.desktop.data.AcpIntegrationInfo
import com.aluer.desktop.data.AgentDetail
import com.aluer.desktop.data.AgentInfo
import com.aluer.desktop.data.AuditFeed
import com.aluer.desktop.data.ConfigModels
import com.aluer.desktop.data.ConfigSnapshot
import com.aluer.desktop.data.ConfigUpdateResult
import com.aluer.desktop.data.ConnectionProbe
import com.aluer.desktop.data.EngineApiClient
import com.aluer.desktop.data.BedrockDeployRequestInfo
import com.aluer.desktop.data.DeploymentModels
import com.aluer.desktop.data.DeploymentRuntimesPayload
import com.aluer.desktop.data.DeploymentTaskInfo
import com.aluer.desktop.data.DeploymentTargetsPayload
import com.aluer.desktop.data.EngineApiException
import com.aluer.desktop.data.HealthReport
import com.aluer.desktop.data.HookBootstrap
import com.aluer.desktop.data.HookHistoryItem
import com.aluer.desktop.data.JavaRuntime
import com.aluer.desktop.data.LogHistoryPage
import com.aluer.desktop.data.LogModels
import com.aluer.desktop.data.LogStreamClient
import com.aluer.desktop.data.ModelsJson
import com.aluer.desktop.data.ModuleInfo
import com.aluer.desktop.data.NetworkIncident
import com.aluer.desktop.data.NetworkOffender
import com.aluer.desktop.data.OverviewData
import com.aluer.desktop.data.OverviewStreamClient
import com.aluer.desktop.data.EulaDocument
import com.aluer.desktop.data.PaperBuildSummary
import com.aluer.desktop.data.PaperVersionCatalog
import com.aluer.desktop.data.ProfileInfo
import com.aluer.desktop.data.PromptResult
import com.aluer.desktop.data.ServerAddonInfo
import com.aluer.desktop.data.ServerAddonsInfo
import com.aluer.desktop.data.ServerAddonSaveResult
import com.aluer.desktop.data.ServerCommandResult
import com.aluer.desktop.data.ServerConfigInfo
import com.aluer.desktop.data.ServerPlatformOption
import com.aluer.desktop.data.PlatformLoaderCatalog
import com.aluer.desktop.data.PlatformVersionCatalog
import com.aluer.desktop.data.ServerConfigSaveResult
import com.aluer.desktop.data.ServerGeyserInfo
import com.aluer.desktop.data.ServerInstanceInfo
import com.aluer.desktop.data.ServerInstancesPayload
import com.aluer.desktop.data.ServerModels
import com.aluer.desktop.data.ServerPlayersInfo
import com.aluer.desktop.data.SetupModels
import com.aluer.desktop.data.SetupStatus
import com.aluer.desktop.data.StreamState
import com.aluer.desktop.data.asObj
import com.aluer.desktop.data.boolOr
import com.aluer.desktop.data.intOr
import com.aluer.desktop.data.longOr
import com.aluer.desktop.data.obj
import com.aluer.desktop.data.objOrNull
import com.aluer.desktop.data.str
import com.aluer.desktop.data.strOr
import com.aluer.desktop.data.text
import com.aluer.desktop.embedded.EmbeddedEngineConfig
import com.aluer.desktop.embedded.EmbeddedEngineManager
import com.aluer.desktop.embedded.EngineIoMode
import com.aluer.desktop.embedded.EmbeddedState
import com.aluer.protocol.env.EnvironmentProfileJson
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import kotlinx.serialization.json.JsonArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 导航页面枚举。标题与图标由 UI 层根据此枚举映射。 */
enum class AppPage(val title: String, val subtitle: String) {
    OVERVIEW("总览", "当前状态、待处理事件与运行指标"),
    AGENTS("Agent 列表", "Minecraft Agent 与 ACP Agent 的连接状态和命令"),
    ACP("ACP 助手", "连接 Claude Code / Codex 并管理提示词"),
    HOOKS("自动化规则", "触发条件、动作与运行历史"),
    ENVIRONMENT("环境配置", "工作区、变量与 ACP 环境"),
    MODULES("防护模块", "防护模式、内核与扩展模块"),
    NETWORK("网络", "风险 IP、连接事件与隔离"),
    AUDIT("审计", "安全事件与告警记录"),
    SERVER("服务器", "实例、控制台、配置与插件"),
    LOGS("日志", "引擎、服务端与安装器日志"),
    SETTINGS("设置", "引擎连接、主题与配置"),
    ABOUT("关于", "开发者、构建信息与开源许可"),
}

private const val MAX_LOG_ENTRIES = 5_000

/** 日志统一排序规则：按时间戳升序，同毫秒按序号升序。 */
private val LOG_ENTRY_ORDER: Comparator<LogEntry> = compareBy<LogEntry> { it.timestamp }.thenBy { it.seq }

/**
 * 将新日志并入已排序的日志列表。
 *
 * WHY：日志批次高频到达；绝大多数情况下新条目时间戳不早于已有尾部，直接追加即可，
 * 避免每批对最多 5000 条做 O(n log n) 全量排序；仅乱序（如本地日志与引擎日志交错）时才排序。
 */
internal fun mergeLogEntries(
    existing: List<LogEntry>,
    incoming: List<LogEntry>,
    maxEntries: Int = MAX_LOG_ENTRIES,
): List<LogEntry> {
    if (incoming.isEmpty()) return existing
    val sortedIncoming = incoming.sortedWith(LOG_ENTRY_ORDER)
    val combined = if (existing.isEmpty() || LOG_ENTRY_ORDER.compare(existing.last(), sortedIncoming.first()) <= 0) {
        ArrayList<LogEntry>(existing.size + sortedIncoming.size).apply {
            addAll(existing)
            addAll(sortedIncoming)
        }
    } else {
        (existing + sortedIncoming).sortedWith(LOG_ENTRY_ORDER)
    }
    return if (combined.size > maxEntries) combined.takeLast(maxEntries) else combined
}

/** 日志页状态：引擎 SSE 日志与桌面本地日志统一保存在 [entries] 中。 */
data class LogsState(
    val entries: List<LogEntry> = emptyList(),
    val connected: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val verbose: Boolean = false,
    val paused: Boolean = false,
    val dropped: Int = 0,
    val latestSeq: Long = 0L,
    val streamState: StreamState = StreamState.Disconnected,
)

/** 通用异步数据状态：保留旧数据的同时展示刷新状态/错误。 */
data class DataState<T>(
    val data: T? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

/** 顶栏连接状态。 */
enum class ConnectionKind { CONNECTED, CONNECTING, DEGRADED, DISCONNECTED }

data class ConnectionStatus(
    val kind: ConnectionKind = ConnectionKind.CONNECTING,
    val message: String = "正在连接引擎…",
    val updatedAt: Long = 0L,
)

/** 远程引擎连接结果：决定继续远程部署初始化，还是直接进入管理界面。 */
data class RemoteConnectOutcome(
    val ok: Boolean,
    val message: String,
    val needsDeployment: Boolean = false,
    val hasInitializedServer: Boolean = false,
    val setupStatus: SetupStatus? = null,
)

/** 部署向导模式：首次启动部署与“新建实例”共用同一外壳，但新增实例不得修改 onboarding。 */
enum class DeploymentWizardMode { FIRST_RUN, ADD_INSTANCE }

data class DeploymentWizardRequest(val mode: DeploymentWizardMode = DeploymentWizardMode.ADD_INSTANCE)

/** Java 版“新建实例”部署轮询状态（下载/EULA 等待均回到服务器页继续处理）。 */
data class JeAddDeploymentInfo(
    val instanceId: String = "",
    val name: String = "",
    val phase: String = "",
    val progressPercent: Int = 0,
    val message: String = "",
    val error: String = "",
    val terminal: Boolean = false,
    val success: Boolean = false,
)

/** Snackbar 消息，severityKey 对齐语义色（info/success/warning/critical/unknown）。 */
data class UiMessage(
    val text: String,
    val severityKey: String = "info",
)

/** Hook 测试触发结果。 */
data class HookTestOutcome(
    val hookId: String = "",
    val loading: Boolean = false,
    val success: Boolean = false,
    val runId: String = "",
    val rawResponse: String = "",
    val error: String = "",
    val skippedReason: String = "",
    val durationMs: Long = 0L,
)

/**
 * 桌面客户端应用状态与业务动作中心。
 *
 * WHY：Compose 页面只负责渲染与收集状态，所有网络调用、SSE 连接、轮询暂停、设置持久化与
 * 内嵌引擎生命周期都集中在这里。这样：
 * 1. 切换页面不会丢失请求中的状态，也不会在重组时重复创建客户端；
 * 2. SSE 存活时轮询循环可统一暂停，断线后自动恢复并触发一次补偿刷新；
 * 3. 动作类操作通过 [busyActions] 与统一异常归一化防止重复点击、统一弹 Snackbar。
 */
@Stable
class AppState(
    initialSettings: DesktopSettings,
    private val settingsStore: SettingsStore,
    private val embeddedManager: EmbeddedEngineManager = EmbeddedEngineManager(),
    private val apiClientFactory: (String, () -> String?) -> EngineApiClient = { url, token ->
        // 服务器优雅停止/重启最长可能等待 30 秒，客户端默认超时放宽到 60 秒
        EngineApiClient(baseUrl = url, tokenProvider = token, timeout = java.time.Duration.ofSeconds(60))
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val onboardingStore: OnboardingStore = OnboardingStore(),
) {
    private val _settings = MutableStateFlow(initialSettings.normalized())
    val settings: StateFlow<DesktopSettings> = _settings.asStateFlow()

    private val _currentPage = MutableStateFlow(AppPage.OVERVIEW)
    val currentPage: StateFlow<AppPage> = _currentPage.asStateFlow()

    private val _connection = MutableStateFlow(ConnectionStatus())
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _streamState = MutableStateFlow<StreamState>(StreamState.Disconnected)
    val streamState: StateFlow<StreamState> = _streamState.asStateFlow()

    private val _overview = MutableStateFlow(DataState<OverviewData>())
    val overview: StateFlow<DataState<OverviewData>> = _overview.asStateFlow()

    private val _health = MutableStateFlow(DataState<HealthReport>())
    val health: StateFlow<DataState<HealthReport>> = _health.asStateFlow()

    private val _memoryHistory = MutableStateFlow<List<Double>>(emptyList())
    val memoryHistory: StateFlow<List<Double>> = _memoryHistory.asStateFlow()

    private val _modules = MutableStateFlow(DataState<List<ModuleInfo>>())
    val modules: StateFlow<DataState<List<ModuleInfo>>> = _modules.asStateFlow()

    private val _agents = MutableStateFlow(DataState<List<AgentInfo>>())
    val agents: StateFlow<DataState<List<AgentInfo>>> = _agents.asStateFlow()

    private val _selectedAgentId = MutableStateFlow<String?>(null)
    val selectedAgentId: StateFlow<String?> = _selectedAgentId.asStateFlow()

    private val _agentDetail = MutableStateFlow(DataState<AgentDetail>())
    val agentDetail: StateFlow<DataState<AgentDetail>> = _agentDetail.asStateFlow()

    private val _profiles = MutableStateFlow(DataState<List<ProfileInfo>>())
    val profiles: StateFlow<DataState<List<ProfileInfo>>> = _profiles.asStateFlow()

    private val _selectedProfileId = MutableStateFlow<String?>(null)
    val selectedProfileId: StateFlow<String?> = _selectedProfileId.asStateFlow()

    private val _profileDetail = MutableStateFlow(DataState<ProfileInfo>())
    val profileDetail: StateFlow<DataState<ProfileInfo>> = _profileDetail.asStateFlow()

    private val _acpAgents = MutableStateFlow(DataState<List<AcpAgentInfo>>())
    val acpAgents: StateFlow<DataState<List<AcpAgentInfo>>> = _acpAgents.asStateFlow()

    private val _promptResult = MutableStateFlow(DataState<PromptResult>())
    val promptResult: StateFlow<DataState<PromptResult>> = _promptResult.asStateFlow()

    private val _acpIntegrations = MutableStateFlow(DataState<List<AcpIntegrationInfo>>())
    val acpIntegrations: StateFlow<DataState<List<AcpIntegrationInfo>>> = _acpIntegrations.asStateFlow()

    private val _configSnapshot = MutableStateFlow(DataState<ConfigSnapshot>())
    val configSnapshot: StateFlow<DataState<ConfigSnapshot>> = _configSnapshot.asStateFlow()

    private val _hooks = MutableStateFlow(DataState<HookBootstrap>())
    val hooks: StateFlow<DataState<HookBootstrap>> = _hooks.asStateFlow()

    private val _hookHistory = MutableStateFlow(DataState<List<HookHistoryItem>>())
    val hookHistory: StateFlow<DataState<List<HookHistoryItem>>> = _hookHistory.asStateFlow()

    private val _hookTestOutcome = MutableStateFlow<HookTestOutcome?>(null)
    val hookTestOutcome: StateFlow<HookTestOutcome?> = _hookTestOutcome.asStateFlow()

    private val _networkOffenders = MutableStateFlow(DataState<List<NetworkOffender>>())
    val networkOffenders: StateFlow<DataState<List<NetworkOffender>>> = _networkOffenders.asStateFlow()

    private val _networkIncidents = MutableStateFlow(DataState<List<NetworkIncident>>())
    val networkIncidents: StateFlow<DataState<List<NetworkIncident>>> = _networkIncidents.asStateFlow()

    private val _networkInspect = MutableStateFlow(DataState<NetworkOffender>())
    val networkInspect: StateFlow<DataState<NetworkOffender>> = _networkInspect.asStateFlow()

    private val _audit = MutableStateFlow(DataState<AuditFeed>())
    val audit: StateFlow<DataState<AuditFeed>> = _audit.asStateFlow()

    private val _logs = MutableStateFlow(LogsState())
    val logs: StateFlow<LogsState> = _logs.asStateFlow()

    private val _onboarding = MutableStateFlow(onboardingStore.load())
    val onboarding: StateFlow<OnboardingState> = _onboarding.asStateFlow()

    private val _setupStatus = MutableStateFlow(DataState<SetupStatus>())
    val setupStatus: StateFlow<DataState<SetupStatus>> = _setupStatus.asStateFlow()

    private val _paperVersions = MutableStateFlow(DataState<PaperVersionCatalog>())
    val paperVersions: StateFlow<DataState<PaperVersionCatalog>> = _paperVersions.asStateFlow()

    private val _eula = MutableStateFlow(DataState<EulaDocument>())
    val eula: StateFlow<DataState<EulaDocument>> = _eula.asStateFlow()

    private val _paperBuilds = MutableStateFlow(DataState<List<PaperBuildSummary>>())
    val paperBuilds: StateFlow<DataState<List<PaperBuildSummary>>> = _paperBuilds.asStateFlow()

    private val _serverInstances = MutableStateFlow(DataState<ServerInstancesPayload>())
    val serverInstances: StateFlow<DataState<ServerInstancesPayload>> = _serverInstances.asStateFlow()

    private val _selectedServerId = MutableStateFlow<String?>(null)
    val selectedServerId: StateFlow<String?> = _selectedServerId.asStateFlow()

    private val _serverPlayers = MutableStateFlow(DataState<ServerPlayersInfo>())
    val serverPlayers: StateFlow<DataState<ServerPlayersInfo>> = _serverPlayers.asStateFlow()

    private val _serverJavaRuntimes = MutableStateFlow(DataState<List<JavaRuntime>>())
    val serverJavaRuntimes: StateFlow<DataState<List<JavaRuntime>>> = _serverJavaRuntimes.asStateFlow()

    private val _lastServerCommand = MutableStateFlow<ServerCommandResult?>(null)
    val lastServerCommand: StateFlow<ServerCommandResult?> = _lastServerCommand.asStateFlow()

    private val _serverConfig = MutableStateFlow(DataState<ServerConfigInfo>())
    val serverConfig: StateFlow<DataState<ServerConfigInfo>> = _serverConfig.asStateFlow()

    private val _serverConfigSaveResult = MutableStateFlow<ServerConfigSaveResult?>(null)
    val serverConfigSaveResult: StateFlow<ServerConfigSaveResult?> = _serverConfigSaveResult.asStateFlow()

    private val _serverAddons = MutableStateFlow(DataState<ServerAddonsInfo>())
    val serverAddons: StateFlow<DataState<ServerAddonsInfo>> = _serverAddons.asStateFlow()

    private val _serverGeyser = MutableStateFlow(DataState<ServerGeyserInfo>())
    val serverGeyser: StateFlow<DataState<ServerGeyserInfo>> = _serverGeyser.asStateFlow()

    private val _geyserAvailability = MutableStateFlow(DataState<ServerGeyserInfo>())
    val geyserAvailability: StateFlow<DataState<ServerGeyserInfo>> = _geyserAvailability.asStateFlow()

    private val _serverPlatforms = MutableStateFlow(DataState<List<ServerPlatformOption>>())
    val serverPlatforms: StateFlow<DataState<List<ServerPlatformOption>>> = _serverPlatforms.asStateFlow()

    private val _platformVersions = MutableStateFlow(DataState<PlatformVersionCatalog>())
    val platformVersions: StateFlow<DataState<PlatformVersionCatalog>> = _platformVersions.asStateFlow()

    private val _platformLoaders = MutableStateFlow(DataState<PlatformLoaderCatalog>())
    val platformLoaders: StateFlow<DataState<PlatformLoaderCatalog>> = _platformLoaders.asStateFlow()

    private val _deploymentWizard = MutableStateFlow<DeploymentWizardRequest?>(null)
    val deploymentWizard: StateFlow<DeploymentWizardRequest?> = _deploymentWizard.asStateFlow()

    private val _deploymentTargets = MutableStateFlow(DataState<DeploymentTargetsPayload>())
    val deploymentTargets: StateFlow<DataState<DeploymentTargetsPayload>> = _deploymentTargets.asStateFlow()

    private val _deploymentRuntimes = MutableStateFlow(DataState<DeploymentRuntimesPayload>())
    val deploymentRuntimes: StateFlow<DataState<DeploymentRuntimesPayload>> = _deploymentRuntimes.asStateFlow()

    private val _deploymentTask = MutableStateFlow<DeploymentTaskInfo?>(null)
    val deploymentTask: StateFlow<DeploymentTaskInfo?> = _deploymentTask.asStateFlow()

    private val _deploymentActionError = MutableStateFlow<String?>(null)
    val deploymentActionError: StateFlow<String?> = _deploymentActionError.asStateFlow()

    private val _jeAddDeployment = MutableStateFlow<DataState<JeAddDeploymentInfo>?>(null)
    val jeAddDeployment: StateFlow<DataState<JeAddDeploymentInfo>?> = _jeAddDeployment.asStateFlow()

    private val _busyActions = MutableStateFlow<Set<String>>(emptySet())
    val busyActions: StateFlow<Set<String>> = _busyActions.asStateFlow()

    private val _taskProgress = MutableStateFlow<TaskProgress?>(null)
    val taskProgress: StateFlow<TaskProgress?> = _taskProgress.asStateFlow()

    val embeddedState: StateFlow<EmbeddedState> = embeddedManager.state
    val embeddedLogs: StateFlow<List<String>> = embeddedManager.logs

    private val _messages = MutableSharedFlow<UiMessage>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    private val memoryLock = Any()
    private val lastOverviewTimestamp = AtomicLong(0L)
    private val lastHealthFetchAt = AtomicLong(0L)
    private val started = AtomicBoolean(false)
    private val shutDown = AtomicBoolean(false)

    @Volatile
    private var apiClient: EngineApiClient = createClient(_settings.value)

    private var streamClient: OverviewStreamClient? = null
    private var streamCollectJob: Job? = null
    private var pollJob: Job? = null

    private var logStreamClient: LogStreamClient? = null
    private var logStreamCollectJob: Job? = null
    private var logHistoryJob: Job? = null
    private val logStreamingStarted = AtomicBoolean(false)
    private val logGeneration = AtomicLong(0L)
    private val localLogSeq = AtomicLong(0L)
    private val taskSeq = AtomicLong(0L)
    private val taskLogSeq = AtomicLong(0L)
    private var taskAutoDismissJob: Job? = null
    private var activeTaskJob: Job? = null
    private var activeTaskKey: String? = null
    private var activeTaskInterrupt: (() -> Unit)? = null
    private val pendingLogLock = Any()
    private val pendingLogs = ArrayList<LogEntry>()
    private var logFlushJob: Job? = null
    private var setupPollJob: Job? = null
    private var deploymentTaskPollJob: Job? = null
    private var jeAddPollJob: Job? = null
    @Volatile
    private var wizardForced: Boolean = false

    init {
        startRuntime()
    }

    // ─── 生命周期 ───────────────────────────────────────

    private fun createClient(settings: DesktopSettings): EngineApiClient =
        apiClientFactory(settings.engineUrl) { _settings.value.token }

    private fun api(): EngineApiClient = apiClient

    /** 启动 SSE、轮询与首屏数据加载；重复调用无副作用。 */
    private fun startRuntime() {
        if (!started.compareAndSet(false, true)) return
        restartStream()
        restartPolling()
        scope.launch {
            refreshOverviewInternal(showLoading = true, notifyError = true)
            refreshHealthInternal()
            val page = _currentPage.value
            if (page != AppPage.OVERVIEW) {
                refreshPageInternal(page, showLoading = true, notifyError = true)
            }
        }
    }

    /** 若设置中启用了内嵌模式（含命令行 `--embedded`），由入口在窗口创建后调用。 */
    fun startEmbeddedIfConfigured() {
        val current = _settings.value
        if (current.embedded) {
            startEmbedded(current.engineJarPath, current.workingDir, current.embeddedPort)
        }
    }

    /** 应用关闭：取消协程、断开 SSE、回收内嵌子进程。幂等。 */
    fun shutdown() {
        if (!shutDown.compareAndSet(false, true)) return
        pollJob?.cancel()
        pollJob = null
        streamCollectJob?.cancel()
        streamCollectJob = null
        runCatching { streamClient?.stop() }
        streamClient = null
        logHistoryJob?.cancel()
        logStreamCollectJob?.cancel()
        logFlushJob?.cancel()
        runCatching { logStreamClient?.stop() }
        logStreamClient = null
        setupPollJob?.cancel()
        setupPollJob = null
        deploymentTaskPollJob?.cancel()
        deploymentTaskPollJob = null
        jeAddPollJob?.cancel()
        jeAddPollJob = null
        taskAutoDismissJob?.cancel()
        taskAutoDismissJob = null
        embeddedManager.shutdownBlocking()
        scope.cancel()
    }

    // ─── SSE 与轮询 ─────────────────────────────────────

    private fun restartStream() {
        streamCollectJob?.cancel()
        runCatching { streamClient?.stop() }
        val clientRef = java.util.concurrent.atomic.AtomicReference<OverviewStreamClient?>(null)
        val client = OverviewStreamClient(
            baseUrlProvider = { _settings.value.engineUrl },
            tokenProvider = { _settings.value.token },
            scope = scope,
            onOverview = { obj ->
                // 仅接受当前连接实例的事件，避免旧连接在重连/切换引擎后仍写回总览。
                if (streamClient != null && streamClient === clientRef.get()) {
                    handleOverviewJson(obj, fromStream = true)
                }
            },
            onMalformedEvent = { /* 单个坏包忽略，保持长连接 */ },
        )
        clientRef.set(client)
        streamClient = client
        streamCollectJob = scope.launch {
            var wasConnected = false
            client.state.collect { state ->
                if (streamClient !== client) return@collect
                _streamState.value = state
                when (state) {
                    is StreamState.Connected -> {
                        wasConnected = true
                        _connection.value = ConnectionStatus(
                            kind = ConnectionKind.CONNECTED,
                            message = "实时流已连接",
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    is StreamState.Disconnected -> Unit
                    is StreamState.Connecting -> {
                        if (_connection.value.kind != ConnectionKind.CONNECTED) {
                            _connection.value = ConnectionStatus(
                                kind = ConnectionKind.CONNECTING,
                                message = "正在连接实时流…",
                                updatedAt = System.currentTimeMillis(),
                            )
                        }
                    }
                    is StreamState.Reconnecting -> {
                        if (wasConnected && _settings.value.autoRefresh) {
                            // SSE 刚从存活转为断开：立即做一次补偿拉取，避免等下一个轮询周期。
                            wasConnected = false
                            scope.launch { refreshOverviewInternal(showLoading = false, notifyError = false) }
                        }
                    }
                }
            }
        }
        client.start()
    }

    private fun restartPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val interval = _settings.value.refreshIntervalSeconds.coerceIn(1, 300)
                delay(interval * 1000L)
                val s = _settings.value
                if (!s.autoRefresh) continue
                // 需求约束：SSE 存活时暂停概览轮询；断开后由本循环或补偿刷新接管。
                if (_streamState.value !is StreamState.Connected) {
                    refreshOverviewInternal(showLoading = false, notifyError = false)
                    if (System.currentTimeMillis() - lastHealthFetchAt.get() > 15_000) {
                        refreshHealthInternal()
                    }
                }
                val page = _currentPage.value
                if (page != AppPage.OVERVIEW && page != AppPage.SETTINGS && page != AppPage.LOGS && page != AppPage.ABOUT) {
                    refreshPageInternal(page, showLoading = false, notifyError = false)
                }
            }
        }
    }

    // ─── 通用状态与动作辅助 ─────────────────────────────

    private fun Throwable.readable(): String = when (this) {
        is EngineApiException -> userMessage
        else -> message?.takeIf { it.isNotBlank() } ?: "未知错误"
    }

    fun notify(text: String, severityKey: String = "info") {
        _messages.tryEmit(UiMessage(text, severityKey))
    }

    private fun <T> MutableStateFlow<DataState<T>>.beginLoading(showLoading: Boolean) {
        update { state -> if (showLoading) state.copy(loading = true, error = null) else state.copy(error = null) }
    }

    private fun <T> MutableStateFlow<DataState<T>>.failWith(message: String) {
        update { it.copy(loading = false, error = message) }
    }

    private fun markConnected(message: String) {
        val now = System.currentTimeMillis()
        _connection.value = ConnectionStatus(ConnectionKind.CONNECTED, message, now)
    }

    private fun markFailure(error: Throwable) {
        val kind = (error as? EngineApiException)?.kind
        val hasData = _overview.value.data != null
        val connectionKind = if (kind == com.aluer.desktop.data.ApiErrorKind.NETWORK ||
            kind == com.aluer.desktop.data.ApiErrorKind.TIMEOUT
        ) {
            if (hasData) ConnectionKind.DEGRADED else ConnectionKind.DISCONNECTED
        } else {
            ConnectionKind.DEGRADED
        }
        _connection.value = ConnectionStatus(connectionKind, error.readable(), System.currentTimeMillis())
    }

    /**
     * 切换引擎地址时清理与旧引擎绑定的缓存，避免内存曲线跨引擎拼接造成误判。
     */
    private fun resetEngineCaches() {
        synchronized(memoryLock) { _memoryHistory.value = emptyList() }
        lastOverviewTimestamp.set(0L)
        _overview.value = DataState(loading = true)
        _health.value = DataState()
        _setupStatus.value = DataState()
        _paperVersions.value = DataState()
        _paperBuilds.value = DataState()
        _eula.value = DataState()
        _serverInstances.value = DataState()
        _serverPlayers.value = DataState()
        _serverConfig.value = DataState()
        _serverConfigSaveResult.value = null
        _serverAddons.value = DataState()
        _serverJavaRuntimes.value = DataState()
        _serverGeyser.value = DataState()
        _geyserAvailability.value = DataState()
        _lastServerCommand.value = null
        _serverPlatforms.value = DataState()
        _platformVersions.value = DataState()
        _platformLoaders.value = DataState()
        _deploymentTargets.value = DataState()
        _deploymentRuntimes.value = DataState()
        _deploymentTask.value = null
        _deploymentActionError.value = null
        _jeAddDeployment.value = null
        _selectedServerId.value = null
        _configSnapshot.value = DataState()
        _taskProgress.value = null
        _logs.value = LogsState()
    }

    private fun appendMemory(parsed: OverviewData) {
        val previousTs = lastOverviewTimestamp.get()
        if (parsed.timestamp != 0L && parsed.timestamp == previousTs) return
        if (parsed.timestamp != 0L) lastOverviewTimestamp.set(parsed.timestamp)
        val value = parsed.server.metrics.memoryUsage.coerceAtLeast(0.0)
        synchronized(memoryLock) {
            val next = (_memoryHistory.value + value).takeLast(60)
            _memoryHistory.value = next
        }
    }

    /**
     * 处理总览 JSON（SSE 事件与 HTTP 拉取共用）。
     *
     * WHY：确保两条数据通道写出的状态结构完全一致；仅当时间戳变化时追加内存历史，
     * 避免首次拉取与随后到达的同帧 SSE 事件产生重复采样点。
     */
    private fun handleOverviewJson(obj: JsonObject, fromStream: Boolean) {
        val parsed = runCatching { ModelsJson.parseOverview(obj) }.getOrElse { error ->
            _overview.update { it.copy(loading = false, error = "总览数据解析失败：${error.message}") }
            return
        }
        // 首屏 HTTP 拉取与 SSE 事件可能并发返回；若后到的响应时间戳更旧则丢弃，
        // 防止较慢的轮询响应覆盖刚收到的更新实时帧。
        val current = _overview.value.data
        if (current != null && parsed.timestamp > 0 && current.timestamp > parsed.timestamp) return
        _overview.value = DataState(data = parsed, loading = false, error = null)
        appendMemory(parsed)
        markConnected(if (fromStream) "实时流已连接" else "轮询已连接")
        if (fromStream) {
            val now = System.currentTimeMillis()
            val last = lastHealthFetchAt.get()
            if (now - last > 15_000 && lastHealthFetchAt.compareAndSet(last, now)) {
                scope.launch { refreshHealthInternal() }
            }
        }
    }

    private suspend fun refreshOverviewInternal(showLoading: Boolean, notifyError: Boolean) {
        val hadData = _overview.value.data != null
        _overview.beginLoading(showLoading)
        try {
            val element = api().get("/api/console/overview")
            val obj = element as? JsonObject
            if (obj == null) {
                throw EngineApiException(
                    com.aluer.desktop.data.ApiErrorKind.PARSE,
                    userMessage = "总览接口返回的不是 JSON 对象",
                )
            }
            handleOverviewJson(obj, fromStream = false)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = e.readable()
            _overview.update { state ->
                // 已有数据时保留旧数据并展示错误提示，避免刷新失败把页面清空。
                state.copy(loading = false, error = msg).let { if (hadData) it else it.copy(data = null) }
            }
            markFailure(e)
            if (notifyError) notify("刷新总览失败：$msg", "critical")
        }
    }

    private suspend fun refreshHealthInternal() {
        lastHealthFetchAt.set(System.currentTimeMillis())
        _health.beginLoading(false)
        try {
            val element = api().get("/api/health")
            val obj = element as? JsonObject ?: error("健康接口返回的不是 JSON 对象")
            val parsed = ModelsJson.parseHealth(obj)
            _health.value = DataState(data = parsed, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _health.failWith(e.readable())
        }
    }

    // ─── 页面导航与刷新 ─────────────────────────────────

    fun selectPage(page: AppPage) {
        if (_currentPage.value == page) return
        _currentPage.value = page
        when (page) {
            AppPage.OVERVIEW -> Unit
            AppPage.SETTINGS -> Unit
            AppPage.ABOUT -> Unit
            AppPage.LOGS -> {
                startLogStreaming()
                if (_logs.value.error != null || _logs.value.entries.isEmpty()) {
                    scope.launch { refreshLogsInternal(showLoading = _logs.value.entries.isEmpty(), notifyError = false) }
                }
            }
            else -> scope.launch { refreshPageInternal(page, showLoading = dataMissing(page), notifyError = true) }
        }
    }

    private fun dataMissing(page: AppPage): Boolean = when (page) {
        AppPage.SERVER -> _serverInstances.value.data == null
        AppPage.AGENTS -> _agents.value.data == null
        AppPage.ACP -> _profiles.value.data == null && _acpAgents.value.data == null
        AppPage.HOOKS -> _hooks.value.data == null
        AppPage.ENVIRONMENT -> _profiles.value.data == null
        AppPage.MODULES -> _modules.value.data == null
        AppPage.NETWORK -> _networkOffenders.value.data == null && _networkIncidents.value.data == null
        AppPage.AUDIT -> _audit.value.data == null
        AppPage.LOGS -> _logs.value.entries.isEmpty()
        else -> true
    }

    private suspend fun refreshPageInternal(page: AppPage, showLoading: Boolean, notifyError: Boolean) {
        when (page) {
            AppPage.OVERVIEW -> {
                refreshOverviewInternal(showLoading, notifyError)
                refreshHealthInternal()
            }
            AppPage.SERVER -> {
                refreshServerInstancesInternal(showLoading, notifyError)
                refreshServerPlayersInternal(notifyError)
            }
            AppPage.AGENTS -> refreshAgentsInternal(showLoading, notifyError)
            AppPage.ACP -> {
                refreshProfilesInternal(showLoading, notifyError)
                refreshAcpAgentsInternal(showLoading, notifyError)
                refreshAcpIntegrationsInternal(notifyError)
            }
            AppPage.HOOKS -> refreshHooksInternal(showLoading, notifyError)
            AppPage.ENVIRONMENT -> refreshProfilesInternal(showLoading, notifyError)
            AppPage.MODULES -> refreshModulesInternal(showLoading, notifyError)
            AppPage.NETWORK -> refreshNetworkInternal(showLoading, notifyError)
            AppPage.AUDIT -> refreshAuditInternal(showLoading, notifyError)
            AppPage.LOGS -> refreshLogsInternal(showLoading, notifyError)
            AppPage.SETTINGS -> Unit
            AppPage.ABOUT -> Unit
        }
    }

    /** 顶栏手动刷新：总览/健康 + 当前页；失败时弹 Snackbar。 */
    fun refreshCurrent() {
        val page = _currentPage.value
        scope.launch {
            refreshOverviewInternal(showLoading = _overview.value.data == null, notifyError = true)
            refreshHealthInternal()
            if (page != AppPage.OVERVIEW && page != AppPage.SETTINGS && page != AppPage.ABOUT) {
                refreshPageInternal(page, showLoading = false, notifyError = true)
            }
        }
    }

    // ─── 总览：护盾与快捷操作 ───────────────────────────

    /**
     * 切换 Mirage Shield 模式。
     *
     * WHY：SHELTER 会触发白名单锁定、边缘 Under Attack 与攻击者封禁等重动作；
     * 原因必填并由 UI 二次确认，后端同时写入审计日志。
     */
    fun engageShield(mode: String, reason: String) {
        val normalizedMode = mode.trim().uppercase()
        val key = "shield-$normalizedMode"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/console/shield/engage",
                    buildJsonObject {
                        put("mode", normalizedMode)
                        put("reason", reason.trim())
                    },
                )
            },
            onSuccess = { result ->
                val obj = result.asObj()
                val enabled = obj.boolOr("enabled", true)
                val status = obj.str("status")
                if (!enabled || status == "disabled") {
                    notify("Mirage Shield 当前未启用，模式未切换", "warning")
                    null
                } else {
                    "护盾模式已切换至 ${obj.strOr("mode", normalizedMode)}"
                }
            },
            after = {
                refreshOverviewInternal(false, false)
                refreshHealthInternal()
                refreshAuditInternal(false, false)
            },
            task = TaskSpec(
                title = "切换护盾模式 → $normalizedMode",
                subtitle = "Mirage Shield",
                message = "正在校验并提交护盾模式切换…",
            ),
        )
    }

    /** 执行总览快捷操作。 */
    fun quickAction(action: String, reason: String = "", ip: String = "") {
        val normalized = action.trim().lowercase()
        val key = "quick-$normalized"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/console/quick-action",
                    buildJsonObject {
                        put("action", normalized)
                        put("reason", reason.trim())
                        if (ip.isNotBlank()) put("ip", ip.trim())
                    },
                )
            },
            onSuccess = { result ->
                val obj = result.asObj()
                if (normalized == "whitelist-on" && obj.str("status") == "failed") {
                    notify("开启白名单失败：请检查 RCON 连接", "warning")
                    return@runAction null
                }
                when (normalized) {
                    "backup-now" -> "备份已触发：" + (obj.text("backup")?.take(120) ?: "成功")
                    "shield-mirage" -> "护盾已切换至 MIRAGE"
                    "shield-shelter" -> "护盾已切换至 SHELTER"
                    "whitelist-on" -> "白名单已开启"
                    "quarantine-ip" -> "IP ${ip.trim()} 已隔离"
                    else -> "快捷操作已完成"
                }
            },
            after = {
                refreshOverviewInternal(false, false)
                refreshHealthInternal()
                refreshAuditInternal(false, false)
                if (normalized == "quarantine-ip") {
                    refreshNetworkInternal(false, false)
                    inspectNetworkIp(ip.trim(), showNotification = false)
                }
            },
            task = TaskSpec(
                title = "执行快捷操作 → $normalized",
                subtitle = "安全处置",
                message = "正在提交快捷操作…",
            ),
        )
    }

    // ─── Agents ─────────────────────────────────────────

    private suspend fun refreshAgentsInternal(showLoading: Boolean, notifyError: Boolean) {
        _agents.beginLoading(showLoading)
        try {
            val element = api().get("/api/agents")
            val items = ModelsJson.parseItems(element)
                .map { ModelsJson.parseAgent(it) }
                .filter { it.id.isNotBlank() }
            _agents.value = DataState(data = items, loading = false, error = null)
            val selected = _selectedAgentId.value
            when {
                selected != null && items.any { it.id == selected } -> loadAgentDetailInternal(selected, false)
                selected != null && items.none { it.id == selected } -> {
                    _selectedAgentId.value = null
                    _agentDetail.value = DataState()
                }
                selected == null && items.isNotEmpty() -> {
                    _selectedAgentId.value = items.first().id
                    loadAgentDetailInternal(items.first().id, false)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _agents.failWith(e.readable())
            if (notifyError) notify("刷新 Agent 列表失败：${e.readable()}", "critical")
        }
    }

    /** 选中 Agent 并加载详情（含最近 50 条事件）。 */
    fun selectAgent(agentId: String) {
        _selectedAgentId.value = agentId
        scope.launch { loadAgentDetailInternal(agentId, notifyError = true) }
    }

    private suspend fun loadAgentDetailInternal(agentId: String, notifyError: Boolean) {
        _agentDetail.beginLoading(showLoading = _agentDetail.value.data?.agent?.id != agentId)
        try {
            val encoded = EngineApiClient.encodePathSegment(agentId)
            val detail = ModelsJson.parseAgentDetail(api().get("/api/agents/$encoded").asObj())
            // 详情接口已内嵌最近事件；这里再调用独立事件接口以支持按 limit=50 刷新，
            // 失败时降级使用详情内事件，保证详情面板不因事件端点异常而整体失败。
            val events = runCatching {
                val eventsElement = api().get("/api/agents/$encoded/events", mapOf("limit" to "50"))
                ModelsJson.parseItems(eventsElement).map { ModelsJson.parseAgentEvent(it) }
            }.getOrNull()
            val merged = if (events != null) detail.copy(events = events) else detail
            _agentDetail.value = DataState(data = merged, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _agentDetail.failWith(e.readable())
            if (notifyError) notify("加载 Agent 详情失败：${e.readable()}", "critical")
        }
    }

    /** 单独刷新当前选中 Agent 的事件轨迹（GET /api/agents/{id}/events?limit=50）。 */
    fun refreshAgentEvents() {
        val id = _selectedAgentId.value ?: return
        scope.launch {
            try {
                val encoded = EngineApiClient.encodePathSegment(id)
                val events = ModelsJson.parseItems(
                    api().get("/api/agents/$encoded/events", mapOf("limit" to "50")),
                ).map { ModelsJson.parseAgentEvent(it) }
                _agentDetail.update { state ->
                    val current = state.data
                    if (current != null && current.agent.id == id) {
                        state.copy(data = current.copy(events = events), error = null)
                    } else {
                        state
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("刷新 Agent 事件失败：${e.readable()}", "critical")
            }
        }
    }

    fun refreshAgentDetail() {
        val id = _selectedAgentId.value ?: return
        scope.launch {
            loadAgentDetailInternal(id, notifyError = true)
            refreshAgentsInternal(showLoading = false, notifyError = false)
        }
    }

    /** 向指定 Agent 下发白名单命令；参数必须为 JSON 对象。 */
    fun sendAgentCommand(
        agentId: String,
        command: String,
        target: String,
        reason: String,
        parameters: JsonObject,
    ) {
        val key = "agent-command-$agentId"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/agents/${EngineApiClient.encodePathSegment(agentId)}/command",
                    buildJsonObject {
                        put("command", command.trim().uppercase())
                        put("target", target.trim())
                        put("reason", reason.trim())
                        put("parameters", parameters)
                    },
                )
            },
            onSuccess = { result ->
                val obj = result.asObj()
                val requestId = obj.str("requestId")
                if (requestId.isNotBlank()) "命令已发送，请求 ID：$requestId" else "命令已发送"
            },
            after = {
                loadAgentDetailInternal(agentId, false)
                refreshAgentsInternal(false, false)
            },
        )
    }

    // ─── ACP / Environment Profile ──────────────────────

    private suspend fun refreshProfilesInternal(showLoading: Boolean, notifyError: Boolean) {
        _profiles.beginLoading(showLoading)
        try {
            val element = api().get("/api/acp/profiles")
            val items = ModelsJson.parseItems(element)
                .map { ModelsJson.parseProfile(it) }
                .filter { it.id.isNotBlank() }
            _profiles.value = DataState(data = items, loading = false, error = null)
            val selected = _selectedProfileId.value
            when {
                selected != null && items.any { it.id == selected } -> loadProfileDetailInternal(selected, false)
                selected != null && items.none { it.id == selected } -> {
                    _selectedProfileId.value = null
                    _profileDetail.value = DataState()
                }
                selected == null && items.isNotEmpty() -> {
                    _selectedProfileId.value = items.first().id
                    loadProfileDetailInternal(items.first().id, false)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _profiles.failWith(e.readable())
            if (notifyError) notify("刷新 Environment Profile 失败：${e.readable()}", "critical")
        }
    }

    /** 选中 Environment Profile 并加载脱敏详情。 */
    fun selectProfile(profileId: String) {
        _selectedProfileId.value = profileId
        scope.launch { loadProfileDetailInternal(profileId, notifyError = true) }
    }

    private suspend fun loadProfileDetailInternal(profileId: String, notifyError: Boolean) {
        _profileDetail.beginLoading(showLoading = _profileDetail.value.data?.id != profileId)
        try {
            val element = api().get("/api/acp/profiles/${EngineApiClient.encodePathSegment(profileId)}")
            val root = element.asObj()
            val profileObj = root.objOrNull("profile") ?: root
            val info = ModelsJson.parseProfile(profileObj)
            _profileDetail.value = DataState(data = info, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _profileDetail.failWith(e.readable())
            if (notifyError) notify("加载 Profile 详情失败：${e.readable()}", "critical")
        }
    }

    private suspend fun refreshAcpAgentsInternal(showLoading: Boolean, notifyError: Boolean) {
        _acpAgents.beginLoading(showLoading)
        try {
            val element = api().get("/api/acp/agents")
            val items = ModelsJson.parseItems(element)
                .map { ModelsJson.parseAcpAgent(it) }
                .filter { it.agentId.isNotBlank() }
            _acpAgents.value = DataState(data = items, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _acpAgents.failWith(e.readable())
            if (notifyError) notify("刷新 ACP Agent 列表失败：${e.readable()}", "critical")
        }
    }

    /** 启动指定 Profile 下的 ACP Agent。 */
    fun startAcpAgent(profileId: String, agentId: String) {
        val key = "acp-start-$agentId"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/acp/profiles/${EngineApiClient.encodePathSegment(profileId)}/agents/" +
                        "${EngineApiClient.encodePathSegment(agentId)}/start",
                )
            },
            onSuccess = { "ACP Agent $agentId 已启动" },
            after = {
                refreshAcpAgentsInternal(false, false)
                refreshProfilesInternal(false, false)
            },
            task = TaskSpec(
                title = "启动 ACP Agent → $agentId",
                subtitle = "Profile $profileId",
                message = "正在启动 ACP Agent 并等待握手…",
                logSources = setOf(LogSources.ACP),
            ),
        )
    }

    /** 停止运行中的 ACP Agent。 */
    fun stopAcpAgent(agentId: String) {
        val key = "acp-stop-$agentId"
        runAction(
            key = key,
            block = { client ->
                client.post("/api/acp/agents/${EngineApiClient.encodePathSegment(agentId)}/stop")
            },
            onSuccess = { "ACP Agent $agentId 已停止" },
            after = {
                refreshAcpAgentsInternal(false, false)
                refreshProfilesInternal(false, false)
            },
            task = TaskSpec(
                title = "停止 ACP Agent → $agentId",
                subtitle = "ACP 工作台",
                message = "正在停止 ACP Agent…",
                logSources = setOf(LogSources.ACP),
            ),
        )
    }

    /** 在指定 ACP Agent 上执行一次 Prompt，并把结果写入 [promptResult]。 */
    fun runAcpPrompt(agentId: String, prompt: String, timeoutSeconds: Long) {
        val id = agentId.trim()
        if (id.isBlank()) {
            notify("需要指定 ACP Agent ID", "warning")
            return
        }
        if (prompt.isBlank()) {
            notify("Prompt 不能为空", "warning")
            return
        }
        val key = "acp-prompt"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val timeout = timeoutSeconds.coerceIn(5, 600)
        val taskId = beginTask(
            key = key,
            title = "执行 ACP Prompt → $id",
            subtitle = "ACP 工作台",
            message = "正在向 ACP Agent 发送 Prompt 并等待结果…",
            logSources = setOf(LogSources.ACP),
        )
        logTask(taskId, LogLevels.INFO, "发送 Prompt（超时 ${timeout} 秒）")
        _promptResult.value = DataState(loading = true)
        scope.launch {
            bindCurrentTask(
                taskId = taskId,
                key = key,
                interrupt = { _promptResult.value = DataState(loading = false, error = "Prompt 已中断") },
            )
            try {
                val result = api().post(
                    "/api/acp/agents/${EngineApiClient.encodePathSegment(id)}/prompt",
                    buildJsonObject {
                        put("prompt", prompt)
                        put("timeoutSeconds", timeout)
                    },
                )
                val parsed = ModelsJson.parsePromptResult(result.asObj())
                _promptResult.value = DataState(data = parsed, loading = false, error = null)
                val summary = "Prompt 已完成（${parsed.stopReason.ifBlank { parsed.status }}）"
                notify(summary, "success")
                finishTask(taskId, true, summary)
                refreshAcpAgentsInternal(false, false)
            } catch (c: CancellationException) {
                if (_promptResult.value.loading) {
                    _promptResult.value = DataState(loading = false, error = "Prompt 已中断")
                }
                throw c
            } catch (e: Exception) {
                val msg = e.readable()
                _promptResult.value = DataState(loading = false, error = msg)
                finishTask(taskId, false, "Prompt 执行失败：$msg")
                notify("Prompt 执行失败：$msg", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /**
     * 校验并保存 Environment Profile JSON。
     *
     * WHY：先用 protocol 模块的序列化器本地校验，避免把结构错误发到引擎才得到晦涩的 Jackson 报错；
     * 校验通过后发送规范化 JSON，确保缺失字段自动带默认值。
     */
    suspend fun saveProfileFromJson(rawJson: String): Result<ProfileInfo> {
        val profile = try {
            EnvironmentProfileJson.decode(rawJson)
        } catch (e: Exception) {
            val msg = "Profile JSON 校验失败：${e.message?.take(260) ?: "格式错误"}"
            return Result.failure(IllegalArgumentException(msg))
        }
        if (profile.id.isBlank()) {
            return Result.failure(IllegalArgumentException("Profile 的 id 不能为空"))
        }
        return try {
            val body = EnvironmentProfileJson.encodeToJsonElement(profile)
            val result = api().post("/api/acp/profiles", body)
            val root = result.asObj()
            val saved = root.objOrNull("profile") ?: root
            val info = ModelsJson.parseProfile(saved)
            _selectedProfileId.value = info.id
            refreshProfilesInternal(false, false)
            loadProfileDetailInternal(info.id, false)
            notify("Profile ${info.id} 已保存", "success")
            Result.success(info)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = e.readable()
            notify("保存 Profile 失败：$msg", "critical")
            Result.failure(EngineApiException(
                kind = (e as? EngineApiException)?.kind ?: com.aluer.desktop.data.ApiErrorKind.UNKNOWN,
                statusCode = (e as? EngineApiException)?.statusCode,
                userMessage = msg,
            ))
        }
    }

    /** 删除指定 Environment Profile；成功后清理选中态。 */
    fun deleteProfile(profileId: String) {
        runAction(
            key = "profile-delete-$profileId",
            block = { client ->
                client.delete("/api/acp/profiles/${EngineApiClient.encodePathSegment(profileId)}")
            },
            onSuccess = { "Profile $profileId 已删除" },
            after = {
                if (_selectedProfileId.value == profileId) {
                    _selectedProfileId.value = null
                    _profileDetail.value = DataState()
                }
                refreshProfilesInternal(false, false)
                refreshAcpAgentsInternal(false, false)
            },
        )
    }

    /** 环境页刷新 Profile 列表。 */
    fun refreshProfiles() {
        scope.launch { refreshProfilesInternal(true, true) }
    }

    /** 刷新可一键连接的系统 ACP Agent 检测状态。 */
    fun refreshAcpIntegrations() {
        scope.launch { refreshAcpIntegrationsInternal(notifyError = true) }
    }

    private suspend fun refreshAcpIntegrationsInternal(notifyError: Boolean) {
        _acpIntegrations.beginLoading(showLoading = _acpIntegrations.value.data == null)
        try {
            val element = api().get("/api/acp/integrations")
            val items = ModelsJson.parseItems(element).map { ModelsJson.parseAcpIntegration(it) }
            _acpIntegrations.value = DataState(data = items, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _acpIntegrations.failWith(e.readable())
            if (notifyError) notify("检测系统 ACP Agent 失败：${e.readable()}", "critical")
        }
    }

    /** 一键连接并启动系统 Claude Code / Codex ACP Agent。 */
    fun quickConnectAcp(kind: String, permissionMode: String) {
        val key = "acp-quick-$kind"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/acp/quick-connect",
                    buildJsonObject {
                        put("kind", kind)
                        put("permissionMode", permissionMode)
                    },
                )
            },
            onSuccess = { result ->
                val obj = result.asObj()
                val profileId = obj.str("profileId")
                if (profileId.isNotBlank()) {
                    _selectedProfileId.value = profileId
                    scope.launch {
                        refreshProfilesInternal(false, false)
                        loadProfileDetailInternal(profileId, false)
                    }
                } else {
                    scope.launch { refreshProfilesInternal(false, false) }
                }
                scope.launch { refreshAcpAgentsInternal(false, false) }
                val name = obj.strOr("displayName", kind)
                val mode = obj.strOr("launchMode", "")
                "已一键连接 $name${if (mode.isBlank()) "" else "（$mode）"}"
            },
            after = { refreshAcpIntegrationsInternal(false) },
            task = TaskSpec(
                title = "一键连接 ACP → $kind",
                subtitle = "检测系统 Agent、写入 Profile 并启动握手",
                message = "正在检测系统 ACP Agent 并准备连接…",
                logSources = setOf(LogSources.ACP),
            ),
        )
    }

    /** 通过 API 重新检测系统 ACP Agent 并刷新集成列表。 */
    fun detectAcpIntegrations() {
        scope.launch { refreshAcpIntegrationsInternal(notifyError = true) }
    }

    // ─── 服务器管理（多实例 / 控制台 / 玩家） ─────────────

    /** 刷新全部 Paper 实例。 */
    fun refreshServerInstances() {
        scope.launch { refreshServerInstancesInternal(showLoading = _serverInstances.value.data == null, notifyError = true) }
    }

    private suspend fun refreshServerInstancesInternal(showLoading: Boolean, notifyError: Boolean) {
        _serverInstances.beginLoading(showLoading)
        try {
            val element = api().get("/api/server/instances")
            val payload = ServerModels.parseInstances(element)
            _serverInstances.value = DataState(data = payload, loading = false, error = null)
            val current = _selectedServerId.value
            val selected = when {
                current != null && payload.items.any { it.id == current } -> current
                payload.defaultInstanceId.isNotBlank() && payload.items.any { it.id == payload.defaultInstanceId } -> payload.defaultInstanceId
                else -> payload.items.firstOrNull()?.id
            }
            if (current != selected) {
                _serverConfig.value = DataState()
                _serverConfigSaveResult.value = null
                _serverAddons.value = DataState()
            }
            _selectedServerId.value = selected
            _serverJavaRuntimes.value = DataState(data = payload.javaRuntimes, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _serverInstances.failWith(e.readable())
            if (notifyError) notify("加载服务器实例失败：${e.readable()}", "critical")
        }
    }

    fun selectServerInstance(id: String) {
        if (_selectedServerId.value == id) return
        _selectedServerId.value = id
        _serverPlayers.value = DataState()
        _lastServerCommand.value = null
        _serverConfig.value = DataState()
        _serverConfigSaveResult.value = null
        _serverAddons.value = DataState()
        scope.launch { refreshServerPlayersInternal(notifyError = false) }
    }

    // ─── 服务器配置（server.properties / 图标） ─────────

    private fun configPath(id: String): String =
        "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/config"

    private fun iconPath(id: String): String =
        "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/icon"

    /** 加载实例 server.properties 配置与服务器图标。 */
    fun loadServerConfig(id: String) {
        scope.launch { loadServerConfigInternal(id, notifyError = true) }
    }

    private suspend fun loadServerConfigInternal(id: String, notifyError: Boolean) {
        val existing = _serverConfig.value.data
        _serverConfig.beginLoading(existing == null || existing.instanceId != id)
        try {
            val element = api().get(configPath(id))
            _serverConfig.value = DataState(data = ServerModels.parseServerConfig(element), loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _serverConfig.failWith(e.readable())
            if (notifyError) notify("加载服务器配置失败：${e.readable()}", "warning")
        }
    }

    private fun applyServerConfigSaveResult(element: JsonElement) {
        val parsed = ServerModels.parseConfigUpdate(element)
        _serverConfig.value = DataState(data = parsed.config, loading = false, error = null)
        _serverConfigSaveResult.value = parsed
        val message = when {
            parsed.changedKeys.isEmpty() -> "服务器配置未变化"
            parsed.restarting -> "已保存服务器配置，正在重启实例使配置生效"
            parsed.restartRequired -> "已保存服务器配置；实例正在运行，重启服务器后生效"
            else -> "服务器配置已保存，将在下次启动时生效"
        }
        notify(message, "success")
        if (parsed.restarting) {
            scope.launch { refreshServerInstancesInternal(false, false) }
        }
    }

    /** 保存 server.properties 修改（只提交变更键；可选保存后自动重启）。 */
    fun saveServerConfig(id: String, properties: Map<String, String>, restart: Boolean = false) {
        val key = "server-config-save-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val body = buildJsonObject {
                    put("properties", JsonObject(properties.mapValues { JsonPrimitive(it.value) }))
                    put("restart", restart)
                }
                val result = api().put(configPath(id), body)
                applyServerConfigSaveResult(result)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("保存服务器配置失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 上传本地 64x64 PNG 作为服务器图标。 */
    fun uploadServerIcon(id: String, filePath: String, restart: Boolean = false) {
        val path = filePath.trim()
        if (path.isEmpty()) {
            notify("请输入 PNG 文件路径", "warning")
            return
        }
        val key = "server-icon-upload-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { java.nio.file.Files.readAllBytes(java.nio.file.Path.of(path)) }
                if (bytes.isEmpty()) throw IllegalArgumentException("图标文件为空")
                if (bytes.size > 512 * 1024) throw IllegalArgumentException("图标文件过大（最多 512 KB）")
                val body = buildJsonObject {
                    put("pngBase64", java.util.Base64.getEncoder().encodeToString(bytes))
                    put("restart", restart)
                }
                val result = api().put(iconPath(id), body)
                applyServerConfigSaveResult(result)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("上传服务器图标失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 删除服务器图标。 */
    fun deleteServerIcon(id: String, restart: Boolean = false) {
        val key = "server-icon-delete-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().delete(iconPath(id), mapOf("restart" to restart.toString()))
                applyServerConfigSaveResult(result)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("删除服务器图标失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 刷新当前选中实例的在线玩家列表。 */
    fun refreshServerPlayers() {
        scope.launch { refreshServerPlayersInternal(notifyError = true) }
    }

    private suspend fun refreshServerPlayersInternal(notifyError: Boolean = false) {
        val id = _selectedServerId.value ?: return
        val selected = _serverInstances.value.data?.items?.firstOrNull { it.id == id }
        if (selected != null && !selected.serverRunning) {
            _serverPlayers.value = DataState(data = ServerPlayersInfo(available = false), loading = false, error = null)
            return
        }
        _serverPlayers.beginLoading(_serverPlayers.value.data == null)
        try {
            val element = api().get("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/players")
            _serverPlayers.value = DataState(data = ServerModels.parsePlayers(element), loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _serverPlayers.failWith(e.readable())
            if (notifyError) notify("刷新在线玩家失败：${e.readable()}", "warning")
        }
    }

    private fun refreshServerAfterAction(extra: suspend () -> Unit = {}) {
        scope.launch {
            refreshServerInstancesInternal(false, false)
            refreshServerPlayersInternal(false)
            runCatching { extra() }
        }
    }

    private fun postServerOperation(
        key: String,
        path: String,
        body: JsonElement? = null,
        fallbackMessage: String = "操作成功",
        after: suspend () -> Unit = {},
        task: TaskSpec? = null,
    ) {
        runAction(
            key = key,
            block = { client ->
                if (body == null) client.post(path) else client.post(path, body)
            },
            onSuccess = { result ->
                val op = ServerModels.parseOperation(result)
                scope.launch {
                    refreshServerInstancesInternal(false, false)
                    refreshServerPlayersInternal(false)
                    after()
                }
                op.message.ifBlank { fallbackMessage }
            },
            task = task,
        )
    }

    private fun serverTaskSpec(action: String, id: String): TaskSpec {
        val item = _serverInstances.value.data?.items?.firstOrNull { it.id == id }
        val label = item?.name?.takeIf { it.isNotBlank() } ?: id
        return TaskSpec(
            title = "$action：$label",
            subtitle = "实例 $id",
            message = "正在$action…",
            logSources = setOf(LogSources.MINECRAFT),
            instanceIds = setOf(id),
        )
    }

    fun createServerInstance(
        name: String,
        memoryMb: Int,
        serverPort: Int?,
        rconPort: Int?,
        autoStart: Boolean = true,
        paperVersion: String = "",
        platform: String = "PAPER",
        gameVersion: String = "",
        loaderVersion: String = "",
    ) {
        val key = "server-create"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val body = buildJsonObject {
                    put("name", name.trim())
                    put("memoryMb", memoryMb)
                    if (serverPort != null) put("serverPort", serverPort)
                    if (rconPort != null) put("rconPort", rconPort)
                    put("autoStart", autoStart)
                    if (paperVersion.isNotBlank()) put("paperVersion", paperVersion)
                    put("platform", platform)
                    if (gameVersion.isNotBlank()) put("gameVersion", gameVersion)
                    if (loaderVersion.isNotBlank()) put("loaderVersion", loaderVersion)
                }
                val result = api().post("/api/server/instances", body)
                val obj = result as? JsonObject
                val created = obj?.let { ServerModels.parseInstance(it) }
                if (created != null) {
                    _selectedServerId.value = created.id
                    notify("实例 ${created.name}（${created.id}）已创建", "success")
                } else {
                    notify("实例已创建", "success")
                }
                refreshServerInstancesInternal(false, false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("创建实例失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun updateServerInstance(
        id: String,
        name: String? = null,
        memoryMb: Int? = null,
        serverPort: Int? = null,
        rconPort: Int? = null,
        autoStart: Boolean? = null,
        jvmFlags: List<String>? = null,
    ) {
        val key = "server-update-$id"
        runAction(
            key = key,
            block = { client ->
                client.put(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}",
                    buildJsonObject {
                        name?.let { put("name", it) }
                        memoryMb?.let { put("memoryMb", it) }
                        serverPort?.let { put("serverPort", it) }
                        rconPort?.let { put("rconPort", it) }
                        autoStart?.let { put("autoStart", it) }
                        jvmFlags?.let { flags ->
                            put("jvmFlags", JsonArray(flags.map { JsonPrimitive(it) }))
                        }
                    },
                )
            },
            onSuccess = { "实例配置已更新" },
            after = { refreshServerInstancesInternal(false, false) },
        )
    }

    fun deleteServerInstance(id: String, deleteFiles: Boolean) {
        val key = "server-delete-$id"
        runAction(
            key = key,
            block = { client ->
                client.delete(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}",
                    mapOf("deleteFiles" to deleteFiles.toString()),
                )
            },
            onSuccess = { "实例已删除" },
            after = {
                if (_selectedServerId.value == id) _selectedServerId.value = null
                refreshServerInstancesInternal(false, false)
            },
        )
    }

    fun setDefaultServerInstance(id: String) {
        postServerOperation("server-default-$id", "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/default", fallbackMessage = "已设为默认实例")
    }

    fun startServerInstance(id: String) {
        postServerOperation(
            "server-start-$id",
            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/start",
            fallbackMessage = "已提交启动任务",
            task = serverTaskSpec("启动服务器", id),
        )
    }

    fun stopServerInstance(id: String) {
        postServerOperation(
            "server-stop-$id",
            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/stop",
            fallbackMessage = "服务端已停止",
            task = serverTaskSpec("停止服务器", id),
        )
    }

    fun restartServerInstance(id: String) {
        postServerOperation(
            "server-restart-$id",
            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/restart",
            fallbackMessage = "已提交重启任务",
            task = serverTaskSpec("重启服务器", id),
        )
    }

    private data class StopAllResult(
        val stopped: Int,
        val total: Int,
        val failures: List<String>,
    )

    /** 关闭所有运行中的服务器实例，并在任务窗口逐个展示进度与结果。 */
    fun stopAllServers() {
        val key = "server-stop-all"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val taskId = beginTask(
            key = key,
            title = "关闭所有服务器",
            subtitle = "停止全部运行中的服务器实例",
            message = "正在获取服务器实例列表…",
            logSources = setOf(LogSources.MINECRAFT),
        )
        scope.launch {
            bindCurrentTask(taskId, key)
            try {
                val result = stopAllServersInternal(taskId)
                val summary = when {
                    result.total == 0 -> "没有正在运行的服务器"
                    result.failures.isEmpty() -> "已关闭 ${result.stopped} 个服务器"
                    else -> "已关闭 ${result.stopped}/${result.total} 个服务器，${result.failures.size} 个失败"
                }
                finishTask(taskId, result.failures.isEmpty(), summary)
                notify(summary, if (result.failures.isEmpty()) "success" else "warning")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                finishTask(taskId, false, "关闭所有服务器失败：$message")
                notify("关闭所有服务器失败：$message", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    private suspend fun stopAllServersInternal(taskId: String): StopAllResult {
        logTask(taskId, LogLevels.INFO, "正在获取服务器实例列表…")
        val payload = ServerModels.parseInstances(api().get("/api/server/instances"))
        val targets = payload.items.filter { it.serverRunning || it.rconConnected }
        if (targets.isEmpty()) {
            updateTask(taskId, message = "没有正在运行的服务器", progress = 1f)
            logTask(taskId, LogLevels.INFO, "没有正在运行的服务器")
            return StopAllResult(stopped = 0, total = 0, failures = emptyList())
        }
        logTask(taskId, LogLevels.INFO, "发现 ${targets.size} 个运行中的服务器，开始逐个停止…")
        updateTask(
            taskId,
            message = "准备停止 ${targets.size} 个服务器…",
            completedSteps = 0,
            totalSteps = targets.size,
        )
        var stopped = 0
        val failures = mutableListOf<String>()
        targets.forEachIndexed { index, instance ->
            updateTask(
                taskId,
                message = "正在停止 ${instance.name}（${index + 1}/${targets.size}）…",
                completedSteps = index,
                totalSteps = targets.size,
            )
            logTask(taskId, LogLevels.INFO, "停止 ${instance.name}（${instance.id}）…")
            try {
                val response = api().post("/api/server/instances/${EngineApiClient.encodePathSegment(instance.id)}/stop")
                val operation = ServerModels.parseOperation(response)
                stopped += 1
                logTask(taskId, LogLevels.INFO, operation.message.ifBlank { "${instance.name} 已停止" })
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val detail = "${instance.name}（${instance.id}）：${e.readable()}"
                failures += detail
                logTask(taskId, LogLevels.ERROR, "停止失败：$detail")
            }
            updateTask(taskId, completedSteps = index + 1, totalSteps = targets.size)
        }
        runCatching { refreshServerInstancesInternal(false, false) }
        return StopAllResult(stopped = stopped, total = targets.size, failures = failures)
    }

    /**
     * 关闭 Aluer：先优雅停止所有运行中的服务器，再退出桌面与引擎。
     *
     * 退出动作由桌面入口注入（关闭 Compose application 并触发 Spring context 退出）；
     * 即使个别服务器停止失败也继续退出，Spring 的 @PreDestroy 会兜底回收受管进程。
     */
    fun shutdownApplication(onExit: () -> Unit) {
        val key = "app-shutdown"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val stopServers = DesktopSettings.shouldStopServersOnShutdown(_settings.value)
        val taskId = beginTask(
            key = key,
            title = "关闭 Aluer",
            subtitle = if (stopServers) "停止所有服务器并退出桌面与引擎" else "断开远程连接并退出桌面客户端",
            message = if (stopServers) "正在停止所有运行中的服务器…" else "正在断开远程连接…",
            logSources = setOf(LogSources.MINECRAFT),
        )
        scope.launch {
            bindCurrentTask(taskId, key)
            try {
                if (!stopServers) {
                    // 远程模式只关闭本地桌面客户端，不能停止远程主机上的服务端
                    logTask(taskId, LogLevels.INFO, "远程模式：不会停止远程引擎或远程服务端")
                    updateTask(taskId, message = "正在关闭桌面客户端…", progress = 1f)
                    finishTask(taskId, true, "已断开远程连接，正在退出 Aluer")
                    delay(900L)
                    onExit()
                    return@launch
                }
                val result = stopAllServersInternal(taskId)
                logTask(taskId, LogLevels.INFO, "正在关闭桌面与引擎…")
                updateTask(taskId, message = "正在关闭桌面与引擎…", progress = 1f)
                val summary = if (result.failures.isEmpty()) {
                    "服务器已全部停止，正在退出 Aluer"
                } else {
                    "已尝试停止全部服务器（${result.failures.size} 个失败），正在退出 Aluer"
                }
                finishTask(taskId, result.failures.isEmpty(), summary)
                delay(900L)
                onExit()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                finishTask(taskId, false, "关闭 Aluer 时出错：$message")
                notify("关闭 Aluer 时出错：$message", "critical")
                delay(1200L)
                onExit()
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun downloadToServerInstance(
        id: String,
        version: String,
        buildId: Int?,
        memoryMb: Int?,
        serverPort: Int?,
        rconPort: Int?,
        javaPath: String?,
        loaderVersion: String = "",
        installGeyser: Boolean = false,
        installFloodgate: Boolean = false,
        geyserBedrockPort: Int? = null,
    ) {
        val body = buildJsonObject {
            put("version", version)
            put("gameVersion", version)
            if (loaderVersion.isNotBlank()) put("loaderVersion", loaderVersion)
            buildId?.let { put("buildId", it) }
            memoryMb?.let { put("memoryMb", it) }
            serverPort?.let { put("serverPort", it) }
            rconPort?.let { put("rconPort", it) }
            javaPath?.takeIf { it.isNotBlank() }?.let { put("javaPath", it) }
            if (installGeyser) {
                put("installGeyser", true)
                put("installFloodgate", installFloodgate)
                geyserBedrockPort?.let { put("geyserBedrockPort", it) }
            }
        }
        postServerOperation(
            "server-download-$id",
            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/download",
            body,
            "已开始下载服务端 $version",
        )
    }

    fun switchServerVersion(
        id: String,
        version: String,
        buildId: Int?,
        memoryMb: Int?,
        serverPort: Int?,
        rconPort: Int?,
        javaPath: String?,
        loaderVersion: String = "",
    ) {
        val body = buildJsonObject {
            put("version", version)
            put("gameVersion", version)
            if (loaderVersion.isNotBlank()) put("loaderVersion", loaderVersion)
            buildId?.let { put("buildId", it) }
            memoryMb?.let { put("memoryMb", it) }
            serverPort?.let { put("serverPort", it) }
            rconPort?.let { put("rconPort", it) }
            javaPath?.takeIf { it.isNotBlank() }?.let { put("javaPath", it) }
        }
        postServerOperation(
            "server-version-$id",
            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/version",
            body,
            "已开始切换版本 $version",
        )
    }

    fun agreeServerEula(id: String) {
        postServerOperation("server-eula-agree-$id", "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/eula/agree", fallbackMessage = "已同意 EULA，开始初始化")
    }

    fun declineServerEula(id: String) {
        postServerOperation("server-eula-decline-$id", "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/eula/decline", fallbackMessage = "已暂不接受 EULA")
    }

    fun initializeServerInstance(id: String) {
        postServerOperation("server-init-$id", "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/initialize", fallbackMessage = "已开始初始化")
    }

    /** 中断实例当前的下载/初始化/启动/部署任务。 */
    fun interruptServerTask(id: String) {
        val key = "server-task-cancel-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/task/cancel")
                val op = ServerModels.parseOperation(result)
                notify(op.message.ifBlank { "已请求中断任务" }, "info")
                refreshServerInstancesInternal(false, false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("中断任务失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 兼容旧调用方：中断当前实例任务。 */
    fun cancelServerDownload(id: String) = interruptServerTask(id)

    /** 中断 Geyser 安装任务。 */
    fun interruptServerGeyser(id: String) {
        val key = "server-geyser-cancel-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/geyser/cancel")
                val op = ServerModels.parseGeyserOperation(result)
                notify(op.message.ifBlank { "已请求中断 Geyser 安装" }, "info")
                loadServerGeyserInternal(id, notifyError = false)
                refreshServerInstancesInternal(false, false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("中断 Geyser 安装失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun loadEulaForServer(id: String) {
        loadEula()
    }

    /** 向选中实例的控制台发送命令；响应摘要写入 [lastServerCommand]，完整日志走 /api/logs/stream。 */
    fun sendServerCommand(id: String, command: String) {
        val cleaned = command.trim()
        if (cleaned.isEmpty()) {
            notify("命令不能为空", "warning")
            return
        }
        val key = "server-command-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/console/command",
                    buildJsonObject { put("command", cleaned) },
                )
                _lastServerCommand.value = ServerModels.parseCommandResult(result)
                refreshServerInstancesInternal(false, false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("执行控制台命令失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun broadcastServer(id: String, message: String) {
        val text = message.trim()
        if (text.isEmpty()) {
            notify("广播内容不能为空", "warning")
            return
        }
        val key = "server-broadcast-$id"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/broadcast",
                    buildJsonObject { put("message", text) },
                )
            },
            onSuccess = { result ->
                val parsed = ServerModels.parseCommandResult(result)
                _lastServerCommand.value = parsed
                "已以服务器身份广播：$text"
            },
            after = { refreshServerInstancesInternal(false, false) },
        )
    }

    fun runServerPlayerAction(
        id: String,
        player: String,
        action: String,
        reason: String = "",
        value: String = "",
    ) {
        val key = "server-player-$action-$player"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/players/" +
                        "${EngineApiClient.encodePathSegment(player)}/action",
                    buildJsonObject {
                        put("action", action)
                        put("reason", reason)
                        put("value", value)
                    },
                )
            },
            onSuccess = { result ->
                val obj = result as? JsonObject
                val output = obj?.str("output").orEmpty()
                "已对 $player 执行 $action" + if (output.isNotBlank()) "：${output.take(120)}" else ""
            },
            after = {
                refreshServerInstancesInternal(false, false)
                refreshServerPlayersInternal(false)
            },
        )
    }

    fun whitelistServer(id: String, action: String) {
        val key = "server-whitelist-$action"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/whitelist",
                    buildJsonObject { put("action", action) },
                )
            },
            onSuccess = { result ->
                val parsed = ServerModels.parseCommandResult(result)
                _lastServerCommand.value = parsed
                "白名单操作 $action 已执行" + if (parsed.output.isNotBlank()) "：${parsed.output.take(160)}" else ""
            },
        )
    }

    fun ensureServerJava(majorVersion: Int) {
        val key = "server-java-$majorVersion"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/server/java/ensure",
                    buildJsonObject { put("majorVersion", majorVersion) },
                )
            },
            onSuccess = { "已开始准备托管 Java $majorVersion（下载到 Aluer data/java）" },
            after = {
                delay(1200L)
                refreshServerJavaRuntimesInternal()
            },
        )
    }

    fun refreshServerJavaRuntimes() {
        scope.launch { refreshServerJavaRuntimesInternal() }
    }

    /** 部署向导中强制重新检测系统 Java 与 Aluer 托管 Java。 */
    fun detectSetupJavaRuntimes() {
        scope.launch {
            refreshJavaRuntimesInternal(
                path = "/api/setup/java/runtimes",
                query = mapOf("refresh" to "true"),
            )
        }
    }

    private suspend fun refreshServerJavaRuntimesInternal() {
        refreshJavaRuntimesInternal("/api/server/java/runtimes")
    }

    private suspend fun refreshJavaRuntimesInternal(path: String, query: Map<String, String> = emptyMap()) {
        _serverJavaRuntimes.update { it.copy(loading = true, error = null) }
        try {
            val element = api().get(path, query)
            val runtimes = ServerModels.parseJavaRuntimes(element)
            _serverJavaRuntimes.value = DataState(data = runtimes, loading = false, error = null)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _serverJavaRuntimes.update { it.copy(loading = false, error = e.readable()) }
        }
    }

    // ─── 插件/模组与平台目录 ───────────────────────────

    fun loadServerAddons(id: String) {
        scope.launch { loadServerAddonsInternal(id, notifyError = true) }
    }

    private suspend fun loadServerAddonsInternal(id: String, notifyError: Boolean) {
        val existing = _serverAddons.value.data
        _serverAddons.beginLoading(existing == null || existing.instanceId != id)
        try {
            val element = api().get("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/addons")
            _serverAddons.value = DataState(data = ServerModels.parseAddons(element), loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _serverAddons.failWith(e.readable())
            if (notifyError) notify("加载插件/模组失败：${e.readable()}", "warning")
        }
    }

    private fun applyAddonResult(element: JsonElement) {
        val parsed = ServerModels.parseAddonOperation(element)
        _serverAddons.value = DataState(data = parsed.addons, loading = false, error = null)
        val message = when {
            parsed.message.isNotBlank() -> parsed.message
            parsed.changedFiles.isEmpty() -> "未变化"
            parsed.restarting -> "已保存并提交重启任务"
            parsed.restartRequired -> "已保存；实例正在运行，需要重启后生效"
            else -> "已保存，将在下次启动时生效"
        }
        notify(message, "success")
        if (parsed.restarting) scope.launch { refreshServerInstancesInternal(false, false) }
    }

    fun uploadServerAddon(id: String, filePath: String, replace: Boolean = false, restart: Boolean = false) {
        val path = filePath.trim()
        if (path.isEmpty()) {
            notify("请输入插件/模组 .jar 文件路径", "warning")
            return
        }
        val key = "server-addon-upload-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { java.nio.file.Files.readAllBytes(java.nio.file.Path.of(path)) }
                if (bytes.isEmpty()) throw IllegalArgumentException("文件为空")
                val fileName = java.nio.file.Path.of(path).fileName.toString()
                val result = api().postBytes(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/addons",
                    bytes,
                    mapOf("filename" to fileName, "replace" to replace.toString(), "restart" to restart.toString()),
                )
                applyAddonResult(result)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("上传插件/模组失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun toggleServerAddon(id: String, fileName: String, restart: Boolean = false) {
        val key = "server-addon-toggle-$id-$fileName"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/addons/" +
                        "${EngineApiClient.encodePathSegment(fileName)}/toggle",
                    query = mapOf("restart" to restart.toString()),
                )
                applyAddonResult(result)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("切换插件/模组状态失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun deleteServerAddon(id: String, fileName: String, restart: Boolean = false) {
        val key = "server-addon-delete-$id-$fileName"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().delete(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/addons/" +
                        EngineApiClient.encodePathSegment(fileName),
                    mapOf("restart" to restart.toString()),
                )
                applyAddonResult(result)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("删除插件/模组失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    // ─── Geyser / Floodgate ────────────────────────────

    fun loadServerGeyser(id: String) {
        scope.launch { loadServerGeyserInternal(id, notifyError = true) }
    }

    /** 部署向导：查询指定平台与游戏版本的 Geyser/Floodgate 上游可用性。 */
    fun loadGeyserAvailability(platform: String, gameVersion: String) {
        val version = gameVersion.trim()
        if (platform.isBlank() || version.isEmpty()) {
            _geyserAvailability.value = DataState()
            return
        }
        _geyserAvailability.beginLoading(_geyserAvailability.value.data == null)
        scope.launch {
            try {
                val element = api().get(
                    "/api/server/geyser/availability",
                    mapOf("platform" to platform, "gameVersion" to version),
                )
                _geyserAvailability.value = DataState(
                    data = ServerModels.parseGeyserStatus(element),
                    loading = false,
                    error = null,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _geyserAvailability.value = DataState(
                    data = null,
                    loading = false,
                    error = e.readable(),
                )
            }
        }
    }

    private suspend fun fetchServerGeyser(id: String): ServerGeyserInfo =
        ServerModels.parseGeyserStatus(api().get("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/geyser"))

    private suspend fun loadServerGeyserInternal(id: String, notifyError: Boolean) {
        val existing = _serverGeyser.value.data
        _serverGeyser.beginLoading(existing == null || existing.instanceId != id)
        try {
            _serverGeyser.value = DataState(data = fetchServerGeyser(id), loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _serverGeyser.failWith(e.readable())
            if (notifyError) notify("加载 Geyser 状态失败：${e.readable()}", "warning")
        }
    }

    /** 安装/更新 Geyser（可选 Floodgate）；后台异步执行并轮询任务进度，任务日志窗口展示实时日志。 */
    fun installServerGeyser(
        id: String,
        floodgate: Boolean,
        bedrockPort: Int,
        restart: Boolean,
    ) {
        val key = "server-geyser-install-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val instanceName = _serverInstances.value.data?.items?.firstOrNull { it.id == id }?.name ?: id
        val taskId = beginTask(
            key = key,
            title = if (floodgate) "安装 Geyser 与 Floodgate" else "安装 Geyser",
            subtitle = "实例 $instanceName · Bedrock 端口 $bedrockPort",
            message = "提交 Geyser 安装任务…",
            logSources = setOf(LogSources.INSTALLER),
            instanceIds = setOf(id),
            totalSteps = 5,
        )
        scope.launch {
            bindCurrentTask(
                taskId = taskId,
                key = key,
                interrupt = {
                    scope.launch {
                        runCatching { api().post("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/geyser/cancel") }
                        runCatching { loadServerGeyserInternal(id, notifyError = false) }
                        delay(600L)
                        runCatching { loadServerGeyserInternal(id, notifyError = false) }
                    }
                },
            )
            val path = "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/geyser"
            try {
                updateTask(taskId, message = "提交 Geyser 安装任务…", completedSteps = 0)
                val body = buildJsonObject {
                    put("floodgate", floodgate)
                    put("bedrockPort", bedrockPort)
                    put("restart", restart)
                }
                val operation = ServerModels.parseGeyserOperation(api().post("$path/install", body))
                operation.geyser?.let { _serverGeyser.value = DataState(data = it, loading = false, error = null) }
                logTask(taskId, LogLevels.INFO, operation.message.ifBlank { "已开始安装 Geyser" })
                updateTask(taskId, message = operation.message.ifBlank { "正在安装 Geyser…" }, completedSteps = 1)

                var status = operation.geyser ?: fetchServerGeyser(id)
                _serverGeyser.value = DataState(data = status, loading = false, error = null)
                val deadline = System.currentTimeMillis() + 15 * 60 * 1000L
                while (status.installing) {
                    if (System.currentTimeMillis() > deadline) {
                        throw IllegalStateException("等待 Geyser 安装超时（15 分钟）")
                    }
                    delay(700L)
                    status = fetchServerGeyser(id)
                    _serverGeyser.value = DataState(data = status, loading = false, error = null)
                    val progress = (status.installProgressPercent / 100f).coerceIn(0f, 1f)
                    updateTask(
                        taskId = taskId,
                        message = status.installMessage.ifBlank { "正在安装 Geyser…" },
                        progress = progress,
                    )
                }
                if (!status.installError.isNullOrBlank()) {
                    throw IllegalStateException(status.installError)
                }
                updateTask(taskId, message = status.installMessage.ifBlank { "Geyser 安装完成" }, completedSteps = 5, progress = 1f)
                finishTask(
                    taskId,
                    success = true,
                    summary = status.installMessage.ifBlank { "Geyser 安装与自动配置完成" } +
                        if (status.warnings.isNotEmpty()) "（${status.warnings.first()}）" else "",
                )
                notify(status.installMessage.ifBlank { "Geyser 安装完成" }, "success")
                refreshServerInstancesInternal(showLoading = false, notifyError = false)
                loadServerAddonsInternal(id, notifyError = false)
                loadServerConfigInternal(id, notifyError = false)
                loadServerGeyserInternal(id, notifyError = false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                try {
                    val latest = fetchServerGeyser(id)
                    _serverGeyser.value = DataState(data = latest, loading = false, error = null)
                } catch (_: Exception) {
                    // 状态刷新失败不覆盖任务错误
                }
                val detail = e.readable()
                val summary = if (detail.startsWith("Geyser", ignoreCase = true)) detail else "Geyser 安装失败：$detail"
                finishTask(taskId, success = false, summary = summary)
                notify(summary, "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun uninstallServerGeyser(id: String, removeConfig: Boolean = false) {
        val key = "server-geyser-remove-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val operation = ServerModels.parseGeyserOperation(
                    api().delete(
                        "/api/server/instances/${EngineApiClient.encodePathSegment(id)}/geyser",
                        mapOf("removeConfig" to removeConfig.toString()),
                    ),
                )
                operation.geyser?.let { _serverGeyser.value = DataState(data = it, loading = false, error = null) }
                notify(operation.message.ifBlank { "已卸载 Geyser/Floodgate" }, "success")
                loadServerAddonsInternal(id, notifyError = false)
                loadServerConfigInternal(id, notifyError = false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("卸载 Geyser 失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun loadServerPlatforms() {
        scope.launch {
            if (_serverPlatforms.value.loading) return@launch
            _serverPlatforms.beginLoading(_serverPlatforms.value.data == null)
            try {
                val element = api().get("/api/server/platforms")
                _serverPlatforms.value = DataState(data = ServerModels.parsePlatforms(element), loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _serverPlatforms.failWith(e.readable())
            }
        }
    }

    fun loadPlatformVersions(platform: String, prerelease: Boolean = false) {
        scope.launch {
            _platformVersions.beginLoading(_platformVersions.value.data == null)
            try {
                val element = api().get(
                    "/api/server/platforms/${EngineApiClient.encodePathSegment(platform)}/versions",
                    mapOf("includePrereleases" to prerelease.toString()),
                )
                _platformVersions.value = DataState(data = ServerModels.parsePlatformVersions(element), loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _platformVersions.failWith(e.readable())
            }
        }
    }

    fun loadPlatformLoaders(platform: String, gameVersion: String, prerelease: Boolean = false) {
        if (gameVersion.isBlank()) return
        scope.launch {
            _platformLoaders.beginLoading(_platformLoaders.value.data == null)
            try {
                val element = api().get(
                    "/api/server/platforms/${EngineApiClient.encodePathSegment(platform)}/versions/" +
                        "${EngineApiClient.encodePathSegment(gameVersion)}/loaders",
                    mapOf("includePrereleases" to prerelease.toString()),
                )
                _platformLoaders.value = DataState(data = ServerModels.parsePlatformLoaders(element), loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _platformLoaders.failWith(e.readable())
            }
        }
    }

    // ─── Hooks ──────────────────────────────────────────

    private suspend fun refreshHooksInternal(showLoading: Boolean, notifyError: Boolean) {
        _hooks.beginLoading(showLoading)
        _hookHistory.beginLoading(false)
        try {
            val bootElement = api().get("/api/hooks")
            val boot = ModelsJson.parseHookBootstrap(bootElement.asObj())
            _hooks.value = DataState(data = boot, loading = false, error = null)
            try {
                val historyElement = api().get("/api/hooks/history", mapOf("limit" to "50"))
                val history = ModelsJson.parseItems(historyElement)
                    .map { ModelsJson.parseHookHistory(it) }
                _hookHistory.value = DataState(data = history, loading = false, error = null)
            } catch (e: Exception) {
                _hookHistory.failWith(e.readable())
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _hooks.failWith(e.readable())
            if (notifyError) notify("刷新 Hook 失败：${e.readable()}", "critical")
        }
    }

    /** 新建或更新 Hook；返回是否成功，供编辑对话框决定是否关闭。 */
    suspend fun saveHook(existingId: String?, body: JsonObject): Result<Unit> {
        return try {
            if (existingId.isNullOrBlank()) {
                api().post("/api/hooks", body)
            } else {
                api().put("/api/hooks/${EngineApiClient.encodePathSegment(existingId)}", body)
            }
            notify(if (existingId.isNullOrBlank()) "Hook 已创建" else "Hook 已更新", "success")
            refreshHooksInternal(false, false)
            Result.success(Unit)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = e.readable()
            notify("保存 Hook 失败：$msg", "critical")
            Result.failure(IllegalArgumentException(msg))
        }
    }

    fun deleteHook(id: String) {
        runAction(
            key = "hook-delete-$id",
            block = { client -> client.delete("/api/hooks/${EngineApiClient.encodePathSegment(id)}") },
            onSuccess = { "Hook $id 已删除" },
            after = {
                if (_hookTestOutcome.value?.hookId == id) _hookTestOutcome.value = null
                refreshHooksInternal(false, false)
            },
        )
    }

    /** 测试触发指定 Hook，并把原始响应与诊断信息暴露给页面。 */
    fun testHook(id: String) {
        val key = "hook-test-$id"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        _hookTestOutcome.value = HookTestOutcome(hookId = id, loading = true)
        scope.launch {
            try {
                val result = api().post("/api/hooks/${EngineApiClient.encodePathSegment(id)}/test")
                val obj = result.asObj()
                val outcome = HookTestOutcome(
                    hookId = id,
                    loading = false,
                    success = obj.boolOr("success"),
                    runId = obj.str("runId"),
                    rawResponse = obj.str("rawResponse"),
                    error = obj.str("error"),
                    skippedReason = obj.str("skippedReason"),
                    durationMs = obj.longOr("durationMs"),
                )
                _hookTestOutcome.value = outcome
                if (outcome.success) {
                    notify("Hook 测试通过（${outcome.durationMs} ms）", "success")
                } else {
                    val reason = outcome.error.ifBlank { outcome.skippedReason }.ifBlank { "未知原因" }
                    notify("Hook 测试未通过：$reason", "warning")
                }
                refreshHooksInternal(false, false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val msg = e.readable()
                _hookTestOutcome.value = HookTestOutcome(hookId = id, loading = false, error = msg)
                notify("Hook 测试请求失败：$msg", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    fun clearHookTestOutcome() {
        _hookTestOutcome.value = null
    }

    // ─── 模块 ───────────────────────────────────────────

    private suspend fun refreshModulesInternal(showLoading: Boolean, notifyError: Boolean) {
        _modules.beginLoading(showLoading)
        try {
            val element = api().get("/api/console/modules")
            val items = when (element) {
                is kotlinx.serialization.json.JsonArray -> element.mapNotNull { (it as? JsonObject)?.let(ModelsJson::parseModule) }
                is JsonObject -> element["items"]?.let { ModelsJson.parseItems(it) }
                    ?.map { ModelsJson.parseModule(it) }
                    ?: emptyList()
                else -> emptyList()
            }
            _modules.value = DataState(data = items, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _modules.failWith(e.readable())
            if (notifyError) notify("刷新模块失败：${e.readable()}", "critical")
        }
    }

    // ─── 网络 ───────────────────────────────────────────

    private suspend fun refreshNetworkInternal(showLoading: Boolean, notifyError: Boolean) {
        _networkOffenders.beginLoading(showLoading)
        _networkIncidents.beginLoading(showLoading)
        var firstError: String? = null
        try {
            val offenders = ModelsJson.parseItems(
                api().get("/api/security/network/offenders", mapOf("limit" to "20")),
            ).map { ModelsJson.parseOffender(it) }.filter { it.ip.isNotBlank() }
            _networkOffenders.value = DataState(data = offenders, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = e.readable()
            firstError = msg
            _networkOffenders.failWith(msg)
        }
        try {
            val incidents = ModelsJson.parseItems(
                api().get("/api/security/network/incidents", mapOf("limit" to "20")),
            ).map { ModelsJson.parseIncident(it) }
            _networkIncidents.value = DataState(data = incidents, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = firstError ?: e.readable()
            _networkIncidents.failWith(e.readable())
            if (firstError == null) firstError = e.readable()
        }
        if (notifyError && firstError != null) notify("刷新网络数据失败：$firstError", "critical")
    }

    /** 查询单个 IP 的风险画像。 */
    fun inspectNetworkIp(ip: String) {
        inspectNetworkIp(ip, showNotification = true)
    }

    private fun inspectNetworkIp(ip: String, showNotification: Boolean) {
        val target = ip.trim()
        if (target.isBlank()) {
            _networkInspect.value = DataState(error = "请输入要查询的 IP 地址")
            if (showNotification) notify("请输入要查询的 IP 地址", "warning")
            return
        }
        _networkInspect.beginLoading(showLoading = _networkInspect.value.data?.ip != target)
        scope.launch {
            try {
                val result = api().get("/api/security/network/ip", mapOf("ip" to target))
                val obj = result.asObj()
                val offender = ModelsJson.parseOffender(obj)
                _networkInspect.value = DataState(data = offender, loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val msg = e.readable()
                _networkInspect.failWith(msg)
                if (showNotification) notify("IP 查询失败：$msg", "critical")
            }
        }
    }

    fun clearNetworkInspect() {
        _networkInspect.value = DataState()
    }

    /** 隔离 IP（同时写 DDoS/防火墙/信誉黑名单并记录审计）。 */
    fun quarantineIp(ip: String, reason: String) = mutateNetwork(quarantine = true, ip = ip, reason = reason)

    /** 释放已隔离 IP。 */
    fun releaseIp(ip: String, reason: String) = mutateNetwork(quarantine = false, ip = ip, reason = reason)

    private fun mutateNetwork(quarantine: Boolean, ip: String, reason: String) {
        val action = if (quarantine) "quarantine" else "release"
        val target = ip.trim()
        if (target.isBlank()) {
            notify("IP 不能为空", "warning")
            return
        }
        val key = "network-$action"
        runAction(
            key = key,
            block = { client ->
                client.post(
                    "/api/security/network/$action",
                    query = mapOf(
                        "ip" to target,
                        "actor" to "aluer-desktop",
                        "reason" to reason.trim().ifBlank {
                            if (quarantine) "Desktop console quarantine" else "Desktop console release"
                        },
                    ),
                )
            },
            onSuccess = { result ->
                val obj = result.asObj()
                val status = obj.str("status")
                if (status == "invalid") {
                    notify(obj.strOr("message", "IP 不合法"), "warning")
                    return@runAction null
                }
                if (obj.str("ip").isNotBlank()) {
                    val offender = ModelsJson.parseOffender(obj)
                    _networkInspect.value = DataState(data = offender, loading = false, error = null)
                }
                if (quarantine) {
                    if (status == "quarantined") "IP $target 已隔离" else "隔离请求已提交"
                } else {
                    when (status) {
                        "released" -> "IP $target 已释放"
                        "not-quarantined" -> "IP $target 当前未被隔离，已确保解除封禁"
                        else -> "释放请求已提交"
                    }
                }
            },
            after = {
                refreshNetworkInternal(false, false)
                refreshOverviewInternal(false, false)
                refreshAuditInternal(false, false)
            },
        )
    }

    // ─── 审计 ───────────────────────────────────────────

    private suspend fun refreshAuditInternal(showLoading: Boolean, notifyError: Boolean) {
        _audit.beginLoading(showLoading)
        try {
            val element = api().get("/api/console/audit", mapOf("limit" to "200"))
            val feed = ModelsJson.parseAuditFeed(element.asObj())
            _audit.value = DataState(data = feed, loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _audit.failWith(e.readable())
            if (notifyError) notify("刷新审计失败：${e.readable()}", "critical")
        }
    }

    // ─── 日志 ───────────────────────────────────────────

    /** 启动引擎日志流（幂等）；未连接时自动退避重试，连接后由 [LogStreamClient] 负责重连。 */
    fun startLogStreaming() {
        if (!logStreamingStarted.compareAndSet(false, true)) return
        restartLogPipeline()
    }

    /** 手动刷新日志：重新拉取历史并重建 SSE 会话。 */
    fun refreshLogs() {
        startLogStreaming()
        restartLogPipeline()
    }

    private suspend fun refreshLogsInternal(showLoading: Boolean, notifyError: Boolean) {
        if (!logStreamingStarted.get()) {
            startLogStreaming()
            return
        }
        loadLogHistoryOnce(notifyError)
    }

    private fun restartLogPipeline() {
        logHistoryJob?.cancel()
        stopLogStreamClient()
        val generation = logGeneration.incrementAndGet()
        logHistoryJob = scope.launch {
            var attempt = 0
            while (isActive && generation == logGeneration.get()) {
                if (loadLogHistoryOnce(notifyError = false)) {
                    if (generation == logGeneration.get()) {
                        _logs.update { it.copy(loading = false, error = null) }
                        startLogStreamClient()
                    }
                    return@launch
                }
                attempt += 1
                delay(minOf(5_000L, 500L * attempt))
            }
        }
    }

    private suspend fun loadLogHistoryOnce(notifyError: Boolean): Boolean {
        _logs.update { it.copy(loading = it.entries.isEmpty(), error = null) }
        return try {
            val pageElement = api().get("/api/logs/history", mapOf("limit" to "5000"))
            val page: LogHistoryPage = LogModels.parseHistory(pageElement)
            val verbose = runCatching {
                LogModels.parseVerbose(api().get("/api/logs/settings"))
            }.getOrNull()
            _logs.update { state ->
                val local = state.entries.filter { it.seq <= 0L }
                val combined = (page.items + local).sortedWith(
                    compareBy<LogEntry> { it.timestamp }.thenBy { it.seq },
                )
                val trimmed = if (combined.size > MAX_LOG_ENTRIES) combined.takeLast(MAX_LOG_ENTRIES) else combined
                state.copy(
                    entries = trimmed,
                    loading = false,
                    error = null,
                    dropped = page.dropped,
                    latestSeq = maxOf(page.latestSeq, page.items.maxOfOrNull { it.seq } ?: 0L),
                    verbose = verbose ?: state.verbose,
                )
            }
            true
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = e.readable()
            _logs.update { it.copy(loading = false, error = msg) }
            if (notifyError) notify("加载日志历史失败：$msg", "critical")
            false
        }
    }

    private fun startLogStreamClient() {
        logStreamCollectJob?.cancel()
        runCatching { logStreamClient?.stop() }
        val generation = logGeneration.get()
        val client = LogStreamClient(
            baseUrlProvider = { _settings.value.engineUrl },
            tokenProvider = { _settings.value.token },
            scope = scope,
            onLog = { entry -> if (generation == logGeneration.get()) handleIncomingLog(entry) },
            onReady = { latestSeq, verbose ->
                if (generation == logGeneration.get()) {
                    val previous = _logs.value.latestSeq
                    if (latestSeq < previous) {
                        // 引擎重启后序号归零：清空旧引擎日志并重新拉取历史。
                        _logs.update { state ->
                            val local = state.entries.filter { it.seq <= 0L }
                            state.copy(entries = local, latestSeq = 0L, verbose = verbose)
                        }
                        scope.launch {
                            if (loadLogHistoryOnce(notifyError = false)) {
                                logStreamClient?.setAfterSeq(_logs.value.latestSeq)
                            }
                        }
                    } else if (verbose != _logs.value.verbose) {
                        _logs.update { it.copy(verbose = verbose) }
                    }
                }
            },
            onOverflow = {
                if (generation == logGeneration.get()) {
                    scope.launch {
                        if (loadLogHistoryOnce(notifyError = false)) {
                            logStreamClient?.setAfterSeq(_logs.value.latestSeq)
                        }
                    }
                }
            },
        )
        logStreamClient = client
        client.setAfterSeq(_logs.value.latestSeq)
        logStreamCollectJob = scope.launch {
            client.state.collect { state ->
                if (logStreamClient === client) {
                    _logs.update {
                        it.copy(
                            connected = state is StreamState.Connected,
                            streamState = state,
                        )
                    }
                }
            }
        }
        client.start()
    }

    private fun stopLogStreamClient() {
        logStreamCollectJob?.cancel()
        logStreamCollectJob = null
        runCatching { logStreamClient?.stop() }
        logStreamClient = null
        _logs.update { it.copy(connected = false, streamState = StreamState.Disconnected) }
    }

    private fun handleIncomingLog(entry: LogEntry) {
        if (_logs.value.paused) {
            _logs.update { it.copy(latestSeq = maxOf(it.latestSeq, entry.seq)) }
            return
        }
        synchronized(pendingLogLock) { pendingLogs.add(entry) }
        if (logFlushJob?.isActive != true) {
            logFlushJob = scope.launch {
                // 批量合并日志：120ms 一次，兼顾实时性与重组频率
                delay(120L)
                flushPendingLogs()
            }
        }
    }

    private fun flushPendingLogs() {
        val batch = synchronized(pendingLogLock) {
            if (pendingLogs.isEmpty()) return
            val copy = pendingLogs.toList()
            pendingLogs.clear()
            copy
        }
        _logs.update { state ->
            val fresh = batch.filter { it.seq > state.latestSeq }.sortedWith(LOG_ENTRY_ORDER)
            if (fresh.isEmpty()) return@update state
            state.copy(
                entries = mergeLogEntries(state.entries, fresh),
                latestSeq = maxOf(state.latestSeq, fresh.maxOf { it.seq }),
                loading = false,
                error = null,
            )
        }
    }

    private fun mergeLogEntries(existing: List<LogEntry>, incoming: List<LogEntry>): List<LogEntry> =
        mergeLogEntries(existing, incoming, MAX_LOG_ENTRIES)

    /** 记录一条桌面端本地日志（不作为引擎日志发送）。 */
    fun appendDesktopLog(level: String, message: String, logger: String = "log") {
        val entry = LogEntry(
            seq = -localLogSeq.incrementAndGet(),
            timestamp = System.currentTimeMillis(),
            level = LogLevels.normalize(level),
            source = LogSources.DESKTOP,
            logger = logger,
            thread = Thread.currentThread().name,
            message = message,
        )
        _logs.update { state ->
            state.copy(entries = mergeLogEntries(state.entries, listOf(entry)))
        }
    }

    /** 切换引擎 Verbose/Debug 日志级别（PUT /api/logs/settings）。 */
    fun setLogVerbose(enabled: Boolean) {
        val key = "logs-verbose"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().put(
                    "/api/logs/settings",
                    buildJsonObject { put("verbose", enabled) },
                )
                val obj = result as? JsonObject
                val actual = obj?.boolOr("verbose", enabled) ?: enabled
                _logs.update { it.copy(verbose = actual) }
                notify(if (actual) "Verbose 日志已开启（DEBUG/TRACE）" else "Verbose 日志已关闭", "success")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("切换 Verbose 失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 暂停/恢复日志追加；恢复时回补历史，避免暂停期间遗漏。 */
    fun setLogsPaused(paused: Boolean) {
        if (_logs.value.paused == paused) return
        _logs.update { it.copy(paused = paused) }
        if (!paused) {
            synchronized(pendingLogLock) { pendingLogs.clear() }
            scope.launch {
                if (loadLogHistoryOnce(notifyError = false)) {
                    logStreamClient?.setAfterSeq(_logs.value.latestSeq)
                }
            }
        }
    }

    /** 清空当前日志视图（仅本地展示，不影响引擎缓冲区）。 */
    fun clearLogsView() {
        _logs.update { it.copy(entries = emptyList()) }
    }

    private fun restartLogsIfStarted() {
        if (logStreamingStarted.get()) {
            _logs.update { it.copy(latestSeq = 0L, entries = it.entries.filter { e -> e.seq <= 0L }) }
            restartLogPipeline()
        }
    }

    // ─── 部署向导（JE/BE 分流与新建实例） ──────────────

    /** 从服务器页“新建实例”进入完整部署向导；不重置 onboarding 状态。 */
    fun openDeploymentWizard() {
        _deploymentWizard.value = DeploymentWizardRequest(DeploymentWizardMode.ADD_INSTANCE)
        _deploymentActionError.value = null
        _deploymentTask.value = null
        _deploymentRuntimes.value = DataState()
        _jeAddDeployment.value = null
        loadDeploymentTargets()
    }

    /** 关闭新增实例向导；取消时不写入任何实例。 */
    fun closeDeploymentWizard() {
        deploymentTaskPollJob?.cancel()
        deploymentTaskPollJob = null
        jeAddPollJob?.cancel()
        jeAddPollJob = null
        _deploymentWizard.value = null
        _deploymentTask.value = null
        _deploymentActionError.value = null
        _jeAddDeployment.value = null
    }

    fun loadDeploymentTargets() {
        _deploymentTargets.value = DataState(loading = true, data = _deploymentTargets.value.data, error = null)
        scope.launch {
            try {
                val element = api().get("/api/deployment/targets", mapOf("edition" to "BEDROCK"))
                val payload = DeploymentModels.parseTargets(element)
                _deploymentTargets.value = DataState(data = payload, loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _deploymentTargets.value = DataState(
                    data = _deploymentTargets.value.data,
                    loading = false,
                    error = e.readable(),
                )
            }
        }
    }

    fun loadDeploymentRuntimes(target: String) {
        val normalized = target.trim().uppercase()
        if (normalized.isEmpty()) return
        _deploymentRuntimes.value = DataState(loading = true, data = _deploymentRuntimes.value.data, error = null)
        scope.launch {
            try {
                val element = api().get("/api/deployment/runtimes", mapOf("target" to normalized))
                val payload = DeploymentModels.parseRuntimes(element)
                _deploymentRuntimes.value = DataState(data = payload, loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _deploymentRuntimes.value = DataState(
                    data = _deploymentRuntimes.value.data,
                    loading = false,
                    error = e.readable(),
                )
            }
        }
    }

    /** 准备运行时（托管下载或源码构建），返回异步任务并开始轮询。 */
    fun prepareDeploymentRuntime(target: String, source: String, version: String = "", path: String = "") {
        _deploymentActionError.value = null
        scope.launch {
            try {
                val body = buildJsonObject {
                    put("target", target.trim().uppercase())
                    put("source", source.trim().uppercase())
                    if (version.isNotBlank()) put("version", version.trim())
                    if (path.isNotBlank()) put("path", path.trim())
                }
                val result = api().post("/api/deployment/runtimes/prepare", body)
                val task = DeploymentModels.parseTask(result)
                if (task == null) {
                    _deploymentActionError.value = "运行时任务响应格式无效"
                } else {
                    _deploymentTask.value = task
                    pollDeploymentTask(task.id, refreshRuntimesFor = target)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                _deploymentActionError.value = message
                notify("准备运行时失败：$message", "critical")
            }
        }
    }

    /** 提交基岩版实例部署；返回异步任务并开始轮询。 */
    fun startBedrockDeploy(request: BedrockDeployRequestInfo) {
        _deploymentActionError.value = null
        scope.launch {
            try {
                val body = buildJsonObject {
                    if (request.name.isNotBlank()) put("name", request.name.trim())
                    if (request.id.isNotBlank()) put("id", request.id.trim())
                    put("target", request.target.trim().uppercase())
                    if (request.version.isNotBlank()) put("version", request.version.trim())
                    put("runtimeSource", request.runtimeSource.trim().uppercase())
                    if (request.runtimePath.isNotBlank()) put("runtimePath", request.runtimePath.trim())
                    if (request.runtimeVersion.isNotBlank()) put("runtimeVersion", request.runtimeVersion.trim())
                    request.serverPort?.let { put("serverPort", it) }
                    request.extraPort?.let { put("extraPort", it) }
                    request.rconPort?.let { put("rconPort", it) }
                    request.memoryMb?.let { put("memoryMb", it) }
                    put("autoStart", request.autoStart)
                    put("acceptLicense", request.acceptLicense)
                    if (request.properties.isNotEmpty()) {
                        put("properties", JsonObject(request.properties.mapValues { JsonPrimitive(it.value) }))
                    }
                }
                val result = api().post("/api/deployment/instances", body)
                val obj = result as? JsonObject
                val task = DeploymentModels.parseTask(obj?.get("task") ?: result)
                if (task == null) {
                    _deploymentActionError.value = "部署任务响应格式无效"
                } else {
                    _deploymentTask.value = task
                    pollDeploymentTask(task.id, refreshRuntimesFor = null)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                _deploymentActionError.value = message
                notify("启动部署失败：$message", "critical")
            }
        }
    }

    fun cancelDeploymentTask() {
        val task = _deploymentTask.value ?: return
        if (!task.running) return
        scope.launch {
            try {
                api().post("/api/deployment/tasks/${EngineApiClient.encodePathSegment(task.id)}/cancel")
                notify("已请求中断部署任务", "info")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("中断任务失败：${e.readable()}", "critical")
            }
        }
    }

    fun clearDeploymentTask() {
        deploymentTaskPollJob?.cancel()
        deploymentTaskPollJob = null
        _deploymentTask.value = null
        _deploymentActionError.value = null
    }

    private fun pollDeploymentTask(taskId: String, refreshRuntimesFor: String?) {
        deploymentTaskPollJob?.cancel()
        deploymentTaskPollJob = scope.launch {
            var lastLogCount = -1
            while (isActive) {
                try {
                    val element = api().get("/api/deployment/tasks/${EngineApiClient.encodePathSegment(taskId)}")
                    val task = DeploymentModels.parseTask(element)
                    if (task == null) {
                        _deploymentActionError.value = "部署任务查询返回无效数据"
                        break
                    }
                    _deploymentTask.value = task
                    if (!task.running) {
                        if (task.succeeded) {
                            refreshServerInstancesInternal(false, false)
                            if (!refreshRuntimesFor.isNullOrBlank()) {
                                loadDeploymentRuntimes(refreshRuntimesFor)
                            }
                        }
                        break
                    }
                    lastLogCount = task.logs.size
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    _deploymentActionError.value = e.readable()
                    break
                }
                delay(if (lastLogCount < 0) 250L else 400L)
            }
        }
    }

    /** 完成 BE 部署：新增实例保留 onboarding；首次启动则标记 onboarding 已完成。 */
    fun finishBedrockDeployment(instanceId: String, firstRun: Boolean = false) {
        deploymentTaskPollJob?.cancel()
        deploymentTaskPollJob = null
        _deploymentWizard.value = null
        _deploymentTask.value = null
        _deploymentActionError.value = null
        _deploymentRuntimes.value = DataState()
        if (firstRun) {
            runCatching { onboardingStore.markCompleted("bedrock") }
            _onboarding.value = onboardingStore.load()
            wizardForced = false
            setupPollJob?.cancel()
            setupPollJob = null
        }
        _selectedServerId.value = instanceId
        _currentPage.value = AppPage.SERVER
        scope.launch {
            refreshServerInstancesInternal(false, false)
            runCatching { refreshOverviewInternal(false, false) }
            runCatching { refreshHealthInternal() }
        }
        if (!firstRun) notify("实例已创建并选中", "success")
    }

    /** Java 版“新建实例”：创建实例 → 触发下载 → 轮询该实例直到可进入 EULA/已就绪/失败。 */
    fun startJeAddInstanceDeployment(
        platformId: String,
        platformName: String,
        gameVersion: String,
        loaderVersion: String,
        memoryMb: Int,
        serverPort: Int?,
        rconPort: Int?,
        javaPath: String?,
        autoStart: Boolean = true,
    ) {
        jeAddPollJob?.cancel()
        jeAddPollJob = null
        _jeAddDeployment.value = DataState(loading = true)
        var createdId: String? = null
        var downloadStarted = false
        jeAddPollJob = scope.launch {
            try {
                val createBody = buildJsonObject {
                    put("name", "${platformName.ifBlank { platformId }} 实例")
                    put("memoryMb", memoryMb)
                    serverPort?.let { put("serverPort", it) }
                    rconPort?.let { put("rconPort", it) }
                    put("autoStart", autoStart)
                    put("platform", platformId)
                    put("paperVersion", gameVersion)
                    put("gameVersion", gameVersion)
                    if (loaderVersion.isNotBlank()) put("loaderVersion", loaderVersion)
                }
                val created = ServerModels.parseInstance(api().post("/api/server/instances", createBody).asObj())
                if (created.id.isBlank()) error("创建实例响应缺少实例 ID")
                createdId = created.id
                _selectedServerId.value = created.id
                _jeAddDeployment.value = DataState(
                    data = JeAddDeploymentInfo(
                        instanceId = created.id,
                        name = created.name,
                        phase = "DOWNLOADING",
                        message = "实例已创建，正在启动下载任务…",
                    ),
                    loading = false,
                )
                val downloadBody = buildJsonObject {
                    put("version", gameVersion)
                    put("gameVersion", gameVersion)
                    if (loaderVersion.isNotBlank()) put("loaderVersion", loaderVersion)
                    put("memoryMb", memoryMb)
                    serverPort?.let { put("serverPort", it) }
                    rconPort?.let { put("rconPort", it) }
                    javaPath?.takeIf { it.isNotBlank() }?.let { put("javaPath", it) }
                }
                api().post(
                    "/api/server/instances/${EngineApiClient.encodePathSegment(created.id)}/download",
                    downloadBody,
                )
                downloadStarted = true
                pollJeAddDeployment(created.id, created.name)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                val id = createdId
                if (id != null && !downloadStarted) {
                    runCatching {
                        api().delete(
                            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}",
                            mapOf("deleteFiles" to "true"),
                        )
                    }
                }
                _jeAddDeployment.value = DataState(
                    data = JeAddDeploymentInfo(
                        instanceId = id.orEmpty(),
                        phase = "FAILED",
                        error = message,
                        message = "创建/提交部署失败",
                        terminal = true,
                        success = false,
                    ),
                    loading = false,
                    error = message,
                )
            }
        }
    }

    private suspend fun pollJeAddDeployment(instanceId: String, name: String) {
        var startedAt = System.currentTimeMillis()
        while (coroutineContext.isActive) {
            val element = api().get("/api/server/instances/${EngineApiClient.encodePathSegment(instanceId)}")
            val instance = ServerModels.parseInstance(element.asObj())
            val phase = instance.phase.uppercase()
            val job = instance.activeJob
            val success = phase in setOf("READY", "STOPPED", "EULA_PENDING")
            val failed = phase == "FAILED" || (instance.lastError?.isNotBlank() == true && job == null &&
                phase !in setOf("NOT_CONFIGURED", "DOWNLOADING", "INSTALLING", "INITIALIZING", "STARTING_SERVER", "CONNECTING_RCON"))
            val terminal = success || failed
            val info = JeAddDeploymentInfo(
                instanceId = instanceId,
                name = instance.name.ifBlank { name },
                phase = phase,
                progressPercent = job?.progressPercent ?: if (success) 100 else 0,
                message = job?.message?.takeIf { it.isNotBlank() } ?: when (phase) {
                    "DOWNLOADING" -> "正在下载服务端文件…"
                    "INSTALLING" -> "正在安装服务端…"
                    "INITIALIZING" -> "正在初始化服务端…"
                    "EULA_PENDING" -> "下载完成，需要同意 Minecraft EULA"
                    "READY" -> "服务端已就绪并启动"
                    "STOPPED" -> "服务端已安装并停止"
                    "FAILED" -> "部署失败"
                    else -> phase
                },
                error = instance.lastError ?: job?.error.orEmpty(),
                terminal = terminal,
                success = success,
            )
            _jeAddDeployment.value = DataState(data = info, loading = false, error = if (failed) info.error.ifBlank { "部署失败" } else null)
            if (terminal) break
            if (System.currentTimeMillis() - startedAt > 30 * 60 * 1000L) {
                _jeAddDeployment.value = DataState(
                    data = info.copy(
                        terminal = true,
                        success = false,
                        error = "等待实例部署超时（30 分钟）",
                        message = "部署超时",
                    ),
                    loading = false,
                    error = "等待实例部署超时（30 分钟）",
                )
                break
            }
            delay(600)
        }
    }

    /** 进入刚部署的 Java 实例（下载完成或待同意 EULA）。 */
    fun finishJeAddDeployment(instanceId: String) {
        jeAddPollJob?.cancel()
        jeAddPollJob = null
        _jeAddDeployment.value = null
        _deploymentWizard.value = null
        _selectedServerId.value = instanceId
        _currentPage.value = AppPage.SERVER
        scope.launch {
            refreshServerInstancesInternal(false, false)
            runCatching { refreshOverviewInternal(false, false) }
        }
    }

    fun cancelJeAddDeployment() {
        jeAddPollJob?.cancel()
        jeAddPollJob = null
        _jeAddDeployment.value = null
    }

    /** 取消尚未完成的 Java 新增实例部署，并回滚实例记录与目录，避免留下半成品。 */
    fun abortJeAddDeployment() {
        val info = _jeAddDeployment.value?.data
        jeAddPollJob?.cancel()
        jeAddPollJob = null
        _jeAddDeployment.value = null
        val id = info?.instanceId.orEmpty()
        if (id.isBlank()) return
        scope.launch {
            try {
                val current = ServerModels.parseInstance(
                    api().get("/api/server/instances/${EngineApiClient.encodePathSegment(id)}").asObj(),
                )
                val phase = current.phase.uppercase()
                if (phase !in setOf("READY", "STOPPED", "EULA_PENDING")) {
                    runCatching {
                        api().post("/api/server/instances/${EngineApiClient.encodePathSegment(id)}/download/cancel")
                    }
                    runCatching {
                        api().delete(
                            "/api/server/instances/${EngineApiClient.encodePathSegment(id)}",
                            mapOf("deleteFiles" to "true"),
                        )
                    }
                    refreshServerInstancesInternal(false, false)
                }
            } catch (_: Exception) {
                // 实例可能尚未创建或已被用户处理，忽略回滚查询失败
            }
        }
    }

    // ─── 首次启动部署向导 / 自托管 ─────────────────────

    /** 开始轮询 /api/setup/status；仅向导显示期间调用。 */
    fun startSetupPolling() {
        if (setupPollJob?.isActive == true) return
        setupPollJob = scope.launch {
            while (isActive) {
                if (_onboarding.value.completed && !wizardForced) return@launch
                refreshSetupStatusInternal(notifyError = false)
                delay(700L)
            }
        }
    }

    fun stopSetupPolling() {
        setupPollJob?.cancel()
        setupPollJob = null
    }

    fun refreshSetupStatus() {
        scope.launch { refreshSetupStatusInternal(notifyError = false) }
    }

    private suspend fun refreshSetupStatusInternal(notifyError: Boolean) {
        _setupStatus.update { if (it.data == null) it.copy(loading = true) else it }
        try {
            val element = api().get("/api/setup/status")
            val status = SetupModels.parseStatus(element)
            _setupStatus.value = DataState(data = status, loading = false, error = null)
            maybeAutoCompleteFromStatus(status)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            val msg = e.readable()
            _setupStatus.update { it.copy(loading = false, error = msg) }
            if (notifyError) notify("读取自托管状态失败：$msg", "critical")
        }
    }

    private fun maybeAutoCompleteFromStatus(status: SetupStatus) {
        if (!status.isReady || _onboarding.value.completed || wizardForced) return
        completeOnboarding(if (isRemoteConnection()) "remote" else "selfhosted", silent = true)
    }

    /** 当前连接是否指向非本机回环的远程引擎。 */
    private fun isRemoteConnection(): Boolean = DesktopSettings.isRemoteTarget(_settings.value)

    fun loadPaperVersions(includePrereleases: Boolean = false) {
        _paperVersions.value = DataState(loading = true, data = _paperVersions.value.data)
        scope.launch {
            try {
                val element = api().get(
                    "/api/setup/paper/versions",
                    mapOf("includePrereleases" to includePrereleases.toString()),
                )
                val catalog = SetupModels.parsePaperCatalog(element)
                _paperVersions.value = DataState(data = catalog, loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val msg = e.readable()
                _paperVersions.update { it.copy(loading = false, error = msg) }
                notify("加载 Paper 版本目录失败：$msg", "critical")
            }
        }
    }

    /** 加载指定 Paper 版本的构建列表（可选包含实验/预发布 build）。 */
    fun loadPaperBuilds(version: String, includePrereleases: Boolean = false) {
        val normalized = version.trim()
        if (normalized.isEmpty()) return
        _paperBuilds.value = DataState(loading = true)
        scope.launch {
            try {
                val element = api().get(
                    "/api/setup/paper/versions/${EngineApiClient.encodePathSegment(normalized)}/builds",
                    mapOf("includePrereleases" to includePrereleases.toString()),
                )
                _paperBuilds.value = DataState(data = SetupModels.parseBuilds(element), loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                _paperBuilds.update { it.copy(loading = false, error = e.readable()) }
            }
        }
    }

    fun loadEula() {
        _eula.value = DataState(loading = true, data = _eula.value.data)
        scope.launch {
            try {
                val element = api().get("/api/setup/eula")
                _eula.value = DataState(data = SetupModels.parseEula(element), loading = false, error = null)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val msg = e.readable()
                _eula.update { it.copy(loading = false, error = msg) }
            }
        }
    }

    /** 提交自托管下载请求（异步任务）；成功返回后向导依赖轮询状态推进步骤。 */
    fun startSelfHostDownload(
        version: String,
        serverDir: String,
        memoryMb: Int,
        serverPort: Int,
        rconPort: Int,
        javaPath: String = "",
        platform: String = "PAPER",
        loaderVersion: String = "",
        installGeyser: Boolean = false,
        installFloodgate: Boolean = false,
        geyserBedrockPort: Int? = null,
    ) {
        val key = "setup-download"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val body = buildJsonObject {
                    put("version", version)
                    put("gameVersion", version)
                    put("platform", platform)
                    if (loaderVersion.isNotBlank()) put("loaderVersion", loaderVersion)
                    put("serverDir", serverDir)
                    put("memoryMb", memoryMb)
                    put("serverPort", serverPort)
                    put("rconPort", rconPort)
                    if (javaPath.isNotBlank()) put("javaPath", javaPath)
                    if (installGeyser) {
                        put("installGeyser", true)
                        put("installFloodgate", installFloodgate)
                        if (geyserBedrockPort != null) put("geyserBedrockPort", geyserBedrockPort)
                    }
                }
                val result = api().post("/api/setup/selfhost/download", body)
                val obj = result as? JsonObject
                val stateEl = obj?.get("state") ?: result
                val parsed = runCatching { SetupModels.parseStatus(stateEl) }.getOrNull()
                val job = SetupModels.parseJob(obj?.get("job") ?: obj?.get("activeJob"))
                _setupStatus.update { state ->
                    val base = parsed ?: state.data ?: SetupStatus()
                    val merged = if (base.phase.isBlank() || base.phase == "NOT_CONFIGURED") {
                        base.copy(phase = "DOWNLOADING", activeJob = job ?: base.activeJob)
                    } else {
                        base.copy(activeJob = job ?: base.activeJob)
                    }
                    DataState(data = merged, loading = false, error = null)
                }
                appendDesktopLog("INFO", "已提交 $platform $version 部署任务", "setup")
                startSetupPolling()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("启动 $platform 部署任务失败：${e.readable()}", "critical")
                _setupStatus.update { it.copy(error = e.readable()) }
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 中断向导当前下载/安装/初始化任务。 */
    fun interruptSetupTask() {
        val key = "setup-task-interrupt"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post("/api/setup/download/cancel")
                val obj = result as? JsonObject
                val cancelled = obj?.boolOr("cancelled", false) ?: false
                notify(if (cancelled) "已请求中断当前任务" else "当前没有可中断的任务", if (cancelled) "info" else "warning")
                val stateEl = obj?.get("state") ?: result
                applySetupStatusResponse(stateEl)
                refreshSetupStatusInternal(notifyError = false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("中断任务失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 兼容旧调用方：中断当前向导任务。 */
    fun cancelDownload() = interruptSetupTask()

    /** 同意 EULA：引擎写 eula.txt 并自动进入初始化流程。 */
    fun agreeEula() {
        val key = "setup-eula-agree"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post("/api/setup/eula/agree")
                applySetupStatusResponse(result)
                appendDesktopLog("INFO", "用户已同意 Minecraft EULA，开始自动初始化服务端", "setup")
                startSetupPolling()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("同意 EULA 失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 拒绝 EULA 并退出应用；不写 eula.txt、不初始化服务端。 */
    fun declineEulaAndExit(onExit: () -> Unit) {
        scope.launch {
            runCatching { api().post("/api/setup/eula/decline") }
            appendDesktopLog("INFO", "用户拒绝 EULA，退出部署", "setup")
            onExit()
        }
    }

    fun retryInitialize() {
        val key = "setup-initialize"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = api().post("/api/setup/initialize")
                applySetupStatusResponse(result)
                startSetupPolling()
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("重试初始化失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    private fun applySetupStatusResponse(element: JsonElement) {
        val obj = element as? JsonObject
        val stateEl = when {
            obj == null -> element
            obj.containsKey("phase") || obj.containsKey("selfHosted") -> obj
            obj.containsKey("state") -> obj["state"]!!
            else -> element
        }
        val status = runCatching { SetupModels.parseStatus(stateEl) }.getOrNull() ?: return
        val job = SetupModels.parseJob(obj?.get("job") ?: obj?.get("activeJob"))
        _setupStatus.value = DataState(
            data = if (job != null) status.copy(activeJob = job) else status,
            loading = false,
            error = null,
        )
        maybeAutoCompleteFromStatus(status)
    }

    /** 标记部署向导完成并进入主界面（自托管成功或用户选择连接已有引擎）。 */
    fun completeOnboarding(mode: String = "selfhosted", silent: Boolean = false) {
        runCatching { onboardingStore.markCompleted(mode) }
        _onboarding.value = onboardingStore.load()
        wizardForced = false
        setupPollJob?.cancel()
        setupPollJob = null
        _currentPage.value = AppPage.OVERVIEW
        if (!silent) notify("部署已完成，欢迎使用 Aluer ServerUtility", "success")
        refreshCurrent()
    }

    /** 设置页“打开部署”：清除本地完成标记并回到部署向导；不删除已有服务端。 */
    fun restartSetupWizard() {
        runCatching { onboardingStore.reset() }
        _onboarding.value = onboardingStore.load()
        wizardForced = true
        _setupStatus.value = DataState()
        _paperVersions.value = DataState()
        _eula.value = DataState()
        _currentPage.value = AppPage.OVERVIEW
        startSetupPolling()
    }

    /**
     * 向导“连接已有引擎”入口：验证连接、切换 API 目标并探测远程初始化状态。
     *
     * 若远程引擎启用了自托管且尚未初始化服务端，则保持首次向导未完成，让 SetupWizard
     * 继续使用远程 `/api/setup` 接口完成平台选择、下载、EULA 与初始化；否则直接进入管理界面。
     */
    suspend fun connectRemoteEngine(url: String, token: String): RemoteConnectOutcome {
        DesktopSettings.validateEngineUrl(url)?.let {
            return RemoteConnectOutcome(ok = false, message = it)
        }
        val normalizedUrl = url.trim().trimEnd('/')
        when (val probe = testConnection(normalizedUrl, token)) {
            is ConnectionProbe.Failure -> return RemoteConnectOutcome(ok = false, message = probe.message)
            is ConnectionProbe.Success -> Unit
        }
        val updated = _settings.value.copy(
            engineUrl = normalizedUrl,
            token = token,
            launchMode = DesktopSettings.MODE_REMOTE,
            embedded = false,
        )
        if (!saveConnectionSettings(updated, notifySaved = false)) {
            return RemoteConnectOutcome(ok = false, message = "保存远程连接设置失败")
        }
        refreshSetupStatusInternal(notifyError = false)
        refreshServerInstancesInternal(showLoading = false, notifyError = false)
        val status = _setupStatus.value.data
        val instances = _serverInstances.value.data
        val selfhostEnabled = status?.enabled == true || instances?.enabled == true
        val defaultReady = status != null && (
            status.phase.equals("READY", true) ||
                status.phase.equals("STOPPED", true) ||
                status.serverRunning
            )
        val anyReady = instances?.items?.any {
            it.phase.equals("READY", true) || it.phase.equals("STOPPED", true)
        } == true
        val hasInitialized = defaultReady || anyReady
        val needsDeployment = selfhostEnabled && !hasInitialized
        if (!needsDeployment) {
            runCatching { onboardingStore.markCompleted("remote") }
            _onboarding.value = onboardingStore.load()
            wizardForced = false
            setupPollJob?.cancel()
            setupPollJob = null
            _currentPage.value = if (hasInitialized) AppPage.SERVER else AppPage.OVERVIEW
            notify("已连接远程引擎，可开始管理", "success")
            refreshCurrent()
        } else {
            notify("已连接远程引擎，请继续完成服务端初始化", "info")
        }
        val message = when {
            needsDeployment -> "连接成功，请继续在远程引擎上初始化服务端"
            hasInitialized -> "已连接远程引擎，已检测到受管服务端"
            !selfhostEnabled -> "已连接远程引擎（未启用自托管，可直接管理）"
            else -> "已连接远程引擎"
        }
        return RemoteConnectOutcome(
            ok = true,
            message = message,
            needsDeployment = needsDeployment,
            hasInitializedServer = hasInitialized,
            setupStatus = status,
        )
    }

    // ─── 前台任务进度与日志 ─────────────────────────────

    private data class TaskSpec(
        val title: String,
        val subtitle: String = "",
        val message: String = "开始执行…",
        val logSources: Set<String> = emptySet(),
        val instanceIds: Set<String> = emptySet(),
        val totalSteps: Int? = null,
    )

    /** 关闭任务日志窗口；运行中的任务需先中断，结束后的任务可由用户关闭。 */
    fun dismissTask() {
        val current = _taskProgress.value ?: return
        if (current.outcome == TaskOutcome.RUNNING) return
        taskAutoDismissJob?.cancel()
        taskAutoDismissJob = null
        clearActiveTaskRefs()
        _taskProgress.value = null
    }

    /** 中断当前前台任务（任务窗口“中断任务”按钮）。 */
    fun interruptActiveTask() {
        val current = _taskProgress.value ?: return
        if (current.outcome != TaskOutcome.RUNNING || current.interruptRequested) return
        val job = activeTaskJob
        val key = activeTaskKey
        val handler = activeTaskInterrupt
        clearActiveTaskRefs()
        if (key != null) _busyActions.update { it - key }
        _taskProgress.update { state ->
            if (state?.id == current.id && state.outcome == TaskOutcome.RUNNING) {
                state.copy(
                    outcome = TaskOutcome.INTERRUPTED,
                    interruptRequested = false,
                    message = "任务已中断",
                    finishedAt = System.currentTimeMillis(),
                )
            } else {
                state
            }
        }
        runCatching { handler?.invoke() }
        runCatching { job?.cancel() }
    }

    private suspend fun bindCurrentTask(taskId: String?, key: String? = null, interrupt: (() -> Unit)? = null) {
        if (taskId == null) return
        val current = _taskProgress.value ?: return
        if (current.id != taskId) return
        if (current.outcome != TaskOutcome.RUNNING) {
            coroutineContext[Job]?.cancel()
            return
        }
        activeTaskJob = coroutineContext[Job]
        activeTaskKey = key
        activeTaskInterrupt = interrupt
    }

    private fun clearActiveTaskRefs() {
        activeTaskJob = null
        activeTaskKey = null
        activeTaskInterrupt = null
    }

    private fun beginTask(
        key: String,
        title: String,
        subtitle: String = "",
        message: String = "开始执行…",
        logSources: Set<String> = emptySet(),
        instanceIds: Set<String> = emptySet(),
        totalSteps: Int? = null,
    ): String {
        taskAutoDismissJob?.cancel()
        taskAutoDismissJob = null
        val taskId = "$key-${taskSeq.incrementAndGet()}"
        _taskProgress.value = TaskProgress(
            id = taskId,
            title = title,
            subtitle = subtitle,
            message = message,
            progress = totalSteps?.takeIf { it > 0 }?.let { 0f },
            totalSteps = totalSteps,
            startedAt = System.currentTimeMillis(),
            logSources = logSources,
            instanceIds = instanceIds,
        )
        // 任务窗口需要实时日志；日志页尚未打开时也按需启动日志流。
        startLogStreaming()
        return taskId
    }

    private fun updateTask(
        taskId: String,
        message: String? = null,
        completedSteps: Int? = null,
        totalSteps: Int? = null,
        progress: Float? = null,
    ) {
        _taskProgress.update { current ->
            if (current?.id != taskId) return@update current
            val completed = completedSteps ?: current.completedSteps
            val total = totalSteps ?: current.totalSteps
            val nextProgress = progress ?: when {
                total != null && total > 0 -> (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                else -> current.progress
            }
            current.copy(
                message = message ?: current.message,
                completedSteps = completed,
                totalSteps = total,
                progress = nextProgress,
            )
        }
    }

    private fun logTask(taskId: String, level: String, message: String) {
        val entry = LogEntry(
            seq = -1_000_000_000L - taskLogSeq.incrementAndGet(),
            timestamp = System.currentTimeMillis(),
            level = LogLevels.normalize(level),
            source = LogSources.DESKTOP,
            logger = "task",
            thread = Thread.currentThread().name,
            message = message,
        )
        _taskProgress.update { current ->
            if (current?.id != taskId) {
                current
            } else {
                current.copy(logs = (current.logs + entry).takeLast(500))
            }
        }
    }

    private fun finishTask(taskId: String, success: Boolean, summary: String) {
        val current = _taskProgress.value ?: return
        if (current.id != taskId) return
        if (current.outcome != TaskOutcome.RUNNING) return
        clearActiveTaskRefs()
        logTask(taskId, if (success) LogLevels.INFO else LogLevels.ERROR, summary)
        _taskProgress.update { state ->
            if (state?.id != taskId) {
                state
            } else {
                state.copy(
                    outcome = if (success) TaskOutcome.SUCCEEDED else TaskOutcome.FAILED,
                    message = summary,
                    progress = if (success) 1f else state.progress,
                    finishedAt = System.currentTimeMillis(),
                )
            }
        }
        taskAutoDismissJob?.cancel()
        taskAutoDismissJob = null
        if (success) {
            taskAutoDismissJob = scope.launch {
                delay(1600L)
                if (_taskProgress.value?.id == taskId) _taskProgress.value = null
            }
        }
    }

    // ─── 通用动作执行器 ─────────────────────────────────

    /**
     * 执行一个带 busy 锁、错误归一化与成功提示的动作。
     *
     * @param key busyActions 中的唯一键，防止同一动作被重复点击
     * @param block 实际 API 调用
     * @param onSuccess 根据响应计算成功提示；返回 null 表示由调用方自行提示
     * @param after 成功后的状态刷新
     * @param task 可选的前台任务描述；非 null 时显示任务日志窗口
     */
    private fun runAction(
        key: String,
        block: suspend (EngineApiClient) -> JsonElement,
        onSuccess: (JsonElement) -> String? = { "操作成功" },
        after: suspend () -> Unit = {},
        task: TaskSpec? = null,
    ) {
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val taskId = task?.let {
            beginTask(
                key = key,
                title = it.title,
                subtitle = it.subtitle,
                message = it.message,
                logSources = it.logSources,
                instanceIds = it.instanceIds,
                totalSteps = it.totalSteps,
            ).also { id -> logTask(id, LogLevels.INFO, it.message) }
        }
        scope.launch {
            bindCurrentTask(taskId, key)
            try {
                val result = block(api())
                val message = onSuccess(result)
                if (message != null) notify(message, "success")
                taskId?.let { updateTask(it, message = message ?: "操作完成，正在刷新状态…") }
                var afterError: String? = null
                try {
                    after()
                } catch (c: CancellationException) {
                    throw c
                } catch (error: Exception) {
                    afterError = error.readable()
                    notify("操作成功，但后续刷新失败：$afterError", "warning")
                }
                if (taskId != null) {
                    if (afterError == null) {
                        finishTask(taskId, true, message ?: "操作成功")
                    } else {
                        finishTask(taskId, false, "操作成功，但后续刷新失败：$afterError")
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                taskId?.let { finishTask(it, false, "操作失败：$message") }
                notify("操作失败：$message", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    // ─── 全量配置中心 ────────────────────────────────────

    /** 加载引擎全量配置快照（GET /api/config）。 */
    fun loadEngineConfig() {
        scope.launch { loadEngineConfigInternal(notifyError = true) }
    }

    private suspend fun loadEngineConfigInternal(notifyError: Boolean) {
        _configSnapshot.beginLoading(_configSnapshot.value.data == null)
        try {
            val element = api().get("/api/config")
            _configSnapshot.value = DataState(data = ConfigModels.parseSnapshot(element), loading = false, error = null)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            _configSnapshot.failWith(e.readable())
            if (notifyError) notify("加载引擎配置失败：${e.readable()}", "critical")
        }
    }

    /** 保存引擎配置修改（PUT /api/config）；返回结果供设置页更新状态。 */
    suspend fun saveEngineConfig(changes: Map<String, JsonElement>): Result<ConfigUpdateResult> {
        if (changes.isEmpty()) return Result.failure(IllegalArgumentException("没有需要保存的配置变更"))
        return try {
            val body = buildJsonObject {
                put("changes", JsonObject(changes))
            }
            val element = api().put("/api/config", body)
            val result = ConfigModels.parseUpdateResult(element)
            if (result.snapshot.groups.isNotEmpty()) {
                _configSnapshot.value = DataState(data = result.snapshot, loading = false, error = null)
            } else {
                loadEngineConfigInternal(notifyError = false)
            }
            val restartText = if (result.restartRequired.isNotEmpty()) {
                "；需重启生效：${result.restartRequired.joinToString(", ")}"
            } else ""
            notify("配置已保存${if (result.applied.isNotEmpty()) "（已实时应用 ${result.applied.size} 项）" else ""}$restartText", "success")
            Result.success(result)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            notify("保存配置失败：${e.readable()}", "critical")
            Result.failure(e)
        }
    }

    // ─── 设置、主题与连接测试 ───────────────────────────

    /** 切换深浅主题并立即持久化；默认浅色主题在 [DesktopSettings] 中定义。 */
    fun toggleTheme() {
        persistQuietly(_settings.value.copy(darkTheme = !_settings.value.darkTheme))
    }

    /** 顶栏自动刷新开关。 */
    fun setAutoRefresh(enabled: Boolean) {
        persistQuietly(_settings.value.copy(autoRefresh = enabled))
    }

    /** 修改轮询/页面刷新间隔（秒）。 */
    fun setRefreshInterval(seconds: Int) {
        val error = DesktopSettings.validateRefreshInterval(seconds)
        if (error != null) {
            notify(error, "warning")
            return
        }
        persistQuietly(_settings.value.copy(refreshIntervalSeconds = seconds))
    }

    /** 仅写不触发重连的轻量设置更新。 */
    private fun persistQuietly(updated: DesktopSettings) {
        val normalized = updated.normalized()
        val old = _settings.value
        try {
            settingsStore.save(normalized)
        } catch (e: Exception) {
            notify("保存设置失败：${e.message ?: "磁盘写入错误"}", "critical")
            return
        }
        _settings.value = normalized
        if (old.refreshIntervalSeconds != normalized.refreshIntervalSeconds || old.autoRefresh != normalized.autoRefresh) {
            restartPolling()
        }
    }

    /**
     * 保存完整设置（设置页「保存并应用」）。
     *
     * 校验引擎地址/间隔/端口，写入 `<Aluer目录>/data/desktop-settings.json`；
     * 当地址或令牌变化时重建 API 客户端与 SSE 连接并立即刷新数据。
     */
    fun saveConnectionSettings(updated: DesktopSettings, notifySaved: Boolean = true): Boolean {
        DesktopSettings.validateEngineUrl(updated.engineUrl)?.let {
            notify(it, "warning")
            return false
        }
        DesktopSettings.validateRefreshInterval(updated.refreshIntervalSeconds)?.let {
            notify(it, "warning")
            return false
        }
        if (updated.embeddedPort !in 0..65535) {
            notify("内嵌引擎端口必须在 0–65535 之间", "warning")
            return false
        }
        val old = _settings.value
        val normalizedUrl = updated.engineUrl.trim().trimEnd('/')
        // 地址变化且调用方未显式改模式时（如设置页 settings.copy），按新地址重算连接模式，
        // 避免把远程引擎继续标记为 LOCAL（向导会误用本机目录）；显式切模式的调用方（连接已有引擎）保持不变。
        val inferredMode = when {
            updated.embedded -> DesktopSettings.MODE_LOCAL
            old.engineUrl != normalizedUrl && updated.launchMode == old.launchMode ->
                DesktopSettings.launchModeForUrl(normalizedUrl)
            else -> updated.launchMode
        }
        val normalized = updated.copy(engineUrl = normalizedUrl, launchMode = inferredMode).normalized()
        return try {
            settingsStore.save(normalized)
            _settings.value = normalized
            val connChanged = old.engineUrl != normalized.engineUrl || old.token != normalized.token
            if (connChanged) {
                apiClient = createClient(normalized)
                _connection.value = ConnectionStatus(ConnectionKind.CONNECTING, "正在连接 ${normalized.engineUrl}…")
                if (old.engineUrl != normalized.engineUrl) resetEngineCaches() else _overview.value = DataState(loading = true)
                restartStream()
                restartLogsIfStarted()
                scope.launch {
                    refreshOverviewInternal(showLoading = true, notifyError = true)
                    refreshHealthInternal()
                }
            }
            if (old.refreshIntervalSeconds != normalized.refreshIntervalSeconds || old.autoRefresh != normalized.autoRefresh) {
                restartPolling()
            }
            if (notifySaved) notify("设置已保存", "success")
            true
        } catch (e: Exception) {
            notify("保存设置失败：${e.message ?: "磁盘写入错误"}", "critical")
            false
        }
    }

    /** 用任意地址与令牌做一次健康探测（不改变当前连接）。 */
    suspend fun testConnection(url: String, token: String): ConnectionProbe {
        DesktopSettings.validateEngineUrl(url)?.let { return ConnectionProbe.Failure(it) }
        return try {
            val client = EngineApiClient(
                baseUrl = url.trim().trimEnd('/'),
                tokenProvider = { token },
                timeout = Duration.ofSeconds(5),
            )
            val result = client.get("/api/health")
            val obj = result as? JsonObject ?: return ConnectionProbe.Failure("健康接口返回的不是 JSON 对象")
            val report = ModelsJson.parseHealth(obj)
            ConnectionProbe.Success(
                message = "连接成功：${report.status}，已运行 ${report.uptimeSeconds} 秒，版本 ${report.version.ifBlank { "-" }}",
                health = report,
            )
        } catch (e: Exception) {
            ConnectionProbe.Failure(e.readable())
        }
    }

    // ─── 内嵌引擎 ───────────────────────────────────────

    /** 启动内嵌引擎；就绪后把引擎地址更新为该子进程的本地端口并重连。 */
    fun startEmbedded(
        jarPath: String = _settings.value.engineJarPath,
        workingDir: String = _settings.value.workingDir,
        port: Int = _settings.value.embeddedPort,
    ) {
        val key = "embedded-start"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val taskId = beginTask(
            key = key,
            title = "切换运行模式 → 启动内嵌引擎",
            subtitle = "启动本地引擎子进程并等待健康检查",
            message = "正在准备内嵌引擎…",
            logSources = setOf(LogSources.DESKTOP),
        )
        logTask(taskId, LogLevels.INFO, "正在定位 JAR、工作目录与可用端口…")
        scope.launch {
            bindCurrentTask(
                taskId = taskId,
                key = key,
                interrupt = { scope.launch { runCatching { embeddedManager.stop() } } },
            )
            val initialLogCount = embeddedLogs.value.size
            val logWatcher = launch {
                var seen = initialLogCount
                embeddedLogs.collect { lines ->
                    if (lines.size < seen) seen = 0
                    lines.drop(seen).forEach { line ->
                        if (line.isNotBlank()) logTask(taskId, LogLevels.INFO, line.trim())
                    }
                    seen = lines.size
                }
            }
            val stateWatcher = launch {
                embeddedManager.state.collect { state ->
                    when (state) {
                        is EmbeddedState.Starting -> {
                            updateTask(taskId, message = state.message.ifBlank { "正在启动内嵌引擎…" })
                            logTask(taskId, LogLevels.INFO, state.message.ifBlank { "正在启动内嵌引擎…" })
                        }
                        is EmbeddedState.Running -> updateTask(taskId, message = "内嵌引擎已就绪：${state.baseUrl}")
                        is EmbeddedState.Stopping -> updateTask(taskId, message = "正在停止内嵌引擎…")
                        is EmbeddedState.Failed -> updateTask(taskId, message = "启动失败：${state.message}")
                        is EmbeddedState.Exited -> updateTask(taskId, message = state.message)
                        EmbeddedState.Stopped -> Unit
                    }
                }
            }
            try {
                val config = EmbeddedEngineConfig(
                    jarPath = jarPath,
                    workingDir = workingDir,
                    preferredPort = port,
                    token = _settings.value.token,
                    ioMode = EngineIoMode.TERMINAL,
                    agentJarPath = _settings.value.agentJarPath,
                    verbose = _settings.value.verbose,
                )
                val state = embeddedManager.start(config)
                when (state) {
                    is EmbeddedState.Running -> {
                        val updated = _settings.value.copy(
                            engineUrl = state.baseUrl,
                            embedded = true,
                            engineJarPath = jarPath.trim(),
                            workingDir = workingDir.trim(),
                            embeddedPort = state.port,
                        )
                        val old = _settings.value
                        runCatching { settingsStore.save(updated.normalized()) }
                        _settings.value = updated.normalized()
                        apiClient = createClient(_settings.value)
                        _connection.value = ConnectionStatus(
                            ConnectionKind.CONNECTING,
                            "内嵌引擎已就绪，正在连接 ${state.baseUrl}…",
                        )
                        resetEngineCaches()
                        restartStream()
                        appendDesktopLog("INFO", "内嵌引擎已就绪：${state.baseUrl}（PID ${state.pid}）", "embedded")
                        restartLogsIfStarted()
                        if (old.refreshIntervalSeconds != _settings.value.refreshIntervalSeconds) restartPolling()
                        refreshOverviewInternal(showLoading = true, notifyError = false)
                        refreshHealthInternal()
                        val summary = "内嵌引擎已就绪：${state.baseUrl}（PID ${state.pid}）"
                        logTask(taskId, LogLevels.INFO, summary)
                        finishTask(taskId, true, summary)
                        notify(summary, "success")
                    }
                    is EmbeddedState.Failed -> {
                        appendDesktopLog("ERROR", "内嵌引擎启动失败：${state.message}", "embedded")
                        finishTask(taskId, false, "内嵌引擎启动失败：${state.message}")
                        notify("内嵌引擎启动失败：${state.message}", "critical")
                    }
                    is EmbeddedState.Exited -> {
                        appendDesktopLog("ERROR", state.message, "embedded")
                        finishTask(taskId, false, state.message)
                        notify(state.message, "critical")
                    }
                    else -> {
                        finishTask(taskId, false, "内嵌引擎未启动")
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                appendDesktopLog("ERROR", "内嵌引擎启动失败：$message", "embedded")
                finishTask(taskId, false, "内嵌引擎启动失败：$message")
                notify("内嵌引擎启动失败：$message", "critical")
            } finally {
                logWatcher.cancel()
                stateWatcher.cancel()
                _busyActions.update { it - key }
            }
        }
    }

    /** 停止内嵌引擎；同时把 embedded 标记落盘为 false，避免下次启动再次自动拉起。 */
    fun stopEmbedded() {
        val key = "embedded-stop"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        val taskId = beginTask(
            key = key,
            title = "切换运行模式 → 停止内嵌引擎",
            subtitle = "断开内嵌引擎连接并回收子进程",
            message = "正在停止内嵌引擎…",
            logSources = setOf(LogSources.DESKTOP),
        )
        logTask(taskId, LogLevels.INFO, "正在请求内嵌引擎优雅停止…")
        scope.launch {
            bindCurrentTask(taskId, key)
            try {
                embeddedManager.stop()
                // 内嵌引擎是用户显式停止的：主动断开 SSE，避免对已关闭端口持续指数退避重连。
                streamCollectJob?.cancel()
                streamCollectJob = null
                runCatching { streamClient?.stop() }
                streamClient = null
                _streamState.value = StreamState.Disconnected
                val old = _settings.value
                if (old.embedded) {
                    persistQuietly(old.copy(embedded = false))
                }
                _connection.value = ConnectionStatus(ConnectionKind.DISCONNECTED, "内嵌引擎已停止")
                stopLogStreamClient()
                appendDesktopLog("INFO", "内嵌引擎已停止", "embedded")
                updateTask(taskId, message = "内嵌引擎已停止", progress = 1f)
                finishTask(taskId, true, "内嵌引擎已停止")
                notify("内嵌引擎已停止", "info")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val message = e.readable()
                finishTask(taskId, false, "停止内嵌引擎失败：$message")
                notify("停止内嵌引擎失败：$message", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }
}
