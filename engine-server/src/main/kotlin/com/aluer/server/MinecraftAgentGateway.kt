package com.aluer.server

import com.aluer.audit.SecurityAuditService
import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.agent.AgentAlertPayload
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload
import com.aluer.protocol.agent.AgentConfigSyncPayload
import com.aluer.protocol.agent.AgentEnvelope
import com.aluer.protocol.agent.AgentErrorCodes
import com.aluer.protocol.agent.AgentEventPayload
import com.aluer.protocol.agent.AgentHandshakeAckPayload
import com.aluer.protocol.agent.AgentHandshakePayload
import com.aluer.protocol.agent.AgentHeartbeatPayload
import com.aluer.protocol.agent.AgentMessageTypes
import com.aluer.protocol.agent.AgentMetricsPayload
import com.aluer.protocol.agent.AgentProtocolJson
import com.aluer.protocol.agent.AGENT_PROTOCOL_VERSION
import com.aluer.selfhost.ServerInstanceStore
import com.google.gson.JsonObject
import kotlinx.serialization.json.JsonObject as KJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer

/**
 * Minecraft 插件 Agent 的 WebSocket 网关（协议 v2）。
 *
 * <p>WHY：旧 `AgentWebSocketServer` 使用无版本、无认证的自由载荷协议，且连接后立即信任对端。
 * 本网关在 `/agent/v2` 上执行严格会话状态机：连接必须携带 agentId → 限时完成 HANDSHAKE
 * （校验协议版本、agentId 一致性与可选的认证令牌）→ 收到 HANDSHAKE_ACK 后才允许发送事件/指标/告警；
 * 任何违规都会收到结构化 ERROR 信封并关闭连接，同时记录审计日志。</p>
 *
 * <p>旧 `/agent` 端点由 [LegacyAgentWebSocketHandler] 统一拒绝并提示升级，不做协议兼容。</p>
 */
