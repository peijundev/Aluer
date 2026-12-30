package com.aluer.acp

import com.aluer.protocol.acp.ACP_PROTOCOL_VERSION
import com.aluer.protocol.acp.AcpEmptyResponse
import com.aluer.protocol.acp.AcpImplementation
import com.aluer.protocol.acp.AcpJson
import com.aluer.protocol.acp.AcpMethods
import com.aluer.protocol.acp.AgentCapabilities
import com.aluer.protocol.acp.AuthenticateParams
import com.aluer.protocol.acp.AcpAuthMethod
import com.aluer.protocol.acp.AuthenticateResponse
import com.aluer.protocol.acp.ClientCapabilities
import com.aluer.protocol.acp.ConfigOptionSelection
import com.aluer.protocol.acp.ConfigOptionsClientCapabilities
import com.aluer.protocol.acp.ContentBlock
import com.aluer.protocol.acp.ElicitationCreateParams
import com.aluer.protocol.acp.FileSystemCapabilities
import com.aluer.protocol.acp.InitializeParams
import com.aluer.protocol.acp.InitializeResponse
import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.JsonRpcId
import com.aluer.protocol.acp.JsonRpcNotification
import com.aluer.protocol.acp.JsonRpcRequest
import com.aluer.protocol.acp.JsonRpcResponse
import com.aluer.protocol.acp.McpServerConfig
import com.aluer.protocol.acp.ReadTextFileParams
import com.aluer.protocol.acp.ReadTextFileResponse
import com.aluer.protocol.acp.SessionCancelParams
import com.aluer.protocol.acp.SessionClientCapabilities
import com.aluer.protocol.acp.SessionLoadParams
import com.aluer.protocol.acp.SessionLoadResponse
import com.aluer.protocol.acp.SessionNewParams
import com.aluer.protocol.acp.SessionNewResponse
import com.aluer.protocol.acp.SessionPromptParams
import com.aluer.protocol.acp.SessionPromptResponse
import com.aluer.protocol.acp.SessionRequestPermissionParams
import com.aluer.protocol.acp.SessionRequestPermissionResponse
import com.aluer.protocol.acp.SessionUpdate
import com.aluer.protocol.acp.SessionUpdateParams
import com.aluer.protocol.acp.StopReason
import com.aluer.protocol.acp.TerminalCreateParams
import com.aluer.protocol.acp.TerminalCreateResponse
import com.aluer.protocol.acp.TerminalKillParams
import com.aluer.protocol.acp.TerminalOutputParams
import com.aluer.protocol.acp.TerminalOutputResponse
import com.aluer.protocol.acp.TerminalReleaseParams
import com.aluer.protocol.acp.TerminalWaitForExitParams
import com.aluer.protocol.acp.TerminalWaitForExitResponse
import com.aluer.protocol.acp.WriteTextFileParams
import com.aluer.protocol.acp.WriteTextFileResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * AcpClient 运行配置。
 *
 * @property clientInfo 客户端自报名称/标题/版本，写入 initialize.params.clientInfo
 * @property clientCapabilities 声明客户端支持的 Agent->Client 回调能力
 * @property requestTimeout initialize/session/new/authenticate 等控制类请求的超时
 * @property promptTimeout session/prompt 请求的默认超时（长任务可调用时单独覆盖）
 * @property log 日志输出回调；默认写 stderr，测试可注入收集器
 */
data class AcpClientConfig(
    val clientInfo: AcpImplementation = AcpImplementation(
        name = "aluer-serverguard",
        title = "Aluer ServerUtility",
        version = "5.2.0"
    ),
    val clientCapabilities: ClientCapabilities = ClientCapabilities(
        fs = FileSystemCapabilities(readTextFile = true, writeTextFile = true),
        terminal = true,
        plan = true,
        session = SessionClientCapabilities(
            configOptions = ConfigOptionsClientCapabilities(boolean = true)
        )
    ),
    val requestTimeout: Duration = 60.seconds,
    val promptTimeout: Duration = 10.minutes,
    val log: (String) -> Unit = { message -> System.err.println("[aluer-acp] $message") }
)

/**
 * 一次 prompt 的完整结果。
 *
 * [stopReason] 为 Agent 返回的停止原因；[updates] 为原始协议更新序列；
 * [events] 为映射后的内部事件序列，便于引擎直接推送/持久化。
 */
