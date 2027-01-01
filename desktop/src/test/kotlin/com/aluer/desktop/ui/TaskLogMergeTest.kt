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
}
