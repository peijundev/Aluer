package com.aluer.desktop.state

import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.OnboardingStore
import com.aluer.desktop.config.SettingsStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RemoteConnectTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val setupBody = AtomicReference("")
    private val instancesBody = AtomicReference("")
    private val sseHold = CountDownLatch(1)
    private val executor = Executors.newCachedThreadPool()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/api/health") { exchange ->
            if (!authorized(exchange)) return@createContext
            respond(exchange, 200, """{"status":"HEALTHY","timestamp":1,"uptimeSeconds":10,"version":"6.0.0","components":{}}""")
        }
        server.createContext("/api/console/overview") { exchange ->
            if (!authorized(exchange)) return@createContext
            respond(exchange, 200, overviewJson)
        }
        server.createContext("/api/console/stream/overview") { exchange ->
            if (!authorized(exchange)) return@createContext
            try {
                exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                exchange.sendResponseHeaders(200, 0)
                sseHold.await(5, TimeUnit.SECONDS)
            } catch (_: Exception) {
            } finally {
                exchange.close()
            }
        }
        server.createContext("/api/setup/status") { exchange ->
            if (!authorized(exchange)) return@createContext
            respond(exchange, 200, setupBody.get())
        }
        server.createContext("/api/server/instances") { exchange ->
            if (!authorized(exchange)) return@createContext
            respond(exchange, 200, instancesBody.get())
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @AfterEach
    fun tearDown() {
        sseHold.countDown()
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun `设置页保存远程地址时切换连接模式为 REMOTE`(@TempDir tempDir: Path) {
        val app = AppState(
            initialSettings = DesktopSettings(engineUrl = "http://127.0.0.1:1", launchMode = DesktopSettings.MODE_LOCAL),
            settingsStore = SettingsStore(tempDir.resolve("settings.json")),
            onboardingStore = OnboardingStore(tempDir.resolve("onboarding.json")),
        )
        try {
            val updated = app.settings.value.copy(engineUrl = "http://127.0.0.2:1")
            assertTrue(app.saveConnectionSettings(updated))
            assertEquals(DesktopSettings.MODE_REMOTE, app.settings.value.launchMode)
            assertTrue(DesktopSettings.isRemoteTarget(app.settings.value))
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `连接未初始化远程引擎时保持首次向导并切换到远程部署`(@TempDir tempDir: Path) = runBlocking {
        setupBody.set("""{"enabled":true,"phase":"NOT_CONFIGURED","platform":"PAPER","gameVersion":"1.21.1","defaults":{"serverDir":"/srv/aluer/server/default"}}""")
        instancesBody.set("""{"items":[],"defaultInstanceId":"","enabled":true}""")
        val store = SettingsStore(tempDir.resolve("settings.json"))
        val onboarding = OnboardingStore(tempDir.resolve("onboarding.json"))
        val app = AppState(
            initialSettings = DesktopSettings(engineUrl = "http://127.0.0.1:1", launchMode = DesktopSettings.MODE_LOCAL),
            settingsStore = store,
            onboardingStore = onboarding,
        )
        try {
            val outcome = app.connectRemoteEngine(baseUrl, "good-token")
            assertTrue(outcome.ok)
            assertTrue(outcome.needsDeployment)
            assertFalse(outcome.hasInitializedServer)
            assertFalse(app.onboarding.value.completed)
            assertEquals("NOT_CONFIGURED", app.setupStatus.value.data?.phase)
            assertEquals("/srv/aluer/server/default", app.setupStatus.value.data?.defaults?.serverDir)
            assertEquals(baseUrl, app.settings.value.engineUrl)
            assertEquals("good-token", app.settings.value.token)
            assertEquals(DesktopSettings.MODE_REMOTE, app.settings.value.launchMode)
            assertNull(app.serverPlatforms.value.data, "切换引擎后应清空旧引擎的平台目录缓存")
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `连接已有就绪服务端的远程引擎时完成向导并进入服务器管理`(@TempDir tempDir: Path) = runBlocking {
        setupBody.set("""{"enabled":true,"phase":"READY","platform":"PAPER","gameVersion":"1.21.1","serverRunning":true,"eulaAcceptedAt":1000}""")
        instancesBody.set("""{"items":[{"id":"default","name":"默认实例","phase":"READY","eulaAcceptedAt":1000,"gameVersion":"1.21.1","serverDir":"/srv/aluer/server/default"}],"defaultInstanceId":"default","enabled":true}""")
        val store = SettingsStore(tempDir.resolve("settings.json"))
        val onboarding = OnboardingStore(tempDir.resolve("onboarding.json"))
        val app = AppState(
            initialSettings = DesktopSettings(engineUrl = "http://127.0.0.1:1", launchMode = DesktopSettings.MODE_LOCAL),
            settingsStore = store,
            onboardingStore = onboarding,
        )
        try {
            val outcome = app.connectRemoteEngine(baseUrl, "good-token")
            assertTrue(outcome.ok)
            assertFalse(outcome.needsDeployment)
            assertTrue(outcome.hasInitializedServer)
            assertTrue(app.onboarding.value.completed)
            assertEquals("remote", app.onboarding.value.mode)
            assertEquals(AppPage.SERVER, app.currentPage.value)
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `远程引擎未启用自托管时直接连接管理而不进入部署`(@TempDir tempDir: Path) = runBlocking {
        setupBody.set("""{"enabled":false,"phase":"NOT_CONFIGURED","platform":"PAPER","defaults":{}}""")
        instancesBody.set("""{"items":[],"defaultInstanceId":"","enabled":false}""")
        val store = SettingsStore(tempDir.resolve("settings.json"))
        val onboarding = OnboardingStore(tempDir.resolve("onboarding.json"))
        val app = AppState(
            initialSettings = DesktopSettings(engineUrl = "http://127.0.0.1:1", launchMode = DesktopSettings.MODE_LOCAL),
            settingsStore = store,
            onboardingStore = onboarding,
        )
        try {
            val outcome = app.connectRemoteEngine(baseUrl, "good-token")
            assertTrue(outcome.ok)
            assertFalse(outcome.needsDeployment)
            assertTrue(app.onboarding.value.completed)
            assertEquals("remote", app.onboarding.value.mode)
            assertEquals(AppPage.OVERVIEW, app.currentPage.value)
        } finally {
            app.shutdown()
        }
    }

    @Test
    fun `令牌错误时连接失败且不保存远程设置`(@TempDir tempDir: Path) = runBlocking {
        setupBody.set("""{"enabled":true,"phase":"NOT_CONFIGURED"}""")
        instancesBody.set("""{"items":[],"enabled":true}""")
        val store = SettingsStore(tempDir.resolve("settings.json"))
        val onboarding = OnboardingStore(tempDir.resolve("onboarding.json"))
        val initial = DesktopSettings(engineUrl = "http://127.0.0.1:1", token = "", launchMode = DesktopSettings.MODE_LOCAL)
        val app = AppState(initialSettings = initial, settingsStore = store, onboardingStore = onboarding)
        try {
            val outcome = app.connectRemoteEngine(baseUrl, "wrong-token")
            assertFalse(outcome.ok)
            assertEquals(initial.engineUrl, app.settings.value.engineUrl)
            assertEquals("", app.settings.value.token)
            assertFalse(app.onboarding.value.completed)
        } finally {
            app.shutdown()
        }
    }

    private fun authorized(exchange: com.sun.net.httpserver.HttpExchange): Boolean {
        val header = exchange.requestHeaders.getFirst("Authorization").orEmpty()
        if (header == "Bearer good-token") return true
        respond(exchange, 401, """{"status":"error","message":"unauthorized"}""")
        return false
    }

    private fun respond(exchange: com.sun.net.httpserver.HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private val overviewJson =
        """{"title":"Aluer","subtitle":"test","timestamp":1,"refreshIntervalSeconds":5,"server":{"serviceName":"minecraft","processRunning":false,"rconConnected":false,"metrics":{}},"defense":{"shield":{"enabled":true,"currentMode":"OBSERVE","recommendedMode":"OBSERVE","riskScore":0}},"audit":{"events":[]}}"""
}
