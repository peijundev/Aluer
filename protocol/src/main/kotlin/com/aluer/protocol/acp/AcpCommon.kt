package com.aluer.protocol.acp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * ACP 中的实现信息（客户端或 Agent 自报家门）。
 *
 * @property name 稳定的实现标识（小写短横线风格，如 claude-code-acp）
 * @property title 面向用户展示的标题，可缺失
 * @property version 实现版本号
 * @property meta 协议扩展字段 `_meta`，原样透传
 */
@Serializable
data class AcpImplementation(
    val name: String,
    val title: String? = null,
    val version: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * Agent 声明的认证方式。
 *
 * 客户端在 initialize 响应中拿到 `authMethods` 后，可按需调用 authenticate 并携带对应的 [id]。
 */
@Serializable
data class AcpAuthMethod(
    val id: String,
    val name: String,
    val description: String? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * 环境变量键值对。
 *
 * 官方 ACP 在 MCP 配置与 terminal/create 中使用 `[{name, value}]` 数组而非 JSON 对象，
 * 这里保持一致，避免与环境变量名大小写/排序差异混淆。
 */
@Serializable
data class AcpEnvVariable(
    val name: String,
    val value: String
)

/** HTTP 请求头键值对，用于远程 MCP Server 配置。 */
@Serializable
data class AcpHttpHeader(
    val name: String,
    val value: String
)

/**
 * MCP Server 配置。
 *
 * 不同传输方式的字段集合不同（stdio 用 command/args/env，http/sse 用 url/headers），
 * 因此采用宽松的单数据类承载全部字段，未使用的字段不序列化（explicitNulls=false），
 * 既兼容官方各变体，也允许未来新增字段被忽略而不是解析失败。
 *
 * 待 TCK 校验：官方 schema 对 stdio/http/sse 可能使用带 `type` 判别字段的联合类型，
 * 当前实现通过 `type` 字段（"stdio"/"http"/"sse"）区分，反序列化时对未知字段宽容。
 */
@Serializable
data class McpServerConfig(
    val name: String? = null,
    val type: String? = null,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val env: List<AcpEnvVariable> = emptyList(),
    val url: String? = null,
    val headers: List<AcpHttpHeader> = emptyList(),
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * 通用空响应。
 *
 * 用于 authenticate、terminal/kill、terminal/release 等无业务返回值的请求；
 * 保留 `_meta` 以兼容扩展字段。
 */
@Serializable
data class AcpEmptyResponse(
    @SerialName("_meta") val meta: JsonObject? = null
)
