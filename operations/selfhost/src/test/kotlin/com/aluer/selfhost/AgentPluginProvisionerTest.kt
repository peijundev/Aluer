package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class AgentPluginProvisionerTest {

    private fun createAgentJar(target: Path) {
        Files.createDirectories(target.parent)
        val pluginYml = """
            name: AluerServerGuard
            version: 5.2.0
            main: com.aluer.agent.plugin.AluerPlugin
            api-version: '1.12'
        """.trimIndent()
        JarOutputStream(Files.newOutputStream(target)).use { jos ->
            jos.putNextEntry(JarEntry("plugin.yml"))
            jos.write(pluginYml.toByteArray(Charsets.UTF_8))
            jos.closeEntry()
        }
    }

    private fun provisioner(tempDir: Path): AgentPluginProvisioner {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source)
        val config = ServerGuardConfig()
        config.minecraft.setAgentJarPath(source.toString())
        return AgentPluginProvisioner(AgentDeployService(config))
    }

    @Test
    fun `provision deploys jar and writes config with defaults and restricted permissions`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        val token = "super-secret-agent-token-123456"
        val result = provisioner(tempDir).provision(
            serverDir = serverDir,
            agentId = "11111111-2222-3333-4444-555555555555",
            agentToken = token,
            serverUrl = "ws://127.0.0.1:9090/agent/v2",
        )

        assertTrue(Files.isRegularFile(serverDir.resolve("plugins/serverguard-agent.jar")))
        assertTrue(Files.isRegularFile(serverDir.resolve("plugins/AluerServerGuard/config.yml")))
        assertEquals(serverDir.resolve("plugins/AluerServerGuard/config.yml"), result.configPath)
        assertFalse(result.message.contains(token))

        val content = Files.readString(result.configPath)
        assertTrue(content.contains("server-url: \"ws://127.0.0.1:9090/agent/v2\""))
        assertTrue(content.contains("token: \"$token\""))
        assertTrue(content.contains("agent-id: \"11111111-2222-3333-4444-555555555555\""))
        assertTrue(content.contains("log-outbound: true"))
        assertTrue(content.contains("heartbeat-seconds: 15"))
        assertTrue(content.contains("reconnect-min-seconds: 5"))
        assertTrue(content.contains("reconnect-max-seconds: 60"))
        assertTrue(content.contains("queue-capacity: 500"))

        val permissions = Files.getPosixFilePermissions(result.configPath)
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            permissions,
        )
    }

    @Test
    fun `provision preserves unknown keys comments and existing tuning values`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        val configPath = serverDir.resolve("plugins/AluerServerGuard/config.yml")
        Files.createDirectories(configPath.parent)
        Files.writeString(
            configPath,
            """
            # custom comment
            server-url: ws://old-host:8080/agent/v2
            token: "old-token"
            agent-id: "old-id"
            heartbeat-seconds: 30
            custom-unknown-key: keep-me
            log-outbound: false
            """.trimIndent() + "\n",
        )

        provisioner(tempDir).provision(
            serverDir = serverDir,
            agentId = "new-agent-id",
            agentToken = "new-token-value",
            serverUrl = "ws://127.0.0.1:18080/agent/v2",
        )

        val content = Files.readString(configPath)
        assertTrue(content.contains("# custom comment"))
        assertTrue(content.contains("custom-unknown-key: keep-me"))
        assertTrue(content.contains("heartbeat-seconds: 30"))
        assertTrue(content.contains("log-outbound: false"))
        assertTrue(content.contains("server-url: \"ws://127.0.0.1:18080/agent/v2\""))
        assertTrue(content.contains("token: \"new-token-value\""))
        assertTrue(content.contains("agent-id: \"new-agent-id\""))
        assertTrue(content.contains("reconnect-min-seconds: 5"))
        assertTrue(content.contains("queue-capacity: 500"))
        assertFalse(content.contains("old-token"))
    }

    @Test
    fun `syncServerUrl only updates server-url and does not create missing config`(@TempDir tempDir: Path) {
        val provisioner = provisioner(tempDir)
        val serverDir = tempDir.resolve("server")
        assertFalse(provisioner.syncServerUrl(serverDir, "ws://127.0.0.1:9000/agent/v2"))
        assertFalse(Files.exists(serverDir.resolve("plugins/AluerServerGuard/config.yml")))

        provisioner.provision(serverDir, "agent-1", "token-1", "ws://127.0.0.1:8080/agent/v2")
        assertTrue(provisioner.syncServerUrl(serverDir, "ws://127.0.0.1:9000/agent/v2"))
        val content = Files.readString(serverDir.resolve("plugins/AluerServerGuard/config.yml"))
        assertTrue(content.contains("server-url: \"ws://127.0.0.1:9000/agent/v2\""))
        assertTrue(content.contains("token: \"token-1\""))
        assertTrue(content.contains("agent-id: \"agent-1\""))
    }
}
