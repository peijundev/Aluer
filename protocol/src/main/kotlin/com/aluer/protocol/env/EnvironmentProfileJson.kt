package com.aluer.protocol.env

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Environment Profile 的 JSON 编解码入口。
 *
 * WHY：集中维护 Json 配置，避免各调用方各自构造 `Json` 导致宽容程度、默认值输出与 null 策略
 * 不一致。`ignoreUnknownKeys` 保证 Profile 新增字段后旧客户端仍能解析；`encodeDefaults`
 * 保证导出结果字段完整、便于审计；`explicitNulls = false` 避免可空字段输出 null 噪音。
 */
object EnvironmentProfileJson {

    /** 紧凑 JSON 编解码器，用于网络传输与日志输出。 */
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }

    /** 带缩进的 JSON 编解码器，用于导出给人工阅读或保存文件。 */
    val prettyJson: Json = Json(json) {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    /** 将 Profile 编码为紧凑 JSON 字符串。 */
    fun encode(profile: EnvironmentProfile): String =
        json.encodeToString(EnvironmentProfile.serializer(), profile)

    /** 将 Profile 编码为带缩进的可读 JSON 字符串。 */
    fun encodePretty(profile: EnvironmentProfile): String =
        prettyJson.encodeToString(EnvironmentProfile.serializer(), profile)

    /** 从 JSON 字符串解析 Profile；未知字段被忽略，缺失字段采用模型默认值。 */
    fun decode(raw: String): EnvironmentProfile =
        json.decodeFromString(EnvironmentProfile.serializer(), raw)

    /** 将 Profile 转为 [JsonElement]；供 YAML 映射、脱敏与二次加工复用。 */
    fun encodeToJsonElement(profile: EnvironmentProfile): JsonElement =
        json.encodeToJsonElement(EnvironmentProfile.serializer(), profile)

    /** 从 [JsonElement] 解析 Profile；要求根节点为 JSON 对象。 */
    fun decodeFromJsonElement(element: JsonElement): EnvironmentProfile {
        require(element is JsonObject) {
            "EnvironmentProfile 的 JSON 根节点必须是对象，实际为 ${element::class.simpleName}"
        }
        return json.decodeFromJsonElement(EnvironmentProfile.serializer(), element)
    }
}
