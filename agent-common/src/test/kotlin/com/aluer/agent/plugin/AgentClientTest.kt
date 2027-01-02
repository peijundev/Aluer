package com.aluer.agent.plugin

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.client.AgentHeartbeatMetrics
import com.aluer.agent.plugin.client.AgentRuntimeInfo
import com.aluer.agent.plugin.client.AgentTransport
import com.aluer.agent.plugin.client.AgentTransportFactory
import com.aluer.agent.plugin.client.AgentTransportListener
import com.aluer.agent.plugin.config.AgentConfig
import com.aluer.protocol.agent.AGENT_PROTOCOL_VERSION
import com.aluer.protocol.agent.AgentAlertPayload
import com.aluer.protocol.agent.AgentCapabilities
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload
import com.aluer.protocol.agent.AgentEnvelope
import com.aluer.protocol.agent.AgentErrorCodes
import com.aluer.protocol.agent.AgentEventPayload
import com.aluer.protocol.agent.AgentEvents
import com.aluer.protocol.agent.AgentHandshakeAckPayload
import com.aluer.protocol.agent.AgentHandshakePayload
import com.aluer.protocol.agent.AgentHeartbeatPayload
import com.aluer.protocol.agent.AgentMessageTypes
import com.aluer.protocol.agent.AgentMetricsPayload
import com.aluer.protocol.agent.AgentProtocolJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 协议 v2 AgentClient 状态机单元测试。
 *
 * 通过内存 FakeTransport + ManualScheduler 精确验证：
 * 连接 URL、握手内容、认证后排空队列、握手拒绝/ERROR 退避重连、命令处理与回执、
 * 异常消息不影响连接、队列有界丢弃最旧、心跳周期与指标、断开清理。
 */
class AgentClientTest {

    private val baseConfig = AgentConfig(
        serverUrl = "ws://engine.local:8080/agent/v2",
        token = "test-token",
        agentId = "agent-test-1",
        logOutbound = false,
        heartbeatSeconds = 15,
        reconnectMinSeconds = 2,
        reconnectMaxSeconds = 8,
        queueCapacity = 5
    )

    private val runtimeInfo = AgentRuntimeInfo(
        agentVersion = "7.1.0",
        minecraftVersion = "1.21.1",
        serverBrand = "Paper",
        serverPort = 25565
    )

    private val heartbeatMetrics = AgentHeartbeatMetrics(tps = 19.5, onlinePlayers = 12)

    /** 组装被测客户端与假传输/手动调度器 */
    private inner class Harness(
        val config: AgentConfig = baseConfig,
        val handler: (AgentCommandPayload, String) -> AgentCommandResultPayload = { command, _ ->
            AgentCommandResultPayload(
                command = command.command,
                success = true,
                details = "handled:${command.target}"
            )
        },
        val runtime: AgentRuntimeInfo = runtimeInfo,
        val metrics: AgentHeartbeatMetrics = heartbeatMetrics,
        val configListener: (AgentConfig) -> Unit = {}
    ) {
        val scheduler = ManualScheduler()
        val factory = FakeTransportFactory()
        var now: Long = 1_000_000L
        val handlerCalls = mutableListOf<Pair<AgentCommandPayload, String>>()

        val client: AgentClient = AgentClient(
            config = config,
            commandHandler = { command, requestId ->
                handlerCalls += command to requestId
                handler(command, requestId)
            },
            runtimeInfoProvider = { runtime },
            heartbeatMetricsProvider = { metrics },
            transportFactory = factory,
            scheduler = scheduler,
            clock = { now },
            onConfigUpdated = configListener
        )

        /** 调用 connect 并执行异步建连任务，再模拟传输层打开（触发握手） */
        fun startAndOpen(): FakeTransport {
            client.connect()
            assertTrue(scheduler.runNextSingle(), "connect() 应提交一个待执行建连任务")
            val transport = factory.latest
            transport.simulateOpen()
            return transport
        }

        /** 建连、打开并完成握手认证 */
        fun startOpenAndAuth(): FakeTransport {
            val transport = startAndOpen()
            transport.simulateText(handshakeAck(accepted = true))
            assertTrue(client.isAuthenticated(), "握手 accepted=true 后应进入已认证状态")
            return transport
        }

        /** 解析某传输层已发送的全部信封 */
        fun sentEnvelopes(transport: FakeTransport = factory.latest): List<AgentEnvelope> {
            return transport.sent.map { AgentProtocolJson.decode(it) }
        }
    }

