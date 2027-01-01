package com.aluer.desktop.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 一条已解析的 SSE 事件。 */
data class SseEvent(
    val event: String?,
    val data: String,
    val id: String?,
)

/**
 * 增量 SSE 解析器。
 *
 * WHY：Spring `SseEmitter` 会把一次事件拆成 `event:`、`data:` 多行并以空行结束；
 * 解析器按 WHATWG EventSource 规范处理 CRLF/CR、注释行、多行 data 与无冒号字段，
 * 独立成类后可以在无网络环境下直接单测边界情况。
 */
class SseParser {
    private var eventName: String? = null
    private val dataLines = mutableListOf<String>()
    private var eventId: String? = null
    private var retryMillis: Long? = null

    /** 最近一次服务端建议的重连间隔（`retry:` 字段），无建议时为 null。 */
    fun lastRetryMillis(): Long? = retryMillis

    /**
     * 输入一行文本（不含换行符）。若该行是空行则派发事件并返回；否则累积字段并返回 null。
     */
    fun feedLine(rawLine: String): SseEvent? {
        val line = rawLine.removeSuffix("\r")
        if (line.isEmpty()) return dispatch()
        // 以冒号开头的是注释/心跳，Spring 常用它维持连接，不应展示为事件。
        if (line.startsWith(":")) return null
        val colon = line.indexOf(':')
        val field = if (colon >= 0) line.substring(0, colon) else line
        var value = if (colon >= 0) line.substring(colon + 1) else ""
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> eventName = value
            "data" -> dataLines.add(value)
            "id" -> if (!value.contains('\u0000')) eventId = value
            "retry" -> value.toLongOrNull()?.takeIf { it >= 0 }?.let { retryMillis = it }
            // 未知字段按规范忽略。
        }
        return null
    }

    /** 流结束时若仍有未以空行终结的事件，尝试派发。 */
    fun finish(): SseEvent? = dispatch()

    private fun dispatch(): SseEvent? {
        if (dataLines.isEmpty()) {
            eventName = null
            return null
        }
        val event = SseEvent(
            event = eventName?.takeIf { it.isNotEmpty() },
            data = dataLines.joinToString("\n"),
            id = eventId,
        )
        eventName = null
        dataLines.clear()
        return event
    }
}

/** 概览 SSE 连接状态，UI 顶栏与轮询调度共同消费。 */
sealed interface StreamState {
    /** 尚未启动或已主动停止。 */
    data object Disconnected : StreamState

    /** 首次建立连接中。 */
    data object Connecting : StreamState

    /** 已收到 2xx 响应头，事件流存活。 */
    data class Connected(val since: Long) : StreamState

    /** 连接失败，等待下一次指数退避重连。 */
    data class Reconnecting(val attempt: Int, val delayMillis: Long, val reason: String) : StreamState
}

/** SSE 重连退避计算。 */
object SseBackoff {
    const val DEFAULT_INITIAL_MS = 1_000L
    const val DEFAULT_MAX_MS = 30_000L

    /**
     * 第 N 次失败后的等待时间：initial * 2^(N-1)，上限 max。
     *
     * 不加入随机抖动，便于测试断言与桌面端状态可预期；服务端本身是单机/内网引擎，
     * 确定性退避已足够避免惊群。
     */
    fun delayMillis(
        failedAttempt: Int,
        initialMs: Long = DEFAULT_INITIAL_MS,
        maxMs: Long = DEFAULT_MAX_MS,
    ): Long {
        require(failedAttempt >= 1) { "failedAttempt 必须 >= 1" }
        require(initialMs > 0 && maxMs >= initialMs) { "退避参数不合法" }
        var current = initialMs
        var remaining = failedAttempt - 1
        while (remaining > 0) {
            if (current >= maxMs / 2) return maxMs
            current *= 2
            remaining--
        }
        return minOf(current, maxMs)
    }
}

/**
 * 概览 SSE 实时流客户端。
 *
 * 复用 [SseStreamClient] 的鉴权长连接与指数退避重连；仅处理 `overview`（或未命名）事件，
 * 解析失败不结束流，避免单个坏包导致循环重连。
 */
class OverviewStreamClient(
    baseUrlProvider: () -> String,
    tokenProvider: () -> String? = { null },
    scope: CoroutineScope,
    private val onOverview: (JsonObject) -> Unit,
    private val onMalformedEvent: (String) -> Unit = {},
    connectTimeoutMillis: Int = 5_000,
    readTimeoutMillis: Int = 45_000,
    initialBackoffMillis: Long = SseBackoff.DEFAULT_INITIAL_MS,
    maxBackoffMillis: Long = SseBackoff.DEFAULT_MAX_MS,
    sleeper: suspend (Long) -> Unit = { delay(it) },
) : SseStreamClient(
    baseUrlProvider = baseUrlProvider,
    tokenProvider = tokenProvider,
    scope = scope,
    requestLabel = "GET /api/console/stream/overview",
    connectTimeoutMillis = connectTimeoutMillis,
    readTimeoutMillis = readTimeoutMillis,
    initialBackoffMillis = initialBackoffMillis,
    maxBackoffMillis = maxBackoffMillis,
    sleeper = sleeper,
) {
    private val json = Json { ignoreUnknownKeys = true }

    override fun endpointPath(): String = "/api/console/stream/overview"

    override fun dispatchEvent(event: SseEvent) {
        val name = event.event
        if (!name.isNullOrBlank() && name != "overview" && name != "message") return
        val element = runCatching { json.parseToJsonElement(event.data) }.getOrNull()
        if (element is JsonObject) {
            onOverview(element)
        } else {
            onMalformedEvent(event.data.take(200))
        }
    }

    override fun normalizeError(error: Exception): String = when (error) {
        is EngineApiException -> error.userMessage
        is java.net.SocketTimeoutException -> "SSE 读取超时"
        is java.net.ConnectException -> "无法连接引擎 SSE 端点"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "SSE 连接异常"
    }
}