@Component
class MinecraftAgentGateway(
    private val registry: AgentRegistry,
    private val config: ServerGuardConfig,
    private val instanceStore: ServerInstanceStore? = null,
) : TextWebSocketHandler() {

    private val logger = LoggerFactory.getLogger(MinecraftAgentGateway::class.java)

    @field:Autowired(required = false)
    private var auditService: SecurityAuditService? = null

    /** 已通过握手认证的 agentId → WebSocket 会话。 */
    private val sessions = ConcurrentHashMap<String, WebSocketSession>()

    /** 等待握手的连接：sessionId → 待认证连接信息。 */
    private val pending = ConcurrentHashMap<String, PendingConnection>()

    /** 每连接独立定时器，用于在超时时间内未完成握手时强制断开。 */
    private val timeoutScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "aluer-agent-handshake-timeout").apply { isDaemon = true }
    }

    @Volatile
    private var eventHandler: BiConsumer<String, JsonObject>? = null

    @Volatile
    private var metricsHandler: BiConsumer<String, JsonObject>? = null

    @Volatile
    private var alertHandler: BiConsumer<String, JsonObject>? = null

    @Volatile
    private var commandResultHandler: BiConsumer<String, JsonObject>? = null

    private data class PendingConnection(
        val agentId: String,
        val session: WebSocketSession,
        var timeoutFuture: ScheduledFuture<*>? = null
    )

    // ─── WebSocket 生命周期 ─────────────────────────────

    public override fun afterConnectionEstablished(session: WebSocketSession) {
        val agentId = extractQueryParam(session, "agentId")
        if (agentId.isNullOrBlank()) {
            logger.warn("Rejected agent connection without agentId from {}", session.remoteAddress)
            closeSession(session, CloseStatus.BAD_DATA, "missing agentId")
            return
        }
        val pendingConnection = PendingConnection(agentId, session)
        pending[session.id] = pendingConnection
        // 未在规定时间内完成握手的连接一律断开，避免未认证连接长期占用资源
        pendingConnection.timeoutFuture = timeoutScheduler.schedule({
            if (pending.remove(session.id) != null) {
                logger.warn("Agent {} handshake timeout from {}", agentId, session.remoteAddress)
                sendErrorAndClose(session, agentId, AgentErrorCodes.HANDSHAKE_REQUIRED, "handshake timeout")
            }
        }, HANDSHAKE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        logger.debug("Agent {} connected (pending handshake) from {}", agentId, session.remoteAddress)
    }

    public override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val pendingConnection = pending[session.id]
        val agentId = pendingConnection?.agentId ?: findAgentIdBySession(session.id)
        if (agentId == null) {
            closeSession(session, CloseStatus.BAD_DATA, "unknown session")
            return
        }

        val envelope: AgentEnvelope = try {
            AgentProtocolJson.decode(message.payload)
        } catch (e: Exception) {
            logger.warn("Invalid protocol message from agent {}: {}", agentId, e.message)
            if (pendingConnection != null) {
                sendErrorAndClose(session, agentId, AgentErrorCodes.INVALID_MESSAGE, "invalid JSON message")
            } else {
                sendEnvelope(session, AgentProtocolJson.error(agentId, AgentErrorCodes.INVALID_MESSAGE, "invalid JSON message"))
            }
            return
        }

        if (envelope.protocolVersion != AGENT_PROTOCOL_VERSION) {
            val message = "unsupported protocol version ${envelope.protocolVersion}, expected $AGENT_PROTOCOL_VERSION"
            logger.warn("Agent {} rejected: {}", agentId, message)
            registry.markError(agentId, message)
            audit(agentId, "PROTOCOL_REJECTED", message)
            sendErrorAndClose(session, agentId, AgentErrorCodes.UNSUPPORTED_PROTOCOL, message)
            return
        }

        if (envelope.agentId != agentId) {
            val message = "agentId mismatch: url=$agentId, envelope=${envelope.agentId}"
            logger.warn(message)
            sendErrorAndClose(session, agentId, AgentErrorCodes.AGENT_ID_MISMATCH, message)
            return
        }

        if (pendingConnection != null) {
            handlePendingMessage(pendingConnection, envelope)
        } else {
            if (sessions[agentId] !== session) {
                // 已被新连接抢占的旧连接发来的消息直接忽略，避免污染新会话状态
                closeSession(session, CloseStatus.POLICY_VIOLATION, "session replaced")
                return
            }
            handleAuthenticatedMessage(agentId, session, envelope)
        }
    }

    public override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        pending.remove(session.id)?.timeoutFuture?.cancel(false)
        val agentId = findAgentIdBySession(session.id)
        if (agentId != null && sessions.remove(agentId, session)) {
            registry.markOffline(agentId, "connection closed: ${status.code}")
            audit(agentId, "DISCONNECTED", "status=${status.code} reason=${status.reason.orEmpty()}")
            logger.info("Agent {} disconnected (status={}), remaining={}", agentId, status.code, sessions.size)
        }
    }

    public override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        val agentId = pending[session.id]?.agentId ?: findAgentIdBySession(session.id)
        logger.error("Transport error for agent {}: {}", agentId, exception.message)
        if (agentId != null) {
            registry.recordError(agentId, "transport error: ${exception.message}")
        }
    }

    // ─── 握手与消息处理 ────────────────────────────────

    private fun handlePendingMessage(connection: PendingConnection, envelope: AgentEnvelope) {
        val session = connection.session
        val agentId = connection.agentId
        if (envelope.type != AgentMessageTypes.HANDSHAKE) {
            sendErrorAndClose(session, agentId, AgentErrorCodes.HANDSHAKE_REQUIRED, "handshake required before ${envelope.type}")
            return
        }

        val handshake = try {
            AgentProtocolJson.decodePayload(AgentHandshakePayload.serializer(), envelope.payload)
        } catch (e: Exception) {
            sendErrorAndClose(session, agentId, AgentErrorCodes.INVALID_MESSAGE, "invalid handshake payload")
            return
        }

        // 多实例：优先按 agentId 匹配实例独立 token；未匹配时回退全局 agent token（兼容外部 Agent）
        val instanceToken = instanceStore?.findByAgentId(agentId)?.state?.agentToken?.trim().orEmpty()
        val expectedToken = instanceToken.ifEmpty { config.minecraft.agentToken.trim() }
        if (expectedToken.isNotEmpty() && handshake.token != expectedToken) {
            logger.warn("Agent {} authentication failed from {}", agentId, session.remoteAddress)
            registry.markError(agentId, "authentication failed")
            audit(agentId, "AUTH_FAILED", "invalid agent token from ${session.remoteAddress}")
            sendErrorAndClose(session, agentId, AgentErrorCodes.AUTH_FAILED, "invalid agent token")
            return
        }

        // 同一 agentId 重复连接时，新连接抢占旧连接，保证服务端只保留最新会话
        val previous = sessions.put(agentId, session)
        if (previous != null && previous !== session) {
            logger.info("Agent {} reconnected, closing previous session {}", agentId, previous.id)
            audit(agentId, "RECONNECT", "new session replaced ${previous.id}")
            closeSession(previous, CloseStatus.POLICY_VIOLATION, "replaced by new connection")
        }

        pending.remove(session.id)?.timeoutFuture?.cancel(false)
        registry.registerMinecraft(agentId, handshake, session.remoteAddress?.toString().orEmpty())
        audit(agentId, "HANDSHAKE", "version=${handshake.agentVersion} mc=${handshake.minecraftVersion} brand=${handshake.serverBrand}")

        sendEnvelope(
            session,
            AgentProtocolJson.handshakeAck(
                agentId,
                AgentHandshakeAckPayload(accepted = true, message = "protocol v$AGENT_PROTOCOL_VERSION")
            )
        )
        logger.info(
            "Agent {} authenticated: version={}, minecraft={}, brand={}, capabilities={} (online={})",
            agentId, handshake.agentVersion, handshake.minecraftVersion, handshake.serverBrand,
            handshake.capabilities, sessions.size
        )
    }

    private fun handleAuthenticatedMessage(agentId: String, session: WebSocketSession, envelope: AgentEnvelope) {
        try {
            when (envelope.type) {
                AgentMessageTypes.HEARTBEAT -> {
                    val payload = decode(AgentHeartbeatPayload.serializer(), envelope)
                    registry.updateHeartbeat(agentId, payload)
                }
                AgentMessageTypes.EVENT -> {
                    val payload = decode(AgentEventPayload.serializer(), envelope)
                    registry.recordEvent(agentId, "EVENT", payload.eventType)
                    eventHandler?.accept(
                        agentId,
                        buildJsonObject {
                            put("eventType", payload.eventType)
                            put("data", payload.data)
                        }.toGsonJson()
                    )
                }
                AgentMessageTypes.METRICS -> {
                    val payload = decode(AgentMetricsPayload.serializer(), envelope)
                    registry.updateMetrics(agentId, payload)
                    metricsHandler?.accept(
                        agentId,
                        buildJsonObject {
                            put("tps", payload.tps)
                            put("onlinePlayers", payload.onlinePlayers)
                            payload.connections?.let { put("connections", it) }
                            payload.packetsPerSecond?.let { put("packetsPerSecond", it) }
                            payload.tickTime?.let { put("tickTime", it) }
                            put("source", payload.source)
                            put("uptimeSeconds", payload.uptimeSeconds)
                        }.toGsonJson()
                    )
                }
                AgentMessageTypes.ALERT -> {
                    val payload = decode(AgentAlertPayload.serializer(), envelope)
                    registry.recordEvent(agentId, "ALERT", "${payload.alertType}: ${payload.message}")
                    alertHandler?.accept(
                        agentId,
                        buildJsonObject {
                            put("alertType", payload.alertType)
                            put("message", payload.message)
                            put("confidence", payload.confidence)
                            put("source", payload.source)
                        }.toGsonJson()
                    )
                }
                AgentMessageTypes.COMMAND_RESULT -> {
                    val payload = decode(AgentCommandResultPayload.serializer(), envelope)
                    val requestId = envelope.requestId.orEmpty()
                    registry.recordEvent(
                        agentId, "COMMAND_RESULT",
                        "${payload.command} success=${payload.success} requestId=$requestId ${payload.details}"
                    )
                    audit(agentId, "COMMAND_RESULT", "${payload.command} success=${payload.success} requestId=$requestId ${payload.details}")
                    commandResultHandler?.accept(
                        agentId,
                        buildJsonObject {
                            put("requestId", requestId)
                            put("command", payload.command)
                            put("success", payload.success)
                            put("details", payload.details)
                        }.toGsonJson()
                    )
                }
                AgentMessageTypes.CONFIG_SYNC -> {
                    val payload = decode(AgentConfigSyncPayload.serializer(), envelope)
                    registry.recordEvent(agentId, "CONFIG_SYNC", "settings keys=${payload.settings.keys}")
                }
                AgentMessageTypes.ERROR -> {
                    val code = envelope.payload["code"]?.toString()?.trim('"').orEmpty()
                    val message = envelope.payload["message"]?.toString()?.trim('"').orEmpty()
                    registry.recordError(agentId, "agent error [$code]: $message")
                    logger.warn("Agent {} reported error: {} {}", agentId, code, message)
                }
                AgentMessageTypes.HANDSHAKE -> {
                    // 已认证连接重复发送握手视为协议错误，回错误但不断开
                    sendEnvelope(
                        session,
                        AgentProtocolJson.error(agentId, AgentErrorCodes.UNKNOWN_MESSAGE_TYPE, "already authenticated", envelope.requestId)
                    )
                }
                else -> {
                    logger.debug("Unknown message type from agent {}: {}", agentId, envelope.type)
                    sendEnvelope(
                        session,
                        AgentProtocolJson.error(agentId, AgentErrorCodes.UNKNOWN_MESSAGE_TYPE, "unknown type ${envelope.type}", envelope.requestId)
                    )
                }
            }
        } catch (e: Exception) {
            logger.warn("Failed to process {} from agent {}: {}", envelope.type, agentId, e.message)
            registry.recordError(agentId, "failed to process ${envelope.type}: ${e.message}")
            sendEnvelope(
                session,
                AgentProtocolJson.error(agentId, AgentErrorCodes.INVALID_MESSAGE, "invalid ${envelope.type} payload", envelope.requestId)
            )
        }
    }

    private fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, envelope: AgentEnvelope): T =
        AgentProtocolJson.decodePayload(serializer, envelope.payload)

    // ─── 命令下发 ──────────────────────────────────────

    /** 向指定 Agent 下发命令（兼容旧调用签名），成功返回 true。 */
    fun sendCommand(agentId: String, commandType: String, target: String, reason: String): Boolean =
        sendCommandWithRequestId(agentId, AgentCommandPayload(commandType, target, reason)) != null

    /**
     * 向指定 Agent 下发命令并返回请求关联 ID；Agent 未连接或发送失败返回 null。
     */
    fun sendCommandWithRequestId(
        agentId: String,
        payload: AgentCommandPayload,
        requestId: String = UUID.randomUUID().toString()
    ): String? {
        val session = sessions[agentId]?.takeIf { it.isOpen }
        if (session == null) {
            logger.warn("Cannot send command {}: agent {} not connected", payload.command, agentId)
            return null
        }
        val envelope = AgentProtocolJson.command(agentId, requestId, payload)
        if (!sendEnvelope(session, envelope)) {
            return null
        }
        registry.recordEvent(agentId, "COMMAND_SENT", "${payload.command} target=${payload.target}")
        audit(agentId, "COMMAND_SENT", "${payload.command} target=${payload.target} reason=${payload.reason} requestId=$requestId")
        return requestId
    }

    /** 向指定 Agent 下发配置同步载荷；Agent 未连接或发送失败返回 false。 */
    fun sendConfigSync(agentId: String, settings: KJsonObject): Boolean {
        val session = sessions[agentId]?.takeIf { it.isOpen } ?: return false
        val envelope = AgentProtocolJson.configSync(agentId, settings)
        if (!sendEnvelope(session, envelope)) return false
        registry.recordEvent(agentId, "CONFIG_SYNC_SENT", "settings keys=${settings.keys}")
        audit(agentId, "CONFIG_SYNC_SENT", "keys=${settings.keys}")
        return true
    }

    /** 向所有已连接 Agent 广播命令（兼容旧调用签名），返回成功下发的 Agent 数量。 */
    fun broadcastCommand(commandType: String, target: String, reason: String): Int =
        broadcastCommand(AgentCommandPayload(commandType, target, reason))

    /** 向所有已连接 Agent 广播命令载荷，返回成功下发的 Agent 数量。 */
    fun broadcastCommand(payload: AgentCommandPayload): Int {
        var count = 0
        for (agentId in sessions.keys.toList()) {
            if (sendCommandWithRequestId(agentId, payload) != null) {
                count++
            }
        }
        return count
    }

    // ─── 处理器注册 ────────────────────────────────────

    fun setEventHandler(handler: BiConsumer<String, JsonObject>) {
        eventHandler = handler
    }

    fun setMetricsHandler(handler: BiConsumer<String, JsonObject>) {
        metricsHandler = handler
    }

    fun setAlertHandler(handler: BiConsumer<String, JsonObject>) {
        alertHandler = handler
    }

    fun setCommandResultHandler(handler: BiConsumer<String, JsonObject>) {
        commandResultHandler = handler
    }

    // ─── 状态查询 ──────────────────────────────────────

    fun getConnectedAgentCount(): Int = sessions.count { it.value.isOpen }

    fun isAgentConnected(agentId: String): Boolean = sessions[agentId]?.isOpen == true

    /** 返回当前已连接 Agent 的 ID 列表（用于接口与测试）。 */
    fun connectedAgentIds(): List<String> = sessions.filter { it.value.isOpen }.keys.sorted()

    // ─── 内部工具 ──────────────────────────────────────

    private fun findAgentIdBySession(sessionId: String): String? =
        sessions.entries.firstOrNull { it.value.id == sessionId }?.key

    private fun extractQueryParam(session: WebSocketSession, name: String): String? {
        val query = session.uri?.rawQuery ?: return null
        for (part in query.split("&")) {
            val kv = part.split("=", limit = 2)
            if (kv.size == 2 && kv[0] == name) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8)
            }
        }
        return null
    }

    private fun sendEnvelope(session: WebSocketSession, envelope: AgentEnvelope): Boolean {
        if (!session.isOpen) {
            return false
        }
        return try {
            val text = AgentProtocolJson.encode(envelope)
            synchronized(session) {
                if (session.isOpen) {
                    session.sendMessage(TextMessage(text))
                }
            }
            true
        } catch (e: Exception) {
            logger.debug("Failed to send {} to agent {}: {}", envelope.type, envelope.agentId, e.message)
            false
        }
    }

    private fun sendErrorAndClose(session: WebSocketSession, agentId: String, code: String, message: String) {
        sendEnvelope(session, AgentProtocolJson.error(agentId, code, message))
        closeSession(session, CloseStatus.POLICY_VIOLATION, code)
    }

    private fun closeSession(session: WebSocketSession, status: CloseStatus, reason: String) {
        try {
            if (session.isOpen) {
                session.close(status.withReason(reason.take(100)))
            }
        } catch (e: Exception) {
            logger.debug("Failed to close websocket session {}: {}", session.id, e.message)
        }
    }

    private fun audit(agentId: String, action: String, details: String) {
        try {
            auditService?.logEvent("AGENT_PROTOCOL", agentId, action, details)
        } catch (e: Exception) {
            logger.debug("Failed to write agent audit event: {}", e.message)
        }
    }

    /** 将 kotlinx JsonObject 转换为 Gson JsonObject，承接既有 Java 侧事件处理器签名。 */
    private fun KJsonObject.toGsonJson(): JsonObject {
        val gson = JsonObject()
        for ((key, value) in this) {
            when (value) {
                is kotlinx.serialization.json.JsonObject -> gson.add(key, value.toGsonJson())
                is kotlinx.serialization.json.JsonArray -> {
                    val arr = com.google.gson.JsonArray()
                    value.forEach { item ->
                        when (item) {
                            is kotlinx.serialization.json.JsonObject -> arr.add(item.toGsonJson())
                            else -> arr.add(stripQuotes(item.toString()))
                        }
                    }
                    gson.add(key, arr)
                }
                else -> when (val parsed = parsePrimitive(value)) {
                    is String -> gson.addProperty(key, parsed)
                    is Number -> gson.addProperty(key, parsed)
                    is Boolean -> gson.addProperty(key, parsed)
                    else -> gson.addProperty(key, parsed.toString())
                }
            }
        }
        return gson
    }

    private fun stripQuotes(value: String): String =
        if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) value.substring(1, value.length - 1) else value

    private fun parsePrimitive(value: kotlinx.serialization.json.JsonElement): Any {
        val raw = value.toString()
        if (raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length - 1)
        }
        return when (raw) {
            "true" -> true
            "false" -> false
            "null" -> ""
            else -> raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: raw
        }
    }

    companion object {
        /** 握手超时时间（秒）：超过该时间未完成握手即断开连接。 */
        const val HANDSHAKE_TIMEOUT_SECONDS: Long = 10
    }
}