data class AcpPromptResult(
    val stopReason: StopReason,
    val updates: List<SessionUpdate>,
    val events: List<AcpEvent>
)

/**
 * ACP 客户端运行时。
 *
 * 负责：
 * - 通过 [JsonRpcTransport] 完成 initialize 握手（校验 protocolVersion、保存 agentCapabilities/agentInfo/authMethods）；
 * - 封装 authenticate、session/new、session/load、session/prompt、session/cancel；
 * - 注册并分发 Agent -> Client 回调：session/update、session/request_permission、fs 系列、terminal 系列；
 * - 将 session/update 映射为内部事件，通过按 sessionId 隔离的 [SharedFlow] 与 prompt 回调流式输出；
 * - 将 session/request_permission 交给 [PermissionHandler]（自动策略或挂起等待外部审批）；
 * - 对不支持或越权的请求返回明确的 JSON-RPC 错误响应。
 *
 * 生命周期：创建后调用 [initialize]，随后 [newSession]/[prompt]；结束时调用 [close] 或 [closeGracefully]。
 *
 * @param transport JSON-RPC 传输（通常为 [StdioJsonRpcTransport]）
 * @param permissionHandler 权限代理；默认使用 ASK 模式的 [DefaultPermissionHandler]
 * @param fsHandler 文件回调处理器；为 null 时拒绝 fs 系列回调
 * @param terminalHandler 终端回调处理器；为 null 时拒绝 terminal 系列回调
 * @param eventMapper session/update 到内部事件的映射器
 * @param config 客户端配置
 * @param processManager 可选的子进程管理器，用于关闭时兜底终止进程
 */
