package com.aluer.web

import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import com.aluer.protocol.setup.JavaRuntimeDto
import com.aluer.protocol.setup.PaperBuildDto
import com.aluer.protocol.setup.PaperVersionDto
import com.aluer.protocol.setup.SetupPhases
import com.aluer.selfhost.AgentPluginProvisioner
import com.aluer.selfhost.EnginePortProvider
import com.aluer.selfhost.EulaService
import com.aluer.selfhost.MinecraftServerProcessManager
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.PaperCatalog
import com.aluer.selfhost.PaperDownloadService
import com.aluer.selfhost.PaperVersionInfo
import com.aluer.selfhost.RconTakeoverService
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.SelfHostedState
import com.aluer.selfhost.SelfHostedStateStore
import com.aluer.selfhost.ServerPropertiesStore
import com.aluer.selfhost.ServerStartResult
import com.aluer.service.RconClient
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.http.MediaType
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.nio.file.Files
import java.nio.file.Path

class SetupControllerTest {

    private class StubPaperApiClient(private val runtimes: List<JavaRuntimeDto>) : PaperApiClient(
        apiBaseUrl = "http://127.0.0.1:1/v3",
        preferredVersion = "1.21.1",
        javaRuntimeProvider = { runtimes },
    ) {
        override fun localJavaRuntimes(): List<JavaRuntimeDto> = runtimes

        override fun getCatalog(includePrereleases: Boolean): PaperCatalog = PaperCatalog(
            versions = listOf(
                PaperVersionDto(
                    version = "1.21.1",
                    versionGroup = "1.21",
                    latestBuild = 133,
                    channel = "STABLE",
                    javaMinimum = 21,
                    supportStatus = "UNSUPPORTED",
                    compatible = true,
                    compatibleWithSelectedJava = true,
                    recommended = true,
                ),
                PaperVersionDto(
                    version = "26.4",
                    versionGroup = "26.4",
                    latestBuild = 71,
                    channel = "STABLE",
                    javaMinimum = 25,
                    supportStatus = "SUPPORTED",
                    compatible = false,
                    compatibleWithSelectedJava = false,
                    recommended = false,
                ),
            ),
            recommendedVersion = "1.21.1",
        )

        override fun getVersionInfo(version: String): PaperVersionInfo =
            PaperVersionInfo(version = version, javaMinimum = 21, supportStatus = "UNSUPPORTED", buildIds = listOf(133))

        override fun listBuilds(version: String, includePrereleases: Boolean): List<PaperBuildDto> = listOf(
            PaperBuildDto(
                id = 133,
                channel = "STABLE",
                time = "2025-03-28T16:16:41.212Z",
                name = "paper-1.21.1-133.jar",
                size = 49394394L,
                sizeBytes = 49394394L,
                sha256 = "a".repeat(64),
                url = "https://example.invalid/paper.jar",
            ),
        )
    }

    private class StubProcessManager : MinecraftServerProcessManager(logSink = {}, defaultStartupTimeoutSeconds = 5) {
        @Volatile
        var running = false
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
            running = true
            return ServerStartResult(true, false, 1L, "ok")
        }

