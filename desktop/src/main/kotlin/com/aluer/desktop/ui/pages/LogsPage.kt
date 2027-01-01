package com.aluer.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aluer.desktop.data.StreamState
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.log.AutoFollowEffect
import com.aluer.desktop.ui.log.LogPalette
import com.aluer.desktop.ui.log.LogRow
import com.aluer.desktop.ui.log.formatLogTime
import com.aluer.desktop.ui.settings.SettingsSearchBar
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

private data class SourceOption(val key: String?, val label: String)
private data class LevelOption(val key: String?, val label: String)

private val sourceOptions = listOf(
    SourceOption(null, "全部"),
    SourceOption(LogSources.ENGINE, "引擎"),
    SourceOption(LogSources.MINECRAFT, "Minecraft"),
    SourceOption(LogSources.INSTALLER, "安装器"),
    SourceOption(LogSources.ACP, "ACP"),
    SourceOption(LogSources.DESKTOP, "桌面"),
)

private val levelOptions = listOf(
    LevelOption(null, "全部"),
    LevelOption(LogLevels.TRACE, "TRACE+"),
    LevelOption(LogLevels.DEBUG, "DEBUG+"),
    LevelOption(LogLevels.INFO, "INFO+"),
    LevelOption(LogLevels.WARN, "WARN+"),
    LevelOption(LogLevels.ERROR, "ERROR"),
)

/**
 * 日志页：全量日志实时流、级别/来源筛选、搜索高亮、暂停/恢复、Verbose 切换与复制导出。
 */
