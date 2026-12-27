package com.aluer.protocol.agent

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Agent 协议 v2 定义。
 *
 * 与旧版 1.x（`com.aluer.agent.AgentMessage` 单行 JSON 自由载荷）相比，v2 协议统一采用
 * 带协议版本、消息类型、Agent 标识、可选请求关联标识的信封结构，载荷全部使用强类型
 * kotlinx.serialization DTO，并引入握手令牌校验与能力协商。
 *
 * 消息类型：
 * - Agent → 引擎：HANDSHAKE、HEARTBEAT、EVENT、METRICS、ALERT、COMMAND_RESULT、CONFIG_SYNC、ERROR
 * - 引擎 → Agent：HANDSHAKE_ACK（握手确认）、COMMAND、CONFIG_SYNC、ERROR
 */
const val AGENT_PROTOCOL_VERSION: Int = 2

/** 协议 v2 消息类型常量；服务端与 Agent 端共享，避免字符串散落各处。 */
object AgentMessageTypes {
    const val HANDSHAKE = "HANDSHAKE"
    const val HANDSHAKE_ACK = "HANDSHAKE_ACK"
    const val HEARTBEAT = "HEARTBEAT"
    const val EVENT = "EVENT"
    const val METRICS = "METRICS"
    const val ALERT = "ALERT"
    const val COMMAND = "COMMAND"
    const val COMMAND_RESULT = "COMMAND_RESULT"
    const val CONFIG_SYNC = "CONFIG_SYNC"
    const val ERROR = "ERROR"
}

/** 协议 v2 能力标识，用于握手阶段协商 Agent 支持的消息类型。 */
object AgentCapabilities {
    const val EVENTS = "events"
    const val METRICS = "metrics"
    const val COMMANDS = "commands"
    const val CONFIG_SYNC = "config_sync"
    const val ALERTS = "alerts"
}

/** 引擎下发给 Agent 的命令类型（与旧版命令语义保持一致）。 */
object AgentCommands {
    const val BAN_IP = "BAN_IP"
    const val BAN_PLAYER = "BAN_PLAYER"
    const val KICK = "KICK"
    const val CLEAR_LAG = "CLEAR_LAG"
    const val SET_SPAWN_RATE = "SET_SPAWN_RATE"
    const val ENABLE_WHITELIST = "ENABLE_WHITELIST"
    const val DISABLE_WHITELIST = "DISABLE_WHITELIST"
    const val BROADCAST = "BROADCAST"
    const val SAVE_ALL = "SAVE_ALL"
    const val EXECUTE = "EXECUTE"
}

/** 协议 v2 事件类型（与旧版监听器事件名保持一致）。 */
object AgentEvents {
    const val PLAYER_JOIN = "PLAYER_JOIN"
    const val PLAYER_QUIT = "PLAYER_QUIT"
    const val PLAYER_MOVE = "PLAYER_MOVE"
    const val PLAYER_TELEPORT = "PLAYER_TELEPORT"
    const val PLAYER_CHAT = "PLAYER_CHAT"
    const val PLAYER_COMMAND = "PLAYER_COMMAND"
    const val PLAYER_DAMAGE = "PLAYER_DAMAGE"
    const val PLAYER_FISH = "PLAYER_FISH"
    const val COMBAT_ATTACK = "COMBAT_ATTACK"
    const val COMBAT_DEATH = "COMBAT_DEATH"
    const val BLOCK_BREAK = "BLOCK_BREAK"
    const val BLOCK_PLACE = "BLOCK_PLACE"
    const val INVENTORY_CLICK = "INVENTORY_CLICK"
    const val INVENTORY_DRAG = "INVENTORY_DRAG"
    const val ENTITY_SPAWN = "ENTITY_SPAWN"
    const val ENTITY_PICKUP = "ENTITY_PICKUP"
    const val CHUNK_LOAD = "CHUNK_LOAD"
    const val CHUNK_UNLOAD = "CHUNK_UNLOAD"
}

/**
 * 协议 v2 统一消息信封。
 *
 * @property protocolVersion 协议版本，当前固定为 [AGENT_PROTOCOL_VERSION]
 * @property type 消息类型，取值见 [AgentMessageTypes]
 * @property agentId Agent 唯一标识，由 Agent 配置或服务端分配
 * @property requestId 请求关联标识，用于 COMMAND / COMMAND_RESULT 等请求-响应配对
 * @property timestamp 消息生成时间（epoch 毫秒）
 * @property payload 消息载荷，结构随消息类型变化
 */
