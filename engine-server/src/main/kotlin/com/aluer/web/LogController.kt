package com.aluer.web

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogProtocolJson
import com.aluer.protocol.log.LogSources
import com.aluer.server.logs.LogHub
import com.aluer.server.logs.LogLevelService
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全量日志查询、SSE 实时流与 Verbose 级别设置接口。
 *
 * TODO(aluer-logs): Web 控制台可复用 /api/logs/ 接口提供与桌面端同款日志页（本期仅桌面端实现）。
 */
@RestController
@RequestMapping("/api/logs")
class LogController(
    private val logLevelService: LogLevelService,
    private val hub: LogHub,
) {
    private val streamExecutor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-log-stream").apply { isDaemon = true }
    }

    @GetMapping("/history")
    fun history(
        @RequestParam(defaultValue = "2000") limit: Int,
        @RequestParam(required = false) beforeSeq: Long?,
        @RequestParam(required = false) minLevel: String?,
        @RequestParam(required = false) source: String?,
        @RequestParam(required = false) jobId: String?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) instanceId: String?,
    ): Map<String, Any?> {
        val page = hub.history(
            limit = limit,
            beforeSeq = beforeSeq,
            minLevel = minLevel,
            source = source,
            jobId = jobId,
            query = q,
            instanceId = instanceId,
        )
        return mapOf(
            "items" to page.items.map(::toMap),
            "latestSeq" to page.latestSeq,
            "oldestSeq" to page.oldestSeq,
            "dropped" to page.dropped,
            "levels" to LogLevels.ORDERED,
            "sources" to LogSources.ALL,
        )
    }

    @GetMapping(value = ["/stream"], produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(
        @RequestParam(required = false) afterSeq: Long?,
        @RequestParam(required = false) minLevel: String?,
        @RequestParam(required = false) source: String?,
        @RequestParam(required = false) jobId: String?,
        @RequestParam(required = false) instanceId: String?,
        @RequestHeader(value = "Last-Event-ID", required = false) lastEventId: String?,
    ): ResponseEntity<SseEmitter> {
        val emitter = SseEmitter(0L)
        val resumeAfter = afterSeq ?: lastEventId?.trim()?.toLongOrNull() ?: 0L
        val subscription = hub.subscribe(minLevel = minLevel, source = source, jobId = jobId, instanceId = instanceId)
        val closed = AtomicBoolean(false)
        val close = {
            if (closed.compareAndSet(false, true)) {
                subscription.close()
            }
        }
        emitter.onCompletion(close)
        emitter.onTimeout {
            close()
            runCatching { emitter.complete() }
        }
        emitter.onError { close() }

        streamExecutor.execute {
            try {
                emitter.send(
                    SseEmitter.event()
                        .name("ready")
                        .data(
                            mapOf(
                                "latestSeq" to hub.latestSeq(),
                                "oldestSeq" to hub.oldestSeq(),
                                "verbose" to logLevelService.isVerbose(),
                            ),
                            MediaType.APPLICATION_JSON,
                        ),
                )
                val oldest = hub.oldestSeq()
                if (resumeAfter > 0 && oldest > 0 && resumeAfter < oldest - 1) {
                    emitter.send(
                        SseEmitter.event()
                            .name("overflow")
                            .data(mapOf("oldestSeq" to oldest, "latestSeq" to hub.latestSeq()), MediaType.APPLICATION_JSON),
                    )
                } else if (resumeAfter > 0) {
                    val replay = hub.entriesAfter(resumeAfter, minLevel, source, jobId, instanceId = instanceId)
                    for (entry in replay) {
                        emitter.send(SseEmitter.event().name("log").id(entry.seq.toString()).data(LogProtocolJson.encode(entry)))
                    }
                }

                var lastHeartbeat = System.currentTimeMillis()
                while (!closed.get()) {
                    val dropped = subscription.consumeDropped()
                    if (dropped > 0) {
                        emitter.send(
                            SseEmitter.event()
                                .name("overflow")
                                .data(mapOf("dropped" to dropped, "latestSeq" to hub.latestSeq()), MediaType.APPLICATION_JSON),
                        )
                    }
                    val entry = try {
                        subscription.poll(250L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        null
                    }
                    if (entry != null) {
                        emitter.send(SseEmitter.event().name("log").id(entry.seq.toString()).data(LogProtocolJson.encode(entry)))
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastHeartbeat >= 15_000L) {
                        lastHeartbeat = now
                        emitter.send(SseEmitter.event().comment("heartbeat"))
                    }
                }
            } catch (_: Exception) {
                close()
                runCatching { emitter.complete() }
            }
        }
        return ResponseEntity.ok()
            .header("Cache-Control", "no-cache")
            .header("X-Accel-Buffering", "no")
            .body(emitter)
    }

    @GetMapping("/settings")
    fun getSettings(): Map<String, Any> = logLevelService.effectiveSettings()

    @PutMapping("/settings")
    fun updateSettings(@RequestBody body: Map<String, Any?>): Map<String, Any> {
        val raw = body["verbose"]
        val enabled = when (raw) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true) || raw == "1"
            is Number -> raw.toInt() != 0
            else -> logLevelService.isVerbose()
        }
        return logLevelService.setVerbose(enabled)
    }

    private fun toMap(entry: LogEntry): Map<String, Any?> = linkedMapOf(
        "seq" to entry.seq,
        "timestamp" to entry.timestamp,
        "level" to entry.level,
        "source" to entry.source,
        "logger" to entry.logger,
        "thread" to entry.thread,
        "message" to entry.message,
        "fields" to entry.fields,
        "throwable" to entry.throwable,
    )
}
