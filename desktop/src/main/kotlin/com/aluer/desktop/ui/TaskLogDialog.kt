package com.aluer.desktop.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aluer.desktop.state.TaskOutcome
import com.aluer.desktop.state.TaskProgress
import com.aluer.desktop.ui.log.AutoFollowEffect
import com.aluer.desktop.ui.log.LogPalette
import com.aluer.desktop.ui.log.LogRow
import com.aluer.protocol.log.LogEntry
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

private const val MAX_LIVE_TASK_LOGS = 400

private fun taskLogKey(entry: LogEntry): String =
    if (entry.seq != 0L) "seq-${entry.seq}" else "${entry.timestamp}-${entry.source}-${entry.message.hashCode()}"

private fun matchesTaskScope(task: TaskProgress, entry: LogEntry): Boolean {
    val sourceMatch = task.logSources.isNotEmpty() && entry.source in task.logSources
    val instanceMatch = task.instanceIds.isNotEmpty() &&
        entry.fields["instanceId"]?.let { it in task.instanceIds } == true
    return sourceMatch || instanceMatch
}

private fun combineTaskLogs(taskLogs: List<LogEntry>, liveLogs: List<LogEntry>): List<LogEntry> =
    (taskLogs + liveLogs)
        .distinctBy(::taskLogKey)
        .sortedWith(compareBy<LogEntry> { it.timestamp }.thenBy { it.seq })

/** 合并任务显式日志与任务期间匹配来源/实例的引擎实时日志。 */
fun mergeTaskLogs(task: TaskProgress, globalLogs: List<LogEntry>): List<LogEntry> {
    val live = globalLogs.filter { entry ->
        entry.timestamp >= task.startedAt && matchesTaskScope(task, entry)
    }.takeLast(MAX_LIVE_TASK_LOGS)
    return combineTaskLogs(task.logs, live)
}

/**
 * 任务日志增量合并器。
 *
 * WHY：任务运行期间日志流每批更新都会传入新的 globalLogs 列表；若每次全量过滤 5000 条，
 * 弹窗打开时会持续占用 CPU。这里只从尾部扫描尚未处理过的条目，并缓存合并结果。
 */
class TaskLogAccumulator {
    private val seenKeys = HashSet<String>()
    private val live = ArrayDeque<LogEntry>()
    private var lastTaskLogs: List<LogEntry>? = null
    private var cached: List<LogEntry>? = null

    fun merge(task: TaskProgress, globalLogs: List<LogEntry>): List<LogEntry> {
        var added = false
        for (index in globalLogs.indices.reversed()) {
            val entry = globalLogs[index]
            if (!seenKeys.add(taskLogKey(entry))) break
            if (entry.timestamp >= task.startedAt && matchesTaskScope(task, entry)) {
                live.addLast(entry)
                added = true
            }
        }
        while (live.size > MAX_LIVE_TASK_LOGS) {
            live.removeFirst()
        }
        if (!added && cached != null && lastTaskLogs === task.logs) return cached!!
        lastTaskLogs = task.logs
        val next = combineTaskLogs(task.logs, live.toList())
        cached = next
        return next
    }
}

/**
 * 通用任务日志窗口：显示当前前台任务的阶段、进度与实时日志。
 *
 * 采用全屏遮罩 + 居中终端窗口；任务运行期间提供“中断任务”按钮，
 * 成功后自动消失，失败/中断时保留直到用户点击“关闭”。
 */
