package com.aluer.env

import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EngineConfig
import com.aluer.protocol.env.EnvConfig
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.HookBinding
import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.McpTransport
import com.aluer.protocol.env.MinecraftConfig
import com.aluer.protocol.env.RconConfig
import com.aluer.protocol.env.WorkspaceConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * EnvironmentLoadService 编排流程单元测试：Profile 校验 -> 环境变量解析 -> 工作区上下文 ->
 * Minecraft 快照 -> 六项就绪检查清单。
 */
class EnvironmentLoadServiceTest {

    private val service = EnvironmentLoadService()

    /** 创建一个最小但真实的 Minecraft 服务端目录（含服务端 JAR、Agent JAR、插件目录、世界与日志）。 */
    private fun createServer(tempDir: Path): Path {
        val serverDir = Files.createDirectories(tempDir.resolve("minecraft"))
        Files.writeString(serverDir.resolve("paper-1.21.1.jar"), "paper")
        Files.createDirectories(serverDir.resolve("plugins")).resolve("serverguard-agent.jar").let {
            Files.writeString(it, "agent")
        }
        val world = Files.createDirectories(serverDir.resolve("world"))
        Files.writeString(world.resolve("level.dat"), "level")
        Files.createDirectories(serverDir.resolve("logs")).resolve("latest.log").let {
            Files.writeString(it, "[INFO]: Ready\n")
        }
        Files.writeString(serverDir.resolve("server.properties"), "server-port=25565\nenable-rcon=true\nrcon.port=25575\nrcon.password=rcon-plain\n")
        return serverDir
    }

    /** 构造一个完整且应判定为就绪的 Profile。 */
    private fun readyProfile(workspace: Path, serverDir: Path): EnvironmentProfile {
        Files.writeString(workspace.resolve("CLAUDE.md"), "# rules\n", StandardCharsets.UTF_8)
        Files.writeString(workspace.resolve(".env"), "DOTENV_VALUE=from-dotenv\nALUER_ENGINE_TOKEN=engine-token-plain\n")

        return EnvironmentProfile(
            id = "ready-env",
            name = "就绪环境",
            engine = EngineConfig(
                baseUrl = "http://127.0.0.1:8080",
                authMode = EngineAuthMode.BEARER,
                tokenRef = "ALUER_ENGINE_TOKEN"
            ),
            workspaces = WorkspaceConfig(
                cwd = workspace.toString(),
                additionalDirectories = listOf(workspace.resolve("extra").also { Files.createDirectories(it) }.toString()),
                ruleFiles = listOf("CLAUDE.md", "AGENTS.md")
            ),
            env = EnvConfig(
                dotenvFiles = listOf(".env"),
                vars = mapOf("INLINE_VALUE" to "from-inline", "RCON_PASSWORD" to "rcon-plain"),
                secretRefs = listOf("RCON_PASSWORD")
            ),
            mcpServers = listOf(
                McpServerConfig(name = "fs", transport = McpTransport.STDIO, command = "node", enabled = true),
                McpServerConfig(name = "disabled", transport = McpTransport.HTTP, url = "http://localhost:1", enabled = false)
            ),
            acpAgents = listOf(
                AcpAgentConfig(
                    id = "claude",
                    name = "Claude",
                    adapterPreset = AcpAdapterPreset.CLAUDE_CODE,
                    command = "",
                    autoStart = true
                )
            ),
            minecraft = MinecraftConfig(
                serverDir = serverDir.toString(),
                rcon = RconConfig(passwordRef = "RCON_PASSWORD")
            ),
            hooks = listOf(
                HookBinding(id = "h1", hookPoint = "SESSION_START", agentId = "claude", enabled = true)
            )
        )
    }

    @Test
    fun `full load produces ready result with six checks and redacted environment`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        val profile = readyProfile(workspace, serverDir)

        val result = service.load(
            profile,
            processEnvironment = mapOf("PROCESS_ONLY" to "proc", "ALUER_ENGINE_TOKEN" to "process-token")
        )

        assertTrue(result.ready, "错误：${result.errors}；检查：${result.readiness.checks}")
        assertEquals(
            listOf("engine", "minecraft-server", "agent", "acp-agent", "workspace", "hook"),
            result.readiness.checks.map { it.id }
        )
        result.readiness.checks.forEach { check ->
            assertEquals(CheckStatus.READY, check.status, "检查项 ${check.id} 应就绪：${check.reason}")
            assertTrue(check.reason.isNotBlank())
        }
        assertTrue(result.readiness.ready)

