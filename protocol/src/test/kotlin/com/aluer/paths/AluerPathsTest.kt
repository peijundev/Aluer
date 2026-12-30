package com.aluer.paths

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AluerPathsTest {
    @Test
    fun `base dir prefers explicit home then jar directory then working dir`() {
        val fromHome = AluerPaths.resolveAluerBaseDir(
            configuredHome = "/srv/aluer",
            jarPath = Path.of("/opt/aluer/serverguard.jar"),
            workingDir = Path.of("/work"),
            isWritable = { true },
            userHome = Path.of("/home/user"),
        )
        assertEquals(Path.of("/srv/aluer"), fromHome)

        val fromJar = AluerPaths.resolveAluerBaseDir(
            configuredHome = null,
            jarPath = Path.of("/opt/aluer/serverguard.jar"),
            workingDir = Path.of("/work"),
            isWritable = { true },
            userHome = Path.of("/home/user"),
        )
        assertEquals(Path.of("/opt/aluer"), fromJar)

        val fromWorking = AluerPaths.resolveAluerBaseDir(
            configuredHome = null,
            jarPath = null,
            workingDir = Path.of("/work"),
            isWritable = { true },
            userHome = Path.of("/home/user"),
        )
        assertEquals(Path.of("/work"), fromWorking)
    }

    @Test
    fun `data and server layout stays under aluer directory`(@TempDir base: Path) {
        assertEquals(base.resolve("data").toAbsolutePath().normalize(), AluerPaths.dataDirFor(base))
        assertEquals(base.resolve("server").toAbsolutePath().normalize(), AluerPaths.serverRoot(base))
        assertEquals(base.resolve("server/lobby").toAbsolutePath().normalize(), AluerPaths.instanceDir("lobby", base))
        assertEquals(base.resolve("tools").toAbsolutePath().normalize(), AluerPaths.toolsDir(base))
        assertEquals(base.resolve("data/logs").toAbsolutePath().normalize(), AluerPaths.logsDir(base.resolve("data")))
        assertEquals(base.resolve("data/java").toAbsolutePath().normalize(), AluerPaths.managedJavaRoot(base.resolve("data")))
        assertEquals(base.resolve("data/npm-cache").toAbsolutePath().normalize(), AluerPaths.npmCacheDir(base.resolve("data")))
        assertFalse(AluerPaths.instanceDir("lobby", base).startsWith(AluerPaths.defaultUserHome() ?: base))
    }

    @Test
    fun `invalid instance id is rejected`() {
        val error = runCatching { AluerPaths.instanceDir("../escape") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `writable check accepts existing dir and missing child of writable parent`(@TempDir tempDir: Path) {
        assertTrue(AluerPaths.isWritableLocation(tempDir))
        assertTrue(AluerPaths.isWritableLocation(tempDir.resolve("not-created/data")))
        Files.createDirectory(tempDir.resolve("child"))
        assertTrue(AluerPaths.isWritableLocation(tempDir.resolve("child")))
    }
}
