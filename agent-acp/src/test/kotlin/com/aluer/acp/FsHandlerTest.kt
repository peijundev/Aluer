package com.aluer.acp

import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.ReadTextFileParams
import com.aluer.protocol.acp.WriteTextFileParams
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * FsHandler 测试：验证 fs/read_text_file 与 fs/write_text_file 的正常读写，
 * 以及沙箱违规/IO 失败映射为明确的 JSON-RPC 错误码。
 */
class FsHandlerTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `fs handler reads writes and maps sandbox errors to json rpc codes`() = runBlocking {
        val root = Files.createDirectory(tempDir.resolve("workspace"))
        Files.createDirectories(tempDir.resolve("outside"))
        Files.writeString(tempDir.resolve("outside/secret.txt"), "secret")
        Files.writeString(root.resolve("probe.txt"), "hello fs")
        val handler = FsHandler(PathSandbox(root, maxFileSizeBytes = 32))

        val read = handler.readTextFile(ReadTextFileParams(sessionId = "s1", path = "probe.txt"))
        assertEquals("hello fs", read.content)

        val lineRead = handler.readTextFile(ReadTextFileParams(sessionId = "s1", path = root.resolve("probe.txt").toString()))
        assertEquals("hello fs", lineRead.content)

        val write = handler.writeTextFile(
            WriteTextFileParams(sessionId = "s1", path = "sub/out.txt", content = "written")
        )
        assertEquals("written", Files.readString(root.resolve("sub/out.txt")))
        assertEquals(null, write.meta)

        val traversal = runCatching {
            handler.readTextFile(ReadTextFileParams(sessionId = "s1", path = "../outside/secret.txt"))
        }.exceptionOrNull()
        assertInstanceOf(JsonRpcException::class.java, traversal)
        assertEquals(JsonRpcErrorCodes.FS_ACCESS_DENIED, (traversal as JsonRpcException).code)

        val missing = runCatching {
            handler.readTextFile(ReadTextFileParams(sessionId = "s1", path = "does-not-exist.txt"))
        }.exceptionOrNull()
        assertInstanceOf(JsonRpcException::class.java, missing)
        assertEquals(JsonRpcErrorCodes.FS_IO_ERROR, (missing as JsonRpcException).code)

        val writeOutside = runCatching {
            handler.writeTextFile(
                WriteTextFileParams(sessionId = "s1", path = "../outside/bad.txt", content = "bad")
            )
        }.exceptionOrNull()
        assertInstanceOf(JsonRpcException::class.java, writeOutside)
        assertEquals(JsonRpcErrorCodes.FS_ACCESS_DENIED, (writeOutside as JsonRpcException).code)
        assertEquals(false, Files.exists(tempDir.resolve("outside/bad.txt")))

        val tooLarge = runCatching {
            handler.writeTextFile(
                WriteTextFileParams(sessionId = "s1", path = "large.txt", content = "x".repeat(33))
            )
        }.exceptionOrNull()
        assertInstanceOf(JsonRpcException::class.java, tooLarge)
        assertEquals(JsonRpcErrorCodes.FS_ACCESS_DENIED, (tooLarge as JsonRpcException).code)
    }
}
