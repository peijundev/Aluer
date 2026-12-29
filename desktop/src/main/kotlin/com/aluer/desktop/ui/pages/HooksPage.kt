package com.aluer.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.HookDefinitionInfo
import com.aluer.desktop.data.HookHistoryItem
import com.aluer.desktop.data.HookPolicyInfo
import com.aluer.desktop.data.HookPointInfo
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DataState
import com.aluer.desktop.state.HookTestOutcome
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ConfirmDialog
import com.aluer.desktop.ui.DataTable
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.Format
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.MonoTextArea
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.TableColumn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val severityOptions = listOf("info", "low", "medium", "high", "critical")

/**
 * Hooks 页：列表、新建/编辑/删除、测试触发与运行历史。
 *
 * WHY：Hook 定义把告警分析、健康报告与自治决策等场景绑定到 ACP Agent；
 * 管理界面需在不手改配置文件的前提下完成 CRUD、策略校验与单次测试验证。
 */
@Composable
fun HooksPage(appState: AppState) {
    val hooksState by appState.hooks.collectAsState()
    val historyState by appState.hookHistory.collectAsState()
    val testOutcome by appState.hookTestOutcome.collectAsState()
    val busyActions by appState.busyActions.collectAsState()

    var selectedHookId by remember { mutableStateOf<String?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var editorTarget by remember { mutableStateOf<HookDefinitionInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<HookDefinitionInfo?>(null) }

    val boot = hooksState.data
    val items = boot?.items.orEmpty()
    val selectedHook = items.firstOrNull { it.id == selectedHookId }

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
                    text = "Hook 定义 ${items.size} 个 · 启用 ${items.count { it.enabled }} 个 · 历史 ${historyState.data?.size ?: 0} 条",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "策略模式：SUGGEST_ONLY 只生成建议，AUTO_APPLY 达到置信度/严重级别门槛时允许自动执行",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshCurrent() }) { Text("刷新") }
            Button(
                onClick = {
                    editorTarget = null
                    editorOpen = true
                },
            ) { Text("新建 Hook") }
        }

        if (hooksState.error != null && boot != null) {
            InlineErrorBanner(
                message = "刷新 Hook 定义失败（显示上次数据）：${hooksState.error}",
                onRetry = { appState.refreshCurrent() },
            )
        }

        SectionCard(
            title = "Hook 定义",
            subtitle = "GET /api/hooks · 触发点 ${boot?.points?.size ?: 0} 个",
            actions = {
                if (boot != null) {
                    SeverityBadge(
                        text = "已启用 ${boot.status.let { it["enabledCount"]?.toString() ?: "-" }}",
                        severityKey = if (boot.status["enabled"]?.toString() == "true") "success" else "warning",
                    )
                }
            },
        ) {
            when {
                boot == null && hooksState.loading -> LoadingState(text = "正在加载 Hook 定义…")
                boot == null && hooksState.error != null -> ErrorState(
                    message = hooksState.error ?: "加载失败",
                    onRetry = { appState.refreshCurrent() },
                )
                items.isEmpty() -> EmptyState(
                    title = "尚未配置 Hook",
                    description = "点击右上角「新建 Hook」，将触发点绑定到 ACP Agent",
                )
                else -> {
                    val pointTitles = ((boot?.points ?: com.aluer.desktop.data.HookPoints.defaultPoints()) + com.aluer.desktop.data.HookPoints.defaultPoints())
                        .associate { it.id to it.title }
                    DataTable(
                        columns = listOf(
                            TableColumn("名称", 1.15f),
                            TableColumn("ID", 1.1f),
                            TableColumn("触发点", 1.25f),
                            TableColumn("启用", 0.55f),
                            TableColumn("Agent", 0.9f),
                            TableColumn("策略", 0.9f),
                            TableColumn("置信度", 0.65f),
                            TableColumn("更新", 0.9f),
                        ),
                        rows = items.map { hook ->
                            listOf(
                                hook.name,
                                hook.id,
                                pointTitles[hook.point]?.let { "$it (${hook.point})" } ?: hook.point,
                                if (hook.enabled) "是" else "否",
                                hook.agentId.ifBlank { "未绑定" },
                                hook.policy.mode,
                                Format.decimal(hook.policy.minConfidenceForAutoApply, 2),
                                Format.relativeTime(hook.updatedAt),
                            )
                        },
                        selectedIndex = items.indexOfFirst { it.id == selectedHookId }.takeIf { it >= 0 },
                        onRowClick = { selectedHookId = items[it].id },
                    )

                    Spacer(Modifier.height(AluerSpacing.md))
                    if (selectedHook == null) {
                        Text(
                            text = "选择一行 Hook 后可进行编辑、测试运行或删除。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("已选：${selectedHook.name}（${selectedHook.id}）", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "timeout=${selectedHook.policy.timeoutSeconds}s · cooldown=${selectedHook.policy.cooldownSeconds}s · maxConcurrent=${selectedHook.policy.maxConcurrentRuns} · minSeverity=${selectedHook.policy.minSeverityForAutoApply}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    editorTarget = selectedHook
                                    editorOpen = true
                                },
                            ) { Text("编辑") }
                            val testBusy = "hook-test-${selectedHook.id}" in busyActions
                            Button(
                                onClick = { appState.testHook(selectedHook.id) },
                                enabled = !testBusy,
                            ) { Text(if (testBusy) "测试中…" else "测试运行") }
                            OutlinedButton(
                                onClick = { deleteTarget = selectedHook },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text("删除") }
                        }
                    }
                }
            }
        }

        testOutcome?.let { outcome ->
            HookTestResultCard(outcome) { appState.clearHookTestOutcome() }
        }

        SectionCard(
            title = "运行历史",
            subtitle = "GET /api/hooks/history?limit=50（最新在前）",
        ) {
            val history = historyState.data.orEmpty()
            when {
                history.isEmpty() && historyState.loading -> LoadingState(text = "正在加载运行历史…")
                history.isEmpty() && historyState.error != null -> ErrorState(
                    message = historyState.error ?: "加载历史失败",
                    onRetry = { appState.refreshCurrent() },
                )
                history.isEmpty() -> EmptyState(title = "暂无 Hook 运行记录", description = "测试触发或系统调用 Hook 后会出现在这里")
                else -> HookHistoryTable(history)
            }
        }
    }

    if (editorOpen) {
        val points = boot?.points?.takeIf { it.isNotEmpty() } ?: com.aluer.desktop.data.HookPoints.defaultPoints()
        val modes = boot?.modes?.takeIf { it.isNotEmpty() } ?: listOf("SUGGEST_ONLY", "AUTO_APPLY")
        HookEditorDialog(
            initial = editorTarget,
            points = points,
            modes = modes,
            busy = editorTarget?.let { "hook-save-${it.id}" in busyActions } == true,
            onDismiss = { editorOpen = false },
            onSave = { existingId, body -> appState.saveHook(existingId, body) },
            onSaved = {
                editorOpen = false
                // 更新场景保持选中原 Hook；新建场景后端可能自动生成 ID，等待用户从刷新后的列表中选取。
                selectedHookId = editorTarget?.id
            },
        )
    }

    deleteTarget?.let { hook ->
        ConfirmDialog(
            title = "删除 Hook：${hook.name}？",
            message = "删除后该触发点将不再调用绑定的 ACP Agent，系统会回退到确定性规则路径。此操作不可撤销。",
            confirmLabel = "删除 Hook",
            danger = true,
            onConfirm = {
                deleteTarget = null
                if (selectedHookId == hook.id) selectedHookId = null
                appState.deleteHook(hook.id)
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

@Composable
private fun HookHistoryTable(history: List<HookHistoryItem>) {
    DataTable(
        columns = listOf(
            TableColumn("时间", 1.05f),
            TableColumn("Hook ID", 1.1f),
            TableColumn("触发点", 1.1f),
            TableColumn("Agent", 0.95f),
            TableColumn("结果", 0.65f),
            TableColumn("耗时", 0.65f),
            TableColumn("Stop / 错误", 1.5f),
        ),
        rows = history.map { item ->
            val detail = when {
                item.error.isNotBlank() -> item.error
                item.skippedReason.isNotBlank() -> item.skippedReason
                item.stopReason.isNotBlank() -> item.stopReason
                item.rawResponse.isNotBlank() -> Format.truncate(item.rawResponse, 70)
                else -> "-"
            }
            listOf(
                Format.timestamp(item.startedAt),
                item.hookId,
                item.point,
                item.agentId.ifBlank { "-" },
                if (item.success) "成功" else "失败",
                Format.durationMs(item.durationMs),
                detail,
            )
        },
    )
}

@Composable
private fun HookTestResultCard(outcome: HookTestOutcome, onClose: () -> Unit) {
    SectionCard(
        title = "测试结果：${outcome.hookId}",
        subtitle = if (outcome.runId.isNotBlank()) "runId=${outcome.runId}" else "POST /api/hooks/{id}/test",
        actions = {
            if (!outcome.loading) {
                SeverityBadge(
                    text = if (outcome.success) "通过" else "未通过",
                    severityKey = if (outcome.success) "success" else "warning",
                )
                TextButton(onClick = onClose) { Text("关闭") }
            }
        },
    ) {
        when {
            outcome.loading -> LoadingState(text = "正在触发 Hook 测试…")
            else -> {
                if (outcome.durationMs > 0) {
                    Text(
                        text = "耗时 ${outcome.durationMs} ms",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (outcome.error.isNotBlank()) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    InlineErrorBanner(message = "错误：${outcome.error}")
                }
                if (outcome.skippedReason.isNotBlank()) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = "跳过原因：${outcome.skippedReason}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(AluerSpacing.md),
                        )
                    }
                }
                if (outcome.rawResponse.isNotBlank()) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    Text("Raw Response", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        ) {
                            Text(
                                text = outcome.rawResponse,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.padding(AluerSpacing.md),
                            )
                        }
                    }
                }
                if (outcome.error.isBlank() && outcome.rawResponse.isBlank() && outcome.skippedReason.isBlank()) {
                    Text(
                        text = "Hook 已执行，但未返回文本与错误信息。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Hook 新建/编辑表单对话框。
 *
 * 所有数值字段先以文本收集再显式校验，错误就地显示并阻止保存，
 * 保存成功后由 onSaved 关闭弹窗；失败时保留用户输入。
 */
@Composable
private fun HookEditorDialog(
    initial: HookDefinitionInfo?,
    points: List<HookPointInfo>,
    modes: List<String>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (String?, JsonObject) -> Result<Unit>,
    onSaved: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val policy: HookPolicyInfo = initial?.policy ?: HookPolicyInfo()
    var id by remember(initial?.id) { mutableStateOf(initial?.id ?: "") }
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var pointId by remember(initial?.id) {
        mutableStateOf(initial?.point ?: points.firstOrNull()?.id.orEmpty())
    }
    var enabled by remember(initial?.id) { mutableStateOf(initial?.enabled ?: true) }
    var agentId by remember(initial?.id) { mutableStateOf(initial?.agentId ?: "") }
    var description by remember(initial?.id) { mutableStateOf(initial?.description ?: "") }
    var promptTemplate by remember(initial?.id) { mutableStateOf(initial?.promptTemplate ?: "") }
    var mode by remember(initial?.id) { mutableStateOf(policy.mode.ifBlank { modes.firstOrNull() ?: "SUGGEST_ONLY" }) }
    var confidenceText by remember(initial?.id) { mutableStateOf(Format.compactDouble(policy.minConfidenceForAutoApply)) }
    var minSeverity by remember(initial?.id) { mutableStateOf(policy.minSeverityForAutoApply) }
    var timeoutText by remember(initial?.id) { mutableStateOf(policy.timeoutSeconds.toString()) }
    var cooldownText by remember(initial?.id) { mutableStateOf(policy.cooldownSeconds.toString()) }
    var maxConcurrentText by remember(initial?.id) { mutableStateOf(policy.maxConcurrentRuns.toString()) }
    var formError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    var pointMenuOpen by remember { mutableStateOf(false) }
    var modeMenuOpen by remember { mutableStateOf(false) }
    var severityMenuOpen by remember { mutableStateOf(false) }

    val pointOptions = remember(points, pointId) {
        if (pointId.isNotBlank() && points.none { it.id == pointId }) {
            points + HookPointInfo(pointId, pointId)
        } else {
            points
        }
    }
    val modeOptions = remember(modes, mode) { (modes + mode).filter { it.isNotBlank() }.distinct() }

    AlertDialog(
        onDismissRequest = { if (!busy && !saving) onDismiss() },
        title = {
            Text(
                text = if (initial == null) "新建 Hook" else "编辑 Hook：${initial.id}",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .width(600.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    OutlinedTextField(
                        value = id,
                        onValueChange = { id = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(if (initial == null) "ID（可选，留空自动生成）" else "ID（不可修改）") },
                        enabled = initial == null && !busy && !saving,
                        singleLine = true,
                        placeholder = { Text("例如 alert-analysis-default") },
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("名称（必填）") },
                        enabled = !busy && !saving,
                        singleLine = true,
                        placeholder = { Text("例如 告警深度分析") },
                    )
                }

                Text("触发点", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Box {
                    OutlinedButton(
                        onClick = { pointMenuOpen = true },
                        enabled = !busy && !saving,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val title = pointOptions.firstOrNull { it.id == pointId }?.title ?: "-"
                        Text("$title（$pointId）", modifier = Modifier.weight(1f))
                        Text("选择")
                    }
                    DropdownMenu(expanded = pointMenuOpen, onDismissRequest = { pointMenuOpen = false }) {
                        pointOptions.forEach { point ->
                            DropdownMenuItem(
                                text = { Text("${point.title}（${point.id}）") },
                                onClick = {
                                    pointId = point.id
                                    pointMenuOpen = false
                                },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Text("启用", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        enabled = !busy && !saving,
                    )
                    Text(
                        text = "未启用或未绑定 ACP Agent 时，触发会自动跳过并回落确定性规则。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = agentId,
                    onValueChange = { agentId = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("绑定的 ACP Agent ID（留空表示未绑定）") },
                    singleLine = true,
                    enabled = !busy && !saving,
                    placeholder = { Text("例如 security-analyst") },
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("说明") },
                    singleLine = true,
                    enabled = !busy && !saving,
                )
                MonoTextArea(
                    value = promptTemplate,
                    onValueChange = { promptTemplate = it },
                    label = "Prompt 模板（留空使用触发点默认模板；支持 {{point}}、{{contextJson}} 等占位符）",
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 6,
                    readOnly = busy || saving,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Text("执行策略 policy", style = MaterialTheme.typography.titleSmall)

                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    Column(Modifier.weight(1f)) {
                        Text("模式", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box {
                            OutlinedButton(
                                onClick = { modeMenuOpen = true },
                                enabled = !busy && !saving,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(mode, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace) }
                            DropdownMenu(expanded = modeMenuOpen, onDismissRequest = { modeMenuOpen = false }) {
                                modeOptions.forEach { item ->
                                    DropdownMenuItem(
                                        text = { Text(item, fontFamily = FontFamily.Monospace) },
                                        onClick = { mode = item; modeMenuOpen = false },
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = confidenceText,
                        onValueChange = { confidenceText = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("自动执行最低置信度 (0–1)") },
                        singleLine = true,
                        enabled = !busy && !saving,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    Column(Modifier.weight(1f)) {
                        Text("自动执行最低严重级别", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box {
                            OutlinedButton(
                                onClick = { severityMenuOpen = true },
                                enabled = !busy && !saving,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(minSeverity, modifier = Modifier.weight(1f)) }
                            DropdownMenu(expanded = severityMenuOpen, onDismissRequest = { severityMenuOpen = false }) {
                                severityOptions.forEach { item ->
                                    DropdownMenuItem(
                                        text = { Text(item) },
                                        onClick = { minSeverity = item; severityMenuOpen = false },
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = timeoutText,
                        onValueChange = { timeoutText = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("超时 (5–600 秒)") },
                        singleLine = true,
                        enabled = !busy && !saving,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    OutlinedTextField(
                        value = cooldownText,
                        onValueChange = { cooldownText = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("冷却 (0–3600 秒)") },
                        singleLine = true,
                        enabled = !busy && !saving,
                    )
                    OutlinedTextField(
                        value = maxConcurrentText,
                        onValueChange = { maxConcurrentText = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("最大并发 (1–16)") },
                        singleLine = true,
                        enabled = !busy && !saving,
                    )
                }

                if (formError != null) {
                    InlineErrorBanner(message = formError ?: "")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && !saving,
                onClick = {
                    val trimmedName = name.trim()
                    val trimmedId = id.trim()
                    val confidence = confidenceText.trim().toDoubleOrNull()
                    val timeout = timeoutText.trim().toLongOrNull()
                    val cooldown = cooldownText.trim().toLongOrNull()
                    val maxConcurrent = maxConcurrentText.trim().toIntOrNull()
                    val error = when {
                        initial == null && trimmedId.isNotBlank() && !Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$").matches(trimmedId) ->
                            "ID 必须为 1–64 位字母、数字、下划线或连字符"
                        trimmedName.isBlank() -> "名称不能为空"
                        pointId.isBlank() -> "请选择触发点"
                        confidence == null || confidence !in 0.0..1.0 -> "最低置信度必须在 0–1 之间"
                        minSeverity !in severityOptions -> "最低严重级别不合法"
                        timeout == null || timeout !in 5..600 -> "超时必须为 5–600 秒"
                        cooldown == null || cooldown !in 0..3600 -> "冷却必须为 0–3600 秒"
                        maxConcurrent == null || maxConcurrent !in 1..16 -> "最大并发必须为 1–16"
                        agentId.isNotBlank() && !Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$").matches(agentId.trim()) ->
                            "Agent ID 格式不合法"
                        else -> null
                    }
                    if (error != null) {
                        formError = error
                    } else {
                        formError = null
                        saving = true
                        val existing = initial?.id
                        val body = buildJsonObject {
                            put("id", existing ?: trimmedId)
                            put("name", trimmedName)
                            put("point", pointId)
                            put("enabled", enabled)
                            put("agentId", agentId.trim())
                            put("promptTemplate", promptTemplate)
                            put("description", description.trim())
                            put("policy", buildJsonObject {
                                put("mode", mode)
                                put("minConfidenceForAutoApply", confidence ?: 0.88)
                                put("minSeverityForAutoApply", minSeverity)
                                put("timeoutSeconds", timeout ?: 45L)
                                put("cooldownSeconds", cooldown ?: 30L)
                                put("maxConcurrentRuns", maxConcurrent ?: 2)
                            })
                        }
                        scope.launch {
                            val result = onSave(existing, body)
                            saving = false
                            if (result.isSuccess) {
                                onSaved(existing)
                            } else {
                                formError = result.exceptionOrNull()?.message ?: "保存失败"
                            }
                        }
                    }
                },
            ) { Text(if (saving) "保存中…" else "保存 Hook") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy && !saving) { Text("取消") }
        },
    )
}
