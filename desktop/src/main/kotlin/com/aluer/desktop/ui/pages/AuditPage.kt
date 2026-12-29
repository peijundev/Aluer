package com.aluer.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.AuditFeed
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.DataTable
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.Format
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KpiCard
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.TableColumn

private val auditKinds = listOf("全部", "审计事件", "网络事件", "护盾切换", "活跃告警")

/** 统一后的审计/事件行，供混合过滤与表格渲染。 */
private data class AuditRow(
    val kind: String,
    val category: String,
    val actor: String,
    val action: String,
    val details: String,
    val timestamp: String,
    val severityKey: String,
)

private fun buildAuditRows(feed: AuditFeed): List<AuditRow> = buildList {
    feed.activeAlerts.forEach { alert ->
        add(
            AuditRow(
                kind = "活跃告警",
                category = "ALERT",
                actor = alert.player.ifBlank { "-" },
                action = alert.type.ifBlank { "-" },
                details = alert.details.ifBlank { if (alert.resolved) "已解决" else "未解决" },
                timestamp = Format.auditTimestamp(alert.timestamp),
                severityKey = "critical",
            )
        )
    }
    feed.events.forEach { event ->
        add(
            AuditRow(
                kind = "审计事件",
                category = event.category.ifBlank { "UNCATEGORIZED" },
                actor = event.player.ifBlank { "-" },
                action = event.action.ifBlank { "-" },
                details = event.details.ifBlank { "-" },
                timestamp = Format.auditTimestamp(event.timestamp),
                severityKey = Format.auditCategorySeverity(event.category),
            )
        )
    }
    feed.networkIncidents.forEach { incident ->
        add(
            AuditRow(
                kind = "网络事件",
                category = incident.source.ifBlank { "network" },
                actor = incident.ip.ifBlank { "-" },
                action = incident.type.ifBlank { "-" },
                details = "${incident.details.ifBlank { "-" }}（风险分 ${incident.riskScore}）",
                timestamp = Format.timestamp(incident.timestamp),
                severityKey = Format.riskSeverity(incident.riskScore),
            )
        )
    }
    feed.shieldTransitions.forEach { transition ->
        add(
            AuditRow(
                kind = "护盾切换",
                category = "SHIELD",
                actor = transition.reason.ifBlank { "-" },
                action = transition.mode.ifBlank { "-" },
                details = "risk=${transition.riskScore} · heat=${transition.kernelHeat} · actions=${transition.actions.size}",
                timestamp = Format.timestamp(transition.timestamp),
                severityKey = Format.shieldModeSeverity(transition.mode),
            )
        )
    }
}

/**
 * 审计页：合并展示审计事件、网络事件、护盾切换与活跃告警，并支持按类型、分类与关键词过滤。
 *
 * WHY：安全事件分散在 SecurityAuditService、NetworkThreatFusionService、Shield 与告警表中；
 * 运维排障时需要在一个视图里按“类型 + 分类 + 关键词”快速缩小范围，而不是在多个页面之间跳转。
 */
