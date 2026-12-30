package com.aluer.server

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.agent.AGENT_PROTOCOL_VERSION
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload
import com.aluer.protocol.agent.AgentCommands
import com.aluer.protocol.agent.AgentEnvelope
import com.aluer.protocol.agent.AgentErrorCodes
import com.aluer.protocol.agent.AgentHandshakePayload
import com.aluer.protocol.agent.AgentHeartbeatPayload
import com.aluer.protocol.agent.AgentMessageTypes
import com.aluer.protocol.agent.AgentMetricsPayload
import com.aluer.protocol.agent.AgentProtocolJson
import com.google.gson.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketExtension
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import java.net.InetSocketAddress
import java.net.URI
import java.security.Principal
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.BiConsumer

/**
 * MinecraftAgentGateway 协议 v2 会话状态机测试。
 *
 * 使用轻量 FakeWebSocketSession 验证：握手认证、令牌校验、协议版本与 agentId 校验、
 * 未握手消息拒绝、事件/指标/告警路由、命令下发与结果回执、重复连接抢占、离线标记，
 * 以及旧版端点的升级提示行为。
 */
class MinecraftAgentGatewayTest {

    /** 测试用 WebSocket 会话：记录所有发送的消息与关闭状态。 */
    private class FakeSession(
        private val sessionId: String,
        private val query: String
    ) : WebSocketSession {
        val sent = CopyOnWriteArrayList<String>()
        var closedStatus: CloseStatus? = null
        var open = true

        override fun getId(): String = sessionId
        override fun getUri(): URI = URI.create("ws://localhost:8080/agent/v2?$query")
        override fun getHandshakeHeaders(): HttpHeaders = HttpHeaders()
        override fun getAttributes(): MutableMap<String, Any> = mutableMapOf()
        override fun getPrincipal(): Principal? = null
        override fun getLocalAddress(): InetSocketAddress = InetSocketAddress("127.0.0.1", 8080)
        override fun getRemoteAddress(): InetSocketAddress = InetSocketAddress("127.0.0.1", 50000)
        override fun getAcceptedProtocol(): String = ""
        override fun setTextMessageSizeLimit(messageSizeLimit: Int) {}
        override fun getTextMessageSizeLimit(): Int = 65536
        override fun setBinaryMessageSizeLimit(messageSizeLimit: Int) {}
        override fun getBinaryMessageSizeLimit(): Int = 65536
        override fun getExtensions(): MutableList<WebSocketExtension> = mutableListOf()
        override fun sendMessage(message: WebSocketMessage<*>?) {
            if (message?.payload is String) {
                sent.add(message.payload as String)
            }
        }
        override fun isOpen(): Boolean = open
        override fun close() {
            open = false
        }
        override fun close(status: CloseStatus) {
            closedStatus = status
            open = false
        }

        fun lastEnvelope(): AgentEnvelope = AgentProtocolJson.decode(sent.last())
    }

    private fun newGateway(token: String = ""): Pair<AgentRegistry, MinecraftAgentGateway> {
        val registry = AgentRegistry()
        val config = ServerGuardConfig()
        config.minecraft.agentToken = token
        return registry to MinecraftAgentGateway(registry, config)
    }

    private fun handshakeEnvelope(agentId: String, token: String = "", protocolVersion: Int = AGENT_PROTOCOL_VERSION): AgentEnvelope {
        val base = AgentProtocolJson.handshake(
            agentId,
            AgentHandshakePayload(
                agentVersion = "6.0.0",
                minecraftVersion = "1.21.1",
                serverBrand = "Paper",
                capabilities = listOf("events", "metrics", "commands"),
                token = token
            )
        )
        return base.copy(protocolVersion = protocolVersion)
    }

    private fun connectAndHandshake(
        gateway: MinecraftAgentGateway,
        session: FakeSession,
        agentId: String,
        token: String = ""
    ) {
        gateway.afterConnectionEstablished(session)
        gateway.handleTextMessage(session, TextMessage(AgentProtocolJson.encode(handshakeEnvelope(agentId, token))))
    }

