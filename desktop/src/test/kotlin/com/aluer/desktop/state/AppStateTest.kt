package com.aluer.desktop.state

import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.data.StreamState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * AppState 行为测试：验证 SSE 存活时暂停概览轮询、SSE 断开后补偿刷新，以及状态流向 UI 正确写入。
 */
class AppStateTest {
    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private lateinit var baseUrl: String
    private val pollCount = AtomicInteger(0)
    private val sseConnections = AtomicInteger(0)
    private val sseHold = CountDownLatch(1)

    @BeforeEach
    fun setUp() {
        pollCount.set(0)
        sseConnections.set(0)
        executor = Executors.newCachedThreadPool()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/api/console/overview") { exchange ->
            pollCount.incrementAndGet()
            respond(exchange, 200, overviewJson(1_700_000_000_000L, "Polled Console"))
        }
        server.createContext("/api/health") { exchange ->
            respond(exchange, 200, """{"status":"HEALTHY","timestamp":1,"uptimeSeconds":10,"version":"1.0.0","components":{}}""")
        }
        server.createContext("/api/console/stream/overview") { exchange ->
            val n = sseConnections.incrementAndGet()
            try {
                exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                exchange.sendResponseHeaders(200, 0)
                val payload = "event: overview\ndata: ${overviewJson(1_700_000_000_000L + n, "SSE Console")}\n\n"
                exchange.responseBody.write(payload.toByteArray(StandardCharsets.UTF_8))
                exchange.responseBody.flush()
                sseHold.await(5, TimeUnit.SECONDS)
            } catch (_: Exception) {
            } finally {
                exchange.close()
            }
        }
    }

    @AfterEach
    fun tearDown() {
        sseHold.countDown()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun overviewJson(timestamp: Long, title: String): String =
        """{"title":"$title","subtitle":"test","timestamp":$timestamp,"refreshIntervalSeconds":1,"server":{"serviceName":"minecraft","processRunning":true,"rconConnected":true,"metrics":{"tps":19.5,"cpuUsage":20.0,"memoryUsage":42.0,"onlinePlayers":3,"connections":5,"tickTime":10.0}},"defense":{"shield":{"enabled":true,"currentMode":"FORTIFY","recommendedMode":"FORTIFY","riskScore":10}},"audit":{"events":[]}}"""

    private fun respond(exchange: com.sun.net.httpserver.HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `SSE 存活时暂停概览轮询，断开后立即补偿刷新`(@TempDir tempDir: Path) = runBlocking {
        val store = SettingsStore(tempDir.resolve("settings.json"))
        val settings = DesktopSettings(
            engineUrl = baseUrl,
            autoRefresh = true,
            refreshIntervalSeconds = 1,
            darkTheme = true,
        )
        val app = AppState(settings, store)
        try {
            withTimeout(10_000) {
                while (app.overview.value.data?.title != "SSE Console") delay(20)
            }
            assertTrue(app.streamState.value is StreamState.Connected)
            assertEquals("SSE Console", app.overview.value.data?.title)
            assertEquals(1_700_000_000_001L, app.overview.value.data?.timestamp)
            assertEquals(19.5, app.overview.value.data?.server?.metrics?.tps)
            assertEquals(42.0, app.overview.value.data?.server?.metrics?.memoryUsage)
            assertTrue(app.memoryHistory.value.contains(42.0))

            // 等首屏健康检查完成（它在首屏 overview 拉取之后执行），确保初始轮询已计入。
            withTimeout(3_000) {
                while (app.health.value.data == null) delay(20)
            }
            assertEquals("HEALTHY", app.health.value.data?.status)
            delay(100)
            val pollsWhileStreamAlive = pollCount.get()
            delay(1_300)
            assertEquals(
                pollsWhileStreamAlive,
                pollCount.get(),
                "SSE 存活期间不应继续轮询 /api/console/overview",
            )

            // 放开第一条 SSE 连接模拟服务端断线；客户端应进入重连并触发补偿刷新。
            sseHold.countDown()
            withTimeout(5_000) {
                while (pollCount.get() <= pollsWhileStreamAlive) delay(20)
            }
            assertTrue(pollCount.get() > pollsWhileStreamAlive)
            // 重连经过 1 秒退避后应再次建立 SSE 连接。
            withTimeout(4_000) {
                while (sseConnections.get() < 2) delay(20)
            }
            assertTrue(sseConnections.get() >= 2)
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `主题与刷新设置变更即时持久化`(@TempDir tempDir: Path) = runBlocking {
        val store = SettingsStore(tempDir.resolve("settings.json"))
        val app = AppState(
            DesktopSettings(engineUrl = baseUrl, autoRefresh = true, refreshIntervalSeconds = 5),
            store,
        )
        try {
            assertTrue(app.settings.value.darkTheme)
            app.toggleTheme()
            assertFalse(app.settings.value.darkTheme)
            assertFalse(store.load().darkTheme)

            app.setAutoRefresh(false)
            assertFalse(app.settings.value.autoRefresh)
            assertFalse(store.load().autoRefresh)

            app.setRefreshInterval(12)
            assertEquals(12, app.settings.value.refreshIntervalSeconds)
            assertEquals(12, store.load().refreshIntervalSeconds)

            // 非法间隔应被拒绝并保持上一次有效值。
            app.setRefreshInterval(0)
            assertEquals(12, app.settings.value.refreshIntervalSeconds)
            app.setRefreshInterval(301)
            assertEquals(12, app.settings.value.refreshIntervalSeconds)
        } finally {
            app.shutdown()
            sseHold.countDown()
        }
    }
}
