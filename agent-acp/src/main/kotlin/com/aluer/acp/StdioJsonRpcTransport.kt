package com.aluer.acp

import com.aluer.protocol.acp.JsonRpcCodec
import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.JsonRpcId
import com.aluer.protocol.acp.JsonRpcNotification
import com.aluer.protocol.acp.JsonRpcParseException
import com.aluer.protocol.acp.JsonRpcRequest
import com.aluer.protocol.acp.JsonRpcResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

/**
 * 基于子进程 stdio 的 JSON-RPC 2.0 传输实现。
 *
 * 数据流：
 * - 写入：请求/通知/响应编码为**单行 JSON**，通过子进程 stdin 写出并立即 flush；
 * - 读取：后台协程逐行读取子进程 stdout，按 id 完成挂起中的请求，或把通知/请求分派给上层；
 * - stderr：独立协程持续采集为环形日志，不进入协议通道，避免 Agent 日志污染 JSON 流。
 *
 * 并发模型：
 * - 读循环只做解析、响应关联与投递，不做可能长时间阻塞的处理器调用；
 * - 通知在读循环中按到达顺序内联分派，保证 session/update 严格有序且先于其后的响应完成
 *   （这样 prompt 返回 stopReason 时，此前的更新已全部交给上层回调/事件流）；
 * - Agent -> Client 请求（如权限审批可能挂起很久）以独立协程并发处理，不阻塞读循环，
 *   这样即使用户在等待审批，客户端仍能继续接收其他响应与通知。
 *
 * @property childStdout 子进程标准输出（我们读取的协议输入）
 * @property childStdin 子进程标准输入（我们写入的协议输出）
 * @property childStderr 子进程标准错误（仅用于诊断日志采集）
 * @property onCloseAction 关闭时执行的外部清理动作（通常用于销毁子进程）
 * @property stderrCapacity stderr 环形缓冲保留的最大行数
 * @property defaultTimeout sendRequest 未显式指定超时时使用的默认超时
 * @property stderrLineHandler 可选 stderr 行回调（用于接入引擎全量日志总线，不影响旧环形缓冲）
 */
