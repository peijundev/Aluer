package com.aluer.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import com.aluer.desktop.data.DeploymentCapabilities
import com.aluer.desktop.data.ServerInstanceInfo
import com.aluer.desktop.state.AppPage
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.CanvasProgressBar
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.protocol.log.LogEntry

/**
 * 基岩版实例详情：只渲染后端能力清单声明为可用的模块。
 *
 * <p>BDS 只出现基础托管（控制台/配置/日志）与网络保护；不会出现 RCON、Agent、插件/Mod、
 * Geyser、反作弊等“未连接”伪面板。</p>
 */
@Composable
fun BedrockInstanceDetail(
    appState: AppState,
    instance: ServerInstanceInfo,
    logs: List<LogEntry>,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    busy: Set<String>,
    lastOutput: String,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onDelete: () -> Unit,
) {
    val caps = instance.capabilities ?: DeploymentCapabilities()
    val configState by appState.serverConfig.collectAsState()
    val configSaveResult by appState.serverConfigSaveResult.collectAsState()
    val addonsState by appState.serverAddons.collectAsState()
    val phase = instance.phase.uppercase()

    LaunchedEffect(instance.id) {
        appState.loadServerConfig(instance.id)
        if (caps.addonsSupported) appState.loadServerAddons(instance.id)
    }

    SectionCard(
        title = instance.name,
        subtitle = "基岩版 · ${instance.bedrockTarget.ifBlank { instance.platform }} · 实例 ID ${instance.id} · 目录 ${instance.serverDir}",
        actions = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val startBusy = "server-start-${instance.id}" in busy
                val stopBusy = "server-stop-${instance.id}" in busy
                val restartBusy = "server-restart-${instance.id}" in busy
                if (instance.serverRunning) {
                    Button(onClick = onRestart, enabled = !instance.isBusy && !restartBusy) {
                        Text(if (restartBusy) "重启中…" else "重启")
                    }
                    OutlinedButton(onClick = onStop, enabled = !instance.isBusy && !stopBusy) {
                        Text(if (stopBusy) "停止中…" else "停止")
                    }
                } else {
                    val canStart = phase !in setOf("NOT_CONFIGURED", "INSTALLING", "DOWNLOADING")
                    Button(
                        onClick = { appState.startServerInstance(instance.id) },
                        enabled = canStart && !instance.isBusy && !startBusy,
                    ) { Text(if (startBusy) "启动中…" else "启动") }
                }
                TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (instance.maintenanceStatus.equals("EOL", true)) {
                SeverityBadge("EOL · 该目标已停止维护", "critical")
            }
            KeyValueRow("目标", "${instance.bedrockTarget.ifBlank { instance.platform }} ${instance.versionFallback()}")
            KeyValueRow("阶段", phase)
            KeyValueRow("服务端", if (instance.serverRunning) "运行中" else "未运行")
            KeyValueRow("端口", buildString {
                append("Game UDP ${instance.serverPort}")
                if (caps.rcon && instance.rconPort > 0) append(" / RCON ${instance.rconPort}")
                instance.extraPort?.let { append(" / 额外 $it") }
            })
            if (instance.runtimeKind.isNotBlank() && !instance.runtimeKind.equals("NONE", true)) {
                KeyValueRow(
                    "运行时",
                    "${instance.runtimeKind} ${instance.runtimeVersion}".trim() +
                        instance.runtimeSource.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty(),
                )
                if (instance.runtimePath.isNotBlank()) {
                    KeyValueRow("运行时路径", instance.runtimePath, mono = true)
                }
            }
            if (caps.rcon) KeyValueRow("RCON", if (instance.rconConnected) "已连接" else "未连接")
            if (caps.proxyBackends) {
                KeyValueRow("代理模式", "后端必须 online-mode=false 且仅允许代理访问")
            }
            instance.lastError?.takeIf { it.isNotBlank() }?.let { error ->
                Text("最近错误：$error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (phase == "INSTALLING" || phase == "DOWNLOADING") {
                Text(
                    "部署进行中，请查看部署任务日志；完成后实例将自动可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            instance.activeJob?.takeIf { it.status.equals("RUNNING", true) }?.let { job ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 6.dp)) {
                    CanvasProgressBar(progress = job.progressPercent / 100f)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "任务：${job.message} ${job.progressPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            enabled = "server-task-cancel-${instance.id}" !in busy,
                            onClick = { appState.interruptServerTask(instance.id) },
                        ) { Text(if ("server-task-cancel-${instance.id}" in busy) "正在中断…" else "中断任务") }
                    }
                }
            }
        }
    }

    if (caps.networkProtection) {
        SectionCard(
            title = "网络保护",
            subtitle = "由 Aluer 引擎的独立网络保护服务提供：防火墙、风险 IP 与连接事件在“网络”页管理；不需要目标插件或 RCON。",
        ) {
            OutlinedButton(onClick = { appState.selectPage(AppPage.NETWORK) }) { Text("打开网络保护") }
        }
    }

    if (caps.configEditing) {
        BedrockConfigCard(appState, instance, configState, configSaveResult, busy)
    }

    if (caps.addonsSupported) {
        ServerAddonsCard(appState, instance, addonsState, busy)
    }

    if (caps.geyser) {
        // 当前基岩版目标均不声明 Geyser；保留能力驱动入口，未来模块声明后自动显示。
    }

    if (caps.stdinConsole) {
        ConsoleCard(
            appState = appState,
            instance = instance,
            logs = logs,
            commandText = commandText,
            onCommandTextChange = onCommandTextChange,
            busy = busy,
            lastOutput = lastOutput,
        )
    }

    if (!instance.proxy) {
        var broadcastText by remember(instance.id) { mutableStateOf("") }
        BroadcastCard(
            instance = instance,
            text = broadcastText,
            onTextChange = { broadcastText = it },
            busy = "server-broadcast-${instance.id}" in busy,
            onSend = {
                appState.broadcastServer(instance.id, broadcastText)
                broadcastText = ""
            },
        )
    }
}

