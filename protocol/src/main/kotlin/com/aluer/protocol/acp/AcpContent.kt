package com.aluer.protocol.acp

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 工具调用类型（tool kind）。
 *
 * 采用值类而不是枚举：ACP 仍可能新增工具类型，值类可保留原始字符串而不反序列化失败，
 * 同时通过伴生常量提供类型安全的标准取值，便于引擎按行为分类展示/审批。
 */
@JvmInline
@Serializable
value class ToolKind(val value: String) {
    override fun toString(): String = value

    companion object {
        val READ = ToolKind("read")
        val EDIT = ToolKind("edit")
        val DELETE = ToolKind("delete")
        val MOVE = ToolKind("move")
        val SEARCH = ToolKind("search")
        val EXECUTE = ToolKind("execute")
        val THINK = ToolKind("think")
        val FETCH = ToolKind("fetch")
        val SWITCH_MODE = ToolKind("switch_mode")
        val OTHER = ToolKind("other")

        /** 所有标准工具类型，供测试与文档生成使用。 */
        val ALL: List<ToolKind> = listOf(
            READ, EDIT, DELETE, MOVE, SEARCH, EXECUTE, THINK, FETCH, SWITCH_MODE, OTHER
        )
    }
}

/**
 * 工具调用状态（tool call status）。
 *
 * 同样使用值类以兼容未来新增状态（如 cancelled 等）。
 */
@JvmInline
@Serializable
value class ToolCallStatus(val value: String) {
    override fun toString(): String = value

    companion object {
        val PENDING = ToolCallStatus("pending")
        val IN_PROGRESS = ToolCallStatus("in_progress")
        val COMPLETED = ToolCallStatus("completed")
        val FAILED = ToolCallStatus("failed")

        /** 是否为终止状态，供事件映射与 UI 判断是否结束 loading 状态。 */
        fun isTerminal(status: ToolCallStatus): Boolean = status == COMPLETED || status == FAILED
    }
}

/** 权限选项类别。 */
@JvmInline
@Serializable
value class PermissionOptionKind(val value: String) {
    override fun toString(): String = value

    companion object {
        val ALLOW_ONCE = PermissionOptionKind("allow_once")
        val ALLOW_ALWAYS = PermissionOptionKind("allow_always")
        val REJECT_ONCE = PermissionOptionKind("reject_once")
        val REJECT_ALWAYS = PermissionOptionKind("reject_always")

        /** 是否属于允许类选项。 */
        fun isAllow(kind: PermissionOptionKind): Boolean =
            kind == ALLOW_ONCE || kind == ALLOW_ALWAYS || kind.value.startsWith("allow")

        /** 是否属于拒绝类选项。 */
        fun isReject(kind: PermissionOptionKind): Boolean =
            kind == REJECT_ONCE || kind == REJECT_ALWAYS || kind.value.startsWith("reject")
    }
}

/**
 * 提示/工具内容的统一块类型。
 *
 * 任务书要点中，工具调用 content 与提示 prompt 共用同一组内容变体：text、image、resource、
 * diff（文件差异）、terminal（终端引用）、session（子会话引用）。为兼容官方 schema 可能出现的
 * `{type:"content", content:{...}}` 包装形式，解码器会自动解包。
 *
 * 未知 type 会被保留为 [Unknown] 并原样透传，避免未来协议扩展导致会话解析中断。
 */
@Serializable(with = ContentBlockSerializer::class)
sealed interface ContentBlock {
    /** 判别字段 `type` 的取值。 */
    val type: String

    /** 纯文本内容块。 */
    data class Text(
        val text: String,
        val annotations: JsonObject? = null
    ) : ContentBlock {
        override val type: String get() = "text"
    }

    /** 图片内容块：data 为 base64 编码，mimeType 如 image/png。 */
    data class Image(
        val data: String,
        val mimeType: String,
        val uri: String? = null
    ) : ContentBlock {
        override val type: String get() = "image"
    }

