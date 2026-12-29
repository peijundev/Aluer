package com.aluer.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.NetworkOffender
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.CanvasProgressBar
import com.aluer.desktop.ui.ConfirmDialog
import com.aluer.desktop.ui.DataTable
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.Format
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.KpiCard
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.LocalAluerSemanticColors
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.TableColumn

private data class NetworkActionDialog(
    val quarantine: Boolean,
    val ip: String,
)

/**
 * 网络页：风险 IP 列表、网络事件、单 IP 画像查询以及隔离/释放操作。
 *
 * WHY：后端把 DDoS、端口扫描、数据包检测、入侵检测与信誉库融合为统一评估结果；
 * 桌面端需要把“看风险 → 查详情 → 隔离/释放”串成闭环，所有写操作经 ConfirmDialog 确认。
 */
@Composable
fun NetworkPage(appState: AppState) {
    val offendersState by appState.networkOffenders.collectAsState()
    val incidentsState by appState.networkIncidents.collectAsState()
    val inspectState by appState.networkInspect.collectAsState()
    val busyActions by appState.busyActions.collectAsState()

    var queryIp by remember { mutableStateOf("") }
    var selectedIp by remember { mutableStateOf<String?>(null) }
    var actionDialog by remember { mutableStateOf<NetworkActionDialog?>(null) }

    val offenders = offendersState.data.orEmpty()
    val incidents = incidentsState.data.orEmpty()
    val inspected = inspectState.data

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
                    text = "网络威胁融合 · 风险 IP ${offenders.size} 个 · 事件 ${incidents.size} 条",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "GET /api/security/network/offenders|incidents|ip · POST quarantine|release",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshCurrent() }) { Text("刷新网络数据") }
        }

        val anyError = offendersState.error ?: incidentsState.error
        if (anyError != null && (offenders.isNotEmpty() || incidents.isNotEmpty())) {
            InlineErrorBanner(
                message = "刷新网络数据失败（显示上次数据）：$anyError",
                onRetry = { appState.refreshCurrent() },
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            KpiCard(
                title = "风险 IP",
                value = offenders.size.toString(),
                subtitle = "接口返回的评估对象",
                severityKey = if (offenders.isEmpty()) "success" else "warning",
                modifier = Modifier.weight(1f),
            )
            KpiCard(
                title = "已隔离",
                value = offenders.count { it.quarantined }.toString(),
                subtitle = "处于融合隔离名单",
                severityKey = if (offenders.any { it.quarantined }) "critical" else "success",
                modifier = Modifier.weight(1f),
            )
            KpiCard(
                title = "网络事件",
                value = incidents.size.toString(),
                subtitle = "最近 20 条融合事件",
                severityKey = if (incidents.isEmpty()) "success" else "warning",
                modifier = Modifier.weight(1f),
            )
            KpiCard(
                title = "最高风险分",
                value = (offenders.maxOfOrNull { it.riskScore } ?: 0).coerceIn(0, 100).toString(),
                unit = "/ 100",
                subtitle = offenders.maxByOrNull { it.riskScore }?.ip ?: "-",
                severityKey = Format.riskSeverity(offenders.maxOfOrNull { it.riskScore } ?: 0),
                progress = (offenders.maxOfOrNull { it.riskScore } ?: 0) / 100f,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            SectionCard(
                title = "高风险 IP",
                subtitle = "GET /api/security/network/offenders?limit=20",
                modifier = Modifier.weight(1.25f),
            ) {
                when {
                    offenders.isEmpty() && offendersState.loading -> LoadingState(text = "正在加载风险 IP…")
                    offenders.isEmpty() && offendersState.error != null -> ErrorState(
                        message = offendersState.error ?: "加载失败",
                        onRetry = { appState.refreshCurrent() },
                    )
                    offenders.isEmpty() -> EmptyState(title = "暂无风险 IP", description = "当前没有风险分大于 0 或被封禁/隔离的 IP")
                    else -> {
                        DataTable(
                            columns = listOf(
                                TableColumn("IP", 1.2f),
                                TableColumn("风险分", 0.65f),
                                TableColumn("等级", 0.65f),
                                TableColumn("封禁", 0.55f),
                                TableColumn("隔离", 0.55f),
                                TableColumn("主要原因", 1.8f),
                            ),
                            rows = offenders.map { item ->
                                listOf(
                                    item.ip,
                                    item.riskScore.toString(),
                                    item.riskLevel,
                                    if (item.blocked) "是" else "否",
                                    if (item.quarantined) "是" else "否",
                                    item.reasons.joinToString("；").ifBlank { "-" },
                                )
                            },
                            selectedIndex = offenders.indexOfFirst { it.ip == (selectedIp ?: inspected?.ip) }.takeIf { it >= 0 },
                            onRowClick = { index ->
                                val ip = offenders[index].ip
                                selectedIp = ip
                                queryIp = ip
                                appState.inspectNetworkIp(ip)
                            },
                        )
                        Spacer(Modifier.height(AluerSpacing.md))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val target = selectedIp ?: inspected?.ip
                            OutlinedButton(
                                onClick = { target?.let { queryIp = it; appState.inspectNetworkIp(it) } },
                                enabled = !target.isNullOrBlank(),
                            ) { Text("查看所选 IP") }
                            Button(
                                onClick = { target?.let { actionDialog = NetworkActionDialog(true, it) } },
                                enabled = !target.isNullOrBlank() && "network-quarantine" !in busyActions,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            ) { Text("隔离所选 IP") }
                            OutlinedButton(
                                onClick = { target?.let { actionDialog = NetworkActionDialog(false, it) } },
                                enabled = !target.isNullOrBlank() && "network-release" !in busyActions,
                            ) { Text("释放所选 IP") }
                        }
                    }
                }
            }

            IpInspectCard(
                queryIp = queryIp,
                onQueryChange = { queryIp = it },
                inspectState = inspectState,
                busyActions = busyActions,
                onInspect = {
                    selectedIp = queryIp.trim().takeIf { it.isNotBlank() }
                    appState.inspectNetworkIp(queryIp)
                },
                onClear = {
                    queryIp = ""
                    selectedIp = null
                    appState.clearNetworkInspect()
                },
                onQuarantine = { inspected?.ip?.let { actionDialog = NetworkActionDialog(true, it) } },
                onRelease = { inspected?.ip?.let { actionDialog = NetworkActionDialog(false, it) } },
                modifier = Modifier.weight(1f),
            )
        }

        SectionCard(
            title = "网络事件",
            subtitle = "GET /api/security/network/incidents?limit=20（按时间倒序）",
        ) {
            when {
                incidents.isEmpty() && incidentsState.loading -> LoadingState(text = "正在加载网络事件…")
                incidents.isEmpty() && incidentsState.error != null -> ErrorState(
                    message = incidentsState.error ?: "加载失败",
                    onRetry = { appState.refreshCurrent() },
                )
                incidents.isEmpty() -> EmptyState(title = "暂无网络事件", description = "DDoS、端口扫描、数据包检测与入侵检测事件会聚合到这里")
                else -> DataTable(
                    columns = listOf(
                        TableColumn("时间", 1.05f),
                        TableColumn("来源", 0.85f),
                        TableColumn("IP", 1.1f),
                        TableColumn("类型", 1.05f),
                        TableColumn("风险分", 0.6f),
                        TableColumn("详情", 2.1f),
                    ),
                    rows = incidents.map { incident ->
                        listOf(
                            Format.timestamp(incident.timestamp),
                            incident.source.ifBlank { "-" },
                            incident.ip.ifBlank { "-" },
                            incident.type.ifBlank { "-" },
                            incident.riskScore.toString(),
                            incident.details.ifBlank { "-" },
                        )
                    },
                )
            }
        }
    }

    actionDialog?.let { dialog ->
        val busyKey = if (dialog.quarantine) "network-quarantine" else "network-release"
        val busy = busyKey in busyActions
        if (dialog.quarantine) {
            ConfirmDialog(
                title = "隔离 IP ${dialog.ip}？",
                message = "将把 ${dialog.ip} 加入 DDoS 防护、防火墙与 IP 信誉黑名单，并写一条安全审计事件。该 IP 的现有连接会立即受限。",
                confirmLabel = if (busy) "隔离中…" else "确认隔离",
                danger = true,
                showReason = true,
                reasonLabel = "隔离原因",
                initialReason = "Desktop console quarantine",
                confirmEnabled = !busy,
                onConfirm = { reason ->
                    actionDialog = null
                    appState.quarantineIp(dialog.ip, reason)
                },
                onDismiss = { actionDialog = null },
            )
        } else {
            ConfirmDialog(
                title = "释放 IP ${dialog.ip}？",
                message = "将从 DDoS 防护、防火墙与 IP 信誉黑名单中移除 ${dialog.ip}，并清除隔离记录。若该 IP 仍在攻击，建议同时调整护盾模式。",
                confirmLabel = if (busy) "释放中…" else "确认释放",
                showReason = true,
                reasonLabel = "释放原因",
                initialReason = "Desktop console release",
                confirmEnabled = !busy,
                onConfirm = { reason ->
                    actionDialog = null
                    appState.releaseIp(dialog.ip, reason)
                },
                onDismiss = { actionDialog = null },
            )
        }
    }
}

