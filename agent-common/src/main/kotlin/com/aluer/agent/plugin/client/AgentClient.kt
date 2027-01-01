package com.aluer.agent.plugin.client

import com.aluer.agent.plugin.config.AgentConfig
import com.aluer.protocol.agent.AGENT_PROTOCOL_VERSION
import com.aluer.protocol.agent.AgentAlertPayload
import com.aluer.protocol.agent.AgentCapabilities
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload
import com.aluer.protocol.agent.AgentConfigSyncPayload
import com.aluer.protocol.agent.AgentEnvelope
import com.aluer.protocol.agent.AgentErrorPayload
import com.aluer.protocol.agent.AgentHandshakeAckPayload
import com.aluer.protocol.agent.AgentHandshakePayload
import com.aluer.protocol.agent.AgentHeartbeatPayload
import com.aluer.protocol.agent.AgentMessageTypes
import com.aluer.protocol.agent.AgentMetricsPayload
import com.aluer.protocol.agent.AgentProtocolJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Agent 运行环境信息：握手阶段上报给引擎的静态元数据。
 *
 * @property agentVersion 插件版本号
 * @property minecraftVersion Minecraft 服务端版本（如 1.21.1）
 * @property serverBrand 服务端实现品牌（Paper/Spigot/Purpur/Folia 等）
 * @property serverPort 服务端监听端口，无法获取时为 null
 */
data class AgentRuntimeInfo(
    val agentVersion: String = AgentClient.AGENT_VERSION,
    val minecraftVersion: String = "unknown",
    val serverBrand: String = "Unknown",
    val serverPort: Int? = null
)

/**
 * 心跳附带指标：认证后每次心跳向引擎汇报当前 TPS 与在线人数，供管理界面展示。
 *
 * @property tps 当前 1 分钟平均 TPS；服务端 API 不可用时可为 null
 * @property onlinePlayers 当前在线玩家数
 */
data class AgentHeartbeatMetrics(
    val tps: Double? = null,
    val onlinePlayers: Int = 0
)

/**
 * 协议 v2 Agent 客户端（纯 Kotlin，不依赖 Bukkit）。
 *
 * 核心职责：
 * 1. 通过 [AgentTransport] 与引擎建立 WebSocket 长连接，URL 形如 `<server-url>?agentId=<agentId>`；
 * 2. 建连后立即发送 HANDSHAKE，只有收到 accepted=true 的 HANDSHAKE_ACK 才进入已认证状态；
 * 3. 认证后按 heartbeatSeconds 周期发送 HEARTBEAT，并排空断线期间累积的有界待发队列；
 * 4. 发送 EVENT / METRICS / ALERT / COMMAND_RESULT；未认证或断线时进入有界队列，队列满时丢弃最旧消息；
 * 5. 接收引擎下发的 COMMAND，调用注入的处理器并把结果以相同 requestId 回发 COMMAND_RESULT；
 * 6. 任意断开（连接关闭、传输错误、握手被拒、引擎 ERROR）都按指数退避 reconnectMin→reconnectMax 重连。
 *
 * 状态机与并发说明：
 * - 所有对外发送最终都经过 [deliver]，由 sendLock 串行化，保证队列顺序与「连接后按序排空」；
 * - 连接代际 generation 用于丢弃旧连接迟到的 onClose/onError/onText 回调，避免一次断线触发多次重连；
 * - 单条消息解析失败或命令处理器抛异常只记日志，不会关闭连接（命令处理器异常会回发失败结果）。
 *
 * @param config Agent 配置；构造时会被归一化，空白 agentId 自动补全 UUID
 * @param commandHandler 收到引擎 COMMAND 时调用的处理器，入参为命令载荷与 requestId，返回结果载荷
 * @param runtimeInfoProvider 握手元数据提供者（插件层从 PlatformDetector 与插件描述读取）
 * @param metricsProvider 心跳指标提供者（插件层从 Bukkit TPS/在线人数读取）
 * @param transportFactory 传输层工厂，测试可注入假传输
 * @param scheduler 定时调度器，测试可注入手动调度器
 * @param clock 时钟函数，便于测试计算 uptime
 */
