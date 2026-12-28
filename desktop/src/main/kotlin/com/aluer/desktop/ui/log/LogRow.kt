package com.aluer.desktop.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

fun formatLogTime(timestamp: Long): String =
    if (timestamp <= 0) "--:--:--.---"
    else Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).format(timeFormatter)

/**
 * 单条日志行（终端风格）。
 *
 * 供日志页与安装向导黑色终端小窗共用，统一颜色、高亮与等宽排版。
 */
@Composable
fun LogRow(
    entry: LogEntry,
    search: String = "",
    showMeta: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val level = LogLevels.normalize(entry.level)
    val levelColor = LogPalette.levelColor(level)
    val sourceColor = LogPalette.sourceColor(entry.source)
    val lines = remember(entry.message, entry.throwable) { LogHighlighter.messageLines(entry) }
    Column(
        modifier = modifier.padding(vertical = 1.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                text = formatLogTime(entry.timestamp),
                color = LogPalette.timestamp,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                modifier = Modifier.width(92.dp),
            )
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(levelColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = level,
                    color = levelColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                )
            }
            Text(
                text = entry.source.uppercase(),
                color = sourceColor,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(72.dp).padding(start = 6.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                if (showMeta && (entry.logger.isNotBlank() || entry.thread.isNotBlank())) {
                    Text(
                        text = listOf(entry.logger, entry.thread).filter { it.isNotBlank() }.joinToString(" · "),
                        color = LogPalette.muted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                lines.forEachIndexed { index, line ->
                    val segments = remember(line, search) { LogHighlighter.highlight(line, search) }
                    val annotated = remember(segments) { buildAnnotatedLogLine(segments, search) }
                    Text(
                        text = annotated,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (index == 0) LogPalette.defaultText else LogPalette.stack,
                        modifier = Modifier.padding(start = if (index == 0) 0.dp else 0.dp),
                    )
                }
            }
        }
    }
}

private fun buildAnnotatedLogLine(segments: List<LogSegment>, search: String): AnnotatedString = buildAnnotatedString {
    for (segment in segments) {
        val style = SpanStyle(
            color = LogPalette.roleColor(segment.role),
            fontWeight = when (segment.role) {
                LogRole.ERROR, LogRole.WARN, LogRole.MATCH, LogRole.BRAND -> FontWeight.Bold
                else -> FontWeight.Normal
            },
            background = if (segment.role == LogRole.MATCH) LogPalette.matchBackground else Color.Transparent,
        )
        withStyle(style) { append(segment.text) }
    }
}

/** 安装终端/日志页统一使用的控制台容器样式。 */
val ConsoleShape = RoundedCornerShape(12.dp)

/** 终端行基础最小高度。 */
val ConsoleRowMinHeight = Modifier.defaultMinSize(minHeight = 20.dp)
