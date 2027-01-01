package com.aluer.desktop.ui.deployment

import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.OnboardingStore
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DeploymentWizardMode
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DeploymentWizardStateTest {
    private lateinit var server: HttpServer
    private val hold = CountDownLatch(1)

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/api/console/overview") { exchange ->
            val body = """{"title":"t","subtitle":"s","timestamp":1,"refreshIntervalSeconds":1,"server":{"serviceName":"minecraft","processRunning":true,"metrics":{"tps":20.0,"cpuUsage":1.0,"memoryUsage":1.0,"onlinePlayers":0,"connections":0,"tickTime":1.0}},"defense":{"shield":{"enabled":true,"currentMode":"FORTIFY","recommendedMode":"FORTIFY","riskScore":0}},"audit":{"events":[]}}"""
            respond(exchange, 200, body)
        }
        server.createContext("/api/health") { exchange ->
            respond(exchange, 200, """{"status":"HEALTHY","timestamp":1,"uptimeSeconds":1,"version":"1","components":{}}""")
        }
        server.createContext("/api/deployment/targets") { exchange ->
            respond(
                exchange,
                200,
                """{"edition":"BEDROCK","os":"linux","arch":"x86_64","targets":[{"id":"BDS","edition":"BEDROCK","displayName":"BDS","capabilities":{"networkProtection":true}}]}""",
            )
        }
        server.createContext("/api/console/stream/overview") { exchange ->
            try {
                exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.flush()
                hold.await(5, TimeUnit.SECONDS)
            } catch (_: Exception) {
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        hold.countDown()
        server.stop(0)
    }

    private fun respond(exchange: com.sun.net.httpserver.HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `新建实例打开部署向导且不修改 onboarding，关闭后不留下状态`(@TempDir dir: Path) = runBlocking {
        val onboardingStore = OnboardingStore(dir.resolve("onboarding.json"))
        onboardingStore.markCompleted("selfhosted")
        val settings = DesktopSettings(engineUrl = "http://127.0.0.1:${server.address.port}", launchMode = DesktopSettings.MODE_LOCAL)
        val app = AppState(
            initialSettings = settings,
            settingsStore = SettingsStore(dir.resolve("settings.json")),
            onboardingStore = onboardingStore,
        )
        try {
            app.openDeploymentWizard()
            assertEquals(DeploymentWizardMode.ADD_INSTANCE, app.deploymentWizard.value?.mode)
            withTimeout(5000) {
                while (app.deploymentTargets.value.data?.targets?.isEmpty() != false) delay(30)
            }
            assertEquals("BDS", app.deploymentTargets.value.data?.targets?.single()?.id)
            withTimeout(3000) {
                while (!Files.exists(onboardingStore.filePath())) delay(30)
            }
            val before = Files.readString(onboardingStore.filePath())
            app.closeDeploymentWizard()
            assertNull(app.deploymentWizard.value)
            assertEquals(before, Files.readString(onboardingStore.filePath()))
        } finally {
            app.shutdown()
        }
    }
}