    /** 音频内容块：data 为 base64 编码，mimeType 如 audio/wav。 */
    data class Audio(
        val data: String,
        val mimeType: String
    ) : ContentBlock {
        override val type: String get() = "audio"
    }

    /** 资源链接内容块：仅引用外部资源，不内嵌内容。 */
    data class ResourceLink(
        val uri: String,
        val name: String,
        val mimeType: String? = null,
        val title: String? = null,
        val description: String? = null,
        val size: Long? = null
    ) : ContentBlock {
        override val type: String get() = "resource_link"
    }

    /** 内嵌资源内容块：resource 内含文本或 base64 blob。 */
    data class Resource(
        val resource: EmbeddedResource
    ) : ContentBlock {
        override val type: String get() = "resource"
    }

    /** 文件差异内容块：用于展示工具对文件进行的修改。 */
    data class Diff(
        val path: String,
        val oldText: String? = null,
        val newText: String? = null
    ) : ContentBlock {
        override val type: String get() = "diff"
    }

    /** 终端引用内容块：指向 terminal/create 创建的终端。 */
    data class Terminal(
        val terminalId: String
    ) : ContentBlock {
        override val type: String get() = "terminal"
    }

    /** 子会话引用内容块：指向另一个 ACP 会话。 */
    data class Session(
        val sessionId: String
    ) : ContentBlock {
        override val type: String get() = "session"
    }

    /** 未识别的内容块，保留原始 JSON 以便向后兼容透传。 */
    data class Unknown(
        override val type: String,
        val raw: JsonObject
    ) : ContentBlock
}

/** 内嵌资源的描述结构。 */
@Serializable
data class EmbeddedResource(
    val uri: String,
    val mimeType: String? = null,
    val text: String? = null,
    val blob: String? = null
)

/**
 * [ContentBlock] 自定义序列化器。
 *
 * 手写判别分派的原因：各变体字段差异大，且需要兼容官网可能的 `content` 包装层与未知变体，
 * 标准多态序列化在遇到未知 type 时会直接抛异常，无法满足前向兼容要求。
 */
