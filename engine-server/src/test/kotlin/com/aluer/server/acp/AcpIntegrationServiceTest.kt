package com.aluer.server.acp

import com.aluer.config.ServerGuardConfig
import com.aluer.env.EnvironmentProfileStore
import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpPermissionMode
import com.aluer.server.AgentRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AcpIntegrationServiceTest {
    private class FakeAcpEngineService : AcpEngineService(ServerGuardConfig(), AgentRegistry()) {
        val savedProfiles = ArrayList<com.aluer.protocol.env.EnvironmentProfile>()
        val started = ArrayList<Pair<String, String>>()
        var failStart = false

        override fun loadProfile(profileId: String): com.aluer.protocol.env.EnvironmentProfile? =
            savedProfiles.lastOrNull { it.id == profileId }

        override fun saveProfile(profile: com.aluer.protocol.env.EnvironmentProfile): com.aluer.protocol.env.EnvironmentProfile {
            savedProfiles.add(profile)
            return profile
        }

        override fun stopAgent(agentId: String): Boolean = true

        override fun startAgent(profileId: String, agentId: String): Map<String, Any?> {
            if (failStart) throw IllegalStateException("adapter auth failed")
            started.add(profileId to agentId)
            return linkedMapOf("agentId" to agentId, "running" to true)
        }
    }

    private fun detector(
        claudeCli: Boolean = true,
        claudeAdapter: Boolean = false,
        codexCli: Boolean = true,
        codexAdapter: Boolean = false,
        npx: Boolean = true,
    ): SystemAgentDetector = SystemAgentDetector(
        executableFinder = { name ->
            when {
                name == "claude" && claudeCli -> Path.of("/usr/local/bin/claude")
                name == "codex" && codexCli -> Path.of("/usr/local/bin/codex")
                name == "claude-code-acp" && claudeAdapter -> Path.of("/usr/local/bin/claude-code-acp")
                name == "codex-acp" && codexAdapter -> Path.of("/usr/local/bin/codex-acp")
                name == "npx" && npx -> Path.of("/usr/local/bin/npx")
                else -> null
            }
        },
        versionRunner = { cmd ->
            when (cmd.first().substringAfterLast('/')) {
                "claude" -> "2.1.0 (Claude Code)"
                "codex" -> "codex-cli 0.174.0"
                "claude-code-acp" -> "0.16.2"
                "codex-acp" -> "0.16.0"
                else -> null
            }
        },
        homeDir = null,
    )

    @Test
    fun `detects claude and codex with npx fallback when adapters are missing`() {
        val detector = detector()
        val claude = detector.detect("CLAUDE_CODE")
        assertTrue(claude.ready)
        assertEquals("NPX", claude.launchMode)
        assertEquals(listOf("-y", "@zed-industries/claude-code-acp"), claude.args)
        assertTrue(claude.command.endsWith("/npx"))
        val codex = detector.detect("CODEX")
        assertTrue(codex.ready)
        assertEquals("NPX", codex.launchMode)
        assertEquals(listOf("-y", "@zed-industries/codex-acp"), codex.args)
    }

    @Test
    fun `detects direct adapter when installed and marks missing cli unavailable`() {
        val direct = detector(claudeAdapter = true).detect("CLAUDE_CODE")
        assertEquals("DIRECT", direct.launchMode)
        assertTrue(direct.command.endsWith("/claude-code-acp"))
        assertTrue(direct.args.isEmpty())
        assertTrue(direct.adapterInstalled)

        val noCli = detector(claudeCli = false, npx = true).detect("CLAUDE_CODE")
        assertTrue(!noCli.ready)
        assertEquals("UNAVAILABLE", noCli.launchMode)
        assertTrue(noCli.hint.contains("claude"))
    }

    @Test
    fun `quick connect creates profile configures agent with npm cache under data dir and starts it`(@TempDir temp: Path) {
        val engine = FakeAcpEngineService()
        val service = AcpIntegrationService(
            acpEngineService = engine,
            detector = detector(),
            dataDirProvider = { temp.resolve("data") },
        )
        val result = service.quickConnect(
            kind = "CLAUDE_CODE",
            permissionMode = "WORKSPACE_WRITE",
            workspaceDir = "/srv/workspace",
        )
        assertEquals("system-agents", result["profileId"])
        assertEquals("claude-code", result["agentId"])
        assertEquals("NPX", result["launchMode"])
        assertEquals(listOf("system-agents" to "claude-code"), engine.started)
        val profile = engine.savedProfiles.last()
        val agent = profile.acpAgents.first { it.id == "claude-code" }
        assertEquals(AcpAdapterPreset.CLAUDE_CODE, agent.adapterPreset)
        assertEquals(AcpPermissionMode.WORKSPACE_WRITE, agent.permissionMode)
        assertEquals("/srv/workspace", agent.cwd)
        assertEquals(temp.resolve("data").resolve("npm-cache").toAbsolutePath().normalize().toString(), agent.envVars["npm_config_cache"])
        assertEquals(listOf("-y", "@zed-industries/claude-code-acp"), agent.args)
        assertTrue(agent.autoStart)
        // 二次连接幂等：保留原 Agent 并更新，不重复堆积
        service.quickConnect(kind = "CLAUDE_CODE", workspaceDir = "/srv/workspace")
        val profile2 = engine.savedProfiles.last()
        assertEquals(1, profile2.acpAgents.count { it.id == "claude-code" })
    }

    @Test
    fun `quick connect rejects unavailable integration and invalid permission`(@TempDir temp: Path) {
        val engine = FakeAcpEngineService()
        val unavailable = AcpIntegrationService(engine, detector(claudeCli = false, npx = false), { temp })
        val error = assertThrows(IllegalArgumentException::class.java) {
            unavailable.quickConnect("CLAUDE_CODE")
        }
        assertTrue(error.message.orEmpty().contains("Claude Code"))
        assertTrue(engine.savedProfiles.isEmpty())

        val ready = AcpIntegrationService(engine, detector(), { temp })
        val badMode = assertThrows(IllegalArgumentException::class.java) {
            ready.quickConnect("CODEX", permissionMode = "NOPE")
        }
        assertTrue(badMode.message.orEmpty().contains("权限模式"))
    }

    @Test
    fun `quick connect propagates agent startup failure and stores hint`(@TempDir temp: Path) {
        val engine = FakeAcpEngineService().also { it.failStart = true }
        val service = AcpIntegrationService(engine, detector(), { temp })
        val error = assertThrows(IllegalStateException::class.java) {
            service.quickConnect("CODEX")
        }
        assertTrue(error.message.orEmpty().contains("auth failed"))
        assertEquals(1, engine.savedProfiles.size)
    }
}
