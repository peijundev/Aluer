package com.aluer.desktop.data

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogProtocolJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** 桌面端日志历史响应模型。 */
data class LogHistoryPage(
    val items: List<LogEntry>,
    val latestSeq: Long,
    val oldestSeq: Long,
    val dropped: Int,
)

/** 日志 API JSON 解析工具；对字段缺失保持前向兼容。 */
object LogModels {
    fun parseEntry(element: JsonElement): LogEntry? {
        val obj = element as? JsonObject ?: return null
        return runCatching {
            val seq = obj["seq"]?.jsonPrimitive?.longOrNull ?: 0L
            val timestamp = obj["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L
            val level = obj["level"]?.jsonPrimitive?.content ?: "INFO"
            val source = obj["source"]?.jsonPrimitive?.content ?: "engine"
            val logger = obj["logger"]?.jsonPrimitive?.content ?: ""
            val thread = obj["thread"]?.jsonPrimitive?.content ?: ""
            val message = obj["message"]?.jsonPrimitive?.content ?: ""
            val throwable = obj["throwable"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content
            val fields = obj["fields"]?.jsonObject?.mapValues { (_, v) -> v.jsonPrimitive.content } ?: emptyMap()
            LogEntry(seq, timestamp, level, source, logger, thread, message, fields, throwable)
        }.getOrNull()
    }

    fun parseHistory(element: JsonElement): LogHistoryPage {
        val obj = element as? JsonObject ?: return LogHistoryPage(emptyList(), 0, 0, 0)
        val items = obj["items"]?.jsonArray?.mapNotNull { parseEntry(it) } ?: emptyList()
        return LogHistoryPage(
            items = items,
            latestSeq = obj["latestSeq"]?.jsonPrimitive?.longOrNull ?: items.maxOfOrNull { it.seq } ?: 0L,
            oldestSeq = obj["oldestSeq"]?.jsonPrimitive?.longOrNull ?: 0L,
            dropped = obj["dropped"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0,
        )
    }

    fun parseVerbose(element: JsonElement): Boolean? {
        val obj = element as? JsonObject ?: return null
        return (obj["verbose"] as? JsonPrimitive)?.booleanOrNull
    }
}
