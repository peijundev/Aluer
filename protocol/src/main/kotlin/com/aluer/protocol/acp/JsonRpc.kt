package com.aluer.protocol.acp

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject

/**
 * ACP（Agent Client Protocol）传输统一采用 JSON-RPC 2.0。
 *
 * 本地 Agent 通常以子进程形式运行，客户端通过 stdin/stdout 以“一行一条 JSON 消息”
 * 的方式与其通信（NDJSON framing）。JSON-RPC 规范允许消息间任意换行，但按行分帧是
 * 本地 stdio 场景最稳定、可流式读取的做法；若官方 ACP TCK 对分帧有更严格要求，可在此层
 * 替换为 Content-Length 等长度前缀方案，而不影响上层的 DTO 与调用代码。
 */
object JsonRpcVersion {
    /** JSON-RPC 2.0 固定版本字符串。 */
    const val VERSION = "2.0"
}

/**
 * JSON-RPC 2.0 标准错误码。
 *
 * 除标准保留错误码外，下方还定义了 Aluer 客户端回调（fs/terminal）返回给 Agent 时使用的
 * 扩展错误码，便于 Agent 区分“参数错误”与“沙箱拒绝/IO 失败”等业务语义。
 */
object JsonRpcErrorCodes {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603

    /** 服务端自定义错误区间起点（-32000 ~ -32099）。 */
    const val SERVER_ERROR = -32000

    /** fs 回调：路径越出工作区沙箱或文件大小超过限制。 */
    const val FS_ACCESS_DENIED = -32010

    /** fs 回调：文件不存在或读写失败。 */
    const val FS_IO_ERROR = -32011

    /** terminal 回调：terminalId 不存在或已释放。 */
    const val TERMINAL_NOT_FOUND = -32020

    /** 客户端不支持的扩展回调（如 elicitation/create）。 */
    const val UNSUPPORTED = -32030
}

/**
 * JSON-RPC 2.0 的 `id` 字段，可以是字符串或数字。
 *
 * WHY 用密封类而不是 `String`/`Long` 直接混用：响应必须按原始类型精确匹配请求 id
 * （字符串 "1" 与数字 1 在 JSON-RPC 中并不等价）。同时数字 id 会被序列化为 JSON 数字，
 * 满足标准要求；而无需担心被统一转成字符串后对端无法匹配。
 */
@Serializable(with = JsonRpcIdSerializer::class)
sealed class JsonRpcId {
    /** 字符串形式的请求 id，对端原样回传时应匹配同一类型。 */
    data class StringId(val value: String) : JsonRpcId() {
        override fun toString(): String = value
    }

    /** 数字形式的请求 id；以 Long 保存可覆盖常见的自增请求序号。 */
    data class NumberId(val value: Long) : JsonRpcId() {
        override fun toString(): String = value.toString()
    }

    /** 返回用于日志、挂起表展示的文本形式。 */
    fun asString(): String = when (this) {
        is StringId -> value
        is NumberId -> value.toString()
    }

    companion object {
        /** 由 Long 构造数字 id。 */
        fun of(value: Long): JsonRpcId = NumberId(value)

        /** 由 Int 构造数字 id。 */
        fun of(value: Int): JsonRpcId = NumberId(value.toLong())

        /** 由 String 构造字符串 id。 */
        fun of(value: String): JsonRpcId = StringId(value)
    }
}

/**
 * [JsonRpcId] 的自定义序列化器。
 *
 * 解码时依据 JSON 原始类型区分字符串与数字，避免把数字 id 误读成字符串；
 * 遇到既非字符串又非合法整数的数字时退化为字符串保存，保证不会因对端使用异常格式而崩溃。
 */
object JsonRpcIdSerializer : KSerializer<JsonRpcId> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun serialize(encoder: Encoder, value: JsonRpcId) {
        val jsonEncoder = encoder as? kotlinx.serialization.json.JsonEncoder
            ?: throw SerializationException("JsonRpcId 仅支持 JSON 编码")
        val element: JsonElement = when (value) {
            is JsonRpcId.StringId -> JsonPrimitive(value.value)
            is JsonRpcId.NumberId -> JsonPrimitive(value.value)
        }
        jsonEncoder.encodeJsonElement(element)
    }

    override fun deserialize(decoder: Decoder): JsonRpcId {
        val jsonDecoder = decoder as? kotlinx.serialization.json.JsonDecoder
            ?: throw SerializationException("JsonRpcId 仅支持 JSON 解码")
        val element = jsonDecoder.decodeJsonElement()
        val primitive = element as? JsonPrimitive
            ?: throw SerializationException("JSON-RPC id 必须是字符串或数字，实际为 $element")
        if (primitive is JsonNull) {
            throw SerializationException("JSON-RPC id 不能为 null")
        }
        return if (primitive.isString) {
            JsonRpcId.StringId(primitive.content)
        } else {
            primitive.content.toLongOrNull()?.let { JsonRpcId.NumberId(it) }
                ?: JsonRpcId.StringId(primitive.content)
        }
    }
}

