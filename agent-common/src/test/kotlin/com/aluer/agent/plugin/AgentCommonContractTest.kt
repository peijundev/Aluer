package com.aluer.agent.plugin

import com.aluer.agent.plugin.common.AgentCommandDispatcher
import com.aluer.agent.plugin.common.AgentEventPayloads
import com.aluer.agent.plugin.common.AgentJsonConfig
import com.aluer.agent.plugin.common.ChatDecision
import com.aluer.agent.plugin.common.ChatGuard
import com.aluer.agent.plugin.common.ServerCommandBackend
import com.aluer.agent.plugin.config.AgentConfig
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommands
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class AgentCommonContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `event payload builders keep protocol v2 field names`() {
        val block = AgentEventPayloads.blockChange("Steve", "STONE", 1, 2, 3, "world")
        assertEquals(setOf("playerName", "material", "x", "y", "z", "world"), block.keys)
        assertEquals("STONE", block["material"]?.let { (it as JsonPrimitive).content })

        val move = AgentEventPayloads.playerMove(
            "Steve", "uuid-1", 0.0, 64.0, 0.0, 1.0, 64.0, 0.0,
            1.0, 0.0, 0.0, 1.0, 90f, 0f,
            false, false, true, false, false, true, "SURVIVAL", false,
        )
        assertTrue(move.containsKey("horizontal"))
        assertTrue(move.containsKey("gameMode"))
        assertTrue(move.containsKey("inVehicle"))

        val combat = AgentEventPayloads.combatAttack(
            "Steve", "u1", "Alex", "PLAYER", "u2", 3.5, 45.0, 4.0, 12.0,
        )
        assertEquals(setOf("attackerName", "attackerUUID", "victimName", "victimType", "victimUUID", "distance", "angle", "damage", "estimatedCPS"), combat.keys)
        assertEquals(setOf("world", "chunkX", "chunkZ", "isNew"), AgentEventPayloads.chunkLoad("world", 0, 0, true).keys)
    }

    @Test
    fun `chat guard and combat thresholds match bukkit rules`() {
        val clock = longArrayOf(1_000L)
        val guard = ChatGuard { clock[0] }
        val player = UUID.randomUUID()
        assertEquals(ChatDecision.IP_ADVERTISEMENT, guard.inspect(player, "join 1.2.3.4:25565"))
        assertEquals(ChatDecision.PHISHING, guard.inspect(player, "visit https://example.com"))
        assertEquals(ChatDecision.ALLOW, guard.inspect(player, "hello"))
        clock[0] += 500
        assertEquals(ChatDecision.ALLOW, guard.inspect(player, "hello 2"))
        clock[0] += 500
        assertEquals(ChatDecision.ALLOW, guard.inspect(player, "hello 3"))
        clock[0] += 500
        assertEquals(ChatDecision.FLOOD, guard.inspect(player, "hello 4"))

        assertTrue(AgentEventPayloads.isReach(5.01))
        assertFalse(AgentEventPayloads.isReach(5.0))
        assertTrue(AgentEventPayloads.isAutoClicker(25.1))
        assertTrue(AgentEventPayloads.isNoFall(5.0, 0.5))
        assertTrue(AgentEventPayloads.isBlockedCommand("/say hi; rm -rf /"))
        assertTrue(AgentEventPayloads.isSignLineTooLong("x".repeat(129)))

        val tracker = AgentEventPayloads.AttackTracker { clock[0] }
        val id = UUID.randomUUID()
        assertEquals(0.0, tracker.record(id, 1_000L))
        assertEquals(20.0, tracker.record(id, 1_050L), 0.001)
    }

    private class FakeBackend : ServerCommandBackend {
        val calls = ArrayList<String>()
        override fun banPlayer(target: String, reason: String): Boolean { calls.add("ban:$target:$reason"); return true }
        override fun banIp(target: String, reason: String): Boolean { calls.add("banip:$target:$reason"); return true }
        override fun kickPlayer(target: String, reason: String): Boolean {
            calls.add("kick:$target:$reason"); return target != "Offline"
        }
        override fun clearDroppedItems(): Int { calls.add("clear"); return 3 }
        override fun setSpawnRate(rate: Int): Boolean { calls.add("spawn:$rate"); return true }
        override fun setWhitelist(enabled: Boolean): Boolean { calls.add("whitelist:$enabled"); return true }
        override fun isWhitelistEnabled(): Boolean = true
        override fun broadcast(message: String) { calls.add("broadcast:$message") }
        override fun saveAllWorlds(): Boolean { calls.add("save"); return true }
        override fun executeConsoleCommand(command: String): Boolean { calls.add("exec:$command"); return true }
    }

    @Test
    fun `command dispatcher matches bukkit semantics for all ten commands`() {
        val backend = FakeBackend()
        val dispatcher = AgentCommandDispatcher(backend)
        fun run(command: String, target: String = "", reason: String = "", params: JsonObject = JsonObject(emptyMap())) =
            dispatcher.handle(AgentCommandPayload(command = command, target = target, reason = reason, parameters = params))

        assertTrue(run(AgentCommands.BAN_IP, "1.2.3.4").success)
        assertTrue(run(AgentCommands.BAN_PLAYER, "Steve", "cheat").success)
        assertTrue(run(AgentCommands.KICK, "Alex", "bye").success)
        assertFalse(run(AgentCommands.KICK, "Offline").success)
        val clear = run(AgentCommands.CLEAR_LAG)
        assertTrue(clear.success)
        assertEquals("Removed 3 dropped items", clear.details)
        assertTrue(run(AgentCommands.SET_SPAWN_RATE, params = buildJsonObject { put("rate", JsonPrimitive(7)) }).success)
        assertTrue(run(AgentCommands.ENABLE_WHITELIST).success)
        assertTrue(run(AgentCommands.DISABLE_WHITELIST).success)
        assertTrue(run(AgentCommands.BROADCAST, "hello all").success)
        assertTrue(run(AgentCommands.SAVE_ALL).success)
        assertTrue(run(AgentCommands.EXECUTE, "list").success)
        assertFalse(run(AgentCommands.EXECUTE, "say a\nsay b").success)
        assertFalse(run("UNKNOWN").success)
        assertTrue(backend.calls.contains("banip:1.2.3.4:Banned by Aluer ServerUtility"))
        assertTrue(backend.calls.contains("kick:Alex:bye"))
        assertTrue(backend.calls.contains("clear"))
        assertTrue(backend.calls.contains("spawn:7"))
        assertTrue(backend.calls.contains("whitelist:true"))
        assertTrue(backend.calls.contains("whitelist:false"))
        assertTrue(backend.calls.contains("broadcast:hello all"))
        assertTrue(backend.calls.contains("save"))
        assertTrue(backend.calls.contains("exec:list"))
    }

    @Test
    fun `json config parses engine keys and creates missing agent id`(@TempDir tempDir: Path) {
        val path = tempDir.resolve("config/aluer-serverutility-agent.json")
        val config = AgentJsonConfig.loadOrCreate(path) { "generated-id" }
        assertEquals("generated-id", config.agentId)
        assertTrue(Files.isRegularFile(path))
        val written = Files.readString(path)
        assertTrue(written.contains("\"agent-id\": \"generated-id\""))
        assertTrue(written.contains("\"server-url\""))
        val perms = Files.getPosixFilePermissions(path)
        assertTrue(perms.none { it.name.startsWith("GROUP") || it.name.startsWith("OTHERS") })

        Files.writeString(
            path,
            """
            {
              "server-url": "ws://127.0.0.1:9090/agent/v2",
              "token": "secret-token",
              "agent-id": "existing-id",
              "log-outbound": false,
              "heartbeat-seconds": 30,
              "reconnect-min-seconds": 2,
              "reconnect-max-seconds": 20,
              "queue-capacity": 100,
              "platform": "FABRIC",
              "game-version": "1.21.1"
            }
            """.trimIndent(),
        )
        val parsed = AgentJsonConfig.read(path)
        assertEquals(AgentConfig(
            serverUrl = "ws://127.0.0.1:9090/agent/v2",
            token = "secret-token",
            agentId = "existing-id",
            logOutbound = false,
            heartbeatSeconds = 30,
            reconnectMinSeconds = 2,
            reconnectMaxSeconds = 20,
            queueCapacity = 100,
        ), parsed)

        // 保存 Agent 管理的键时必须保留 provisioner 写入的未知字段。
        AgentJsonConfig.write(path, parsed.copy(heartbeatSeconds = 45))
        val rewritten = Files.readString(path)
        assertTrue(rewritten.contains("\"platform\": \"FABRIC\""))
        assertTrue(rewritten.contains("\"game-version\": \"1.21.1\""))
        assertTrue(rewritten.contains("\"heartbeat-seconds\": 45"))
    }

    @Test
    fun `spawn rate state scales multiplier and reports unsupported class`() {
        assertEquals(5, com.aluer.agent.plugin.common.SpawnRateState.DEFAULT_RATE)
        assertEquals(1.0, com.aluer.agent.plugin.common.SpawnRateState.multiplier(5), 0.001)
        assertEquals(0.0, com.aluer.agent.plugin.common.SpawnRateState.multiplier(0), 0.001)
        assertEquals(2.0, com.aluer.agent.plugin.common.SpawnRateState.multiplier(10), 0.001)
        assertFalse(
            com.aluer.agent.plugin.common.SpawnRateState.setRate(
                5, "com.aluer.NotExistingSpawnGroup", "getCapacity", "capacity"
            )
        )
        assertEquals(5, com.aluer.agent.plugin.common.SpawnRateState.currentRate)
    }
}
