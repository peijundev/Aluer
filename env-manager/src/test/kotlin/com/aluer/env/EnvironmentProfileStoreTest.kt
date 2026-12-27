package com.aluer.env

import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EngineConfig
import com.aluer.protocol.env.EnvConfig
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.McpTransport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * EnvironmentProfileStore 单元测试：用户级/项目级保存读取、id 安全校验、列表、脱敏导出。
 */
class EnvironmentProfileStoreTest {

    private fun profile(id: String, secret: String = "super-secret-token"): EnvironmentProfile =
        EnvironmentProfile(
            id = id,
            name = "存储测试",
            engine = EngineConfig(
                baseUrl = "http://127.0.0.1:8080",
                authMode = EngineAuthMode.BEARER,
                tokenRef = "ALUER_ENGINE_TOKEN"
            ),
            env = EnvConfig(
                vars = mapOf(
                    "ALUER_ENGINE_TOKEN" to secret,
                    "RCON_PASSWORD" to "rcon-secret-value",
                    "APP_MODE" to "production"
                ),
                secretRefs = listOf("RCON_PASSWORD")
            ),
            mcpServers = listOf(
                McpServerConfig(
                    name = "fs",
                    transport = McpTransport.STDIO,
                    command = "node",
                    env = mapOf("MCP_API_KEY" to "mcp-secret-value", "SAFE" to "ok")
                )
            ),
            acpAgents = listOf(
                AcpAgentConfig(
                    id = "agent",
                    name = "Agent",
                    adapterPreset = AcpAdapterPreset.CUSTOM,
                    command = "/bin/agent",
                    envVars = mapOf("AGENT_TOKEN" to "agent-secret-value")
                )
            )
        )

    @Test
    fun `save and load user profile under home aluer envs`(@TempDir home: Path) {
        val store = EnvironmentProfileStore(homeDir = home)
        val profile = profile("dev-local")

        store.saveUserProfile(profile)

        val expectedPath = home.resolve(".aluer/envs/dev-local.yaml")
        assertEquals(expectedPath, store.userProfilePath("dev-local"))
        assertTrue(Files.isRegularFile(expectedPath))
        assertEquals(profile, store.loadUserProfile("dev-local"))
        assertEquals(listOf("dev-local"), store.listUserProfileIds())
        assertNull(store.loadUserProfile("missing-profile"))
    }

    @Test
    fun `save and load project profile under aluer env yaml`(@TempDir home: Path, @TempDir project: Path) {
        val store = EnvironmentProfileStore(homeDir = home)
        val profile = profile("project-profile")

        store.saveProjectProfile(profile, project)

        val expectedPath = project.resolve(".aluer/env.yaml")
        assertEquals(expectedPath, store.projectProfilePath(project))
        assertTrue(Files.isRegularFile(expectedPath))
        assertEquals(profile, store.loadProjectProfile(project))
        // 项目级 profile 不在用户目录中出现
        assertNull(store.loadUserProfile("project-profile"))
    }

    @Test
    fun `load prefers user profile then matching project profile`(@TempDir home: Path, @TempDir project: Path) {
        val store = EnvironmentProfileStore(homeDir = home)
        val projectProfile = profile("shared-id").copy(name = "项目版本")
        store.saveProjectProfile(projectProfile, project)

        // 用户目录不存在时回退项目 profile（id 匹配）
        assertEquals(projectProfile, store.load("shared-id", project))
        // id 不匹配时不应误返回项目 profile
        assertNull(store.load("other-id", project))

        // 用户目录存在时优先返回用户 profile
        val userProfile = profile("shared-id").copy(name = "用户版本")
        store.saveUserProfile(userProfile)
        assertEquals(userProfile, store.load("shared-id", project))
    }

    @Test
    fun `invalid profile ids are rejected to prevent path traversal`(@TempDir home: Path) {
        val store = EnvironmentProfileStore(homeDir = home)

        listOf("../evil", "a/b", "/abs", "", "  ", "..", ".hidden", "a\\b").forEach { badId ->
            assertThrows(IllegalArgumentException::class.java, { store.userProfilePath(badId) }, "应拒绝 id：$badId")
            assertThrows(IllegalArgumentException::class.java, { store.loadUserProfile(badId) }, "应拒绝 id：$badId")
        }
        // 校验失败的 save 不应写出任何文件
        assertThrows(IllegalArgumentException::class.java) {
            store.saveUserProfile(profile("../evil"))
        }
        assertFalse(Files.exists(home.resolve("evil.yaml")))
    }

    @Test
    fun `exportRedacted masks secrets and preserves references`(@TempDir home: Path) {
        val store = EnvironmentProfileStore(homeDir = home)
        val profile = profile("export-test", secret = "tok-export-123")

        val yaml = store.exportRedacted(profile, secretValues = listOf("tok-export-123"))

        listOf("tok-export-123", "rcon-secret-value", "mcp-secret-value", "agent-secret-value").forEach { secret ->
            assertFalse(yaml.contains(secret), "脱敏导出的 YAML 不应包含明文：$secret")
        }
        assertTrue(yaml.contains(SecretRedactor.DEFAULT_MASK))
        assertTrue(yaml.contains("ALUER_ENGINE_TOKEN"))
        assertTrue(yaml.contains("RCON_PASSWORD"))
        assertTrue(yaml.contains("APP_MODE"))
        assertTrue(yaml.contains("production"))

        val decoded = EnvironmentProfileYaml.decode(yaml)
        assertEquals(SecretRedactor.DEFAULT_MASK, decoded.env.vars["ALUER_ENGINE_TOKEN"])
        assertEquals(SecretRedactor.DEFAULT_MASK, decoded.env.vars["RCON_PASSWORD"])
        assertEquals("production", decoded.env.vars["APP_MODE"])
        assertEquals("ALUER_ENGINE_TOKEN", decoded.engine.tokenRef)
        assertEquals(SecretRedactor.DEFAULT_MASK, decoded.mcpServers.first().env["MCP_API_KEY"])
        assertEquals(SecretRedactor.DEFAULT_MASK, decoded.acpAgents.first().envVars["AGENT_TOKEN"])
    }

    @Test
    fun `exportRedactedToFile writes redacted yaml without plaintext`(@TempDir home: Path, @TempDir out: Path) {
        val store = EnvironmentProfileStore(homeDir = home)
        val profile = profile("export-file", secret = "tok-file-secret")
        val target = out.resolve("nested/redacted.yaml")

        store.exportRedactedToFile(profile, target, secretValues = listOf("tok-file-secret"))

        assertTrue(Files.isRegularFile(target))
        val text = Files.readString(target)
        assertFalse(text.contains("tok-file-secret"))
        assertFalse(text.contains("rcon-secret-value"))
        val reloaded = EnvironmentProfileYaml.decodeFile(target)
        assertEquals(profile.id, reloaded.id)
        assertEquals(SecretRedactor.DEFAULT_MASK, reloaded.env.vars["ALUER_ENGINE_TOKEN"])
    }

    @Test
    fun `corrupted profile file surfaces explicit error`(@TempDir home: Path) {
        val store = EnvironmentProfileStore(homeDir = home)
        val file = store.userProfilePath("broken")
        Files.createDirectories(file.parent)
        Files.writeString(file, "- not\n- a\n- map\n")

        val error = assertThrows(IllegalStateException::class.java) {
            store.loadUserProfile("broken")
        }
        assertNotNull(error.message)
        assertTrue(error.message!!.contains("broken.yaml"))
    }
}
