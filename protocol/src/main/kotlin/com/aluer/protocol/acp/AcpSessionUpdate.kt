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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** 计划条目优先级。 */
@JvmInline
@Serializable
value class PlanEntryPriority(val value: String) {
    override fun toString(): String = value

    companion object {
        val HIGH = PlanEntryPriority("high")
        val MEDIUM = PlanEntryPriority("medium")
        val LOW = PlanEntryPriority("low")
    }
}

/** 计划条目状态。 */
@JvmInline
@Serializable
value class PlanEntryStatus(val value: String) {
    override fun toString(): String = value

    companion object {
        val PENDING = PlanEntryStatus("pending")
        val IN_PROGRESS = PlanEntryStatus("in_progress")
        val COMPLETED = PlanEntryStatus("completed")
    }
}

/** 计划（plan）中的单个条目。 */
@Serializable
data class PlanEntry(
    val content: String,
    val priority: PlanEntryPriority = PlanEntryPriority.MEDIUM,
    val status: PlanEntryStatus = PlanEntryStatus.PENDING
)

/** 工具调用涉及的代码位置。line 为 1-based 行号，可缺省。 */
@Serializable
data class ToolCallLocation(
    val path: String,
    val line: Long? = null
)

/** 可用斜杠命令的输入提示。 */
@Serializable
data class AvailableCommandInput(
    val hint: String
)

/** Agent 向客户端公布的可用命令。 */
@Serializable
data class AvailableCommand(
    val name: String,
    val description: String,
    val input: AvailableCommandInput? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * 会话配置项（config_option_update 中的元素）。
 *
 * 不同 Agent 的配置项类型（布尔/枚举等）结构差异大，options/currentValue 使用 JsonElement
 * 保留原始结构，由 UI 层按 type 字段解释；待 TCK 细化。
 */
@Serializable
data class ConfigOption(
    val id: String,
    val name: String? = null,
    val description: String? = null,
    val type: String? = null,
    val currentValue: JsonElement? = null,
    val options: JsonElement? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** 用量统计中的费用信息。 */
@Serializable
data class UsageCost(
    val amount: Double,
    val currency: String
)

/** 工具调用的公共字段快照，用于权限请求等非 session/update 场景。 */
@Serializable
data class AcpToolCallInfo(
    val toolCallId: String,
    val title: String? = null,
    val kind: ToolKind? = null,
    val status: ToolCallStatus? = null,
    val content: List<ContentBlock>? = null,
    val locations: List<ToolCallLocation>? = null,
    val rawInput: JsonElement? = null,
    val rawOutput: JsonElement? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * session/update 通知中的 update 判别联合体。
 *
 * `update.sessionUpdate` 是唯一判别字段。子类实现 [sessionUpdateType] 提供判别值，
 * 由 [SessionUpdateSerializer] 统一写入/读取，避免在各子类字段中重复暴露该字段。
 */
@Serializable(with = SessionUpdateSerializer::class)
sealed interface SessionUpdate {
    /** 对应 `update.sessionUpdate` 的值。 */
    val sessionUpdateType: String

    /** Agent 回复正文的增量片段。 */
    @Serializable
    data class AgentMessageChunk(val content: ContentBlock) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.AGENT_MESSAGE_CHUNK
    }

    /** Agent 思考过程的增量片段。 */
    @Serializable
    data class AgentThoughtChunk(val content: ContentBlock) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.AGENT_THOUGHT_CHUNK
    }

    /** 用户消息回显片段（部分 Agent 用于会话回放/确认）。 */
    @Serializable
    data class UserMessageChunk(val content: ContentBlock) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.USER_MESSAGE_CHUNK
    }

    /**
     * 新的工具调用事件。
     *
     * @property kind 工具类型，供权限策略与 UI 图标归类
     * @property status 初始状态，通常为 pending 或 in_progress
     * @property content 工具输出内容块（文本/图片/diff/terminal/session）
     * @property locations 相关文件位置
     * @property rawInput Agent 原始输入参数（如命令、补丁），保留原始 JSON
     */
    @Serializable
    data class ToolCall(
        val toolCallId: String,
        val title: String,
        val kind: ToolKind = ToolKind.OTHER,
        val status: ToolCallStatus = ToolCallStatus.PENDING,
        val content: List<ContentBlock> = emptyList(),
        val locations: List<ToolCallLocation> = emptyList(),
        val rawInput: JsonElement? = null,
        val rawOutput: JsonElement? = null,
        @SerialName("_meta") val meta: JsonObject? = null
    ) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.TOOL_CALL
    }

    /**
     * 已有工具调用的增量更新。
     *
     * 所有字段可空：null 表示本更新未携带该字段（保持原值），与“显式空列表”区分。
     */
    @Serializable
    data class ToolCallUpdate(
        val toolCallId: String,
        val title: String? = null,
        val kind: ToolKind? = null,
        val status: ToolCallStatus? = null,
        val content: List<ContentBlock>? = null,
        val locations: List<ToolCallLocation>? = null,
        val rawInput: JsonElement? = null,
        val rawOutput: JsonElement? = null,
        @SerialName("_meta") val meta: JsonObject? = null
    ) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.TOOL_CALL_UPDATE
    }

    /** 计划更新事件。 */
    @Serializable
    data class Plan(val entries: List<PlanEntry> = emptyList()) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.PLAN
    }

    /** 可用命令列表更新。 */
    @Serializable
    data class AvailableCommandsUpdate(
        val availableCommands: List<AvailableCommand> = emptyList()
    ) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.AVAILABLE_COMMANDS_UPDATE
    }

    /** 当前模式更新（如 default / plan / acceptEdits）。 */
    @Serializable
    data class CurrentModeUpdate(val currentModeId: String) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.CURRENT_MODE_UPDATE
    }

    /** 会话配置项更新。 */
    @Serializable
    data class ConfigOptionUpdate(val configOptions: List<ConfigOption> = emptyList()) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.CONFIG_OPTION_UPDATE
    }

    /** 用量更新（token 用量与可选费用）。 */
    @Serializable
    data class UsageUpdate(
        val used: Long = 0,
        val size: Long = 0,
        val cost: UsageCost? = null
    ) : SessionUpdate {
        override val sessionUpdateType: String get() = AcpSessionUpdateTypes.USAGE_UPDATE
    }

    /** 未知 sessionUpdate 变体，保留原始 JSON 供上层日志或透传。 */
    data class Unknown(
        override val sessionUpdateType: String,
        val raw: JsonObject
    ) : SessionUpdate
}