    // ─── URL 与握手 ──────────────────────────────────────────────

    @Test
    fun `buildConnectionUrl appends agentId query safely`() {
        assertEquals(
            "ws://localhost:8080/agent/v2?agentId=agent-test-1",
            AgentClient.buildConnectionUrl("ws://localhost:8080/agent/v2", "agent-test-1")
        )
        assertEquals(
            "ws://localhost:8080/agent/v2?agentId=a+b%2Fc",
            AgentClient.buildConnectionUrl("ws://localhost:8080/agent/v2", "a b/c")
        )
        assertEquals(
            "ws://localhost:8080/agent/v2?foo=1&agentId=x",
            AgentClient.buildConnectionUrl("ws://localhost:8080/agent/v2?foo=1", "x")
        )
        assertEquals(
            "ws://localhost:8080/agent/v2?agentId=x",
            AgentClient.buildConnectionUrl("ws://localhost:8080/agent/v2?", "x")
        )
        assertEquals(
            "ws://localhost:8080/agent/v2?foo=1&agentId=x",
            AgentClient.buildConnectionUrl("ws://localhost:8080/agent/v2?foo=1&", "x")
        )
    }

    @Test
    fun `connect opens websocket with agentId and sends handshake envelope`() {
        val h = Harness()
        val transport = h.startAndOpen()

        assertEquals(
            "ws://engine.local:8080/agent/v2?agentId=agent-test-1",
            transport.connectedUrl
        )
        assertTrue(h.client.isConnected())
        assertFalse(h.client.isAuthenticated())
        assertTrue(h.client.isRunning())

        val envelope = h.sentEnvelopes(transport).single()
        assertEquals(AGENT_PROTOCOL_VERSION, envelope.protocolVersion)
        assertEquals(AgentMessageTypes.HANDSHAKE, envelope.type)
        assertEquals("agent-test-1", envelope.agentId)

        val payload = AgentProtocolJson.decodePayload(
            AgentHandshakePayload.serializer(),
            envelope.payload
        )
        assertEquals("7.1.0", payload.agentVersion)
        assertEquals("1.21.1", payload.minecraftVersion)
        assertEquals("Paper", payload.serverBrand)
        assertEquals("test-token", payload.token)
        assertEquals(25565, payload.serverPort ?: -1)
        assertTrue(payload.capabilities.contains(AgentCapabilities.EVENTS))
        assertTrue(payload.capabilities.contains(AgentCapabilities.METRICS))
        assertTrue(payload.capabilities.contains(AgentCapabilities.COMMANDS))
        assertTrue(payload.capabilities.contains(AgentCapabilities.ALERTS))
        assertTrue(payload.capabilities.contains(AgentCapabilities.CONFIG_SYNC))
    }

    @Test
    fun `client fills blank agentId with generated UUID`() {
        val h = Harness(config = baseConfig.copy(agentId = ""))
        val transport = h.startAndOpen()

        assertTrue(h.client.agentId.isNotBlank())
        assertEquals(
            "ws://engine.local:8080/agent/v2?agentId=${h.client.agentId}",
            transport.connectedUrl
        )
    }

    // ─── 认证与队列排空 ──────────────────────────────────────────

