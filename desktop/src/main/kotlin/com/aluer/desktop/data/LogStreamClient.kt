package com.aluer.desktop.data

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogProtocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 引擎全量日志 SSE 客户端（GET /api/logs/stream）。
 *
 * 复用 [SseStreamClient] 的鉴权长连接、重连与事件解析，按 afterSeq 断线续传；
 * 服务端返回 overflow 时由调用方通过历史接口回补。
 */
class LogStreamClient(
    baseUrlProvider: () -> String,
    tokenProvider: () -> String? = { null },
    scope: CoroutineScope,
    private val onLog: (LogEntry) -> Unit,
    private val onReady: (latestSeq: Long, verbose: Boolean) -> Unit = { _, _ -> },
    private val onOverflow: () -> Unit = {},
    connectTimeoutMillis: Int = 5_000,
    readTimeoutMillis: Int = 45_000,
    initialBackoffMillis: Long = SseBackoff.DEFAULT_INITIAL_MS,
    maxBackoffMillis: Long = SseBackoff.DEFAULT_MAX_MS,
    sleeper: suspend (Long) -> Unit = { delay(it) },
) : SseStreamClient(
    baseUrlProvider = baseUrlProvider,
    tokenProvider = tokenProvider,
    scope = scope,
    requestLabel = "GET /api/logs/stream",
    connectTimeoutMillis = connectTimeoutMillis,
    readTimeoutMillis = readTimeoutMillis,
    initialBackoffMillis = initialBackoffMillis,
    maxBackoffMillis = maxBackoffMillis,
    sleeper = sleeper,
) {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var afterSeq: Long = 0L

    /** 设置断点续传起始序号；仅在下一次 start 或重连前调用。 */
    fun setAfterSeq(seq: Long) {
        afterSeq = seq.coerceAtLeast(0L)
    }

    fun currentAfterSeq(): Long = afterSeq

    override fun endpointPath(): String = "/api/logs/stream?afterSeq=" + afterSeq.coerceAtLeast(0L)

    override fun dispatchEvent(event: SseEvent) {
        when (event.event) {
            "ready" -> {
                val obj = runCatching { json.parseToJsonElement(event.data) as? JsonObject }.getOrNull() ?: return
                val latest = obj["latestSeq"]?.jsonPrimitive?.longOrNull ?: 0L
                val verbose = obj["verbose"]?.jsonPrimitive?.booleanOrNull ?: false
                onReady(latest, verbose)
            }
            "log", "message", null -> {
                val entry = runCatching { LogProtocolJson.decode(event.data) }.getOrNull() ?: return
                if (entry.seq > afterSeq) afterSeq = entry.seq
                onLog(entry)
            }
            "overflow" -> onOverflow()
        }
    }

    override fun normalizeError(error: Exception): String = when (error) {
        is EngineApiException -> error.userMessage
        is java.net.SocketTimeoutException -> "日志 SSE 读取超时"
        is java.net.ConnectException -> "无法连接引擎日志流"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "日志 SSE 连接异常"
    }
}
