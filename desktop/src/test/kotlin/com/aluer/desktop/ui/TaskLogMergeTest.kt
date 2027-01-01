package com.aluer.desktop.ui

import com.aluer.desktop.state.TaskProgress
import com.aluer.protocol.log.LogEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TaskLogMergeTest {

    @Test
    fun `mergeTaskLogs combines explicit logs with matching live logs filtered by time and scope`() {
        val task = TaskProgress(
            id = "task-1",
            title = "测试任务",
            startedAt = 1_000L,
            logs = listOf(
                LogEntry(
                    seq = -1L,
                    timestamp = 1_005L,
                    level = "INFO",
                    source = "desktop",
                    message = "explicit",
                ),
            ),
            logSources = setOf("acp"),
            instanceIds = setOf("srv-a"),
        )
        val global = listOf(
            LogEntry(seq = 1L, timestamp = 999L, source = "acp", message = "before-start"),
            LogEntry(seq = 2L, timestamp = 1_001L, source = "acp", message = "acp-live"),
            LogEntry(seq = 3L, timestamp = 1_002L, source = "engine", message = "unrelated"),
            LogEntry(
                seq = 4L,
                timestamp = 1_003L,
                source = "minecraft",
                message = "instance-live",
                fields = mapOf("instanceId" to "srv-a"),
            ),
            LogEntry(
                seq = 5L,
                timestamp = 1_004L,
                source = "minecraft",
                message = "other-instance",
                fields = mapOf("instanceId" to "srv-b"),
            ),
        )

        val merged = mergeTaskLogs(task, global)
        assertEquals(
            listOf("acp-live", "instance-live", "explicit"),
            merged.map { it.message },
        )
    }

    @Test
    fun `TaskLogAccumulator matches full merge across incremental log updates`() {
        val task = TaskProgress(
            id = "task-2",
            title = "增量任务",
            startedAt = 1_000L,
            logSources = setOf("acp", "minecraft"),
            instanceIds = setOf("srv-a"),
        )
        val accumulator = TaskLogAccumulator()
        var global = listOf(
            LogEntry(seq = 1L, timestamp = 999L, source = "acp", message = "before-start"),
            LogEntry(seq = 2L, timestamp = 1_001L, source = "acp", message = "a1"),
        )
        var current = task
        assertEquals(mergeTaskLogs(current, global), accumulator.merge(current, global))

        global = global + LogEntry(seq = 3L, timestamp = 1_002L, source = "engine", message = "unrelated")
        assertEquals(mergeTaskLogs(current, global), accumulator.merge(current, global))

        global = global + LogEntry(
            seq = 4L, timestamp = 1_003L, source = "minecraft", message = "i1",
            fields = mapOf("instanceId" to "srv-a"),
        )
        assertEquals(mergeTaskLogs(current, global), accumulator.merge(current, global))

        current = current.copy(
            logs = current.logs + LogEntry(seq = -10L, timestamp = 1_004L, source = "desktop", message = "explicit")
        )
        assertEquals(mergeTaskLogs(current, global), accumulator.merge(current, global))

        // 模拟旧日志被裁剪后仍有新日志到达
        val trimmed = global.drop(1) + LogEntry(seq = 5L, timestamp = 1_005L, source = "acp", message = "a2")
        assertEquals(mergeTaskLogs(current, trimmed), accumulator.merge(current, trimmed))
    }
}
