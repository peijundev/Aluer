package com.aluer.protocol.acp

/**
 * ACP 协议常量与请求方法名。
 *
 * 所有方法名集中定义，避免客户端、测试 Mock 与后续引擎 SSE/WS 网关出现拼写漂移。
 */
const val ACP_PROTOCOL_VERSION: Int = 1

/**
 * ACP JSON-RPC 方法名常量。
 *
 * 按方向分为：
 * - Client -> Agent：initialize、authenticate、session/new、session/load、session/prompt、session/cancel；
 * - Agent -> Client：session/update（通知）、session/request_permission、fs 系列、terminal 系列、elicitation/create。
 */
object AcpMethods {
    const val INITIALIZE = "initialize"
    const val AUTHENTICATE = "authenticate"

    const val SESSION_NEW = "session/new"
    const val SESSION_LOAD = "session/load"
    const val SESSION_PROMPT = "session/prompt"
    const val SESSION_CANCEL = "session/cancel"

    const val SESSION_UPDATE = "session/update"
    const val SESSION_REQUEST_PERMISSION = "session/request_permission"

    const val FS_READ_TEXT_FILE = "fs/read_text_file"
    const val FS_WRITE_TEXT_FILE = "fs/write_text_file"

    const val TERMINAL_CREATE = "terminal/create"
    const val TERMINAL_OUTPUT = "terminal/output"
    const val TERMINAL_WAIT_FOR_EXIT = "terminal/wait_for_exit"
    const val TERMINAL_KILL = "terminal/kill"
    const val TERMINAL_RELEASE = "terminal/release"

    const val ELICITATION_CREATE = "elicitation/create"
}

/**
 * `session/update` 通知中 `update.sessionUpdate` 判别字段的取值常量。
 *
 * 使用字符串常量而非枚举，确保协议新增变体时旧代码仍能将其解析为 Unknown 变体并透传，
 * 不会因反序列化失败而中断整个会话事件流。
 */
object AcpSessionUpdateTypes {
    const val AGENT_MESSAGE_CHUNK = "agent_message_chunk"
    const val AGENT_THOUGHT_CHUNK = "agent_thought_chunk"
    const val USER_MESSAGE_CHUNK = "user_message_chunk"
    const val TOOL_CALL = "tool_call"
    const val TOOL_CALL_UPDATE = "tool_call_update"
    const val PLAN = "plan"
    const val AVAILABLE_COMMANDS_UPDATE = "available_commands_update"
    const val CURRENT_MODE_UPDATE = "current_mode_update"
    const val CONFIG_OPTION_UPDATE = "config_option_update"
    const val USAGE_UPDATE = "usage_update"
}