        // 环境变量优先级与脱敏
        assertEquals("from-dotenv", result.environment.variables["DOTENV_VALUE"])
        assertEquals("from-inline", result.environment.variables["INLINE_VALUE"])
        assertEquals("proc", result.environment.variables["PROCESS_ONLY"])
        // dotenv 文件覆盖进程环境
        assertEquals("engine-token-plain", result.environment.variables["ALUER_ENGINE_TOKEN"])
        assertEquals("rcon-plain", result.environment.variables["RCON_PASSWORD"])
        assertEquals(SecretRedactor.DEFAULT_MASK, result.redactedEnvironment["ALUER_ENGINE_TOKEN"])
        assertEquals(SecretRedactor.DEFAULT_MASK, result.redactedEnvironment["RCON_PASSWORD"])
        assertEquals("from-inline", result.redactedEnvironment["INLINE_VALUE"])
        assertEquals("engine-token-plain", result.injectionEnvironment()["ALUER_ENGINE_TOKEN"])

        // 工作区会话上下文
        val session = result.sessionContext
        assertNotNull(session)
        assertEquals(workspace.toAbsolutePath().normalize().toString(), session!!.cwd)
        assertEquals(1, session.additionalDirectories.size)
        assertEquals(listOf("CLAUDE.md", "AGENTS.md"), session.ruleFiles.map { it.name })
        assertTrue(session.ruleFiles.first { it.name == "CLAUDE.md" }.exists)
        assertFalse(session.ruleFiles.first { it.name == "AGENTS.md" }.exists)
        assertEquals(listOf("fs"), session.mcpServers.map { it.name })

        // Minecraft 快照
        assertTrue(result.minecraft.serverDirExists)
        assertEquals("paper-1.21.1.jar", result.minecraft.selectedServerJar?.name)
        assertTrue(result.minecraft.agentJar.exists)
        assertEquals(25565, result.minecraft.port)

