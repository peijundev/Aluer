package com.aluer.protocol.acp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * fs/read_text_file 请求参数（Agent -> Client）。
 *
 * @property sessionId 所属会话，用于权限/审计上下文
 * @property path 目标文件路径；客户端必须用 PathSandbox 校验其位于工作区内
 * @property line 可选起始行号（1-based）
 * @property limit 可选最大读取行数
 */
@Serializable
data class ReadTextFileParams(
    val sessionId: String,
    val path: String,
    val line: Int? = null,
    val limit: Int? = null,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** fs/read_text_file 响应结果：文件文本内容。 */
@Serializable
data class ReadTextFileResponse(
    val content: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/**
 * fs/write_text_file 请求参数（Agent -> Client）。
 *
 * @property sessionId 所属会话
 * @property path 目标文件路径；客户端必须用 PathSandbox 校验其位于工作区内
 * @property content 写入的完整文本内容（覆盖语义）
 */
@Serializable
data class WriteTextFileParams(
    val sessionId: String,
    val path: String,
    val content: String,
    @SerialName("_meta") val meta: JsonObject? = null
)

/** fs/write_text_file 响应结果：无业务字段，保留 `_meta` 兼容扩展。 */
@Serializable
data class WriteTextFileResponse(
    @SerialName("_meta") val meta: JsonObject? = null
)