@Composable
fun LogsPage(appState: AppState) {
    val logs by appState.logs.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    var levelFilter by remember { mutableStateOf<String?>(null) }
    var sourceFilter by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    // 搜索输入防抖：输入框立即响应，过滤与高亮在停止输入约 120ms 后才重算
    var appliedSearch by remember { mutableStateOf("") }
    var autoFollow by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val busyVerbose = "logs-verbose" in busyActions

    LaunchedEffect(Unit) {
        appState.startLogStreaming()
    }
    LaunchedEffect(search) {
        delay(120L)
        appliedSearch = search
    }

    val filtered = remember(logs.entries, levelFilter, sourceFilter, appliedSearch) {
        val needle = appliedSearch.trim()
        val minRank = levelFilter?.let { LogLevels.rank(it) } ?: 0
        logs.entries.filter { entry ->
            if (sourceFilter != null && entry.source != sourceFilter) return@filter false
            if (LogLevels.rank(entry.level) < minRank) return@filter false
            if (needle.isNotEmpty() &&
                !entry.message.contains(needle, ignoreCase = true) &&
                !entry.logger.contains(needle, ignoreCase = true) &&
                !(entry.throwable?.contains(needle, ignoreCase = true) ?: false)
            ) return@filter false
            true
        }
    }

    val levelCounts = remember(logs.entries) {
        logs.entries.groupingBy { LogLevels.normalize(it.level) }.eachCount()
    }
    val sourceCounts = remember(logs.entries) {
        logs.entries.groupingBy { it.source }.eachCount()
    }

    val connectionLabel = when {
        logs.paused -> "已暂停" to LogPalette.warn
        logs.streamState is StreamState.Connected -> "实时流已连接" to LogPalette.success
        logs.streamState is StreamState.Reconnecting -> "重连中" to LogPalette.warn
        logs.connected -> "已连接" to LogPalette.success
        logs.error != null -> "未连接" to LogPalette.error
        else -> "连接中…" to LogPalette.muted
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        // 工具栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            Text(
                text = "共 ${logs.entries.size} 条 · 显示 ${filtered.size} 条 · 开启 Verbose 查看 DEBUG/TRACE 输出",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(connectionLabel.second.copy(alpha = 0.14f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(connectionLabel.second)
                        .padding(3.dp),
                )
                Text(connectionLabel.first, color = connectionLabel.second, fontSize = 12.sp)
            }
            Text("Verbose", style = MaterialTheme.typography.labelMedium)
            Switch(
                checked = logs.verbose,
                onCheckedChange = { appState.setLogVerbose(it) },
                enabled = !busyVerbose,
            )
            OutlinedButton(onClick = { appState.setLogsPaused(!logs.paused) }) {
                Text(if (logs.paused) "继续接收" else "暂停")
            }
            OutlinedButton(onClick = { appState.refreshLogs() }, enabled = !logs.loading) {
                Text("刷新")
            }
        }

        // 筛选条
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            Text("级别", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            levelOptions.forEach { option ->
                FilterPill(
                    label = if (option.key == null) option.label else "${option.label} ${levelCounts[option.key] ?: 0}",
                    selected = levelFilter == option.key,
                    onClick = { levelFilter = option.key },
                )
            }
            Spacer(Modifier.width(AluerSpacing.sm))
            Text("来源", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            sourceOptions.forEach { option ->
                FilterPill(
                    label = if (option.key == null) option.label else "${option.label} ${sourceCounts[option.key] ?: 0}",
                    selected = sourceFilter == option.key,
                    onClick = { sourceFilter = option.key },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            SettingsSearchBar(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.weight(1f),
                placeholder = "搜索日志（消息、logger、异常栈）",
            )
            OutlinedButton(onClick = {
                val text = filtered.joinToString("\n") { entry ->
                    "${formatLogTime(entry.timestamp)} ${entry.level} [${entry.source}] ${entry.logger}: " +
                        "${entry.message}${entry.throwable?.let { "\n$it" }.orEmpty()}"
                }
                runCatching {
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
                }
                appState.notify("已复制当前 ${filtered.size} 条日志", "success")
            }) { Text("复制") }
            TextButton(onClick = { appState.clearLogsView() }) { Text("清空视图") }
        }

        if (logs.error != null && logs.entries.isNotEmpty()) {
            InlineErrorBanner(message = "日志流已中断，请检查引擎连接后重试。", details = logs.error)
        }
        if (logs.dropped > 0) {
            Text(
                text = "服务端提示：慢客户端/环形缓冲曾丢弃 ${logs.dropped} 条日志，可刷新历史回补最近日志",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }

        // 黑色终端控制台
        Surface(
            modifier = Modifier.fillMaxSize().weight(1f),
            shape = RoundedCornerShape(12.dp),
            color = LogPalette.consoleBackground,
            border = BorderStroke(1.dp, LogPalette.consoleBorder),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    logs.loading && logs.entries.isEmpty() -> LoadingState(
                        modifier = Modifier.align(Alignment.Center),
                        text = "正在加载日志历史…",
                    )
                    logs.error != null && logs.entries.isEmpty() -> ErrorState(
                        message = logs.error ?: "日志加载失败",
                        modifier = Modifier.align(Alignment.Center).padding(AluerSpacing.xl),
                        onRetry = { appState.refreshLogs() },
                    )
                    filtered.isEmpty() -> Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (logs.entries.isEmpty()) "暂无日志" else "没有符合筛选条件的日志",
                            color = LogPalette.defaultText,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = if (logs.entries.isEmpty()) "等待引擎、Minecraft、安装器或 ACP 输出…" else "调整级别/来源/搜索条件",
                            color = LogPalette.muted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                        ) {
                            items(filtered, key = { it.seq }) { entry ->
                                LogRow(entry = entry, search = appliedSearch)
                            }
                        }
                        // 用户滚动位置侦测：离开底部时关闭自动跟随
                        LaunchedEffect(listState.isScrollInProgress) {
                            if (listState.isScrollInProgress && listState.canScrollForward) {
                                autoFollow = false
                            }
                        }
                        AutoFollowEffect(
                            listState = listState,
                            itemCount = filtered.size,
                            lastItemKey = filtered.lastOrNull()?.seq,
                            autoFollow = autoFollow,
                        )
                        if (!autoFollow) {
                            Button(
                                onClick = {
                                    autoFollow = true
                                    scope.launch { if (filtered.isNotEmpty()) listState.scrollToItem(filtered.lastIndex) }
                                },
                                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                            ) { Text("跟随最新日志") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(
                BorderStroke(
                    1.dp,
                    if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
                ),
                RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(text = label, color = fg, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
    }
}
