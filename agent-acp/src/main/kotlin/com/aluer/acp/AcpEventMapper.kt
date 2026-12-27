package com.aluer.acp

import com.aluer.protocol.acp.AvailableCommand
import com.aluer.protocol.acp.ConfigOption
import com.aluer.protocol.acp.ContentBlock
import com.aluer.protocol.acp.PlanEntry
import com.aluer.protocol.acp.SessionUpdate
import com.aluer.protocol.acp.SessionUpdateParams
import com.aluer.protocol.acp.ToolCallLocation
import com.aluer.protocol.acp.ToolCallStatus
import com.aluer.protocol.acp.ToolKind
import com.aluer.protocol.acp.UsageCost
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 引擎内部统一事件模型。
 *
 * WHY 需要独立于协议 [SessionUpdate] 的映射层：
 * - 协议 DTO 严格跟随 ACP 版本演进，字段命名偏协议化；
 * - 引擎 SSE/WS 推送与桌面 UI 需要稳定的内部事件契约，后续协议新增字段时只需扩展映射器，
 *   不会让下游到处感知协议细节；
 * - 将判别联合体转换为具名 sealed 子类，便于引擎按事件类型做路由/持久化/广播。
 *
 * 每个事件都携带 [sessionId]，方便按会话分区推送给前端。
 */
sealed interface AcpEvent {
    /** 事件所属会话标识。 */
    val sessionId: String

    /** Agent 回复正文增量片段。 */
    data class MessageChunk(
        override val sessionId: String,
        val content: ContentBlock
    ) : AcpEvent

    /** Agent 思考过程增量片段。 */
    data class ThoughtChunk(
        override val sessionId: String,
        val content: ContentBlock
    ) : AcpEvent

    /** 用户消息回显片段。 */
    data class UserMessageChunk(
        override val sessionId: String,
        val content: ContentBlock
    ) : AcpEvent

    /** 新的工具调用已开始。 */
    data class ToolCallStarted(
        override val sessionId: String,
        val toolCallId: String,
        val title: String,
        val kind: ToolKind,
        val status: ToolCallStatus,
        val content: List<ContentBlock>,
        val locations: List<ToolCallLocation>,
        val rawInput: JsonElement?,
        val rawOutput: JsonElement?
    ) : AcpEvent

    /** 已有工具调用的增量更新；未携带字段保持 null。 */
    data class ToolCallUpdated(
        override val sessionId: String,
        val toolCallId: String,
        val title: String?,
        val kind: ToolKind?,
        val status: ToolCallStatus?,
        val content: List<ContentBlock>?,
        val locations: List<ToolCallLocation>?,
        val rawInput: JsonElement?,
        val rawOutput: JsonElement?
    ) : AcpEvent

    /** 计划（plan）整体更新。 */
    data class PlanUpdated(
        override val sessionId: String,
        val entries: List<PlanEntry>
    ) : AcpEvent

    /** 可用命令列表更新。 */
    data class AvailableCommandsUpdated(
        override val sessionId: String,
        val commands: List<AvailableCommand>
    ) : AcpEvent

    /** 当前模式变更。 */
    data class ModeUpdated(
        override val sessionId: String,
        val modeId: String
    ) : AcpEvent

    /** 会话配置项更新。 */
    data class ConfigOptionsUpdated(
        override val sessionId: String,
        val configOptions: List<ConfigOption>
    ) : AcpEvent

    /** 用量更新。 */
    data class UsageUpdated(
        override val sessionId: String,
        val used: Long,
        val size: Long,
        val cost: UsageCost?
    ) : AcpEvent

    /** 未识别的协议更新，保留原始 JSON 供日志/透传。 */
    data class UnknownUpdate(
        override val sessionId: String,
        val sessionUpdate: String,
        val raw: JsonObject
    ) : AcpEvent
}

/**
 * session/update 到内部 [AcpEvent] 的映射器。
 *
 * 返回列表而不是单个事件，是为了给后续“一个协议更新拆分为多个 UI 事件”预留扩展点；
 * 当前每个变体映射为单元素列表。无状态，可安全复用。
 */
class AcpEventMapper {
    /** 映射单个协议更新。 */
    fun map(sessionId: String, update: SessionUpdate): List<AcpEvent> = listOf(
        when (update) {
            is SessionUpdate.AgentMessageChunk -> AcpEvent.MessageChunk(sessionId, update.content)
            is SessionUpdate.AgentThoughtChunk -> AcpEvent.ThoughtChunk(sessionId, update.content)
            is SessionUpdate.UserMessageChunk -> AcpEvent.UserMessageChunk(sessionId, update.content)
            is SessionUpdate.ToolCall -> AcpEvent.ToolCallStarted(
                sessionId = sessionId,
                toolCallId = update.toolCallId,
                title = update.title,
                kind = update.kind,
                status = update.status,
                content = update.content,
                locations = update.locations,
                rawInput = update.rawInput,
                rawOutput = update.rawOutput
            )
            is SessionUpdate.ToolCallUpdate -> AcpEvent.ToolCallUpdated(
                sessionId = sessionId,
                toolCallId = update.toolCallId,
                title = update.title,
                kind = update.kind,
                status = update.status,
                content = update.content,
                locations = update.locations,
                rawInput = update.rawInput,
                rawOutput = update.rawOutput
            )
            is SessionUpdate.Plan -> AcpEvent.PlanUpdated(sessionId, update.entries)
            is SessionUpdate.AvailableCommandsUpdate ->
                AcpEvent.AvailableCommandsUpdated(sessionId, update.availableCommands)
            is SessionUpdate.CurrentModeUpdate -> AcpEvent.ModeUpdated(sessionId, update.currentModeId)
            is SessionUpdate.ConfigOptionUpdate -> AcpEvent.ConfigOptionsUpdated(sessionId, update.configOptions)
            is SessionUpdate.UsageUpdate -> AcpEvent.UsageUpdated(
                sessionId = sessionId,
                used = update.used,
                size = update.size,
                cost = update.cost
            )
            is SessionUpdate.Unknown -> AcpEvent.UnknownUpdate(sessionId, update.sessionUpdateType, update.raw)
        }
    )

    /** 映射 session/update 通知参数。 */
    fun map(params: SessionUpdateParams): List<AcpEvent> = map(params.sessionId, params.update)

    /** 批量映射多条更新，保持输入顺序。 */
    fun mapAll(sessionId: String, updates: List<SessionUpdate>): List<AcpEvent> =
        updates.flatMap { map(sessionId, it) }
}
