package com.aluer.protocol.acp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * terminal/create 请求参数（Agent -> Client）。
 *
 * @property sessionId 所属会话
 * @property command 可执行文件名或路径
 * @property args 参数列表；不经过 shell 拼接，避免命令注入
 * @property cwd 工作目录，必须位于工作区沙箱内；省略时使用工作区根目录
 * @property env 追加环境变量
 * @property outputByteLimit 输出保留字节上限，超出时截断并置 truncated=true
 */
@Serializable
data class TerminalCreateParams(
    val sessionId: String,
    val command: String,
    val args: List<String> = emptyList(),
    val cwd: String? = null,
    val env: List<AcpEnvVariable> = emptyList(),
    val outputByteLimit: Long? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** terminal/create 响应：Agent 后续以 terminalId 引用该终端。 */
@Serializable
data class TerminalCreateResponse(
    val terminalId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** terminal/output 请求参数。 */
@Serializable
data class TerminalOutputParams(
    val sessionId: String,
    val terminalId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** 终端进程退出状态。 */
@Serializable
data class TerminalExitStatus(
    val exitCode: Int? = null,
    val signal: String? = null
)

/**
 * terminal/output 响应。
 *
 * @property output 终端累计输出（UTF-8 文本）
 * @property truncated 输出是否超过上限被截断
 * @property exitStatus 进程已退出时携带退出状态，未退出时为空
 */
@Serializable
data class TerminalOutputResponse(
    val output: String = "",
    val truncated: Boolean = false,
    val exitStatus: TerminalExitStatus? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** terminal/wait_for_exit 请求参数。 */
@Serializable
data class TerminalWaitForExitParams(
    val sessionId: String,
    val terminalId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * terminal/wait_for_exit 响应。
 *
 * 待 TCK 校验：不同版本 ACP 对退出状态的承载方式存在差异——新版可能返回
 * `exitStatus: {exitCode, signal}`，旧版可能平铺 `exitCode`/`signal`。这里同时保留两种字段，
 * 并提供 [resolvedExitStatus] 统一读取，确保兼容两类 Agent。
 */
@Serializable
data class TerminalWaitForExitResponse(
    val exitStatus: TerminalExitStatus? = null,
    val exitCode: Int? = null,
    val signal: String? = null,
    @SerialName("_meta") val meta: JsonObject? = null
) {
    /** 统一解析退出状态：优先嵌套 exitStatus，其次平铺字段。 */
    fun resolvedExitStatus(): TerminalExitStatus? {
        exitStatus?.let { return it }
        return if (exitCode != null || signal != null) TerminalExitStatus(exitCode = exitCode, signal = signal) else null
    }
}

/** terminal/kill 请求参数：向终端进程发送终止信号（不释放记录）。 */
@Serializable
data class TerminalKillParams(
    val sessionId: String,
    val terminalId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** terminal/release 请求参数：终止并释放终端记录与资源。 */
@Serializable
data class TerminalReleaseParams(
    val sessionId: String,
    val terminalId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)
