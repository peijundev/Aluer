package com.aluer.acp

import com.aluer.protocol.acp.AcpEnvVariable
import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.TerminalCreateParams
import com.aluer.protocol.acp.TerminalKillParams
import com.aluer.protocol.acp.TerminalOutputParams
import com.aluer.protocol.acp.TerminalReleaseParams
import com.aluer.protocol.acp.TerminalWaitForExitParams
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * TerminalHandler 测试：验证终端创建/等待退出/输出/终止/释放、沙箱 cwd 限制、
 * 输出截断、会话隔离与资源清理。
 */
class TerminalHandlerTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `create wait output and release lifecycle`() = runBlocking {
        val root = Files.createDirectory(tempDir.resolve("workspace"))
        val handler = TerminalHandler(PathSandbox(root))
        try {
            val created = handler.create(
                TerminalCreateParams(
                    sessionId = "s1",
                    command = "/bin/sh",
                    args = listOf("-c", "printf terminal-ok"),
                    cwd = root.toString()
                )
            )
            assertEquals(1, handler.activeTerminalCount())
            val wait = handler.waitForExit(
                TerminalWaitForExitParams(sessionId = "s1", terminalId = created.terminalId),
                timeout = 5.seconds
            )
            assertEquals(0, wait.exitCode)
            assertEquals(0, wait.resolvedExitStatus()!!.exitCode)

            val output = handler.output(TerminalOutputParams(sessionId = "s1", terminalId = created.terminalId))
            assertEquals("terminal-ok", output.output)
            assertFalse(output.truncated)
            assertEquals(0, output.exitStatus!!.exitCode)

            handler.release(TerminalReleaseParams(sessionId = "s1", terminalId = created.terminalId))
            assertEquals(0, handler.activeTerminalCount())
            val afterRelease = runCatching {
                handler.output(TerminalOutputParams(sessionId = "s1", terminalId = created.terminalId))
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, afterRelease)
            assertEquals(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, (afterRelease as JsonRpcException).code)
        } finally {
            handler.close()
        }
    }

    @Test
    fun `kill terminates running process and wait returns exit status`() = runBlocking {
        val root = Files.createDirectory(tempDir.resolve("workspace"))
        val handler = TerminalHandler(PathSandbox(root))
        try {
            val created = handler.create(
                TerminalCreateParams(sessionId = "s1", command = "sleep", args = listOf("30"), cwd = root.toString())
            )
            delay(150)
            handler.kill(TerminalKillParams(sessionId = "s1", terminalId = created.terminalId))
            val wait = handler.waitForExit(
                TerminalWaitForExitParams(sessionId = "s1", terminalId = created.terminalId),
                timeout = 5.seconds
            )
            assertNotNull(wait.resolvedExitStatus())
            assertNotNull(wait.resolvedExitStatus()!!.exitCode)
            handler.release(TerminalReleaseParams(sessionId = "s1", terminalId = created.terminalId))
            assertEquals(0, handler.activeTerminalCount())
        } finally {
            handler.close()
        }
    }

    @Test
    fun `cwd outside sandbox and invalid commands are rejected`() = runBlocking {
        val root = Files.createDirectory(tempDir.resolve("workspace"))
        Files.createDirectory(tempDir.resolve("outside"))
        val handler = TerminalHandler(PathSandbox(root))
        try {
            val escape = runCatching {
                handler.create(
                    TerminalCreateParams(sessionId = "s1", command = "/bin/sh", args = listOf("-c", "true"), cwd = "../outside")
                )
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, escape)
            assertEquals(JsonRpcErrorCodes.FS_ACCESS_DENIED, (escape as JsonRpcException).code)

            val blank = runCatching {
                handler.create(TerminalCreateParams(sessionId = "s1", command = "   "))
            }.exceptionOrNull()
            assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, (blank as JsonRpcException).code)

            val missing = runCatching {
                handler.create(
                    TerminalCreateParams(sessionId = "s1", command = "/no/such/executable", cwd = root.toString())
                )
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, missing)
            assertEquals(JsonRpcErrorCodes.SERVER_ERROR, (missing as JsonRpcException).code)
            assertEquals(0, handler.activeTerminalCount())
        } finally {
            handler.close()
        }
    }

    @Test
    fun `output is truncated at configured limit and env is passed`() = runBlocking {
        val root = Files.createDirectory(tempDir.resolve("workspace"))
        val handler = TerminalHandler(PathSandbox(root), maxOutputBytes = 5)
        try {
            val created = handler.create(
                TerminalCreateParams(
                    sessionId = "s1",
                    command = "/bin/sh",
                    args = listOf("-c", "printf 0123456789"),
                    cwd = root.toString()
                )
            )
            handler.waitForExit(
                TerminalWaitForExitParams(sessionId = "s1", terminalId = created.terminalId),
                timeout = 5.seconds
            )
            val output = handler.output(TerminalOutputParams(sessionId = "s1", terminalId = created.terminalId))
            assertEquals("01234", output.output)
            assertTrue(output.truncated)
            handler.release(TerminalReleaseParams(sessionId = "s1", terminalId = created.terminalId))

            val envTerminal = handler.create(
                TerminalCreateParams(
                    sessionId = "s1",
                    command = "/bin/sh",
                    args = listOf("-c", "printf %s \"\$FOO\""),
                    cwd = root.toString(),
                    env = listOf(AcpEnvVariable("FOO", "bar"))
                )
            )
            handler.waitForExit(
                TerminalWaitForExitParams(sessionId = "s1", terminalId = envTerminal.terminalId),
                timeout = 5.seconds
            )
            val envOutput = handler.output(TerminalOutputParams(sessionId = "s1", terminalId = envTerminal.terminalId))
            assertEquals("bar", envOutput.output)
            handler.release(TerminalReleaseParams(sessionId = "s1", terminalId = envTerminal.terminalId))
        } finally {
            handler.close()
        }
    }

    @Test
    fun `terminal ids are isolated by session and wait timeout is reported`() = runBlocking {
        val root = Files.createDirectory(tempDir.resolve("workspace"))
        val handler = TerminalHandler(PathSandbox(root))
        try {
            val created = handler.create(
                TerminalCreateParams(sessionId = "session-a", command = "sleep", args = listOf("30"), cwd = root.toString())
            )
            val wrongOutput = runCatching {
                handler.output(TerminalOutputParams(sessionId = "session-b", terminalId = created.terminalId))
            }.exceptionOrNull()
            assertEquals(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, (wrongOutput as JsonRpcException).code)

            val wrongRelease = runCatching {
                handler.release(TerminalReleaseParams(sessionId = "session-b", terminalId = created.terminalId))
            }.exceptionOrNull()
            assertEquals(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, (wrongRelease as JsonRpcException).code)
            assertEquals(1, handler.activeTerminalCount())

            val timeout = runCatching {
                handler.waitForExit(
                    TerminalWaitForExitParams(sessionId = "session-a", terminalId = created.terminalId),
                    timeout = 100.milliseconds
                )
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, timeout)
            assertEquals(JsonRpcErrorCodes.SERVER_ERROR, (timeout as JsonRpcException).code)

            handler.close()
            assertEquals(0, handler.activeTerminalCount())
        } finally {
            handler.close()
        }
    }
}