class AcpClient(
    private val transport: JsonRpcTransport,
    private val permissionHandler: PermissionHandler = DefaultPermissionHandler(),
    private val fsHandler: FsHandler? = null,
    private val terminalHandler: TerminalHandler? = null,
    private val eventMapper: AcpEventMapper = AcpEventMapper(),
    private val config: AcpClientConfig = AcpClientConfig(),
    private val processManager: AcpProcessManager? = null
) : AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    private val initializeMutex = Mutex()

    @Volatile
    private var cachedInitializeResponse: InitializeResponse? = null

    /** Agent 协商后的 ACP 协议版本；initialize 前为 0。 */
    @Volatile
    var protocolVersion: Int = 0
        private set

    /** Agent 能力声明；initialize 后可用。 */
    @Volatile
    var agentCapabilities: AgentCapabilities? = null
        private set

    /** Agent 实现信息；initialize 后可用。 */
    @Volatile
    var agentInfo: AcpImplementation? = null
        private set

    /** Agent 支持的认证方式；initialize 后可用。 */
    @Volatile
    var authMethods: List<AcpAuthMethod> = emptyList()
        private set

    /** 挂起中的权限审批请求，直接透出 permissionHandler 的状态流给 UI/网关。 */
    val pendingPermissions: StateFlow<List<PendingPermissionRequest>>
        get() = permissionHandler.pending

    /** 按 sessionId 隔离的事件流；使用 SharedFlow 支持多个订阅者（引擎网关 + 调试 UI）。 */
    private val sessionFlows = ConcurrentHashMap<String, MutableSharedFlow<AcpEvent>>()

    /** 当前 prompt 调用注册的 session/update 回调，支持同一会话并发读取（实际通常单 prompt）。 */
    private val sessionUpdateCallbacks =
        ConcurrentHashMap<String, CopyOnWriteArrayList<suspend (SessionUpdate) -> Unit>>()

    init {
        // 在构造时注册传输层回调，保证后台读循环一旦启动即可把消息路由到本客户端
        transport.notificationHandler = { notification -> handleNotification(notification) }
        transport.requestHandler = { request -> handleIncomingRequest(request) }
        transport.errorHandler = { error -> log("传输层错误: ${error.message ?: error.javaClass.simpleName}") }
        transport.closeHandler = { cause ->
            if (cause != null) {
                log("JSON-RPC 传输异常关闭: ${cause.message ?: cause.javaClass.simpleName}")
            } else {
                log("JSON-RPC 传输已关闭")
            }
        }
    }

    /**
     * 执行 initialize 握手。
     *
     * 校验：
     * 1. 返回的 protocolVersion 必须等于 [ACP_PROTOCOL_VERSION]，否则抛出 [AcpProtocolException]；
     * 2. 解析并保存 agentCapabilities（缺失时视为空能力）、agentInfo、authMethods；
     * 3. 幂等：重复调用返回首次成功结果，避免重复握手破坏 Agent 状态。
     */
    suspend fun initialize(): InitializeResponse {
        cachedInitializeResponse?.let { return it }
        return initializeMutex.withLock {
            cachedInitializeResponse?.let { return@withLock it }
            ensureOpen()
            val effectiveCapabilities = effectiveClientCapabilities()
            val params = InitializeParams(
                protocolVersion = ACP_PROTOCOL_VERSION,
                clientCapabilities = effectiveCapabilities,
                clientInfo = config.clientInfo
            )
            val result: InitializeResponse = requestDecoded(
                method = AcpMethods.INITIALIZE,
                params = params,
                paramsSerializer = InitializeParams.serializer(),
                responseSerializer = InitializeResponse.serializer(),
                timeout = config.requestTimeout
            )
            if (result.protocolVersion != ACP_PROTOCOL_VERSION) {
                throw AcpProtocolException(
                    "Agent 返回不兼容的 ACP 协议版本 ${result.protocolVersion}，客户端仅支持 $ACP_PROTOCOL_VERSION"
                )
            }
            // 校验并保存能力：缺失 agentCapabilities 时按空能力处理，保证后续能力判断不 NPE
            val capabilities = result.agentCapabilities ?: AgentCapabilities()
            protocolVersion = result.protocolVersion
            agentCapabilities = capabilities
            agentInfo = result.agentInfo
            authMethods = result.authMethods
            initialized.set(true)
            val normalized = result.copy(agentCapabilities = capabilities)
            cachedInitializeResponse = normalized
            log(
                "initialize 成功: agent=${result.agentInfo?.name ?: "unknown"}, " +
                    "version=${result.agentInfo?.version ?: "unknown"}, " +
                    "protocolVersion=${result.protocolVersion}, loadSession=${capabilities.loadSession}, " +
                    "authMethods=${result.authMethods.size}"
            )
            normalized
        }
    }

    /**
     * 调用 authenticate 完成认证。
     *
     * @param methodId 取值来自 initialize 响应的 authMethods[].id
     */
    suspend fun authenticate(methodId: String): AuthenticateResponse {
        ensureInitialized()
        if (methodId.isBlank()) throw AcpProtocolException("authenticate 的 methodId 不能为空")
        val response: AuthenticateResponse = requestDecoded(
            method = AcpMethods.AUTHENTICATE,
            params = AuthenticateParams(methodId = methodId),
            paramsSerializer = AuthenticateParams.serializer(),
            responseSerializer = AuthenticateResponse.serializer(),
            timeout = config.requestTimeout
        )
        log("authenticate 成功: methodId=$methodId")
        return response
    }

    /**
     * 创建新会话。
     *
     * cwd 与 additionalDirectories 必须是绝对路径（协议要求）；响应中的 sessionId 会注册事件流。
     */
    suspend fun newSession(params: SessionNewParams): SessionNewResponse {
        ensureInitialized()
        validateAbsolutePath(params.cwd, "session/new 的 cwd")
        params.additionalDirectories?.forEach { dir ->
            validateAbsolutePath(dir, "session/new 的 additionalDirectories 元素")
        }
        val response: SessionNewResponse = requestDecoded(
            method = AcpMethods.SESSION_NEW,
            params = params,
            paramsSerializer = SessionNewParams.serializer(),
            responseSerializer = SessionNewResponse.serializer(),
            timeout = config.requestTimeout
        )
        if (response.sessionId.isBlank()) {
            throw AcpProtocolException("session/new 响应缺少有效的 sessionId")
        }
        registerSession(response.sessionId)
        log("session/new 成功: sessionId=${response.sessionId}, cwd=${params.cwd}")
        return response
    }

    /** 便捷重载：以 Path 传入工作目录并直接返回 sessionId。 */
    suspend fun newSession(
        cwd: Path,
        mcpServers: List<McpServerConfig> = emptyList(),
        additionalDirectories: List<Path>? = null,
        systemPrompt: String? = null,
        configOptions: List<ConfigOptionSelection>? = null
    ): String {
        val params = SessionNewParams(
            cwd = cwd.toAbsolutePath().normalize().toString(),
            mcpServers = mcpServers,
            additionalDirectories = additionalDirectories?.map { it.toAbsolutePath().normalize().toString() },
            systemPrompt = systemPrompt,
            configOptions = configOptions
        )
        return newSession(params).sessionId
    }

    /**
     * 加载历史会话。
     *
     * 需 Agent 在 initialize 中声明 loadSession=true，否则直接抛出 [AcpProtocolException]。
     */
    suspend fun loadSession(params: SessionLoadParams): SessionLoadResponse {
        ensureInitialized()
        if (agentCapabilities?.loadSession != true) {
            throw AcpProtocolException("Agent 未声明支持 session/load（loadSession=false 或未返回）")
        }
        validateAbsolutePath(params.cwd, "session/load 的 cwd")
        params.additionalDirectories?.forEach { dir ->
            validateAbsolutePath(dir, "session/load 的 additionalDirectories 元素")
        }
        val response: SessionLoadResponse = requestDecoded(
            method = AcpMethods.SESSION_LOAD,
            params = params,
            paramsSerializer = SessionLoadParams.serializer(),
            responseSerializer = SessionLoadResponse.serializer(),
            timeout = config.requestTimeout
        )
        registerSession(response.sessionId?.takeIf { it.isNotBlank() } ?: params.sessionId)
        log("session/load 成功: sessionId=${response.sessionId ?: params.sessionId}")
        return response
    }

    /**
     * 发送一轮提示并流式消费 session/update，返回 stopReason。
     *
     * 事件分发方式：
     * - 全局按会话订阅：[sessionEvents] 的 SharedFlow（调用方应在 prompt 前订阅）；
     * - 本次调用回调：[onUpdate] 对每条协议更新顺序回调，不依赖订阅时序；
     * - 若需要一次性拿到全部更新，使用 [promptWithResult]。
     *
     * 当本协程被取消或超时时，会自动触发 [cancelSession]（向 Agent 发送 session/cancel，
     * 并对挂起权限请求返回 cancelled），随后继续抛出取消异常/超时异常。
     *
     * 注意：通知在传输读循环中顺序分派，onUpdate 回调应快速返回（不要在其中等待同一 prompt
     * 的响应），否则会阻塞后续协议消息读取；耗时 UI 推送应转发到独立协程/队列。
     */
    suspend fun prompt(
        sessionId: String,
        prompt: List<ContentBlock>,
        onUpdate: (suspend (SessionUpdate) -> Unit)? = null,
        timeout: Duration = config.promptTimeout
    ): StopReason {
        ensureInitialized()
        if (sessionId.isBlank()) throw AcpProtocolException("prompt 的 sessionId 不能为空")
        val callbacks = sessionUpdateCallbacks.computeIfAbsent(sessionId) { CopyOnWriteArrayList() }
        val registered: (suspend (SessionUpdate) -> Unit)? = onUpdate?.let { cb ->
            val wrapper: suspend (SessionUpdate) -> Unit = { update -> cb(update) }
            callbacks.add(wrapper)
            wrapper
        }
        try {
            val params = SessionPromptParams(sessionId = sessionId, prompt = prompt)
            val response: SessionPromptResponse = requestDecoded(
                method = AcpMethods.SESSION_PROMPT,
                params = params,
                paramsSerializer = SessionPromptParams.serializer(),
                responseSerializer = SessionPromptResponse.serializer(),
                timeout = timeout
            )
            log("session/prompt 完成: sessionId=$sessionId, stopReason=${response.stopReason}")
            return response.stopReason
        } catch (e: CancellationException) {
            // 协程被取消（例如上层超时/用户中断 prompt）时主动通知 Agent 停止当前轮次
            withContext(NonCancellable) {
                runCatching { cancelSession(sessionId) }
            }
            throw e
        } catch (e: JsonRpcTimeoutException) {
            // prompt 超时同样需要结束 Agent 本轮并释放挂起权限请求，避免资源残留
            withContext(NonCancellable) {
                runCatching { cancelSession(sessionId) }
            }
            throw e
        } finally {
            if (registered != null) {
                callbacks.remove(registered)
            }
        }
    }

    /** 便捷方法：收集本轮全部 session/update 并映射为内部事件后随 stopReason 一起返回。 */
    suspend fun promptWithResult(
        sessionId: String,
        prompt: List<ContentBlock>,
        timeout: Duration = config.promptTimeout
    ): AcpPromptResult {
        val updates = CopyOnWriteArrayList<SessionUpdate>()
        val events = CopyOnWriteArrayList<AcpEvent>()
        val stopReason = prompt(
            sessionId = sessionId,
            prompt = prompt,
            onUpdate = { update ->
                updates.add(update)
                events.addAll(eventMapper.map(sessionId, update))
            },
            timeout = timeout
        )
        return AcpPromptResult(stopReason = stopReason, updates = updates.toList(), events = events.toList())
    }

    /**
     * 取消指定会话当前的 prompt。
     *
     * 顺序很重要：先将该会话所有挂起权限请求以 outcome=cancelled 回写给 Agent，
     * 使等待权限审批的 Agent 能立刻解除阻塞；再发送 session/cancel 通知让 Agent 结束本轮。
     */
    suspend fun cancelSession(sessionId: String) {
        if (sessionId.isBlank()) throw AcpProtocolException("cancelSession 的 sessionId 不能为空")
        val cancelled = permissionHandler.cancelAll(sessionId)
        if (cancelled > 0) {
            log("session/cancel 前已取消 $cancelled 个挂起权限请求: sessionId=$sessionId")
        }
        ensureOpen()
        transport.sendNotification(
            AcpMethods.SESSION_CANCEL,
            AcpJson.encodeToElement(SessionCancelParams.serializer(), SessionCancelParams(sessionId))
        )
        log("已发送 session/cancel: sessionId=$sessionId")
    }

    /**
     * 获取指定会话的事件流。
     *
     * 注意：SharedFlow 的 replay=0，订阅者必须在事件产生前开始收集；
     * 若在 prompt 之后才订阅不会收到历史事件（历史由 promptWithResult 或引擎自身持久化负责）。
     */
    fun sessionEvents(sessionId: String): SharedFlow<AcpEvent> =
        sessionFlows.computeIfAbsent(sessionId) { createSessionFlow() }

    /** 当前已注册事件流的会话数量（调试/测试用）。 */
    fun knownSessionCount(): Int = sessionFlows.size

    /** 外部审批回填便捷代理：选择 optionId。 */
    fun resolvePermission(requestId: String, optionId: String): Boolean =
        permissionHandler.resolve(requestId, optionId)

    /** 外部审批回填便捷代理：取消权限请求。 */
    fun resolvePermissionCancelled(requestId: String): Boolean =
        permissionHandler.resolveCancelled(requestId)

    /** 关闭客户端并释放所有资源（同步、幂等）。 */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { permissionHandler.cancelAll(null) }
        runCatching { terminalHandler?.close() }
        runCatching { transport.close() }
        runCatching { processManager?.terminateNow() }
    }

    /**
     * 优雅关闭：停止终端回调、关闭传输并等待子进程退出（优先关闭 stdin 让 Agent 自行退出）。
     */
    suspend fun closeGracefully(gracefulTimeout: Duration = 5.seconds) {
        if (!closed.compareAndSet(false, true)) return
        runCatching { permissionHandler.cancelAll(null) }
        runCatching { terminalHandler?.close() }
        runCatching { transport.close() }
        runCatching { processManager?.stop(gracefulTimeout) }
    }

    // ---------------------------------------------------------------------
    // 入站消息处理
    // ---------------------------------------------------------------------

    /** 处理 Agent 发来的通知：核心是 session/update，其余未知通知忽略并记录。 */
    private suspend fun handleNotification(notification: JsonRpcNotification) {
        when (notification.method) {
            AcpMethods.SESSION_UPDATE -> {
                val paramsObject = notification.paramsObjectOrNull()
                if (paramsObject == null) {
                    log("session/update 通知缺少 JSON 对象 params，已忽略")
                    return
                }
                val params = try {
                    AcpJson.json.decodeFromJsonElement(SessionUpdateParams.serializer(), paramsObject)
                } catch (e: Exception) {
                    log("解析 session/update 失败: ${e.message}")
                    return
                }
                dispatchSessionUpdate(params)
            }
            else -> log("忽略未知通知: ${notification.method}")
        }
    }

    /** 将一条 session/update 分发到会话 Flow 与当前 prompt 回调（保序）。 */
    private suspend fun dispatchSessionUpdate(params: SessionUpdateParams) {
        val events = eventMapper.map(params)
        val flow = sessionFlows.computeIfAbsent(params.sessionId) { createSessionFlow() }
        for (event in events) {
            try {
                flow.emit(event)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log("向会话事件流发送事件失败: sessionId=${params.sessionId}, error=${e.message}")
            }
        }
        val callbacks = sessionUpdateCallbacks[params.sessionId] ?: return
        for (callback in callbacks) {
            try {
                callback(params.update)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 单个回调异常不能中断后续更新与 Agent 协议处理
                log("session/update 回调异常: sessionId=${params.sessionId}, error=${e.message}")
            }
        }
    }

    /**
     * 处理 Agent -> Client 请求并返回 JSON-RPC 响应。
     *
     * 所有业务异常统一转换为标准错误响应；elicitation/create 明确返回 UNSUPPORTED 并记录，
     * 因为 M3 客户端尚未实现交互式问答 UI。
     */
    private suspend fun handleIncomingRequest(request: JsonRpcRequest): JsonRpcResponse {
        return try {
            when (request.method) {
                AcpMethods.SESSION_REQUEST_PERMISSION -> {
                    val params = decodeParams(request, SessionRequestPermissionParams.serializer())
                    val response: SessionRequestPermissionResponse = permissionHandler.requestPermission(params)
                    success(request.id, SessionRequestPermissionResponse.serializer(), response)
                }
                AcpMethods.FS_READ_TEXT_FILE -> {
                    val handler = requireFsHandler(request.method)
                    val params = decodeParams(request, ReadTextFileParams.serializer())
                    val response: ReadTextFileResponse = handler.readTextFile(params)
                    success(request.id, ReadTextFileResponse.serializer(), response)
                }
                AcpMethods.FS_WRITE_TEXT_FILE -> {
                    val handler = requireFsHandler(request.method)
                    val params = decodeParams(request, WriteTextFileParams.serializer())
                    val response: WriteTextFileResponse = handler.writeTextFile(params)
                    success(request.id, WriteTextFileResponse.serializer(), response)
                }
                AcpMethods.TERMINAL_CREATE -> {
                    val handler = requireTerminalHandler(request.method)
                    val params = decodeParams(request, TerminalCreateParams.serializer())
                    val response: TerminalCreateResponse = handler.create(params)
                    success(request.id, TerminalCreateResponse.serializer(), response)
                }
                AcpMethods.TERMINAL_OUTPUT -> {
                    val handler = requireTerminalHandler(request.method)
                    val params = decodeParams(request, TerminalOutputParams.serializer())
                    val response: TerminalOutputResponse = handler.output(params)
                    success(request.id, TerminalOutputResponse.serializer(), response)
                }
                AcpMethods.TERMINAL_WAIT_FOR_EXIT -> {
                    val handler = requireTerminalHandler(request.method)
                    val params = decodeParams(request, TerminalWaitForExitParams.serializer())
                    val response: TerminalWaitForExitResponse = handler.waitForExit(params)
                    success(request.id, TerminalWaitForExitResponse.serializer(), response)
                }
                AcpMethods.TERMINAL_KILL -> {
                    val handler = requireTerminalHandler(request.method)
                    val params = decodeParams(request, TerminalKillParams.serializer())
                    val response: AcpEmptyResponse = handler.kill(params)
                    success(request.id, AcpEmptyResponse.serializer(), response)
                }
                AcpMethods.TERMINAL_RELEASE -> {
                    val handler = requireTerminalHandler(request.method)
                    val params = decodeParams(request, TerminalReleaseParams.serializer())
                    val response: AcpEmptyResponse = handler.release(params)
                    success(request.id, AcpEmptyResponse.serializer(), response)
                }
                AcpMethods.ELICITATION_CREATE -> {
                    val summary = request.paramsObjectOrNull()?.toString()?.take(500) ?: "<no params>"
                    log("拒绝不支持的 elicitation/create 请求: params=$summary")
                    throw JsonRpcException(
                        JsonRpcErrorCodes.UNSUPPORTED,
                        "elicitation/create 暂不支持：Aluer ServerUtility 客户端未提供交互式表单能力"
                    )
                }
                else -> throw JsonRpcException(
                    JsonRpcErrorCodes.METHOD_NOT_FOUND,
                    "客户端不支持的方法: ${request.method}"
                )
            }
        } catch (e: JsonRpcException) {
            JsonRpcResponse.failure(request.id, e.code, e.message, e.data)
        } catch (e: SerializationException) {
            JsonRpcResponse.failure(
                request.id,
                JsonRpcErrorCodes.INVALID_PARAMS,
                "方法 ${request.method} 参数解析失败: ${e.message}"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log("处理 Agent 回调 ${request.method} 失败: ${e.message ?: e.javaClass.simpleName}")
            JsonRpcResponse.failure(
                request.id,
                JsonRpcErrorCodes.INTERNAL_ERROR,
                "内部错误: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    /** 解码请求 params；非对象或结构不合法时抛出 INVALID_PARAMS 错误。 */
    private fun <T> decodeParams(request: JsonRpcRequest, serializer: KSerializer<T>): T {
        val obj = request.paramsObjectOrNull()
            ?: throw JsonRpcException(
                JsonRpcErrorCodes.INVALID_PARAMS,
                "方法 ${request.method} 的 params 必须是 JSON 对象"
            )
        return try {
            AcpJson.json.decodeFromJsonElement(serializer, obj)
        } catch (e: SerializationException) {
            throw JsonRpcException(
                JsonRpcErrorCodes.INVALID_PARAMS,
                "方法 ${request.method} 参数非法: ${e.message}"
            )
        } catch (e: IllegalArgumentException) {
            throw JsonRpcException(
                JsonRpcErrorCodes.INVALID_PARAMS,
                "方法 ${request.method} 参数非法: ${e.message}"
            )
        }
    }

    /** 获取文件回调处理器；未启用时以 UNSUPPORTED 错误拒绝 Agent 的 fs 请求。 */
    private fun requireFsHandler(method: String): FsHandler =
        fsHandler ?: throw JsonRpcException(
            JsonRpcErrorCodes.UNSUPPORTED,
            "客户端未启用 fs 回调能力，拒绝 $method"
        )

    /** 获取终端回调处理器；未启用时以 UNSUPPORTED 错误拒绝 Agent 的 terminal 请求。 */
    private fun requireTerminalHandler(method: String): TerminalHandler =
        terminalHandler ?: throw JsonRpcException(
            JsonRpcErrorCodes.UNSUPPORTED,
            "客户端未启用 terminal 回调能力，拒绝 $method"
        )

    // ---------------------------------------------------------------------
    // 内部工具
    // ---------------------------------------------------------------------

    /** 编码请求 params、发送 JSON-RPC 请求并解码响应；响应解析失败统一抛出 [AcpProtocolException]。 */
    private suspend fun <P, R> requestDecoded(
        method: String,
        params: P,
        paramsSerializer: KSerializer<P>,
        responseSerializer: KSerializer<R>,
        timeout: Duration
    ): R {
        ensureOpen()
        val paramsElement = AcpJson.encodeToElement(paramsSerializer, params)
        val result: JsonElement? = transport.sendRequest(method, paramsElement, timeout)
        return try {
            AcpJson.decodeFromElement(responseSerializer, result)
        } catch (e: SerializationException) {
            throw AcpProtocolException("解析 $method 响应失败: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw AcpProtocolException("解析 $method 响应失败: ${e.message}", e)
        }
    }

    /** 将业务响应对象序列化并包装为成功的 JSON-RPC 响应。 */
    private fun <T> success(id: JsonRpcId, serializer: KSerializer<T>, value: T): JsonRpcResponse =
        JsonRpcResponse.success(id, AcpJson.encodeToElement(serializer, value))

    /** 为新会话创建并登记事件流，保证后续 session/update 有稳定分发通道。 */
    private fun registerSession(sessionId: String) {
        sessionFlows.computeIfAbsent(sessionId) { createSessionFlow() }
    }

    /** 创建按会话隔离的 SharedFlow；extraBufferCapacity 为慢订阅者提供缓冲，满时施加背压。 */
    private fun createSessionFlow(): MutableSharedFlow<AcpEvent> = MutableSharedFlow(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.SUSPEND
    )

    /** 校验协议要求的绝对路径，拒绝相对路径、空路径与非法路径。 */
    private fun validateAbsolutePath(rawPath: String, label: String) {
        if (rawPath.isBlank()) throw AcpProtocolException("$label 不能为空")
        val path = try {
            Path.of(rawPath)
        } catch (e: InvalidPathException) {
            throw AcpProtocolException("$label 不是合法路径: $rawPath (${e.message})", e)
        }
        if (!path.isAbsolute) {
            throw AcpProtocolException("$label 必须为绝对路径: $rawPath")
        }
    }

    /**
     * 计算实际下发的客户端能力：若未提供对应回调处理器，则不向 Agent 声明该能力，
     * 避免 Agent 发起回调后必然失败。其余能力（plan / session.configOptions）保持配置值。
     */
    private fun effectiveClientCapabilities(): ClientCapabilities {
        val configured = config.clientCapabilities
        var result = configured
        val declaresFs = configured.fs?.readTextFile == true || configured.fs?.writeTextFile == true
        if (declaresFs && fsHandler == null) {
            log("配置声明了 fs 能力但未提供 FsHandler，已自动关闭 fs 能力声明")
            result = result.copy(fs = null)
        }
        if (configured.terminal && terminalHandler == null) {
            log("配置声明了 terminal 能力但未提供 TerminalHandler，已自动关闭 terminal 能力声明")
            result = result.copy(terminal = false)
        }
        return result
    }

    /** 除 initialize 本身外，所有协议方法都必须在握手成功后才能调用。 */
    private fun ensureInitialized() {
        if (!initialized.get()) {
            throw AcpProtocolException("ACP 客户端尚未完成 initialize 握手，无法执行该操作")
        }
    }

    /** 发送请求/通知前检查客户端与传输状态，已关闭时快速失败。 */
    private fun ensureOpen() {
        if (closed.get() || !transport.isOpen) {
            throw JsonRpcTransportClosedException("ACP 客户端或传输已关闭")
        }
    }

    /** 安全输出日志：日志回调自身抛异常不能影响协议处理。 */
    private fun log(message: String) {
        runCatching { config.log(message) }
    }

    companion object {
        /**
         * 便捷工厂：启动子进程并创建集成 stdio 传输、fs 沙箱与终端代理的 AcpClient。
         *
         * 注意：本方法同步启动子进程；调用方仍需显式调用 initialize() 完成协议握手。
         *
         * @param processManager 子进程管理器
         * @param workspaceRoot 工作区根目录；fs 回调与终端 cwd 都被限制在此目录内
         * @param permissionHandler 权限代理
         * @param fsEnabled 是否启用 fs/read_text_file 与 fs/write_text_file 回调
         * @param terminalEnabled 是否启用 terminal 系列回调
         * @param eventMapper 事件映射器
         * @param config 客户端配置
         */
        fun create(
            processManager: AcpProcessManager,
            workspaceRoot: Path,
            permissionHandler: PermissionHandler = DefaultPermissionHandler(),
            fsEnabled: Boolean = true,
            terminalEnabled: Boolean = true,
            eventMapper: AcpEventMapper = AcpEventMapper(),
            config: AcpClientConfig = AcpClientConfig()
        ): AcpClient {
            val process = processManager.start()
            val transport = StdioJsonRpcTransport(
                childStdout = process.inputStream,
                childStdin = process.outputStream,
                childStderr = process.errorStream,
                onCloseAction = { processManager.terminateNow() },
                defaultTimeout = config.requestTimeout
            )
            val sandbox = PathSandbox(workspaceRoot)
            val configuredCaps = config.clientCapabilities
            val adjustedCaps = configuredCaps.copy(
                fs = if (fsEnabled) (configuredCaps.fs ?: FileSystemCapabilities(true, true)) else null,
                terminal = terminalEnabled && configuredCaps.terminal
            )
            val adjustedConfig = config.copy(clientCapabilities = adjustedCaps)
            return AcpClient(
                transport = transport,
                permissionHandler = permissionHandler,
                fsHandler = if (fsEnabled) FsHandler(sandbox) else null,
                terminalHandler = if (terminalEnabled) TerminalHandler(sandbox) else null,
                eventMapper = eventMapper,
                config = adjustedConfig,
                processManager = processManager
            )
        }
    }
}
