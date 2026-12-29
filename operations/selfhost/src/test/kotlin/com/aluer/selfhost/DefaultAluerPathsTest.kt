package com.aluer.selfhost

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class DefaultAluerPathsTest {
    @Test
    fun `运行 JAR 时默认实例目录位于 JAR 同级的 server 目录`() {
        val base = DefaultAluerPaths.resolveAluerBaseDir(
            configuredHome = null,
            jarPath = Path.of("/opt/serverguard/serverguard.jar"),
            workingDir = Path.of("/some/other/cwd"),
            isWritable = { true },
            userHome = Path.of("/home/tester"),
        )
        assertEquals(Path.of("/opt/serverguard"), base)
        assertEquals("/opt/serverguard/server/default", DefaultAluerPaths.defaultServerDir(base))
    }

    @Test
    fun `IDE 开发无 JAR 时以工作目录为基准生成 server 目录`() {
        val base = DefaultAluerPaths.resolveAluerBaseDir(
            configuredHome = null,
            jarPath = null,
            workingDir = Path.of("/work/aluer"),
            isWritable = { true },
            userHome = Path.of("/home/tester"),
        )
        assertEquals(Path.of("/work/aluer"), base)
        assertEquals("/work/aluer/server/default", DefaultAluerPaths.defaultServerDir(base))
    }

    @Test
    fun `显式 aluer home 配置优先级最高`() {
        val base = DefaultAluerPaths.resolveAluerBaseDir(
            configuredHome = "/custom/aluer-home",
            jarPath = Path.of("/opt/serverguard/serverguard.jar"),
            workingDir = Path.of("/work/aluer"),
            isWritable = { true },
            userHome = Path.of("/home/tester"),
        )
        assertEquals(Path.of("/custom/aluer-home"), base)
    }

    @Test
    fun `基准目录不可写时依次回退到工作目录与用户目录`() {
        val fromWorking = DefaultAluerPaths.resolveAluerBaseDir(
            configuredHome = null,
            jarPath = Path.of("/opt/serverguard/serverguard.jar"),
            workingDir = Path.of("/work/aluer"),
            isWritable = { it == Path.of("/work/aluer") || it == Path.of("/home/tester") },
            userHome = Path.of("/home/tester"),
        )
        assertEquals(Path.of("/work/aluer"), fromWorking)

        val fromUserHome = DefaultAluerPaths.resolveAluerBaseDir(
            configuredHome = null,
            jarPath = Path.of("/usr/share/aluer/serverguard.jar"),
            workingDir = Path.of("/readonly"),
            isWritable = { it == Path.of("/home/tester") },
            userHome = Path.of("/home/tester"),
        )
        assertEquals(Path.of("/home/tester"), fromUserHome)
    }

    @Test
    fun `可写检查识别已有目录与可创建的父目录`(@TempDir tempDir: Path) {
        assertTrue(DefaultAluerPaths.isWritableLocation(tempDir))
        assertTrue(DefaultAluerPaths.isWritableLocation(tempDir.resolve("not-created-yet/aluer-server")))
        Files.createDirectory(tempDir.resolve("existing"))
        assertTrue(DefaultAluerPaths.isWritableLocation(tempDir.resolve("existing")))
    }
}