    @Test
    fun `valid handshake authenticates agent and sends ack`() {
        val (registry, gateway) = newGateway()
        val session = FakeSession("s1", "agentId=mc-1")

        connectAndHandshake(gateway, session, "mc-1")

        assertTrue(gateway.isAgentConnected("mc-1"))
        assertEquals(1, gateway.getConnectedAgentCount())
        assertEquals(listOf("mc-1"), gateway.connectedAgentIds())
        val ack = session.lastEnvelope()
        assertEquals(AgentMessageTypes.HANDSHAKE_ACK, ack.type)
        val accepted = AgentProtocolJson.decodePayload(
            com.aluer.protocol.agent.AgentHandshakeAckPayload.serializer(), ack.payload
        )
        assertTrue(accepted.accepted)
        val agent = registry.getAgent("mc-1")!!
        assertEquals("ONLINE", agent["status"])
        assertEquals("6.0.0", agent["version"])
        assertFalse(registry.getAgentEvents("mc-1", 10).isEmpty())
    }

    @Test
    fun `invalid token is rejected with auth error and closed`() {
        val (registry, gateway) = newGateway(token = "secret-token")
        val session = FakeSession("s1", "agentId=mc-1")

        connectAndHandshake(gateway, session, "mc-1", token = "wrong-token")

        assertFalse(gateway.isAgentConnected("mc-1"))
        val error = session.lastEnvelope()
        assertEquals(AgentMessageTypes.ERROR, error.type)
        val code = AgentProtocolJson.decodePayload(
            com.aluer.protocol.agent.AgentErrorPayload.serializer(), error.payload
        ).code
        assertEquals(AgentErrorCodes.AUTH_FAILED, code)
        assertEquals(CloseStatus.POLICY_VIOLATION.code, session.closedStatus?.code)
        assertEquals("ERROR", registry.getAgent("mc-1")!!["status"])
    }

    @Test
    fun `correct token is accepted when configured`() {
        val (_, gateway) = newGateway(token = "secret-token")
        val session = FakeSession("s1", "agentId=mc-1")
        connectAndHandshake(gateway, session, "mc-1", token = "secret-token")
        assertTrue(gateway.isAgentConnected("mc-1"))
    }

    @Test
    fun `message before handshake is rejected`() {
        val (_, gateway) = newGateway()
        val session = FakeSession("s1", "agentId=mc-1")
        gateway.afterConnectionEstablished(session)

        gateway.handleTextMessage(session, TextMessage(AgentProtocolJson.encode(AgentProtocolJson.heartbeat("mc-1"))))

        assertEquals(AgentMessageTypes.ERROR, session.lastEnvelope().type)
        assertEquals(CloseStatus.POLICY_VIOLATION.code, session.closedStatus?.code)
        assertFalse(gateway.isAgentConnected("mc-1"))
    }

    @Test
    fun `unsupported protocol version is rejected`() {
        val (_, gateway) = newGateway()
        val session = FakeSession("s1", "agentId=mc-1")
        gateway.afterConnectionEstablished(session)

        gateway.handleTextMessage(session, TextMessage(AgentProtocolJson.encode(handshakeEnvelope("mc-1", protocolVersion = 1))))

        val code = AgentProtocolJson.decodePayload(
            com.aluer.protocol.agent.AgentErrorPayload.serializer(), session.lastEnvelope().payload
        ).code
        assertEquals(AgentErrorCodes.UNSUPPORTED_PROTOCOL, code)
        assertEquals(CloseStatus.POLICY_VIOLATION.code, session.closedStatus?.code)
    }