@Serializable
data class AgentEnvelope(
    val protocolVersion: Int = AGENT_PROTOCOL_VERSION,
    val type: String,
    val agentId: String,
    val requestId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val payload: JsonObject = JsonObject(emptyMap())
)

/**
 * Agent 握手消息载荷。
 *
 * @property agentVersion Agent 插件版本
 * @property minecraftVersion 所在 Minecraft 服务端版本
 * @property serverBrand 服务端实现（Paper/Spigot/Purpur/Folia 等）
 * @property capabilities 声明的能力列表，取值见 [AgentCapabilities]
 * @property token 认证令牌；服务端配置令牌时校验失败应拒绝连接
 * @property serverPort 服务端监听端口（可选）
 */
@Serializable
data class AgentHandshakePayload(
    val agentVersion: String,
    val minecraftVersion: String,
    val serverBrand: String,
    val capabilities: List<String> = emptyList(),
    val token: String = "",
    val serverPort: Int? = null
)

/**
 * 引擎对握手的确认载荷。
 *
 * @property accepted 是否接受该 Agent 连接
 * @property serverTime 引擎当前时间（epoch 毫秒）
 * @property message 说明信息（拒绝时给出原因）
 */
@Serializable
data class AgentHandshakeAckPayload(
    val accepted: Boolean,
    val serverTime: Long = System.currentTimeMillis(),
    val message: String = ""
)

/** 心跳载荷；携带摘要指标便于管理界面展示。 */
@Serializable
data class AgentHeartbeatPayload(
    val status: String = "alive",
    val uptimeSeconds: Long = 0,
    val tps: Double? = null,
    val onlinePlayers: Int = 0
)

/** 事件消息载荷：`eventType` 为事件名，`data` 为事件字段对象。 */
@Serializable
data class AgentEventPayload(
    val eventType: String,
    val data: JsonObject = JsonObject(emptyMap())
)

/**
 * 指标消息载荷。
 *
 * @property source 指标来源：`bukkit` 表示来自服务端 API 实时值，`fallback` 表示 API 不可用时的降级值
 */
@Serializable
data class AgentMetricsPayload(
    val tps: Double,
    val onlinePlayers: Int = 0,
    val connections: Int? = null,
    val packetsPerSecond: Double? = null,
    val tickTime: Double? = null,
    val source: String = "bukkit",
    val uptimeSeconds: Long = 0
)

/** 告警消息载荷。 */
@Serializable
data class AgentAlertPayload(
    val alertType: String,
    val message: String,
    val confidence: Double = 0.5,
    val source: String = ""
)

/** 引擎下发给 Agent 的命令载荷。 */
@Serializable
data class AgentCommandPayload(
    val command: String,
    val target: String = "",
    val reason: String = "",
    val parameters: JsonObject = JsonObject(emptyMap())
)

