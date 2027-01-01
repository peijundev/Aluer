package com.aluer.protocol.acp

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
 * ACP 能力声明（会话扩展能力等）。
 *
 * WHY：ACP 规范以「存在即支持」的对象声明能力（如 `"list": {}` 或带 `_meta` 的对象），
 * 但部分旧适配器使用布尔值。本类型兼容两种写法，避免真实 Agent（如 claude-code-acp 返回
 * `{"fork":{},"list":{},"resume":{}}`）的 initialize 响应解析失败。
 *
 * @property supported 布尔写法下表示是否支持；对象写法恒为 true
 * @property meta 可选的 `_meta` 扩展信息
 */
@Serializable(with = AcpCapabilitySerializer::class)
data class AcpCapability(
    val supported: Boolean = true,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** [AcpCapability] 自定义序列化器：兼容对象 `{}` 与布尔值两种声明。 */
object AcpCapabilitySerializer : KSerializer<AcpCapability> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("AcpCapability")

    override fun serialize(encoder: Encoder, value: AcpCapability) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("AcpCapability 仅支持 JSON 编码")
        val element: JsonElement = if (!value.supported) {
            JsonPrimitive(false)
        } else {
            buildJsonObject {
                value.meta?.let { put("_meta", it) }
            }
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): AcpCapability {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("AcpCapability 仅支持 JSON 解码")
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonObject -> AcpCapability(supported = true, meta = element["_meta"] as? JsonObject)
            is JsonPrimitive -> AcpCapability(supported = element.booleanOrNull ?: true)
            else -> AcpCapability(supported = true)
        }
    }
}

/**
 * Agent 的会话扩展能力。
 *
 * 字段按 ACP 规范为「对象存在即支持」的能力声明；字段可空以区分“未声明”和“已声明”。
 */
@Serializable
data class SessionCapabilities(
    val close: AcpCapability? = null,
    val fork: AcpCapability? = null,
    val list: AcpCapability? = null,
    val resume: AcpCapability? = null,
    @SerialName("_meta") val meta: JsonObject? = null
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
