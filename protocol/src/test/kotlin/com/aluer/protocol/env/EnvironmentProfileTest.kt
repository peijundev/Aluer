package com.aluer.protocol.env

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Environment Profile 模型、JSON 编解码与 Map/YAML 桥接映射的单元测试。
 *
 * 覆盖：默认值、完整字段 JSON 往返、未知字段兼容、枚举序列化、Map 非字符串键转换、
 * 空值字段回退默认值，以及非法 JSON/YAML 根节点的错误行为。
 */
class EnvironmentProfileTest {

    /** 构造一份填满所有字段的 Profile，作为往返与映射测试的基准样本。 */
    private fun fullProfile(): EnvironmentProfile = EnvironmentProfile(
        id = "dev-local",
        name = "本地开发环境",
        description = "Paper 1.21.1 测试服 + Claude Code",
        version = "1.0",
        engine = EngineConfig(
            baseUrl = "https://engine.example.com:8443",
            authMode = EngineAuthMode.BEARER,
            tokenRef = "ALUER_ENGINE_TOKEN",
            timeoutSeconds = 45
        ),
        workspaces = WorkspaceConfig(
            cwd = "/srv/aluer/workspace",
            additionalDirectories = listOf("/srv/aluer/shared", "/opt/minecraft"),
            ruleFiles = listOf("CLAUDE.md", "AGENTS.md", "docs/rules.md"),
            readOnlyPaths = listOf("/var/log/aluer")
        ),
        env = EnvConfig(
            dotenvFiles = listOf(".env", ".env.local"),
            vars = mapOf("SERVER_MODE" to "paper", "TZ" to "Asia/Shanghai"),
            secretRefs = listOf("RCON_PASSWORD", "ALUER_ENGINE_TOKEN")
        ),
        mcpServers = listOf(
            McpServerConfig(
                name = "filesystem",
                transport = McpTransport.STDIO,
                command = "npx",
                args = listOf("-y", "@modelcontextprotocol/server-filesystem", "/srv/aluer/workspace"),
                env = mapOf("NODE_ENV" to "production", "FS_TOKEN" to "ref-only"),
                enabled = true
            ),
            McpServerConfig(
                name = "minecraft-events",
                transport = McpTransport.SSE,
                url = "http://127.0.0.1:9100/sse",
                enabled = false
            ),
            McpServerConfig(
                name = "metrics",
                transport = McpTransport.HTTP,
                url = "http://127.0.0.1:9200/mcp",
                enabled = true
            )
        ),
        acpAgents = listOf(
            AcpAgentConfig(
                id = "claude-reviewer",
                name = "Claude 审查 Agent",
                adapterPreset = AcpAdapterPreset.CLAUDE_CODE,
                command = "claude",
                args = listOf("--acp"),
                cwd = "/srv/aluer/workspace",
                envVars = mapOf("ANTHROPIC_API_KEY" to "runtime-only", "LANG" to "zh_CN.UTF-8"),
                autoStart = true,
                permissionMode = AcpPermissionMode.READ_ONLY
            ),
            AcpAgentConfig(
                id = "custom-fixer",
                name = "自定义修复 Agent",
                adapterPreset = AcpAdapterPreset.CUSTOM,
                command = "/opt/agents/fixer",
                args = listOf("--stdio"),
                autoStart = false,
                permissionMode = AcpPermissionMode.WORKSPACE_WRITE
            )
        ),
        minecraft = MinecraftConfig(
            serverDir = "/opt/minecraft",
            jarFile = "paper-1.21.1.jar",
            processName = "java",
            pluginsDir = "plugins",
            logPath = "logs/latest.log",
            worldDirs = listOf("world", "world_nether", "world_the_end"),
            port = 25565,
            rcon = RconConfig(host = "127.0.0.1", port = 25575, passwordRef = "RCON_PASSWORD")
        ),
        hooks = listOf(
            HookBinding(
                id = "hook-session-start",
                hookPoint = "SESSION_START",
                agentId = "claude-reviewer",
                enabled = true
            ),
            HookBinding(
                id = "hook-alert",
                hookPoint = "ON_ALERT",
                agentId = "custom-fixer",
                enabled = false
            )
        ),
        ui = UiConfig(theme = "light", density = "compact", refreshIntervalSeconds = 10)
    )

    @Test
    fun `default profile provides sensible defaults`() {
        val profile = EnvironmentProfile()

        assertEquals("", profile.id)
        assertEquals("1.0", profile.version)
        assertEquals("http://127.0.0.1:8080", profile.engine.baseUrl)
        assertEquals(EngineAuthMode.NONE, profile.engine.authMode)
        assertEquals("", profile.engine.tokenRef)
        assertEquals(30, profile.engine.timeoutSeconds)
        assertEquals(listOf("CLAUDE.md", "AGENTS.md"), profile.workspaces.ruleFiles)
        assertTrue(profile.workspaces.additionalDirectories.isEmpty())
        assertTrue(profile.env.dotenvFiles.isEmpty())
        assertTrue(profile.env.vars.isEmpty())
        assertTrue(profile.env.secretRefs.isEmpty())
        assertTrue(profile.mcpServers.isEmpty())
        assertTrue(profile.acpAgents.isEmpty())
        assertEquals(25565, profile.minecraft.port)
        assertEquals("plugins", profile.minecraft.pluginsDir)
        assertEquals("logs/latest.log", profile.minecraft.logPath)
        assertEquals(listOf("world", "world_nether", "world_the_end"), profile.minecraft.worldDirs)
        assertEquals(25575, profile.minecraft.rcon.port)
        assertEquals("127.0.0.1", profile.minecraft.rcon.host)
        assertEquals("", profile.minecraft.rcon.passwordRef)
        assertEquals("dark", profile.ui.theme)
        assertEquals("comfortable", profile.ui.density)
        assertEquals(5, profile.ui.refreshIntervalSeconds)
    }