    @Test
    fun `handshake accepted authenticates drains queue in order and starts heartbeat`() {
        val h = Harness()
        // 未连接时产生的消息应进入队列，不直接发送
        h.client.sendEvent("TEST_EVENT", buildJsonObject { put("key", "value") })
        h.client.sendAlert("SECURITY_TEST", "suspicious", 0.9, "Steve")
        h.client.sendMetrics(
            AgentMetricsPayload(tps = 19.8, onlinePlayers = 4, source = "bukkit")
        )
        assertEquals(3, h.client.pendingQueueSize())

        val transport = h.startAndOpen()
        assertEquals(1, transport.sent.size, "未认证前只应发送 HANDSHAKE")
        assertFalse(h.client.isAuthenticated())

        transport.simulateText(handshakeAck(accepted = true, message = "welcome"))

        assertTrue(h.client.isAuthenticated())
        assertEquals(0, h.client.pendingQueueSize())
        val envelopes = h.sentEnvelopes(transport)
        assertEquals(4, envelopes.size)
        assertEquals(AgentMessageTypes.HANDSHAKE, envelopes[0].type)

        val eventPayload = AgentProtocolJson.decodePayload(
            AgentEventPayload.serializer(),
            envelopes[1].payload
        )
        assertEquals(AgentMessageTypes.EVENT, envelopes[1].type)
        assertEquals("TEST_EVENT", eventPayload.eventType)
        assertEquals("value", eventPayload.data["key"]?.toString()?.trim('"'))

        val alertPayload = AgentProtocolJson.decodePayload(
            AgentAlertPayload.serializer(),
            envelopes[2].payload
        )
        assertEquals(AgentMessageTypes.ALERT, envelopes[2].type)
        assertEquals("SECURITY_TEST", alertPayload.alertType)
        assertEquals("suspicious", alertPayload.message)
        assertEquals(0.9, alertPayload.confidence, 0.0001)
        assertEquals("Steve", alertPayload.source)

        val metricsPayload = AgentProtocolJson.decodePayload(
            AgentMetricsPayload.serializer(),
            envelopes[3].payload
        )
        assertEquals(AgentMessageTypes.METRICS, envelopes[3].type)
        assertEquals(19.8, metricsPayload.tps, 0.0001)
        assertEquals(4, metricsPayload.onlinePlayers)
        assertEquals("bukkit", metricsPayload.source)

        val periodic = h.scheduler.activePeriodics()
        assertEquals(1, periodic.size)
        assertEquals(15_000L, periodic[0].delayMillis)
        assertEquals(15_000L, periodic[0].periodMillis)
    }

    @Test
    fun `bounded queue drops oldest messages when disconnected`() {
        val h = Harness(config = baseConfig.copy(queueCapacity = 3))
        for (index in 1..5) {
            h.client.sendEvent("E$index", buildJsonObject { put("index", index) })
        }
        assertEquals(3, h.client.pendingQueueSize())

        val transport = h.startAndOpen()
        transport.simulateText(handshakeAck(accepted = true))

        val events = h.sentEnvelopes(transport).drop(1)
        assertEquals(3, events.size)
        val eventTypes = events.map {
            AgentProtocolJson.decodePayload(AgentEventPayload.serializer(), it.payload).eventType
        }
        assertEquals(listOf("E3", "E4", "E5"), eventTypes)
    }

    // ─── 握手拒绝 / ERROR / 重连 ────────────────────────────────

    @Test
    fun `handshake rejected closes transport and reconnects with exponential backoff then resets on success`() {
        val h = Harness()
        val first = h.startAndOpen()

        first.simulateText(handshakeAck(accepted = false, message = "bad token"))
        assertFalse(h.client.isConnected())
        assertFalse(h.client.isAuthenticated())
        assertTrue(first.closeCalls >= 1, "握手被拒后应关闭当前传输")
        val firstReconnect = h.scheduler.pendingSingles()
        assertEquals(1, firstReconnect.size)
        assertEquals(2_000L, firstReconnect[0].delayMillis)

        // 第一次重连仍被拒绝：退避翻倍为 4 秒
        assertTrue(h.scheduler.runNextSingle())
        assertEquals(2, h.factory.created.size)
        val second = h.factory.latest
        assertNotEquals(first, second)
        second.simulateOpen()
        second.simulateText(handshakeAck(accepted = false, message = "still bad"))
        val secondReconnect = h.scheduler.pendingSingles()
        assertEquals(1, secondReconnect.size)
        assertEquals(4_000L, secondReconnect[0].delayMillis)

        // 第三次重连成功：认证后退避重置，断线回到初始 2 秒
        assertTrue(h.scheduler.runNextSingle())
        val third = h.factory.latest
        third.simulateOpen()
        third.simulateText(handshakeAck(accepted = true))
        assertTrue(h.client.isAuthenticated())

        third.simulateClose(1006, "connection lost")
        assertFalse(h.client.isAuthenticated())
        val afterAuthClose = h.scheduler.pendingSingles()
        assertEquals(1, afterAuthClose.size)
        assertEquals(2_000L, afterAuthClose[0].delayMillis)
    }

