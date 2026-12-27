package com.aluer.acp

import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.JsonRpcParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * StdioJsonRpcTransport 协议通道测试：使用真实 MockAcpAgent 子进程验证
 * 并发请求 id 关联（乱序响应）、超时与错误响应、非法 JSON 处理、stderr 采集与关闭清理。
 */
class StdioJsonRpcTransportTest {

    @TempDir
    lateinit var workspace: Path

    private fun startTransport(
        extraArgs: List<String> = emptyList(),
        stderrCapacity: Int = 200
    ): Pair<StdioJsonRpcTransport, AcpProcessManager> {
        val manager = AcpProcessManager(mockAgentConfig(workspace, extraArgs))
        val process = manager.start()
        val transport = StdioJsonRpcTransport.forProcess(
            process = process,
            stderrCapacity = stderrCapacity,
            defaultTimeout = 5.seconds
        )
        return transport to manager
    }

    private suspend fun cleanup(transport: StdioJsonRpcTransport, manager: AcpProcessManager) {
        runCatching { transport.close() }
        runCatching { manager.stop() }
    }

    @Test
    fun `concurrent requests correlate out of order responses by id`() = runBlocking {
        val (transport, manager) = startTransport()
        try {
            // delay 递减，使后发出的请求先返回，强制验证响应按 id 而非到达顺序关联
            val requests = (1..12).map { seq ->
                async(Dispatchers.Default) {
                    val params = buildJsonObject {
                        put("seq", seq)
                        put("delayMs", ((13 - seq) * 15).toLong())
                    }
                    seq to transport.sendRequest("mock/slow", params, timeout = 5.seconds)
                }
            }
            requests.forEachIndexed { index, deferred ->
                val (seq, result) = deferred.await()
                assertEquals(index + 1, seq)
                assertEquals(
                    seq,
                    result!!.jsonObject["seq"]!!.jsonPrimitive.content.toInt(),
                    "响应内容应与请求 id 对应的 seq 匹配"
                )
            }
        } finally {
            cleanup(transport, manager)
        }
    }

    @Test
    fun `request timeout throws JsonRpcTimeoutException and late response is reported`() = runBlocking {
        val (transport, manager) = startTransport()
        val errors = CopyOnWriteArrayList<Throwable>()
        transport.errorHandler = { errors.add(it) }
        try {
            val timeoutError = runCatching {
                transport.sendRequest(
                    method = "mock/slow",
                    params = buildJsonObject {
                        put("delayMs", 400L)
                        put("seq", 99)
                    },
                    timeout = 100.milliseconds
                )
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcTimeoutException::class.java, timeoutError)
            assertEquals("mock/slow", (timeoutError as JsonRpcTimeoutException).method)

            // 迟到响应到达时，应通过 errorHandler 报告为未知 id 响应，且不破坏通道
            withTimeout(3_000) {
                while (errors.none { it.message?.contains("未知 id") == true }) {
                    delay(20)
                }
            }
            assertTrue(errors.any { it.message?.contains("未知 id") == true }, "错误列表: $errors")

            // 通道仍可继续处理后续请求
            val echo = transport.sendRequest(
                "mock/echo",
                buildJsonObject { put("seq", 100) },
                timeout = 2.seconds
            )
            assertEquals(100, echo!!.jsonObject["seq"]!!.jsonPrimitive.content.toInt())
        } finally {
            cleanup(transport, manager)
        }
    }

    @Test
    fun `error response throws JsonRpcException with code and message`() = runBlocking {
        val (transport, manager) = startTransport()
        try {
            val serverError = runCatching {
                transport.sendRequest("mock/error", null, timeout = 2.seconds)
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, serverError)
            assertEquals(JsonRpcErrorCodes.SERVER_ERROR, (serverError as JsonRpcException).code)
            assertEquals("mock 错误响应", serverError.message)

            val notFound = runCatching {
                transport.sendRequest("unknown/method", null, timeout = 2.seconds)
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, notFound)
            assertEquals(JsonRpcErrorCodes.METHOD_NOT_FOUND, (notFound as JsonRpcException).code)
        } finally {
            cleanup(transport, manager)
        }
    }

    @Test
    fun `malformed json line is reported and transport keeps working`() = runBlocking {
        val (transport, manager) = startTransport()
        val errors = CopyOnWriteArrayList<Throwable>()
        transport.errorHandler = { errors.add(it) }
        try {
            val result = transport.sendRequest("mock/garbage", null, timeout = 2.seconds)
            assertEquals(true, result!!.jsonObject["ok"]!!.jsonPrimitive.content.toBoolean())
            assertTrue(errors.any { it is JsonRpcParseException }, "应报告解析异常: $errors")
        } finally {
            cleanup(transport, manager)
        }
    }

    @Test
    fun `stderr is captured separately from protocol channel`() = runBlocking {
        val (transport, manager) = startTransport()
        try {
            // 触发一次请求确保进程与采集循环已启动
            transport.sendRequest("mock/echo", null, timeout = 2.seconds)
            withTimeout(5_000) {
                while (transport.stderrLines.none { it.contains("MockAcpAgent") }) {
                    delay(20)
                }
            }
            assertTrue(transport.stderrLines.any { it.contains("[MockAcpAgent] started") })
        } finally {
            cleanup(transport, manager)
        }
    }

    @Test
    fun `cancelling pending request removes correlation and keeps transport usable`() = runBlocking {
        val (transport, manager) = startTransport()
        val errors = CopyOnWriteArrayList<Throwable>()
        transport.errorHandler = { errors.add(it) }
        try {
            val job = launch(Dispatchers.Default) {
                runCatching {
                    transport.sendRequest(
                        "mock/slow",
                        buildJsonObject {
                            put("delayMs", 300L)
                            put("seq", 7)
                        },
                        timeout = 5.seconds
                    )
                }
            }
            delay(100)
            job.cancelAndJoin()
            // 迟到响应到达后应作为未知 id 响应报告，说明挂起表已清理
            withTimeout(3_000) {
                while (errors.none { it.message?.contains("未知 id") == true }) {
                    delay(20)
                }
            }
            val echo = transport.sendRequest(
                "mock/echo",
                buildJsonObject { put("seq", 8) },
                timeout = 2.seconds
            )
            assertEquals(8, echo!!.jsonObject["seq"]!!.jsonPrimitive.content.toInt())
        } finally {
            cleanup(transport, manager)
        }
    }

    @Test
    fun `close fails pending requests and rejects further sends`() = runBlocking {
        val (transport, manager) = startTransport()
        try {
            val pending = async(Dispatchers.Default) {
                runCatching {
                    transport.sendRequest(
                        "mock/slow",
                        buildJsonObject { put("delayMs", 5_000L) },
                        timeout = 10.seconds
                    )
                }.exceptionOrNull()
            }
            delay(150)
            transport.close()
            val closeError = withTimeout(3_000) { pending.await() }
            assertInstanceOf(JsonRpcTransportClosedException::class.java, closeError)
            assertFalse(transport.isOpen)
            withTimeout(2_000) { transport.awaitClosed() }
            val afterClose = runCatching {
                transport.sendNotification("mock/echo")
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcTransportClosedException::class.java, afterClose)
        } finally {
            cleanup(transport, manager)
        }
    }
}
