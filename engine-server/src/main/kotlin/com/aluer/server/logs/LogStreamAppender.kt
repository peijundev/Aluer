package com.aluer.server.logs

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.AppenderBase
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources

/**
 * Logback → [EngineLogHub] 桥接 Appender。
 *
 * 在 logback.xml 中挂到 root 上，捕获 Spring Boot 启动早期至运行期的全部事件；
 * 写入动作在 [append] 中完成入环与订阅者非阻塞投递，绝不向外抛异常。
 */
class LogStreamAppender : AppenderBase<ILoggingEvent>() {
    override fun append(eventObject: ILoggingEvent) {
        try {
            val throwable = eventObject.throwableProxy?.let { ThrowableProxyUtil.asString(it) }
            val mdc = eventObject.mdcPropertyMap
            val fields = if (mdc.isNullOrEmpty()) {
                emptyMap()
            } else {
                mdc.entries.associate { it.key to it.value.toString() }
            }
            val entry = LogEntry(
                timestamp = eventObject.timeStamp,
                level = LogLevels.normalize(eventObject.level?.toString() ?: "INFO"),
                source = sourceFor(eventObject.loggerName),
                logger = eventObject.loggerName.orEmpty(),
                thread = eventObject.threadName.orEmpty(),
                message = eventObject.formattedMessage.orEmpty(),
                fields = fields,
                throwable = throwable,
            )
            EngineLogHub.hub.publish(entry)
        } catch (_: Throwable) {
            // 日志采集失败不能反向影响业务日志/应用运行
        }
    }

    private fun sourceFor(loggerName: String?): String {
        val name = loggerName.orEmpty()
        return when {
            name.startsWith("com.aluer.selfhost.installer") -> LogSources.INSTALLER
            name.startsWith("com.aluer.selfhost.minecraft") -> LogSources.MINECRAFT
            name.startsWith("com.aluer.acp") || name.startsWith("com.aluer.server.acp") -> LogSources.ACP
            else -> LogSources.ENGINE
        }
    }
}
