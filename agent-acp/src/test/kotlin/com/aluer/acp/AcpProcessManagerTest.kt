package com.aluer.acp

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/**
 * AcpProcessManager 测试：可执行文件检测（不存在/目录/无权限/自定义 PATH）、
 * 启动/停止/重启生命周期与错误信息清晰度。
 */
class AcpProcessManagerTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `start fails clearly for missing command directory or non executable`() {
        val missing = runCatching {
            AcpProcessManager(AcpProcessConfig(command = tempDir.resolve("no-such-binary").toString())).start()
        }.exceptionOrNull()
        assertInstanceOf(AcpProcessStartException::class.java, missing)
        assertTrue(missing!!.message!!.contains("找不到 ACP Agent 可执行文件"), "错误信息: ${missing.message}")

        val notInPath = runCatching {
            AcpProcessManager(AcpProcessConfig(command = "definitely-not-a-real-command-aluer")).start()
        }.exceptionOrNull()
        assertInstanceOf(AcpProcessStartException::class.java, notInPath)
        assertTrue(notInPath!!.message!!.contains("PATH"), "错误信息: ${notInPath.message}")

        val dirAsCommand = runCatching {
            AcpProcessManager(AcpProcessConfig(command = tempDir.toString())).start()
        }.exceptionOrNull()
        assertInstanceOf(AcpProcessStartException::class.java, dirAsCommand)
        assertTrue(dirAsCommand!!.message!!.contains("目录"), "错误信息: ${dirAsCommand.message}")

        val nonExecutable = tempDir.resolve("not-exec.sh")
        Files.writeString(nonExecutable, "#!/bin/sh\nexit 0\n")
        Files.setPosixFilePermissions(nonExecutable, PosixFilePermissions.fromString("rw-r--r--"))
        val noExec = runCatching {
            AcpProcessManager(AcpProcessConfig(command = nonExecutable.toString())).start()
        }.exceptionOrNull()
        assertInstanceOf(AcpProcessStartException::class.java, noExec)
        assertTrue(noExec!!.message!!.contains("执行权限"), "错误信息: ${noExec.message}")

        val missingCwd = runCatching {
            AcpProcessManager(
                AcpProcessConfig(command = "/bin/sh", args = listOf("-c", "true"), cwd = tempDir.resolve("missing"))
            ).start()
        }.exceptionOrNull()
        assertInstanceOf(AcpProcessStartException::class.java, missingCwd)
        assertTrue(missingCwd!!.message!!.contains("工作目录不存在"), "错误信息: ${missingCwd.message}")
    }

    @Test
    fun `start stop and restart manage process lifecycle`() = runBlocking {
        val manager = AcpProcessManager(
            AcpProcessConfig(command = "/bin/sh", args = listOf("-c", "sleep 30"), cwd = tempDir)
        )
        try {
            val first = manager.start()
            assertTrue(first.isAlive)
            assertTrue(manager.isRunning)
            assertNotNull(manager.pid())
            // 幂等启动应返回同一进程
            assertEquals(first, manager.start())

            val firstPid = first.pid()
            manager.stop(gracefulTimeout = 100.milliseconds)
            assertFalse(manager.isRunning)
            assertFalse(first.isAlive)
            assertTrue(first.waitFor(2, TimeUnit.SECONDS))

            val second = manager.restart(gracefulTimeout = 100.milliseconds)
            assertTrue(second.isAlive)
            assertTrue(manager.isRunning)
            assertNotEquals(firstPid, second.pid())
            manager.stop(gracefulTimeout = 100.milliseconds)
            assertFalse(second.isAlive)
        } finally {
            manager.stop(gracefulTimeout = 100.milliseconds)
        }
    }

    @Test
    fun `custom PATH and environment are used to resolve command`() = runBlocking {
        val binDir = Files.createDirectory(tempDir.resolve("bin"))
        val tool = binDir.resolve("mytool")
        Files.writeString(tool, "#!/bin/sh\nsleep 30\n")
        Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("rwxr-xr-x"))
        val manager = AcpProcessManager(
            AcpProcessConfig(
                command = "mytool",
                cwd = tempDir,
                env = mapOf("PATH" to binDir.toString(), "CUSTOM_FLAG" to "1"),
                inheritEnvironment = false
            )
        )
        try {
            val process = manager.start()
            assertTrue(process.isAlive)
            manager.stop(gracefulTimeout = 100.milliseconds)
            assertFalse(process.isAlive)
        } finally {
            manager.stop(gracefulTimeout = 100.milliseconds)
        }
    }
}
