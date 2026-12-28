package com.aluer.desktop.data

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogProtocolJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.booleanOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * 引擎全量日志 SSE 客户端（GET /api/logs/stream）。
 *
 * 复用同包中的 [SseParser] 与 [SseBackoff]，按 afterSeq 断线续传；当服务端返回 overflow
 * 时由调用方通过历史接口回补。连接状态以 [StreamState] 对外暴露。
 *
 * TODO(aluer-logs): 可将与 OverviewStreamClient 重复的 SSE 连接循环抽取为通用客户端。
 */
class LogStreamClient(
    private val baseUrlProvider: () -> String,
    private val tokenProvider: () -> String? = { null },
    private val scope: CoroutineScope,
    private val onLog: (LogEntry) -> Unit,
    private val onReady: (latestSeq: Long, verbose: Boolean) -> Unit = { _, _ -> },
    private val onOverflow: () -> Unit = {},
    private val connectTimeoutMillis: Int = 5_000,
    private val readTimeoutMillis: Int = 45_000,
    private val initialBackoffMillis: Long = SseBackoff.DEFAULT_INITIAL_MS,
    private val maxBackoffMillis: Long = SseBackoff.DEFAULT_MAX_MS,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<StreamState>(StreamState.Disconnected)
    val state: StateFlow<StreamState> = _state.asStateFlow()

    @Volatile
    private var afterSeq: Long = 0L

    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    @Volatile
    private var job: Job? = null

    /** 设置断点续传起始序号；仅在下一次 start 或重连前调用。 */
    fun setAfterSeq(seq: Long) {
        afterSeq = seq.coerceAtLeast(0L)
    }

    fun currentAfterSeq(): Long = afterSeq

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        val myGeneration = ++generation
        job = scope.launch(Dispatchers.IO) { runLoop(myGeneration) }
    }

    @Synchronized
    fun stop() {
        val current = job
        job = null
        generation += 1
        current?.cancel()
        activeConnection?.let { runCatching { it.disconnect() } }
        activeConnection = null
        _state.value = StreamState.Disconnected
    }

    private fun updateState(myGeneration: Long, state: StreamState) {
        if (myGeneration == generation) _state.value = state
    }

    private suspend fun runLoop(myGeneration: Long) {
        var attempt = 0
        var lastError = ""
        while (kotlin.coroutines.coroutineContext.isActive && myGeneration == generation) {
            if (attempt == 0) updateState(myGeneration, StreamState.Connecting)
            else updateState(
                myGeneration,
                StreamState.Reconnecting(
                    attempt = attempt,
                    delayMillis = SseBackoff.delayMillis(attempt, initialBackoffMillis, maxBackoffMillis),
                    reason = lastError,
                ),
            )
            try {
                readOneConnection(myGeneration) { attempt = 0 }
                throw java.io.IOException("日志 SSE 连接已关闭")
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                if (!kotlin.coroutines.coroutineContext.isActive || myGeneration != generation) break
                lastError = normalizeError(e)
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

    private fun readOneConnection(myGeneration: Long, onConnected: () -> Unit) {
        val base = EngineApiClient.normalizeBaseUrl(baseUrlProvider())
        val uri = URI.create(base + "/api/logs/stream?afterSeq=" + afterSeq.coerceAtLeast(0L))
        val connection = (uri.toURL().openConnection() as? HttpURLConnection)
            ?: throw java.io.IOException("日志 SSE 仅支持 HTTP(S) 地址")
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
                throw EngineApiClient.httpError(status, body, "GET /api/logs/stream")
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

    private fun dispatchEvent(event: SseEvent) {
        when (event.event) {
            "ready" -> {
                val obj = runCatching { json.parseToJsonElement(event.data) as? JsonObject }.getOrNull() ?: return
                val latest = obj["latestSeq"]?.jsonPrimitive?.longOrNull ?: 0L
                val verbose = obj["verbose"]?.jsonPrimitive?.booleanOrNull ?: false
                onReady(latest, verbose)
            }
            "log", "message", null -> {
                val raw = event.event ?: "log"
                if (raw != "log" && raw != "message") return
                val entry = runCatching { LogProtocolJson.decode(event.data) }.getOrNull() ?: return
                if (entry.seq > afterSeq) afterSeq = entry.seq
                onLog(entry)
            }
            "overflow" -> onOverflow()
        }
    }

    private fun normalizeError(error: Exception): String = when (error) {
        is EngineApiException -> error.userMessage
        is java.net.SocketTimeoutException -> "日志 SSE 读取超时"
        is java.net.ConnectException -> "无法连接引擎日志流"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "日志 SSE 连接异常"
    }
}
