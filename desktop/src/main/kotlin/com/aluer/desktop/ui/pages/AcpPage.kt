package com.aluer.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.AcpAgentInfo
import com.aluer.desktop.data.AcpIntegrationInfo
import com.aluer.desktop.data.ProfileInfo
import com.aluer.desktop.data.PromptResult
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DataState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.DataTable
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.Format
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.MonoTextArea
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.TableColumn

/**
 * ACP 工作台：Environment Profile 列表与详情、ACP Agent 启停、Prompt 执行与结果展示。
 *
 * WHY：M3 阶段 ACP Agent 由 Profile 配置驱动，运维人员需要先确认 Profile 的引擎地址、
 * 权限模式与 Agent 绑定，再启动/停止进程并通过 Prompt 工作台验证会话可用性。
 */
@Composable
fun AcpPage(appState: AppState) {
    val profilesState by appState.profiles.collectAsState()
    val selectedProfileId by appState.selectedProfileId.collectAsState()
    val profileDetailState by appState.profileDetail.collectAsState()
    val agentsState by appState.acpAgents.collectAsState()
    val promptState by appState.promptResult.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val integrationsState by appState.acpIntegrations.collectAsState()

    var selectedAgentId by remember { mutableStateOf<String?>(null) }
    var startProfileId by remember { mutableStateOf("") }
    var startAgentId by remember { mutableStateOf("") }
    var startError by remember { mutableStateOf<String?>(null) }
    var promptAgentId by remember { mutableStateOf("") }
    var promptText by remember { mutableStateOf("") }
    var promptTimeout by remember { mutableStateOf("45") }
    var promptFormError by remember { mutableStateOf<String?>(null) }

    val detail = profileDetailState.data
    LaunchedEffect(Unit) { appState.refreshAcpIntegrations() }
    LaunchedEffect(selectedProfileId, detail?.id) {
        selectedProfileId?.let { startProfileId = it }
        if (detail != null && detail.id == selectedProfileId && detail.acpAgentIds.isNotEmpty()) {
            startAgentId = detail.acpAgentIds.first()
            if (promptAgentId.isBlank()) promptAgentId = detail.acpAgentIds.first()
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
                    text = "Profile ${profilesState.data?.size ?: 0} 个 · 已配置 ACP Agent ${agentsState.data?.size ?: 0} 个 · 运行中 ${agentsState.data?.count { it.running } ?: 0} 个",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Profile 接口返回脱敏数据；启停与 Prompt 通过 /api/acp 调用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshCurrent() }) { Text("刷新 ACP 数据") }
        }

        SystemAgentQuickConnectCard(
            appState = appState,
            integrationsState = integrationsState,
            busyActions = busyActions,
        )

        val profiles = profilesState.data.orEmpty()
        if (profilesState.error != null && profiles.isNotEmpty()) {
            InlineErrorBanner(
                message = "刷新 Profile 失败（显示上次数据）：${profilesState.error}",
                onRetry = { appState.refreshCurrent() },
            )
        }
        SectionCard(
            title = "Environment Profiles",
            subtitle = "GET /api/acp/profiles（密钥字段已由引擎脱敏）",
            actions = { Text("${profiles.size} 条", style = MaterialTheme.typography.labelMedium) },
        ) {
            when {
                profiles.isEmpty() && profilesState.loading -> LoadingState(text = "正在加载 Profile…")
                profiles.isEmpty() && profilesState.error != null -> ErrorState(
                    message = profilesState.error ?: "加载失败",
                    onRetry = { appState.refreshCurrent() },
                )
                profiles.isEmpty() -> EmptyState(
                    title = "暂无 Environment Profile",
                    description = "可在「环境」页通过 JSON 模板创建第一个 Profile",
                )
                else -> DataTable(
                    columns = listOf(
                        TableColumn("ID", 1.25f),
                        TableColumn("名称", 1.1f),
                        TableColumn("版本", 0.6f),
                        TableColumn("认证", 0.8f),
                        TableColumn("引擎地址", 1.5f),
                        TableColumn("ACP Agents", 1.2f),
                    ),
                    rows = profiles.map { p ->
                        listOf(
                            p.id,
                            p.name,
                            p.version,
                            p.authMode.ifBlank { "NONE" },
                            p.baseUrl.ifBlank { "-" },
                            p.acpAgentIds.joinToString(", ").ifBlank { "-" },
                        )
                    },
                    selectedIndex = profiles.indexOfFirst { it.id == selectedProfileId }.takeIf { it >= 0 },
                    onRowClick = { appState.selectProfile(profiles[it].id) },
                    emptyText = "暂无 Profile",
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            ) {
                ProfileDetailCard(profileDetailState)
                AcpAgentsSection(
                    appState = appState,
                    agentsState = agentsState,
                    busyActions = busyActions,
                    selectedAgentId = selectedAgentId,
                    onSelectAgent = { agent ->
                        selectedAgentId = agent.agentId
                        startProfileId = agent.profileId
                        startAgentId = agent.agentId
                        promptAgentId = agent.agentId
                    },
                    startProfileId = startProfileId,
                    startAgentId = startAgentId,
                    startError = startError,
                    onStartProfileChange = { startProfileId = it; startError = null },
                    onStartAgentChange = { startAgentId = it; startError = null },
                    onStart = {
                        if (startProfileId.isBlank() || startAgentId.isBlank()) {
                            startError = "请填写 Profile ID 与 Agent ID"
                        } else {
                            startError = null
                            appState.startAcpAgent(startProfileId.trim(), startAgentId.trim())
                        }
                    },
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            ) {
                PromptWorkbench(
                    promptState = promptState,
                    busy = "acp-prompt" in busyActions,
                    agentId = promptAgentId,
                    prompt = promptText,
                    timeoutText = promptTimeout,
                    formError = promptFormError,
                    onAgentIdChange = { promptAgentId = it },
                    onPromptChange = { promptText = it },
                    onTimeoutChange = { promptTimeout = it },
                    onSend = {
                        val timeout = promptTimeout.trim().toLongOrNull()
                        when {
                            promptAgentId.isBlank() -> promptFormError = "请填写或选择 ACP Agent ID"
                            promptText.isBlank() -> promptFormError = "请输入 Prompt"
                            timeout == null || timeout !in 5..600 -> promptFormError = "超时时间必须为 5–600 秒的整数"
                            else -> {
                                promptFormError = null
                                appState.runAcpPrompt(promptAgentId.trim(), promptText, timeout)
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun SystemAgentQuickConnectCard(
    appState: AppState,
    integrationsState: DataState<List<AcpIntegrationInfo>>,
    busyActions: Set<String>,
) {
    var permissionMode by remember { mutableStateOf("READ_ONLY") }
    val permissionLabels = mapOf(
        "READ_ONLY" to "只读",
        "WORKSPACE_WRITE" to "可写工作区",
        "FULL_ACCESS" to "完全访问",
    )
    SectionCard(
        title = "一键连接系统 Agent",
        subtitle = "自动检测本机 Claude Code / Codex；缺失 ACP 适配器时使用 npx 自动启动（缓存于 Aluer 数据目录）",
        actions = {
            TextButton(onClick = { appState.detectAcpIntegrations() }) { Text("重新检测") }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            Text("连接权限：", style = MaterialTheme.typography.bodySmall)
            listOf("READ_ONLY", "WORKSPACE_WRITE", "FULL_ACCESS").forEach { mode ->
                if (permissionMode == mode) {
                    Button(onClick = { permissionMode = mode }) { Text(permissionLabels[mode] ?: mode) }
                } else {
                    OutlinedButton(onClick = { permissionMode = mode }) { Text(permissionLabels[mode] ?: mode) }
                }
            }
        }
        Spacer(Modifier.height(AluerSpacing.md))
        val items = integrationsState.data.orEmpty()
        when {
            items.isEmpty() && integrationsState.loading -> LoadingState(text = "正在检测本机 Claude Code / Codex…")
            items.isEmpty() && integrationsState.error != null -> InlineErrorBanner(
                message = "检测系统 Agent 失败：${integrationsState.error}",
                onRetry = { appState.detectAcpIntegrations() },
            )
            items.isEmpty() -> EmptyState(title = "未检测到系统 Agent", description = "点击“重新检测”重试")
            else -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                verticalAlignment = Alignment.Top,
            ) {
                items.forEach { item ->
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(AluerSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(item.displayName.ifBlank { item.kind }, style = MaterialTheme.typography.titleSmall)
                                SeverityBadge(
                                    text = when (item.launchMode) {
                                        "DIRECT" -> "直接适配器"
                                        "NPX" -> "npx 自动启动"
                                        else -> "不可用"
                                    },
                                    severityKey = if (item.ready) "success" else "critical",
                                )
                            }
                            Text(
                                text = buildString {
                                    append("CLI: ")
                                    append(if (item.cliInstalled) "${item.cliName} ${item.cliVersion.orEmpty()}".trim() else "未检测到 ${item.cliName}")
                                    appendLine()
                                    append("适配器: ")
                                    append(if (item.adapterInstalled) item.adapterPath.orEmpty().substringAfterLast('/') else "未检测到 ${item.packageName}")
                                    if (!item.adapterInstalled && item.npxInstalled) append("（npx 可用）")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = item.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (item.ready) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            )
                            val busy = "acp-quick-${item.kind}" in busyActions
                            Button(
                                onClick = { appState.quickConnectAcp(item.kind, permissionMode) },
                                enabled = item.ready && !busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        busy -> "正在连接并启动…"
                                        item.ready -> "一键连接 ${item.displayName}"
                                        else -> "不可用"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileDetailCard(detailState: DataState<ProfileInfo>) {
    val detail = detailState.data
    SectionCard(
        title = "Profile 详情",
        subtitle = if (detail != null) "ID：${detail.id}" else "选择上方 Profile 查看详情",
    ) {
        when {
            detail == null && detailState.loading -> LoadingState(text = "正在加载 Profile 详情…")
            detail == null && detailState.error != null -> ErrorState(
                message = detailState.error ?: "加载失败",
                onRetry = null,
            )
            detail == null -> EmptyState(title = "未选择 Profile", description = "点击列表中的任意 Profile 行")
            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Text(detail.name.ifBlank { detail.id }, style = MaterialTheme.typography.titleSmall)
                    SeverityBadge(text = "v${detail.version}", severityKey = "info")
                }
                Spacer(Modifier.height(4.dp))
                if (detail.description.isNotBlank()) {
                    Text(
                        text = detail.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(AluerSpacing.sm))
                KeyValueRow("引擎地址", detail.baseUrl.ifBlank { "-" }, mono = true)
                KeyValueRow("认证方式", detail.authMode.ifBlank { "NONE" })
                KeyValueRow("工作区 cwd", detail.cwd.ifBlank { "-" }, mono = true)
                KeyValueRow("ACP Agents", detail.acpAgentIds.joinToString(", ").ifBlank { "未配置" })
                if (detailState.error != null) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    InlineErrorBanner(message = "刷新详情失败：${detailState.error}")
                }
            }
        }
    }
}

@Composable
private fun AcpAgentsSection(
    appState: AppState,
    agentsState: DataState<List<AcpAgentInfo>>,
    busyActions: Set<String>,
    selectedAgentId: String?,
    onSelectAgent: (AcpAgentInfo) -> Unit,
    startProfileId: String,
    startAgentId: String,
    startError: String?,
    onStartProfileChange: (String) -> Unit,
    onStartAgentChange: (String) -> Unit,
    onStart: () -> Unit,
) {
    val agents = agentsState.data.orEmpty()
    val selectedAgent = agents.firstOrNull { it.agentId == selectedAgentId }
    SectionCard(
        title = "ACP Agents",
        subtitle = "GET /api/acp/agents · 运行中 ${agents.count { it.running }} / ${agents.size}",
    ) {
        if (agentsState.error != null) {
            InlineErrorBanner(message = "刷新 ACP Agent 失败：${agentsState.error}")
            Spacer(Modifier.height(AluerSpacing.sm))
        }
        when {
            agents.isEmpty() && agentsState.loading -> LoadingState(text = "正在加载 ACP Agent…")
            agents.isEmpty() && agentsState.error != null -> ErrorState(
                message = agentsState.error ?: "加载失败",
                onRetry = { appState.refreshCurrent() },
            )
            agents.isEmpty() -> EmptyState(
                title = "暂无配置的 ACP Agent",
                description = "在 Environment Profile 的 acpAgents 中声明 Agent 后，可在此启动",
            )
            else -> DataTable(
                columns = listOf(
                    TableColumn("Agent ID", 1.1f),
                    TableColumn("名称", 1f),
                    TableColumn("Profile", 1.1f),
                    TableColumn("预设 / 权限", 1.2f),
                    TableColumn("状态", 0.7f),
                    TableColumn("最后错误", 1.1f),
                ),
                rows = agents.map { a ->
                    listOf(
                        a.agentId,
                        a.name,
                        a.profileId,
                        "${a.adapterPreset.ifBlank { "-" }} / ${a.permissionMode.ifBlank { "-" }}",
                        if (a.running) "RUNNING" else "STOPPED",
                        a.lastError?.takeIf { it.isNotBlank() } ?: "-",
                    )
                },
                selectedIndex = agents.indexOfFirst { it.agentId == selectedAgentId }.takeIf { it >= 0 },
                onRowClick = { onSelectAgent(agents[it]) },
                emptyText = "暂无 ACP Agent",
            )
        }

        if (selectedAgent != null) {
            Spacer(Modifier.height(AluerSpacing.md))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(AluerSpacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedAgent.name.ifBlank { selectedAgent.agentId }, style = MaterialTheme.typography.titleSmall)
                        SeverityBadge(
                            text = if (selectedAgent.running) "RUNNING" else "STOPPED",
                            severityKey = if (selectedAgent.running) "success" else "unknown",
                        )
                    }
                    Text(
                        text = "session=${selectedAgent.sessionId ?: "-"} · started=${Format.timestamp(selectedAgent.startedAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                    if (!selectedAgent.lastError.isNullOrBlank()) {
                        Text(
                            text = "lastError：${selectedAgent.lastError}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
                if (selectedAgent.running) {
                    val busy = "acp-stop-${selectedAgent.agentId}" in busyActions
                    OutlinedButton(
                        onClick = { appState.stopAcpAgent(selectedAgent.agentId) },
                        enabled = !busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(if (busy) "停止中…" else "停止 Agent") }
                } else {
                    val busy = "acp-start-${selectedAgent.agentId}" in busyActions
                    Button(
                        onClick = { appState.startAcpAgent(selectedAgent.profileId, selectedAgent.agentId) },
                        enabled = !busy,
                    ) { Text(if (busy) "启动中…" else "启动 Agent") }
                }
            }
        }

        Spacer(Modifier.height(AluerSpacing.lg))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Spacer(Modifier.height(AluerSpacing.md))
        Text("启动指定 Profile 下的 Agent", style = MaterialTheme.typography.titleSmall)
        Text(
            text = "POST /api/acp/profiles/{profileId}/agents/{agentId}/start",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(AluerSpacing.sm))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = startProfileId,
                onValueChange = onStartProfileChange,
                modifier = Modifier.weight(1f),
                label = { Text("Profile ID") },
                singleLine = true,
                isError = startError != null && startProfileId.isBlank(),
            )
            OutlinedTextField(
                value = startAgentId,
                onValueChange = onStartAgentChange,
                modifier = Modifier.weight(1f),
                label = { Text("Agent ID") },
                singleLine = true,
                isError = startError != null && startAgentId.isBlank(),
            )
            val busy = "acp-start-${startAgentId.trim()}" in busyActions
            Button(onClick = onStart, enabled = !busy) {
                Text(if (busy) "启动中…" else "启动")
            }
        }
        if (startError != null) {
            Text(
                text = startError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun PromptWorkbench(
    promptState: DataState<PromptResult>,
    busy: Boolean,
    agentId: String,
    prompt: String,
    timeoutText: String,
    formError: String?,
    onAgentIdChange: (String) -> Unit,
    onPromptChange: (String) -> Unit,
    onTimeoutChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    SectionCard(
        title = "Prompt 工作台",
        subtitle = "POST /api/acp/agents/{agentId}/prompt · 同步等待本轮完成",
    ) {
        OutlinedTextField(
            value = agentId,
            onValueChange = onAgentIdChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("ACP Agent ID") },
            placeholder = { Text("从左侧 Agent 列表选择，或手动输入") },
            singleLine = true,
            enabled = !busy,
        )
        Spacer(Modifier.height(AluerSpacing.sm))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = timeoutText,
                onValueChange = onTimeoutChange,
                modifier = Modifier.width(140.dp),
                label = { Text("超时(秒)") },
                singleLine = true,
                enabled = !busy,
                isError = formError != null && formError.contains("超时"),
            )
            Text(
                text = "超时范围 5–600 秒；若 Agent 尚未启动，引擎会尝试按配置自动启动。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(AluerSpacing.sm))
        MonoTextArea(
            value = prompt,
            onValueChange = onPromptChange,
            label = "Prompt",
            modifier = Modifier.fillMaxWidth(),
            minLines = 5,
            readOnly = busy,
            placeholder = "例如：请分析当前服务器安全态势并给出可执行建议",
        )
        if (formError != null) {
            Text(
                text = formError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(AluerSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
            Button(onClick = onSend, enabled = !busy) {
                Text(if (busy) "等待 Agent 响应…" else "发送 Prompt")
            }
            TextButton(onClick = { onPromptChange("") }, enabled = !busy) { Text("清空输入") }
        }

        Spacer(Modifier.height(AluerSpacing.lg))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Spacer(Modifier.height(AluerSpacing.md))
        Text("执行结果", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(AluerSpacing.sm))
        val result = promptState.data
        when {
            promptState.loading -> LoadingState(text = "Agent 正在处理 Prompt…")
            promptState.error != null -> ErrorState(
                message = promptState.error ?: "Prompt 执行失败",
                onRetry = null,
            )
            result == null -> EmptyState(
                title = "尚无执行结果",
                description = "发送 Prompt 后，这里会显示回复文本、stopReason 与会话统计",
            )
            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    SeverityBadge(text = result.stopReason.ifBlank { result.status.ifBlank { "OK" } }, severityKey = "success")
                    Text(
                        text = "agent=${result.agentId} · session=${result.sessionId.ifBlank { "-" }} · events=${result.eventCount} · tools=${result.toolCallCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(AluerSpacing.sm))
                SelectionContainer {
                    SurfaceBox(result.text.ifBlank { "（Agent 返回空文本）" })
                }
            }
        }
    }
}

/** 只读文本展示框：可选中复制，等宽字体保留 Agent 原始格式。 */
@Composable
private fun SurfaceBox(text: String) {
    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.padding(AluerSpacing.md),
        )
    }
}
