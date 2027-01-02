package com.aluer.desktop.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class DesktopEntrypointTest {
    @Test
    fun `desktop args prepend gui without duplicating it`() {
        assertEquals(
            listOf("--gui", "--remote"),
            DesktopEntrypoint.desktopArgs(arrayOf("--remote")).toList(),
        )
        assertEquals(
            listOf("--gui", "--token=a"),
            DesktopEntrypoint.desktopArgs(arrayOf("--gui", "--token=a")).toList(),
        )
    }

    @Test
    fun `same data directory rejects a second desktop instance until released`(@TempDir dataDir: Path) {
        DesktopInstanceLock.releaseForTest()
        try {
            assertTrue(DesktopInstanceLock.acquire(dataDir) is DesktopInstanceLock.Result.Acquired)
            assertTrue(DesktopInstanceLock.acquire(dataDir) is DesktopInstanceLock.Result.AlreadyRunning)

            DesktopInstanceLock.releaseForTest()
            assertTrue(DesktopInstanceLock.acquire(dataDir) is DesktopInstanceLock.Result.Acquired)

            DesktopInstanceLock.releaseForTest()
            assertTrue(DesktopInstanceLock.acquire(dataDir.resolve("other")) is DesktopInstanceLock.Result.Acquired)
        } finally {
            DesktopInstanceLock.releaseForTest()
        }
    }
}
