package com.aluer.desktop.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** SSE 增量解析器纯单元测试。 */
class SseParserTest {
    @Test
    fun `多行 data 与 event id 在空行派发`() {
        val parser = SseParser()
        assertNull(parser.feedLine(": keepalive comment"))
        assertNull(parser.feedLine("event: overview"))
        assertNull(parser.feedLine("id: 42"))
        assertNull(parser.feedLine("data: {\"a\":1}"))
        assertNull(parser.feedLine("data:{\"b\":2}"))
        val event = parser.feedLine("")
        assertEquals("overview", event?.event)
        assertEquals("42", event?.id)
        assertEquals("{\"a\":1}\n{\"b\":2}", event?.data)
    }

    @Test
    fun `事件派发后清空 event 但保留 id`() {
        val parser = SseParser()
        parser.feedLine("event: custom")
        parser.feedLine("id: evt-7")
        parser.feedLine("data: first")
        val first = parser.feedLine("")
        assertEquals("custom", first?.event)
        assertEquals("evt-7", first?.id)
        parser.feedLine("data: second")
        val second = parser.feedLine("")
        assertNull(second?.event)
        assertEquals("evt-7", second?.id)
        assertEquals("second", second?.data)
    }

    @Test
    fun `支持 CRLF、无空格字段与值内冒号`() {
        val parser = SseParser()
        assertEquals(null, parser.feedLine("event:overview\r"))
        assertEquals(null, parser.feedLine("data: {\"url\":\"http://x:8080/a:b\"}\r"))
        val event = parser.feedLine("\r")
        assertEquals("overview", event?.event)
        assertEquals("{\"url\":\"http://x:8080/a:b\"}", event?.data)
    }

    @Test
    fun `空行没有 data 时不派发并重置事件名`() {
        val parser = SseParser()
        parser.feedLine("event: ghost")
        assertNull(parser.feedLine(""))
        parser.feedLine("data: real")
        val event = parser.feedLine("")
        assertNull(event?.event)
        assertEquals("real", event?.data)
    }

    @Test
    fun `未知字段被忽略且 retry 可解析`() {
        val parser = SseParser()
        assertNull(parser.feedLine("retry: 1500"))
        assertNull(parser.feedLine("unknown: value"))
        assertNull(parser.feedLine("data: x"))
        val event = parser.feedLine("")
        assertEquals("x", event?.data)
        assertEquals(1500L, parser.lastRetryMillis())
    }

    @Test
    fun `finish 派发未以空行结束的尾部事件`() {
        val parser = SseParser()
        parser.feedLine("event: overview")
        parser.feedLine("data: tail")
        val event = parser.finish()
        assertEquals("overview", event?.event)
        assertEquals("tail", event?.data)
        assertNull(parser.finish())
    }
}

/** SSE 指数退避纯函数测试。 */
class SseBackoffTest {
    @Test
    fun `默认退避按 2 的幂增长并封顶 30 秒`() {
        assertEquals(1_000L, SseBackoff.delayMillis(1))
        assertEquals(2_000L, SseBackoff.delayMillis(2))
        assertEquals(4_000L, SseBackoff.delayMillis(3))
        assertEquals(8_000L, SseBackoff.delayMillis(4))
        assertEquals(16_000L, SseBackoff.delayMillis(5))
        assertEquals(30_000L, SseBackoff.delayMillis(6))
        assertEquals(30_000L, SseBackoff.delayMillis(50))
    }

    @Test
    fun `自定义初始与上限生效`() {
        assertEquals(50L, SseBackoff.delayMillis(1, initialMs = 50, maxMs = 200))
        assertEquals(100L, SseBackoff.delayMillis(2, initialMs = 50, maxMs = 200))
        assertEquals(200L, SseBackoff.delayMillis(3, initialMs = 50, maxMs = 200))
        assertEquals(200L, SseBackoff.delayMillis(16, initialMs = 50, maxMs = 200))
    }

    @Test
    fun `非法参数抛出异常`() {
        assertThrows<IllegalArgumentException> { SseBackoff.delayMillis(0) }
        assertThrows<IllegalArgumentException> { SseBackoff.delayMillis(1, initialMs = 0, maxMs = 100) }
        assertThrows<IllegalArgumentException> { SseBackoff.delayMillis(1, initialMs = 200, maxMs = 100) }
    }
}

/** SSE 客户端与本地 HttpServer 的端到端重连/解析测试。 */
class OverviewStreamClientTest {
    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private lateinit var baseUrl: String
    private val release = CountDownLatch(1)
    private val connections = AtomicInteger(0)
    private val authHeaders = CopyOnWriteArrayList<String?>()

