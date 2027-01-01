package com.aluer.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.aluer.desktop.data.AgentDetail
import com.aluer.desktop.data.AgentEvent
import com.aluer.desktop.data.AgentInfo
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ConfirmDialog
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Agent 命令白名单，与后端 AgentController.allowedCommands 保持一致。 */
private val allowedCommands = listOf(
    "BAN_IP",
    "BAN_PLAYER",
    "KICK",
    "CLEAR_LAG",
    "SET_SPAWN_RATE",
    "ENABLE_WHITELIST",
    "DISABLE_WHITELIST",
    "BROADCAST",
    "SAVE_ALL",
    "EXECUTE",
)

private fun commandDescription(command: String): String = when (command) {
    "BAN_IP" -> "封禁目标 IP，通常需要 target=IP"
    "BAN_PLAYER" -> "封禁目标玩家，通常需要 target=玩家名"
    "KICK" -> "踢出在线玩家，通常需要 target=玩家名"
    "CLEAR_LAG" -> "请求插件清理掉落物/实体以缓解卡顿"
    "SET_SPAWN_RATE" -> "调整刷怪速率，参数示例 {\"rate\": 0.5}"
    "ENABLE_WHITELIST" -> "开启服务器白名单"
    "DISABLE_WHITELIST" -> "关闭服务器白名单"
    "BROADCAST" -> "全服广播，target 或 parameters.message 为内容"
    "SAVE_ALL" -> "触发世界保存"
    "EXECUTE" -> "执行白名单内受控指令，参数示例 {\"command\": \"list\"}"
    else -> "按白名单下发命令"
}

private fun eventSeverity(type: String): String = when (type.uppercase()) {
    "ERROR", "COMMAND_REJECTED" -> "critical"
    "DISCONNECTED" -> "warning"
    "HANDSHAKE", "ACP_STARTED", "COMMAND_RESULT" -> "success"
    "COMMAND", "HEARTBEAT" -> "info"
    else -> "info"
}

private data class PendingCommand(
    val agentId: String,
    val command: String,
    val target: String,
    val reason: String,
    val parameters: JsonObject,
)

/** Agents 页：列表、详情、事件轨迹与白名单命令下发。 */
@Composable
fun AgentsPage(appState: AppState) {
    val agentsState by appState.agents.collectAsState()
    val selectedId by appState.selectedAgentId.collectAsState()
    val detailState by appState.agentDetail.collectAsState()
    val busyActions by appState.busyActions.collectAsState()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
    ) {
        val items = agentsState.data.orEmpty()
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "已注册 ${items.size} 个 Agent · 在线 ${items.count { it.status == "ONLINE" }}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "详情与事件来自引擎 Agent 注册表",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { appState.refreshCurrent() }) { Text("刷新列表") }
        }

        if (agentsState.error != null && items.isNotEmpty()) {
            InlineErrorBanner(
                message = "刷新 Agent 列表失败，当前显示上次数据。",
                details = agentsState.error,
                onRetry = { appState.refreshCurrent() },
            )
        }

        when {
            items.isEmpty() && agentsState.loading -> LoadingState(text = "正在加载 Agent 列表…")
            items.isEmpty() && agentsState.error != null -> ErrorState(
                message = agentsState.error ?: "加载失败",
                onRetry = { appState.refreshCurrent() },
            )
            else -> {
                AgentListTable(
                    items = items,
                    selectedId = selectedId,
                    onSelect = { appState.selectAgent(it) },
                )
                AgentDetailArea(
                    appState = appState,
                    selectedId = selectedId,
                    detailState = detailState,
                    busyActions = busyActions,
                )
            }
        }
    }
}

@Composable
private fun AgentListTable(
    items: List<AgentInfo>,
    selectedId: String?,
    onSelect: (String) -> Unit,
) {
    val columns = listOf(
        TableColumn("Agent ID", 1.5f),
        TableColumn("类型", 0.8f),
        TableColumn("状态", 0.8f),
        TableColumn("显示名", 1.1f),
        TableColumn("版本", 0.8f),
        TableColumn("TPS / 玩家", 0.95f),
        TableColumn("最后心跳", 1.05f),
        TableColumn("事件", 0.55f),
    )
    val now = System.currentTimeMillis()
    val rows = items.map { agent ->
        listOf(
            agent.id,
            agent.type.ifBlank { "-" },
            agent.status,
            agent.displayName,
            agent.version.ifBlank { "-" },
            "${agent.tps?.let { Format.decimal(it, 1) } ?: "-"} / ${agent.onlinePlayers?.toString() ?: "-"}",
            agent.lastHeartbeatAt?.let { Format.relativeTime(it, now) } ?: "-",
            agent.eventCount.toString(),
        )
    }
    DataTable(
        columns = columns,
        rows = rows,
        selectedIndex = items.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 },
        onRowClick = { index -> onSelect(items[index].id) },
        emptyText = "尚未有任何 Agent 注册；启动 Minecraft 插件 Agent 或 ACP Agent 后会出现在这里",
    )
}

