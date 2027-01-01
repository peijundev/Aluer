package com.aluer.desktop.state

import com.aluer.protocol.log.LogEntry

/** 前台任务结果状态。 */
enum class TaskOutcome { RUNNING, SUCCEEDED, FAILED, INTERRUPTED }

/**
 * 桌面端前台任务快照：用于任务日志窗口展示阶段、进度与日志。
 *
 * [progress] 为 null 表示不确定进度；logs 只保存任务显式日志，
 * 展示时还会合并全局日志流中符合 [logSources]/[instanceIds] 的实时日志。
 */
data class TaskProgress(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val message: String = "",
    val progress: Float? = null,
    val completedSteps: Int = 0,
    val totalSteps: Int? = null,
    val outcome: TaskOutcome = TaskOutcome.RUNNING,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
    val logs: List<LogEntry> = emptyList(),
    val logSources: Set<String> = emptySet(),
    val instanceIds: Set<String> = emptySet(),
    val interruptRequested: Boolean = false,
)
