package com.aluer.desktop.ui.pages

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.HealthReport
import com.aluer.desktop.data.OverviewData
import com.aluer.desktop.data.ServerOverview
import com.aluer.desktop.data.ShieldStatus
import com.aluer.desktop.data.intOr
import com.aluer.desktop.data.longOr
import com.aluer.desktop.data.obj
import com.aluer.desktop.data.str
import com.aluer.desktop.data.strOr
import com.aluer.desktop.state.AppPage
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DataState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.CanvasLineChart
import com.aluer.desktop.ui.CanvasProgressBar
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.KpiCard
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.LocalAluerSemanticColors
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.StatusDot
import com.aluer.desktop.ui.ConfirmDialog
import com.aluer.desktop.ui.Format

/** 四种可切换护盾模式及说明。 */
private val shieldModes = listOf(
    "FORTIFY" to "强化",
    "MIRAGE" to "偏转",
    "SHELTER" to "封锁",
    "RECOVERY" to "恢复",
)

private fun shieldModeLabel(mode: String): String = when (mode.uppercase()) {
    "OBSERVE" -> "观察"
    "FORTIFY" -> "强化"
    "MIRAGE" -> "偏转"
    "SHELTER" -> "封锁"
    "RECOVERY" -> "恢复"
    else -> mode
}

private fun modeDescription(mode: String): String = when (mode.uppercase()) {
    "FORTIFY" -> "提升分布式防御等级到 MEDIUM，并把边缘安全级别调至 high；适合风险上升初期。"
    "MIRAGE" -> "防御等级升至 HIGH，负载均衡切到最少连接，并对高风险 IP 发起边缘挑战与限流。"
    "SHELTER" -> "进入最高等级封锁：开启 Under Attack、挑战并封禁高风险 IP、锁定白名单并准备备份。该模式会影响所有在线玩家，必须填写原因并二次确认。"
    "RECOVERY" -> "防御等级回落到 MEDIUM，并触发一次自愈恢复周期，适合攻击回落后收敛。"
    else -> "切换护盾模式。"
}

private fun healthComponentTitle(id: String): String = when (id) {
    "rcon" -> "RCON 桥接"
    "ai-hooks" -> "AI Hooks"
    "email-alert" -> "邮件告警"
    "security" -> "安全引擎"
    "self-healing" -> "自愈编排"
    else -> id
}

/** 快捷操作对话框配置。 */
private data class QuickActionDialog(
    val action: String,
    val title: String,
    val message: String,
    val confirmLabel: String,
    val danger: Boolean = false,
    val showReason: Boolean = false,
    val requireReason: Boolean = false,
    val needsIp: Boolean = false,
)

private val quickActionDialogs = listOf(
    QuickActionDialog(
        action = "backup-now",
        title = "立即创建备份？",
        message = "将立即触发一次计划备份，备份过程可能占用磁盘 I/O。",
        confirmLabel = "立即备份",
        showReason = true,
    ),
    QuickActionDialog(
        action = "shield-mirage",
        title = "启用偏转模式？",
        message = modeDescription("MIRAGE"),
        confirmLabel = "启用偏转模式",
        showReason = true,
    ),
    QuickActionDialog(
        action = "shield-shelter",
        title = "进入封锁模式（高风险）",
        message = modeDescription("SHELTER"),
        confirmLabel = "确认进入封锁模式",
        danger = true,
        showReason = true,
        requireReason = true,
    ),
    QuickActionDialog(
        action = "whitelist-on",
        title = "开启服务器白名单？",
        message = "将通过 RCON 启用 Minecraft 白名单，未在白名单内的玩家将无法进入服务器。",
        confirmLabel = "开启白名单",
        danger = true,
        showReason = true,
    ),
    QuickActionDialog(
        action = "quarantine-ip",
        title = "隔离风险 IP",
        message = "将目标 IP 加入 DDoS 黑名单、防火墙黑名单与信誉黑名单，并记录审计事件。",
        confirmLabel = "确认隔离",
        danger = true,
        showReason = true,
        needsIp = true,
    ),
)