    @BeforeEach
    fun setUp() {
        release.countDown()
        connections.set(0)
        authHeaders.clear()
        executor = Executors.newCachedThreadPool()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @AfterEach
    fun tearDown() {
        release.countDown()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun writeSse(exchange: com.sun.net.httpserver.HttpExchange, payload: String) {
        exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
        exchange.sendResponseHeaders(200, 0)
        exchange.responseBody.write(payload.toByteArray(StandardCharsets.UTF_8))
        exchange.responseBody.flush()
    }

    @Test
    fun `首个连接带事件关闭后按退避重连并收到第二个事件`() = runBlocking {
        val secondRelease = CountDownLatch(1)
        server.createContext("/api/console/stream/overview") { exchange ->
            try {
                val n = connections.incrementAndGet()
                authHeaders.add(exchange.requestHeaders.getFirst("Authorization"))
                assertEquals("text/event-stream", exchange.requestHeaders.getFirst("Accept"))
                writeSse(exchange, "event: overview\ndata: {\"seq\":$n}\n\n")
                if (n >= 2) secondRelease.await(5, TimeUnit.SECONDS)
            } catch (_: Exception) {
                // 客户端主动断开时写入/等待异常属于预期。
            } finally {
                exchange.close()
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = CopyOnWriteArrayList<JsonObject>()
        val states = CopyOnWriteArrayList<StreamState>()
        val client = OverviewStreamClient(
            baseUrlProvider = { baseUrl },
            tokenProvider = { "stream-token" },
            scope = scope,
            onOverview = { events.add(it) },
            connectTimeoutMillis = 2_000,
            readTimeoutMillis = 2_000,
            initialBackoffMillis = 40,
            maxBackoffMillis = 120,
        )
        val collector = scope.launch { client.state.collect { states.add(it) } }
        client.start()
        try {
            withTimeout(6_000) {
                while (events.size < 2) delay(20)
            }
            assertEquals(1, events[0]["seq"]?.toString()?.toInt())
            assertEquals(2, events[1]["seq"]?.toString()?.toInt())
            assertTrue(connections.get() >= 2)
            assertTrue(authHeaders.all { it == "Bearer stream-token" })
            assertTrue(states.any { it is StreamState.Connected })
            assertTrue(states.any { it is StreamState.Reconnecting })
            assertTrue(client.isAlive())
        } finally {
            secondRelease.countDown()
            client.stop()
            collector.cancel()
            withTimeout(2_000) {
                while (client.state.value !is StreamState.Disconnected) delay(10)
            }
            scope.cancel()
        }
    }

    @Test
    fun `忽略非 overview 事件与坏 JSON 并继续接收后续事件`() = runBlocking {
        val hold = CountDownLatch(1)
        server.createContext("/api/console/stream/overview") { exchange ->
            try {
                writeSse(
                    exchange,
                    buildString {
                        append(": ping\n\n")
                        append("event: heartbeat\ndata: {\"ignored\":true}\n\n")
                        append("event: overview\ndata: not-json-at-all\n\n")
                        append("event: overview\ndata: {\"seq\":9}\n\n")
                        append("data: {\"seq\":10}\n\n")
                    },
                )
                hold.await(5, TimeUnit.SECONDS)
            } catch (_: Exception) {
            } finally {
                exchange.close()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = CopyOnWriteArrayList<JsonObject>()
        val malformed = CopyOnWriteArrayList<String>()
        val client = OverviewStreamClient(
            baseUrlProvider = { baseUrl },
            scope = scope,
            onOverview = { events.add(it) },
            onMalformedEvent = { malformed.add(it) },
            connectTimeoutMillis = 2_000,
            readTimeoutMillis = 2_000,
        )
        client.start()
        try {
            withTimeout(5_000) {
                while (events.size < 2) delay(20)
            }
            assertEquals(listOf("9", "10"), events.map { it["seq"]?.toString() })
            assertEquals(listOf("not-json-at-all"), malformed)
            assertTrue(client.isAlive())
        } finally {
            hold.countDown()
            client.stop()
            scope.cancel()
        }
    }

    @Test
    fun `服务端 500 时进入 Reconnecting 并携带原因，停止后回到 Disconnected`() = runBlocking {
        server.createContext("/api/console/stream/overview") { exchange ->
            try {
                val bytes = """{"status":"error","message":"engine down"}""".toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(500, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } finally {
                exchange.close()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val states = CopyOnWriteArrayList<StreamState>()
        val client = OverviewStreamClient(
            baseUrlProvider = { baseUrl },
            tokenProvider = { null },
            scope = scope,
            onOverview = {},
            connectTimeoutMillis = 2_000,
            readTimeoutMillis = 2_000,
            initialBackoffMillis = 30,
            maxBackoffMillis = 80,
        )
        val collector = scope.launch { client.state.collect { states.add(it) } }
        client.start()
        try {
            withTimeout(5_000) {
                while (states.none { it is StreamState.Reconnecting }) delay(20)
            }
            val reconnecting = states.filterIsInstance<StreamState.Reconnecting>().first()
            assertEquals(1, reconnecting.attempt)
            assertEquals(30L, reconnecting.delayMillis)
            assertTrue(reconnecting.reason.contains("500") || reconnecting.reason.contains("engine down"))
            assertNull(authHeaders.firstOrNull())
        } finally {
            client.stop()
            collector.cancel()
            withTimeout(2_000) {
                while (client.state.value !is StreamState.Disconnected) delay(10)
            }
            scope.cancel()
        }
    }

    @Test
    fun `stop 未启动的客户端保持 Disconnected 且可安全重复调用`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = OverviewStreamClient(
            baseUrlProvider = { baseUrl },
            scope = scope,
            onOverview = {},
        )
        assertEquals(StreamState.Disconnected, client.state.value)
        client.stop()
        client.stop()
        assertEquals(StreamState.Disconnected, client.state.value)
        scope.cancel()
    }
}
