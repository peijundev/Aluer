package com.aluer.protocol.acp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * 客户端文件系统能力声明。
 *
 * 只有显式声明 true 的能力，Agent 才会向客户端发起对应的 fs 系列回调。
 */
@Serializable
data class FileSystemCapabilities(
    val readTextFile: Boolean = false,
    val writeTextFile: Boolean = false
)

/**
 * 会话配置项（configOptions）能力声明。
 *
 * 字段名 `boolean` 对应能力规格中“是否支持布尔类型配置项”的声明。
 * 待 TCK 校验：该嵌套结构按任务书协议要点建模，官方 schema 若调整字段层级需同步。
 */
@Serializable
data class ConfigOptionsClientCapabilities(
    val boolean: Boolean = false
)

/**
 * 客户端会话级能力声明。
 *
 * 待 TCK 校验：`session.configOptions.boolean` 的嵌套层级按任务书要点实现。
 */
@Serializable
data class SessionClientCapabilities(
    val configOptions: ConfigOptionsClientCapabilities? = null
)

/**
 * 客户端在 initialize 中声明自身能力。
 *
 * 包含文件系统读写、终端代理、计划（plan）与会话配置项能力。
 * 待 TCK 校验：`plan` 与 `session.configOptions` 属于任务书明确要求声明的能力，
 * 若官方 schema 对 ClientCapabilities 的字段命名有差异，以 TCK 结果为准。
 */
@Serializable
data class ClientCapabilities(
    val fs: FileSystemCapabilities? = null,
    val terminal: Boolean = false,
    val plan: Boolean = false,
    val session: SessionClientCapabilities? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** Agent 的提示内容能力：是否接受图片、音频与嵌入式上下文。 */
@Serializable
data class PromptCapabilities(
    val image: Boolean = false,
    val audio: Boolean = false,
    val embeddedContext: Boolean = false
)

/** Agent 支持的 MCP 传输能力。 */
@Serializable
data class McpCapabilities(
    val http: Boolean = false,
    val sse: Boolean = false
)

/**
 * Agent 的会话扩展能力。
 *
 * 使用可空布尔值以区分“未声明”和“显式 false”，便于后续按能力降级调用。
 */
@Serializable
data class SessionCapabilities(
    val close: Boolean? = null,
    val list: Boolean? = null,
    val resume: Boolean? = null
)

/**
 * Agent 在 initialize 响应中声明的能力集合。
 *
 * @property loadSession 是否支持通过 session/load 恢复历史会话
 * @property promptCapabilities 提示内容类型支持情况
 * @property mcpCapabilities MCP 传输方式支持情况
 * @property sessionCapabilities 会话管理扩展能力
 */
@Serializable
data class AgentCapabilities(
    val loadSession: Boolean = false,
    val promptCapabilities: PromptCapabilities? = null,
    val mcpCapabilities: McpCapabilities? = null,
    val sessionCapabilities: SessionCapabilities? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * initialize 请求参数。
 *
 * @property protocolVersion 客户端使用的 ACP 版本，当前为 1
 * @property clientCapabilities 客户端声明支持的 Agent->Client 回调能力
 * @property clientInfo 客户端实现名称/标题/版本
 */
@Serializable
data class InitializeParams(
    val protocolVersion: Int = ACP_PROTOCOL_VERSION,
    val clientCapabilities: ClientCapabilities,
    val clientInfo: AcpImplementation,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * initialize 响应结果。
 *
 * 客户端必须校验 [protocolVersion] 与自身兼容，并保存 [agentCapabilities] 供后续
 * session/load、图片提示等能力判断使用。
 *
 * @property protocolVersion Agent 协商后的协议版本
 * @property agentCapabilities Agent 能力声明
 * @property agentInfo Agent 实现信息
 * @property authMethods Agent 支持的认证方式；非空时客户端可按需调用 authenticate
 */
@Serializable
data class InitializeResponse(
    val protocolVersion: Int,
    val agentCapabilities: AgentCapabilities? = null,
    val agentInfo: AcpImplementation? = null,
    val authMethods: List<AcpAuthMethod> = emptyList(),
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * authenticate 请求参数。
 *
 * 待 TCK 校验：认证方式标识字段名采用 `methodId`（对应 authMethods[].id）。
 */
@Serializable
data class AuthenticateParams(
    val methodId: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** authenticate 响应结果：无业务字段，保留 `_meta` 兼容扩展。 */
@Serializable
data class AuthenticateResponse(
    @SerialName("_meta") val meta: JsonObject? = null
)