    @Test
    fun `reconnect backoff is capped at reconnectMaxSeconds`() {
        val h = Harness(config = baseConfig.copy(reconnectMinSeconds = 2, reconnectMaxSeconds = 3))
        val first = h.startAndOpen()
        first.simulateText(handshakeAck(accepted = false))

        // 第一次等待 2s，下一次退避应封顶在 3s 而不是 4s
        assertEquals(2_000L, h.scheduler.pendingSingles().single().delayMillis)
        assertTrue(h.scheduler.runNextSingle())
        val second = h.factory.latest
        second.simulateOpen()
        second.simulateText(handshakeAck(accepted = false))
        assertEquals(3_000L, h.scheduler.pendingSingles().single().delayMillis)
        assertTrue(h.scheduler.runNextSingle())
        val third = h.factory.latest
        third.simulateOpen()
        third.simulateText(handshakeAck(accepted = false))
        assertEquals(3_000L, h.scheduler.pendingSingles().single().delayMillis)
    }

    @Test
    fun `engine ERROR disconnects and schedules reconnect`() {
        val h = Harness()
        val transport = h.startOpenAndAuth()

        val errorEnvelope = AgentProtocolJson.error(
            "agent-test-1",
            AgentErrorCodes.AUTH_FAILED,
            "token rejected",
            "req-err-1"
        )
        transport.simulateText(AgentProtocolJson.encode(errorEnvelope))

        assertFalse(h.client.isConnected())
        assertFalse(h.client.isAuthenticated())
        assertTrue(transport.closeCalls >= 1)
        assertEquals(2_000L, h.scheduler.pendingSingles().single().delayMillis)
    }

    @Test
    fun `transport error followed by close only schedules one reconnect and stale callbacks are ignored`() {
        val h = Harness()
        val first = h.startOpenAndAuth()

        first.simulateError(RuntimeException("network down"))
        first.simulateClose(1006, "closed after error")
        val pending = h.scheduler.pendingSingles()
        assertEquals(1, pending.size, "onError 与 onClose 只应触发一次重连调度")
        assertEquals(2_000L, pending.single().delayMillis)

        assertTrue(h.scheduler.runNextSingle())
        assertEquals(2, h.factory.created.size)
        val second = h.factory.latest

        // 旧传输层迟到的回调必须被代际检查丢弃，不能重复调度
        first.simulateClose(1000, "stale close")
        first.simulateError(RuntimeException("stale error"))
        assertTrue(h.scheduler.pendingSingles().isEmpty())

        second.simulateOpen()
        assertEquals(1, second.sent.size)
        assertEquals(
            AgentMessageTypes.HANDSHAKE,
            AgentProtocolJson.decode(second.sent.single()).type
        )
    }

    // ─── 命令处理 ────────────────────────────────────────────────

