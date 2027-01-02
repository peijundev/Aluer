package com.aluer.protocol.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Agent 协议 v2 信封与各消息载荷编解码单元测试。
 *
 * 验证握手、心跳、事件、指标、告警、命令、命令结果、配置同步与错误信封的字段完整往返，
 * 以及未知字段兼容行为，作为 M2 引擎与插件协议实现的回归基线。
 */
class AgentProtocolTest {

    @Test
    fun `handshake envelope round trips with all fields`() {
        val payload = AgentHandshakePayload(
            agentVersion = "7.1.0",
            minecraftVersion = "1.21.1",
            serverBrand = "Paper",
            capabilities = listOf(AgentCapabilities.EVENTS, AgentCapabilities.METRICS, AgentCapabilities.COMMANDS),
            token = "secret-token",
            serverPort = 25565
        )
        val envelope = AgentProtocolJson.handshake("agent-node-1", payload)

        assertEquals(AGENT_PROTOCOL_VERSION, envelope.protocolVersion)
        assertEquals(AgentMessageTypes.HANDSHAKE, envelope.type)
        assertEquals("agent-node-1", envelope.agentId)
        assertNull(envelope.requestId)

        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(envelope))
        assertEquals(envelope, decoded)
        val decodedPayload = AgentProtocolJson.decodePayload(AgentHandshakePayload.serializer(), decoded.payload)
        assertEquals(payload, decodedPayload)
    }

    @Test
    fun `handshake ack carries acceptance decision`() {
        val ack = AgentProtocolJson.handshakeAck(
            "agent-node-1",
            AgentHandshakeAckPayload(accepted = true, serverTime = 123L, message = "ok")
        )
        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(ack))
        assertEquals(AgentMessageTypes.HANDSHAKE_ACK, decoded.type)
        val payload = AgentProtocolJson.decodePayload(AgentHandshakeAckPayload.serializer(), decoded.payload)
        assertTrue(payload.accepted)
        assertEquals(123L, payload.serverTime)
    }

    @Test
    fun `heartbeat envelope round trips summary metrics`() {
        val envelope = AgentProtocolJson.heartbeat(
            "agent-1",
            AgentHeartbeatPayload(status = "alive", uptimeSeconds = 42, tps = 19.8, onlinePlayers = 3)
        )
        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(envelope))
        assertEquals(AgentMessageTypes.HEARTBEAT, decoded.type)
        val payload = AgentProtocolJson.decodePayload(AgentHeartbeatPayload.serializer(), decoded.payload)
        assertEquals(19.8, payload.tps)
        assertEquals(3, payload.onlinePlayers)
        assertEquals(42, payload.uptimeSeconds)
    }

    @Test
    fun `event envelope preserves event type and nested data`() {
        val data = buildJsonObject {
            put("playerName", "Steve")
            put("x", 12.5)
        }
        val envelope = AgentProtocolJson.event("agent-2", AgentEvents.PLAYER_JOIN, data)
        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(envelope))
        assertEquals(AgentMessageTypes.EVENT, decoded.type)
        val payload = AgentProtocolJson.decodePayload(AgentEventPayload.serializer(), decoded.payload)
        assertEquals(AgentEvents.PLAYER_JOIN, payload.eventType)
        assertEquals("Steve", payload.data["playerName"]?.toString()?.trim('"'))
    }

    @Test
    fun `metrics envelope round trips with source marker`() {
        val envelope = AgentProtocolJson.metrics(
            "agent-1",
            AgentMetricsPayload(tps = 20.0, onlinePlayers = 5, connections = 5, source = "bukkit", uptimeSeconds = 100)
        )
        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(envelope))
        val payload = AgentProtocolJson.decodePayload(AgentMetricsPayload.serializer(), decoded.payload)
        assertEquals(20.0, payload.tps)
        assertEquals("bukkit", payload.source)
        assertEquals(5, payload.onlinePlayers)
    }

    @Test
    fun `alert envelope round trips confidence and source`() {
        val envelope = AgentProtocolJson.alert(
            "agent-1",
            AgentAlertPayload("SECURITY_SPEED", "即时拦截", 0.95, "Steve")
        )
        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(envelope))
        val payload = AgentProtocolJson.decodePayload(AgentAlertPayload.serializer(), decoded.payload)
        assertEquals("SECURITY_SPEED", payload.alertType)
        assertEquals(0.95, payload.confidence)
        assertEquals("Steve", payload.source)
    }

    @Test
    fun `command and command result share request id`() {
        val command = AgentProtocolJson.command(
            "agent-1",
            "req-42",
            AgentCommandPayload(command = AgentCommands.KICK, target = "Steve", reason = "cheat")
        )
        val decodedCommand = AgentProtocolJson.decode(AgentProtocolJson.encode(command))
        assertEquals("req-42", decodedCommand.requestId)
        val cmdPayload = AgentProtocolJson.decodePayload(AgentCommandPayload.serializer(), decodedCommand.payload)
        assertEquals(AgentCommands.KICK, cmdPayload.command)
        assertEquals("Steve", cmdPayload.target)

        val result = AgentProtocolJson.commandResult(
            "agent-1",
            "req-42",
            AgentCommandResultPayload(command = AgentCommands.KICK, success = true, details = "kicked")
        )
        val decodedResult = AgentProtocolJson.decode(AgentProtocolJson.encode(result))
        assertEquals("req-42", decodedResult.requestId)
        assertEquals(AgentMessageTypes.COMMAND_RESULT, decodedResult.type)
        val resultPayload = AgentProtocolJson.decodePayload(AgentCommandResultPayload.serializer(), decodedResult.payload)
        assertTrue(resultPayload.success)
    }

    @Test
    fun `config sync and error envelopes round trip`() {
        val settings = buildJsonObject { put("heartbeatSeconds", 10) }
        val sync = AgentProtocolJson.decode(AgentProtocolJson.encode(AgentProtocolJson.configSync("agent-1", settings)))
        assertEquals(AgentMessageTypes.CONFIG_SYNC, sync.type)
        val syncPayload = AgentProtocolJson.decodePayload(AgentConfigSyncPayload.serializer(), sync.payload)
        assertEquals("10", syncPayload.settings["heartbeatSeconds"]?.toString())

        val error = AgentProtocolJson.decode(
            AgentProtocolJson.encode(AgentProtocolJson.error("agent-1", AgentErrorCodes.AUTH_FAILED, "bad token", "req-7"))
        )
        assertEquals(AgentMessageTypes.ERROR, error.type)
        assertEquals("req-7", error.requestId)
        val errorPayload = AgentProtocolJson.decodePayload(AgentErrorPayload.serializer(), error.payload)
        assertEquals(AgentErrorCodes.AUTH_FAILED, errorPayload.code)
    }

    @Test
    fun `envelope with request id preserves correlation`() {
        val envelope = AgentEnvelope(
            type = AgentMessageTypes.COMMAND,
            agentId = "agent-node-2",
            requestId = "req-42",
            payload = AgentProtocolJson.simplePayload("command", "KICK")
        )
        val decoded = AgentProtocolJson.decode(AgentProtocolJson.encode(envelope))
        assertEquals("req-42", decoded.requestId)
        assertEquals("KICK", decoded.payload["command"]?.toString()?.trim('"'))
    }

    @Test
    fun `unknown fields are ignored for forward compatibility`() {
        val raw = """{"protocolVersion":2,"type":"HEARTBEAT","agentId":"a1","timestamp":1,"futureField":"x","payload":{}}"""
        val decoded = AgentProtocolJson.decode(raw)
        assertEquals(AgentMessageTypes.HEARTBEAT, decoded.type)
        assertEquals("a1", decoded.agentId)
    }

    @Test
    fun `default capability list is empty`() {
        val payload = AgentHandshakePayload("7.1.0", "1.21.1", "Paper")
        assertNotNull(payload.capabilities)
        assertTrue(payload.capabilities.isEmpty())
    }
}
