package com.aluer.server

import com.aluer.protocol.agent.AgentHandshakePayload
import com.aluer.protocol.agent.AgentHeartbeatPayload
import com.aluer.protocol.agent.AgentMetricsPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * 统一 Agent 注册表单元测试。
 *
 * 覆盖 Minecraft/ACP Agent 注册、心跳与指标更新、离线/错误状态、事件环形缓冲上限与
 * 快照输出字段，确保 REST API  获得 稳定的数据结构。
 */
class AgentRegistryTest {

    private lateinit var registry: AgentRegistry

    @BeforeEach
    fun setUp() {
        registry = AgentRegistry()
    }

    private fun handshake(capabilities: List<String> = listOf("events", "metrics", "commands")) =
        AgentHandshakePayload(
            agentVersion = "7.1.0",
            minecraftVersion = "1.21.1",
            serverBrand = "Paper",
            capabilities = capabilities,
            token = "secret"
        )

    @Test
    fun `registerMinecraft stores handshake metadata and online status`() {
        registry.registerMinecraft("mc-1", handshake(), "127.0.0.1:5000", now = 1000L)

        val snapshot = registry.getAgent("mc-1")
        assertNotNull(snapshot)
        assertEquals("MINECRAFT", snapshot!!["type"])
        assertEquals("ONLINE", snapshot["status"])
        assertEquals("7.1.0", snapshot["version"])
        assertEquals("1.21.1", snapshot["minecraftVersion"])
        assertEquals("Paper", snapshot["serverBrand"])
        assertEquals(listOf("events", "metrics", "commands"), snapshot["capabilities"])
        assertEquals("127.0.0.1:5000", snapshot["remoteAddress"])
        assertEquals(1000L, snapshot["connectedAt"])
        assertEquals(1000L, snapshot["lastHeartbeatAt"])
        assertEquals(1, registry.countOnline(AgentRegistry.AgentType.MINECRAFT))
    }

    @Test
    fun `heartbeat and metrics update summary fields`() {
        registry.registerMinecraft("mc-1", handshake(), "addr", now = 1000L)

        registry.updateHeartbeat("mc-1", AgentHeartbeatPayload(status = "alive", uptimeSeconds = 50, tps = 19.5, onlinePlayers = 4), now = 2000L)
        var snapshot = registry.getAgent("mc-1")!!
        assertEquals(19.5, snapshot["tps"])
        assertEquals(4, snapshot["onlinePlayers"])
        assertEquals(50L, snapshot["uptimeSeconds"])
        assertEquals(2000L, snapshot["lastHeartbeatAt"])

        registry.updateMetrics("mc-1", AgentMetricsPayload(tps = 20.0, onlinePlayers = 5, source = "bukkit", uptimeSeconds = 60), now = 3000L)
        snapshot = registry.getAgent("mc-1")!!
        assertEquals(20.0, snapshot["tps"])
        assertEquals(5, snapshot["onlinePlayers"])
        assertEquals("bukkit", snapshot["metricsSource"])
        assertEquals(60L, snapshot["uptimeSeconds"])
    }

    @Test
    fun `markOffline and markError reflect status and reason`() {
        registry.registerMinecraft("mc-1", handshake(), "addr", now = 1000L)
        registry.markOffline("mc-1", "connection closed", now = 2000L)
        val offline = registry.getAgent("mc-1")!!
        assertEquals("OFFLINE", offline["status"])
        assertEquals("connection closed", offline["lastError"])
        assertEquals(2000L, offline["disconnectedAt"])
        assertEquals(0, registry.countOnline())

        registry.markError("mc-2", "invalid token", now = 3000L)
        val errored = registry.getAgent("mc-2")!!
        assertEquals("ERROR", errored["status"])
        assertEquals("invalid token", errored["lastError"])
    }

    @Test
    fun `events keep newest first and are bounded`() {
        registry.registerMinecraft("mc-1", handshake(), "addr")
        repeat(130) { index ->
            registry.recordEvent("mc-1", "EVENT", "event-$index", now = index.toLong())
        }

        val events = registry.getAgentEvents("mc-1", 500)
        assertEquals(100, events.size)
        assertEquals("event-129", events.first()["summary"])
        assertEquals("event-30", events.last()["summary"])

        val limited = registry.getAgentEvents("mc-1", 5)
        assertEquals(5, limited.size)
        assertEquals("event-129", limited.first()["summary"])
    }

    @Test
    fun `acp agent registration uses unified listing`() {
        registry.registerAcp("acp-1", "Claude Code", version = "1.0.0", capabilities = listOf("fs", "terminal"))

        val agents = registry.listAgents()
        assertEquals(1, agents.size)
        assertEquals("ACP", agents.first()["type"])
        assertEquals("Claude Code", agents.first()["displayName"])
        assertEquals("ONLINE", agents.first()["status"])
        assertEquals(1, registry.countOnline(AgentRegistry.AgentType.ACP))
        assertEquals(0, registry.countOnline(AgentRegistry.AgentType.MINECRAFT))
    }

    @Test
    fun `unknown agent returns null or empty`() {
        assertNull(registry.getAgent("missing"))
        assertTrue(registry.getAgentEvents("missing", 10).isEmpty())
        registry.updateHeartbeat("missing", AgentHeartbeatPayload())
        registry.markOffline("missing")
        registry.recordEvent("missing", "EVENT", "ignored")
        assertNull(registry.getAgent("missing"))
    }
}
