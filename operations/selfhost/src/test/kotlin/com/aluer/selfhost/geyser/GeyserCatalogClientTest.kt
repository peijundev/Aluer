package com.aluer.selfhost.geyser

import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.SetupException
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class GeyserCatalogClientTest {
    private lateinit var server: HttpServer
    private val queries = CopyOnWriteArrayList<String>()
    private val requests = AtomicInteger(0)

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v2/project/geyser/version") { exchange ->
            requests.incrementAndGet()
            val query = exchange.requestURI.rawQuery.orEmpty()
            queries += query
            val body = if (query.contains("1.21.1")) {
                """
                [{"status":"listed","id":"v1","version_number":"2.13.0-b1360","name":"Geyser-Spigot-2.13.0-b1360",
                  "files":[{"primary":true,"filename":"Geyser-Spigot.jar","url":"https://cdn.example/Geyser-Spigot.jar",
                  "size":54199879,"hashes":{"sha512":"${"a".repeat(128)}"}}]}]
                """.trimIndent()
            } else {
                "[]"
            }
            respond(exchange, body)
        }
        server.createContext("/v2/project/floodgate/version") { exchange ->
            requests.incrementAndGet()
            val query = exchange.requestURI.rawQuery.orEmpty()
            queries += query
            val body = if (query.contains("fabric") && query.contains("1.21.1")) {
                """
                [{"status":"listed","id":"f1","version_number":"2.2.4-b38","name":"Floodgate-Fabric-2.2.4-b38",
                  "files":[{"primary":true,"filename":"Floodgate-Fabric-2.2.4-b38.jar","url":"https://cdn.example/Floodgate-Fabric-2.2.4-b38.jar",
                  "size":2631453,"hashes":{"sha512":"${"b".repeat(128)}"}}]}]
                """.trimIndent()
            } else {
                "[]"
            }
            respond(exchange, body)
        }
        server.createContext("/v2/project/fabric-api/version") { exchange ->
            requests.incrementAndGet()
            queries += exchange.requestURI.rawQuery.orEmpty()
            respond(
                exchange,
                """
                [{"status":"listed","id":"api1","version_number":"0.100.0+1.21.1","name":"Fabric API 0.100.0",
                  "files":[{"primary":true,"filename":"fabric-api-0.100.0+1.21.1.jar","url":"https://cdn.example/fabric-api.jar",
                  "size":2000000,"hashes":{"sha512":"${"c".repeat(128)}"}}]}]
                """.trimIndent(),
            )
        }
        server.createContext("/v2/projects/geyser/versions/latest/builds/latest") { exchange ->
            requests.incrementAndGet()
            respond(
                exchange,
                """
                {"project_id":"geyser","version":"2.13.0","build":1360,
                 "downloads":{"spigot":{"name":"Geyser-Spigot.jar","sha256":"${"d".repeat(64)}"}}}
                """.trimIndent(),
            )
        }
        server.createContext("/v2/projects/floodgate/versions/latest/builds/latest") { exchange ->
            requests.incrementAndGet()
            respond(
                exchange,
                """
                {"project_id":"floodgate","version":"2.2.5","build":143,
                 "downloads":{
                   "spigot":{"name":"floodgate-spigot.jar","sha256":"${"e".repeat(64)}"},
                   "velocity":{"name":"floodgate-velocity.jar","sha256":"${"f".repeat(64)}"}
                 }}
                """.trimIndent(),
            )
        }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `resolves geyser for paper via modrinth with loader and game version filter`() {
        val client = client()
        val artifact = client.resolveGeyser(ServerPlatform.PAPER, "1.21.1")
        assertEquals("geyser", artifact.project)
        assertEquals("2.13.0-b1360", artifact.version)
        assertEquals(1360, artifact.buildId)
        assertEquals("Geyser-Spigot.jar", artifact.fileName)
        assertEquals("a".repeat(128), artifact.sha512)
        assertEquals(54199879L, artifact.sizeBytes)
        assertEquals("Modrinth", artifact.source)
        assertTrue(queries.any { it.contains("paper") && it.contains("1.21.1") })
    }

    @Test
    fun `resolves floodgate fabric via modrinth with fixed target filename and fabric api`() {
        val client = client()
        val floodgate = client.resolveFloodgate(ServerPlatform.FABRIC, "1.21.1")
        assertEquals("2.2.4-b38", floodgate.version)
        assertEquals("Floodgate-Fabric.jar", floodgate.fileName)
        assertEquals("b".repeat(128), floodgate.sha512)
        val api = client.resolveFabricApi("1.21.1")
        assertEquals("fabric-api-0.100.0+1.21.1.jar", api.fileName)

        val missing = assertThrows(SetupException::class.java) {
            client.resolveFloodgate(ServerPlatform.NEOFORGE, "1.21.1")
        }
        assertTrue(missing.message.orEmpty().contains("Floodgate"))
        assertTrue(missing.message.orEmpty().contains("NeoForge"))
    }

    @Test
    fun `falls back to official geyser and floodgate endpoints with sha256`() {
        val client = client()
        val geyser = client.resolveGeyser(ServerPlatform.PAPER, "1.16.5")
        assertEquals("GeyserMC", geyser.source)
        assertEquals("2.13.0", geyser.version)
        assertEquals(1360, geyser.buildId)
        assertEquals("d".repeat(64), geyser.sha256)
        assertNotNull(geyser.warning)
        assertTrue(geyser.url.endsWith("/v2/projects/geyser/versions/2.13.0/builds/1360/downloads/spigot"))

        val floodgate = client.resolveFloodgate(ServerPlatform.VELOCITY, "1.21.1")
        assertEquals("2.2.5", floodgate.version)
        assertEquals(143, floodgate.buildId)
        assertEquals("f".repeat(64), floodgate.sha256)
        assertEquals("floodgate-velocity.jar", floodgate.fileName)
        assertEquals("GeyserMC", floodgate.source)
    }

    @Test
    fun `caches resolved artifacts for configured ttl`() {
        val client = client()
        val first = client.resolveGeyser(ServerPlatform.PAPER, "1.21.1")
        val second = client.resolveGeyser(ServerPlatform.PAPER, "1.21.1")
        assertEquals(first, second)
        assertEquals(1, requests.get())
        assertFalse(client.resolveGeyser(ServerPlatform.PAPER, "1.16.5").source == "Modrinth")
    }

    private fun client(): GeyserCatalogClient {
        val base = "http://127.0.0.1:${server.address.port}/v2"
        return GeyserCatalogClient(
            modrinthBaseUrl = base,
            geyserApiBaseUrl = base,
            httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build(),
            cacheTtlSeconds = 300L,
        )
    }

    private fun respond(exchange: com.sun.net.httpserver.HttpExchange, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