private fun ServerInstanceInfo.versionFallback(): String =
    paperVersion.ifBlank { gameVersion }.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()

@Composable
private fun BedrockConfigCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    state: com.aluer.desktop.state.DataState<com.aluer.desktop.data.ServerConfigInfo>,
    saveResult: com.aluer.desktop.data.ServerConfigSaveResult?,
    busy: Set<String>,
) {
    val config = state.data?.takeIf { it.instanceId == instance.id }
    var draft by remember(instance.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(config) {
        if (config != null) draft = config.properties
    }
    val cfgLabel = when (instance.bedrockTarget.uppercase()) {
        "ENDLINK" -> "代理配置（config.properties）"
        "ENDSTONE" -> "Endstone / BDS 配置（server.properties）"
        else -> "目标配置（server.properties）"
    }
    SectionCard(
        title = cfgLabel,
        subtitle = "只列出目标配置文件中的键值；保存后多数配置需重启实例生效。",
    ) {
        when {
            config == null && state.loading -> Text("正在读取配置…", style = MaterialTheme.typography.bodySmall)
            config == null && state.error != null -> InlineErrorBanner(
                message = "读取配置失败。",
                details = state.error,
                onRetry = { appState.loadServerConfig(instance.id) },
            )
            config == null -> Text("暂无配置", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val entries = config.entries.take(120)
                entries.forEach { entry ->
                    OutlinedTextField(
                        value = draft[entry.key] ?: entry.value,
                        onValueChange = { draft = draft + (entry.key to it) },
                        label = { Text(entry.key, fontFamily = FontFamily.Monospace) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (config.entries.size > entries.size) {
                    Text(
                        "配置文件还有 ${config.entries.size - entries.size} 项，请直接编辑实例目录中的配置文件。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val changed = entries.mapNotNull { entry ->
                    val current = draft[entry.key] ?: entry.value
                    if (current != entry.value) entry.key to current else null
                }.toMap()
                val saving = "server-config-save-${instance.id}" in busy
                val result = saveResult?.takeIf { it.config.instanceId == instance.id }
                result?.let {
                    Text(
                        when {
                            it.changedKeys.isEmpty() -> "配置未变化"
                            it.restarting -> "已保存配置，正在重启实例"
                            it.restartRequired -> "已保存，重启实例后生效"
                            else -> "已保存，下次启动生效"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = changed.isNotEmpty() && !saving,
                        onClick = { appState.saveServerConfig(instance.id, changed, restart = false) },
                    ) { Text(if (saving) "保存中…" else "保存配置") }
                    if (instance.serverRunning) {
                        OutlinedButton(
                            enabled = changed.isNotEmpty() && !saving,
                            onClick = { appState.saveServerConfig(instance.id, changed, restart = true) },
                        ) { Text("保存并重启") }
                    }
                    TextButton(enabled = !saving, onClick = { appState.loadServerConfig(instance.id) }) { Text("重新加载") }
                }
            }
        }
    }
}