class AgentClient(
    config: AgentConfig,
    private val commandHandler: (AgentCommandPayload, String) -> AgentCommandResultPayload = { command, _ ->
        AgentCommandResultPayload(
            command = command.command,
            success = false,
            details = "No command handler registered"
        )
    },
    private val runtimeInfoProvider: () -> AgentRuntimeInfo = { AgentRuntimeInfo() },
    private val heartbeatMetricsProvider: () -> AgentHeartbeatMetrics = { AgentHeartbeatMetrics() },
    private val transportFactory: AgentTransportFactory = AgentTransportFactory { listener ->
        JavaWebSocketTransport(listener)
    },
    private val scheduler: AgentScheduler = ExecutorAgentScheduler(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** 配置热更新落地回调（平台用于持久化配置；默认不持久化）。 */
    private val onConfigUpdated: (AgentConfig) -> Unit = {}
) {

    private val log = LoggerFactory.getLogger(AgentClient::class.java)

    /** 归一化后的配置；agentId 为空时在客户端内部兜底生成 UUID，保证连接 URL 始终合法 */
    @Volatile
    var config: AgentConfig = run {
        val normalized = config.normalized()
        if (normalized.agentId.isBlank()) {
            normalized.copy(agentId = UUID.randomUUID().toString())
        } else {
            normalized
        }
    }
        private set

    /** 对外暴露的 Agent 标识，便于插件日志与命令展示 */
    val agentId: String
        get() = config.agentId

    /** 保护运行状态、重连/心跳句柄与退避计数 */
    private val stateLock = Any()

    /** 保护待发队列与发送顺序 */
    private val sendLock = Any()

    /** 待发送消息的有界队列（受 sendLock 保护），按 FIFO 排空 */
    private val pending = ArrayDeque<QueuedMessage>()

    /** 连接代际：每次新建连接/主动断开都会递增，用于识别并丢弃旧连接回调 */
    private val generation = AtomicLong(0)

    /** 是否处于运行态（connect 之后、disconnect 之前）；断开重连调度前必须为 true */
    @Volatile
    private var running = false

    /** 传输层是否已打开（WebSocket 建连成功） */
    @Volatile
    private var connected = false

    /** 是否已完成握手认证；只有认证后才允许发送业务消息与处理引擎命令 */
    @Volatile
    private var authenticated = false

    /** 当前连接代际的传输层实例 */
    @Volatile
    private var transport: AgentTransport? = null

    /** 是否已有等待执行的重连任务，避免 onError + onClose 连续触发重复调度 */
    private var reconnectPending = false

    /** 当前生效的退避等待秒数（每次失败翻倍，直到 reconnectMaxSeconds） */
    private var reconnectDelaySeconds: Int = config.normalized().reconnectMinSeconds

    /** 待执行重连任务的取消句柄 */
    private var reconnectHandle: CancelHandle? = null

    /** 心跳固定周期任务的取消句柄 */
    private var heartbeatHandle: CancelHandle? = null

    /** 本次连接启动时间，用于计算心跳 uptimeSeconds */
    private var startedAtMillis: Long = 0L

    /**
     * 启动 Agent 客户端（异步，不阻塞调用线程）。
     *
     * 实际建连动作提交到调度器执行，避免在 Bukkit 主线程上做网络初始化；
     * 重复调用 connect 在已运行状态下会被忽略。
     */
    fun connect() {
        synchronized(stateLock) {
            if (running) {
                return
            }
            running = true
            startedAtMillis = clock()
            reconnectDelaySeconds = config.reconnectMinSeconds
            reconnectPending = false
        }
        // 通过调度器异步启动，保证 connect() 立即返回；调度器已关闭（例如重复启停场景）时回滚运行态
        try {
            scheduler.schedule(0L) {
                openConnection()
            }
        } catch (e: Throwable) {
            synchronized(stateLock) {
                running = false
            }
            log.warn("Agent {} 提交建连任务失败（调度器可能已关闭）: {}", config.agentId, e.message)
        }
    }

    /**
     * 主动断开并停止所有调度与传输资源。
     *
     * 递增连接代际并先置 running=false，确保传输层关闭时触发的 onClose/onError 回调被直接忽略，
     * 不会在插件卸载过程中又调度出新的重连任务。该方法是幂等的。
     */
    fun disconnect() {
        synchronized(stateLock) {
            running = false
            reconnectPending = false
            reconnectHandle?.cancel()
            reconnectHandle = null
            heartbeatHandle?.cancel()
            heartbeatHandle = null
        }
        generation.incrementAndGet()
        connected = false
        authenticated = false
        val current = transport
        transport = null
        closeQuietly(current)
        synchronized(sendLock) {
            pending.clear()
        }
        scheduler.shutdown()
        log.info("Agent {} 已断开并停止所有调度", config.agentId)
    }

    /** 传输层是否已打开（不代表已通过握手认证）。 */
    fun isConnected(): Boolean = connected

    /** 是否已完成握手认证，可以正常收发业务消息。 */
    fun isAuthenticated(): Boolean = connected && authenticated

    /** 是否仍处于运行态。 */
    fun isRunning(): Boolean = running

    /**
     * 发送玩家/方块/聊天等业务事件。
     *
     * @param eventType 事件名，取值见 [com.aluer.protocol.agent.AgentEvents]
     * @param data 事件字段对象
     */
    fun sendEvent(eventType: String, data: JsonObject) {
        deliver(AgentProtocolJson.event(config.agentId, eventType, data), eventType)
    }

    /** 发送服务端指标（TPS、在线人数、包速率等）。 */
    fun sendMetrics(payload: AgentMetricsPayload) {
        deliver(
            AgentProtocolJson.metrics(config.agentId, payload),
            "source=${payload.source} tps=${"%.2f".format(payload.tps)} online=${payload.onlinePlayers}"
        )
    }

    /**
     * 发送安全告警。
     *
     * @param alertType 告警类型（如 SECURITY_SPEED）
     * @param message 可读说明
     * @param confidence 置信度 0~1
     * @param source 告警来源（通常为玩家名或组件名）
     */
    fun sendAlert(alertType: String, message: String, confidence: Double, source: String) {
        val payload = AgentAlertPayload(
            alertType = alertType,
            message = message,
            confidence = confidence.coerceIn(0.0, 1.0),
            source = source
        )
        deliver(AgentProtocolJson.alert(config.agentId, payload), alertType)
    }

    /**
     * 发送命令执行结果，requestId 必须与收到的 COMMAND 信封一致，供引擎完成请求-响应配对。
     */
    fun sendCommandResult(requestId: String, payload: AgentCommandResultPayload) {
        deliver(AgentProtocolJson.commandResult(config.agentId, requestId, payload), "requestId=$requestId")
    }

    /**
     * 内部测试辅助：读取当前待发队列长度。仅供同模块单元测试断言队列有界行为。
     */
    internal fun pendingQueueSize(): Int = synchronized(sendLock) { pending.size }

    // ─── 连接管理 ────────────────────────────────────────────────

    /**
     * 建立一个新的连接代际。
     *
     * 先递增 generation 再关闭旧传输，使旧连接的 onClose/onError 回调因代际不匹配被忽略；
     * 传输实例在建连前先赋值给 transport，避免假传输在 connect() 内同步回调 onOpen 时拿到 null。
     */
    private fun openConnection() {
        if (!running) {
            return
        }
        val gen = generation.incrementAndGet()
        connected = false
        authenticated = false
        cancelHeartbeat()

        val previous = transport
        transport = null
        closeQuietly(previous)

        val created = try {
            transportFactory.create(ConnectionListener(gen))
        } catch (e: Throwable) {
            log.warn("Agent {} 创建传输层失败: {}", config.agentId, e.message)
            scheduleReconnect()
            return
        }
        transport = created

        val url = buildConnectionUrl(config.serverUrl, config.agentId)
        log.info("Agent {} 正在连接 ServerGuard 引擎: {}", config.agentId, url)
        try {
            created.connect(url)
        } catch (e: Throwable) {
            log.warn("Agent {} 发起连接异常: {}", config.agentId, e.message)
            handleDisconnect(gen, "发起连接异常: ${e.message}")
        }
    }

    /**
     * 统一断线处理入口。
     *
     * 通过 generation CAS 保证同一次断开只会处理一次（onError 后紧跟 onClose 是 JDK WebSocket 的常见行为），
     * 处理内容包括：清理状态、取消心跳、关闭传输、按当前退避时间调度下一次重连。
     */
    private fun handleDisconnect(gen: Long, reason: String) {
        // 只有当前代际才有资格驱动断线状态迁移；过期回调直接丢弃
        if (!generation.compareAndSet(gen, gen + 1)) {
            return
        }
        connected = false
        authenticated = false
        cancelHeartbeat()

        val current = transport
        transport = null
        closeQuietly(current)

        if (!running) {
            return
        }
        log.warn("Agent {} 连接不可用: {}", config.agentId, reason)
        scheduleReconnect()
    }

    /**
     * 调度一次指数退避重连。
     *
     * reconnectPending 防止同一断线窗口内重复提交任务；每次调度后把退避时间翻倍并封顶在
     * reconnectMaxSeconds；握手成功后会把退避时间重置回 reconnectMinSeconds。
     */
    private fun scheduleReconnect() {
        val delaySeconds: Int
        synchronized(stateLock) {
            if (!running || reconnectPending) {
                return
            }
            reconnectPending = true
            delaySeconds = reconnectDelaySeconds
            val doubled: Long = delaySeconds.toLong() * 2L
            reconnectDelaySeconds = if (doubled >= config.reconnectMaxSeconds.toLong()) {
                config.reconnectMaxSeconds
            } else {
                doubled.toInt().coerceAtLeast(config.reconnectMinSeconds)
            }
        }
        log.info(
            "Agent {} 将在 {} 秒后尝试重连（下次退避 {} 秒，上限 {} 秒）",
            config.agentId,
            delaySeconds,
            synchronized(stateLock) { reconnectDelaySeconds },
            config.reconnectMaxSeconds
        )
        val handle = try {
            scheduler.schedule(delaySeconds.toLong() * 1000L) {
                synchronized(stateLock) {
                    reconnectPending = false
                }
                if (running) {
                    openConnection()
                }
            }
        } catch (e: Throwable) {
            // 调度器已关闭（插件正在卸载）时无需重连
            synchronized(stateLock) {
                reconnectPending = false
            }
            log.debug("Agent {} 调度重连失败（调度器可能已关闭）: {}", config.agentId, e.message)
            return
        }
        synchronized(stateLock) {
            reconnectHandle = handle
            if (!running) {
                handle.cancel()
            }
        }
    }

    /**
     * 成功完成握手后启动固定周期心跳。
     *
     * 首次心跳也等待一个完整周期，避免刚完成握手就立刻重复上报指标。
     */
    private fun startHeartbeat() {
        val periodMs = config.heartbeatSeconds.toLong() * 1000L
        synchronized(stateLock) {
            heartbeatHandle?.cancel()
            heartbeatHandle = scheduler.scheduleAtFixedRate(periodMs, periodMs) {
                sendHeartbeat()
            }
        }
    }

    /** 取消心跳任务，断开或卸载时必须调用，避免已失效的连接继续调度。 */
    private fun cancelHeartbeat() {
        synchronized(stateLock) {
            heartbeatHandle?.cancel()
            heartbeatHandle = null
        }
    }

    /** 构造并发送一条心跳；指标提供者异常时退化为空指标，不打断心跳节奏。 */
    private fun sendHeartbeat() {
        if (!running || !authenticated) {
            return
        }
        val metrics = try {
            heartbeatMetricsProvider()
        } catch (e: Throwable) {
            log.warn("Agent {} 采集心跳指标失败，使用空指标: {}", config.agentId, e.message)
            AgentHeartbeatMetrics()
        }
        val payload = AgentHeartbeatPayload(
            status = "alive",
            uptimeSeconds = currentUptimeSeconds(),
            tps = metrics.tps,
            onlinePlayers = metrics.onlinePlayers
        )
        deliver(AgentProtocolJson.heartbeat(config.agentId, payload), "")
    }

    /** 计算从本次 connect() 起的运行时长（秒）。 */
    private fun currentUptimeSeconds(): Long {
        val elapsed = clock() - startedAtMillis
        return if (elapsed > 0) elapsed / 1000L else 0L
    }

    // ─── 连接事件回调 ────────────────────────────────────────────

    /**
     * 每个连接代际独立的监听器：所有回调先校验代际，确保旧连接迟到事件不会干扰当前连接。
     */
    private inner class ConnectionListener(private val gen: Long) : AgentTransportListener {

        override fun onOpen() {
            if (gen != generation.get() || !running) {
                return
            }
            connected = true
            authenticated = false
            log.info("Agent {} 已连接引擎 WebSocket，开始握手", config.agentId)
            sendHandshake(gen)
        }

        override fun onText(text: String) {
            if (gen != generation.get() || !running) {
                return
            }
            // 单条消息的任何异常都在 handleInbound 内部消化，不允许影响连接生命周期
            handleInbound(gen, text)
        }

        override fun onClose(code: Int, reason: String) {
            handleDisconnect(gen, "WebSocket 关闭 code=$code reason=$reason")
        }

        override fun onError(cause: Throwable) {
            handleDisconnect(gen, "传输层错误: ${cause.message ?: cause.javaClass.simpleName}")
        }
    }

    // ─── 握手与消息处理 ──────────────────────────────────────────

    /**
     * 发送协议 v2 握手信封。
     *
     * 握手不经过业务队列（队列只在认证成功后发送），直接写入当前传输层；
     * 若连握手都提交失败，说明连接已不可用，立即走断线重连。
     */
    private fun sendHandshake(gen: Long) {
        val info = try {
            runtimeInfoProvider()
        } catch (e: Throwable) {
            log.warn("Agent {} 获取运行环境信息失败，使用占位信息: {}", config.agentId, e.message)
            AgentRuntimeInfo()
        }
        val payload = AgentHandshakePayload(
            agentVersion = info.agentVersion,
            minecraftVersion = info.minecraftVersion,
            serverBrand = info.serverBrand,
            capabilities = SUPPORTED_CAPABILITIES,
            token = config.token,
            serverPort = info.serverPort
        )
        val envelope = AgentProtocolJson.handshake(config.agentId, payload)
        val text = encodeSafely(envelope) ?: return
        val current = transport
        val sent = current != null && attemptSend(current, text)
        if (!sent) {
            log.warn("Agent {} 握手消息发送失败", config.agentId)
            handleDisconnect(gen, "握手消息发送失败")
            return
        }
        logOutbound(envelope.type, "v${info.agentVersion} ${info.serverBrand}")
    }

    /**
     * 处理引擎下行文本消息。
     *
     * 解析失败只记录警告并保持连接，符合「不因单条消息异常终止连接」的要求。
     */
    private fun handleInbound(gen: Long, raw: String) {
        val envelope = try {
            AgentProtocolJson.decode(raw)
        } catch (e: Throwable) {
            log.warn("Agent {} 收到无法解析的引擎消息（已忽略）: {}", config.agentId, e.message)
            return
        }
        try {
            when (envelope.type) {
                AgentMessageTypes.HANDSHAKE_ACK -> handleHandshakeAck(gen, envelope)
                AgentMessageTypes.COMMAND -> handleCommand(envelope)
                AgentMessageTypes.ERROR -> handleEngineError(gen, envelope)
                AgentMessageTypes.CONFIG_SYNC -> handleConfigSync(envelope)
                else -> {
                    log.info("Agent {} 收到未知类型消息: {}（已忽略）", config.agentId, envelope.type)
                }
            }
        } catch (e: Throwable) {
            // 命令处理器等内部异常不应终止连接
            log.warn(
                "Agent {} 处理消息 {} 时发生异常（连接保持）: {}",
                config.agentId,
                envelope.type,
                e.message
            )
        }
    }

    /**
     * 处理握手确认：accepted=true 进入已认证状态、重置退避、启动心跳并排空队列；
     * accepted=false 记录拒绝原因后断开并按退避重连。
     */
    private fun handleHandshakeAck(gen: Long, envelope: AgentEnvelope) {
        val ack = try {
            AgentProtocolJson.decodePayload(AgentHandshakeAckPayload.serializer(), envelope.payload)
        } catch (e: Throwable) {
            log.warn("Agent {} 握手确认载荷解析失败: {}", config.agentId, e.message)
            return
        }
        if (envelope.protocolVersion != AGENT_PROTOCOL_VERSION) {
            log.warn(
                "Agent {} 收到协议版本 {} 的握手确认（当前协议版本 {}）",
                config.agentId,
                envelope.protocolVersion,
                AGENT_PROTOCOL_VERSION
            )
        }
        if (!ack.accepted) {
            log.warn("Agent {} 握手被引擎拒绝: {}", config.agentId, ack.message.ifBlank { "未提供原因" })
            handleDisconnect(gen, "握手被拒绝: ${ack.message.ifBlank { "未提供原因" }}")
            return
        }
        authenticated = true
        synchronized(stateLock) {
            // 认证成功意味着链路恢复，退避重置为初始值，下次断线从最短等待重新开始
            reconnectDelaySeconds = config.reconnectMinSeconds
        }
        log.info("Agent {} 握手成功: {}", config.agentId, ack.message.ifBlank { "ok" })
        startHeartbeat()
        drainPending()
    }

    /**
     * 处理引擎错误：记录错误码/说明后断开并按退避重连。
     *
     * 引擎在认证失败时通常先回 ERROR（如 AUTH_FAILED）再关闭连接；统一在这里断开重连并继续退避，
     * 避免 `accepted=false` 与 `ERROR` 两条路径产生不同步的状态。
     */
    private fun handleEngineError(gen: Long, envelope: AgentEnvelope) {
        val payload = try {
            AgentProtocolJson.decodePayload(AgentErrorPayload.serializer(), envelope.payload)
        } catch (_: Throwable) {
            null
        }
        val code = payload?.code ?: "UNKNOWN"
        val message = payload?.message ?: envelope.payload.toString()
        log.warn(
            "Agent {} 收到引擎 ERROR: code={} message={} requestId={}",
            config.agentId,
            code,
            message,
            payload?.requestId ?: envelope.requestId ?: "-"
        )
        handleDisconnect(gen, "引擎错误 $code: $message")
    }

    /**
     * 处理引擎下发的配置热更新（CONFIG_SYNC）。
     *
     * 已知键按 AgentConfig 规则归一化，未知键由解析器忽略；连接地址/令牌/agentId 变化时
     * 立即重连，其余参数（心跳/重连/队列/日志开关）热生效并回调平台持久化。
     */
    private fun handleConfigSync(envelope: AgentEnvelope) {
        val payload = try {
            AgentProtocolJson.decodePayload(AgentConfigSyncPayload.serializer(), envelope.payload)
        } catch (e: Throwable) {
            log.warn("Agent {} 无法解析 CONFIG_SYNC 载荷: {}", config.agentId, e.message)
            return
        }
        val current = config
        val values = LinkedHashMap<String, Any?>()
        values[AgentConfig.KEY_SERVER_URL] = current.serverUrl
        values[AgentConfig.KEY_TOKEN] = current.token
        values[AgentConfig.KEY_AGENT_ID] = current.agentId
        values[AgentConfig.KEY_LOG_OUTBOUND] = current.logOutbound
        values[AgentConfig.KEY_HEARTBEAT_SECONDS] = current.heartbeatSeconds
        values[AgentConfig.KEY_RECONNECT_MIN_SECONDS] = current.reconnectMinSeconds
        values[AgentConfig.KEY_RECONNECT_MAX_SECONDS] = current.reconnectMaxSeconds
        values[AgentConfig.KEY_QUEUE_CAPACITY] = current.queueCapacity
        for ((key, value) in payload.settings) {
            values[key] = when (value) {
                is JsonPrimitive -> value.content
                else -> value.toString()
            }
        }
        val updated = AgentConfig.parse(values) { current.agentId }
        applyConfigUpdate(updated, "CONFIG_SYNC")
    }

    /**
     * 应用新的 Agent 配置（供 CONFIG_SYNC 与本地 /aluer reload 共用）。
     */
    fun reconfigure(updated: AgentConfig) {
        applyConfigUpdate(updated, "reconfigure")
    }

    private fun applyConfigUpdate(updated: AgentConfig, source: String) {
        val previous = config
        val normalized = updated.normalized().let { candidate ->
            if (candidate.agentId.isBlank()) candidate.copy(agentId = previous.agentId) else candidate
        }
        if (normalized == previous) {
            log.debug("Agent {} 配置未变化（{}）", previous.agentId, source)
            return
        }
        config = normalized
        log.info(
            "Agent {} 配置已更新（{}）：heartbeat={}s reconnect={}-{}s queue={} logOutbound={}",
            normalized.agentId,
            source,
            normalized.heartbeatSeconds,
            normalized.reconnectMinSeconds,
            normalized.reconnectMaxSeconds,
            normalized.queueCapacity,
            normalized.logOutbound
        )
        synchronized(stateLock) {
            reconnectDelaySeconds = reconnectDelaySeconds
                .coerceIn(normalized.reconnectMinSeconds, normalized.reconnectMaxSeconds)
        }
        if (normalized.queueCapacity < previous.queueCapacity) {
            synchronized(sendLock) {
                while (pending.size > normalized.queueCapacity) {
                    pending.removeFirst()
                }
            }
        }
        val heartbeatChanged = previous.heartbeatSeconds != normalized.heartbeatSeconds
        if (heartbeatChanged && running && authenticated) {
            startHeartbeat()
        }
        val connectionChanged = previous.serverUrl != normalized.serverUrl ||
            previous.token != normalized.token ||
            previous.agentId != normalized.agentId
        if (connectionChanged && running) {
            log.info("Agent {} 连接参数已变化，使用新配置重连", normalized.agentId)
            try {
                scheduler.schedule(0L) { openConnection() }
            } catch (e: Throwable) {
                log.warn("Agent {} 提交配置重连任务失败: {}", normalized.agentId, e.message)
            }
        }
        runCatching { onConfigUpdated(normalized) }
            .onFailure { log.warn("Agent {} 持久化配置失败: {}", normalized.agentId, it.message) }
    }

    /**
     * 处理引擎下发命令：调用注入处理器，并以相同 requestId 回发 COMMAND_RESULT。
     *
     * 处理器抛异常时转换为失败结果回执，而不是让异常穿透导致连接关闭。
     */
    private fun handleCommand(envelope: AgentEnvelope) {
        val requestId = envelope.requestId
        if (!authenticated) {
            log.warn("Agent {} 尚未完成认证，忽略引擎 COMMAND（requestId={}）", config.agentId, requestId ?: "-")
            return
        }
        if (requestId == null) {
            log.warn("Agent {} 收到缺少 requestId 的 COMMAND，将使用空 requestId 回执", config.agentId)
        }
        val commandPayload = try {
            AgentProtocolJson.decodePayload(AgentCommandPayload.serializer(), envelope.payload)
        } catch (e: Throwable) {
            log.warn("Agent {} 无法解析 COMMAND 载荷: {}", config.agentId, e.message)
            return
        }
        val effectiveRequestId = requestId.orEmpty()
        val result = try {
            commandHandler(commandPayload, effectiveRequestId)
        } catch (e: Throwable) {
            log.warn(
                "Agent {} 执行命令 {} 时处理器抛出异常: {}",
                config.agentId,
                commandPayload.command,
                e.message
            )
            AgentCommandResultPayload(
                command = commandPayload.command,
                success = false,
                details = "Error: ${e.message ?: e.javaClass.simpleName}"
            )
        }
        sendCommandResult(effectiveRequestId, result)
    }

    // ─── 发送与队列 ──────────────────────────────────────────────

    /**
     * 统一的业务消息发送入口。
     *
     * 已认证且已连接时直接尝试通过传输层发送；否则（或发送提交失败时）写入有界队列。
     * 全程由 sendLock 串行化，确保消息先后顺序与队列排空顺序一致。
     */
    private fun deliver(envelope: AgentEnvelope, summary: String) {
        val text = encodeSafely(envelope) ?: return
        val queued = QueuedMessage(text, envelope.type, summary)
        synchronized(sendLock) {
            if (authenticated && connected) {
                val current = transport
                if (current != null && attemptSend(current, text)) {
                    logOutbound(envelope.type, summary)
                    return
                }
            }
            enqueueLocked(queued)
        }
    }

    /**
     * 认证通过后按 FIFO 顺序排空待发队列。
     *
     * 若某条消息提交失败则保留在队首并停止排空，等待重连成功后的下一次排空继续发送，
     * 避免乱序或丢失。
     */
    private fun drainPending() {
        val remaining = synchronized(sendLock) {
            while (authenticated && connected) {
                val current = transport ?: break
                val next = pending.firstOrNull() ?: break
                if (!attemptSend(current, next.text)) {
                    break
                }
                pending.removeFirst()
                logOutbound(next.type, next.summary)
            }
            pending.size
        }
        if (remaining > 0) {
            log.debug("Agent {} 队列仍有 {} 条消息等待连接恢复", config.agentId, remaining)
        }
    }

    /**
     * 将有界队列写入：队列达到 queueCapacity 时循环丢弃最旧消息，保证内存占用可控。
     */
    private fun enqueueLocked(message: QueuedMessage) {
        val capacity = config.queueCapacity.coerceAtLeast(1)
        while (pending.size >= capacity) {
            pending.removeFirst()
        }
        pending.addLast(message)
    }

    /** 关闭传输层并吞掉关闭过程中的异常，避免清理流程被单个传输实现异常打断。 */
    private fun closeQuietly(current: AgentTransport?) {
        if (current == null) {
            return
        }
        try {
            current.close()
        } catch (e: Throwable) {
            log.debug("Agent {} 关闭传输层异常: {}", config.agentId, e.message)
        }
    }

    /** 尝试调用传输层发送，任何同步异常都转换为 false（由调用方入队/停止排空）。 */
    private fun attemptSend(current: AgentTransport, text: String): Boolean {
        return try {
            current.send(text)
        } catch (e: Throwable) {
            log.debug("Agent {} 传输层发送异常: {}", config.agentId, e.message)
            false
        }
    }

    /** 编码信封；编码失败理论上只可能是内部数据异常，记录日志后丢弃该条消息，不影响后续消息。 */
    private fun encodeSafely(envelope: AgentEnvelope): String? {
        return try {
            AgentProtocolJson.encode(envelope)
        } catch (e: Throwable) {
            log.warn("Agent {} 编码 {} 消息失败: {}", config.agentId, envelope.type, e.message)
            null
        }
    }

    /**
     * 输出发往引擎的消息摘要。
     *
     * HEARTBEAT 每 15 秒一次，使用 debug 级别避免刷屏；其余消息按 info 级别输出类型与关键标识
     * （事件类型/告警类型/requestId），便于运维在控制台确认 Agent 与引擎通信正常。
     */
    private fun logOutbound(type: String, summary: String) {
        if (!config.logOutbound) {
            return
        }
        if (type == AgentMessageTypes.HEARTBEAT) {
            log.debug("[→Aluer引擎] HEARTBEAT")
            return
        }
        if (summary.isBlank()) {
            log.info("[→Aluer引擎] {}", type)
        } else {
            log.info("[→Aluer引擎] {} {}", type, summary)
        }
    }

    /** 待发送队列条目：预先保存文本与日志摘要，避免排空时重复解码。 */
    private data class QueuedMessage(
        val text: String,
        val type: String,
        val summary: String
    )

    companion object {
        /** 插件版本常量；与 gradle allprojects version / plugin.yml version 保持一致 */
        const val AGENT_VERSION: String = "6.0.0"

        /** 握手声明的能力：事件采集、指标上报、命令执行、告警上报与配置热更新。 */
        val SUPPORTED_CAPABILITIES: List<String> = listOf(
            AgentCapabilities.EVENTS,
            AgentCapabilities.METRICS,
            AgentCapabilities.COMMANDS,
            AgentCapabilities.ALERTS,
            AgentCapabilities.CONFIG_SYNC
        )

        /**
         * 构造带 agentId 查询参数的连接地址。
         *
         * 兼容 server-url 中已带查询参数（用 & 追加）或以 ?/& 结尾的写法；
         * agentId 使用 UTF-8 URL 编码，避免特殊字符破坏查询串。
         */
        fun buildConnectionUrl(serverUrl: String, agentId: String): String {
            val base = serverUrl.trim()
            val separator = when {
                base.endsWith("?") || base.endsWith("&") -> ""
                base.contains('?') -> "&"
                else -> "?"
            }
            val encodedId = URLEncoder.encode(agentId, StandardCharsets.UTF_8)
            return "$base${separator}agentId=$encodedId"
        }
    }
}
