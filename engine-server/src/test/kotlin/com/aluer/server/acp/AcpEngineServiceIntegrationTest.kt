package com.aluer.server.acp

import com.aluer.config.ServerGuardConfig
import com.aluer.env.SecretRedactor
import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.AcpPermissionMode
import com.aluer.protocol.env.EnvConfig
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.WorkspaceConfig
import com.aluer.server.AgentRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * AcpEngineService 真实子进程集成测试。
 *
 * <p>通过 MockAcpAdapterMain 启动真实子进程，完整验证 Profile 加载、ACP 进程启动、
 * initialize 握手、session/new、session/prompt 流式消息收集与 stopAgent 清理。</p>
 */
class AcpEngineServiceIntegrationTest {

    @Test
    fun `start agent and run prompt through real mock acp process`(@TempDir tempDir: Path) {
        val oldHome = System.getProperty("user.home")
        val oldDataDir = System.getProperty("aluer.data.dir")
        val workspace = tempDir.resolve("workspace").also { Files.createDirectories(it) }
        val fakeHome = tempDir.resolve("home").also { Files.createDirectories(it) }
        System.setProperty("user.home", fakeHome.toString())
        System.setProperty("aluer.data.dir", tempDir.resolve("data").toString())
        val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val classpath = System.getProperty("java.class.path")

        val registry = AgentRegistry()
        val service = AcpEngineService(ServerGuardConfig(), registry)
        try {
            val profile = EnvironmentProfile(
                id = "integration-profile",
                name = "Integration Profile",
                workspaces = WorkspaceConfig(cwd = workspace.toString()),
                acpAgents = listOf(
                    AcpAgentConfig(
                        id = "mock-agent",
                        name = "Mock Agent",
                        adapterPreset = AcpAdapterPreset.CUSTOM,
                        command = javaBin,
                        args = listOf("-cp", classpath, "com.aluer.server.acp.MockAcpAdapterMain"),
                        permissionMode = AcpPermissionMode.READ_ONLY
                    )
                )
            )
            service.saveProfile(profile)
            assertTrue(service.listProfiles().any { it.id == "integration-profile" })

            val status = service.startAgent("integration-profile", "mock-agent")
            assertEquals(true, status["running"])
            assertEquals(1, service.runningAgentCount())
            assertEquals("ONLINE", registry.getAgent("mock-agent")!!["status"])

            val outcome = service.runPrompt("mock-agent", "hello engine", timeoutSeconds = 15)
            assertEquals("mock-agent", outcome.agentId)
            assertEquals("mock-session-1", outcome.sessionId)
            assertEquals("end_turn", outcome.stopReason)
            assertTrue(outcome.text.contains("mock-reply:hello engine"), "unexpected text: ${outcome.text}")

            // 第二次调用复用同一会话
            val second = service.runPrompt("mock-agent", "second", timeoutSeconds = 15)
            assertEquals("mock-session-1", second.sessionId)
            assertTrue(second.text.contains("mock-reply:second"))

            // READ_ONLY 模式不声明 terminal 能力，Agent 发起的 terminal/create 回调必须被拒绝
            val terminalAttempt = service.runPrompt("mock-agent", "call-terminal", timeoutSeconds = 15)
            assertTrue(
                terminalAttempt.text.contains("terminal-result:"),
                "unexpected text: ${terminalAttempt.text}"
            )
            assertTrue(
                terminalAttempt.text.contains("未启用 terminal"),
                "terminal 回调应被拒绝，实际: ${terminalAttempt.text}"
            )

            assertTrue(service.stopAgent("mock-agent"))
            assertEquals(0, service.runningAgentCount())
            assertFalse(registry.getAgent("mock-agent")!!["status"] == "ONLINE")
            assertNotNull(registry.getAgentEvents("mock-agent", 10))
        } finally {
            service.shutdown()
            System.setProperty("user.home", oldHome)
            if (oldDataDir == null) System.clearProperty("aluer.data.dir") else System.setProperty("aluer.data.dir", oldDataDir)
        }
    }

    @Test
    fun `saveProfile merges redacted placeholders with stored secrets`(@TempDir tempDir: Path) {
        val oldDataDir = System.getProperty("aluer.data.dir")
        System.setProperty("aluer.data.dir", tempDir.resolve("data").toString())
        val service = AcpEngineService(ServerGuardConfig(), AgentRegistry())
        try {
            val original = EnvironmentProfile(
                id = "redact-merge",
                name = "原始名称",
                env = EnvConfig(
                    vars = mapOf("API_TOKEN" to "real-secret", "NORMAL" to "n1"),
                    secretRefs = listOf("API_TOKEN")
                )
            )
            service.saveProfile(original)

            // 管理端读取脱敏结果，修改普通字段后原样回存
            val redacted = SecretRedactor().redactProfile(original)
            assertEquals(SecretRedactor.DEFAULT_MASK, redacted.env.vars["API_TOKEN"])
            service.saveProfile(redacted.copy(name = "新名称"))

            val reloaded = service.loadProfile("redact-merge")!!
            assertEquals("real-secret", reloaded.env.vars["API_TOKEN"])
            assertEquals("n1", reloaded.env.vars["NORMAL"])
            assertEquals("新名称", reloaded.name)

            // 空字符串仍表示显式清空
            service.saveProfile(reloaded.copy(env = reloaded.env.copy(vars = mapOf("API_TOKEN" to ""))))
            assertEquals("", service.loadProfile("redact-merge")!!.env.vars["API_TOKEN"])
        } finally {
            service.shutdown()
            if (oldDataDir == null) System.clearProperty("aluer.data.dir") else System.setProperty("aluer.data.dir", oldDataDir)
        }
    }
}
