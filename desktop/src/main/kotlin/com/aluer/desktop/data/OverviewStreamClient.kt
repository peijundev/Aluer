package com.aluer.desktop.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets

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
 * WHY：`GET /api/console/stream/overview` 以 `event: overview` 持续推送与
 * `/api/console/overview` 同构的 JSON。客户端建立长连接后可暂停 HTTP 轮询，降低引擎负载；
 * 连接断开时按指数退避自动重连（1s → 2s → … → 30s），期间状态通过 [state] 暴露，
 * 由上层恢复轮询并在顶栏提示“重连中”。
 *
 * @param baseUrlProvider 每次重连时重新读取引擎地址，设置页修改地址后无需重建客户端
 * @param tokenProvider 动态读取 Bearer 令牌
 * @param scope 宿主生命周期作用域（应用关闭时整体取消）
 * @param onOverview 收到 overview 事件并成功解析为 JSON 对象后的回调
 * @param readTimeoutMillis 读超时；须大于引擎推送间隔，避免空闲误判断线
 */
class OverviewStreamClient(
    private val baseUrlProvider: () -> String,
    private val tokenProvider: () -> String? = { null },
    private val scope: CoroutineScope,
    private val onOverview: (JsonObject) -> Unit,
    private val onMalformedEvent: (String) -> Unit = {},
    private val connectTimeoutMillis: Int = 5_000,
    private val readTimeoutMillis: Int = 45_000,
    private val initialBackoffMillis: Long = SseBackoff.DEFAULT_INITIAL_MS,
    private val maxBackoffMillis: Long = SseBackoff.DEFAULT_MAX_MS,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = kotlinx.coroutines.flow.MutableStateFlow<StreamState>(StreamState.Disconnected)

    /** 对外只读的实时流状态。 */
    val state: kotlinx.coroutines.flow.StateFlow<StreamState> = _state

    private var job: Job? = null

    /**
     * 连接代际号：每次 start/stop 自增。旧连接循环在代际号变化后不得再改写 [state]，
     * 避免 stop() 断开底层流时旧循环竞态写回 Reconnecting。
     */
    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    /** 当前是否处于已连接存活状态，供轮询调度判断是否暂停。 */
    fun isAlive(): Boolean = _state.value is StreamState.Connected

    /** 启动连接循环；重复调用无副作用。 */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        val myGeneration = ++generation
        job = scope.launch(Dispatchers.IO) { runLoop(myGeneration) }
    }

    /** 停止连接循环并立即断开底层连接，唤醒阻塞中的 readLine。 */
    fun stop() {
        val currentJob = synchronized(this) {
            val j = job
            job = null
            generation += 1
            j
        }
        // 先 cancel 使旧循环失去 isActive，再断开阻塞读；最后写 Disconnected 覆盖任何迟到状态。
        currentJob?.cancel()
        activeConnection?.let { runCatching { it.disconnect() } }
        activeConnection = null
        _state.value = StreamState.Disconnected
    }

    /** 仅当代际号仍匹配时写状态，防止已停止的旧循环覆盖新状态。 */
    private fun updateState(myGeneration: Long, state: StreamState) {
        if (myGeneration == generation) {
            _state.value = state
        }
    }

    /**
     * 连接 + 重连主循环。
     *
     * 每次失败（含正常 EOF）都计入 attempt 并指数退避；成功建立连接后 attempt 归零。
     * 取消属于宿主主动停止，必须原样抛出 CancellationException，不能进入重连。
     */
    private suspend fun runLoop(myGeneration: Long) {
        var attempt = 0
        var lastError = ""
        while (kotlin.coroutines.coroutineContext.isActive && myGeneration == generation) {
            if (attempt == 0) {
                updateState(myGeneration, StreamState.Connecting)
            } else {
                updateState(
                    myGeneration,
                    StreamState.Reconnecting(
                        attempt = attempt,
                        delayMillis = SseBackoff.delayMillis(attempt, initialBackoffMillis, maxBackoffMillis),
                        reason = lastError,
                    ),
                )
            }
            try {
                // 连接成功后把重连计数归零，这样本次长连接断开后从 1 秒重新退避。
                readOneConnection(myGeneration) { attempt = 0 }
                // 服务端主动关闭了长连接：视为一次断线，进入退避重连。
                throw java.io.IOException("SSE 连接已关闭")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                if (!kotlin.coroutines.coroutineContext.isActive || myGeneration != generation) break
                lastError = normalizeStreamError(e)
                attempt += 1
                val waitMs = SseBackoff.delayMillis(attempt, initialBackoffMillis, maxBackoffMillis)
                updateState(myGeneration, StreamState.Reconnecting(attempt, waitMs, lastError))
                try {
                    sleeper(waitMs)
                } catch (c: CancellationException) {
                    throw c
                }
            }
        }
        if (myGeneration == generation && _state.value !is StreamState.Disconnected) {
            _state.value = StreamState.Disconnected
        }
    }

    /** 建立一次 SSE 连接并持续读行，直到 EOF 或异常；正常返回表示连接被服务端关闭。 */
    private fun readOneConnection(myGeneration: Long, onConnected: () -> Unit) {
        val base = EngineApiClient.normalizeBaseUrl(baseUrlProvider())
        val uri = URI.create(base + "/api/console/stream/overview")
        val connection = (uri.toURL().openConnection() as? HttpURLConnection)
            ?: throw java.io.IOException("SSE 仅支持 HTTP(S) 地址")
        activeConnection = connection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.setRequestProperty("Accept", "text/event-stream")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("User-Agent", EngineApiClient.USER_AGENT)
            EngineApiClient.bearerHeader(tokenProvider())?.let {
                connection.setRequestProperty("Authorization", it)
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val body = runCatching {
                    connection.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
                throw EngineApiClient.httpError(status, body, "GET /api/console/stream/overview")
            }
            updateState(myGeneration, StreamState.Connected(System.currentTimeMillis()))
            onConnected()
            val parser = SseParser()
            BufferedReader(InputStreamReader(connection.inputStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val event = parser.feedLine(line)
                    if (event != null && myGeneration == generation) dispatchEvent(event)
                }
                if (myGeneration == generation) parser.finish()?.let(::dispatchEvent)
            }
        } finally {
            if (activeConnection === connection) activeConnection = null
            runCatching { connection.disconnect() }
        }
    }

    /** 只处理 `overview`（或未命名）事件；解析失败不结束流，避免单个坏包导致循环重连。 */
    private fun dispatchEvent(event: SseEvent) {
        val name = event.event
        if (!name.isNullOrBlank() && name != "overview" && name != "message") return
        val element = runCatching { json.parseToJsonElement(event.data) }.getOrNull()
        if (element is JsonObject) {
            onOverview(element)
        } else {
            onMalformedEvent(event.data.take(200))
        }
    }

    private fun normalizeStreamError(error: Exception): String = when (error) {
        is EngineApiException -> error.userMessage
        is java.net.SocketTimeoutException -> "SSE 读取超时"
        is java.net.ConnectException -> "无法连接引擎 SSE 端点"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "SSE 连接异常"
    }
}
