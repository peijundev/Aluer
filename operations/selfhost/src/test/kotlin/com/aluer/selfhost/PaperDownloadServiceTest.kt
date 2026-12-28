package com.aluer.selfhost

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PaperDownloadServiceTest {

    private lateinit var server: HttpServer
    private val payload = ByteArray(256 * 1024) { (it % 251).toByte() }
    private val sha: String = MessageDigest.getInstance("SHA-256").digest(payload)
        .joinToString("") { "%02x".format(it) }
    private val okRequests = AtomicInteger()
    private val slowRequests = AtomicInteger()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok.jar") { exchange ->
            okRequests.incrementAndGet()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.createContext("/slow.jar") { exchange -> handleSlow(exchange) }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun handleSlow(exchange: HttpExchange) {
        slowRequests.incrementAndGet()
        val total = 32 * 64 * 1024
        exchange.sendResponseHeaders(200, total.toLong())
        try {
            exchange.responseBody.use { out ->
                val chunk = ByteArray(64 * 1024) { 7 }
                repeat(32) {
                    out.write(chunk)
                    out.flush()
                    Thread.sleep(40)
                }
            }
        } catch (_: Exception) {
            // 客户端取消关闭连接
        }
    }

    private fun url(path: String): String = "http://127.0.0.1:${server.address.port}$path"

    @Test
    fun `download streams to part verifies hash and atomically moves`(@TempDir tempDir: Path) {
        val service = PaperDownloadService(progressIntervalMs = 0, progressByteStep = 0)
        val progress = ArrayList<Pair<Long, Long>>()
        val result = service.download(
            url = url("/ok.jar"),
            expectedSha256 = sha,
            expectedSize = payload.size.toLong(),
            serverDir = tempDir,
            jarName = "paper-1.21.1-133.jar",
            jobId = "job-1",
            onProgress = { downloaded, total -> synchronized(progress) { progress.add(downloaded to total) } },
        )

        assertFalse(result.cancelled)
        assertFalse(result.reused)
        assertNotNull(result.target)
        assertArrayEquals(payload, Files.readAllBytes(tempDir.resolve("paper-1.21.1-133.jar")))
        assertFalse(Files.exists(tempDir.resolve("paper-1.21.1-133.jar.part")))
        assertEquals(sha, result.sha256)
        assertTrue(progress.isNotEmpty())
        assertEquals(payload.size.toLong(), progress.last().first)

        // 同哈希目标文件复用，不再发起请求
        val before = okRequests.get()
        val reused = service.download(
            url = url("/ok.jar"),
            expectedSha256 = sha,
            expectedSize = payload.size.toLong(),
            serverDir = tempDir,
            jarName = "paper-1.21.1-133.jar",
        )
        assertTrue(reused.reused)
        assertEquals(before, okRequests.get())
    }

    @Test
    fun `checksum mismatch fails and cleans part file`(@TempDir tempDir: Path) {
        val service = PaperDownloadService()
        val wrong = "0".repeat(64)
        val error = assertThrows(DownloadException::class.java) {
            service.download(
                url = url("/ok.jar"),
                expectedSha256 = wrong,
                expectedSize = payload.size.toLong(),
                serverDir = tempDir,
                jarName = "paper-bad.jar",
            )
        }
        assertTrue(error.message!!.contains("SHA-256"))
        assertFalse(Files.exists(tempDir.resolve("paper-bad.jar")))
        assertFalse(Files.exists(tempDir.resolve("paper-bad.jar.part")))
    }

    @Test
    fun `size mismatch fails and cleans part file`(@TempDir tempDir: Path) {
        val service = PaperDownloadService()
        val error = assertThrows(DownloadException::class.java) {
            service.download(
                url = url("/ok.jar"),
                expectedSha256 = sha,
                expectedSize = payload.size.toLong() + 1,
                serverDir = tempDir,
                jarName = "paper-size.jar",
            )
        }
        assertTrue(error.message!!.contains("大小校验失败"))
        assertFalse(Files.exists(tempDir.resolve("paper-size.jar.part")))
    }

    @Test
    fun `cancellation during download removes part and leaves no target`(@TempDir tempDir: Path) {
        val service = PaperDownloadService(progressIntervalMs = 0, progressByteStep = 0)
        val cancel = AtomicBoolean(false)
        val firstChunk = CountDownLatch(1)
        val resultHolder = arrayOfNulls<DownloadResult>(1)
        val errorHolder = arrayOfNulls<Throwable>(1)
        val worker = Thread {
            try {
                resultHolder[0] = service.download(
                    url = url("/slow.jar"),
                    expectedSha256 = "1".repeat(64),
                    expectedSize = (32 * 64 * 1024).toLong(),
                    serverDir = tempDir,
                    jarName = "paper-cancel.jar",
                    cancel = cancel,
                    onProgress = { downloaded, _ ->
                        if (downloaded > 0) firstChunk.countDown()
                    },
                )
            } catch (t: Throwable) {
                errorHolder[0] = t
            }
        }
        worker.start()
        assertTrue(firstChunk.await(5, TimeUnit.SECONDS), "下载应产生进度回调")
        cancel.set(true)
        worker.join(5000)
        assertFalse(worker.isAlive)
        assertEquals(null, errorHolder[0])
        val result = resultHolder[0]
        assertNotNull(result)
        assertTrue(result!!.cancelled)
        assertFalse(Files.exists(tempDir.resolve("paper-cancel.jar")))
        assertFalse(Files.exists(tempDir.resolve("paper-cancel.jar.part")))
    }

    @Test
    fun `invalid expected hash is rejected before network`(@TempDir tempDir: Path) {
        val service = PaperDownloadService()
        assertThrows(DownloadException::class.java) {
            service.download(
                url = url("/ok.jar"),
                expectedSha256 = "not-a-hash",
                expectedSize = 1,
                serverDir = tempDir,
                jarName = "paper.jar",
            )
        }
    }
}
