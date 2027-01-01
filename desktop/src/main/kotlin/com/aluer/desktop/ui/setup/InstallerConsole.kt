package com.aluer.desktop.ui.setup

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.aluer.desktop.data.SetupJob
import com.aluer.desktop.ui.CanvasProgressBar
import com.aluer.desktop.ui.log.AutoFollowEffect
import com.aluer.desktop.ui.log.LogPalette
import com.aluer.desktop.ui.log.LogRow
import com.aluer.protocol.log.LogEntry
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.Locale

private fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "-"
    val kb = 1024.0
    return when {
        bytes < kb -> "$bytes B"
        bytes < kb * kb -> String.format(Locale.ROOT, "%.1f KB", bytes / kb)
        bytes < kb * kb * kb -> String.format(Locale.ROOT, "%.1f MB", bytes / (kb * kb))
        else -> String.format(Locale.ROOT, "%.2f GB", bytes / (kb * kb * kb))
    }
}

/**
 * 黑色安装终端小窗：模拟系统安装器/控制台，展示下载与初始化全量日志与进度。
 *
 * 数据来自共享的日志流（source=installer/minecraft），与日志页使用同一 [LogRow] 渲染器。
 */
@Composable
fun InstallerConsole(
    entries: List<LogEntry>,
    title: String,
    job: SetupJob? = null,
    modifier: Modifier = Modifier,
    height: Dp = 320.dp,
    emptyText: String = "等待安装输出…",
) {
    val listState = rememberLazyListState()
    var autoFollow by remember { mutableStateOf(true) }

    AutoFollowEffect(
        listState = listState,
        itemCount = entries.size,
        lastItemKey = entries.lastOrNull()?.seq,
        autoFollow = autoFollow,
    )
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && listState.canScrollForward) autoFollow = false
    }

    Surface(
        modifier = modifier.fillMaxWidth().height(height),
        shape = RoundedCornerShape(14.dp),
        color = LogPalette.consoleBackground,
        border = BorderStroke(1.dp, LogPalette.consoleBorder),
        shadowElevation = 8.dp,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 标题栏
            Row(
                modifier = Modifier.fillMaxWidth().background(LogPalette.consoleSurface).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(Color(0xFFFF5F56), Color(0xFFFFBD2E), Color(0xFF27C93F)).forEach { dot ->
                    Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(dot.copy(alpha = 0.85f)))
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = title,
                    color = LogPalette.defaultText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                if (entries.isNotEmpty()) {
                    TextButton(onClick = {
                        val text = entries.joinToString("\n") { "${it.level} [${it.source}] ${it.message}" }
                        runCatching {
                            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
                        }
                    }) {
                        Text("复制", color = LogPalette.debug, fontSize = 11.sp)
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth().background(LogPalette.consoleBackground)) {
                if (entries.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "$ $emptyText",
                            color = LogPalette.muted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        items(entries, key = { it.seq }) { entry ->
                            LogRow(entry = entry, showMeta = false)
                        }
                    }
                    if (!autoFollow) {
                        TextButton(
                            onClick = {
                                autoFollow = true
                            },
                            modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
                        ) {
                            Text("↓ 跟随最新", color = LogPalette.debug, fontSize = 11.sp)
                        }
                    }
                }
            }
            // 进度/状态底栏
            if (job != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().background(LogPalette.consoleSurface).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val progress = if (job.totalBytes > 0) {
                        (job.downloadedBytes.toDouble() / job.totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                    } else {
                        job.progress.toFloat().coerceIn(0f, 1f)
                    }
                    CanvasProgressBar(
                        progress = progress,
                        color = when {
                            job.status.equals("FAILED", true) -> LogPalette.error
                            job.status.equals("SUCCEEDED", true) -> LogPalette.success
                            else -> LogPalette.debug
                        },
                        trackColor = LogPalette.consoleBorder,
                        height = 6.dp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = buildString {
                                append(job.phase.ifBlank { "安装中" })
                                if (job.message.isNotBlank()) append(" · ${job.message}")
                            },
                            color = LogPalette.defaultText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                        Text(
                            text = buildString {
                                if (job.totalBytes > 0) {
                                    append("${formatBytes(job.downloadedBytes)} / ${formatBytes(job.totalBytes)} · ")
                                    append("${(progress * 100).toInt()}%")
                                } else {
                                    append("${(progress * 100).toInt()}%")
                                }
                                if (job.speedBps > 0) append(" · ${formatBytes(job.speedBps.toLong())}/s")
                            },
                            color = LogPalette.muted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
