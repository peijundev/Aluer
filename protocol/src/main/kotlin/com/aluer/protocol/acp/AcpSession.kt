package com.aluer.protocol.acp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * session/prompt 响应的停止原因。
 *
 * 使用值类保留原始字符串，既提供标准常量，又允许未来 Agent 返回新停止原因时不崩溃。
 * 标准取值见伴生对象。
 */
@JvmInline
@Serializable
value class StopReason(val value: String) {
    override fun toString(): String = value

    /** 是否表示本次轮次被取消（包括用户主动取消或权限请求全部返回 cancelled）。 */
    val isCancelled: Boolean get() = this == CANCELLED

    companion object {
        val END_TURN = StopReason("end_turn")
        val MAX_TOKENS = StopReason("max_tokens")
        val MAX_TURN_REQUESTS = StopReason("max_turn_requests")
        val REFUSAL = StopReason("refusal")
        val CANCELLED = StopReason("cancelled")

        val ALL: List<StopReason> = listOf(END_TURN, MAX_TOKENS, MAX_TURN_REQUESTS, REFUSAL, CANCELLED)
    }
}

/**
 * session/new 中的配置项选择。
 *
 * 待 TCK 校验：任务书要求 session/new 支持可选 configOptions，但未给出统一字段结构；
 * 这里按最常见的 `{configId, value}` 建模，如官方 schema 不同仅需调整本数据类。
 */
@Serializable
data class ConfigOptionSelection(
    val configId: String,
    val value: String
)

/**
 * session/new 请求参数。
 *
 * @property cwd 工作目录，必须为绝对路径；Agent 的所有文件/终端操作默认以此为基准
 * @property mcpServers 会话级 MCP Server 配置列表，无 MCP 时为空数组
 * @property additionalDirectories 允许 Agent 访问的额外目录（绝对路径）
 * @property systemPrompt 可选的系统提示词覆盖
 * @property configOptions 可选的会话配置项初始选择
 */
@Serializable
data class SessionNewParams(
    val cwd: String,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val additionalDirectories: List<String>? = null,
    val systemPrompt: String? = null,
    val configOptions: List<ConfigOptionSelection>? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/new 响应结果。
 *
 * @property sessionId Agent 分配的新会话标识，后续 prompt/cancel/load 都以此为键
 */
@Serializable
data class SessionNewResponse(
    val sessionId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/load 请求参数。
 *
 * 结构与 session/new 基本一致，额外需要要恢复的 [sessionId]；
 * 仅在 initialize 响应中 agentCapabilities.loadSession=true 时可用。
 */
@Serializable
data class SessionLoadParams(
    val sessionId: String,
    val cwd: String,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val additionalDirectories: List<String>? = null,
    val systemPrompt: String? = null,
    val configOptions: List<ConfigOptionSelection>? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/load 响应结果。
 *
 * 不同 Agent 实现可能返回空对象或回显 sessionId，因此 [sessionId] 可空。
 */
@Serializable
data class SessionLoadResponse(
    val sessionId: String? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/prompt 请求参数。
 *
 * @property sessionId 目标会话标识
 * @property prompt 本轮用户输入内容块数组（如 type=text）
 */
@Serializable
data class SessionPromptParams(
    val sessionId: String,
    val prompt: List<ContentBlock>,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/prompt 响应结果。
 *
 * @property stopReason Agent 结束本轮生成的原因，客户端据此判断是否被取消/截断/拒绝
 */
@Serializable
data class SessionPromptResponse(
    val stopReason: StopReason,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/cancel 通知参数。
 *
 * 按 ACP 规范 session/cancel 是客户端发往 Agent 的通知（无响应），
 * Agent 应尽快停止当前 prompt 并以 stopReason=cancelled 结束正在进行的 prompt 请求。
 */
@Serializable
data class SessionCancelParams(
    val sessionId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)