    @Test
    fun `agent id mismatch is rejected`() {
        val (_, gateway) = newGateway()
        val session = FakeSession("s1", "agentId=mc-1")
        gateway.afterConnectionEstablished(session)

        gateway.handleTextMessage(session, TextMessage(AgentProtocolJson.encode(handshakeEnvelope("other-agent"))))

        val code = AgentProtocolJson.decodePayload(
            com.aluer.protocol.agent.AgentErrorPayload.serializer(), session.lastEnvelope().payload
        ).code
        assertEquals(AgentErrorCodes.AGENT_ID_MISMATCH, code)
        assertFalse(gateway.isAgentConnected("mc-1"))
    }

    @Test
    fun `missing agentId query closes connection`() {
        val (_, gateway) = newGateway()
        val session = FakeSession("s1", "foo=bar")
        gateway.afterConnectionEstablished(session)
        assertEquals(CloseStatus.BAD_DATA.code, session.closedStatus?.code)
    }

    @Test
    fun `authenticated event metrics alert and heartbeat are routed`() {
        val (registry, gateway) = newGateway()
        val events = mutableListOf<JsonObject>()
        val metrics = mutableListOf<JsonObject>()
        val alerts = mutableListOf<JsonObject>()
        gateway.setEventHandler(BiConsumer { _, data -> events.add(data) })
        gateway.setMetricsHandler(BiConsumer { _, data -> metrics.add(data) })
        gateway.setAlertHandler(BiConsumer { _, data -> alerts.add(data) })
        val session = FakeSession("s1", "agentId=mc-1")
        connectAndHandshake(gateway, session, "mc-1")

        gateway.handleTextMessage(
            session,
            TextMessage(
                AgentProtocolJson.encode(
                    AgentProtocolJson.event("mc-1", "PLAYER_JOIN", buildJsonObject { put("playerName", "Steve") })
                )
            )
        )
        gateway.handleTextMessage(
            session,
            TextMessage(AgentProtocolJson.encode(AgentProtocolJson.metrics("mc-1", AgentMetricsPayload(tps = 19.9, onlinePlayers = 3, source = "bukkit"))))
        )
        gateway.handleTextMessage(
            session,
            TextMessage(AgentProtocolJson.encode(AgentProtocolJson.alert("mc-1", com.aluer.protocol.agent.AgentAlertPayload("SECURITY_SPEED", "fast", 0.95, "Steve"))))
        )
        gateway.handleTextMessage(session, TextMessage(AgentProtocolJson.encode(AgentProtocolJson.heartbeat("mc-1", AgentHeartbeatPayload(tps = 19.8, onlinePlayers = 4)))))

        assertEquals(1, events.size)
        assertEquals("PLAYER_JOIN", events.first()["eventType"].asString)
        assertEquals("Steve", events.first().getAsJsonObject("data")["playerName"].asString)
        assertEquals(1, metrics.size)
        assertEquals(19.9, metrics.first()["tps"].asDouble)
        assertEquals("bukkit", metrics.first()["source"].asString)
        assertEquals(1, alerts.size)
        assertEquals("SECURITY_SPEED", alerts.first()["alertType"].asString)
        val agent = registry.getAgent("mc-1")!!
        assertEquals(19.8, agent["tps"])
        assertEquals(4, agent["onlinePlayers"])
    }