@Composable
fun AuditPage(appState: AppState) {
    val auditState by appState.audit.collectAsState()
    val feed = auditState.data

    var selectedKind by remember { mutableStateOf("全部") }
    var selectedCategory by remember { mutableStateOf("全部分类") }
    var keyword by remember { mutableStateOf("") }
    var categoryMenuOpen by remember { mutableStateOf(false) }

    val allRows = remember(feed) { feed?.let(::buildAuditRows).orEmpty() }
    val categories = remember(allRows) {
        listOf("全部分类") + allRows.map { it.category }.filter { it.isNotBlank() }.distinct().sorted()
    }
    LaunchedEffect(categories) {
        if (selectedCategory !in categories) selectedCategory = "全部分类"
    }

    val filtered = remember(allRows, selectedKind, selectedCategory, keyword) {
        val key = keyword.trim().lowercase()
        allRows.filter { row ->
            val kindMatch = selectedKind == "全部" || row.kind == selectedKind
            val categoryMatch = selectedCategory == "全部分类" || row.category == selectedCategory
            val keywordMatch = key.isEmpty() || listOf(
                row.kind, row.category, row.actor, row.action, row.details, row.timestamp,
            ).any { it.lowercase().contains(key) }
            kindMatch && categoryMatch && keywordMatch
        }
    }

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
                    text = "审计与事件 · 共 ${allRows.size} 条 · 当前筛选 ${filtered.size} 条",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "GET /api/console/audit?limit=200 · 合并审计事件、网络事件、护盾切换与活跃告警",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshCurrent() }) { Text("刷新审计") }
        }

        if (auditState.error != null && feed != null) {
            InlineErrorBanner(
                message = "刷新审计失败（显示上次数据）：${auditState.error}",
                onRetry = { appState.refreshCurrent() },
            )
        }

        if (feed != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
            ) {
                KpiCard(
                    title = "审计事件",
                    value = feed.events.size.toString(),
                    subtitle = "安全审计日志最近记录",
                    severityKey = "info",
                    modifier = Modifier.weight(1f),
                )
                KpiCard(
                    title = "网络事件",
                    value = feed.networkIncidents.size.toString(),
                    subtitle = "融合威胁事件",
                    severityKey = if (feed.networkIncidents.isEmpty()) "success" else "warning",
                    modifier = Modifier.weight(1f),
                )
                KpiCard(
                    title = "护盾切换",
                    value = feed.shieldTransitions.size.toString(),
                    subtitle = "最近模式变更记录",
                    severityKey = "info",
                    modifier = Modifier.weight(1f),
                )
                KpiCard(
                    title = "活跃告警",
                    value = feed.activeAlerts.size.toString(),
                    subtitle = "等待处置的安全告警",
                    severityKey = if (feed.activeAlerts.isEmpty()) "success" else "critical",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        SectionCard(
            title = "分类与关键词过滤",
            subtitle = "先按类型/分类缩小范围，再用关键词匹配对象、动作与详情",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                auditKinds.forEach { kind ->
                    FilterChip(
                        selected = selectedKind == kind,
                        onClick = { selectedKind = kind },
                        label = { Text(kind) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = AluerSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    OutlinedButton(onClick = { categoryMenuOpen = true }) {
                        Text("分类：$selectedCategory")
                    }
                    DropdownMenu(expanded = categoryMenuOpen, onDismissRequest = { categoryMenuOpen = false }) {
                        categories.forEach { category ->
                            DropdownMenuItem(
                                text = { Text(category) },
                                onClick = {
                                    selectedCategory = category
                                    categoryMenuOpen = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("关键词") },
                    placeholder = { Text("匹配类型、分类、对象、动作、详情或时间") },
                    singleLine = true,
                )
                OutlinedButton(
                    onClick = {
                        selectedKind = "全部"
                        selectedCategory = "全部分类"
                        keyword = ""
                    },
                ) { Text("清除筛选") }
            }
        }

        SectionCard(
            title = "事件列表",
            subtitle = "筛选结果 ${filtered.size} 条 / 全部 ${allRows.size} 条",
        ) {
            when {
                feed == null && auditState.loading -> LoadingState(text = "正在加载审计数据…")
                feed == null && auditState.error != null -> ErrorState(
                    message = auditState.error ?: "加载失败",
                    onRetry = { appState.refreshCurrent() },
                )
                feed == null -> EmptyState(title = "暂无审计数据")
                allRows.isEmpty() -> EmptyState(
                    title = "暂无审计与安全事件",
                    description = "安全审计、网络威胁与护盾切换产生记录后会显示在这里",
                )
                else -> DataTable(
                    columns = listOf(
                        TableColumn("时间", 1.1f),
                        TableColumn("类型", 0.75f),
                        TableColumn("分类", 1.05f),
                        TableColumn("对象", 1.05f),
                        TableColumn("动作", 1.15f),
                        TableColumn("详情", 2.2f),
                    ),
                    rows = filtered.map { row ->
                        listOf(
                            row.timestamp,
                            row.kind,
                            row.category,
                            row.actor,
                            row.action,
                            row.details,
                        )
                    },
                    emptyText = "没有符合当前筛选条件的事件，请调整类型、分类或关键词",
                )
            }
        }
    }
}
