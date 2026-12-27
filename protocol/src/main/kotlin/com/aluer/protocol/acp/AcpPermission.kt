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
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 权限选项：Agent 在 session/request_permission 中提供给客户端的选择项。
 *
 * @property optionId 选项唯一标识，客户端响应时回传
 * @property name 面向用户的选项名称
 * @property kind 选项类别，默认审批策略据此优先选择 allow_once / reject_once
 */
@Serializable
data class PermissionOption(
    val optionId: String,
    val name: String,
    val kind: PermissionOptionKind,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/request_permission 通知/请求参数。
 *
 * @property sessionId 权限请求所属会话
 * @property toolCall 触发权限请求的工具调用快照（可能缺少 content 等字段）
 * @property options Agent 提供的可选项，客户端必须原样回传其中一个 optionId 或返回 cancelled
 */
@Serializable
data class SessionRequestPermissionParams(
    val sessionId: String,
    val toolCall: AcpToolCallInfo? = null,
    val options: List<PermissionOption> = emptyList(),
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * 客户端对 session/request_permission 的处理结果。
 *
 * - [Selected]：用户/策略选择了某个选项，序列化为 `{"outcome":"selected","optionId":"..."}`；
 * - [Cancelled]：取消本轮 prompt 或无法决策时放弃，序列化为 `{"outcome":"cancelled"}`。
 */
@Serializable(with = RequestPermissionOutcomeSerializer::class)
sealed interface RequestPermissionOutcome {
    /** 选择某个选项。 */
    data class Selected(val optionId: String) : RequestPermissionOutcome

    /** 取消本次权限请求（例如 prompt 被取消或用户关闭弹窗）。 */
    data object Cancelled : RequestPermissionOutcome
}

/** session/request_permission 响应结果。 */
@Serializable
data class SessionRequestPermissionResponse(
    val outcome: RequestPermissionOutcome,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * [RequestPermissionOutcome] 的自定义序列化器。
 *
 * 规范中 outcome 自身带有 `outcome` 判别字段（selected/cancelled），
 * 使用手写编解码以精确匹配该嵌套结构。
 */
object RequestPermissionOutcomeSerializer : KSerializer<RequestPermissionOutcome> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("RequestPermissionOutcome")

    override fun serialize(encoder: Encoder, value: RequestPermissionOutcome) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("RequestPermissionOutcome 仅支持 JSON 编码")
        val obj: JsonObject = when (value) {
            is RequestPermissionOutcome.Selected -> buildJsonObject {
                put("outcome", "selected")
                put("optionId", value.optionId)
            }
            RequestPermissionOutcome.Cancelled -> buildJsonObject {
                put("outcome", "cancelled")
            }
        }
        jsonEncoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): RequestPermissionOutcome {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("RequestPermissionOutcome 仅支持 JSON 解码")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject
            ?: throw SerializationException("RequestPermissionOutcome 必须是 JSON 对象")
        val outcome = (obj["outcome"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("RequestPermissionOutcome 缺少 outcome 字段")
        return when (outcome) {
            "selected" -> {
                val optionId = (obj["optionId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?: throw SerializationException("selected outcome 缺少 optionId")
                RequestPermissionOutcome.Selected(optionId)
            }
            "cancelled" -> RequestPermissionOutcome.Cancelled
            // 未知 outcome 视作取消，避免把不确定状态误当作用户批准
            else -> RequestPermissionOutcome.Cancelled
        }
    }
}
