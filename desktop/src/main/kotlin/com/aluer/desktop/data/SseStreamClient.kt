package com.aluer.desktop.data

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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * 认证 SSE 长连接公共客户端。
 *
 * 统一处理：Bearer 鉴权（EventSource 无法携带自定义头）、断线指数退避重连、
 * 代际号隔离旧连接状态、[SseParser] 事件解析与连接生命周期。
 * 子类只负责端点路径、事件分发与错误文案。
 */
abstract class SseStreamClient(
    protected val baseUrlProvider: () -> String,
    protected val tokenProvider: () -> String?,
    private val scope: CoroutineScope,
    private val requestLabel: String,
    private val connectTimeoutMillis: Int,
    private val readTimeoutMillis: Int,
    private val initialBackoffMillis: Long,
    private val maxBackoffMillis: Long,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow<StreamState>(StreamState.Disconnected)

    /** 对外只读的实时流状态。 */
    val state: StateFlow<StreamState> = _state.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    /** 当前是否处于已连接存活状态。 */
    fun isAlive(): Boolean = _state.value is StreamState.Connected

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
                readOneConnection(myGeneration) { attempt = 0 }
                throw java.io.IOException("SSE 连接已关闭")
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
        val uri = URI.create(base + endpointPath())
        val connection = (uri.toURL().openConnection() as? HttpURLConnection)
            ?: throw java.io.IOException("$requestLabel 仅支持 HTTP(S) 地址")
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
                throw EngineApiClient.httpError(status, body, requestLabel)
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

    /** 当前连接端点路径（可包含随状态变化的查询参数，每次重连时重新计算）。 */
    protected abstract fun endpointPath(): String

    protected abstract fun dispatchEvent(event: SseEvent)

    protected abstract fun normalizeError(error: Exception): String
}
