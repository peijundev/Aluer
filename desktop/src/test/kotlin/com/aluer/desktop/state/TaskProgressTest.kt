package com.aluer.desktop.state

import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.SettingsStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 前台任务窗口状态、批量关闭服务器与关闭 Aluer 优雅退出测试。 */
class TaskProgressTest {
    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private lateinit var baseUrl: String
    private var instancesJson: String = """{"items":[],"defaultInstanceId":"","enabled":true,"javaRuntimes":[]}"""
    private val failingStops = mutableSetOf<String>()
    private val promptStarted = CountDownLatch(1)
    private val promptRelease = CountDownLatch(1)

    @BeforeEach
    fun setUp() {
        failingStops.clear()
        executor = Executors.newCachedThreadPool()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/api/server/instances") { exchange ->
            val path = exchange.requestURI.path
            if (exchange.requestMethod == "GET" && path == "/api/server/instances") {
                respond(exchange, 200, instancesJson)
            } else if (exchange.requestMethod == "POST" && path.endsWith("/stop")) {
                val id = path.removePrefix("/api/server/instances/").removeSuffix("/stop")
                if (id in failingStops) {
                    respond(exchange, 500, """{"status":"error","message":"模拟停止失败"}""")
                } else {
                    respond(exchange, 200, """{"status":"ok","message":"服务端已停止 $id"}""")
                }
            } else {
                respond(exchange, 404, """{"status":"error","message":"not found"}""")
            }
        }
        server.createContext("/api/logs/history") { exchange ->
            respond(exchange, 200, """{"items":[],"latestSeq":0,"oldestSeq":0,"dropped":0}""")
        }
        server.createContext("/api/logs/settings") { exchange ->
            respond(exchange, 200, """{"verbose":false}""")
        }
        server.createContext("/api/logs/stream") { exchange ->
            respond(exchange, 404, """{"status":"error","message":"not found"}""")
        }
        server.createContext("/api/acp/agents") { exchange ->
            val path = exchange.requestURI.path
            if (exchange.requestMethod == "POST" && path.endsWith("/prompt")) {
                promptStarted.countDown()
                promptRelease.await(5, TimeUnit.SECONDS)
                respond(exchange, 200, """{"status":"ok","stopReason":"end_turn","text":"done","output":""}""")
            } else {
                respond(exchange, 200, """{"items":[]}""")
            }
        }
    }

    @AfterEach
    fun tearDown() {
        promptRelease.countDown()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun instances(vararg items: Pair<String, String>): String {
        val body = items.joinToString(",") { (id, name) ->
            """{"id":"$id","name":"$name","serverRunning":true,"rconConnected":true}"""
        }
        val defaultId = items.firstOrNull()?.first.orEmpty()
        return """{"items":[$body],"defaultInstanceId":"$defaultId","enabled":true,"javaRuntimes":[]}"""
    }

    private fun app(tempDir: Path): AppState = AppState(
        initialSettings = DesktopSettings(engineUrl = baseUrl, autoRefresh = false, refreshIntervalSeconds = 5),
        settingsStore = SettingsStore(tempDir.resolve("desktop-settings.json")),
    )

    private suspend fun awaitFinished(app: AppState): TaskProgress {
        withTimeout(6_000) {
            while (true) {
                val task = app.taskProgress.value
                if (task != null && task.outcome != TaskOutcome.RUNNING) return@withTimeout
                delay(15)
            }
        }
        return requireNotNull(app.taskProgress.value)
    }

    @Test
    fun `stop all servers reports step progress and auto dismisses after success`(@TempDir tempDir: Path) = runBlocking {
        instancesJson = instances("alpha" to "主服", "beta" to "活动服")
        val app = app(tempDir)
        try {
            app.stopAllServers()
            val task = awaitFinished(app)
            assertEquals(TaskOutcome.SUCCEEDED, task.outcome)
            assertEquals("关闭所有服务器", task.title)
            assertEquals(2, task.totalSteps)
            assertEquals(2, task.completedSteps)
            assertEquals(1f, task.progress)
            assertTrue(task.logs.any { it.message.contains("主服") })
            assertTrue(task.logs.any { it.message.contains("活动服") })
            withTimeout(4_000) {
                while (app.taskProgress.value != null) delay(20)
            }
            assertNull(app.taskProgress.value)
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `stop all servers keeps failed task visible with error logs until dismissed`(@TempDir tempDir: Path) = runBlocking {
        instancesJson = instances("alpha" to "主服", "beta" to "活动服")
        failingStops += "beta"
        val app = app(tempDir)
        try {
            app.stopAllServers()
            val task = awaitFinished(app)
            assertEquals(TaskOutcome.FAILED, task.outcome)
            assertEquals(2, task.completedSteps)
            assertTrue(task.logs.any { it.level == "ERROR" && it.message.contains("活动服") })
            assertTrue(task.message.contains("1"))
            delay(1_900)
            assertNotNull(app.taskProgress.value, "失败任务不应自动消失")
            app.dismissTask()
            assertNull(app.taskProgress.value)
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `shutdown application stops servers and invokes exit callback once`(@TempDir tempDir: Path) = runBlocking {
        instancesJson = instances("alpha" to "主服")
        val app = app(tempDir)
        try {
            var exits = 0
            app.shutdownApplication { exits += 1 }
            withTimeout(6_000) {
                while (exits == 0) delay(20)
            }
            delay(300)
            assertEquals(1, exits)
            val task = app.taskProgress.value
            assertNotNull(task)
            assertTrue(task!!.logs.any { it.message.contains("服务端已停止 alpha") })
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `running foreground task exposes interrupt control and cleans busy state`(@TempDir tempDir: Path) = runBlocking {
        val app = app(tempDir)
        try {
            app.runAcpPrompt("agent-1", "hello", 30)
            withTimeout(4_000) {
                while (!promptStarted.await(10, TimeUnit.MILLISECONDS)) delay(10)
            }
            withTimeout(3_000) {
                while (app.taskProgress.value?.outcome != TaskOutcome.RUNNING) delay(10)
            }
            assertTrue("acp-prompt" in app.busyActions.value)
            app.interruptActiveTask()
            val task = requireNotNull(app.taskProgress.value)
            assertEquals(TaskOutcome.INTERRUPTED, task.outcome)
            assertEquals("任务已中断", task.message)
            assertTrue("acp-prompt" !in app.busyActions.value, "中断后应释放 busy 状态")
            app.dismissTask()
            assertNull(app.taskProgress.value)
        } finally {
            promptRelease.countDown()
            app.shutdown()
        }
    }
}