        override fun stop(timeoutSeconds: Long) = com.aluer.selfhost.ServerStopResult(running, false, "stop").also { running = false }
        override fun isRunning(): Boolean = running
        override fun shutdown() {
            running = false
        }
    }

    private fun buildController(
        tempDir: Path,
        enabled: Boolean,
        state: SelfHostedState? = null,
    ): Pair<SetupController, SelfHostedSetupService> {
        val config = ServerGuardConfig()
        config.selfhost.setEnabled(enabled)
        val stateStore = SelfHostedStateStore(tempDir.resolve("state/selfhost.json"))
        if (state != null) stateStore.save(state)
        val paperApi = StubPaperApiClient(listOf(JavaRuntimeDto(path = "/jdk21/bin/java", version = "21.0.2", majorVersion = 21)))
        val eulaService = EulaService(cacheDir = tempDir.resolve("cache"))
        val processManager = StubProcessManager()
        val rconTakeover = object : RconTakeoverService(config, RconClient(config), logSink = {}, retryIntervalMs = 10) {}
        val agentJar = tempDir.resolve("dist/serverguard-agent.jar")
        Files.createDirectories(agentJar.parent)
        Files.writeString(agentJar, "fake")
        val deployConfig = ServerGuardConfig()
        deployConfig.minecraft.setAgentJarPath(agentJar.toString())
        val provisioner = AgentPluginProvisioner(AgentDeployService(deployConfig))
        val service = SelfHostedSetupService(
            config = config,
            stateStore = stateStore,
            paperApiClient = paperApi,
            downloadService = PaperDownloadService(),
            eulaService = eulaService,
            serverPropertiesStore = ServerPropertiesStore(),
            pluginProvisioner = provisioner,
            processManager = processManager,
            rconTakeover = rconTakeover,
            logSink = {},
            agentConnectedProvider = { false },
            enginePortProvider = EnginePortProvider { 9090 },
            secretRegistrar = {},
            agentWaitTimeoutSeconds = 0,
        )
        val controller = SetupController(config, service, paperApi, eulaService, jacksonObjectMapper())
        return controller to service
    }

    private fun mockMvc(controller: SetupController): MockMvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setMessageConverters(MappingJackson2HttpMessageConverter(jacksonObjectMapper()))
            .build()

    @Test
    fun `status follows desktop camelCase contract and never exposes secrets`(@TempDir tempDir: Path) {
        val rconPassword = "rcon-secret-value-123"
        val agentToken = "agent-secret-value-456"
        val state = SelfHostedState(
            phase = SetupPhases.EULA_PENDING,
            platform = "FABRIC",
            gameVersion = "1.21.1",
            loaderVersion = "0.16.10",
            paperVersion = "1.21.1",
            paperBuild = 133,
            paperChannel = "STABLE",
            jarName = "paper-1.21.1-133.jar",
            paperSha256 = "a".repeat(64),
            serverDir = tempDir.resolve("server").toString(),
            javaPath = "/jdk21/bin/java",
            memoryMb = 2048,
            serverPort = 25565,
            rconHost = "127.0.0.1",
            rconPort = 25575,
            rconPassword = rconPassword,
            agentId = "agent-1",
            agentToken = agentToken,
            eulaAcceptedAt = 123456L,
            autoStart = true,
            createdAt = 1L,
            updatedAt = 2L,
        )
        val (controller, service) = buildController(tempDir, enabled = true, state = state)
        try {
            val result = mockMvc(controller).perform(get("/api/setup/status"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.phase").value("EULA_PENDING"))
                .andExpect(jsonPath("$.platform").value("FABRIC"))
                .andExpect(jsonPath("$.gameVersion").value("1.21.1"))
                .andExpect(jsonPath("$.loaderVersion").value("0.16.10"))
                .andExpect(jsonPath("$.paperVersion").value("1.21.1"))
                .andExpect(jsonPath("$.paperBuild").value(133))
                .andExpect(jsonPath("$.serverRunning").value(false))
                .andExpect(jsonPath("$.rconConnected").value(false))
                .andExpect(jsonPath("$.rconPort").value(25575))
                .andExpect(jsonPath("$.agentConnected").value(false))
                .andExpect(jsonPath("$.agentId").value("agent-1"))
                .andExpect(jsonPath("$.rconPasswordConfigured").value(true))
                .andExpect(jsonPath("$.eulaAcceptedAt").value(123456))
                .andExpect(jsonPath("$.defaults.memoryMb").value(2048))
                .andExpect(jsonPath("$.defaults.serverPort").value(25565))
                .andExpect(jsonPath("$.javaRuntimes[0].path").value("/jdk21/bin/java"))
                .andExpect(jsonPath("$.activeJob").doesNotExist())
                .andReturn()

            val body = result.response.contentAsString
            assertFalse(body.contains(rconPassword), "状态响应不得包含 RCON 密码明文")
            assertFalse(body.contains(agentToken), "状态响应不得包含 Agent token 明文")
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `disabled mode returns enabled false and forbids write operations`(@TempDir tempDir: Path) {
        val (controller, service) = buildController(tempDir, enabled = false)
        try {
            val mvc = mockMvc(controller)
            mvc.perform(get("/api/setup/status"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.enabled").value(false))

            mvc.perform(
                post("/api/setup/selfhost/download")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"version":"1.21.1","serverDir":"${tempDir.resolve("server")}"}"""),
            )
                .andExpect(status().isForbidden)
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.message").isString)

            mvc.perform(post("/api/minecraft/server/start"))
                .andExpect(status().isForbidden)
                .andExpect(jsonPath("$.status").value("error"))

            mvc.perform(post("/api/setup/eula/agree"))
                .andExpect(status().isForbidden)
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `setup java runtimes endpoint exposes detected runtimes for selection`(@TempDir tempDir: Path) {
        val (controller, service) = buildController(tempDir, enabled = true)
        try {
            mockMvc(controller).perform(get("/api/setup/java/runtimes").param("refresh", "true"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.runtimes[0].path").value("/jdk21/bin/java"))
                .andExpect(jsonPath("$.runtimes[0].majorVersion").value(21))
                .andExpect(jsonPath("$.runtimes[0].version").value("21.0.2"))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `paper versions and builds expose desktop contract fields`(@TempDir tempDir: Path) {
        val (controller, service) = buildController(tempDir, enabled = true)
        try {
            val mvc = mockMvc(controller)
            mvc.perform(get("/api/setup/paper/versions"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.versions[0].version").value("1.21.1"))
                .andExpect(jsonPath("$.versions[0].latestBuild").value(133))
                .andExpect(jsonPath("$.versions[0].channel").value("STABLE"))
                .andExpect(jsonPath("$.versions[0].javaMinimum").value(21))
                .andExpect(jsonPath("$.versions[0].recommended").value(true))
                .andExpect(jsonPath("$.versions[0].compatibleWithSelectedJava").value(true))
                .andExpect(jsonPath("$.versions[1].compatibleWithSelectedJava").value(true)) // 自动托管 Java 默认开启，允许选择更高 Java 版本
                .andExpect(jsonPath("$.javaRuntimes[0].path").value("/jdk21/bin/java"))
                .andExpect(jsonPath("$.selectedJava.path").value("/jdk21/bin/java"))

            mvc.perform(get("/api/setup/paper/versions/1.21.1/builds"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.builds[0].id").value(133))
                .andExpect(jsonPath("$.builds[0].name").value("paper-1.21.1-133.jar"))
                .andExpect(jsonPath("$.builds[0].sizeBytes").value(49394394))
                .andExpect(jsonPath("$.builds[0].sha256").value("a".repeat(64)))
                .andExpect(jsonPath("$.recommendedBuildId").value(133))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `validation errors and state conflicts use status error json`(@TempDir tempDir: Path) {
        val (controller, service) = buildController(tempDir, enabled = true)
        try {
            val mvc = mockMvc(controller)
            mvc.perform(
                post("/api/setup/selfhost/download")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"serverDir":"/tmp/x"}"""),
            )
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.status").value("error"))

            mvc.perform(post("/api/setup/eula/agree"))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.message").isString)

            mvc.perform(post("/api/minecraft/server/start"))
                .andExpect(status().isConflict)

            mvc.perform(post("/api/setup/eula/decline"))
                .andExpect(status().isConflict)

            mvc.perform(get("/api/minecraft/server/status"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.enabled").value(true))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `download request accepts platform and loader fields`(@TempDir tempDir: Path) {
        val (controller, service) = buildController(tempDir, enabled = true)
        try {
            mockMvc(controller).perform(
                post("/api/setup/selfhost/download")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """{"platform":"UNKNOWN","gameVersion":"1.21.1","serverDir":"${tempDir.resolve("server")}"}""",
                    ),
            )
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.message").isString)
        } finally {
            service.shutdown()
        }
    }
}
