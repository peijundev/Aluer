package com.aluer.desktop.data

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * EngineApiClient 的本地 HttpServer 打靶测试：验证请求头、方法、查询编码、JSON 编解码、
 * 超时/网络故障/HTTP 错误归一化，以及令牌只在需要时发送且不泄露到错误文本。
 */
class EngineApiClientTest {
    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private lateinit var baseUrl: String
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val rawQuery: String?,
        val headers: Map<String, String>,
        val body: String,
    )

    @BeforeEach
    fun setUp() {
        recorded.clear()
        executor = Executors.newCachedThreadPool()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun register(path: String, handler: (HttpExchange) -> Unit) {
        server.createContext(path) { exchange ->
            try {
                val headers = exchange.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.joinToString(",") }
                val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                recorded.add(
                    RecordedRequest(
                        method = exchange.requestMethod,
                        path = exchange.requestURI.path,
                        rawQuery = exchange.requestURI.rawQuery,
                        headers = headers,
                        body = body,
                    ),
                )
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
    }

    private fun respondJson(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `get 发送标准请求头并解析 JSON 响应`() = runBlocking {
        register("/api/health") { ex ->
            respondJson(ex, 200, """{"status":"HEALTHY","timestamp":123,"uptimeSeconds":45}""")
        }
        val client = EngineApiClient(baseUrl)
        val result = client.get("/api/health")

        assertEquals("HEALTHY", result.asObj().str("status"))
        assertEquals(45L, result.asObj().longOr("uptimeSeconds"))
        val req = recorded.single()
        assertEquals("GET", req.method)
        assertEquals("/api/health", req.path)
        assertEquals("application/json", req.headers["accept"])
        assertEquals(EngineApiClient.USER_AGENT, req.headers["user-agent"])
        assertNull(req.headers["authorization"])
        assertFalse(req.headers.containsKey("content-type"))
    }

    @Test
    fun `配置令牌时发送 Bearer 头且空白令牌不发送`() = runBlocking {
        register("/api/secure") { ex -> respondJson(ex, 200, """{"ok":true}""") }
        EngineApiClient(baseUrl, tokenProvider = { "  secret-token-123  " }).get("/api/secure")
        EngineApiClient(baseUrl, tokenProvider = { "   " }).get("/api/secure")
        EngineApiClient(baseUrl, tokenProvider = { null }).get("/api/secure")

        assertEquals("Bearer secret-token-123", recorded[0].headers["authorization"])
        assertNull(recorded[1].headers["authorization"])
        assertNull(recorded[2].headers["authorization"])
    }

    @Test
    fun `查询参数按 UTF-8 编码且空格为百分号20`() = runBlocking {
        register("/api/security/network/ip") { ex -> respondJson(ex, 200, """{"ip":"203.0.113.9"}""") }
        val client = EngineApiClient(baseUrl)
        client.get(
            "/api/security/network/ip",
            mapOf("ip" to "203.0.113.9", "reason" to "手动 隔离/测试&x"),
        )
        val req = recorded.single()
        assertEquals(
            "ip=203.0.113.9&reason=%E6%89%8B%E5%8A%A8%20%E9%9A%94%E7%A6%BB%2F%E6%B5%8B%E8%AF%95%26x",
            req.rawQuery,
        )
        assertNull(req.headers["authorization"])
    }

    @Test
    fun `post put delete 使用正确方法与 JSON 请求体`() = runBlocking {
        register("/api/console/shield/engage") { ex -> respondJson(ex, 200, """{"status":"engaged","mode":"SHELTER"}""") }
        register("/api/hooks/hook-1") { ex ->
            when (ex.requestMethod) {
                "PUT" -> respondJson(ex, 200, """{"status":"saved"}""")
                "DELETE" -> {
                    ex.sendResponseHeaders(204, -1)
                }
                else -> respondJson(ex, 405, """{"message":"method not allowed"}""")
            }
        }
        val client = EngineApiClient(baseUrl)
        val body = buildJsonObject {
            put("mode", "SHELTER")
            put("reason", "test")
        }
        val engage = client.post("/api/console/shield/engage", body)
        assertEquals("SHELTER", engage.asObj().str("mode"))

        val putResult = client.put("/api/hooks/hook-1", buildJsonObject { put("enabled", true) })
        assertEquals("saved", putResult.asObj().str("status"))

        val deleteResult = client.delete("/api/hooks/hook-1")
        assertEquals(JsonNull, deleteResult)

        val postReq = recorded.first { it.method == "POST" }
        assertTrue(postReq.headers["content-type"].orEmpty().startsWith("application/json"))
        val postJson = ModelsJson.parseOrNull(postReq.body) as JsonObject
        assertEquals("SHELTER", postJson.str("mode"))
        assertEquals("test", postJson.str("reason"))

        val putReq = recorded.first { it.method == "PUT" }
        assertEquals(true, (ModelsJson.parseOrNull(putReq.body) as JsonObject).boolOr("enabled"))
        val deleteReq = recorded.first { it.method == "DELETE" }
        assertTrue(deleteReq.body.isEmpty())
    }

    @Test
    fun `post 无请求体时不设置 Content-Type 且不写 body`() = runBlocking {
        register("/api/acp/agents/a1/stop") { ex -> respondJson(ex, 200, """{"status":"stopped"}""") }
        val client = EngineApiClient(baseUrl)
        val result = client.post("/api/acp/agents/a1/stop")
        assertEquals("stopped", result.asObj().str("status"))
        val req = recorded.single()
        assertEquals("POST", req.method)
        assertNull(req.headers["content-type"])
        assertTrue(req.body.isEmpty())
    }

    @Test
    fun `HTTP 400 业务错误归一化并保留服务端中文消息`() = runBlocking {
        register("/api/fail") { ex ->
            respondJson(ex, 400, """{"status":"error","message":"未知 quick action: nope"}""")
        }
        val client = EngineApiClient(baseUrl, tokenProvider = { "super-secret-token" })
        val error = assertThrows<EngineApiException> { runBlocking { client.get("/api/fail") } }
        assertEquals(ApiErrorKind.HTTP, error.kind)
        assertEquals(400, error.statusCode)
        assertTrue(error.userMessage.contains("请求被拒绝（400）"))
        assertTrue(error.userMessage.contains("未知 quick action: nope"))
        assertFalse(error.userMessage.contains("super-secret-token"))
        assertFalse(error.toString().contains("super-secret-token"))
    }

    @Test
    fun `401 无响应体时给出认证失败提示`() = runBlocking {
        register("/api/private") { ex -> respondJson(ex, 401, "") }
        val client = EngineApiClient(baseUrl)
        val error = assertThrows<EngineApiException> { runBlocking { client.get("/api/private") } }
        assertEquals(401, error.statusCode)
        assertTrue(error.userMessage.contains("认证失败"))
    }

    @Test
    fun `404 与 500 错误体优先级符合归一化规则`() = runBlocking {
        register("/api/missing") { ex -> respondJson(ex, 404, """{"status":"error","message":"未找到 Agent: ghost"}""") }
        register("/api/crash") { ex -> respondJson(ex, 500, """{"error":"boom"}""") }
        val client = EngineApiClient(baseUrl)

        val notFound = assertThrows<EngineApiException> { runBlocking { client.get("/api/missing") } }
        assertEquals(404, notFound.statusCode)
        assertEquals("未找到 Agent: ghost", notFound.userMessage)

        val crash = assertThrows<EngineApiException> { runBlocking { client.get("/api/crash") } }
        assertEquals(500, crash.statusCode)
        assertTrue(crash.userMessage.contains("引擎内部错误（500）"))
        assertTrue(crash.userMessage.contains("boom"))
    }

    @Test
    fun `404 空响应体回退默认消息`() = runBlocking {
        register("/api/nothing") { ex -> respondJson(ex, 404, "") }
        val client = EngineApiClient(baseUrl)
        val error = assertThrows<EngineApiException> { runBlocking { client.get("/api/nothing") } }
        assertEquals(404, error.statusCode)
        assertTrue(error.userMessage.contains("不存在"))
    }

    @Test
    fun `200 返回非法 JSON 归一化为 PARSE 错误`() = runBlocking {
        register("/api/broken") { ex ->
            val bytes = "<html>not json</html>".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        val client = EngineApiClient(baseUrl)
        val error = assertThrows<EngineApiException> { runBlocking { client.get("/api/broken") } }
        assertEquals(ApiErrorKind.PARSE, error.kind)
        assertTrue(error.userMessage.contains("不是合法 JSON"))
    }

    @Test
    fun `连接被拒绝归一化为 NETWORK 错误`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val client = EngineApiClient("http://127.0.0.1:$port", timeout = Duration.ofSeconds(1))
        val error = assertThrows<EngineApiException> { runBlocking { client.get("/api/health") } }
        assertEquals(ApiErrorKind.NETWORK, error.kind)
        assertTrue(error.userMessage.contains("无法连接引擎"))
    }

    @Test
    fun `响应超时归一化为 TIMEOUT 错误`() = runBlocking {
        register("/api/slow") { ex ->
            try {
                Thread.sleep(900)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            runCatching { respondJson(ex, 200, """{"slow":true}""") }
        }
        val client = EngineApiClient(baseUrl, timeout = Duration.ofMillis(250))
        val started = System.currentTimeMillis()
        val error = assertThrows<EngineApiException> { runBlocking { client.get("/api/slow") } }
        assertEquals(ApiErrorKind.TIMEOUT, error.kind)
        assertTrue(error.userMessage.contains("请求超时"))
        assertTrue(System.currentTimeMillis() - started < 800)
    }

    @Test
    fun `基地址规范化与非法地址校验`() {
        assertEquals("http://127.0.0.1:8080", EngineApiClient.normalizeBaseUrl(" http://127.0.0.1:8080/// "))
        assertEquals("https://example.com/prefix", EngineApiClient.normalizeBaseUrl("https://example.com/prefix/"))
        assertThrows<IllegalArgumentException> { EngineApiClient("ftp://example.com") }
        assertThrows<IllegalArgumentException> { EngineApiClient("not-a-url") }
        assertThrows<IllegalArgumentException> { EngineApiClient("http:///nohost") }
    }

    @Test
    fun `URI 构造自动补全斜杠并编码查询`() {
        val uri = EngineApiClient.buildUri(
            "http://127.0.0.1:8080/",
            "api/agents/${EngineApiClient.encodePathSegment("a b")}/events",
            mapOf("limit" to "50", "q" to "a b"),
        )
        assertEquals("http://127.0.0.1:8080/api/agents/a%20b/events?limit=50&q=a%20b", uri.toString())
        assertEquals("a%20b%2Fc", EngineApiClient.encodePathSegment("a b/c"))
    }

    @Test
    fun `Bearer 头构造拒绝包含换行的令牌`() {
        assertEquals("Bearer abc", EngineApiClient.bearerHeader(" abc "))
        assertNull(EngineApiClient.bearerHeader(""))
        assertNull(EngineApiClient.bearerHeader("   "))
        assertNull(EngineApiClient.bearerHeader("abc\r\nX-Injected: 1"))
    }
}