/**
 * 总览页：实时 KPI、Mirage Shield 四模式切换、内存历史 Canvas 趋势、健康组件、
 * 审计摘要与快捷操作。
 */
@Composable
fun OverviewPage(appState: AppState) {
    val overviewState by appState.overview.collectAsState()
    val healthState by appState.health.collectAsState()
    val memoryHistory by appState.memoryHistory.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    var shieldModeDialog by remember { mutableStateOf<String?>(null) }
    var quickDialog by remember { mutableStateOf<QuickActionDialog?>(null) }
    var quarantineIpInput by remember { mutableStateOf("") }

    val data = overviewState.data
    if (data == null) {
        when {
            overviewState.loading -> LoadingState(modifier = Modifier.fillMaxSize(), text = "正在加载总览数据…")
            overviewState.error != null -> ErrorState(
                message = overviewState.error ?: "未知错误",
                modifier = Modifier.padding(top = AluerSpacing.xl),
                onRetry = { appState.refreshCurrent() },
            )
            else -> EmptyState(title = "尚无总览数据", description = "请检查引擎地址或点击顶栏刷新")
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
    ) {
        if (overviewState.error != null) {
            InlineErrorBanner(
                message = "刷新失败，当前显示上次读取的数据。",
                details = overviewState.error,
                onRetry = { appState.refreshCurrent() },
            )
        }
        OverviewHeading(data)
        OverviewKpiRow(data)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            ShieldPanel(
                shield = data.defense.shield,
                busyActions = busyActions,
                modifier = Modifier.weight(1.25f),
                onModeClick = { mode -> shieldModeDialog = mode },
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            ) {
                MemoryTrendCard(memoryHistory)
                ServerAndKernelCard(data)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            HealthComponentsCard(
                healthState = healthState,
                modifier = Modifier.weight(1f),
                onRetry = { appState.refreshCurrent() },
            )
            AuditSummaryCard(
                data = data,
                modifier = Modifier.weight(1f),
                onViewAll = { appState.selectPage(AppPage.AUDIT) },
            )
        }
        QuickActionsCard(
            busyActions = busyActions,
            onActionClick = { action ->
                quickDialog = quickActionDialogs.firstOrNull { it.action == action }
            },
        )
    }

    // 护盾模式切换二次确认；SHELTER 必须填写原因。
    shieldModeDialog?.let { mode ->
        val danger = mode == "SHELTER"
        ConfirmDialog(
            title = if (danger) "二次确认：进入封锁模式？" else "切换到${shieldModeLabel(mode)}模式？",
            message = modeDescription(mode),
            confirmLabel = if (danger) "确认进入封锁模式" else "确认切换",
            danger = danger,
            showReason = true,
            requireReason = danger,
            reasonLabel = "切换原因",
            reasonPlaceholder = if (danger) "例如：检测到 DDoS，需要立即封锁" else "可选，将写入审计日志",
            onConfirm = { reason ->
                shieldModeDialog = null
                appState.engageShield(mode, reason)
            },
            onDismiss = { shieldModeDialog = null },
        )
    }

    // 快捷操作确认；隔离 IP 额外要求输入目标地址。
    quickDialog?.let { dialog ->
        val busy = "quick-${dialog.action}" in busyActions
        ConfirmDialog(
            title = dialog.title,
            message = dialog.message,
            confirmLabel = if (busy) "执行中…" else dialog.confirmLabel,
            danger = dialog.danger,
            showReason = dialog.showReason,
            requireReason = dialog.requireReason,
            reasonLabel = "操作原因",
            confirmEnabled = !busy && (!dialog.needsIp || quarantineIpInput.isNotBlank()),
            extraContent = if (dialog.needsIp) {
                {
                    OutlinedTextField(
                        value = quarantineIpInput,
                        onValueChange = { quarantineIpInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("目标 IP（必填）") },
                        placeholder = { Text("例如 203.0.113.9") },
                        singleLine = true,
                    )
                }
            } else {
                null
            },
            onConfirm = { reason ->
                val target = quarantineIpInput.trim()
                quickDialog = null
                appState.quickAction(dialog.action, reason, target)
            },
            onDismiss = { quickDialog = null },
        )
    }
}

@Composable
private fun OverviewHeading(data: OverviewData) {
    val activeAlerts = data.audit.activeAlerts.size
    val riskScore = data.defense.shield.riskScore.coerceIn(0, 100)
    val headline = when {
        !data.server.processRunning -> "服务端未运行"
        activeAlerts > 0 -> "有 $activeAlerts 条活跃告警"
        riskScore >= 60 -> "风险评分偏高"
        else -> "服务运行正常"
    }
    val detail = buildString {
        append(if (data.server.processRunning) "服务端运行中" else "服务端未运行")
        append(" · 活跃告警 ").append(activeAlerts)
        append(" · 风险分 ").append(riskScore)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = headline,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            SeverityBadge(
                text = if (data.server.processRunning) "服务端运行中" else "服务端未运行",
                severityKey = if (data.server.processRunning) "success" else "warning",
            )
            Text(
                text = "更新于 ${Format.timestamp(data.timestamp)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun OverviewKpiRow(data: OverviewData) {
    val metrics = data.server.metrics
    val shield = data.defense.shield
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            OverviewMetric(
                title = "TPS",
                value = Format.tps(metrics.tps),
                unit = "/ 20",
                detail = "tick ${Format.decimal(metrics.tickTime, 2)} ms",
                severityKey = Format.tpsSeverity(metrics.tps),
                progress = (metrics.tps / 20.0).toFloat().coerceIn(0f, 1f),
                modifier = Modifier.weight(1f),
            )
            MetricDivider()
            OverviewMetric(
                title = "在线玩家",
                value = metrics.onlinePlayers.toString(),
                detail = "连接数 ${metrics.connections}",
                severityKey = if (data.server.processRunning) "info" else "warning",
                modifier = Modifier.weight(1f),
            )
            MetricDivider()
            OverviewMetric(
                title = "CPU",
                value = Format.decimal(metrics.cpuUsage, 1),
                unit = "%",
                detail = "Minecraft 进程",
                severityKey = Format.cpuSeverity(metrics.cpuUsage),
                progress = (metrics.cpuUsage / 100.0).toFloat().coerceIn(0f, 1f),
                modifier = Modifier.weight(1f),
            )
            MetricDivider()
            OverviewMetric(
                title = "内存",
                value = Format.decimal(metrics.memoryUsage, 1),
                unit = "%",
                detail = "每 ${data.refreshIntervalSeconds}s 刷新",
                severityKey = Format.memorySeverity(metrics.memoryUsage),
                progress = (metrics.memoryUsage / 100.0).toFloat().coerceIn(0f, 1f),
                modifier = Modifier.weight(1f),
            )
            MetricDivider()
            OverviewMetric(
                title = "连接数",
                value = metrics.connections.toString(),
                detail = if (data.server.rconConnected) "RCON 已连接" else "RCON 未连接",
                severityKey = if (data.server.rconConnected) "success" else "unknown",
                modifier = Modifier.weight(1f),
            )
            MetricDivider()
            OverviewMetric(
                title = "风险分",
                value = shield.riskScore.coerceIn(0, 100).toString(),
                unit = "/ 100",
                detail = "当前 ${shieldModeLabel(shield.currentMode)}",
                severityKey = Format.riskSeverity(shield.riskScore),
                progress = (shield.riskScore / 100f).coerceIn(0f, 1f),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MetricDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(58.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    )
}

@Composable
private fun OverviewMetric(
    title: String,
    value: String,
    detail: String,
    severityKey: String,
    modifier: Modifier = Modifier,
    unit: String = "",
    progress: Float? = null,
) {
    val semantic = LocalAluerSemanticColors.current
    Column(
        modifier = modifier.padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (unit.isNotBlank()) {
                Text(
                    text = unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }
        if (progress != null) {
            CanvasProgressBar(
                progress = progress,
                color = semantic.colorFor(severityKey),
                height = 3.dp,
            )
        }
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShieldPanel(
    shield: ShieldStatus,
    busyActions: Set<String>,
    modifier: Modifier = Modifier,
    onModeClick: (String) -> Unit,
) {
    val semantic = LocalAluerSemanticColors.current
    val riskColor = semantic.colorFor(Format.riskSeverity(shield.riskScore))
    SectionCard(
        title = "防护模式",
        subtitle = "当前模式、风险评分和切换入口",
        modifier = modifier,
        actions = {
            SeverityBadge(
                text = "当前 ${shieldModeLabel(shield.currentMode)}",
                severityKey = Format.shieldModeSeverity(shield.currentMode),
            )
            SeverityBadge(
                text = "推荐 ${shieldModeLabel(shield.recommendedMode)}",
                severityKey = Format.shieldModeSeverity(shield.recommendedMode),
            )
        },
    ) {
        if (!shield.enabled) {
            SeverityBadge(text = "护盾配置未启用", severityKey = "critical")
            Spacer(Modifier.height(AluerSpacing.sm))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Text("综合风险", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = "${shield.riskScore} / 100",
                style = MaterialTheme.typography.titleMedium,
                color = riskColor,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = shield.lastTransition?.let { "上次切换为${shieldModeLabel(it.mode)} · ${Format.relativeTime(it.timestamp)}" } ?: "尚无切换记录",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(AluerSpacing.xs))
        CanvasProgressBar(progress = (shield.riskScore / 100f).coerceIn(0f, 1f), color = riskColor, height = 8.dp)
        Spacer(Modifier.height(AluerSpacing.md))

        if (shield.deterrenceMessage.isNotBlank()) {
            Text(
                text = "对外提示：${shield.deterrenceMessage}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = AluerSpacing.md),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            shieldModes.forEach { (mode, label) ->
                val selected = shield.currentMode.equals(mode, ignoreCase = true)
                val busy = "shield-$mode" in busyActions
                val modifier = Modifier.weight(1f)
                val text = if (busy) "$label…" else "$label\n$mode"
                if (selected) {
                    Button(
                        onClick = { onModeClick(mode) },
                        enabled = !busy,
                        modifier = modifier,
                        colors = if (mode == "SHELTER") {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                    ) {
                        Text(text = text, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onModeClick(mode) },
                        enabled = !busy,
                        modifier = modifier,
                        colors = if (mode == "SHELTER") {
                            ButtonDefaults.outlinedButtonColors(contentColor = semantic.critical)
                        } else {
                            ButtonDefaults.outlinedButtonColors()
                        },
                    ) {
                        Text(text = text, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    }
                }
            }
        }
        Text(
            text = "封锁模式会锁定白名单并封禁高风险 IP，切换前需要二次确认并填写原因。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = AluerSpacing.sm),
        )

        Spacer(Modifier.height(AluerSpacing.md))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Spacer(Modifier.height(AluerSpacing.sm))
        Text(
            text = "高风险 IP（最多显示 5 个）",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shield.topOffenders.isEmpty()) {
            Text(
                text = "当前没有高风险 IP",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        } else {
            shield.topOffenders.take(5).forEach { offender ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Text(
                        text = offender.ip.ifBlank { "-" },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.width(128.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SeverityBadge(
                        text = "${offender.riskScore} ${offender.riskLevel}",
                        severityKey = offender.severityKey(),
                    )
                    Text(
                        text = Format.truncate(offender.reasons.firstOrNull() ?: if (offender.quarantined) "已隔离" else "-", 44),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryTrendCard(values: List<Double>) {
    val current = values.lastOrNull() ?: 0.0
    val min = values.minOrNull() ?: 0.0
    val max = values.maxOrNull() ?: 0.0
    val severity = Format.memorySeverity(current)
    val lineColor = LocalAluerSemanticColors.current.colorFor(severity)
    SectionCard(
        title = "内存历史趋势",
        subtitle = "最近 ${values.size} 个采样点 · 最多保留 60 个",
        actions = {
            if (values.isNotEmpty()) {
                SeverityBadge(text = "当前 ${Format.percent(current)}", severityKey = severity)
            }
        },
    ) {
        if (values.isEmpty()) {
            EmptyState(title = "暂无内存采样", description = "等待引擎返回 overview 指标")
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("100%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = "峰值 ${Format.percent(max)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            CanvasLineChart(
                values = values,
                lineColor = lineColor,
                minValue = 0.0,
                maxValue = 100.0,
                modifier = Modifier.fillMaxWidth().height(148.dp).padding(vertical = 4.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("0%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = "最低 ${Format.percent(min)} · 当前 ${Format.percent(current)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ServerAndKernelCard(data: OverviewData) {
    val server: ServerOverview = data.server
    val kernelEngine = data.kernel.engine
    val lastPulse = kernelEngine.obj("lastPulse")
    val taskBus = data.kernel.taskBus
    val selfHealing = data.kernel.selfHealing
    val sovereign = data.defense.sovereign
    SectionCard(
        title = "服务端与内核",
        subtitle = "进程、RCON 与自愈任务状态",
        actions = {
            SeverityBadge(
                text = if (server.processRunning) "进程运行" else "进程未运行",
                severityKey = if (server.processRunning) "success" else "critical",
            )
            SeverityBadge(
                text = if (server.rconConnected) "RCON 已连" else "RCON 断开",
                severityKey = if (server.rconConnected) "success" else "warning",
            )
        },
    ) {
        var showDetails by remember { mutableStateOf(false) }
        KeyValueRow("服务名", server.serviceName)
        KeyValueRow("工作目录", server.workingDir, mono = true)
        KeyValueRow("备份数量", data.backupsCount.toString())
        KeyValueRow("活跃告警", data.audit.activeAlerts.size.toString())
        KeyValueRow("SSH 会话", data.ssh.longOr("activeSessions").toString())
        TextButton(onClick = { showDetails = !showDetails }) {
            Text(if (showDetails) "收起运行细节" else "查看运行细节")
        }
        if (showDetails) {
            KeyValueRow(
                "内核脉冲",
                "heat=${lastPulse.intOr("heat")} · resonance=${lastPulse.intOr("resonance")} · pulses=${kernelEngine.intOr("pulseCount")}",
            )
            KeyValueRow(
                "决策循环",
                "${sovereign.strOr("engine", "ALUER_SOVEREIGN_LOOP")} · cycles=${sovereign.intOr("cycles")} · hardening=${sovereign.strOr("hardeningExposureLevel", "-")}",
            )
            KeyValueRow(
                "自愈任务",
                "queued=${taskBus.intOr("queuedTasks")} · executed=${taskBus.intOr("executedTasks")} · enabled=${taskBus.strOr("enabled", "-")}",
            )
            KeyValueRow(
                "自愈编排",
                "cycles=${selfHealing.intOr("cycles")} · dryRun=${selfHealing.strOr("dryRun", "-")}",
            )
        }
    }
}

@Composable
private fun HealthComponentsCard(
    healthState: DataState<HealthReport>,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
) {
    val health = healthState.data
    SectionCard(
        title = "健康组件",
        subtitle = health?.let { "引擎 ${it.version.ifBlank { "-" }} · 运行 ${Format.durationSeconds(it.uptimeSeconds)}" }
            ?: "尚未获取健康状态",
        modifier = modifier,
        actions = {
            if (health != null) {
                SeverityBadge(text = health.status, severityKey = Format.statusSeverity(health.status))
            }
        },
    ) {
        when {
            health == null && healthState.loading -> LoadingState(text = "正在检查引擎健康…")
            health == null && healthState.error != null -> ErrorState(
                message = healthState.error ?: "健康检查失败",
                onRetry = onRetry,
            )
            health == null -> EmptyState(title = "尚无健康数据")
            else -> {
                if (health.components.isEmpty()) {
                    Text(
                        text = "引擎未返回组件明细",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    health.components.forEach { component ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                        ) {
                            StatusDot(Format.statusSeverity(component.status))
                            Text(
                                text = healthComponentTitle(component.id),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.width(92.dp),
                                maxLines = 1,
                            )
                            SeverityBadge(
                                text = component.status,
                                severityKey = Format.statusSeverity(component.status),
                            )
                            Text(
                                text = Format.truncate(component.details, 48),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(AluerSpacing.sm))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(AluerSpacing.sm))
                Text(
                    text = "系统资源",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Text("内存 ${Format.percent(health.memoryUsagePercent)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(120.dp))
                    CanvasProgressBar(
                        progress = (health.memoryUsagePercent / 100.0).toFloat().coerceIn(0f, 1f),
                        color = LocalAluerSemanticColors.current.colorFor(Format.memorySeverity(health.memoryUsagePercent)),
                        modifier = Modifier.weight(1f),
                        height = 6.dp,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Text("系统 CPU ${Format.percent(health.systemCpuLoad)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(120.dp))
                    CanvasProgressBar(
                        progress = (health.systemCpuLoad / 100.0).toFloat().coerceIn(0f, 1f),
                        color = LocalAluerSemanticColors.current.colorFor(Format.cpuSeverity(health.systemCpuLoad)),
                        modifier = Modifier.weight(1f),
                        height = 6.dp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                KeyValueRow("Java", health.javaVersion.ifBlank { "-" }, mono = true)
                KeyValueRow("堆内存", "${health.heapUsedMB} / ${health.heapMaxMB} MB")
                KeyValueRow("处理器", "${health.availableProcessors} 核")
            }
        }
    }
}

@Composable
private fun AuditSummaryCard(
    data: OverviewData,
    modifier: Modifier = Modifier,
    onViewAll: () -> Unit,
) {
    val audit = data.audit
    SectionCard(
        title = "审计摘要",
        subtitle = "活跃告警 ${audit.activeAlerts.size} · 网络事件 ${audit.networkIncidents.size} · 护盾切换 ${audit.shieldTransitions.size}",
        modifier = modifier,
        actions = {
            TextButton(onClick = onViewAll) { Text("查看全部") }
        },
    ) {
        if (audit.events.isEmpty() && audit.activeAlerts.isEmpty()) {
            EmptyState(title = "暂无审计事件", description = "安全引擎记录的事件会显示在这里")
        } else {
            if (audit.activeAlerts.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SeverityBadge(text = "${audit.activeAlerts.size} 条活跃告警", severityKey = "critical")
                    Text(
                        text = Format.truncate(
                            audit.activeAlerts.take(2).joinToString("；") { "${it.type}/${it.player}" },
                            54,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            audit.events.take(5).forEach { event ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    SeverityBadge(
                        text = event.category.ifBlank { "AUDIT" },
                        severityKey = Format.auditCategorySeverity(event.category),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "${event.action.ifBlank { "-" }} · ${event.player.ifBlank { "system" }}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = Format.truncate(event.details, 74),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = Format.auditTimestamp(event.timestamp).takeLast(8),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionsCard(
    busyActions: Set<String>,
    onActionClick: (String) -> Unit,
) {
    SectionCard(
        title = "快捷操作",
        subtitle = "快捷操作会写入审计日志",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            quickActionDialogs.forEachIndexed { index, dialog ->
                val busy = "quick-${dialog.action}" in busyActions
                val label = when (dialog.action) {
                    "backup-now" -> "立即备份"
                    "shield-mirage" -> "启用偏转模式"
                    "shield-shelter" -> "进入封锁模式"
                    "whitelist-on" -> "开启白名单"
                    "quarantine-ip" -> "隔离 IP"
                    else -> dialog.confirmLabel
                }
                if (index == 0) {
                    Button(
                        onClick = { onActionClick(dialog.action) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (busy) "执行中…" else label) }
                } else {
                    OutlinedButton(
                        onClick = { onActionClick(dialog.action) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        colors = if (dialog.danger) {
                            ButtonDefaults.outlinedButtonColors(contentColor = LocalAluerSemanticColors.current.critical)
                        } else {
                            ButtonDefaults.outlinedButtonColors()
                        },
                    ) { Text(if (busy) "执行中…" else label) }
                }
            }
        }
    }
}
