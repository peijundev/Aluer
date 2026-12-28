package com.aluer.protocol.log

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 统一日志来源标识；与桌面日志筛选、安装终端过滤共用。 */
object LogSources {
    const val ENGINE = "engine"
    const val MINECRAFT = "minecraft"
    const val INSTALLER = "installer"
    const val ACP = "acp"
    const val DESKTOP = "desktop"

    val ALL: List<String> = listOf(ENGINE, MINECRAFT, INSTALLER, ACP, DESKTOP)
}

/** 日志级别工具：归一化、排序与解析。 */
object LogLevels {
    const val TRACE = "TRACE"
    const val DEBUG = "DEBUG"
    const val INFO = "INFO"
    const val WARN = "WARN"
    const val ERROR = "ERROR"

    val ORDERED: List<String> = listOf(TRACE, DEBUG, INFO, WARN, ERROR)

    /** 将任意日志级别文本归一化为标准级别；未知值按 INFO 处理。 */
    fun normalize(raw: String?): String = when (raw?.trim()?.uppercase()) {
        "TRACE", "FINEST", "FINER" -> TRACE
        "DEBUG", "FINE" -> DEBUG
        "WARN", "WARNING" -> WARN
        "ERROR", "SEVERE", "FATAL" -> ERROR
        else -> INFO
    }

    /** 数值越小越详细；未知级别按 INFO。 */
    fun rank(level: String?): Int = when (normalize(level)) {
        TRACE -> 0
        DEBUG -> 1
        INFO -> 2
        WARN -> 3
        ERROR -> 4
        else -> 2
    }

    fun atLeast(level: String?, minimum: String?): Boolean {
        if (minimum.isNullOrBlank()) return true
        return rank(level) >= rank(minimum)
    }
}

/**
 * 引擎日志事件统一 DTO。
 *
 * WHY：引擎、受管 Minecraft 服务端、安装器、ACP 子进程与桌面本地日志共用同一结构，
 * 历史查询、SSE 推送与桌面渲染无需各自维护一套模型；未知字段通过 Json 前向兼容。
 */
@Serializable
data class LogEntry(
    val seq: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val level: String = LogLevels.INFO,
    val source: String = LogSources.ENGINE,
    val logger: String = "",
    val thread: String = "",
    val message: String = "",
    val fields: Map<String, String> = emptyMap(),
    val throwable: String? = null,
)

/** 日志 SSE 协议 JSON 编解码配置。 */
object LogProtocolJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(entry: LogEntry): String = json.encodeToString(LogEntry.serializer(), entry)

    fun decode(raw: String): LogEntry = json.decodeFromString(LogEntry.serializer(), raw)

    fun encodeList(entries: List<LogEntry>): String = json.encodeToString(
        kotlinx.serialization.builtins.ListSerializer(LogEntry.serializer()),
        entries,
    )
}
