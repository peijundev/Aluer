package com.aluer.server.logs

import ch.qos.logback.classic.LoggerContext
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogSources
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LogHubTest {
    @AfterEach
    fun tearDown() {
        LogSecretRedactor.clearSecrets()
    }

    @Test
    fun `publish 赋序号并规范化级别与来源`() {
        val hub = LogHub(capacity = 10)
        val first = hub.publish(LogEntry(level = "warn", source = "", message = "hello"))
        val second = hub.publish(LogEntry(level = "DEBUG", source = LogSources.MINECRAFT, message = "world"))
        assertEquals(1L, first.seq)
        assertEquals("WARN", first.level)
        assertEquals(LogSources.ENGINE, first.source)
        assertEquals(2L, second.seq)
        assertEquals(2L, hub.latestSeq())
    }

    @Test
    fun `环形缓冲淘汰旧日志并支持历史过滤分页`() {
        val hub = LogHub(capacity = 3)
        hub.publish(LogEntry(level = "INFO", source = "engine", message = "one", fields = mapOf("jobId" to "j1")))
        hub.publish(LogEntry(level = "DEBUG", source = "minecraft", message = "two", fields = mapOf("jobId" to "j2")))
        hub.publish(LogEntry(level = "ERROR", source = "engine", message = "three failed", fields = mapOf("jobId" to "j1")))
        hub.publish(LogEntry(level = "INFO", source = "installer", message = "four done", fields = mapOf("jobId" to "j1")))
        val page = hub.history(limit = 10)
        assertEquals(listOf("two", "three failed", "four done"), page.items.map { it.message })
        assertEquals(2L, page.oldestSeq)
        assertEquals(4L, page.latestSeq)

        assertEquals(listOf("three failed"), hub.history(limit = 10, minLevel = "WARN").items.map { it.message })
        assertEquals(listOf("two"), hub.history(limit = 10, source = "minecraft").items.map { it.message })
        assertEquals(listOf("three failed", "four done"), hub.history(limit = 10, jobId = "j1").items.map { it.message })
        assertEquals(listOf("three failed"), hub.history(limit = 10, jobId = "j1", beforeSeq = 4).items.map { it.message })
        assertEquals(listOf("four done"), hub.history(limit = 10, query = "DONE", jobId = "j1").items.map { it.message })
        assertEquals(listOf("four done"), hub.entriesAfter(3, jobId = "j1").map { it.message })
    }

    @Test
    fun `SSE 订阅按条件过滤并在慢消费时计数丢弃`() {
        val hub = LogHub(capacity = 10)
        val sub = hub.subscribe(minLevel = "WARN", source = "engine", queueCapacity = 16)
        try {
            hub.publish(LogEntry(level = "INFO", source = "engine", message = "ignored-level"))
            hub.publish(LogEntry(level = "WARN", source = "minecraft", message = "ignored-source"))
            hub.publish(LogEntry(level = "WARN", source = "engine", message = "accepted"))
            val received = sub.poll(200)
            assertEquals("accepted", received?.message)
            repeat(40) { hub.publish(LogEntry(level = "ERROR", source = "engine", message = "flood-$it")) }
            assertTrue(sub.consumeDropped() >= 20)
        } finally {
            sub.close()
        }
        // 关闭后不再接收
        hub.publish(LogEntry(level = "ERROR", source = "engine", message = "after-close"))
        assertEquals(null, sub.poll(10))
    }

    @Test
    fun `日志脱敏器屏蔽已知密钥与常见键值形式`() {
        LogSecretRedactor.registerSecret("super-secret-token")
        val message = "auth failed token=abc123 Bearer xyz.abc password=hunter2 super-secret-token"
        val redacted = LogSecretRedactor.redact(message)
        assertFalse(redacted.contains("super-secret-token"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("xyz.abc"))
        assertFalse(redacted.contains("hunter2"))
        assertTrue(redacted.contains("***"))

        val hub = LogHub()
        val published = hub.publish(LogEntry(message = message))
        assertFalse(published.message.contains("super-secret-token"))
        assertFalse(published.message.contains("hunter2"))
    }

    @Test
    fun `Logback Appender 将日志写入全局日志总线`() {
        val latch = CountDownLatch(1)
        val captured = AtomicReference<LogEntry?>()
        val subscription = EngineLogHub.hub.subscribe(source = LogSources.ENGINE, queueCapacity = 64)
        val logger = LoggerFactory.getLogger("com.aluer.test.LogHubTest") as ch.qos.logback.classic.Logger
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        val appender = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).getAppender("STREAM")
        // 测试环境不加载 engine-server logback.xml 时手动挂载 appender。
        val tempAppender = if (appender == null) LogStreamAppender().also {
            it.context = context
            it.start()
            context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(it)
        } else null
        try {
            Thread {
                while (true) {
                    val entry = subscription.poll(100)
                    if (entry != null && entry.logger == "com.aluer.test.LogHubTest") {
                        captured.set(entry)
                        latch.countDown()
                        break
                    }
                }
            }.apply { isDaemon = true; start() }
            logger.warn("appender-capture-{}", "ok")
            assertTrue(latch.await(3, TimeUnit.SECONDS), "Appender 未将日志写入 EngineLogHub")
            assertEquals("WARN", captured.get()!!.level)
            assertTrue(captured.get()!!.message.contains("appender-capture-ok"))
        } finally {
            tempAppender?.let { context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).detachAppender(it); it.stop() }
            subscription.close()
        }
    }
}
