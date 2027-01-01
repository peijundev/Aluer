package com.aluer.acp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/**
 * PathSandbox 安全边界测试：路径穿越、绝对路径越界、符号链接逃逸、文件大小限制、
 * 行切片读取与目录创建等行为必须全部按安全预期执行。
 */
class PathSandboxTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var root: Path
    private lateinit var outsideDir: Path
    private lateinit var sandbox: PathSandbox

    @BeforeEach
    fun setUp() {
        root = Files.createDirectory(tempDir.resolve("workspace"))
        outsideDir = Files.createDirectory(tempDir.resolve("outside"))
        sandbox = PathSandbox(root)
    }

    @Test
    fun `resolve normalizes paths inside workspace`() {
        val nested = sandbox.resolve("a/b.txt")
        assertEquals(root.resolve("a/b.txt").toAbsolutePath().normalize(), nested)
        val absolute = sandbox.resolve(root.resolve("a/../c.txt").toString())
        assertEquals(root.resolve("c.txt").toAbsolutePath().normalize(), absolute)
        assertTrue(sandbox.contains(nested))
    }

    @Test
    fun `resolve rejects traversal outside absolute paths and malformed input`() {
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("../outside.txt") }
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("a/../../outside.txt") }
        assertThrows(PathSandboxException::class.java) { sandbox.resolve(outsideDir.resolve("x.txt").toString()) }
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("/etc/passwd") }
        // 同前缀兄弟目录（workspace-evil）也必须被拒绝，不能只做字符串前缀比较
        val evilSibling = tempDir.resolve("workspace-evil")
        Files.createDirectory(evilSibling)
        assertThrows(PathSandboxException::class.java) { sandbox.resolve(evilSibling.resolve("f.txt").toString()) }
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("   ") }
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("bad\u0000name") }
    }

    @Test
    fun `resolve and write reject symlink escape`() {
        val secret = outsideDir.resolve("secret.txt")
        Files.writeString(secret, "secret")
        val linkToOutsideFile = root.resolve("link.txt")
        Files.createSymbolicLink(linkToOutsideFile, secret)
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("link.txt") }
        assertThrows(PathSandboxException::class.java) { sandbox.writeText("link.txt", "overwrite") }
        assertEquals("secret", Files.readString(secret), "越界软链接写入不得生效")

        val linkToOutsideDir = root.resolve("linkdir")
        Files.createSymbolicLink(linkToOutsideDir, outsideDir)
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("linkdir/new.txt") }
        assertThrows(PathSandboxException::class.java) { sandbox.writeText("linkdir/new.txt", "x") }
        assertTrue(Files.notExists(outsideDir.resolve("new.txt")))

        // 悬空软链接同样拒绝，避免写入时在外部创建目标文件
        val dangling = root.resolve("dangling.txt")
        Files.createSymbolicLink(dangling, outsideDir.resolve("will-be-created.txt"))
        assertThrows(PathSandboxException::class.java) { sandbox.resolve("dangling.txt") }
        assertThrows(PathSandboxException::class.java) { sandbox.writeText("dangling.txt", "x") }
        assertTrue(Files.notExists(outsideDir.resolve("will-be-created.txt")))
    }

    @Test
    fun `resolve rejects root replaced by symlink after construction`() {
        val lateRoot = tempDir.resolve("late-workspace")
        val lateSandbox = PathSandbox(lateRoot)
        val secret = outsideDir.resolve("secret.txt")
        Files.writeString(secret, "secret")

        Files.createSymbolicLink(lateRoot, outsideDir)

        assertThrows(PathSandboxException::class.java) { lateSandbox.resolve("secret.txt") }
        assertThrows(PathSandboxException::class.java) { lateSandbox.writeText("new.txt", "x") }
        assertTrue(Files.notExists(outsideDir.resolve("new.txt")))
    }

    @Test
    fun `resolve allows root created after construction`() {
        val lateRoot = tempDir.resolve("created-later")
        val lateSandbox = PathSandbox(lateRoot)

        Files.createDirectories(lateRoot)

        lateSandbox.writeText("a.txt", "ok")
        assertEquals("ok", Files.readString(lateRoot.resolve("a.txt")))
    }

    @Test
    fun `readText returns content and supports line limit slicing`() {
        val content = "l1\nl2\nl3\nl4"
        Files.writeString(root.resolve("lines.txt"), content)
        assertEquals(content, sandbox.readText("lines.txt"))
        assertEquals("l2\nl3", sandbox.readText("lines.txt", line = 2, limit = 2))
        assertEquals("l3\nl4", sandbox.readText("lines.txt", line = 3, limit = 10))
        assertEquals("", sandbox.readText("lines.txt", line = 10, limit = 2))
        assertEquals("", sandbox.readText("lines.txt", line = 2, limit = 0))
        assertThrows(PathSandboxException::class.java) { sandbox.readText("lines.txt", line = 0) }
        assertThrows(PathSandboxException::class.java) { sandbox.readText("lines.txt", line = 1, limit = -1) }
        assertThrows(NoSuchFileException::class.java) { sandbox.readText("missing.txt") }
        assertThrows(PathSandboxException::class.java) { sandbox.readText("../outside.txt") }
    }

    @Test
    fun `writeText creates nested directories and enforces size limit`() {
        val limited = PathSandbox(root, maxFileSizeBytes = 16)
        limited.writeText("nested/dir/file.txt", "0123456789abcdef")
        assertEquals("0123456789abcdef", Files.readString(root.resolve("nested/dir/file.txt")))
        assertThrows(PathSandboxException::class.java) { limited.writeText("nested/dir/file.txt", "0123456789abcdefg") }
        assertEquals("0123456789abcdef", Files.readString(root.resolve("nested/dir/file.txt")), "超限写入不得覆盖原文件")
        assertThrows(PathSandboxException::class.java) { limited.writeText("nested", "x") }

        Files.writeString(root.resolve("big.txt"), "0123456789abcdefg")
        assertThrows(PathSandboxException::class.java) { limited.readText("big.txt") }
    }

    @Test
    fun `writing outside workspace via parent traversal is rejected`() {
        assertThrows(PathSandboxException::class.java) { sandbox.writeText("../escape.txt", "bad") }
        assertTrue(Files.notExists(tempDir.resolve("escape.txt")))
        assertThrows(PathSandboxException::class.java) { sandbox.writeText(outsideDir.resolve("abs.txt").toString(), "bad") }
        assertTrue(Files.notExists(outsideDir.resolve("abs.txt")))
    }
}