    @Test
    fun `command send and command result callback correlate by requestId`() {
        val (registry, gateway) = newGateway()
        val results = mutableListOf<JsonObject>()
        gateway.setCommandResultHandler(BiConsumer { _, data -> results.add(data) })
        val session = FakeSession("s1", "agentId=mc-1")
        connectAndHandshake(gateway, session, "mc-1")

        val requestId = gateway.sendCommandWithRequestId(
            "mc-1",
            AgentCommandPayload(command = AgentCommands.KICK, target = "Steve", reason = "cheat")
        )
        assertNotNull(requestId)
        val command = session.lastEnvelope()
        assertEquals(AgentMessageTypes.COMMAND, command.type)
        assertEquals(requestId, command.requestId)
        val payload = AgentProtocolJson.decodePayload(
            com.aluer.protocol.agent.AgentCommandPayload.serializer(), command.payload
        )
        assertEquals(AgentCommands.KICK, payload.command)
        assertEquals("Steve", payload.target)

        gateway.handleTextMessage(
            session,
            TextMessage(
                AgentProtocolJson.encode(
                    AgentProtocolJson.commandResult(
                        "mc-1", requestId!!,
                        AgentCommandResultPayload(command = AgentCommands.KICK, success = true, details = "kicked")
                    )
                )
            )
        )

        assertEquals(1, results.size)
        assertEquals(requestId, results.first()["requestId"].asString)
        assertTrue(results.first()["success"].asBoolean)
        assertTrue(registry.getAgentEvents("mc-1", 20).any { it["type"] == "COMMAND_RESULT" })
    }

    @Test
    fun `sendCommand alias returns boolean and broadcast counts connected agents`() {
        val (_, gateway) = newGateway()
        connectAndHandshake(gateway, FakeSession("s1", "agentId=a1"), "a1")
        connectAndHandshake(gateway, FakeSession("s2", "agentId=a2"), "a2")

        assertTrue(gateway.sendCommand("a1", AgentCommands.CLEAR_LAG, "", "test"))
        assertFalse(gateway.sendCommand("missing", AgentCommands.CLEAR_LAG, "", "test"))
        assertEquals(2, gateway.broadcastCommand(AgentCommands.SAVE_ALL, "", "test"))
    }

    @Test
    fun `duplicate connection replaces previous session`() {
        val (_, gateway) = newGateway()
        val first = FakeSession("s1", "agentId=mc-1")
        connectAndHandshake(gateway, first, "mc-1")
        val second = FakeSession("s2", "agentId=mc-1")
        connectAndHandshake(gateway, second, "mc-1")

        assertFalse(first.open)
        assertEquals(CloseStatus.POLICY_VIOLATION.code, first.closedStatus?.code)
        assertTrue(gateway.isAgentConnected("mc-1"))
        assertEquals(1, gateway.getConnectedAgentCount())
        assertEquals(1, second.sent.size)
    }

    @Test
    fun `closing session marks agent offline`() {
        val (registry, gateway) = newGateway()
        val session = FakeSession("s1", "agentId=mc-1")
        connectAndHandshake(gateway, session, "mc-1")

        gateway.afterConnectionClosed(session, CloseStatus.NORMAL)

        assertFalse(gateway.isAgentConnected("mc-1"))
        assertEquals(0, gateway.getConnectedAgentCount())
        assertEquals("OFFLINE", registry.getAgent("mc-1")!!["status"])
    }

    @Test
    fun `invalid json from authenticated agent returns error without disconnect`() {
        val (_, gateway) = newGateway()
        val session = FakeSession("s1", "agentId=mc-1")
        connectAndHandshake(gateway, session, "mc-1")

        gateway.handleTextMessage(session, TextMessage("not-json"))

        assertEquals(AgentMessageTypes.ERROR, session.lastEnvelope().type)
        assertTrue(gateway.isAgentConnected("mc-1"))
    }

    @Test
    fun `legacy handler rejects with upgrade hint and closes`() {
        val handler = LegacyAgentWebSocketHandler()
        val session = FakeSession("legacy-1", "")
        handler.afterConnectionEstablished(session)

        val envelope = session.lastEnvelope()
        assertEquals(AgentMessageTypes.ERROR, envelope.type)
        val error = AgentProtocolJson.decodePayload(
            com.aluer.protocol.agent.AgentErrorPayload.serializer(), envelope.payload
        )
        assertEquals(AgentErrorCodes.LEGACY_PROTOCOL, error.code)
        assertTrue(error.message.contains("/agent/v2"))
        assertEquals(CloseStatus.POLICY_VIOLATION.code, session.closedStatus?.code)
    }
}