/** JSON-RPC 消息公共标记接口，便于 transport 层统一分派与日志记录。 */
sealed interface JsonRpcMessage

/**
 * JSON-RPC 2.0 请求：携带 `method` 与 `id`，期待对端返回同 id 的响应。
 *
 * @property params 参数既可以是对象也可以是数组；ACP 全部方法均使用对象参数。
 */
@Serializable
data class JsonRpcRequest(
    val jsonrpc: String = JsonRpcVersion.VERSION,
    val id: JsonRpcId,
    val method: String,
    val params: JsonElement? = null
) : JsonRpcMessage {
    /** 以对象形式返回 params；非对象时返回 null，方便调用方做参数校验。 */
    fun paramsObjectOrNull(): JsonObject? = params as? JsonObject
}

/**
 * JSON-RPC 2.0 通知：没有 `id`，对端不应返回响应。
 *
 * ACP 中 `session/update` 与 `session/cancel` 都属于通知。
 */
@Serializable
data class JsonRpcNotification(
    val jsonrpc: String = JsonRpcVersion.VERSION,
    val method: String,
    val params: JsonElement? = null
) : JsonRpcMessage {
    /** 以对象形式返回 params；非对象时返回 null。 */
    fun paramsObjectOrNull(): JsonObject? = params as? JsonObject
}

/**
 * JSON-RPC 2.0 错误对象。
 *
 * @property code 错误码，见 [JsonRpcErrorCodes]
 * @property message 人类可读错误描述
 * @property data 可选结构化错误数据
 */
@Serializable
data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null
)

/**
 * JSON-RPC 2.0 响应：`result` 与 `error` 二选一。
 *
 * 解析错误时对端可能返回 `"id": null`，因此这里 id 可空；正常响应 id 必须与请求一致。
 */
@Serializable
data class JsonRpcResponse(
    val jsonrpc: String = JsonRpcVersion.VERSION,
    val id: JsonRpcId? = null,
    val result: JsonElement? = null,
    val error: JsonRpcError? = null
) : JsonRpcMessage {
    /** 是否成功响应（无 error 字段）。 */
    val isSuccess: Boolean get() = error == null

    companion object {
        /** 构造成功响应，result 为已编码的 JSON 元素。 */
        fun success(id: JsonRpcId?, result: JsonElement? = null): JsonRpcResponse =
            JsonRpcResponse(id = id, result = result)

        /** 构造错误响应，便于 transport 与回调处理器统一生成错误报文。 */
        fun failure(id: JsonRpcId?, code: Int, message: String, data: JsonElement? = null): JsonRpcResponse =
            JsonRpcResponse(id = id, error = JsonRpcError(code = code, message = message, data = data))
    }
}

/**
 * JSON-RPC 报文的解析异常。
 *
 * 独立于 kotlinx.serialization 的异常类型，方便 transport 将其区分为“传输层收到非法报文”
 * 并回写 PARSE_ERROR / INVALID_REQUEST 错误响应。
 */
class JsonRpcParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * 对端返回 JSON-RPC 错误时抛出的异常。
 *
 * 调用方（如 AcpClient）无需再手动检查响应中的 error 字段，直接捕获该异常即可拿到
 * 原始错误码、消息与结构化 data。
 */
class JsonRpcException(
    val code: Int,
    override val message: String,
    val data: JsonElement? = null
) : RuntimeException("JSON-RPC 错误 $code: $message")

/**
 * ACP 协议层公共 JSON 配置。
 *
 * WHY 使用宽松解析：
 * 1. `ignoreUnknownKeys`：ACP 仍在快速演进，未来 Agent 新增字段不能导致旧客户端解析失败；
 * 2. `encodeDefaults`：默认值也需要显式下发（例如 capabilities 中的 false 能力声明），
 *    避免对端把“未声明”误解为“未实现”；
 * 3. `explicitNulls = false`：可选字段为 null 时不输出，保持报文紧凑并兼容严格服务端。
 */
object AcpJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
        coerceInputValues = true
    }

    /** 将已序列化的 DTO 转为 JsonElement，供通知/请求 params 字段使用。 */
    fun <T> encodeToElement(serializer: KSerializer<T>, value: T): JsonElement =
        json.encodeToJsonElement(serializer, value)

    /** 从 JsonElement 还原 DTO；字段缺失或类型不匹配时抛出 SerializationException。 */
    fun <T> decodeFromElement(serializer: KSerializer<T>, element: JsonElement?): T {
        val target = element ?: JsonObject(emptyMap())
        return json.decodeFromJsonElement(serializer, target)
    }
}

/**
 * JSON-RPC 2.0 报文编解码器。
 *
 * 负责在“强类型消息对象”和“单行 JSON 文本”之间转换，并依据 `method`/`id`/`result`/`error`
 * 的存在性将入站报文分类为请求、通知或响应。分类逻辑手写而不是依赖多态序列化，
 * 是因为 JSON-RPC 响应没有显式判别字段，只能通过结构特征判断。
 */
