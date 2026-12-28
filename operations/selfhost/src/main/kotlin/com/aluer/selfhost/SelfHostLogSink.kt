package com.aluer.selfhost

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import org.slf4j.LoggerFactory

/**
 * 自托管安装/受管服务端日志出口。
 *
 * WHY：operations:selfhost 不能被 engine-server 反向依赖，因此通过函数式接口注入；
 * engine-server 装配时传入 `EngineLogHub.hub::publish`，测试时可替换为记录型实现。
 */
fun interface SelfHostLogSink {
    fun publish(entry: LogEntry)
}

/**
 * 默认日志出口：写入 SLF4J 日志。
 *
 * logger 名称刻意使用 `com.aluer.selfhost.installer` 与 `com.aluer.selfhost.minecraft`，
 * 与 LogStreamAppender 的 source 映射保持一致。
 */
object Slf4jSelfHostLogSink : SelfHostLogSink {
    private val installerLogger = LoggerFactory.getLogger("com.aluer.selfhost.installer")
    private val minecraftLogger = LoggerFactory.getLogger("com.aluer.selfhost.minecraft")

    override fun publish(entry: LogEntry) {
        val target = if (entry.source == LogSources.MINECRAFT) minecraftLogger else installerLogger
        val level = LogLevels.normalize(entry.level)
        val text = if (entry.fields.isEmpty()) entry.message else {
            val suffix = entry.fields.entries.joinToString(", ") { "${it.key}=${it.value}" }
            "${entry.message} [$suffix]"
        }
        when (level) {
            LogLevels.ERROR -> target.error(text)
            LogLevels.WARN -> target.warn(text)
            LogLevels.DEBUG -> target.debug(text)
            LogLevels.TRACE -> target.trace(text)
            else -> target.info(text)
        }
    }
}

/** 构造 installer 来源日志并发布；不得传入任何密钥明文。 */
internal fun publishInstallerLog(
    sink: SelfHostLogSink,
    level: String,
    message: String,
    jobId: String? = null,
    fields: Map<String, String> = emptyMap(),
) {
    val merged = LinkedHashMap<String, String>()
    if (!jobId.isNullOrBlank()) {
        merged["jobId"] = jobId
    }
    merged.putAll(fields)
    safePublish(
        sink,
        LogEntry(
            timestamp = System.currentTimeMillis(),
            level = LogLevels.normalize(level),
            source = LogSources.INSTALLER,
            logger = "installer",
            thread = Thread.currentThread().name,
            message = message,
            fields = merged,
        ),
    )
}

/** 构造 minecraft 来源日志并发布。 */
internal fun publishMinecraftLog(
    sink: SelfHostLogSink,
    level: String,
    message: String,
    jobId: String? = null,
) {
    safePublish(
        sink,
        LogEntry(
            timestamp = System.currentTimeMillis(),
            level = LogLevels.normalize(level),
            source = LogSources.MINECRAFT,
            logger = "minecraft",
            thread = Thread.currentThread().name,
            message = message,
            fields = if (jobId.isNullOrBlank()) emptyMap() else mapOf("jobId" to jobId),
        ),
    )
}

private fun safePublish(sink: SelfHostLogSink, entry: LogEntry) {
    try {
        sink.publish(entry)
    } catch (_: Throwable) {
        // 日志出口失败不影响安装流程
    }
}