/** Agent 命令执行结果载荷；通过信封 requestId 与命令关联。 */
@Serializable
data class AgentCommandResultPayload(
    val command: String = "",
    val success: Boolean,
    val details: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

/** 配置同步载荷：键值对形式，未知键由接收方忽略。 */
@Serializable
data class AgentConfigSyncPayload(
    val settings: JsonObject = JsonObject(emptyMap())
)

/** 错误载荷。 */
@Serializable
data class AgentErrorPayload(
    val code: String,
    val message: String,
    val requestId: String? = null
)

/** 协议错误码常量。 */
object AgentErrorCodes {
    const val INVALID_MESSAGE = "INVALID_MESSAGE"
    const val UNSUPPORTED_PROTOCOL = "UNSUPPORTED_PROTOCOL"
    const val AUTH_FAILED = "AUTH_FAILED"
    const val HANDSHAKE_REQUIRED = "HANDSHAKE_REQUIRED"
    const val UNKNOWN_MESSAGE_TYPE = "UNKNOWN_MESSAGE_TYPE"
    const val AGENT_ID_MISMATCH = "AGENT_ID_MISMATCH"
    const val LEGACY_PROTOCOL = "LEGACY_PROTOCOL"
}

/**
 * 协议 JSON 编解码与信封构造工具。
 *
 * 使用宽松解析（ignoreUnknownKeys）以便协议向前演进时旧端仍能兼容新增字段，
 * 同时不输出 null 字段以保持报文紧凑。
 */
object AgentProtocolJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    /** 将信封编码为单行 JSON 字符串，供 WebSocket 文本帧发送。 */
    fun encode(envelope: AgentEnvelope): String = json.encodeToString(AgentEnvelope.serializer(), envelope)

    /** 解析单行 JSON 字符串为信封对象；格式非法时抛出序列化异常，调用方统一捕获处理。 */
    fun decode(raw: String): AgentEnvelope = json.decodeFromString(AgentEnvelope.serializer(), raw)

    /** 将强类型载荷序列化为 JsonObject，统一走 kotlinx.serialization 保证字段命名一致。 */
    fun <T> payloadOf(serializer: KSerializer<T>, value: T): JsonObject =
        json.encodeToJsonElement(serializer, value) as JsonObject

    /** 将 JsonObject 载荷反序列化为强类型 DTO。 */
    fun <T> decodePayload(serializer: KSerializer<T>, payload: JsonObject): T =
        json.decodeFromJsonElement(serializer, payload)

    /** 构造握手信封的便捷方法，避免调用方重复拼装固定字段。 */
    fun handshake(agentId: String, payload: AgentHandshakePayload): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.HANDSHAKE,
            agentId = agentId,
            payload = payloadOf(AgentHandshakePayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造引擎侧握手确认信封。 */
    fun handshakeAck(agentId: String, payload: AgentHandshakeAckPayload): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.HANDSHAKE_ACK,
            agentId = agentId,
            payload = payloadOf(AgentHandshakeAckPayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造心跳信封。 */
    fun heartbeat(agentId: String, payload: AgentHeartbeatPayload = AgentHeartbeatPayload()): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.HEARTBEAT,
            agentId = agentId,
            payload = payloadOf(AgentHeartbeatPayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造事件信封。 */
    fun event(agentId: String, eventType: String, data: JsonObject = JsonObject(emptyMap())): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.EVENT,
            agentId = agentId,
            payload = payloadOf(AgentEventPayload.serializer(), AgentEventPayload(eventType, data)),
            timestamp = System.currentTimeMillis()
        )

    /** 构造指标信封。 */
    fun metrics(agentId: String, payload: AgentMetricsPayload): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.METRICS,
            agentId = agentId,
            payload = payloadOf(AgentMetricsPayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造告警信封。 */
    fun alert(agentId: String, payload: AgentAlertPayload): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.ALERT,
            agentId = agentId,
            payload = payloadOf(AgentAlertPayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造命令信封；requestId 用于后续 COMMAND_RESULT 关联。 */
    fun command(agentId: String, requestId: String, payload: AgentCommandPayload): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.COMMAND,
            agentId = agentId,
            requestId = requestId,
            payload = payloadOf(AgentCommandPayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造命令结果信封；必须携带原命令的 requestId。 */
    fun commandResult(agentId: String, requestId: String, payload: AgentCommandResultPayload): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.COMMAND_RESULT,
            agentId = agentId,
            requestId = requestId,
            payload = payloadOf(AgentCommandResultPayload.serializer(), payload),
            timestamp = System.currentTimeMillis()
        )

    /** 构造配置同步信封。 */
    fun configSync(agentId: String, settings: JsonObject): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.CONFIG_SYNC,
            agentId = agentId,
            payload = payloadOf(AgentConfigSyncPayload.serializer(), AgentConfigSyncPayload(settings)),
            timestamp = System.currentTimeMillis()
        )

    /** 构造错误信封。 */
    fun error(agentId: String, code: String, message: String, requestId: String? = null): AgentEnvelope =
        AgentEnvelope(
            type = AgentMessageTypes.ERROR,
            agentId = agentId,
            requestId = requestId,
            payload = payloadOf(AgentErrorPayload.serializer(), AgentErrorPayload(code, message, requestId)),
            timestamp = System.currentTimeMillis()
        )

    /** 构造携带单个字符串字段的测试/简单载荷，供协议层单元测试与占位消息使用。 */
    fun simplePayload(key: String, value: String): JsonObject =
        JsonObject(mapOf(key to JsonPrimitive(value)))
}
