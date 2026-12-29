package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ServerRuntimeHelpersTest {
    @Test
    fun `jvm flag validation allows only safe jvm arguments and builds ordered command`() {
        val flags = MinecraftServerProcessManager.validateJvmFlags(
            listOf("-XX:+UseG1GC", "-XX:MaxGCPauseMillis=200", "-Dfile.encoding=UTF-8", "-Xss2m"),
        )
        assertEquals(4, flags.size)
        val command = MinecraftServerProcessManager.buildLaunchCommand("/jdk/bin/java", 2048, "paper.jar", flags)
        assertEquals(listOf("/jdk/bin/java", "-Xms2048M", "-Xmx2048M") + flags + listOf("-jar", "paper.jar", "nogui"), command)
        assertThrows(SetupException::class.java) { MinecraftServerProcessManager.validateJvmFlags(listOf("-jar")) }
        assertThrows(SetupException::class.java) { MinecraftServerProcessManager.validateJvmFlags(listOf("-XX:+UseG1GC\nrm -rf /")) }
        assertThrows(SetupException::class.java) { MinecraftServerProcessManager.validateJvmFlags(listOf("-XX:+UseG1GC;rm")) }
    }

    @Test
    fun `parses player list output across paper formats`() {
        val standard = ServerInstanceManager.parsePlayerList("There are 2 of a max of 20 players online: Steve, Alex")
        assertTrue(standard.available)
        assertEquals(2, standard.count)
        assertEquals(20, standard.max)
        assertEquals(listOf("Steve", "Alex"), standard.players)
        assertEquals(listOf("Steve", "Alex"), ServerInstanceManager.parsePlayerList("There are 2 of a max of 20 players online: Steve, Alex").players)
        val compact = ServerInstanceManager.parsePlayerList("There are 1/10 players online: Notch")
        assertTrue(compact.available)
        assertEquals(1, compact.count)
        assertEquals(10, compact.max)
        assertEquals(listOf("Notch"), compact.players)
        val invalid = ServerInstanceManager.parsePlayerList("Something unexpected")
        assertTrue(!invalid.available)
        assertEquals("Something unexpected", invalid.raw)
    }

    @Test
    fun `manager creates lists updates rejects old versions and deletes instances`(@TempDir temp: Path) {
        val store = ServerInstanceStore(
            path = temp.resolve("data/state/instances.json"),
            serverRoot = temp.resolve("server"),
            legacyStateFile = temp.resolve("data/selfhost.json"),
        )
        val deployConfig = ServerGuardConfig()
        val manager = ServerInstanceManager(
            store = store,
            config = ServerGuardConfig().also { it.selfhost.setEnabled(true) },
            paperApiClient = PaperApiClient(apiBaseUrl = "http://127.0.0.1:1/v3"),
            downloadService = PaperDownloadService(),
            eulaService = EulaService(cacheDir = temp.resolve("cache")),
            serverPropertiesStore = ServerPropertiesStore(),
            pluginProvisioner = AgentPluginProvisioner(AgentDeployService(deployConfig)),
            logPublisher = {},
        )
        val created = manager.createInstance(
            com.aluer.protocol.server.ServerCreateInstanceRequest(name = "Lobby", memoryMb = 1024, serverPort = 26001, rconPort = 26011),
        )
        assertEquals("lobby", created.id)
        assertEquals(temp.resolve("server/lobby").toAbsolutePath().normalize().toString(), created.state.serverDir)
        val dtos = manager.listDtos()
        assertTrue(dtos.any { it.id == "lobby" && it.phase == "NOT_CONFIGURED" && it.serverPort == 26001 })
        val updated = manager.updateInstance("lobby", com.aluer.protocol.server.ServerUpdateInstanceRequest(memoryMb = 1536, autoStart = false))
        assertEquals(1536, updated.state.memoryMb)
        assertEquals(false, updated.state.autoStart)
        val dtoAfterUpdate = manager.instanceDto(manager.getInstance("lobby")!!)
        assertEquals(1536, dtoAfterUpdate.memoryMb)
        assertEquals(false, dtoAfterUpdate.autoStart)

        val oldVersion = assertThrows(SetupValidationException::class.java) {
            manager.startDownload("lobby", com.aluer.protocol.server.ServerDownloadRequest(version = "1.16.5"))
        }
        assertTrue(oldVersion.message.orEmpty().contains("1.17"))
        assertTrue(manager.deleteInstance("lobby", deleteFiles = false))
        assertEquals(null, store.get("lobby"))
        assertNotNull(manager.ensureDefaultInstance())
    }
}
