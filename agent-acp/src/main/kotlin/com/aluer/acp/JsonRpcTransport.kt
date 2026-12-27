package com.aluer.acp

import com.aluer.protocol.acp.JsonRpcNotification
import com.aluer.protocol.acp.JsonRpcRequest
import com.aluer.protocol.acp.JsonRpcResponse
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration

/**
 * JSON-RPC 传输层抽象。
 *
 * WHY 抽象出接口：
 * - 生产环境使用 [StdioJsonRpcTransport] 对接本机 Agent 子进程的 stdio；
 * - 单元测试或未来的远程 Agent（WebSocket/HTTP）可以替换为内存或网络实现，
 *   而上层 [AcpClient] 的握手、会话、权限逻辑无需改动。
 *
 * 约定：
 * - [sendRequest] 必须按 JSON-RPC id 关联响应，超时抛出 [JsonRpcTimeoutException]，
 *   对端返回 error 时抛出 [com.aluer.protocol.acp.JsonRpcException]；
 * - 对端发来的通知交给 [notificationHandler] 顺序处理；
 * - 对端发来的请求交给 [requestHandler] 处理，并将返回的 [JsonRpcResponse] 写回；
 *   若处理器未设置或抛出异常，传输层负责生成对应错误响应。
 */
interface JsonRpcTransport : AutoCloseable {
    /** 传输是否仍处于可用状态。 */
    val isOpen: Boolean

    /** session/update 等通知处理器；由上层（AcpClient）在启动前注册。 */
    var notificationHandler: (suspend (JsonRpcNotification) -> Unit)?

    /** Agent -> Client 请求处理器（权限/fs/terminal 等）；返回响应对象。 */
    var requestHandler: (suspend (JsonRpcRequest) -> JsonRpcResponse)?

    /** 非致命错误回调（非法 JSON、未知 id 响应等），用于日志记录而非中断传输。 */
    var errorHandler: ((Throwable) -> Unit)?

    /** 传输关闭回调；参数为导致关闭的异常，正常 EOF/主动关闭时为 null。 */
    var closeHandler: ((Throwable?) -> Unit)?

    /** 最近采集的 stderr 文本行（环形缓冲快照），供诊断 Agent 启动/崩溃问题。 */
    val stderrLines: List<String>

    /** 启动后台读写循环；重复调用应保持幂等。 */
    suspend fun start()

    /**
     * 发送请求并等待匹配 id 的响应，返回 result 字段。
     *
     * @param timeout 本次请求超时；为 null 时使用传输层默认超时
     */
    suspend fun sendRequest(method: String, params: JsonElement? = null, timeout: Duration? = null): JsonElement?

    /** 发送单向通知（无响应）。 */
    suspend fun sendNotification(method: String, params: JsonElement? = null)

    /** 直接写回一条响应（通常是 [requestHandler] 的返回值）。 */
    suspend fun sendResponse(response: JsonRpcResponse)

    /**
     * 默认实现：等待传输关闭信号，便于测试与优雅退出时同步。
     *
     * 默认用轮询 [isOpen] 兜底，[StdioJsonRpcTransport] 可覆写为基于通道的高效等待。
     */
    suspend fun awaitClosed() {
        while (isOpen) {
            delay(20)
        }
    }

    companion object {
        /** 默认请求超时 30 秒；长耗时 prompt 由 AcpClient 显式传入更长超时。 */
        val DEFAULT_REQUEST_TIMEOUT: Duration = kotlin.time.Duration.parse("30s")
    }
}
