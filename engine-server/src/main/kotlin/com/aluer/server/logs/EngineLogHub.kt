package com.aluer.server.logs

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 引擎内存日志总线。
 *
 * 设计目标：
 * 1. 在 Spring 容器启动前即可被 Logback appender 使用（通过 [EngineLogHub.hub] 单例）；
 * 2. 记录线程只做一次加锁入队，绝不被慢客户端阻塞；
 * 3. 为 SSE 订阅者提供独立有界队列，队列溢出时丢弃最旧条目并计数；
 * 4. 提供可按级别/来源/任务/关键字过滤的历史快照。
 */
class LogHub(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val maxMessageLength: Int = DEFAULT_MAX_MESSAGE_LENGTH,
    private val maxThrowableLength: Int = DEFAULT_MAX_THROWABLE_LENGTH,
) {
    init {
        require(capacity > 0) { "capacity 必须大于 0" }
    }

    private val lock = Any()
    private val entries = ArrayDeque<LogEntry>(minOf(capacity, 1024))
    private val seq = AtomicLong(0L)
    private val subscribers = CopyOnWriteArrayList<Subscription>()

    /** 全局丢弃计数（订阅者溢出累计）。 */
    private val droppedTotal = AtomicLong(0L)

    /** 写入一条日志；返回带序号的最终条目。 */
    fun publish(raw: LogEntry): LogEntry {
        val normalized = raw.copy(
            seq = seq.incrementAndGet(),
            level = LogLevels.normalize(raw.level),
            source = raw.source.ifBlank { LogSources.ENGINE },
            message = truncate(LogSecretRedactor.redact(raw.message), maxMessageLength),
            throwable = raw.throwable?.let { truncate(LogSecretRedactor.redact(it), maxThrowableLength) },
            fields = if (raw.fields.isEmpty()) emptyMap() else raw.fields.mapValues { (_, v) ->
                truncate(LogSecretRedactor.redact(v), 512)
            },
        )
        synchronized(lock) {
            if (entries.size >= capacity) entries.removeFirst()
            entries.addLast(normalized)
        }
        for (subscriber in subscribers) {
            if (!subscriber.matches(normalized)) continue
            if (!subscriber.queue.offer(normalized)) {
                // 慢客户端：丢弃最旧条目，保留最新日志，记录丢弃数量。
                subscriber.queue.poll()
                subscriber.queue.offer(normalized)
                subscriber.dropped.incrementAndGet()
                droppedTotal.incrementAndGet()
            }
        }
        return normalized
    }

    /** 当前最新序号。 */
    fun latestSeq(): Long = seq.get()

    /** 当前缓冲区最旧序号（为空返回 0）。 */
    fun oldestSeq(): Long = synchronized(lock) { entries.peekFirst()?.seq ?: 0L }

    /** 全局丢弃计数。 */
    fun droppedCount(): Long = droppedTotal.get()

    /**
     * 查询历史日志。
     *
     * @param limit 最大返回条数（正序返回）
     * @param beforeSeq 只返回 seq 小于该值的条目（分页加载更早日志）
     * @param minLevel 最低级别（如 INFO 只返回 INFO/WARN/ERROR）
     * @param source 精确来源过滤
     * @param jobId 字段 jobId 精确过滤
     * @param query 消息/logger/throwable 大小写不敏感子串过滤
     */
    fun history(
        limit: Int,
        beforeSeq: Long? = null,
        minLevel: String? = null,
        source: String? = null,
        jobId: String? = null,
        query: String? = null,
        instanceId: String? = null,
    ): LogHistoryPage {
        val safeLimit = limit.coerceIn(1, MAX_HISTORY_LIMIT)
        val needle = query?.trim().orEmpty()
        val min = minLevel?.takeIf { it.isNotBlank() }
        val src = source?.trim()?.takeIf { it.isNotEmpty() }
        val job = jobId?.trim()?.takeIf { it.isNotEmpty() }
        val inst = instanceId?.trim()?.takeIf { it.isNotEmpty() }
        val matched = ArrayList<LogEntry>()
        synchronized(lock) {
            val iterator = entries.descendingIterator()
            while (iterator.hasNext() && matched.size < safeLimit) {
                val entry = iterator.next()
                if (beforeSeq != null && entry.seq >= beforeSeq) continue
                if (min != null && !LogLevels.atLeast(entry.level, min)) continue
                if (src != null && entry.source != src) continue
                if (job != null && entry.fields["jobId"] != job) continue
                if (inst != null && entry.fields["instanceId"] != inst) continue
                if (needle.isNotEmpty() && !matchesQuery(entry, needle)) continue
                matched.add(entry)
            }
        }
        matched.reverse()
        return LogHistoryPage(
            items = matched,
            latestSeq = latestSeq(),
            oldestSeq = oldestSeq(),
            dropped = droppedCount(),
        )
    }

    /** 查询序号大于 afterSeq 的日志（升序，最多 limit 条），用于 SSE 断线续传。 */
    fun entriesAfter(
        afterSeq: Long,
        minLevel: String? = null,
        source: String? = null,
        jobId: String? = null,
        limit: Int = MAX_HISTORY_LIMIT,
        instanceId: String? = null,
    ): List<LogEntry> {
        val result = ArrayList<LogEntry>()
        val min = minLevel?.takeIf { it.isNotBlank() }
        val src = source?.trim()?.takeIf { it.isNotEmpty() }
        val job = jobId?.trim()?.takeIf { it.isNotEmpty() }
        val inst = instanceId?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            for (entry in entries) {
                if (entry.seq <= afterSeq) continue
                if (min != null && !LogLevels.atLeast(entry.level, min)) continue
                if (src != null && entry.source != src) continue
                if (job != null && entry.fields["jobId"] != job) continue
                if (inst != null && entry.fields["instanceId"] != inst) continue
                result.add(entry)
                if (result.size >= limit) break
            }
        }
        return result
    }

    /** 创建实时订阅；调用方负责 close。 */
    fun subscribe(
        minLevel: String? = null,
        source: String? = null,
        jobId: String? = null,
        queueCapacity: Int = DEFAULT_SUBSCRIBER_CAPACITY,
        instanceId: String? = null,
    ): Subscription {
        val subscription = Subscription(minLevel, source, jobId, queueCapacity, instanceId)
        subscribers.add(subscription)
        return subscription
    }

    private fun matchesQuery(entry: LogEntry, needle: String): Boolean =
        entry.message.contains(needle, ignoreCase = true) ||
            entry.logger.contains(needle, ignoreCase = true) ||
            entry.source.contains(needle, ignoreCase = true) ||
            entry.throwable?.contains(needle, ignoreCase = true) == true

    private fun truncate(value: String, max: Int): String =
        if (value.length <= max) value else value.take(max) + "…[truncated ${value.length - max} chars]"

    /** 订阅者句柄：有界队列 + 丢弃计数 + 匹配过滤。 */
    inner class Subscription internal constructor(
        minLevel: String?,
        source: String?,
        jobId: String?,
        queueCapacity: Int,
        instanceId: String? = null,
    ) : AutoCloseable {
        private val min = minLevel?.takeIf { it.isNotBlank() }
        private val src = source?.trim()?.takeIf { it.isNotEmpty() }
        private val job = jobId?.trim()?.takeIf { it.isNotEmpty() }
        private val inst = instanceId?.trim()?.takeIf { it.isNotEmpty() }
        internal val queue = ArrayBlockingQueue<LogEntry>(queueCapacity.coerceAtLeast(16))
        internal val dropped = AtomicLong(0L)
        private val closed = AtomicBoolean(false)

        internal fun matches(entry: LogEntry): Boolean {
            if (closed.get()) return false
            if (min != null && !LogLevels.atLeast(entry.level, min)) return false
            if (src != null && entry.source != src) return false
            if (job != null && entry.fields["jobId"] != job) return false
            if (inst != null && entry.fields["instanceId"] != inst) return false
            return true
        }

        /** 阻塞等待下一条日志，超时返回 null。 */
        fun poll(timeoutMillis: Long): LogEntry? = queue.poll(timeoutMillis, TimeUnit.MILLISECONDS)

        /** 取走并清零累计丢弃数，用于向客户端发送 overflow 事件。 */
        fun consumeDropped(): Long = dropped.getAndSet(0L)

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                subscribers.remove(this)
                queue.clear()
            }
        }
    }

    data class LogHistoryPage(
        val items: List<LogEntry>,
        val latestSeq: Long,
        val oldestSeq: Long,
        val dropped: Long,
    )

    companion object {
        const val DEFAULT_CAPACITY: Int = 10_000
        const val DEFAULT_SUBSCRIBER_CAPACITY: Int = 1_000
        const val MAX_HISTORY_LIMIT: Int = 5_000
        const val DEFAULT_MAX_MESSAGE_LENGTH: Int = 16_384
        const val DEFAULT_MAX_THROWABLE_LENGTH: Int = 64_000
    }
}

/** 进程级日志总线单例；Logback appender 与 Spring 控制器共用。 */
object EngineLogHub {
    val hub: LogHub = LogHub()
}