    @Test
    fun `COMMAND invokes handler and replies COMMAND_RESULT with same requestId`() {
        val h = Harness()
        val transport = h.startOpenAndAuth()

        val command = AgentCommandPayload(
            command = "KICK",
            target = "Steve",
            reason = "cheating"
        )
        val commandEnvelope = AgentProtocolJson.command("agent-test-1", "req-42", command)
        transport.simulateText(AgentProtocolJson.encode(commandEnvelope))

        assertEquals(1, h.handlerCalls.size)
        val (receivedCommand, receivedRequestId) = h.handlerCalls.single()
        assertEquals(command, receivedCommand)
        assertEquals("req-42", receivedRequestId)

        val resultEnvelope = h.sentEnvelopes(transport).last()
        assertEquals(AgentMessageTypes.COMMAND_RESULT, resultEnvelope.type)
        assertEquals("req-42", resultEnvelope.requestId)
        assertEquals("agent-test-1", resultEnvelope.agentId)
        val resultPayload = AgentProtocolJson.decodePayload(
            AgentCommandResultPayload.serializer(),
            resultEnvelope.payload
        )
        assertEquals("KICK", resultPayload.command)
        assertTrue(resultPayload.success)
        assertEquals("handled:Steve", resultPayload.details)
        assertTrue(h.client.isAuthenticated())
    }

    @Test
    fun `command handler exception is converted to failure result and connection stays alive`() {
        val h = Harness(handler = { _, _ -> throw IllegalStateException("boom") })
        val transport = h.startOpenAndAuth()

        transport.simulateText(
            AgentProtocolJson.encode(
                AgentProtocolJson.command(
                    "agent-test-1",
                    "req-boom",
                    AgentCommandPayload(command = "EXECUTE", target = "stop")
                )
            )
        )

        val resultEnvelope = h.sentEnvelopes(transport).last()
        assertEquals(AgentMessageTypes.COMMAND_RESULT, resultEnvelope.type)
        assertEquals("req-boom", resultEnvelope.requestId)
        val resultPayload = AgentProtocolJson.decodePayload(
            AgentCommandResultPayload.serializer(),
            resultEnvelope.payload
        )
        assertFalse(resultPayload.success)
        assertTrue(resultPayload.details.contains("boom"))
        assertTrue(h.client.isAuthenticated())
        assertTrue(h.scheduler.pendingSingles().isEmpty())
    }

    @Test
    fun `COMMAND received before authentication is ignored`() {
        val h = Harness()
        val transport = h.startAndOpen()

        transport.simulateText(
            AgentProtocolJson.encode(
                AgentProtocolJson.command(
                    "agent-test-1",
                    "req-early",
                    AgentCommandPayload(command = "KICK", target = "Steve")
                )
            )
        )

        assertTrue(h.handlerCalls.isEmpty())
        assertTrue(h.client.isConnected())
        assertTrue(h.sentEnvelopes(transport).none { it.type == AgentMessageTypes.COMMAND_RESULT })
    }

    @Test
    fun `config sync applies hot fields and notifies persistence callback`() {
        val persisted = mutableListOf<AgentConfig>()
        val h = Harness(configListener = { persisted += it })
        val transport = h.startOpenAndAuth()

        transport.simulateText(
            AgentProtocolJson.encode(
                AgentProtocolJson.configSync(
                    "agent-test-1",
                    buildJsonObject {
                        put("log-outbound", true)
                        put("heartbeat-seconds", 30)
                        put("reconnect-min-seconds", 3)
                        put("reconnect-max-seconds", 15)
                        put("queue-capacity", 2)
                        put("unknown-key", "ignored")
                    }
                )
            )
        )

        assertTrue(h.client.isAuthenticated())
        assertEquals(true, h.client.config.logOutbound)
        assertEquals(30, h.client.config.heartbeatSeconds)
        assertEquals(3, h.client.config.reconnectMinSeconds)
        assertEquals(15, h.client.config.reconnectMaxSeconds)
        assertEquals(2, h.client.config.queueCapacity)
        assertEquals(30, persisted.lastOrNull()?.heartbeatSeconds)
        // 仅热参数变化时不应重建连接。
        assertEquals(1, h.factory.created.size)
    }

    // ─── 健壮性 ──────────────────────────────────────────────────