        // toString 不泄露明文
        val text = result.toString()
        assertFalse(text.contains("engine-token-plain"))
        assertFalse(text.contains("rcon-plain"))
    }

    @Test
    fun `missing agent jar makes agent check error`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        Files.delete(serverDir.resolve("plugins/serverguard-agent.jar"))
        val profile = readyProfile(workspace, serverDir)

        val result = service.load(profile, processEnvironment = emptyMap())

        assertFalse(result.ready)
        val agentCheck = result.readiness.check(ReadinessCheckIds.AGENT)
        assertNotNull(agentCheck)
        assertEquals(CheckStatus.ERROR, agentCheck!!.status)
        assertTrue(agentCheck.reason.contains("serverguard-agent.jar"))
        // 其他项仍可独立判断
        assertEquals(CheckStatus.READY, result.readiness.check(ReadinessCheckIds.MINECRAFT_SERVER)?.status)
        assertEquals(CheckStatus.READY, result.readiness.check(ReadinessCheckIds.WORKSPACE)?.status)
        assertTrue(result.errors.any { it.contains("Agent") })
    }

    @Test
    fun `missing server dir makes minecraft check error while environment still loads`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        val profile = readyProfile(workspace, serverDir).let { p ->
            p.copy(minecraft = p.minecraft.copy(serverDir = tempDir.resolve("does-not-exist").toString()))
        }

        val result = service.load(profile, processEnvironment = emptyMap())

        assertFalse(result.ready)
        val mcCheck = result.readiness.check(ReadinessCheckIds.MINECRAFT_SERVER)
        assertEquals(CheckStatus.ERROR, mcCheck?.status)
        assertTrue(mcCheck!!.reason.contains("does-not-exist"))
        // 环境变量与工作区仍正常解析
        assertEquals("from-inline", result.environment.variables["INLINE_VALUE"])
        assertEquals(CheckStatus.READY, result.readiness.check(ReadinessCheckIds.WORKSPACE)?.status)
        assertNotNull(result.sessionContext)
    }

    @Test
    fun `server dir without any server jar makes minecraft check error`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = Files.createDirectories(tempDir.resolve("empty-server"))
        Files.createDirectories(serverDir.resolve("plugins"))
        val profile = readyProfile(workspace, serverDir).let { p ->
            p.copy(minecraft = p.minecraft.copy(serverDir = serverDir.toString()))
        }

        val result = service.load(profile, processEnvironment = emptyMap())

        val mcCheck = result.readiness.check(ReadinessCheckIds.MINECRAFT_SERVER)
        assertEquals(CheckStatus.ERROR, mcCheck?.status)
        assertTrue(mcCheck!!.reason.contains("未找到服务端 JAR"))
    }

    @Test
    fun `invalid profile fields produce validation errors and error checks`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        val base = readyProfile(workspace, serverDir)
        val profile = base.copy(
            id = "bad id!",
            engine = EngineConfig(
                baseUrl = "ftp://bad-scheme",
                authMode = EngineAuthMode.BEARER,
                tokenRef = "Bearer sk-live-plaintext"
            ),
            mcpServers = listOf(
                McpServerConfig(name = "broken-stdio", transport = McpTransport.STDIO, command = ""),
                McpServerConfig(name = "dup", transport = McpTransport.SSE, url = "http://localhost:1/sse"),
                McpServerConfig(name = "dup", transport = McpTransport.HTTP, url = "")
            ),
            acpAgents = listOf(
                AcpAgentConfig(id = "custom", adapterPreset = AcpAdapterPreset.CUSTOM, command = "")
            ),
            hooks = listOf(
                HookBinding(id = "h1", hookPoint = "SESSION_START", agentId = "missing-agent")
            )
        )

        val result = service.load(profile, processEnvironment = emptyMap())

        assertFalse(result.ready)
        assertFalse(result.validation.isValid)
        assertTrue(result.validation.errors.any { it.contains("Profile id 不合法") })
        assertTrue(result.validation.errors.any { it.contains("engine.baseUrl") })
        assertTrue(result.validation.errors.any { it.contains("engine.tokenRef") })
        assertTrue(result.validation.errors.any { it.contains("STDIO") })
        assertTrue(result.validation.errors.any { it.contains("名称重复") })
        assertTrue(result.validation.errors.any { it.contains("必须配置 url") })
        assertTrue(result.validation.errors.any { it.contains("缺少 command") })
        assertTrue(result.validation.errors.any { it.contains("不存在的 ACP Agent") })

        assertEquals(CheckStatus.ERROR, result.readiness.check(ReadinessCheckIds.ENGINE)?.status)
        assertEquals(CheckStatus.ERROR, result.readiness.check(ReadinessCheckIds.ACP_AGENT)?.status)
        assertEquals(CheckStatus.ERROR, result.readiness.check(ReadinessCheckIds.HOOK)?.status)
    }

    @Test
    fun `no acp agents and no hooks produce warnings not errors`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        val profile = readyProfile(workspace, serverDir).copy(
            acpAgents = emptyList(),
            hooks = emptyList()
        )

        val result = service.load(profile, processEnvironment = emptyMap())

        assertTrue(result.ready, "WARNING 不应阻止就绪：${result.errors}")
        assertEquals(CheckStatus.WARNING, result.readiness.check(ReadinessCheckIds.ACP_AGENT)?.status)
        assertEquals(CheckStatus.WARNING, result.readiness.check(ReadinessCheckIds.HOOK)?.status)
        assertTrue(result.warnings.any { it.contains("ACP Agent") })
        assertTrue(result.warnings.any { it.contains("Hook") })
    }

    @Test
    fun `invalid workspace makes workspace check error and session context null`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        val profile = readyProfile(workspace, serverDir).copy(
            workspaces = WorkspaceConfig(cwd = tempDir.resolve("missing-workspace").toString())
        )

        val result = service.load(profile, processEnvironment = emptyMap())

        assertFalse(result.ready)
        assertEquals(CheckStatus.ERROR, result.readiness.check(ReadinessCheckIds.WORKSPACE)?.status)
        assertNull(result.sessionContext)
        assertTrue(result.workspace.warnings.any { it.contains("跳过规则文件收集") })
    }

    @Test
    fun `missing dotenv file is warning and resolution continues`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        val serverDir = createServer(tempDir)
        val profile = readyProfile(workspace, serverDir).let { p ->
            p.copy(env = p.env.copy(dotenvFiles = listOf(".env.missing", ".env")))
        }

        val result = service.load(profile, processEnvironment = emptyMap())

        assertTrue(result.ready)
        assertTrue(result.warnings.any { it.contains(".env.missing") })
        assertEquals("from-dotenv", result.environment.variables["DOTENV_VALUE"])
    }
}