class StdioJsonRpcTransport(
    private val childStdout: InputStream,
    private val childStdin: OutputStream,
    private val childStderr: InputStream? = null,
    private val onCloseAction: (() -> Unit)? = null,
    private val stderrCapacity: Int = DEFAULT_STDERR_CAPACITY,
    private val defaultTimeout: Duration = JsonRpcTransport.DEFAULT_REQUEST_TIMEOUT,
    private val stderrLineHandler: ((String) -> Unit)? = null
) : JsonRpcTransport {

    init {
        require(stderrCapacity > 0) { "stderrCapacity 必须大于 0" }
    }

    /** 传输内部协程作用域；独立于调用方作用域，确保 close 能回收所有后台任务。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var open = true

    override val isOpen: Boolean get() = open && !closed.get()

    @Volatile
    override var notificationHandler: (suspend (JsonRpcNotification) -> Unit)? = null

    @Volatile
    override var requestHandler: (suspend (JsonRpcRequest) -> JsonRpcResponse)? = null

    @Volatile
    override var errorHandler: ((Throwable) -> Unit)? = null

    @Volatile
    override var closeHandler: ((Throwable?) -> Unit)? = null

    /** 挂起中的请求表：key 为 JSON-RPC id，value 保存方法名与等待响应用的 CompletableDeferred。 */
    private data class PendingCall(
        val method: String,
        val deferred: CompletableDeferred<JsonRpcResponse>
    )

    private val pending = ConcurrentHashMap<JsonRpcId, PendingCall>()
    private val nextRequestId = AtomicLong(0)

    /** 串行化对 stdin 的写入，防止并发请求把 JSON 行交错写坏。 */
    private val writeLock = Any()

    /** stderr 环形缓冲及其保护锁。 */
    private val stderrLock = Any()
    private val stderrBuffer = ArrayDeque<String>()

    /** 关闭信号，供 awaitClosed 精确等待，而不是轮询。 */
    private val closedSignal = CompletableDeferred<Unit>()

    override val stderrLines: List<String>
        get() = synchronized(stderrLock) { stderrBuffer.toList() }

    /**
     * 启动读循环、通知分发循环与 stderr 采集循环。
     *
     * 重复调用幂等；已关闭的传输不允许再次启动。
     */
    override suspend fun start() {
        if (closed.get()) throw JsonRpcTransportClosedException("无法启动已关闭的传输")
        if (!started.compareAndSet(false, true)) return
        scope.launch { readLoop() }
        if (childStderr != null) {
            scope.launch { stderrLoop() }
        }
    }

    /** 确保后台循环已启动；send* 也调用它，避免调用方忘记显式 start。 */
    private suspend fun ensureStarted() {
        if (!started.get()) start()
    }

    /**
     * 发送请求并等待同 id 响应。
     *
     * 超时或协程取消时都会从 [pending] 中清理条目，避免内存泄漏；若超时后响应才到达，
     * 读循环会将其识别为未知 id 并通过 errorHandler 记录。
     */
    override suspend fun sendRequest(method: String, params: JsonElement?, timeout: Duration?): JsonElement? {
        if (!isOpen) throw JsonRpcTransportClosedException("发送请求 $method 前传输已关闭")
        ensureStarted()
        val effectiveTimeout = timeout ?: defaultTimeout
        val id = JsonRpcId.NumberId(nextRequestId.incrementAndGet())
        val deferred = CompletableDeferred<JsonRpcResponse>()
        pending[id] = PendingCall(method, deferred)
        val request = JsonRpcRequest(id = id, method = method, params = params)
        try {
            writeLine(JsonRpcCodec.encode(request))
        } catch (e: Throwable) {
            pending.remove(id)
            throw e
        }
        val response = try {
            withTimeout(effectiveTimeout) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            throw JsonRpcTimeoutException(method, effectiveTimeout, e)
        } finally {
            pending.remove(id)
        }
        val error = response.error
        if (error != null) {
            throw JsonRpcException(error.code, error.message, error.data)
        }
        return response.result
    }

    /** 发送通知（session/update、session/cancel 等），不等待响应。 */
    override suspend fun sendNotification(method: String, params: JsonElement?) {
        if (!isOpen) throw JsonRpcTransportClosedException("发送通知 $method 前传输已关闭")
        ensureStarted()
        writeLine(JsonRpcCodec.encode(JsonRpcNotification(method = method, params = params)))
    }

    /** 写回对 Agent 请求的响应。 */
    override suspend fun sendResponse(response: JsonRpcResponse) {
        if (!isOpen) throw JsonRpcTransportClosedException("发送响应前传输已关闭")
        ensureStarted()
        writeLine(JsonRpcCodec.encode(response))
    }

    override suspend fun awaitClosed() {
        closedSignal.await()
    }

    /**
     * 将单行 JSON 写入子进程 stdin。
     *
     * 在 IO 调度器上执行，避免管道缓冲区满时阻塞调用方协程所在线程；
     * 写入失败意味着管道已断开，直接触发整体关闭并抛出明确异常。
     */
    private suspend fun writeLine(line: String) = withContext(Dispatchers.IO) {
        if (!isOpen) throw JsonRpcTransportClosedException("传输已关闭，无法写入")
        try {
            synchronized(writeLock) {
                if (!isOpen) throw JsonRpcTransportClosedException("传输已关闭，无法写入")
                childStdin.write((line + "\n").toByteArray(Charsets.UTF_8))
                childStdin.flush()
            }
        } catch (e: JsonRpcTransportClosedException) {
            throw e
        } catch (e: IOException) {
            finalizeClose(e)
            throw JsonRpcTransportClosedException("写入 JSON-RPC 消息失败: ${e.message}", e)
        }
    }

    /** 读循环：逐行读取子进程 stdout 并分派，退出时统一清理所有挂起请求。 */
    private suspend fun readLoop() {
        var failure: Throwable? = null
        try {
            BufferedReader(InputStreamReader(childStdout, Charsets.UTF_8)).use { reader ->
                while (isOpen && currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    handleIncomingLine(line)
                }
            }
        } catch (e: CancellationException) {
            // 主动关闭引发的取消属于正常路径
        } catch (e: IOException) {
            if (isOpen) failure = e
        } catch (e: Throwable) {
            failure = e
        } finally {
            finalizeClose(failure)
        }
    }

    /** 解析并分类单行入站报文：通知内联保序分派，响应完成挂起调用，请求并发处理。 */
    private suspend fun handleIncomingLine(line: String) {
        val message = try {
            JsonRpcCodec.decode(line)
        } catch (e: JsonRpcParseException) {
            errorHandler?.invoke(e)
            // 按 JSON-RPC 规范对无法解析的报文返回 id=null 的 PARSE_ERROR
            scope.launch {
                runCatching { writeLine(JsonRpcCodec.encode(JsonRpcCodec.parseError(e.message ?: "Parse error"))) }
            }
            return
        }
        when (message) {
            is JsonRpcResponse -> {
                val id = message.id
                if (id == null) {
                    errorHandler?.invoke(IllegalStateException("收到 id 为空的响应: error=${message.error}"))
                } else {
                    val call = pending.remove(id)
                    if (call == null) {
                        errorHandler?.invoke(IllegalStateException("收到未知 id=$id 的响应（可能请求已超时或被取消）"))
                    } else {
                        call.deferred.complete(message)
                    }
                }
            }
            is JsonRpcRequest -> {
                // 独立协程处理，避免权限审批长时间挂起时阻塞整个读循环
                scope.launch { handleIncomingRequest(message) }
            }
            is JsonRpcNotification -> {
                val handler = notificationHandler
                if (handler == null) {
                    errorHandler?.invoke(IllegalStateException("未注册通知处理器，丢弃通知 ${message.method}"))
                } else {
                    try {
                        handler(message)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        errorHandler?.invoke(e)
                    }
                }
            }
        }
    }

    /** 处理 Agent -> Client 请求并回写响应；任何异常都转换为 JSON-RPC 错误响应。 */
    private suspend fun handleIncomingRequest(request: JsonRpcRequest) {
        val response = try {
            val handler = requestHandler
                ?: throw JsonRpcException(JsonRpcErrorCodes.METHOD_NOT_FOUND, "客户端未注册请求处理器: ${request.method}")
            val produced = handler(request)
            // 响应 id 必须与请求一致，即使处理器漏填也在此纠正
            if (produced.id == request.id) produced else produced.copy(id = request.id)
        } catch (e: JsonRpcException) {
            JsonRpcResponse.failure(request.id, e.code, e.message, e.data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorHandler?.invoke(e)
            JsonRpcResponse.failure(
                request.id,
                JsonRpcErrorCodes.INTERNAL_ERROR,
                "处理请求 ${request.method} 失败: ${e.message ?: e.javaClass.simpleName}"
            )
        }
        if (!isOpen) return
        try {
            writeLine(JsonRpcCodec.encode(response))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            errorHandler?.invoke(e)
        }
    }

    /** 独立采集 stderr 到环形缓冲，保留最近若干行用于排查 Agent 启动失败/崩溃。 */
    private suspend fun stderrLoop() {
        val stream = childStderr ?: return
        try {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    synchronized(stderrLock) {
                        if (stderrBuffer.size >= stderrCapacity) stderrBuffer.removeFirst()
                        stderrBuffer.addLast(line)
                    }
                    runCatching { stderrLineHandler?.invoke(line) }
                }
            }
        } catch (e: CancellationException) {
            // 关闭时取消
        } catch (e: Exception) {
            // stderr 采集失败不应影响主协议通道
        }
    }

    /**
     * 统一收尾：失败所有挂起请求、关闭流与队列、回调外部清理、通知关闭监听。
     *
     * 使用 [AtomicBoolean] 保证 close() 与读循环 EOF/异常路径只会执行一次清理逻辑。
     */
    private fun finalizeClose(cause: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        open = false
        val failure = JsonRpcTransportClosedException(
            cause?.let { "JSON-RPC 传输已关闭: ${it.message ?: it.javaClass.simpleName}" } ?: "JSON-RPC 传输已关闭",
            cause
        )
        pending.values.forEach { it.deferred.completeExceptionally(failure) }
        pending.clear()
        runCatching { childStdin.close() }
        runCatching { childStdout.close() }
        runCatching { childStderr?.close() }
        runCatching { onCloseAction?.invoke() }
        closedSignal.complete(Unit)
        runCatching { closeHandler?.invoke(cause) }
        scope.cancel()
    }

    /** 主动关闭传输；同步完成资源清理，不阻塞等待协程退出。 */
    override fun close() {
        finalizeClose(null)
    }

    companion object {
        /** 默认 stderr 环形缓冲保留行数。 */
        const val DEFAULT_STDERR_CAPACITY: Int = 200

        /**
         * 便捷工厂：包装一个已启动的子进程。
         *
         * 注意 Java Process 的流命名：process.inputStream 是子进程 stdout（读），
         * process.outputStream 是子进程 stdin（写），process.errorStream 是 stderr（读）。
         * 默认在传输关闭时 destroy 子进程，避免测试或异常路径遗留孤儿进程。
         */
        fun forProcess(
            process: Process,
            stderrCapacity: Int = DEFAULT_STDERR_CAPACITY,
            defaultTimeout: Duration = JsonRpcTransport.DEFAULT_REQUEST_TIMEOUT
        ): StdioJsonRpcTransport = StdioJsonRpcTransport(
            childStdout = process.inputStream,
            childStdin = process.outputStream,
            childStderr = process.errorStream,
            onCloseAction = { process.destroy() },
            stderrCapacity = stderrCapacity,
            defaultTimeout = defaultTimeout
        )
    }
}