    @Test
    fun `malformed unknown and config sync messages do not terminate the connection`() {
        val h = Harness()
        val transport = h.startOpenAndAuth()

        transport.simulateText("{not valid json")
        transport.simulateText(
            AgentProtocolJson.encode(
                AgentEnvelope(
                    type = "UNKNOWN_TYPE",
                    agentId = "engine",
                    payload = JsonObject(emptyMap())
                )
            )
        )
        transport.simulateText(
            AgentProtocolJson.encode(
                AgentProtocolJson.configSync("agent-test-1", buildJsonObject { put("k", 1) })
            )
        )

        assertTrue(h.client.isConnected())
        assertTrue(h.client.isAuthenticated())
        assertTrue(h.handlerCalls.isEmpty())
        assertTrue(h.scheduler.pendingSingles().isEmpty())
    }

    @Test
    fun `send methods produce protocol v2 envelopes and clamp alert confidence`() {
        val h = Harness()
        val transport = h.startOpenAndAuth()

        h.client.sendAlert("SECURITY_REACH", "too far", 2.0, "Steve")
        h.client.sendCommandResult(
            "rid-7",
            AgentCommandResultPayload(command = "BAN_IP", success = true, details = "ok")
        )
        h.client.sendMetrics(AgentMetricsPayload(tps = 20.0, onlinePlayers = 1, source = "fallback"))

        val envelopes = h.sentEnvelopes(transport).drop(1)
        assertEquals(3, envelopes.size)

        val alert = AgentProtocolJson.decodePayload(AgentAlertPayload.serializer(), envelopes[0].payload)
        assertEquals(1.0, alert.confidence, 0.0001)

        assertEquals(AgentMessageTypes.COMMAND_RESULT, envelopes[1].type)
        assertEquals("rid-7", envelopes[1].requestId)
        val result = AgentProtocolJson.decodePayload(
            AgentCommandResultPayload.serializer(),
            envelopes[1].payload
        )
        assertEquals("BAN_IP", result.command)
        assertTrue(result.success)

        assertEquals(AgentMessageTypes.METRICS, envelopes[2].type)
        val metrics = AgentProtocolJson.decodePayload(
            AgentMetricsPayload.serializer(),
            envelopes[2].payload
        )
        assertEquals("fallback", metrics.source)
    }

    // ─── 心跳与断开清理 ──────────────────────────────────────────

    @Test
    fun `heartbeat uses configured period and supplied metrics with uptime`() {
        val h = Harness(config = baseConfig.copy(heartbeatSeconds = 10))
        val transport = h.startOpenAndAuth()

        val periodic = h.scheduler.activePeriodics().single()
        assertEquals(10_000L, periodic.delayMillis)
        assertEquals(10_000L, periodic.periodMillis)

        h.now += 30_000L
        assertTrue(h.scheduler.runPeriodicOnce())

        val heartbeatEnvelope = h.sentEnvelopes(transport).last()
        assertEquals(AgentMessageTypes.HEARTBEAT, heartbeatEnvelope.type)
        val payload = AgentProtocolJson.decodePayload(
            AgentHeartbeatPayload.serializer(),
            heartbeatEnvelope.payload
        )
        assertEquals("alive", payload.status)
        assertEquals(30L, payload.uptimeSeconds)
        assertEquals(19.5, payload.tps ?: Double.NaN, 0.0001)
        assertEquals(12, payload.onlinePlayers)
    }

    @Test
    fun `heartbeat metrics provider failure falls back to empty metrics`() {
        val h = Harness()
        val failingScheduler = h.scheduler
        val failingClient = AgentClient(
            config = baseConfig,
            heartbeatMetricsProvider = { throw IllegalStateException("metrics broken") },
            transportFactory = h.factory,
            scheduler = failingScheduler,
            clock = { h.now }
        )
        failingClient.connect()
        assertTrue(failingScheduler.runNextSingle())
        val transport = h.factory.latest
        transport.simulateOpen()
        transport.simulateText(handshakeAck(accepted = true))
        h.now += 15_000L
        assertTrue(failingScheduler.runPeriodicOnce())
        val heartbeat = h.sentEnvelopes(transport).last()
        assertEquals(AgentMessageTypes.HEARTBEAT, heartbeat.type)
        val payload = AgentProtocolJson.decodePayload(
            AgentHeartbeatPayload.serializer(),
            heartbeat.payload
        )
        assertEquals("alive", payload.status)
        assertEquals(15L, payload.uptimeSeconds)
        assertEquals(null, payload.tps)
        assertEquals(0, payload.onlinePlayers)
    }