@Composable
private fun IpInspectCard(
    queryIp: String,
    onQueryChange: (String) -> Unit,
    inspectState: com.aluer.desktop.state.DataState<NetworkOffender>,
    busyActions: Set<String>,
    onInspect: () -> Unit,
    onClear: () -> Unit,
    onQuarantine: () -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val inspected = inspectState.data
    SectionCard(
        title = "IP 画像查询",
        subtitle = "GET /api/security/network/ip?ip=",
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = queryIp,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
                label = { Text("IP 地址") },
                placeholder = { Text("例如 203.0.113.9") },
                singleLine = true,
            )
            Button(onClick = onInspect, enabled = queryIp.isNotBlank() && !inspectState.loading) { Text("查询") }
            TextButton(onClick = onClear) { Text("清空") }
        }
        Spacer(Modifier.height(AluerSpacing.md))
        when {
            inspectState.loading && inspected == null -> LoadingState(text = "正在评估 IP 风险…")
            inspectState.error != null && inspected == null -> ErrorState(
                message = inspectState.error ?: "查询失败",
                onRetry = onInspect,
            )
            inspected == null -> EmptyState(
                title = "尚未查询 IP",
                description = "输入 IP 或点击左侧风险 IP 行，查看风险分、封禁/隔离状态与详细原因",
            )
            else -> {
                val severity = inspected.severityKey()
                val accent = LocalAluerSemanticColors.current.colorFor(Format.riskSeverity(inspected.riskScore))
                if (inspectState.error != null) {
                    InlineErrorBanner(message = "刷新失败（显示上次结果）：${inspectState.error}")
                    Spacer(Modifier.height(AluerSpacing.sm))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Text(
                        text = inspected.ip.ifBlank { "-" },
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f),
                    )
                    SeverityBadge(text = "风险 ${inspected.riskScore}", severityKey = severity)
                    SeverityBadge(text = inspected.riskLevel, severityKey = severity)
                }
                Spacer(Modifier.height(AluerSpacing.sm))
                CanvasProgressBar(
                    progress = (inspected.riskScore.coerceIn(0, 100)) / 100f,
                    color = accent,
                    height = 8.dp,
                )
                Spacer(Modifier.height(AluerSpacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    SeverityBadge(
                        text = if (inspected.blocked) "已封禁" else "未封禁",
                        severityKey = if (inspected.blocked) "critical" else "success",
                    )
                    SeverityBadge(
                        text = if (inspected.quarantined) "已隔离" else "未隔离",
                        severityKey = if (inspected.quarantined) "critical" else "success",
                    )
                }
                Spacer(Modifier.height(AluerSpacing.md))
                KeyValueRow("风险分", "${inspected.riskScore} / 100")
                KeyValueRow("风险等级", inspected.riskLevel)
                Spacer(Modifier.height(AluerSpacing.sm))
                Text("判定原因", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (inspected.reasons.isEmpty()) {
                    Text("-", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                } else {
                    inspected.reasons.forEach { reason ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("•", style = MaterialTheme.typography.bodySmall, color = accent)
                            Text(reason, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (inspected.metadata.isNotEmpty()) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    Text("Metadata", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            text = inspected.metadata.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(AluerSpacing.sm),
                        )
                    }
                }
                Spacer(Modifier.height(AluerSpacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    Button(
                        onClick = onQuarantine,
                        enabled = inspected.ip.isNotBlank() && "network-quarantine" !in busyActions,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) { Text("隔离此 IP") }
                    OutlinedButton(
                        onClick = onRelease,
                        enabled = inspected.ip.isNotBlank() && "network-release" !in busyActions,
                    ) { Text("释放此 IP") }
                }
            }
        }
    }
}
