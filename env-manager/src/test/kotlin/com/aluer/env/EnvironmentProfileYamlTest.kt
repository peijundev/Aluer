package com.aluer.env

import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.AcpPermissionMode
import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EngineConfig
import com.aluer.protocol.env.EnvConfig
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.HookBinding
import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.McpTransport
import com.aluer.protocol.env.MinecraftConfig
import com.aluer.protocol.env.RconConfig
import com.aluer.protocol.env.UiConfig
import com.aluer.protocol.env.WorkspaceConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * EnvironmentProfileYaml（SnakeYAML <-> Map <-> kotlinx.serialization）单元测试。
 */
class EnvironmentProfileYamlTest {

    private fun sampleProfile(): EnvironmentProfile = EnvironmentProfile(
        id = "yaml-test",
        name = "YAML 往返测试",
        description = "true",
        version = "2.0",
        engine = EngineConfig(
            baseUrl = "https://engine.example.com",
            authMode = EngineAuthMode.API_KEY,
            tokenRef = "ALUER_TOKEN",
            timeoutSeconds = 15
        ),
        workspaces = WorkspaceConfig(
            cwd = "/srv/workspace",
            additionalDirectories = listOf("/opt/minecraft"),
            ruleFiles = listOf("CLAUDE.md", "AGENTS.md"),
            readOnlyPaths = listOf("/var/log")
        ),
        env = EnvConfig(
            dotenvFiles = listOf(".env"),
            vars = mapOf("TZ" to "Asia/Shanghai", "FLOAT_AS_TEXT" to "1.50", "BOOL_AS_TEXT" to "false"),
            secretRefs = listOf("RCON_PASSWORD")
        ),
        mcpServers = listOf(
            McpServerConfig(
                name = "fs",
                transport = McpTransport.STDIO,
                command = "node",
                args = listOf("server.js", "--root=/srv"),
                env = mapOf("NODE_ENV" to "production"),
                enabled = true
            ),
            McpServerConfig(
                name = "remote",
                transport = McpTransport.HTTP,
                url = "http://127.0.0.1:9000/mcp",
                enabled = false
            )
        ),
        acpAgents = listOf(
            AcpAgentConfig(
                id = "claude",
                name = "Claude",
                adapterPreset = AcpAdapterPreset.CLAUDE_CODE,
                command = "",
                args = listOf("--acp"),
                cwd = "/srv/workspace",
                envVars = mapOf("LANG" to "C.UTF-8"),
                autoStart = true,
                permissionMode = AcpPermissionMode.WORKSPACE_WRITE
            )
        ),
        minecraft = MinecraftConfig(
            serverDir = "/opt/minecraft",
            jarFile = "paper.jar",
            processName = "java",
            pluginsDir = "plugins",
            logPath = "logs/latest.log",
            worldDirs = listOf("world"),
            port = 25565,
            rcon = RconConfig(host = "127.0.0.1", port = 25575, passwordRef = "RCON_PASSWORD")
        ),
        hooks = listOf(
            HookBinding(id = "h1", hookPoint = "SESSION_START", agentId = "claude", enabled = true)
        ),
        ui = UiConfig(theme = "light", density = "compact", refreshIntervalSeconds = 8)
    )

    @Test
    fun `yaml round trip preserves all fields and tricky scalar strings`() {
        val profile = sampleProfile()

        val yaml = EnvironmentProfileYaml.encode(profile)
        val decoded = EnvironmentProfileYaml.decode(yaml)

        assertEquals(profile, decoded)
        // 形似布尔的字符串必须保持字符串语义
        assertEquals("true", decoded.description)
        assertEquals("1.50", decoded.env.vars["FLOAT_AS_TEXT"])
        assertEquals("false", decoded.env.vars["BOOL_AS_TEXT"])
        assertTrue(yaml.contains("id: yaml-test"))
        assertTrue(yaml.contains("authMode: API_KEY"))
        assertTrue(yaml.contains("adapterPreset: CLAUDE_CODE"))
        assertTrue(yaml.contains("transport: HTTP"))
    }

    @Test
    fun `yaml decode handles minimal document and null values with defaults`() {
        val yaml = """
            id: minimal-yaml
            description:
            engine:
              baseUrl: http://localhost:9000
            mcpServers:
              - name: mcp
                transport: SSE
                url: http://localhost:7000/sse
        """.trimIndent()

        val profile = EnvironmentProfileYaml.decode(yaml)

        assertEquals("minimal-yaml", profile.id)
        assertEquals("", profile.description)
        assertEquals("http://localhost:9000", profile.engine.baseUrl)
        assertEquals(EngineAuthMode.NONE, profile.engine.authMode)
        assertEquals(1, profile.mcpServers.size)
        assertEquals(McpTransport.SSE, profile.mcpServers.first().transport)
        assertEquals(25565, profile.minecraft.port)
    }

    @Test
    fun `yaml decode converts non string map keys to strings`() {
        val yaml = """
            id: numeric-key
            env:
              vars:
                1: one
                2: two
        """.trimIndent()

        val profile = EnvironmentProfileYaml.decode(yaml)

        assertEquals(mapOf("1" to "one", "2" to "two"), profile.env.vars)
    }

    @Test
    fun `blank or non mapping yaml content is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { EnvironmentProfileYaml.decode("") }
        assertThrows(IllegalArgumentException::class.java) { EnvironmentProfileYaml.decode("# only comment\n") }
        assertThrows(IllegalArgumentException::class.java) { EnvironmentProfileYaml.decode("- a\n- b\n") }
        assertThrows(IllegalArgumentException::class.java) {
            // 字段类型不匹配应给出明确错误
            EnvironmentProfileYaml.decode("id: x\nengine:\n  timeoutSeconds: not-a-number\n")
        }
    }
}