/**
 * session/update 通知的 params。
 *
 * @property sessionId 事件所属会话，客户端据此路由到对应会话的 Flow
 * @property update 具体的会话更新内容
 */
@Serializable
data class SessionUpdateParams(
    val sessionId: String,
    val update: SessionUpdate,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * [SessionUpdate] 自定义序列化器。
 *
 * 编码时先序列化对应子类，再向 JSON 对象补充 `sessionUpdate` 判别字段；
 * 解码时先读取判别字段，再按类型分派到子类序列化器，未知类型降级为 [SessionUpdate.Unknown]。
 */
object SessionUpdateSerializer : KSerializer<SessionUpdate> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SessionUpdate")

    override fun serialize(encoder: Encoder, value: SessionUpdate) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: throw SerializationException("SessionUpdate 仅支持 JSON 编码")
        val element = when (value) {
            is SessionUpdate.AgentMessageChunk ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.AgentMessageChunk.serializer(), value)
            is SessionUpdate.AgentThoughtChunk ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.AgentThoughtChunk.serializer(), value)
            is SessionUpdate.UserMessageChunk ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.UserMessageChunk.serializer(), value)
            is SessionUpdate.ToolCall ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.ToolCall.serializer(), value)
            is SessionUpdate.ToolCallUpdate ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.ToolCallUpdate.serializer(), value)
            is SessionUpdate.Plan ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.Plan.serializer(), value)
            is SessionUpdate.AvailableCommandsUpdate ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.AvailableCommandsUpdate.serializer(), value)
            is SessionUpdate.CurrentModeUpdate ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.CurrentModeUpdate.serializer(), value)
            is SessionUpdate.ConfigOptionUpdate ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.ConfigOptionUpdate.serializer(), value)
            is SessionUpdate.UsageUpdate ->
                AcpJson.json.encodeToJsonElement(SessionUpdate.UsageUpdate.serializer(), value)
            is SessionUpdate.Unknown -> value.raw
        }.jsonObject
        val withDiscriminator = JsonObject(
            element + ("sessionUpdate" to JsonPrimitive(value.sessionUpdateType))
        )
        jsonEncoder.encodeJsonElement(withDiscriminator)
    }

    override fun deserialize(decoder: Decoder): SessionUpdate {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("SessionUpdate 仅支持 JSON 解码")
        val element = jsonDecoder.decodeJsonElement()
        val obj = element as? JsonObject
            ?: throw SerializationException("SessionUpdate 必须是 JSON 对象")
        val type = (obj["sessionUpdate"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("SessionUpdate 缺少字符串类型的 sessionUpdate 字段")
        return when (type) {
            AcpSessionUpdateTypes.AGENT_MESSAGE_CHUNK ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.AgentMessageChunk.serializer(), obj)
            AcpSessionUpdateTypes.AGENT_THOUGHT_CHUNK ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.AgentThoughtChunk.serializer(), obj)
            AcpSessionUpdateTypes.USER_MESSAGE_CHUNK ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.UserMessageChunk.serializer(), obj)
            AcpSessionUpdateTypes.TOOL_CALL ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.ToolCall.serializer(), obj)
            AcpSessionUpdateTypes.TOOL_CALL_UPDATE ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.ToolCallUpdate.serializer(), obj)
            AcpSessionUpdateTypes.PLAN ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.Plan.serializer(), obj)
            AcpSessionUpdateTypes.AVAILABLE_COMMANDS_UPDATE ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.AvailableCommandsUpdate.serializer(), obj)
            AcpSessionUpdateTypes.CURRENT_MODE_UPDATE ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.CurrentModeUpdate.serializer(), obj)
            AcpSessionUpdateTypes.CONFIG_OPTION_UPDATE ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.ConfigOptionUpdate.serializer(), obj)
            AcpSessionUpdateTypes.USAGE_UPDATE ->
                AcpJson.json.decodeFromJsonElement(SessionUpdate.UsageUpdate.serializer(), obj)
            else -> SessionUpdate.Unknown(
                sessionUpdateType = type,
                // 判别字段由 sessionUpdateType 承载，raw 中移除它以保持编解码往返一致
                raw = JsonObject(obj - "sessionUpdate")
            )
        }
    }
}

/**
 * 将 [SessionUpdate] 的 type 字符串提取为 JsonObject 中可复用的判别字段，
 * 供测试断言与日志输出使用。
 */
internal fun sessionUpdateTypeOf(obj: JsonObject): String? =
    (obj["sessionUpdate"] as? JsonPrimitive)?.contentOrNull
