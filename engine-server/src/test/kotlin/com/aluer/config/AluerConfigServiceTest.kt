package com.aluer.config

import com.aluer.server.logs.LogLevelService
import com.aluer.server.logs.LogSecretRedactor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.mock.env.MockEnvironment
import java.nio.file.Files
import java.nio.file.Path

class AluerConfigServiceTest {
    private fun createService(temp: Path, config: ServerGuardConfig = ServerGuardConfig()): AluerConfigService {
        val props = AluerProperties()
        val env = MockEnvironment()
        val logLevel = LogLevelService(false, temp.resolve("logging.json")).also { it.init() }
        return AluerConfigService(
            config = config,
            properties = props,
            environment = env,
            logLevelService = logLevel,
            logSecretRedactor = LogSecretRedactor,
            dataDir = temp.resolve("data"),
            configFile = temp.resolve("data/config/aluer.yml"),
        )
    }

    @Test
    fun `snapshot enumerates all serverguard groups and masks secrets`(@TempDir temp: Path) {
        val config = ServerGuardConfig()
        config.dashboard.apiToken = "super-secret-token"
        config.minecraft.agentToken = "agent-token-value"
        config.monitor.cpuThreshold = 77.0
        val service = createService(temp, config)
        val snapshot = service.snapshot()
        val keys = snapshot.groups.map { it.key }
        assertTrue(keys.containsAll(listOf("engine", "minecraft", "monitor", "alert", "ai", "security", "dashboard", "selfhost", "webhook", "report")))
        val fields = snapshot.groups.flatMap { it.fields }.associateBy { it.path }
        assertNotNull(fields["serverguard.monitor.cpuThreshold"])
        assertEquals(77.0, fields.getValue("serverguard.monitor.cpuThreshold").value?.toString()?.toDouble())
        val apiToken = fields.getValue("serverguard.dashboard.apiToken")
        assertTrue(apiToken.secret)
        assertTrue(apiToken.configured)
        assertEquals(null, apiToken.value)
        val agentToken = fields.getValue("serverguard.minecraft.agentToken")
        assertTrue(agentToken.secret)
        assertEquals(null, agentToken.value)
        assertTrue(fields.containsKey("serverguard.logging.verbose"))
        assertTrue(fields.containsKey("server.port"))
    }

    @Test
    fun `update applies live changes persists yaml and keeps secrets when blank`(@TempDir temp: Path) {
        val config = ServerGuardConfig()
        config.dashboard.apiToken = "old-token-value"
        config.minecraft.rcon.password = "old-rcon-password"
        val service = createService(temp, config)
        val body = buildJsonObject {
            put("changes", buildJsonObject {
                put("serverguard.monitor.cpuThreshold", 91)
                put("serverguard.logging.verbose", true)
                put("serverguard.minecraft.rcon.password", "")
                put("serverguard.dashboard.apiToken", "new-api-token")
                put("server.port", 18080)
            })
        }
        val result = service.update(body)
        assertEquals(91.0, config.monitor.cpuThreshold)
        assertEquals("old-rcon-password", config.minecraft.rcon.password)
        assertEquals("old-token-value", config.dashboard.apiToken)
        assertTrue(result.applied.contains("serverguard.monitor.cpuThreshold"))
        assertTrue(result.applied.contains("serverguard.logging.verbose"))
        assertTrue(result.restartRequired.contains("server.port"))
        assertTrue(result.restartRequired.contains("serverguard.dashboard.apiToken"))
        val file = temp.resolve("data/config/aluer.yml")
        assertTrue(Files.isRegularFile(file))
        val content = Files.readString(file)
        assertTrue(content.contains("cpu-threshold"))
        assertTrue(content.contains("new-api-token"))
        assertTrue(content.contains("verbose"))
        assertFalse(content.contains("old-token-value"))
        assertEquals(
            setOf(
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
            ),
            Files.getPosixFilePermissions(file),
        )
    }

    @Test
    fun `update rejects unknown fields invalid types and invalid ports`(@TempDir temp: Path) {
        val service = createService(temp)
        val unknown = runCatching {
            service.update(Json.parseToJsonElement("""{"changes":{"serverguard.unknown.field":1}}"""))
        }.exceptionOrNull()
        assertTrue(unknown is ConfigValidationException)

        val badBool = runCatching {
            service.update(buildJsonObject { put("changes", buildJsonObject { put("serverguard.afk.enabled", "maybe") }) })
        }.exceptionOrNull()
        assertTrue(badBool is ConfigValidationException)

        val badPort = runCatching {
            service.update(buildJsonObject { put("changes", buildJsonObject { put("server.port", 70000) }) })
        }.exceptionOrNull()
        assertTrue(badPort is ConfigValidationException)

        val wrongType = runCatching {
            service.update(Json.parseToJsonElement("""{"changes":{"serverguard.monitor.cpuThreshold":"abc"}}"""))
        }.exceptionOrNull()
        assertTrue(wrongType is ConfigValidationException)
    }

    @Test
    fun `nested config tree request is accepted`(@TempDir temp: Path) {
        val config = ServerGuardConfig()
        val service = createService(temp, config)
        val body = Json.parseToJsonElement(
            """{"serverguard":{"monitor":{"tpsThreshold":18},"minecraft":{"workingDir":"/srv/mc"}}}""",
        )
        service.update(body)
        assertEquals(18, config.monitor.tpsThreshold)
        assertEquals("/srv/mc", config.minecraft.workingDir)
    }
}