@Composable
private fun AgentDetailArea(
    appState: AppState,
    selectedId: String?,
    detailState: com.aluer.desktop.state.DataState<AgentDetail>,
    busyActions: Set<String>,
) {
    val detail = detailState.data
    if (selectedId == null) {
        EmptyState(title = "请选择一个 Agent", description = "从上方列表点击任意 Agent 查看详情、事件与命令下发")
        return
    }
    if (detail == null) {
        when {
            detailState.loading -> LoadingState(text = "正在加载 Agent $selectedId 详情…")
            detailState.error != null -> ErrorState(
                message = detailState.error ?: "加载失败",
                onRetry = { appState.refreshAgentDetail() },
            )
            else -> EmptyState(title = "暂无详情")
        }
        return
    }
    if (detailState.error != null) {
        InlineErrorBanner(
            message = "刷新详情失败，请重试。",
            details = detailState.error,
            onRetry = { appState.refreshAgentDetail() },
        )
        Spacer(Modifier.height(AluerSpacing.sm))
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
            AgentInfoCard(detail, onRefresh = { appState.refreshAgentDetail() })
            AgentEventsCard(detail.events, onRefresh = { appState.refreshAgentEvents() })
        }
        Column(modifier = Modifier.weight(1f)) {
            AgentCommandCard(
                detail = detail,
                busyActions = busyActions,
                onSubmit = { command, target, reason, parameters ->
                    appState.sendAgentCommand(
                        agentId = detail.agent.id,
                        command = command,
                        target = target,
                        reason = reason,
                        parameters = parameters,
                    )
                },
            )
        }
    }
}

@Composable
private fun AgentInfoCard(detail: AgentDetail, onRefresh: () -> Unit) {
    val agent = detail.agent
    SectionCard(
        title = agent.displayName.ifBlank { agent.id },
        subtitle = "Agent ID：${agent.id}",
        actions = {
            SeverityBadge(text = agent.status, severityKey = Format.agentStatusSeverity(agent.status))
            SeverityBadge(
                text = if (detail.connected) "连接在线" else "未连接",
                severityKey = if (detail.connected) "success" else "critical",
            )
            TextButton(onClick = onRefresh) { Text("刷新") }
        },
    ) {
        KeyValueRow("类型", agent.type)
        KeyValueRow("版本", agent.version.ifBlank { "-" })
        KeyValueRow("Minecraft", listOf(agent.minecraftVersion, agent.serverBrand).filter { it.isNotBlank() }.joinToString(" / "))
        KeyValueRow("远程地址", agent.remoteAddress.ifBlank { "-" }, mono = true)
        KeyValueRow("能力", agent.capabilities.joinToString(", ").ifBlank { "-" })
        KeyValueRow("连接时间", Format.timestamp(agent.connectedAt))
        KeyValueRow("最后心跳", "${Format.timestamp(agent.lastHeartbeatAt)}（${Format.relativeTime(agent.lastHeartbeatAt)}）")
        KeyValueRow("断开时间", Format.timestamp(agent.disconnectedAt))
        KeyValueRow("TPS / 玩家", "${agent.tps?.let { Format.decimal(it, 2) } ?: "-"} / ${agent.onlinePlayers?.toString() ?: "-"}")
        KeyValueRow("运行时长", agent.uptimeSeconds?.let { Format.durationSeconds(it) } ?: "-")
        KeyValueRow("指标来源", agent.metricsSource ?: "-")
        KeyValueRow("事件数量", agent.eventCount.toString())
        if (!agent.lastError.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            InlineErrorBanner(message = "最近错误：${agent.lastError}")
        }
    }
}

