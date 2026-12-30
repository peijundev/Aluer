package com.aluer.agent.plugin

import com.aluer.agent.plugin.config.AgentConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * AgentConfig 解析/默认值/非法值回退单元测试。
 */
class AgentConfigTest {

    @Test
    fun `empty config falls back to defaults and generates agent id`() {
        val config = AgentConfig.parse(emptyMap()) { "generated-agent-id" }

        assertEquals("ws://localhost:8080/agent/v2", config.serverUrl)
        assertEquals("", config.token)
        assertEquals("generated-agent-id", config.agentId)
        assertTrue(config.logOutbound)
        assertEquals(15, config.heartbeatSeconds)
        assertEquals(5, config.reconnectMinSeconds)
        assertEquals(60, config.reconnectMaxSeconds)
        assertEquals(500, config.queueCapacity)
    }

    @Test
    fun `default agent id is a UUID when no generator is supplied`() {
        val config = AgentConfig.parse(emptyMap())

        assertTrue(config.agentId.isNotBlank())
        assertEquals(36, config.agentId.length)
    }

    @Test
    fun `generator returning blank still falls back to UUID`() {
        val config = AgentConfig.parse(emptyMap()) { "   " }

        assertTrue(config.agentId.isNotBlank())
        assertEquals(36, config.agentId.length)
    }

    @Test
    fun `valid values are parsed and trimmed`() {
        val values = mapOf(
            "server-url" to "  wss://engine.example.com:8443/agent/v2  ",
            "token" to "  secret-token  ",
            "agent-id" to "  node-01  ",
            "log-outbound" to false,
            "heartbeat-seconds" to 30,
            "reconnect-min-seconds" to 3,
            "reconnect-max-seconds" to 20,
            "queue-capacity" to 100
        )

        val config = AgentConfig.parse(values) { "should-not-be-used" }

        assertEquals("wss://engine.example.com:8443/agent/v2", config.serverUrl)
        assertEquals("secret-token", config.token)
        assertEquals("node-01", config.agentId)
        assertFalse(config.logOutbound)
        assertEquals(30, config.heartbeatSeconds)
        assertEquals(3, config.reconnectMinSeconds)
        assertEquals(20, config.reconnectMaxSeconds)
        assertEquals(100, config.queueCapacity)
    }

    @Test
    fun `string and numeric representations are accepted`() {
        val values = mapOf(
            "log-outbound" to "false",
            "heartbeat-seconds" to "25",
            "reconnect-min-seconds" to 2L,
            "reconnect-max-seconds" to 40.0,
            "queue-capacity" to "300"
        )

        val config = AgentConfig.parse(values) { "id" }

        assertFalse(config.logOutbound)
        assertEquals(25, config.heartbeatSeconds)
        assertEquals(2, config.reconnectMinSeconds)
        assertEquals(40, config.reconnectMaxSeconds)
        assertEquals(300, config.queueCapacity)
    }

    @Test
    fun `invalid values fall back to defaults`() {
        val values = mapOf(
            "server-url" to "http://wrong-scheme.example.com",
            "token" to null,
            "agent-id" to "   ",
            "log-outbound" to "maybe",
            "heartbeat-seconds" to 0,
            "reconnect-min-seconds" to -5,
            "reconnect-max-seconds" to "abc",
            "queue-capacity" to 0
        )

        val config = AgentConfig.parse(values) { "generated" }

        assertEquals(AgentConfig.DEFAULT_SERVER_URL, config.serverUrl)
        assertEquals("", config.token)
        assertEquals("generated", config.agentId)
        assertEquals(AgentConfig.DEFAULT_LOG_OUTBOUND, config.logOutbound)
        assertEquals(AgentConfig.DEFAULT_HEARTBEAT_SECONDS, config.heartbeatSeconds)
        assertEquals(AgentConfig.DEFAULT_RECONNECT_MIN_SECONDS, config.reconnectMinSeconds)
        assertEquals(AgentConfig.DEFAULT_RECONNECT_MAX_SECONDS, config.reconnectMaxSeconds)
        assertEquals(AgentConfig.DEFAULT_QUEUE_CAPACITY, config.queueCapacity)
    }

    @Test
    fun `malformed server urls fall back to default`() {
        val badUrls = listOf(
            "",
            "   ",
            "not a url",
            "ws://",
            "https://engine.example.com/agent/v2",
            "ftp://engine.example.com"
        )
        for (raw in badUrls) {
            val config = AgentConfig.parse(mapOf("server-url" to raw)) { "id" }
            assertEquals(AgentConfig.DEFAULT_SERVER_URL, config.serverUrl, "raw=$raw")
            assertEquals(15, config.heartbeatSeconds)
        }
    }

    @Test
    fun `negative and zero numbers fall back to defaults`() {
        val values = mapOf(
            "heartbeat-seconds" to -1,
            "reconnect-min-seconds" to 0,
            "reconnect-max-seconds" to -60,
            "queue-capacity" to -100
        )

        val config = AgentConfig.parse(values) { "id" }

        assertEquals(15, config.heartbeatSeconds)
        assertEquals(5, config.reconnectMinSeconds)
        assertEquals(60, config.reconnectMaxSeconds)
        assertEquals(500, config.queueCapacity)
    }

    @Test
    fun `reconnect max below min is raised to min`() {
        val config = AgentConfig.parse(
            mapOf(
                "reconnect-min-seconds" to 10,
                "reconnect-max-seconds" to 3
            )
        ) { "id" }

        assertEquals(10, config.reconnectMinSeconds)
        assertEquals(10, config.reconnectMaxSeconds)
    }

    @Test
    fun `parseByGetter reads keys like Bukkit FileConfiguration`() {
        val map: Map<String, Any?> = mapOf(
            "server-url" to "ws://10.0.0.2:8080/agent/v2",
            "token" to "abc",
            "heartbeat-seconds" to 10
        )

        val config = AgentConfig.parseByGetter({ key -> map[key] }) { "via-getter" }

        assertEquals("ws://10.0.0.2:8080/agent/v2", config.serverUrl)
        assertEquals("abc", config.token)
        assertEquals("via-getter", config.agentId)
        assertEquals(10, config.heartbeatSeconds)
        assertEquals(5, config.reconnectMinSeconds)
    }

    @Test
    fun `normalized fixes directly constructed invalid values but keeps blank agent id`() {
        val raw = AgentConfig(
            serverUrl = "invalid-url",
            token = "  tok  ",
            agentId = "   ",
            logOutbound = true,
            heartbeatSeconds = -1,
            reconnectMinSeconds = 0,
            reconnectMaxSeconds = -9,
            queueCapacity = 0
        )

        val normalized = raw.normalized()

        assertEquals(AgentConfig.DEFAULT_SERVER_URL, normalized.serverUrl)
        assertEquals("tok", normalized.token)
        assertEquals("", normalized.agentId)
        assertEquals(15, normalized.heartbeatSeconds)
        assertEquals(5, normalized.reconnectMinSeconds)
        assertEquals(60, normalized.reconnectMaxSeconds)
        assertEquals(500, normalized.queueCapacity)
    }

    @Test
    fun `boolean strings true on yes are accepted`() {
        for (raw in listOf(true, "true", "TRUE", "yes", "on", 1)) {
            val config = AgentConfig.parse(mapOf("log-outbound" to raw)) { "id" }
            assertTrue(config.logOutbound, "raw=$raw")
        }
        for (raw in listOf(false, "false", "no", "off", 0)) {
            val config = AgentConfig.parse(mapOf("log-outbound" to raw)) { "id" }
            assertFalse(config.logOutbound, "raw=$raw")
        }
    }
}
