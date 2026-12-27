package com.aluer.protocol.acp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * elicitation/create 请求参数（Agent -> Client）。
 *
 * M3 阶段客户端尚未提供问答表单 UI，因此收到该方法时由 AcpClient 返回明确的
 * UNSUPPORTED 错误响应并记录日志；这里仍保留 DTO 以便后续 UI 接入与测试解析。
 *
 * 待 TCK 校验：字段结构按 MCP elicitation 风格建模（sessionId、message、requestedSchema），
 * 具体必填项以官方 schema 为准。
 */
@Serializable
data class ElicitationCreateParams(
    val sessionId: String? = null,
    val message: String? = null,
    val requestedSchema: JsonObject? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * elicitation/create 响应：action 为 accept / decline / cancel，content 为表单结果。
 *
 * 当前客户端不会返回该响应，但 DTO 保留给后续实现使用。
 */
@Serializable
data class ElicitationCreateResponse(
    val action: String,
    val content: JsonObject? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)
