package com.aluer.agent.plugin.client

import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 基于 JDK 11+ 标准 `java.net.http.HttpClient` + `WebSocket` 的传输层实现。
 *
 * 选择标准库而不是额外引入 OkHttp 等依赖，是因为 Bukkit 插件最终以 fat JAR 形式加载，
 * 依赖越少、类加载冲突越少；且 JDK 21 的 WebSocket 客户端已经足够稳定。
 *
 * 线程模型说明：
 * - WebSocket 回调运行在 HttpClient 内部线程，不能阻塞；收到文本后若需要执行 Bukkit 命令，
 *   由上层 [com.aluer.agent.plugin.BukkitCommandBridge] 切回服务器主线程。
 * - 发送操作放到独立的单线程执行器串行执行，原因是 `WebSocket.sendText` 不允许在上一次发送
 *   尚未完成时再次发起，否则会抛 IllegalStateException；同时避免在 Bukkit 主线程上同步阻塞。
 * - 每次重连都会创建新的 JavaWebSocketTransport 实例，old 实例通过 closed 标志拒绝迟到回调。
 */
class JavaWebSocketTransport(
    private val listener: AgentTransportListener
) : AgentTransport {

    private val logger = LoggerFactory.getLogger(JavaWebSocketTransport::class.java)

    /** 建连后的 WebSocket 句柄；由 buildAsync 完成回调写入 */
    @Volatile
    private var webSocket: WebSocket? = null

    /** 主动关闭标记：置位后不再向 listener 上报事件，避免关闭过程触发多余的重连调度 */
    @Volatile
    private var closed = false

    /** 是否已经通知过 onOpen，避免 buildAsync 回调与其它路径重复通知 */
    private val openNotified = AtomicBoolean(false)

    /** 串行发送执行器，确保 sendText 调用不重叠 */
    private val sendExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "aluer-agent-ws-send").apply { isDaemon = true }
    }

    /**
     * 异步建立 WebSocket 连接。
     *
     * 注意：这里不调用 listener.onOpen，而是等 buildAsync 的 whenComplete 回调触发后再通知，
     * 这样能保证上层收到 onOpen 时 webSocket 字段已被赋值，立即发送 HANDSHAKE 不会失败。
     */
    override fun connect(url: String) {
        if (closed) {
            return
        }
        val uri = try {
            URI.create(url)
        } catch (e: IllegalArgumentException) {
            notifyError(e)
            return
        }
        try {
            sharedHttpClient.newWebSocketBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .buildAsync(uri, SocketListener())
                .whenComplete { ws, error ->
                    if (error != null) {
                        // buildAsync 失败（DNS/连接拒绝/HTTP 升级失败等）统一视为传输错误
                        notifyError(error)
                        return@whenComplete
                    }
                    if (ws == null) {
                        notifyError(IllegalStateException("WebSocket build returned null"))
                        return@whenComplete
                    }
                    webSocket = ws
                    if (closed) {
                        // 建连完成时插件可能已经卸载或已触发重连，立即中止该连接
                        try {
                            ws.abort()
                        } catch (_: Throwable) {
                            // 中止失败无补救手段，直接忽略
                        }
                        return@whenComplete
                    }
                    if (openNotified.compareAndSet(false, true)) {
                        listener.onOpen()
                    }
                }
        } catch (e: Throwable) {
            // URI/store 构建阶段同步异常也转成传输错误，由 AgentClient 统一走退避重连
            notifyError(e)
        }
    }

    /**
     * 提交文本帧发送任务。
     *
     * 返回 true 仅代表任务已成功提交到串行发送队列；实际发送失败时会在执行线程中回调 onError，
     * 由 AgentClient 触发重连。
     */
    override fun send(text: String): Boolean {
        if (closed) {
            return false
        }
        val ws = webSocket ?: return false
        if (ws.isOutputClosed) {
            return false
        }
        return try {
            sendExecutor.execute {
                if (closed) {
                    return@execute
                }
                try {
                    ws.sendText(text, true).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                } catch (e: Exception) {
                    // 发送失败通常意味着连接已经不可用，通知上层尽快断开重连
                    if (!closed) {
                        logger.debug("WebSocket 发送失败: {}", e.message)
                        notifyError(e)
                    }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            // 传输层正在关闭，执行器已停止
            false
        }
    }

    /**
     * 关闭连接。
     *
     * 先置 closed 标记阻止迟到回调，再尽力发送正常关闭帧；发送关闭帧本身也可能失败或阻塞，
     * 因此不依赖其返回值，并在执行器关闭前尝试 abort 兜底。
     */
    override fun close() {
        if (closed) {
            return
        }
        closed = true
        val ws = webSocket
        webSocket = null
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "Agent shutting down")
            } catch (_: Throwable) {
                try {
                    ws.abort()
                } catch (_: Throwable) {
                    // 关闭阶段的 abort 失败无补救手段，直接忽略
                }
            }
        }
        sendExecutor.shutdownNow()
    }

    override fun isOpen(): Boolean {
        val ws = webSocket
        return !closed && ws != null && !ws.isOutputClosed
    }

    /** 仅在尚未关闭时上报错误，防止关闭阶段重复触发上层重连 */
    private fun notifyError(error: Throwable) {
        if (!closed) {
            listener.onError(error)
        }
    }

    /**
     * WebSocket 帧回调监听器。
     *
     * onText 可能分片到达，需要累积到 StringBuilder，仅在 last=true 时作为完整 JSON 消息交付；
     * 每次交付后调用 request(1) 恢复背压窗口。
     */
    private inner class SocketListener : WebSocket.Listener {
        private val buffer = StringBuilder()

        override fun onOpen(webSocket: WebSocket) {
            // 连接已打开；先申请 1 个消息接收窗口（等价于 WebSocket.Listener 默认 onOpen 行为）。
            // 对外的 listener.onOpen 通知由 buildAsync 完成回调统一发出，保证 webSocket 句柄已赋值。
            webSocket.request(1)
        }

        override fun onText(
            webSocket: WebSocket,
            data: CharSequence,
            last: Boolean
        ): CompletionStage<*>? {
            buffer.append(data)
            if (last) {
                val message = buffer.toString()
                buffer.setLength(0)
                // 单条消息解析/处理异常绝不允许杀死 WebSocket 读线程
                try {
                    if (!closed) {
                        listener.onText(message)
                    }
                } catch (e: Throwable) {
                    logger.warn("处理引擎消息时发生未捕获异常: {}", e.message)
                }
                webSocket.request(1)
            }
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            if (!closed) {
                closed = true
                sendExecutor.shutdownNow()
                listener.onClose(statusCode, reason)
            }
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            logger.debug("WebSocket 错误: {}", error.message)
            if (!closed) {
                sendExecutor.shutdownNow()
                listener.onError(error)
            }
        }
    }

    companion object {
        /** 建连超时 10 秒；引擎重启或网络不可达时避免长时间挂起 */
        private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)

        /** 单条消息发送超时 5 秒；超时视为传输失败 */
        private const val SEND_TIMEOUT_SECONDS: Long = 5

        /**
         * 全局共享 HttpClient。HttpClient 内部维护线程与连接池，跨重连复用比每次新建更省资源；
         * 初始化使用 lazy 避免类加载时就创建线程池（测试环境可能不会触发真实建连）。
         */
        private val sharedHttpClient: HttpClient by lazy {
            HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
        }
    }
}
