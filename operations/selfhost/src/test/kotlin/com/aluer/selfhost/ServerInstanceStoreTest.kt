package com.aluer.selfhost

import com.aluer.protocol.setup.SetupPhases
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ServerInstanceStoreTest {
    @Test
    fun `creates persists and reloads multiple instances with unique ports and directories`(@TempDir temp: Path) {
        val data = temp.resolve("data")
        val serverRoot = temp.resolve("server")
        val store = ServerInstanceStore(
            path = data.resolve("state/instances.json"),
            serverRoot = serverRoot,
            legacyStateFile = data.resolve("selfhost.json"),
        )
        val defaultInstance = store.ensureDefaultInstance()
        assertEquals("default", defaultInstance.id)
        assertEquals(serverRoot.resolve("default").toAbsolutePath().normalize().toString(), defaultInstance.state.serverDir)

        val second = store.create(name = "Lobby 2", memoryMb = 1024)
        assertEquals("lobby-2", second.id)
        assertEquals(serverRoot.resolve("lobby-2").toAbsolutePath().normalize().toString(), second.state.serverDir)
        assertTrue(second.state.serverPort != defaultInstance.state.serverPort)
        assertTrue(second.state.rconPort != defaultInstance.state.rconPort)

        val reloaded = ServerInstanceStore(
            path = data.resolve("state/instances.json"),
            serverRoot = serverRoot,
            legacyStateFile = data.resolve("selfhost.json"),
        )
        assertEquals(2, reloaded.list().size)
        assertEquals("Lobby 2", reloaded.get("lobby-2")?.name)
        assertNotNull(reloaded.get("lobby-2"))
        assertEquals("default", reloaded.defaultInstanceId())
    }

    @Test
    fun `migrates legacy single instance state to default instance`(@TempDir temp: Path) {
        val data = temp.resolve("data")
        val serverRoot = temp.resolve("server")
        Files.createDirectories(data)
        val legacyState = SelfHostedState(
            phase = SetupPhases.READY,
            paperVersion = "1.21.1",
            serverDir = serverRoot.resolve("legacy").toString(),
            serverPort = 25570,
            rconPort = 25580,
            agentId = "agent-1",
            agentToken = "token-1",
            rconPassword = "rcon-1",
        )
        val legacyPath = data.resolve("selfhost.json")
        SelfHostedStateStore(legacyPath).save(legacyState)

        val store = ServerInstanceStore(
            path = data.resolve("state/instances.json"),
            serverRoot = serverRoot,
            legacyStateFile = legacyPath,
        )
        val instance = store.ensureDefaultInstance()
        assertEquals(SetupPhases.READY, instance.state.phase)
        assertEquals("1.21.1", instance.state.paperVersion)
        assertEquals(serverRoot.resolve("legacy").toString(), instance.state.serverDir)
        assertEquals("default", store.findByAgentId("agent-1")?.id)
        assertTrue(Files.isRegularFile(data.resolve("selfhost.json.migrated")))
    }

    @Test
    fun `state repository writes back into instance registry and enforces port uniqueness`(@TempDir temp: Path) {
        val data = temp.resolve("data")
        val store = ServerInstanceStore(
            path = data.resolve("state/instances.json"),
            serverRoot = temp.resolve("server"),
            legacyStateFile = data.resolve("selfhost.json"),
        )
        val default = store.ensureDefaultInstance()
        store.stateRepository("default").save(default.state.copy(phase = SetupPhases.STOPPED, paperVersion = "1.21.8"))
        assertEquals(SetupPhases.STOPPED, store.get("default")?.state?.phase)
        assertEquals("1.21.8", store.get("default")?.state?.paperVersion)

        val created = store.create(name = "Lobby", serverPort = 25566, rconPort = 25666)
        assertEquals(25566, created.state.serverPort)
        assertEquals(25666, created.state.rconPort)
        val duplicate = runCatching { store.create(name = "Duplicate", serverPort = 25566, rconPort = 25700) }.exceptionOrNull()
        assertTrue(duplicate is IllegalArgumentException)
        val conflict = runCatching { store.validatePorts(25566, 25600, excludeId = "duplicate") }.exceptionOrNull()
        assertTrue(conflict is IllegalArgumentException)
        val samePorts = runCatching { store.create(name = "Same", serverPort = 25701, rconPort = 25701) }.exceptionOrNull()
        assertTrue(samePorts is IllegalArgumentException)
    }
}
