package com.aluer.selfhost

import com.aluer.protocol.setup.JavaRuntimeDto
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class PaperApiClientTest {

    private lateinit var server: HttpServer
    private val paths = ConcurrentHashMap<String, Pair<Int, String>>()
    private val requestCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val lastUserAgent = AtomicReferenceHolder()

    private class AtomicReferenceHolder {
        @Volatile
        var value: String? = null
    }

    private val sha = "a".repeat(64)

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
        seedFixtures()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.address.port}/v3"

    private fun seedFixtures() {
        paths["/v3/projects/paper"] = 200 to """
            {
              "project": {"id": "paper", "name": "Paper"},
              "versions": {
                "26.4": ["26.4.1", "26.4-rc-2", "26.4"],
                "1.21": ["1.21.1", "1.21.1-pre5", "1.21.1-rc1"],
                "1.20": ["1.20.4"]
              }
            }
        """.trimIndent()

        paths["/v3/projects/paper/versions/1.21.1"] = 200 to """
            {
              "version": {
                "id": "1.21.1",
                "support": {"status": "UNSUPPORTED"},
                "java": {"version": {"minimum": 21}}
              },
              "builds": [133, 132]
            }
        """.trimIndent()
        paths["/v3/projects/paper/versions/1.21.1/builds"] = 200 to """
            [
              {
                "id": 134,
                "time": "2025-04-01T00:00:00Z",
                "channel": "EXPERIMENTAL",
                "downloads": {"server:default": {
                  "name": "paper-1.21.1-134.jar",
                  "checksums": {"sha256": "$sha"},
                  "size": 100,
                  "url": "http://example.invalid/paper-1.21.1-134.jar"
                }}
              },
              {
                "id": 133,
                "time": "2025-03-28T16:16:41.212Z",
                "channel": "STABLE",
                "downloads": {"server:default": {
                  "name": "paper-1.21.1-133.jar",
                  "checksums": {"sha256": "$sha"},
                  "size": 49394394,
                  "url": "http://example.invalid/download/paper-1.21.1-133.jar"
                }}
              },
              {
                "id": 132,
                "time": "2024-11-21T10:16:32.029Z",
                "channel": "STABLE",
                "downloads": {"server:default": {
                  "name": "paper-1.21.1-132.jar",
                  "checksums": {"sha256": "$sha"},
                  "size": 49381098,
                  "url": "/download/paper-1.21.1-132.jar"
                }}
              }
            ]
        """.trimIndent()

        paths["/v3/projects/paper/versions/1.20.4"] = 200 to """
            {"version": {"id": "1.20.4", "support": {"status": "UNSUPPORTED"}, "java": {"version": {"minimum": 17}}}, "builds": [10]}
        """.trimIndent()
        paths["/v3/projects/paper/versions/26.4"] = 200 to """
            {"version": {"id": "26.4", "support": {"status": "SUPPORTED"}, "java": {"version": {"minimum": 25}}}, "builds": [71]}
        """.trimIndent()
        paths["/v3/projects/paper/versions/26.4.1"] = 200 to """
            {"version": {"id": "26.4.1", "support": {"status": "SUPPORTED"}, "java": {"version": {"minimum": 25}}}, "builds": [72]}
        """.trimIndent()
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        lastUserAgent.value = exchange.requestHeaders.getFirst("User-Agent")
        requestCounts.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
        val fixture = paths[path]
        if (fixture == null) {
            exchange.sendResponseHeaders(404, 0)
            exchange.close()
            return
        }
        val bytes = fixture.second.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(fixture.first, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun client(
        javaRuntimes: List<JavaRuntimeDto> = listOf(
            JavaRuntimeDto(path = "/jdk21/bin/java", version = "21.0.2", majorVersion = 21),
        ),
        preferredVersion: String = "1.21.1",
        cacheTtlSeconds: Long = 300,
    ): PaperApiClient = PaperApiClient(
        apiBaseUrl = baseUrl(),
        preferredVersion = preferredVersion,
        cacheTtlSeconds = cacheTtlSeconds,
        javaRuntimeProvider = { javaRuntimes },
    )

    @Test
    fun `catalog filters prereleases sorts versions and computes recommendation`() {
        val catalog = client().getCatalog()

        assertEquals(listOf("26.4.1", "26.4", "1.21.1", "1.20.4"), catalog.versions.map { it.version })
        val byVersion = catalog.versions.associateBy { it.version }
        assertEquals(21, byVersion.getValue("1.21.1").javaMinimum)
        assertEquals(133, byVersion.getValue("1.21.1").latestBuild)
        assertEquals("UNSUPPORTED", byVersion.getValue("1.21.1").supportStatus)
        assertEquals("STABLE", byVersion.getValue("1.21.1").channel)
        assertTrue(byVersion.getValue("1.21.1").compatible)
        assertFalse(byVersion.getValue("26.4").compatible)
        assertTrue(byVersion.getValue("1.20.4").compatible)
        assertEquals("1.21.1", catalog.recommendedVersion)
        assertTrue(byVersion.getValue("1.21.1").recommended)
        assertFalse(byVersion.getValue("26.4").recommended)
        assertTrue(lastUserAgent.value.orEmpty().startsWith("AluerServerGuard/"), "User-Agent 应包含产品名")
    }

    @Test
    fun `recommendation falls back to highest compatible stable version`() {
        val catalog = client(preferredVersion = "26.4").getCatalog()
        assertEquals("1.21.1", catalog.recommendedVersion)
        assertFalse(catalog.versions.first { it.version == "26.4" }.recommended)
        assertNull(catalog.versions.firstOrNull { it.version.contains("rc") || it.version.contains("pre") })
    }

    @Test
    fun `builds parse downloads filters experimental channels and sorts desc`() {
        val builds = client().listBuilds("1.21.1")
        assertEquals(listOf(133, 132), builds.map { it.id })
        val first = builds.first()
        assertEquals("paper-1.21.1-133.jar", first.name)
        assertEquals(49394394L, first.size)
        assertEquals(49394394L, first.sizeBytes)
        assertEquals(sha, first.sha256)
        assertEquals("http://example.invalid/download/paper-1.21.1-133.jar", first.url)
        assertTrue(builds[1].url.endsWith("/download/paper-1.21.1-132.jar"))
    }

    @Test
    fun `responses are cached within ttl and refetched after ttl zero`() {
        val cachedClient = client(cacheTtlSeconds = 300)
        cachedClient.getCatalog()
        val projectCount = requestCounts["/v3/projects/paper"]!!.get()
        val versionCount = requestCounts["/v3/projects/paper/versions/1.21.1"]!!.get()
        cachedClient.getCatalog()
        assertEquals(projectCount, requestCounts["/v3/projects/paper"]!!.get())
        assertEquals(versionCount, requestCounts["/v3/projects/paper/versions/1.21.1"]!!.get())

        val beforeUncached = requestCounts["/v3/projects/paper"]!!.get()
        val uncached = client(cacheTtlSeconds = 0)
        uncached.getCatalog()
        uncached.getCatalog()
        assertEquals(beforeUncached + 2, requestCounts["/v3/projects/paper"]!!.get())
    }

    @Test
    fun `api errors produce readable PaperApiException`() {
        paths["/v3/projects/paper"] = 500 to "internal error"
        val error = assertThrows(PaperApiException::class.java) {
            client().getCatalog()
        }
        assertTrue(error.message!!.contains("HTTP 500"))
        assertTrue(error.message!!.contains("/projects/paper"))
        assertNotNull(error.httpStatus)
    }

    @Test
    fun `version helper filters prerelease strings`() {
        assertTrue(PaperApiClient.isPrereleaseVersion("1.21.11-rc3"))
        assertTrue(PaperApiClient.isPrereleaseVersion("1.21.11-pre5"))
        assertTrue(PaperApiClient.isPrereleaseVersion("26.4.1-SNAPSHOT"))
        assertFalse(PaperApiClient.isPrereleaseVersion("1.21.1"))
        assertFalse(PaperApiClient.isPrereleaseVersion("26.4.1"))
    }
}