object ContentBlockSerializer : KSerializer<ContentBlock> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("ContentBlock")

    override fun serialize(encoder: Encoder, value: ContentBlock) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("ContentBlock 仅支持 JSON 编码")
        jsonEncoder.encodeJsonElement(encodeToObject(value))
    }

    override fun deserialize(decoder: Decoder): ContentBlock {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("ContentBlock 仅支持 JSON 解码")
        val element = jsonDecoder.decodeJsonElement()
        val obj = element as? JsonObject
            ?: throw SerializationException("ContentBlock 必须是 JSON 对象")
        return decodeFromObject(obj)
    }

    /** 将内容块编码为 JsonObject；Unknown 原样返回并确保保留 type 字段。 */
    fun encodeToObject(value: ContentBlock): JsonObject = when (value) {
        is ContentBlock.Text -> buildJsonObject {
            put("type", value.type)
            put("text", value.text)
            value.annotations?.let { put("annotations", it) }
        }
        is ContentBlock.Image -> buildJsonObject {
            put("type", value.type)
            put("data", value.data)
            put("mimeType", value.mimeType)
            value.uri?.let { put("uri", it) }
        }
        is ContentBlock.Audio -> buildJsonObject {
            put("type", value.type)
            put("data", value.data)
            put("mimeType", value.mimeType)
        }
        is ContentBlock.ResourceLink -> buildJsonObject {
            put("type", value.type)
            put("uri", value.uri)
            put("name", value.name)
            value.mimeType?.let { put("mimeType", it) }
            value.title?.let { put("title", it) }
            value.description?.let { put("description", it) }
            value.size?.let { put("size", it) }
        }
        is ContentBlock.Resource -> buildJsonObject {
            put("type", value.type)
            put("resource", AcpJson.json.encodeToJsonElement(EmbeddedResource.serializer(), value.resource))
        }
        is ContentBlock.Diff -> buildJsonObject {
            put("type", value.type)
            put("path", value.path)
            value.oldText?.let { put("oldText", it) }
            value.newText?.let { put("newText", it) }
        }
        is ContentBlock.Terminal -> buildJsonObject {
            put("type", value.type)
            put("terminalId", value.terminalId)
        }
        is ContentBlock.Session -> buildJsonObject {
            put("type", value.type)
            put("sessionId", value.sessionId)
        }
        is ContentBlock.Unknown -> {
            if (value.raw.containsKey("type")) value.raw else JsonObject(value.raw + ("type" to JsonPrimitive(value.type)))
        }
    }

    /** 从 JsonObject 还原内容块，未知类型保留为 Unknown。 */
    fun decodeFromObject(obj: JsonObject): ContentBlock {
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("ContentBlock 缺少字符串类型的 type 字段")
        return when (type) {
            "text" -> {
                val text = (obj["text"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("text 内容块缺少 text 字段")
                ContentBlock.Text(
                    text = text,
                    annotations = obj["annotations"]?.takeIf { it is JsonObject }?.jsonObject
                )
            }
            "image" -> {
                val data = (obj["data"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("image 内容块缺少 data 字段")
                val mime = (obj["mimeType"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("image 内容块缺少 mimeType 字段")
                ContentBlock.Image(
                    data = data,
                    mimeType = mime,
                    uri = (obj["uri"] as? JsonPrimitive)?.contentOrNull
                )
            }
            "audio" -> {
                val data = (obj["data"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("audio 内容块缺少 data 字段")
                val mime = (obj["mimeType"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("audio 内容块缺少 mimeType 字段")
                ContentBlock.Audio(data = data, mimeType = mime)
            }
            "resource_link" -> {
                val uri = (obj["uri"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("resource_link 缺少 uri 字段")
                val name = (obj["name"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("resource_link 缺少 name 字段")
                ContentBlock.ResourceLink(
                    uri = uri,
                    name = name,
                    mimeType = (obj["mimeType"] as? JsonPrimitive)?.contentOrNull,
                    title = (obj["title"] as? JsonPrimitive)?.contentOrNull,
                    description = (obj["description"] as? JsonPrimitive)?.contentOrNull,
                    size = (obj["size"] as? JsonPrimitive)?.longOrNull
                )
            }
            "resource" -> {
                val resourceObj = obj["resource"] as? JsonObject
                    ?: throw SerializationException("resource 内容块缺少 resource 对象")
                val resource = AcpJson.json.decodeFromJsonElement(EmbeddedResource.serializer(), resourceObj)
                ContentBlock.Resource(resource)
            }
            "diff" -> {
                val path = (obj["path"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("diff 内容块缺少 path 字段")
                ContentBlock.Diff(
                    path = path,
                    oldText = (obj["oldText"] as? JsonPrimitive)?.contentOrNull,
                    newText = (obj["newText"] as? JsonPrimitive)?.contentOrNull
                )
            }
            "terminal" -> {
                val terminalId = (obj["terminalId"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("terminal 内容块缺少 terminalId 字段")
                ContentBlock.Terminal(terminalId)
            }
            "session" -> {
                val sessionId = (obj["sessionId"] as? JsonPrimitive)?.contentOrNull
                    ?: throw SerializationException("session 内容块缺少 sessionId 字段")
                ContentBlock.Session(sessionId)
            }
            "content" -> {
                // 兼容官方可能出现的 {type:"content", content: <ContentBlock>} 包装形式
                val nested = obj["content"] as? JsonObject
                    ?: throw SerializationException("content 包装块缺少 content 对象")
                decodeFromObject(nested)
            }
            else -> ContentBlock.Unknown(type = type, raw = obj)
        }
    }
}

