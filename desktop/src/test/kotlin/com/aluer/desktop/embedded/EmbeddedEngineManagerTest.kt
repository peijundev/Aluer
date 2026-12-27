package com.aluer.desktop.embedded

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * 内嵌引擎管理器测试：端口探测、JAR 定位、子进程启动/健康检查/超时回收/提前退出回收、
 * 默认命令形态与默认健康检查。用简单 sh 子进程模拟 serverguard.jar，避免依赖真实引擎构建产物。
 */
class EmbeddedEngineManagerTest {
    private suspend fun awaitUntil(timeoutMs: Long = 4_000, condition: suspend () -> Boolean): Boolean {
        return withTimeout(timeoutMs + 500) {
            while (!condition()) delay(20)
            true
        }
    }

    private fun falseAlive(pid: Long): Boolean = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)

    @Test
    fun `findFreePort 返回可绑定的本地端口`() {
        val port = EmbeddedEngineManager.findFreePort()
        assertTrue(port in 1..65535)
        assertTrue(EmbeddedEngineManager.isPortAvailable(port))
    }

    @Test
    fun `chooseAvailablePort 优先使用空闲首选端口`() {
        val preferred = EmbeddedEngineManager.findFreePort()
        assertEquals(preferred, EmbeddedEngineManager.chooseAvailablePort(preferred))
    }

    @Test
    fun `chooseAvailablePort 在首选端口被占用时自动回退到空闲端口`() {
        ServerSocket().use { occupied ->
            occupied.reuseAddress = false
            occupied.bind(InetSocketAddress("127.0.0.1", 0))
            val taken = occupied.localPort
            assertFalse(EmbeddedEngineManager.isPortAvailable(taken))
            val chosen = EmbeddedEngineManager.chooseAvailablePort(taken)
            assertNotEquals(taken, chosen)
            assertTrue(chosen in 1..65535)
            assertTrue(EmbeddedEngineManager.isPortAvailable(chosen))
        }
        assertEquals(true, EmbeddedEngineManager.chooseAvailablePort(0) in 1..65535)
    }

    @Test
    fun `locateJar 按工作目录与显式路径查找 serverguard jar`(@TempDir tempDir: Path) {
        Files.writeString(tempDir.resolve("serverguard.jar"), "fake")
        val manager = EmbeddedEngineManager(baseDirProvider = { tempDir })
        val found = manager.locateJar(EmbeddedEngineConfig(workingDir = tempDir.toString()))
        assertEquals(tempDir.resolve("serverguard.jar").toAbsolutePath(), found)

        val sub = Files.createDirectory(tempDir.resolve("nested"))
        Files.writeString(sub.resolve("serverguard.jar"), "fake2")
        val explicitRelative = manager.locateJar(
            EmbeddedEngineConfig(jarPath = "nested/serverguard.jar", workingDir = tempDir.toString()),
        )
        assertEquals(sub.resolve("serverguard.jar").toAbsolutePath(), explicitRelative)

        val explicitDir = manager.locateJar(
            EmbeddedEngineConfig(jarPath = sub.toString(), workingDir = tempDir.toString()),
        )
        assertEquals(sub.resolve("serverguard.jar").toAbsolutePath(), explicitDir)

        val missing = assertThrows<IllegalArgumentException> {
            manager.locateJar(EmbeddedEngineConfig(jarPath = "missing.jar", workingDir = tempDir.toString()))
        }
        assertTrue(missing.message!!.contains("找不到 serverguard.jar"))
    }

    @Test
    fun `locateJar 未指定路径且不存在候选时给出已查找列表`(@TempDir tempDir: Path) {
        val manager = EmbeddedEngineManager(baseDirProvider = { tempDir })
        val error = assertThrows<IllegalArgumentException> {
            manager.locateJar(EmbeddedEngineConfig(workingDir = tempDir.toString()))
        }
        assertTrue(error.message!!.contains("serverguard.jar"))
        assertTrue(error.message!!.contains(tempDir.toString()))
    }

    @Test
    fun `默认命令为 java -jar 并带端口与回环地址参数`() {
        val command = EmbeddedEngineManager.defaultCommand(
            EmbeddedEngineConfig(workingDir = "/srv/minecraft"),
            Path.of("/opt/aluer/serverguard.jar"),
            18080,
        )
        assertTrue(command[0].endsWith("java") || command[0] == "java")
        assertEquals("-jar", command[1])
        assertEquals("/opt/aluer/serverguard.jar", command[2])
        assertTrue(command.contains("--server.port=18080"))
        assertTrue(command.contains("--server.address=127.0.0.1"))
        assertTrue(command.contains("--serverguard.minecraft.working-dir=/srv/minecraft"))

        val withoutWorkDir = EmbeddedEngineManager.defaultCommand(
            EmbeddedEngineConfig(),
            Path.of("/opt/aluer/serverguard.jar"),
            0,
        )
        assertFalse(withoutWorkDir.any { it.startsWith("--serverguard.minecraft.working-dir") })
        assertTrue(withoutWorkDir.contains("--server.port=0"))
    }

    @Test
    fun `内嵌引擎启动健康检查通过后 Running，停止时回收进程并释放端口`(@TempDir tempDir: Path) = runBlocking {
        Files.writeString(tempDir.resolve("serverguard.jar"), "fake")
        val healthCalls = CopyOnWriteArrayList<Pair<String, String>>()
        val token = "top-secret-token"
        val manager = EmbeddedEngineManager(
            commandBuilder = { _, _, _ ->
                // echo 故意输出令牌，用于验证日志脱敏；while/trap 保证收到 SIGTERM 后快速退出。
                listOf("sh", "-c", "echo $token; trap 'exit 0' TERM INT; while true; do sleep 0.2; done")
            },
            healthChecker = { baseUrl, receivedToken ->
                healthCalls.add(baseUrl to receivedToken)
                true
            },
            healthTimeoutMillis = 4_000,
            healthPollIntervalMillis = 20,
            baseDirProvider = { tempDir },
        )
        val config = EmbeddedEngineConfig(
            jarPath = "",
            workingDir = tempDir.toString(),
            preferredPort = 0,
            token = token,
        )
        val state = manager.start(config)
        try {
            assertTrue(state is EmbeddedState.Running, "预期 Running，实际 $state")
            val running = state as EmbeddedState.Running
            assertEquals("http://127.0.0.1:${running.port}", running.baseUrl)
            assertTrue(running.pid > 0)
            assertTrue(running.port in 1..65535)
            assertEquals(listOf(running.baseUrl to token), healthCalls)
            assertTrue(manager.currentPid() == running.pid)

            awaitUntil { manager.logs.value.any { it.contains("***") } }
            assertTrue(manager.logs.value.none { it.contains(token) }, "日志必须脱敏令牌")
            assertFalse(manager.logs.value.any { it.contains("java -jar") && it.contains(token) })

            // 重复 start 应复用已有进程而不重复拉起。
            val again = manager.start(config)
            assertEquals(running, again)
            assertEquals(1, healthCalls.size)

            manager.stop()
            assertEquals(EmbeddedState.Stopped, manager.state.value)
            awaitUntil { !falseAlive(running.pid) }
            awaitUntil { EmbeddedEngineManager.isPortAvailable(running.port) }
        } finally {
            manager.shutdownBlocking()
        }
    }

    @Test
    fun `健康检查超时时回收子进程并返回 Failed`(@TempDir tempDir: Path) = runBlocking {
        Files.writeString(tempDir.resolve("serverguard.jar"), "fake")
        val pidFile = tempDir.resolve("child.pid")
        val manager = EmbeddedEngineManager(
            commandBuilder = { _, _, _ ->
                listOf("sh", "-c", "echo $$ > \"$pidFile\"; trap 'exit 0' TERM INT; while true; do sleep 0.2; done")
            },
            healthChecker = { _, _ -> false },
            healthTimeoutMillis = 180,
            healthPollIntervalMillis = 20,
            baseDirProvider = { tempDir },
        )
        val result = manager.start(
            EmbeddedEngineConfig(workingDir = tempDir.toString(), preferredPort = 0, token = "x"),
        )
        try {
            assertTrue(result is EmbeddedState.Failed, "预期 Failed，实际 $result")
            assertTrue((result as EmbeddedState.Failed).message.contains("超时"))
            assertTrue(manager.state.value is EmbeddedState.Failed)
            val pid = Files.readString(pidFile).trim().toLong()
            awaitUntil { !falseAlive(pid) }
        } finally {
            manager.shutdownBlocking()
        }
    }

    @Test
    fun `子进程提前退出时返回 Exited 并携带退出码`(@TempDir tempDir: Path) = runBlocking {
        Files.writeString(tempDir.resolve("serverguard.jar"), "fake")
        val manager = EmbeddedEngineManager(
            commandBuilder = { _, _, _ -> listOf("sh", "-c", "exit 7") },
            healthChecker = { _, _ -> true },
            healthTimeoutMillis = 2_000,
            healthPollIntervalMillis = 20,
            baseDirProvider = { tempDir },
        )
        val result = manager.start(EmbeddedEngineConfig(workingDir = tempDir.toString(), preferredPort = 0))
        try {
            // 进程可能在健康检查前退出（直接返回 Exited），也可能先返回 Running 由日志泵观测到 Exited。
            assertTrue(result is EmbeddedState.Exited || result is EmbeddedState.Running, "实际 $result")
            awaitUntil { manager.state.value is EmbeddedState.Exited }
            val exited = manager.state.value as EmbeddedState.Exited
            assertEquals(7, exited.exitCode)
            assertTrue(exited.message.contains("退出码 7"))
        } finally {
            manager.shutdownBlocking()
        }
    }

    @Test
    fun `JAR 缺失时启动失败且不抛异常`(@TempDir tempDir: Path) = runBlocking {
        val manager = EmbeddedEngineManager(baseDirProvider = { tempDir })
        val result = manager.start(
            EmbeddedEngineConfig(jarPath = "not-there.jar", workingDir = tempDir.toString(), preferredPort = 0),
        )
        assertTrue(result is EmbeddedState.Failed)
        assertTrue((result as EmbeddedState.Failed).message.contains("找不到 serverguard.jar"))
        assertTrue(manager.state.value is EmbeddedState.Failed)
    }

    @Test
    fun `工作目录不存在时启动失败`(@TempDir tempDir: Path) = runBlocking {
        Files.writeString(tempDir.resolve("serverguard.jar"), "fake")
        val manager = EmbeddedEngineManager(baseDirProvider = { tempDir })
        val result = manager.start(
            EmbeddedEngineConfig(workingDir = tempDir.resolve("no-such-dir").toString(), preferredPort = 0),
        )
        assertTrue(result is EmbeddedState.Failed)
        assertTrue((result as EmbeddedState.Failed).message.contains("工作目录不存在"))
    }

    @Test
    fun `shutdownBlocking 同步回收运行中的子进程`(@TempDir tempDir: Path) = runBlocking {
        Files.writeString(tempDir.resolve("serverguard.jar"), "fake")
        val manager = EmbeddedEngineManager(
            commandBuilder = { _, _, _ -> listOf("sh", "-c", "trap 'exit 0' TERM INT; while true; do sleep 0.2; done") },
            healthChecker = { _, _ -> true },
            healthTimeoutMillis = 3_000,
            healthPollIntervalMillis = 20,
            baseDirProvider = { tempDir },
        )
        val state = manager.start(EmbeddedEngineConfig(workingDir = tempDir.toString(), preferredPort = 0))
        assertTrue(state is EmbeddedState.Running)
        val pid = (state as EmbeddedState.Running).pid
        manager.shutdownBlocking()
        assertEquals(EmbeddedState.Stopped, manager.state.value)
        awaitUntil { !falseAlive(pid) }
    }

    @Test
    fun `默认健康检查访问 health 端点并携带令牌`() = runBlocking {
        val authHeader = AtomicReference<String?>()
        val status = AtomicReference(200)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/health") { exchange ->
            authHeader.set(exchange.requestHeaders.getFirst("Authorization"))
            val body = if (status.get() == 200) {
                """{"status":"HEALTHY","version":"1.0.0","components":{}}"""
            } else {
                """{"status":"DOWN"}"""
            }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status.get(), bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            assertTrue(EmbeddedEngineManager.defaultHealthCheck(baseUrl, "health-token"))
            assertEquals("Bearer health-token", authHeader.get())
            status.set(503)
            assertFalse(EmbeddedEngineManager.defaultHealthCheck(baseUrl, "health-token"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `默认健康检查对不可达地址返回 false`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        assertFalse(EmbeddedEngineManager.defaultHealthCheck("http://127.0.0.1:$port", ""))
    }
}