    @Test
    fun `disconnect cancels heartbeat closes transport clears queue and ignores late callbacks`() {
        val h = Harness()
        val transport = h.startOpenAndAuth()

        // 让发送失败以产生一条待发队列消息
        transport.sendAccept = false
        h.client.sendEvent("QUEUED", buildJsonObject { put("a", 1) })
        assertEquals(1, h.client.pendingQueueSize())
        val periodic = h.scheduler.activePeriodics().single()

        h.client.disconnect()

        assertFalse(h.client.isConnected())
        assertFalse(h.client.isAuthenticated())
        assertFalse(h.client.isRunning())
        assertTrue(periodic.cancelled, "断开时应取消心跳周期任务")
        assertTrue(h.scheduler.isShutdown)
        assertEquals(0, h.client.pendingQueueSize())
        assertTrue(transport.closeCalls >= 1)

        // 断开后的迟到回调不得再调度重连
        transport.simulateClose(1000, "late close")
        assertTrue(h.scheduler.pendingSingles().isEmpty())
    }

    @Test
    fun `disconnect is idempotent`() {
        val h = Harness()
        h.client.disconnect()
        h.client.disconnect()
        assertFalse(h.client.isRunning())
        assertFalse(h.client.isConnected())
        assertFalse(h.client.isAuthenticated())
    }

    @Test
    fun `handshake ack helper encodes engine response with expected agent id`() {
        val raw = handshakeAck(accepted = true, message = "ok")
        val decoded = AgentProtocolJson.decode(raw)
        assertEquals(AgentMessageTypes.HANDSHAKE_ACK, decoded.type)
        val payload = AgentProtocolJson.decodePayload(
            AgentHandshakeAckPayload.serializer(),
            decoded.payload
        )
        assertTrue(payload.accepted)
        assertEquals("ok", payload.message)
    }

    @Test
    fun `connect is ignored when already running`() {
        val h = Harness()
        h.client.connect()
        h.client.connect()
        assertEquals(1, h.scheduler.pendingSingles().size)
    }

    /** 构造引擎握手确认文本消息 */
    private fun handshakeAck(accepted: Boolean, message: String = "ok"): String {
        return AgentProtocolJson.encode(
            AgentProtocolJson.handshakeAck(
                "agent-test-1",
                AgentHandshakeAckPayload(accepted = accepted, serverTime = 123L, message = message)
            )
        )
    }
}

/** 内存假传输：记录发送内容与关闭次数，由测试主动模拟 onOpen/onText/onClose/onError */
internal class FakeTransport(
    private val listener: AgentTransportListener
) : AgentTransport {

    var connectedUrl: String? = null
    val sent: MutableList<String> = mutableListOf()
    var sendAccept: Boolean = true
    var closeCalls: Int = 0
    private var open: Boolean = false

    override fun connect(url: String) {
        connectedUrl = url
    }

    override fun send(text: String): Boolean {
        if (!sendAccept) {
            return false
        }
        sent.add(text)
        return true
    }

    override fun close() {
        closeCalls++
        open = false
    }

    override fun isOpen(): Boolean = open

    fun simulateOpen() {
        open = true
        listener.onOpen()
    }

    fun simulateText(text: String) {
        listener.onText(text)
    }

    fun simulateClose(code: Int = 1000, reason: String = "") {
        open = false
        listener.onClose(code, reason)
    }

    fun simulateError(cause: Throwable) {
        open = false
        listener.onError(cause)
    }
}

/** 记录每次创建的假传输，便于测试按代际获取最新传输实例 */
internal class FakeTransportFactory : AgentTransportFactory {
    val created: MutableList<FakeTransport> = mutableListOf()

    val latest: FakeTransport
        get() = created.last()

    override fun create(listener: AgentTransportListener): FakeTransport {
        val transport = FakeTransport(listener)
        created.add(transport)
        return transport
    }
}
