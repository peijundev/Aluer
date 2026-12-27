package com.aluer.acp

import kotlin.time.Duration

/**
 * ACP 协议层异常：握手版本不兼容、响应结构非法或调用顺序不符合协议。
 *
 * 与 JSON-RPC 对端错误（[com.aluer.protocol.acp.JsonRpcException]）区分开，
 * 便于调用方判断是本地协议校验失败还是 Agent 明确返回了错误。
 */
class AcpProtocolException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** 启动 ACP Agent 子进程失败（可执行文件不存在、无执行权限、工作目录非法或系统调用失败）。 */
class AcpProcessStartException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * JSON-RPC 请求超时。
 *
 * 继承 RuntimeException 而不是 CancellationException，避免调用方把超时误认为协程被取消；
 * 超时后对应 pending 项会从关联表中移除，迟到的响应将被当作未知 id 响应忽略并记录。
 */
class JsonRpcTimeoutException(
    val method: String,
    val timeout: Duration,
    cause: Throwable? = null
) : RuntimeException("JSON-RPC 请求超时: method=$method, timeout=$timeout", cause)

/** 传输通道已关闭（子进程退出或客户端主动关闭），无法继续收发消息。 */
class JsonRpcTransportClosedException(
    message: String = "JSON-RPC 传输已关闭",
    cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * 文件路径沙箱拒绝。
 *
 * 覆盖路径穿越、符号链接逃逸、文件大小超限、目标非普通文件等所有安全策略违规，
 * FsHandler 会将其映射为 JSON-RPC 的 FS_ACCESS_DENIED 错误返回给 Agent。
 */
class PathSandboxException(message: String) : RuntimeException(message)
