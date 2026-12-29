package com.aluer.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.ModuleInfo
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.CanvasProgressBar
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.Format
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KpiCard
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.LocalAluerSemanticColors
import com.aluer.desktop.ui.SeverityBadge

private fun moduleSeverity(status: String): String {
    val upper = status.trim().uppercase()
    return when {
        upper.contains("ERROR") || upper.contains("FAIL") || upper.contains("CRITICAL") -> "critical"
        upper.contains("OBSERVE") || upper.contains("QUEUE") || upper == "FALSE" || upper == "TRUE" -> "info"
        upper.contains("ACTIVE") || upper.contains("RUNNING") || upper.contains("ONLINE") -> "success"
        upper == "DRY-RUN" || upper == "DRYRUN" -> "warning"
        else -> Format.statusSeverity(status).let { if (it == "unknown") "info" else it }
    }
}

/** 模块页：展示 `/api/console/modules` 的 Mirage Shield、内核、任务总线、SSH 等模块目录与信号强度。 */
@Composable
fun ModulesPage(appState: AppState) {
    val modulesState by appState.modules.collectAsState()
    val overviewState by appState.overview.collectAsState()
    val items = modulesState.data.orEmpty()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "模块目录 · ${items.size} 个模块",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "数据来源：GET /api/console/modules；signal 为模块当前负载/活动强度（0–100）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshCurrent() }) { Text("刷新模块") }
        }

        if (modulesState.error != null && items.isNotEmpty()) {
            InlineErrorBanner(
                message = "刷新模块失败（显示上次数据）：${modulesState.error}",
                onRetry = { appState.refreshCurrent() },
            )
        }

        when {
            items.isEmpty() && modulesState.loading -> LoadingState(text = "正在加载模块目录…")
            items.isEmpty() && modulesState.error != null -> ErrorState(
                message = modulesState.error ?: "加载失败",
                onRetry = { appState.refreshCurrent() },
            )
            items.isEmpty() -> EmptyState(title = "暂无模块信息", description = "引擎未返回模块目录")
            else -> {
                val averageSignal = items.map { it.signal.coerceIn(0, 100) }.average().toInt()
                val peak = items.maxByOrNull { it.signal }
                val active = items.count { moduleSeverity(it.status) == "success" }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                ) {
                    KpiCard(
                        title = "模块总数",
                        value = items.size.toString(),
                        subtitle = "来自引擎模块目录",
                        severityKey = "info",
                        modifier = Modifier.weight(1f),
                    )
                    KpiCard(
                        title = "活跃模块",
                        value = active.toString(),
                        subtitle = "状态为 ACTIVE / RUNNING",
                        severityKey = if (active > 0) "success" else "warning",
                        modifier = Modifier.weight(1f),
                    )
                    KpiCard(
                        title = "平均信号",
                        value = averageSignal.toString(),
                        unit = "/ 100",
                        severityKey = Format.riskSeverity(averageSignal),
                        progress = averageSignal / 100f,
                        modifier = Modifier.weight(1f),
                    )
                    KpiCard(
                        title = "最高信号",
                        value = peak?.signal?.toString() ?: "0",
                        unit = "/ 100",
                        subtitle = peak?.name ?: "-",
                        severityKey = Format.riskSeverity(peak?.signal ?: 0),
                        progress = (peak?.signal ?: 0) / 100f,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (overviewState.data != null) {
                    Text(
                        text = "最近同步：${Format.timestamp(overviewState.data?.timestamp)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
                        verticalAlignment = Alignment.Top,
                    ) {
                        pair.forEach { module ->
                            ModuleCard(module = module, modifier = Modifier.weight(1f))
                        }
                        if (pair.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModuleCard(module: ModuleInfo, modifier: Modifier = Modifier) {
    val severity = moduleSeverity(module.status)
    val signal = module.signal.coerceIn(0, 100)
    val accent = LocalAluerSemanticColors.current.colorFor(Format.riskSeverity(signal))
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(AluerSpacing.lg), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(text = module.name.ifBlank { module.id }, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = module.id,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SeverityBadge(text = module.status.ifBlank { "-" }, severityKey = severity)
            }
            Text(
                text = module.summary.ifBlank { "-" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            ) {
                Text("信号", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CanvasProgressBar(
                    progress = signal / 100f,
                    color = accent,
                    modifier = Modifier.weight(1f),
                    height = 7.dp,
                )
                Text(
                    text = signal.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                )
            }
        }
    }
}
