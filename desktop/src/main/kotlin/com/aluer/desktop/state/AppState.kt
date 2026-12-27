package com.aluer.desktop.state

import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.data.AcpAgentInfo
import com.aluer.desktop.data.AgentDetail
import com.aluer.desktop.data.AgentInfo
import com.aluer.desktop.data.AuditFeed
import com.aluer.desktop.data.ConnectionProbe
import com.aluer.desktop.data.EngineApiClient
import com.aluer.desktop.data.EngineApiException
import com.aluer.desktop.data.HealthReport
import com.aluer.desktop.data.HookBootstrap
import com.aluer.desktop.data.HookHistoryItem
import com.aluer.desktop.data.ModelsJson
import com.aluer.desktop.data.ModuleInfo
import com.aluer.desktop.data.NetworkIncident
import com.aluer.desktop.data.NetworkOffender
import com.aluer.desktop.data.OverviewData
import com.aluer.desktop.data.OverviewStreamClient
import com.aluer.desktop.data.ProfileInfo
import com.aluer.desktop.data.PromptResult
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
import com.aluer.desktop.embedded.EmbeddedState
import com.aluer.protocol.env.EnvironmentProfileJson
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
    OVERVIEW("总览", "实时态势、护盾、健康与快捷处置"),
    AGENTS("Agents", "Minecraft / ACP Agent 清单、事件与受控命令"),
    ACP("ACP 工作台", "Environment Profile、ACP Agent 与 Prompt"),
    HOOKS("Hooks", "生命周期 Hook 定义、测试与运行历史"),
    ENVIRONMENT("环境", "Environment Profile 脱敏展示与 JSON 编辑"),
    MODULES("模块", "Mirage Shield、内核与协同模块目录"),
    NETWORK("网络", "风险 IP、网络事件、查询与隔离释放"),
    AUDIT("审计", "审计事件、网络事件、护盾切换与告警过滤"),
    SETTINGS("设置", "连接、主题、刷新与内嵌引擎"),
}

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
class AppState(
    initialSettings: DesktopSettings,
    private val settingsStore: SettingsStore,
    private val embeddedManager: EmbeddedEngineManager = EmbeddedEngineManager(),
    private val apiClientFactory: (String, () -> String?) -> EngineApiClient = { url, token ->
        EngineApiClient(baseUrl = url, tokenProvider = token)
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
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

    private val _busyActions = MutableStateFlow<Set<String>>(emptySet())
    val busyActions: StateFlow<Set<String>> = _busyActions.asStateFlow()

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
                if (page != AppPage.OVERVIEW && page != AppPage.SETTINGS) {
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
            else -> scope.launch { refreshPageInternal(page, showLoading = dataMissing(page), notifyError = true) }
        }
    }

    private fun dataMissing(page: AppPage): Boolean = when (page) {
        AppPage.AGENTS -> _agents.value.data == null
        AppPage.ACP -> _profiles.value.data == null && _acpAgents.value.data == null
        AppPage.HOOKS -> _hooks.value.data == null
        AppPage.ENVIRONMENT -> _profiles.value.data == null
        AppPage.MODULES -> _modules.value.data == null
        AppPage.NETWORK -> _networkOffenders.value.data == null && _networkIncidents.value.data == null
        AppPage.AUDIT -> _audit.value.data == null
        else -> true
    }

    private suspend fun refreshPageInternal(page: AppPage, showLoading: Boolean, notifyError: Boolean) {
        when (page) {
            AppPage.OVERVIEW -> {
                refreshOverviewInternal(showLoading, notifyError)
                refreshHealthInternal()
            }
            AppPage.AGENTS -> refreshAgentsInternal(showLoading, notifyError)
            AppPage.ACP -> {
                refreshProfilesInternal(showLoading, notifyError)
                refreshAcpAgentsInternal(showLoading, notifyError)
            }
            AppPage.HOOKS -> refreshHooksInternal(showLoading, notifyError)
            AppPage.ENVIRONMENT -> refreshProfilesInternal(showLoading, notifyError)
            AppPage.MODULES -> refreshModulesInternal(showLoading, notifyError)
            AppPage.NETWORK -> refreshNetworkInternal(showLoading, notifyError)
            AppPage.AUDIT -> refreshAuditInternal(showLoading, notifyError)
            AppPage.SETTINGS -> Unit
        }
    }

    /** 顶栏手动刷新：总览/健康 + 当前页；失败时弹 Snackbar。 */
    fun refreshCurrent() {
        val page = _currentPage.value
        scope.launch {
            refreshOverviewInternal(showLoading = _overview.value.data == null, notifyError = true)
            refreshHealthInternal()
            if (page != AppPage.OVERVIEW && page != AppPage.SETTINGS) {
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
        _promptResult.value = DataState(loading = true)
        scope.launch {
            try {
                val result = api().post(
                    "/api/acp/agents/${EngineApiClient.encodePathSegment(id)}/prompt",
                    buildJsonObject {
                        put("prompt", prompt)
                        put("timeoutSeconds", timeoutSeconds.coerceIn(5, 600))
                    },
                )
                val parsed = ModelsJson.parsePromptResult(result.asObj())
                _promptResult.value = DataState(data = parsed, loading = false, error = null)
                notify("Prompt 已完成（${parsed.stopReason.ifBlank { parsed.status }}）", "success")
                refreshAcpAgentsInternal(false, false)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                val msg = e.readable()
                _promptResult.value = DataState(loading = false, error = msg)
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

    // ─── 通用动作执行器 ─────────────────────────────────

    /**
     * 执行一个带 busy 锁、错误归一化与成功提示的动作。
     *
     * @param key busyActions 中的唯一键，防止同一动作被重复点击
     * @param block 实际 API 调用
     * @param onSuccess 根据响应计算成功提示；返回 null 表示由调用方自行提示
     * @param after 成功后的状态刷新
     */
    private fun runAction(
        key: String,
        block: suspend (EngineApiClient) -> JsonElement,
        onSuccess: (JsonElement) -> String? = { "操作成功" },
        after: suspend () -> Unit = {},
    ) {
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
            try {
                val result = block(api())
                val message = onSuccess(result)
                if (message != null) notify(message, "success")
                try {
                    after()
                } catch (c: CancellationException) {
                    throw c
                } catch (error: Exception) {
                    notify("操作成功，但后续刷新失败：${error.readable()}", "warning")
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("操作失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    // ─── 设置、主题与连接测试 ───────────────────────────

    /** 切换深浅主题并立即持久化；默认深色主题在 [DesktopSettings] 中定义。 */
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
     * 校验引擎地址/间隔/端口，写入 `~/.aluer/desktop-settings.json`；
     * 当地址或令牌变化时重建 API 客户端与 SSE 连接并立即刷新数据。
     */
    fun saveConnectionSettings(updated: DesktopSettings): Boolean {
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
        val normalized = updated.copy(engineUrl = updated.engineUrl.trim().trimEnd('/')).normalized()
        val old = _settings.value
        return try {
            settingsStore.save(normalized)
            _settings.value = normalized
            val connChanged = old.engineUrl != normalized.engineUrl || old.token != normalized.token
            if (connChanged) {
                apiClient = createClient(normalized)
                _connection.value = ConnectionStatus(ConnectionKind.CONNECTING, "正在连接 ${normalized.engineUrl}…")
                if (old.engineUrl != normalized.engineUrl) resetEngineCaches() else _overview.value = DataState(loading = true)
                restartStream()
                scope.launch {
                    refreshOverviewInternal(showLoading = true, notifyError = true)
                    refreshHealthInternal()
                }
            }
            if (old.refreshIntervalSeconds != normalized.refreshIntervalSeconds || old.autoRefresh != normalized.autoRefresh) {
                restartPolling()
            }
            notify("设置已保存", "success")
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
        scope.launch {
            try {
                val config = EmbeddedEngineConfig(
                    jarPath = jarPath,
                    workingDir = workingDir,
                    preferredPort = port,
                    token = _settings.value.token,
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
                        if (old.refreshIntervalSeconds != _settings.value.refreshIntervalSeconds) restartPolling()
                        refreshOverviewInternal(showLoading = true, notifyError = false)
                        refreshHealthInternal()
                        notify("内嵌引擎已就绪：${state.baseUrl}（PID ${state.pid}）", "success")
                    }
                    is EmbeddedState.Failed -> notify("内嵌引擎启动失败：${state.message}", "critical")
                    is EmbeddedState.Exited -> notify(state.message, "critical")
                    else -> Unit
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("内嵌引擎启动失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }

    /** 停止内嵌引擎；同时把 embedded 标记落盘为 false，避免下次启动再次自动拉起。 */
    fun stopEmbedded() {
        val key = "embedded-stop"
        if (key in _busyActions.value) return
        _busyActions.update { it + key }
        scope.launch {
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
                notify("内嵌引擎已停止", "info")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                notify("停止内嵌引擎失败：${e.readable()}", "critical")
            } finally {
                _busyActions.update { it - key }
            }
        }
    }
}
