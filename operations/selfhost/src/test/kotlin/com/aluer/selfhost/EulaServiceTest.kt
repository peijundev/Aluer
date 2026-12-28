package com.aluer.selfhost

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class EulaServiceTest {

    private lateinit var server: HttpServer
    private val eulaRequests = AtomicInteger()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/eula") { exchange ->
            eulaRequests.incrementAndGet()
            val html = """
                <html><head><title>Minecraft EULA</title><style>.x{color:red}</style></head>
                <body>
                  <h1>Minecraft End User License Agreement</h1>
                  <script>alert('xss')</script>
                  <p>Please read this &amp; agree to the terms.</p>
                  <p>Use of the game is subject to &quot;Mojang&quot; rules.&nbsp;Enjoy!</p>
                </body></html>
            """.trimIndent()
            val bytes = html.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/missing") { exchange ->
            exchange.sendResponseHeaders(404, 0)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    @Test
    fun `getEula extracts readable text caches to disk and respects ttl`(@TempDir tempDir: Path) {
        val now = AtomicLong(1_000_000L)
        val service = EulaService(
            cacheDir = tempDir.resolve("cache"),
            primaryUrl = url("/eula"),
            fallbackUrl = "",
            cacheTtlSeconds = 60,
            clock = { now.get() },
        )

        val first = service.getEula()
        assertFalse(first.cached)
        assertEquals(url("/eula"), first.sourceUrl)
        assertEquals(1_000_000L, first.fetchedAt)
        assertTrue(first.text.contains("Minecraft End User License Agreement"))
        assertTrue(first.text.contains("Please read this & agree to the terms."))
        assertTrue(first.text.contains("\"Mojang\" rules."))
        assertFalse(first.text.contains("alert('xss')"))
        assertFalse(first.text.contains("color:red"))
        assertTrue(Files.isRegularFile(tempDir.resolve("cache/minecraft-eula.json")))

        val second = service.getEula()
        assertTrue(second.cached)
        assertEquals(first.text, second.text)
        assertEquals(1, eulaRequests.get())

        now.addAndGet(61_000L)
        val third = service.getEula()
        assertFalse(third.cached)
        assertEquals(2, eulaRequests.get())
    }

    @Test
    fun `fetch failure returns readable error and does not accept eula`(@TempDir tempDir: Path) {
        val service = EulaService(
            cacheDir = tempDir.resolve("empty-cache"),
            primaryUrl = url("/missing"),
            fallbackUrl = url("/also-missing"),
            allowStaleOnError = false,
        )
        val error = assertThrows(EulaUnavailableException::class.java) { service.getEula() }
        assertTrue(error.message!!.contains("无法获取 Minecraft EULA"))
        assertTrue(error.message!!.contains("404"))
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        assertFalse(Files.exists(serverDir.resolve("eula.txt")))
    }

    @Test
    fun `writeAcceptance writes eula true with official link and timestamp`(@TempDir tempDir: Path) {
        val service = EulaService(cacheDir = tempDir.resolve("cache"))
        val serverDir = tempDir.resolve("server")
        val acceptedAt = 1_700_000_000_000L
        val file = service.writeAcceptance(serverDir, acceptedAt)
        assertEquals(serverDir.resolve("eula.txt"), file)
        val content = Files.readString(file)
        assertTrue(content.contains("https://aka.ms/MinecraftEULA"))
        assertTrue(content.contains("eula=true"))
        assertTrue(content.contains("2023-11-14T22:13:20Z"))
    }
}