object JsonRpcCodec {
    /**
     * 将任意 JSON-RPC 消息编码为单行 JSON 文本。
     *
     * 响应 id 为 null（解析错误场景）时显式写入 `"id": null`，遵循 JSON-RPC 2.0 规范。
     */
    fun encode(message: JsonRpcMessage): String = AcpJson.json.encodeToString(JsonElement.serializer(), encodeElement(message))

    /** 将消息编码为 JsonElement，transport 可直接用于构造其他报文或写入流。 */
    fun encodeElement(message: JsonRpcMessage): JsonElement = when (message) {
        is JsonRpcRequest -> AcpJson.json.encodeToJsonElement(JsonRpcRequest.serializer(), message)
        is JsonRpcNotification -> AcpJson.json.encodeToJsonElement(JsonRpcNotification.serializer(), message)
        is JsonRpcResponse -> {
            val base = AcpJson.json.encodeToJsonElement(JsonRpcResponse.serializer(), message).jsonObject
            val patched = base.toMutableMap()
            if (message.id == null) {
                // explicitNulls=false 会省略 id，但 JSON-RPC 解析错误响应要求保留 "id": null
                patched["id"] = JsonNull
            }
            if (message.error == null && !patched.containsKey("result")) {
                // JSON-RPC 成功响应必须包含 result 成员；result 为 null 时也需显式输出
                patched["result"] = JsonNull
            }
            JsonObject(patched)
        }
    }

    /**
     * 解析单行 JSON 文本为 JSON-RPC 消息。
     *
     * @throws JsonRpcParseException 文本不是合法 JSON、缺少 jsonrpc 版本或结构不完整时抛出
     */
    fun decode(raw: String): JsonRpcMessage {
        val element = try {
            AcpJson.json.parseToJsonElement(raw)
        } catch (e: Exception) {
            throw JsonRpcParseException("无法解析 JSON 报文: ${e.message}", e)
        }
        return decode(element)
    }

    /**
     * 从已解析的 JsonElement 分类 JSON-RPC 消息。
     *
     * 分类规则：
     * - 含字符串 `method` 且 `id` 非 null -> 请求；
     * - 含字符串 `method` 但无 `id` -> 通知；
     * - 否则若含 `result` 或 `error` -> 响应。
     */
    fun decode(element: JsonElement): JsonRpcMessage {
        val obj = element as? JsonObject
            ?: throw JsonRpcParseException("JSON-RPC 报文必须是 JSON 对象")
        val version = (obj["jsonrpc"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (version != JsonRpcVersion.VERSION) {
            throw JsonRpcParseException("不支持的 JSON-RPC 版本: $version")
        }
        val rawId = obj["id"]?.takeIf { it !is JsonNull }
        val parsedId = rawId?.let {
            try {
                AcpJson.json.decodeFromJsonElement(JsonRpcId.serializer(), it)
            } catch (e: Exception) {
                throw JsonRpcParseException("非法 JSON-RPC id: $it", e)
            }
        }
        val methodElement = obj["method"]
        if (methodElement != null) {
            val method = (methodElement as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw JsonRpcParseException("JSON-RPC method 必须是字符串")
            val params = obj["params"]?.takeIf { it !is JsonNull }
            return if (parsedId != null) {
                JsonRpcRequest(id = parsedId, method = method, params = params)
            } else {
                JsonRpcNotification(method = method, params = params)
            }
        }
        if (!obj.containsKey("result") && !obj.containsKey("error")) {
            throw JsonRpcParseException("JSON-RPC 报文既无 method 也无 result/error")
        }
        val error = obj["error"]?.takeIf { it !is JsonNull }?.let {
            try {
                AcpJson.json.decodeFromJsonElement(JsonRpcError.serializer(), it)
            } catch (e: Exception) {
                throw JsonRpcParseException("非法 JSON-RPC error 对象: $it", e)
            }
        }
        val result = obj["result"]?.takeIf { it !is JsonNull }
        return JsonRpcResponse(id = parsedId, result = result, error = error)
    }

    /** 构造标准解析错误响应；id 通常为 null。 */
    fun parseError(message: String = "Parse error"): JsonRpcResponse =
        JsonRpcResponse.failure(null, JsonRpcErrorCodes.PARSE_ERROR, message)

    /** 构造非法请求错误响应，回显已解析出的 id（若有）。 */
    fun invalidRequest(id: JsonRpcId?, message: String = "Invalid Request"): JsonRpcResponse =
        JsonRpcResponse.failure(id, JsonRpcErrorCodes.INVALID_REQUEST, message)

    /** 构造布尔/数组类型的便捷检查：判断 JsonElement 是否为非 null 的 JsonArray。 */
    fun isArray(element: JsonElement?): Boolean = element is JsonArray
}