@Composable
fun TaskLogOverlay(
    task: TaskProgress,
    globalLogs: List<LogEntry>,
    onDismiss: () -> Unit,
    onInterrupt: () -> Unit,
) {
    val running = task.outcome == TaskOutcome.RUNNING
    val entries = if (running) {
        val accumulator = remember(task.id) { TaskLogAccumulator() }
        remember(task.id, task.logs, globalLogs) { accumulator.merge(task, globalLogs) }
    } else {
        // 任务结束：冻结结果，不再随后续日志流更新重算
        remember(task.id, task.logs, task.outcome) { mergeTaskLogs(task, globalLogs) }
    }
    val listState = rememberLazyListState()
    var autoFollow by remember(task.id) { mutableStateOf(true) }
    val indeterminate = running && task.progress == null
    val progress = when (task.outcome) {
        TaskOutcome.SUCCEEDED -> 1f
        TaskOutcome.INTERRUPTED -> task.progress ?: 0f
        else -> task.progress ?: 0f
    }
    val progressColor = when (task.outcome) {
        TaskOutcome.RUNNING -> MaterialTheme.colorScheme.primary
        TaskOutcome.SUCCEEDED -> Color(0xFF2E7D32)
        TaskOutcome.FAILED -> MaterialTheme.colorScheme.error
        TaskOutcome.INTERRUPTED -> MaterialTheme.colorScheme.tertiary
    }
    val statusText = when (task.outcome) {
        TaskOutcome.RUNNING -> "执行中"
        TaskOutcome.SUCCEEDED -> "已完成"
        TaskOutcome.FAILED -> "失败"
        TaskOutcome.INTERRUPTED -> "已中断"
    }
    val statusKey = when (task.outcome) {
        TaskOutcome.RUNNING -> "info"
        TaskOutcome.SUCCEEDED -> "success"
        TaskOutcome.FAILED -> "critical"
        TaskOutcome.INTERRUPTED -> "warning"
    }

    AutoFollowEffect(
        listState = listState,
        itemCount = entries.size,
        lastItemKey = entries.lastOrNull()?.seq,
        autoFollow = autoFollow,
    )
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && listState.canScrollForward) autoFollow = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.width(780.dp).heightIn(max = 640.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 20.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = task.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (task.subtitle.isNotBlank()) {
                            Text(
                                text = task.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SeverityBadge(text = statusText, severityKey = statusKey)
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val stepsText = task.totalSteps?.let { total ->
                        " · ${task.completedSteps.coerceIn(0, total)}/$total"
                    }.orEmpty()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = task.message.ifBlank { if (running) "正在执行…" else statusText } + stepsText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (!indeterminate) {
                            Text(
                                text = "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (indeterminate) {
                        IndeterminateProgressBar(color = progressColor, height = 7.dp)
                    } else {
                        CanvasProgressBar(
                            progress = progress,
                            color = progressColor,
                            height = 7.dp,
                        )
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth().height(360.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = LogPalette.consoleBackground,
                    border = BorderStroke(1.dp, LogPalette.consoleBorder),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(LogPalette.consoleSurface)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(Color(0xFFFF5F56), Color(0xFFFFBD2E), Color(0xFF27C93F)).forEach { dot ->
                                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dot.copy(alpha = 0.85f)))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "任务日志",
                                color = LogPalette.muted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (entries.isNotEmpty()) {
                                TextButton(onClick = {
                                    val text = entries.joinToString("\n") {
                                        "${it.level} [${it.source}] ${it.message}"
                                    }
                                    runCatching {
                                        Toolkit.getDefaultToolkit().systemClipboard
                                            .setContents(StringSelection(text), null)
                                    }
                                }) {
                                    Text("复制日志", color = LogPalette.debug, fontSize = 11.sp)
                                }
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            if (entries.isEmpty()) {
                                Text(
                                    text = "$ 等待任务输出…",
                                    color = LogPalette.muted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            } else {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    itemsIndexed(entries) { index, entry ->
                                        androidx.compose.runtime.key("${task.id}-$index-${entry.seq}-${entry.timestamp}") {
                                            LogRow(entry = entry, showMeta = false)
                                        }
                                    }
                                }
                                if (!autoFollow) {
                                    TextButton(
                                        onClick = { autoFollow = true },
                                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
                                    ) {
                                        Text("↓ 跟随最新", color = LogPalette.debug, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = when (task.outcome) {
                            TaskOutcome.SUCCEEDED -> "任务完成，窗口即将自动关闭"
                            TaskOutcome.FAILED -> "任务失败，请查看日志后关闭窗口"
                            TaskOutcome.INTERRUPTED -> "任务已中断，可关闭窗口"
                            TaskOutcome.RUNNING -> "任务执行中；可随时中断"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (running) {
                        OutlinedButton(
                            onClick = onInterrupt,
                            enabled = !task.interruptRequested,
                        ) {
                            Text(if (task.interruptRequested) "正在中断…" else "中断任务")
                        }
                    } else {
                        Button(onClick = onDismiss) { Text("关闭") }
                    }
                }
            }
        }
    }
}

/**
 * 不确定进度条：仅在任务运行且没有具体进度时组合。
 *
 * WHY：无限动画的读取范围限定在本组件内，避免弹窗存活期间整个任务窗口每帧重组。
 */
@Composable
private fun IndeterminateProgressBar(color: Color, height: Dp) {
    val transition = rememberInfiniteTransition(label = "task-indeterminate")
    val animated by transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "task-indeterminate-value",
    )
    CanvasProgressBar(progress = animated, color = color, height = height)
}
