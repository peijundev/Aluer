package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.setup.DownloadRequestDto
import com.aluer.protocol.setup.JavaRuntimeDto
import com.aluer.protocol.setup.PaperBuildDto
import com.aluer.protocol.setup.SetupJobStatus
import com.aluer.protocol.setup.SetupPhases
import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.geyser.GeyserCatalogClient
import com.aluer.selfhost.geyser.GeyserProvisioner
import com.aluer.selfhost.geyser.ResolvedGeyserArtifact
import com.aluer.service.RconClient
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class SelfHostedSetupServiceTest {

    private class FakePaperApiClient(
        private val runtimes: List<JavaRuntimeDto>,
        private val buildUrl: String,
        private val buildSize: Long,
        private val buildSha: String,
        private val minJava: Int? = 21,
    ) : PaperApiClient(
        apiBaseUrl = "http://127.0.0.1:1/v3",
        preferredVersion = "1.21.1",
        javaRuntimeProvider = { runtimes },
    ) {
        override fun localJavaRuntimes(): List<JavaRuntimeDto> = runtimes

        override fun getVersionInfo(version: String): PaperVersionInfo =
            PaperVersionInfo(version = version, javaMinimum = minJava, supportStatus = "STABLE", buildIds = listOf(133))

        override fun listBuilds(version: String, includePrereleases: Boolean): List<PaperBuildDto> = listOf(
            PaperBuildDto(
                id = 133,
                channel = "STABLE",
                name = "paper-$version-133.jar",
                size = buildSize,
                sizeBytes = buildSize,
                sha256 = buildSha,
                url = buildUrl,
            ),
        )
    }

    private open class FakeProcessManager : MinecraftServerProcessManager(logSink = {}, defaultStartupTimeoutSeconds = 5) {
        @Volatile
        var running = false
        @Volatile
        var failNext = false
        val startCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)

        override fun start(
            serverDir: Path,
            javaPath: String,
            memoryMb: Int,
            jarName: String,
            timeoutSeconds: Long,
            jobId: String?,
            jvmFlags: List<String>,
            platform: String,
            loaderVersion: String,
            gameVersion: String,
        ): ServerStartResult {
            startCalls.incrementAndGet()
            if (failNext) {
                failNext = false
                return ServerStartResult(false, false, null, "模拟启动失败")
            }
            running = true
            return ServerStartResult(true, false, 4242L, "模拟启动成功")
        }

        override fun stop(timeoutSeconds: Long): ServerStopResult {
            stopCalls.incrementAndGet()
            val wasRunning = running
            running = false
            return ServerStopResult(wasRunning, false, if (wasRunning) "已停止" else "服务端未运行")
        }

        override fun isRunning(): Boolean = running

        override fun shutdown() {
            running = false
        }
    }

    private class BlockingProcessManager : FakeProcessManager() {
        val started = CountDownLatch(1)

        override fun start(
            serverDir: Path,
            javaPath: String,
            memoryMb: Int,
            jarName: String,
            timeoutSeconds: Long,
            jobId: String?,
            jvmFlags: List<String>,
            platform: String,
            loaderVersion: String,
            gameVersion: String,
        ): ServerStartResult {
            startCalls.incrementAndGet()
            started.countDown()
            try {
                Thread.sleep(30_000)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return ServerStartResult(false, false, null, "等待服务端启动被中断")
            }
            running = true
            return ServerStartResult(true, false, 4243L, "模拟启动成功")
        }
    }

    private class FakeRconTakeover(config: ServerGuardConfig) :
        RconTakeoverService(config = config, rconClient = RconClient(config), logSink = {}, retryIntervalMs = 10) {
        @Volatile
        var connected = false
        @Volatile
        var failTakeover = false
        @Volatile
        var lastAppliedState: SelfHostedState? = null
        var takeoverCalls = AtomicInteger(0)

        override fun applyState(state: SelfHostedState) {
            lastAppliedState = state
            super.applyState(state)
        }

        override fun takeover(state: SelfHostedState, timeoutSeconds: Long?): TakeoverResult {
            takeoverCalls.incrementAndGet()
            lastAppliedState = state
            if (failTakeover) {
                connected = false
                return TakeoverResult(false, null, 1, "模拟 RCON 接管失败")
            }
            connected = true
            return TakeoverResult(true, "There are 0 of a max of 20 players online:", 1, "RCON 接管成功")
        }

        override fun disconnect() {
            connected = false
        }

        override fun isConnected(): Boolean = connected

        override fun shutdown() {
            connected = false
        }
    }

    private class SlowCancelDownloadService : PaperDownloadService() {
        val started = CountDownLatch(1)
        val sawCancel = AtomicBoolean(false)

        override fun download(
            url: String,
            expectedSha256: String,
            expectedSize: Long?,
            serverDir: Path,
            jarName: String,
            cancel: AtomicBoolean,
            jobId: String?,
            onProgress: ((Long, Long) -> Unit)?,
        ): DownloadResult {
            started.countDown()
            val deadline = System.currentTimeMillis() + 5000
            while (!cancel.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            sawCancel.set(cancel.get())
            return DownloadResult(null, jarName, expectedSha256, 0L, reused = false, cancelled = true)
        }
    }

    private class RecordingLogSink : SelfHostLogSink {
        val entries = CopyOnWriteArrayList<LogEntry>()
        override fun publish(entry: LogEntry) {
            entries.add(entry)
        }
    }

    private fun writeAgentJar(path: Path) {
        Files.createDirectories(path.parent)
        JarOutputStream(Files.newOutputStream(path)).use { jos ->
            jos.putNextEntry(JarEntry("plugin.yml"))
            jos.write(
                "name: AluerServerGuard\nversion: 7.1.0\nmain: com.aluer.agent.plugin.AluerPlugin\n"
                    .toByteArray(Charsets.UTF_8),
            )
            jos.closeEntry()
        }
    }

    private fun enabledConfig(): ServerGuardConfig {
        val config = ServerGuardConfig()
        config.selfhost.setEnabled(true)
        config.selfhost.setStartupTimeoutSeconds(5)
        config.selfhost.setRconTimeoutSeconds(2)
        return config
    }

    private class Fixture(
        val config: ServerGuardConfig,
        val stateStore: SelfHostedStateStore,
        val processManager: FakeProcessManager,
        val rconTakeover: FakeRconTakeover,
        val logs: RecordingLogSink,
        val secrets: CopyOnWriteArrayList<String>,
        val service: SelfHostedSetupService,
    )

    private fun fixture(
        tempDir: Path,
        config: ServerGuardConfig = enabledConfig(),
        paperApi: PaperApiClient,
        downloadService: PaperDownloadService = PaperDownloadService(),
        eulaService: EulaService = EulaService(cacheDir = tempDir.resolve("cache")),
        processManager: FakeProcessManager = FakeProcessManager(),
        rconTakeover: FakeRconTakeover = FakeRconTakeover(config),
        logs: RecordingLogSink = RecordingLogSink(),
        secrets: CopyOnWriteArrayList<String> = CopyOnWriteArrayList(),
        agentWaitTimeoutSeconds: Long = 0L,
        defaultServerDirProvider: (() -> String)? = null,
        geyserProvisioner: GeyserProvisioner = GeyserProvisioner(),
    ): Fixture {
        val agentJar = tempDir.resolve("dist/serverguard-agent.jar")
        if (!Files.exists(agentJar)) writeAgentJar(agentJar)
        val deployConfig = ServerGuardConfig()
        deployConfig.minecraft.setAgentJarPath(agentJar.toString())
        val provisioner = AgentPluginProvisioner(AgentDeployService(deployConfig))
        val stateStore = SelfHostedStateStore(tempDir.resolve("state/selfhost.json"))
        val service = SelfHostedSetupService(
            config = config,
            stateStore = stateStore,
            paperApiClient = paperApi,
            downloadService = downloadService,
            eulaService = eulaService,
            serverPropertiesStore = ServerPropertiesStore(),
            pluginProvisioner = provisioner,
            processManager = processManager,
            rconTakeover = rconTakeover,
            logSink = logs,
            agentConnectedProvider = { false },
            enginePortProvider = EnginePortProvider { 9090 },
            secretRegistrar = { secret -> if (secret.isNotBlank()) secrets.add(secret) },
            agentWaitTimeoutSeconds = agentWaitTimeoutSeconds,
            defaultServerDirProvider = defaultServerDirProvider ?: { DefaultAluerPaths.defaultServerDir() },
            geyserProvisioner = geyserProvisioner,
        )
        return Fixture(config, stateStore, processManager, rconTakeover, logs, secrets, service)
    }

    @Test
    fun `默认安装目录来自 Aluer 目录提供器且可被显式配置覆盖`(@TempDir tempDir: Path) {
        val expected = tempDir.resolve("aluer-server").toString()
        val paperApi = FakePaperApiClient(
            runtimes = listOf(JavaRuntimeDto(path = "/jdk21/bin/java", version = "21.0.2", majorVersion = 21)),
            buildUrl = "http://127.0.0.1:1/paper.jar",
            buildSize = 1L,
            buildSha = "0".repeat(64),
        )
        val fixture = fixture(
            tempDir = tempDir,
            paperApi = paperApi,
            defaultServerDirProvider = { expected },
        )
        assertEquals(expected, fixture.service.buildDefaults().serverDir)
        assertEquals(expected, fixture.service.status().defaults.serverDir)

        val configured = tempDir.resolve("custom-server").toString()
        fixture.config.selfhost.setServerDirDefault(configured)
        assertEquals(configured, fixture.service.buildDefaults().serverDir)
    }

    @Test
    fun `deployment installs geyser and floodgate before eula`(@TempDir tempDir: Path) {
        val paperBytes = ByteArray(16 * 1024) { (it % 89).toByte() }
        val paperSha = MessageDigest.getInstance("SHA-256").digest(paperBytes).joinToString("") { "%02x".format(it) }
        val geyserBytes = zipJar(
            "plugin.yml" to "name: Geyser\nversion: 2.13.0-b1360\nmain: org.geysermc.geyser.GeyserMain\n",
        )
        val floodgateBytes = zipJar(
            "plugin.yml" to "name: Floodgate\nversion: 2.2.5\nmain: org.geysermc.floodgate.Plugin\n",
        )
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val routes = mapOf("/paper.jar" to paperBytes, "/geyser.jar" to geyserBytes, "/floodgate.jar" to floodgateBytes)
        routes.forEach { (path, bytes) ->
            http.createContext(path) { exchange ->
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        http.start()
        try {
            val base = "http://127.0.0.1:${http.address.port}"
            val paperApi = FakePaperApiClient(
                runtimes = listOf(JavaRuntimeDto(path = "/fake/jdk21/bin/java", version = "21.0.2", majorVersion = 21)),
                buildUrl = "$base/paper.jar",
                buildSize = paperBytes.size.toLong(),
                buildSha = paperSha,
            )
            val catalog = object : GeyserCatalogClient() {
                override fun resolveGeyser(platform: ServerPlatform, gameVersion: String): ResolvedGeyserArtifact =
                    ResolvedGeyserArtifact(
                        project = "geyser",
                        version = "2.13.0-b1360",
                        buildId = 1360,
                        fileName = "Geyser-Spigot.jar",
                        url = "$base/geyser.jar",
                        sha512 = sha512Hex(geyserBytes),
                        sizeBytes = geyserBytes.size.toLong(),
                        source = "Test",
                    )

                override fun resolveFloodgate(platform: ServerPlatform, gameVersion: String): ResolvedGeyserArtifact =
                    ResolvedGeyserArtifact(
                        project = "floodgate",
                        version = "2.2.5",
                        buildId = 143,
                        fileName = "floodgate-spigot.jar",
                        url = "$base/floodgate.jar",
                        sha512 = sha512Hex(floodgateBytes),
                        sizeBytes = floodgateBytes.size.toLong(),
                        source = "Test",
                    )
            }
            val provisioner = GeyserProvisioner(catalog = catalog, cacheDirProvider = { tempDir.resolve("geyser-cache") })
            val fix = fixture(tempDir, paperApi = paperApi, geyserProvisioner = provisioner)
            val serverDir = tempDir.resolve("server")
            val start = fix.service.startDownload(
                DownloadRequestDto(
                    version = "1.21.1",
                    serverDir = serverDir.toString(),
                    memoryMb = 1024,
                    serverPort = 25565,
                    rconPort = 25575,
                    installGeyser = true,
                    installFloodgate = true,
                    geyserBedrockPort = 19133,
                ),
            )
            assertNotNull(start.job)
            waitUntil(description = "下载与 Geyser 安装完成") { fix.service.status().phase == SetupPhases.EULA_PENDING }
            assertTrue(Files.isRegularFile(serverDir.resolve("plugins/Geyser-Spigot.jar")))
            assertTrue(Files.isRegularFile(serverDir.resolve("plugins/floodgate-spigot.jar")))
            val config = Files.readString(serverDir.resolve("plugins/Geyser-Spigot/config.yml"))
            assertTrue(config.contains("port: 19133"))
            assertTrue(config.contains("auth-type: floodgate"))
            assertTrue(config.contains("port: 25565"))
            assertTrue(fix.logs.entries.any { it.message.contains("[Geyser]") })
            val status = fix.service.status()
            val job = status.job ?: status.activeJob
            assertEquals(SetupJobStatus.SUCCEEDED, job?.status)
            assertTrue(job?.message.orEmpty().contains("Geyser"))
        } finally {
            http.stop(0)
        }
    }

    @Test
    fun `deployment geyser options reject invalid combinations`(@TempDir tempDir: Path) {
        val paperApi = FakePaperApiClient(
            runtimes = listOf(JavaRuntimeDto(path = "/fake/jdk21/bin/java", version = "21.0.2", majorVersion = 21)),
            buildUrl = "http://127.0.0.1:1/paper.jar",
            buildSize = 1L,
            buildSha = "0".repeat(64),
        )
        val fix = fixture(tempDir, paperApi = paperApi)
        assertThrows(SetupValidationException::class.java) {
            fix.service.startDownload(
                DownloadRequestDto(
                    version = "1.21.1",
                    serverDir = tempDir.resolve("server-a").toString(),
                    installFloodgate = true,
                ),
            )
        }
        assertThrows(SetupValidationException::class.java) {
            fix.service.startDownload(
                DownloadRequestDto(
                    version = "1.21.1",
                    serverDir = tempDir.resolve("server-b").toString(),
                    platform = "FORGE",
                    installGeyser = true,
                ),
            )
        }
        assertThrows(SetupValidationException::class.java) {
            fix.service.startDownload(
                DownloadRequestDto(
                    version = "1.21.1",
                    serverDir = tempDir.resolve("server-c").toString(),
                    serverPort = 19132,
                    installGeyser = true,
                    geyserBedrockPort = 19132,
                ),
            )
        }
    }

    private fun zipJar(vararg entries: Pair<String, String>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        JarOutputStream(out).use { jos ->
            for ((name, content) in entries) {
                jos.putNextEntry(JarEntry(name))
                jos.write(content.toByteArray(Charsets.UTF_8))
                jos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sha512Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun waitUntil(timeoutMs: Long = 5000, description: String = "条件", condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("等待超时: $description")
    }

    @Test
    fun `full flow downloads verifies EULA agrees initializes takes over and restarts`(@TempDir tempDir: Path) {
        val jarBytes = ByteArray(64 * 1024) { (it % 97).toByte() }
        val sha = MessageDigest.getInstance("SHA-256").digest(jarBytes).joinToString("") { "%02x".format(it) }
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/paper.jar") { exchange ->
            exchange.sendResponseHeaders(200, jarBytes.size.toLong())
            exchange.responseBody.use { it.write(jarBytes) }
        }
        http.start()
        try {
            val buildUrl = "http://127.0.0.1:${http.address.port}/paper.jar"
            val paperApi = FakePaperApiClient(
                runtimes = listOf(JavaRuntimeDto(path = "/fake/jdk21/bin/java", version = "21.0.2", majorVersion = 21)),
                buildUrl = buildUrl,
                buildSize = jarBytes.size.toLong(),
                buildSha = sha,
            )
            val fix = fixture(tempDir, paperApi = paperApi)
            val serverDir = tempDir.resolve("server")
            try {
                val startResult = fix.service.startDownload(
                    DownloadRequestDto(
                        version = "1.21.1",
                        serverDir = serverDir.toString(),
                        memoryMb = 1024,
                        serverPort = 25565,
                        rconPort = 25575,
                    ),
                )
                assertNotNull(startResult.job)
                assertEquals(SetupPhases.DOWNLOADING, startResult.status.phase)

                waitUntil(description = "进入 EULA_PENDING") { fix.service.status().phase == SetupPhases.EULA_PENDING }
                assertTrue(Files.isRegularFile(serverDir.resolve("paper-1.21.1-133.jar")))
                assertFalse(Files.exists(serverDir.resolve("eula.txt")), "下载完成不应自动同意 EULA")
                val savedAfterDownload = fix.stateStore.load()!!
                assertTrue(savedAfterDownload.rconPassword.length >= 16)
                assertTrue(savedAfterDownload.agentToken.length >= 16)
                assertTrue(fix.secrets.contains(savedAfterDownload.rconPassword))
                assertTrue(fix.secrets.contains(savedAfterDownload.agentToken))

                val agreeResult = fix.service.agreeEula()
                assertNotNull(agreeResult.job)
                assertTrue(Files.isRegularFile(serverDir.resolve("eula.txt")))
                val eulaContent = Files.readString(serverDir.resolve("eula.txt"))
                assertTrue(eulaContent.contains("eula=true"))
                assertTrue(eulaContent.contains("https://aka.ms/MinecraftEULA"))

                waitUntil(description = "进入 READY") { fix.service.status().phase == SetupPhases.READY }
                val ready = fix.service.status()
                assertTrue(ready.serverRunning)
                assertTrue(ready.rconConnected)
                assertFalse(ready.agentConnected)
                assertTrue(ready.rconPasswordConfigured)
                assertTrue(ready.agentTokenConfigured)
                assertEquals(SetupJobStatus.SUCCEEDED, ready.activeJob?.status)
                assertEquals(1.0, ready.activeJob?.progress)
                assertEquals("1.21.1", ready.paperVersion)
                assertEquals(133, ready.paperBuild)
                assertEquals(serverDir.toString(), ready.serverDir)
                assertTrue(fix.processManager.startCalls.get() == 1)
                assertTrue(fix.rconTakeover.takeoverCalls.get() == 1)

                val properties = Files.readString(serverDir.resolve("server.properties"))
                assertTrue(properties.contains("server-port=25565"))
                assertTrue(properties.contains("enable-rcon=true"))
                assertTrue(properties.contains("rcon.port=25575"))
                assertTrue(properties.contains("rcon.password=${savedAfterDownload.rconPassword}"))

                val pluginConfig = Files.readString(serverDir.resolve("plugins/AluerServerGuard/config.yml"))
                assertTrue(pluginConfig.contains("server-url: \"ws://127.0.0.1:9090/agent/v2\""))
                assertTrue(pluginConfig.contains("token: \"${savedAfterDownload.agentToken}\""))
                assertTrue(pluginConfig.contains("agent-id: \"${savedAfterDownload.agentId}\""))
                assertTrue(Files.isRegularFile(serverDir.resolve("plugins/aluer-serverutility-agent-bukkit.jar")))

                assertTrue(fix.logs.entries.any { it.source == "installer" })
                val allLogs = fix.logs.entries.joinToString("\n") { it.message + it.fields.values.joinToString() }
                assertFalse(allLogs.contains(savedAfterDownload.rconPassword))
                assertFalse(allLogs.contains(savedAfterDownload.agentToken))

                val stopped = fix.service.stopServer()
                assertEquals(SetupPhases.STOPPED, stopped.phase)
                assertFalse(stopped.serverRunning)
                assertFalse(stopped.rconConnected)

                val startAgain = fix.service.startServer()
                assertNotNull(startAgain.job)
                waitUntil(description = "重新启动进入 READY") { fix.service.status().phase == SetupPhases.READY }
                assertEquals(2, fix.processManager.startCalls.get())
                assertTrue(fix.service.status().serverRunning)
                assertTrue(fix.service.status().rconConnected)

                fix.service.shutdown()
                assertFalse(fix.processManager.isRunning())
                assertEquals(SetupPhases.STOPPED, fix.stateStore.load()?.phase)
            } finally {
                fix.service.shutdown()
            }
        } finally {
            http.stop(0)
        }
    }

    @Test
    fun `disabled config rejects writes and illegal state transitions are rejected`(@TempDir tempDir: Path) {
        val disabledConfig = ServerGuardConfig()
        disabledConfig.selfhost.setEnabled(false)
        val paperApi = FakePaperApiClient(emptyList(), "http://127.0.0.1:1/paper.jar", 1, "a".repeat(64))
        val disabledFix = fixture(tempDir.resolve("disabled"), config = disabledConfig, paperApi = paperApi)
        try {
            assertFalse(disabledFix.service.status().enabled)
            assertThrows(SetupDisabledException::class.java) {
                disabledFix.service.startDownload(DownloadRequestDto(version = "1.21.1", serverDir = tempDir.resolve("s").toString()))
            }
            assertThrows(SetupDisabledException::class.java) { disabledFix.service.agreeEula() }
            assertThrows(SetupDisabledException::class.java) { disabledFix.service.startServer() }
        } finally {
            disabledFix.service.shutdown()
        }

        val fix = fixture(tempDir.resolve("enabled"), paperApi = paperApi)
        try {
            assertEquals(SetupPhases.NOT_CONFIGURED, fix.service.status().phase)
            assertThrows(SetupConflictException::class.java) { fix.service.agreeEula() }
            assertThrows(SetupConflictException::class.java) { fix.service.declineEula() }
            assertThrows(SetupConflictException::class.java) { fix.service.initialize() }
            assertThrows(SetupConflictException::class.java) { fix.service.startServer() }
        } finally {
            fix.service.shutdown()
        }
    }

    @Test
    fun `declineEula does not write eula file and returns to not configured`(@TempDir tempDir: Path) {
        val paperApi = FakePaperApiClient(emptyList(), "http://127.0.0.1:1/paper.jar", 1, "a".repeat(64))
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        val stateFile = tempDir.resolve("state/selfhost.json")
        val now = System.currentTimeMillis()
        SelfHostedStateStore(stateFile).save(
            SelfHostedState(
                phase = SetupPhases.EULA_PENDING,
                paperVersion = "1.21.1",
                paperBuild = 133,
                jarName = "paper-1.21.1-133.jar",
                paperSha256 = "a".repeat(64),
                serverDir = serverDir.toString(),
                javaPath = "/fake/jdk21/bin/java",
                memoryMb = 1024,
                serverPort = 25565,
                rconHost = "127.0.0.1",
                rconPort = 25575,
                rconPassword = "pw-123456",
                agentId = "agent-id",
                agentToken = "token-123456",
                createdAt = now,
                updatedAt = now,
            ),
        )
        val fix = fixture(tempDir, paperApi = paperApi)
        try {
            assertEquals(SetupPhases.EULA_PENDING, fix.service.status().phase)
            val declined = fix.service.declineEula()
            assertEquals(SetupPhases.NOT_CONFIGURED, declined.phase)
            assertFalse(Files.exists(serverDir.resolve("eula.txt")), "拒绝 EULA 不应写入 eula.txt")
            assertEquals(SetupPhases.NOT_CONFIGURED, fix.stateStore.load()?.phase)
        } finally {
            fix.service.shutdown()
        }
    }

    @Test
    fun `部署首选端口被占用时自动改选其他空闲端口`(@TempDir tempDir: Path) {
        val tcp = ServerSocket(0)
        val udp = DatagramSocket(null)
        val occupiedPort = tcp.localPort
        udp.bind(InetSocketAddress(occupiedPort))
        val paperApi = FakePaperApiClient(
            runtimes = listOf(JavaRuntimeDto(path = "/fake/jdk21/bin/java", version = "21.0.2", majorVersion = 21)),
            buildUrl = "http://127.0.0.1:1/paper.jar",
            buildSize = 1000,
            buildSha = "a".repeat(64),
        )
        val download = SlowCancelDownloadService()
        val fix = fixture(tempDir, paperApi = paperApi, downloadService = download)
        try {
            val start = fix.service.startDownload(
                DownloadRequestDto(
                    version = "1.21.1",
                    serverDir = tempDir.resolve("server").toString(),
                    memoryMb = 1024,
                    serverPort = occupiedPort,
                    rconPort = occupiedPort + 1,
                ),
            )
            assertNotNull(start.job)
            assertNotEquals(occupiedPort, start.status.serverPort, "被占用端口应自动跳过")
            assertNotEquals(start.status.serverPort, start.status.rconPort, "自动选出的服务端与 RCON 端口不能重复")
            val saved = fix.stateStore.load()
            assertNotEquals(occupiedPort, saved?.serverPort)
            assertTrue(fix.logs.entries.any { it.message.contains("端口自动调整") })
            fix.service.cancelActiveTask()
        } finally {
            fix.service.shutdown()
            udp.close()
            tcp.close()
        }
    }

    @Test
    fun `cancelDownload cleans part file and marks job cancelled`(@TempDir tempDir: Path) {
        val paperApi = FakePaperApiClient(
            runtimes = listOf(JavaRuntimeDto(path = "/fake/jdk21/bin/java", version = "21.0.2", majorVersion = 21)),
            buildUrl = "http://127.0.0.1:1/paper.jar",
            buildSize = 1000,
            buildSha = "a".repeat(64),
        )
        val download = SlowCancelDownloadService()
        val fix = fixture(tempDir, paperApi = paperApi, downloadService = download)
        try {
            fix.service.startDownload(
                DownloadRequestDto(
                    version = "1.21.1",
                    serverDir = tempDir.resolve("server").toString(),
                    memoryMb = 1024,
                    serverPort = 25565,
                    rconPort = 25575,
                ),
            )
            assertTrue(download.started.await(5, TimeUnit.SECONDS))
            waitUntil(description = "状态写入 jarName") { fix.stateStore.load()?.jarName?.isNotBlank() == true }
            val part = tempDir.resolve("server/paper-1.21.1-133.jar.part")
            Files.createDirectories(part.parent)
            Files.writeString(part, "partial")
            assertTrue(fix.service.cancelDownload())
            assertFalse(Files.exists(part), "cancelDownload 应清理 .part 文件")
            waitUntil(description = "取消完成") { fix.service.status().phase == SetupPhases.NOT_CONFIGURED }
            assertEquals(SetupJobStatus.CANCELLED, fix.service.status().activeJob?.status)
            assertTrue(download.sawCancel.get())
            assertFalse(fix.service.cancelDownload())
        } finally {
            fix.service.shutdown()
        }
    }

    @Test
    fun `initialize failure can be retried and succeeds when dependencies recover`(@TempDir tempDir: Path) {
        val paperApi = FakePaperApiClient(emptyList(), "http://127.0.0.1:1/paper.jar", 1, "a".repeat(64))
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        Files.writeString(serverDir.resolve("paper.jar"), "fake-jar")
        val now = System.currentTimeMillis()
        SelfHostedStateStore(tempDir.resolve("state/selfhost.json")).save(
            SelfHostedState(
                phase = SetupPhases.FAILED,
                paperVersion = "1.21.1",
                paperBuild = 133,
                paperChannel = "STABLE",
                jarName = "paper.jar",
                paperSha256 = "",
                serverDir = serverDir.toString(),
                javaPath = "/fake/jdk21/bin/java",
                memoryMb = 1024,
                serverPort = 25565,
                rconHost = "127.0.0.1",
                rconPort = 25575,
                rconPassword = "pw-123456",
                agentId = "agent-id",
                agentToken = "token-123456",
                eulaAcceptedAt = now - 1000,
                lastError = "旧错误",
                createdAt = now,
                updatedAt = now,
            ),
        )
        val fix = fixture(tempDir, paperApi = paperApi)
        fix.processManager.failNext = true
        try {
            val first = fix.service.initialize()
            assertNotNull(first.job)
            waitUntil(description = "首次初始化失败") {
                fix.service.status().phase == SetupPhases.FAILED
            }
            val failedStatus = fix.service.status()
            assertTrue(failedStatus.lastError.orEmpty().contains("模拟启动失败"))
            assertEquals(SetupJobStatus.FAILED, failedStatus.activeJob?.status)
            assertTrue(Files.isRegularFile(serverDir.resolve("eula.txt")), "已同意 EULA 的状态重试时应确保 eula.txt 存在")
            assertTrue(Files.isRegularFile(serverDir.resolve("plugins/AluerServerGuard/config.yml")))

            val retry = fix.service.initialize()
            assertNotNull(retry.job)
            waitUntil(description = "重试成功进入 READY") { fix.service.status().phase == SetupPhases.READY }
            assertEquals(SetupJobStatus.SUCCEEDED, fix.service.status().activeJob?.status)
            assertTrue(fix.service.status().serverRunning)
            assertTrue(fix.service.status().rconConnected)
            assertEquals(2, fix.processManager.startCalls.get())
            assertTrue(fix.processManager.isRunning())
        } finally {
            fix.service.shutdown()
        }
    }

    @Test
    fun `默认启动超时为 10 分钟`() {
        assertEquals(600, ServerGuardConfig().selfhost.startupTimeoutSeconds)
    }

    @Test
    fun `cancelActiveTask 可中断初始化启动等待并清理已启动进程`(@TempDir tempDir: Path) {
        val paperApi = FakePaperApiClient(emptyList(), "http://127.0.0.1:1/paper.jar", 1, "a".repeat(64))
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        Files.writeString(serverDir.resolve("paper.jar"), "fake-jar")
        val now = System.currentTimeMillis()
        SelfHostedStateStore(tempDir.resolve("state/selfhost.json")).save(
            SelfHostedState(
                phase = SetupPhases.FAILED,
                paperVersion = "1.21.1",
                paperBuild = 133,
                paperChannel = "STABLE",
                jarName = "paper.jar",
                paperSha256 = "",
                serverDir = serverDir.toString(),
                javaPath = "/fake/jdk21/bin/java",
                memoryMb = 1024,
                serverPort = 25565,
                rconHost = "127.0.0.1",
                rconPort = 25575,
                rconPassword = "pw-123456",
                agentId = "agent-id",
                agentToken = "token-123456",
                eulaAcceptedAt = now - 1000,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val config = enabledConfig()
        val processManager = BlockingProcessManager()
        val fix = fixture(tempDir, config = config, paperApi = paperApi, processManager = processManager)
        try {
            assertNotNull(fix.service.initialize().job)
            assertTrue(processManager.started.await(5, TimeUnit.SECONDS))
            assertTrue(fix.service.cancelActiveTask(), "初始化任务应可中断")
            waitUntil(description = "初始化任务标记为已中断") {
                val status = fix.service.status()
                status.activeJob?.status == SetupJobStatus.CANCELLED && status.phase == SetupPhases.FAILED
            }
            val status = fix.service.status()
            assertTrue(status.lastError.orEmpty().contains("中断"))
            assertTrue(processManager.stopCalls.get() >= 1, "中断初始化应停止已启动的服务端进程")
            assertFalse(fix.service.cancelActiveTask(), "无活动任务时中断应返回 false")
        } finally {
            fix.service.shutdown()
        }
    }
}