    @Test
    fun `full profile round trips through json`() {
        val profile = fullProfile()

        val encoded = EnvironmentProfileJson.encode(profile)
        val decoded = EnvironmentProfileJson.decode(encoded)

        assertEquals(profile, decoded)
        // 确认枚举按常量名序列化，便于人工阅读 YAML/JSON。
        assertTrue(encoded.contains("\"authMode\":\"BEARER\""))
        assertTrue(encoded.contains("\"transport\":\"SSE\""))
        assertTrue(encoded.contains("\"adapterPreset\":\"CLAUDE_CODE\""))
        assertTrue(encoded.contains("\"permissionMode\":\"WORKSPACE_WRITE\""))
    }

    @Test
    fun `pretty json round trips and contains indentation`() {
        val profile = fullProfile()
        val pretty = EnvironmentProfileJson.encodePretty(profile)

        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("  \"id\": \"dev-local\""))
        assertEquals(profile, EnvironmentProfileJson.decode(pretty))
    }

    @Test
    fun `minimal json uses defaults and ignores unknown fields`() {
        val raw = """
            {
              "id": "minimal",
              "futureField": {"ignored": true},
              "engine": {"baseUrl": "http://localhost:9000", "unknownFlag": 1}
            }
        """.trimIndent()

        val decoded = EnvironmentProfileJson.decode(raw)

        assertEquals("minimal", decoded.id)
        assertEquals("http://localhost:9000", decoded.engine.baseUrl)
        assertEquals(EngineAuthMode.NONE, decoded.engine.authMode)
        assertEquals("1.0", decoded.version)
        assertEquals(25565, decoded.minecraft.port)
        assertEquals(5, decoded.ui.refreshIntervalSeconds)
        assertNull(decoded.engine.tokenRef.ifEmpty { null })
    }

    @Test
    fun `invalid json throws serialization exception`() {
        assertThrows(SerializationException::class.java) {
            EnvironmentProfileJson.decode("{not valid json")
        }
        assertThrows(IllegalArgumentException::class.java) {
            EnvironmentProfileJson.decodeFromJsonElement(JsonArray(emptyList()))
        }
    }

    @Test
    fun `map mapping converts non string keys to strings`() {
        // 模拟 SnakeYAML 解析 1: / true: 这类键时产出的非字符串 key。
        val rawMap = mapOf(
            1 to "one",
            true to "yes",
            "nested" to mapOf(2 to listOf("a", null, 3), null to "dropped"),
            "nullValue" to null
        )

        val element = EnvironmentProfileMapping.mapToJsonElement(rawMap) as JsonObject

        assertEquals(JsonPrimitive("one"), element["1"])
        assertEquals(JsonPrimitive("yes"), element["true"])
        assertNull(element["nullValue"])
        val nested = element["nested"] as JsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive(3))), nested["2"])
        assertNull(nested["null"])
    }

    @Test
    fun `profile round trips through generic map`() {
        val profile = fullProfile()
        val map = EnvironmentProfileMapping.encodeToMap(profile)

        assertTrue(map.containsKey("id"))
        assertTrue(map["minecraft"] is Map<*, *>)
        assertEquals(profile, EnvironmentProfileMapping.decodeFromMap(map))
    }

    @Test
    fun `decode from map tolerates yaml like null values and extra keys`() {
        val map = mapOf(
            "id" to "yaml-ish",
            "description" to null,
            "unknown" to "ignored",
            "ui" to mapOf("refreshIntervalSeconds" to 15L),
            "minecraft" to mapOf("port" to 25570)
        )

        val decoded = EnvironmentProfileMapping.decodeFromMap(map)

        assertEquals("yaml-ish", decoded.id)
        assertEquals("", decoded.description)
        assertEquals(15, decoded.ui.refreshIntervalSeconds)
        assertEquals(25570, decoded.minecraft.port)
        assertEquals("dark", decoded.ui.theme)
    }

    @Test
    fun `json element to value keeps string primitives as strings`() {
        val element = JsonObject(
            mapOf(
                "numericString" to JsonPrimitive("123"),
                "boolString" to JsonPrimitive("true"),
                "number" to JsonPrimitive(42),
                "flag" to JsonPrimitive(false),
                "list" to JsonArray(listOf(JsonPrimitive("1"), JsonPrimitive(2)))
            )
        )

        val map = EnvironmentProfileMapping.jsonElementToValue(element) as Map<*, *>

        assertEquals("123", map["numericString"])
        assertEquals("true", map["boolString"])
        assertEquals(42L, map["number"])
        assertEquals(false, map["flag"])
        assertEquals(listOf("1", 2L), map["list"])
    }

    @Test
    fun `acp agent effective command falls back by preset`() {
        val claude = AcpAgentConfig(id = "a", adapterPreset = AcpAdapterPreset.CLAUDE_CODE)
        val codex = AcpAgentConfig(id = "b", adapterPreset = AcpAdapterPreset.CODEX)
        val custom = AcpAgentConfig(id = "c", adapterPreset = AcpAdapterPreset.CUSTOM)
        val explicit = AcpAgentConfig(id = "d", adapterPreset = AcpAdapterPreset.CUSTOM, command = "/bin/agent")

        assertEquals("claude", claude.effectiveCommand())
        assertEquals("codex", codex.effectiveCommand())
        assertEquals("", custom.effectiveCommand())
        assertEquals("/bin/agent", explicit.effectiveCommand())
        assertFalse(explicit.effectiveCommand().isBlank())
        assertNotNull(EnvironmentProfileJson.encode(fullProfile()))
    }
}
