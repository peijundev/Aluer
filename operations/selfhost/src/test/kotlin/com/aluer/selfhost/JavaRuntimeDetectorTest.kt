package com.aluer.selfhost

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JavaRuntimeDetectorTest {

    @Test
    fun `parseMajorVersion handles legacy and modern version strings`() {
        assertEquals(8, JavaRuntimeDetector.parseMajorVersion("1.8.0_402"))
        assertEquals(17, JavaRuntimeDetector.parseMajorVersion("17.0.12"))
        assertEquals(21, JavaRuntimeDetector.parseMajorVersion("\"21.0.5\""))
        assertEquals(25, JavaRuntimeDetector.parseMajorVersion("25-ea"))
    }

    @Test
    fun `detect returns usable system Java runtimes including the current JVM`() {
        val runtimes = JavaRuntimeDetector.detect()
        assertTrue(runtimes.isNotEmpty(), "应至少检测到当前 JVM")
        assertTrue(runtimes.all { it.majorVersion > 0 && it.path.isNotBlank() })
        val executable = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "java.exe" else "java"
        val current = runCatching {
            java.nio.file.Path.of(System.getProperty("java.home"), "bin", executable).toRealPath().toString()
        }.getOrNull()
        if (current != null) {
            assertTrue(
                runtimes.any { runtime ->
                    runCatching { java.nio.file.Path.of(runtime.path).toRealPath().toString() == current }.getOrDefault(false)
                },
                "当前 JVM 应出现在检测结果中",
            )
        }
        assertNotNull(runtimes.first().vendor)
    }
}
