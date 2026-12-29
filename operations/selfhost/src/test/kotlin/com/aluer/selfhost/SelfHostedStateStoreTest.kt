package com.aluer.selfhost

import com.aluer.protocol.setup.SetupPhases
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

class SelfHostedStateStoreTest {

    @Test
    fun `save load roundtrip writes 0600 file and 0700 directory`(@TempDir tempDir: Path) {
        val stateFile = tempDir.resolve(".aluer/selfhost.json")
        val store = SelfHostedStateStore(stateFile)
        val state = SelfHostedState(
            phase = SetupPhases.EULA_PENDING,
            paperVersion = "1.21.1",
            paperBuild = 133,
            paperChannel = "STABLE",
            jarName = "paper-1.21.1-133.jar",
            paperSha256 = "a".repeat(64),
            serverDir = "/tmp/mc-server",
            javaPath = "/usr/lib/jvm/java-21-openjdk/bin/java",
            memoryMb = 4096,
            serverPort = 25565,
            rconHost = "127.0.0.1",
            rconPort = 25575,
            rconPassword = "rcon-secret",
            agentId = "agent-uuid",
            agentToken = "agent-secret",
            eulaAcceptedAt = 1234L,
            autoStart = false,
            lastError = null,
            createdAt = 100L,
            updatedAt = 200L,
        )

        assertNull(store.load())
        store.save(state)
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals(state, loaded)

        val filePerms = Files.getPosixFilePermissions(stateFile)
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), filePerms)
        val dirPerms = Files.getPosixFilePermissions(stateFile.parent)
        assertEquals(
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            ),
            dirPerms,
        )
        // 无残留临时文件
        Files.list(stateFile.parent).use { stream ->
            assertEquals(1, stream.count())
        }
    }

    @Test
    fun `corrupt state file is backed up and load returns null`(@TempDir tempDir: Path) {
        val stateFile = tempDir.resolve("selfhost.json")
        Files.writeString(stateFile, "{broken json")
        val store = SelfHostedStateStore(stateFile, clock = { 777L })

        assertNull(store.load())
        assertFalse(Files.exists(stateFile))
        val backup = tempDir.resolve("selfhost.json.corrupt-777")
        assertTrue(Files.isRegularFile(backup))
        assertEquals("{broken json", Files.readString(backup))
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            Files.getPosixFilePermissions(backup),
        )
    }

    @Test
    fun `newer schema version is rejected with backup`(@TempDir tempDir: Path) {
        val stateFile = tempDir.resolve("selfhost.json")
        val store = SelfHostedStateStore(stateFile, clock = { 888L })
        store.save(SelfHostedState(schemaVersion = SelfHostedStateStore.CURRENT_SCHEMA_VERSION + 1, phase = SetupPhases.READY))
        assertNull(store.load())
        assertTrue(Files.isRegularFile(tempDir.resolve("selfhost.json.corrupt-888")))
    }

    @Test
    fun `default path honors system property override`() {
        val previous = System.getProperty(SelfHostedStateStore.STATE_PROPERTY)
        try {
            System.setProperty(SelfHostedStateStore.STATE_PROPERTY, "/tmp/custom-selfhost-state.json")
            assertEquals(Path.of("/tmp/custom-selfhost-state.json"), SelfHostedStateStore.defaultPath())
            System.clearProperty(SelfHostedStateStore.STATE_PROPERTY)
            assertTrue(SelfHostedStateStore.defaultPath().endsWith(Path.of("selfhost.json")))
            assertTrue(SelfHostedStateStore.defaultPath().startsWith(com.aluer.paths.AluerPaths.dataDirPath()))
        } finally {
            if (previous == null) System.clearProperty(SelfHostedStateStore.STATE_PROPERTY)
            else System.setProperty(SelfHostedStateStore.STATE_PROPERTY, previous)
        }
    }
}