@Composable
private fun AgentEventsCard(events: List<AgentEvent>, onRefresh: () -> Unit) {
    SectionCard(
        title = "事件轨迹",
        subtitle = "最近 ${events.size} 条（最新在前，来自 AgentRegistry 环形缓冲）",
        actions = {
            TextButton(onClick = onRefresh) { Text("刷新事件") }
        },
    ) {
        if (events.isEmpty()) {
            EmptyState(title = "暂无事件", description = "Agent 握手、命令结果与异常会记录在这里")
        } else {
            events.forEachIndexed { index, event ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    SeverityBadge(text = event.type.ifBlank { "EVENT" }, severityKey = eventSeverity(event.type))
                    Column(Modifier.weight(1f)) {
                        Text(text = event.summary.ifBlank { "-" }, style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = Format.timestamp(event.timestamp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (index != events.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
            }
        }
    }
}

@Composable
private fun AgentCommandCard(
    detail: AgentDetail,
    busyActions: Set<String>,
    onSubmit: (String, String, String, JsonObject) -> Unit,
) {
    val agent = detail.agent
    var command by remember(agent.id) { mutableStateOf(allowedCommands.first()) }
    var commandMenuOpen by remember { mutableStateOf(false) }
    var target by remember(agent.id) { mutableStateOf("") }
    var reason by remember(agent.id) { mutableStateOf("") }
    var parametersText by remember(agent.id) { mutableStateOf("{}") }
    var formError by remember(agent.id) { mutableStateOf<String?>(null) }
    var pending by remember(agent.id) { mutableStateOf<PendingCommand?>(null) }
    val busy = "agent-command-${agent.id}" in busyActions
    val canSubmit = detail.connected && !busy

    SectionCard(
        title = "命令下发",
        subtitle = "仅允许白名单命令；命令与结果写入 Agent 事件与安全审计",
    ) {
        if (!detail.connected) {
            InlineErrorBanner(message = "Agent 当前未连接，后端会以 409 拒绝命令下发。")
            Spacer(Modifier.height(AluerSpacing.sm))
        }
        Text(
            text = "命令（白名单）",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Box {
            OutlinedButton(
                onClick = { commandMenuOpen = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("$command", modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                Text("选择")
            }
            DropdownMenu(expanded = commandMenuOpen, onDismissRequest = { commandMenuOpen = false }) {
                allowedCommands.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item, fontFamily = FontFamily.Monospace) },
                        onClick = {
                            command = item
                            commandMenuOpen = false
                        },
                    )
                }
            }
        }
        Text(
            text = commandDescription(command),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(AluerSpacing.sm))
        OutlinedTextField(
            value = target,
            onValueChange = { target = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("目标 target") },
            placeholder = { Text("玩家名 / IP / 广播内容，按命令需要填写") },
            singleLine = true,
            enabled = !busy,
        )
        Spacer(Modifier.height(AluerSpacing.sm))
        OutlinedTextField(
            value = reason,
            onValueChange = { reason = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("原因（必填，写入审计）") },
            placeholder = { Text("例如：manual mitigation from desktop") },
            singleLine = true,
            isError = formError?.contains("原因") == true,
            enabled = !busy,
        )
        Spacer(Modifier.height(AluerSpacing.sm))
        MonoTextArea(
            value = parametersText,
            onValueChange = { parametersText = it },
            label = "参数 parameters（JSON 对象）",
            modifier = Modifier.fillMaxWidth(),
            minLines = 4,
            readOnly = busy,
            placeholder = "{}",
        )
        if (formError != null) {
            Text(
                text = formError ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(AluerSpacing.md))
        Button(
            onClick = {
                val trimmedReason = reason.trim()
                if (trimmedReason.isBlank()) {
                    formError = "请填写原因"
                    return@Button
                }
                val parsedParameters = if (parametersText.isBlank()) {
                    JsonObject(emptyMap())
                } else {
                    val element = runCatching { Json.parseToJsonElement(parametersText) }.getOrNull()
                    element as? JsonObject
                }
                if (parsedParameters == null) {
                    formError = "参数必须是合法的 JSON 对象，例如 {\"rate\": 0.5}"
                    return@Button
                }
                formError = null
                pending = PendingCommand(agent.id, command, target.trim(), trimmedReason, parsedParameters)
            },
            enabled = canSubmit,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (busy) "命令发送中…" else "下发命令")
        }
        Text(
            text = "确认后将通过 WebSocket 发送到 Minecraft 插件 Agent；参数中的提示可在事件轨迹与命令结果中查看。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = AluerSpacing.sm),
        )
    }

    pending?.let { request ->
        val dangerous = request.command in setOf("BAN_IP", "BAN_PLAYER", "KICK", "EXECUTE", "ENABLE_WHITELIST")
        ConfirmDialog(
            title = "确认下发 ${request.command}？",
            message = buildString {
                appendLine("Agent：${request.agentId}")
                appendLine("命令：${request.command}")
                appendLine("目标：${request.target.ifBlank { "（未指定）" }}")
                appendLine("原因：${request.reason}")
                append("参数：${request.parameters}")
            },
            confirmLabel = "下发命令",
            danger = dangerous,
            onConfirm = {
                pending = null
                onSubmit(request.command, request.target, request.reason, request.parameters)
            },
            onDismiss = { pending = null },
        )
    }
}
