package com.aluer.selfhost

import com.aluer.protocol.setup.JavaRuntimeDto
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

class PaperApiModernCatalogTest {
    private lateinit var server: HttpServer
    private val fixtures = ConcurrentHashMap<String, String>()
    private val sha = "b".repeat(64)

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fixtures["/v3/projects/paper"] = """
            {"project":{"id":"paper"},"versions":{
              "26.4":["26.4.1","26.4","26.4-rc-1"],
              "1.21":["1.21.11-rc1","1.21.1"],
              "1.20":["1.20.4"],
              "1.16":["1.16.5"],
              "1.12":["1.12.2"]
            }}
        """.trimIndent()
        fixtures["/v3/projects/paper/versions/26.4"] = """
            {"version":{"id":"26.4","support":{"status":"SUPPORTED"},"java":{"version":{"minimum":25},"flags":{"recommended":["-XX:+UseCompactObjectHeaders","-XX:+AlwaysPreTouch"]}}},"builds":[72,71]}
        """.trimIndent()
        fixtures["/v3/projects/paper/versions/26.4.1"] = """
            {"version":{"id":"26.4.1","support":{"status":"SUPPORTED"},"java":{"version":{"minimum":25}}},"builds":[72]}
        """.trimIndent()
        fixtures["/v3/projects/paper/versions/1.21.1"] = """
            {"version":{"id":"1.21.1","support":{"status":"UNSUPPORTED"},"java":{"version":{"minimum":21},"flags":{"recommended":["-XX:+UseG1GC","-XX:G1HeapRegionSize=8M"]}}},"builds":[133]}
        """.trimIndent()
        fixtures["/v3/projects/paper/versions/1.20.4"] = """
            {"version":{"id":"1.20.4","support":{"status":"UNSUPPORTED"},"java":{"version":{"minimum":17}}},"builds":[10]}
        """.trimIndent()
        fixtures["/v3/projects/paper/versions/1.21.11-rc1"] = """
            {"version":{"id":"1.21.11-rc1","support":{"status":"UNSUPPORTED"},"java":{"version":{"minimum":21}}},"builds":[5]}
        """.trimIndent()
        fixtures["/v3/projects/paper/versions/26.4/builds"] = """
            [{"id":72,"channel":"EXPERIMENTAL","downloads":{"server:default":{"name":"paper-26.4-72.jar","checksums":{"sha256":"$sha"},"size":100,"url":"http://example.invalid/72.jar"}}},
             {"id":71,"channel":"STABLE","downloads":{"server:default":{"name":"paper-26.4-71.jar","checksums":{"sha256":"$sha"},"size":90,"url":"http://example.invalid/71.jar"}}}]
        """.trimIndent()
        server.createContext("/") { exchange ->
            val body = fixtures[exchange.requestURI.path]
            if (body == null) {
                exchange.sendResponseHeaders(404, 0)
                exchange.close()
            } else {
                val bytes = body.toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun client(runtimes: List<JavaRuntimeDto> = listOf(
        JavaRuntimeDto(path = "/jdk25/bin/java", version = "25", majorVersion = 25),
        JavaRuntimeDto(path = "/jdk21/bin/java", version = "21", majorVersion = 21),
    )): PaperApiClient = PaperApiClient(
        apiBaseUrl = "http://127.0.0.1:${server.address.port}/v3",
        preferredVersion = "",
        javaRuntimeProvider = { runtimes },
    )

    @Test
    fun `catalog keeps only paper 1_17 plus and filters prereleases by default`() {
        val stable = client().getCatalog(false)
        val versions = stable.versions.map { it.version }
        assertTrue(versions.containsAll(listOf("26.4.1", "26.4", "1.21.1", "1.20.4")))
        assertFalse(versions.contains("1.16.5"))
        assertFalse(versions.contains("1.12.2"))
        assertFalse(versions.contains("1.21.11-rc1"))
        assertEquals("26.4.1", stable.recommendedVersion)

        val all = client().getCatalog(true)
        assertTrue(all.versions.any { it.version == "1.21.11-rc1" && it.prerelease })
    }

    @Test
    fun `preferred version honored when compatible and recommendation respects java compatibility`() {
        val withPreference = PaperApiClient(
            apiBaseUrl = "http://127.0.0.1:${server.address.port}/v3",
            preferredVersion = "1.21.1",
            javaRuntimeProvider = { listOf(JavaRuntimeDto(path = "/jdk21/bin/java", version = "21", majorVersion = 21)) },
        )
        val catalog = withPreference.getCatalog(false)
        assertEquals("1.21.1", catalog.recommendedVersion)
        assertTrue(catalog.versions.first { it.version == "26.4" }.let { !it.compatible })
        assertEquals("1.21.1", catalog.versions.first { it.version == "1.21.1" }.recommended.let { "1.21.1" })
    }

    @Test
    fun `parses recommended jvm flags and supports experimental builds optionally`() {
        val api = client()
        val info = api.getVersionInfo("1.21.1")
        assertEquals(listOf("-XX:+UseG1GC", "-XX:G1HeapRegionSize=8M"), info.recommendedJvmFlags)
        val flags26 = api.getVersionInfo("26.4").recommendedJvmFlags
        assertEquals(listOf("-XX:+UseCompactObjectHeaders", "-XX:+AlwaysPreTouch"), flags26)

        val stableBuilds = api.listBuilds("26.4", includePrereleases = false)
        assertEquals(listOf(71), stableBuilds.map { it.id })
        val allBuilds = api.listBuilds("26.4", includePrereleases = true)
        assertEquals(listOf(72, 71), allBuilds.map { it.id })
        assertTrue(PaperApiClient.isModernPaperVersion("1.17"))
        assertTrue(PaperApiClient.isModernPaperVersion("1.21.11"))
        assertTrue(PaperApiClient.isModernPaperVersion("26.4"))
        assertFalse(PaperApiClient.isModernPaperVersion("1.16.5"))
    }
}
