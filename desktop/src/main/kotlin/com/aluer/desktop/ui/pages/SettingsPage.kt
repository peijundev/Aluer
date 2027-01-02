package com.aluer.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.data.ConfigFieldInfo
import com.aluer.desktop.data.ConfigModels
import com.aluer.desktop.data.ConfigSnapshot
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.data.ConnectionProbe
import com.aluer.desktop.embedded.EmbeddedState
import com.aluer.desktop.state.AppState
import com.aluer.paths.AluerPaths
import com.aluer.desktop.ui.LocalFilePicker
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

private data class ProbeUiState(val success: Boolean, val message: String)

/**
 * 设置页：引擎连接、令牌、刷新、主题、连接测试，以及内嵌引擎子进程配置与启停。
 *
 * WHY：连接参数与内嵌引擎配置都需要落盘到 `<Aluer目录>/data/desktop-settings.json`；
 * 令牌输入使用密码遮罩且不回显、不写日志；内嵌模式启动后自动把引擎地址切换到子进程端口。
 */
@Composable
fun SettingsPage(appState: AppState) {
    val settings by appState.settings.collectAsState()
    val embeddedState by appState.embeddedState.collectAsState()
    val embeddedLogs by appState.embeddedLogs.collectAsState()
    val setupState by appState.setupStatus.collectAsState()
    val onboarding by appState.onboarding.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        appState.refreshSetupStatus()
        appState.loadEngineConfig()
    }

    var engineUrl by remember { mutableStateOf(settings.engineUrl) }
    var token by remember { mutableStateOf(settings.token) }
    var showToken by remember { mutableStateOf(false) }
    var intervalText by remember { mutableStateOf(settings.refreshIntervalSeconds.toString()) }
    var darkTheme by remember { mutableStateOf(settings.darkTheme) }
    var autoRefresh by remember { mutableStateOf(settings.autoRefresh) }
    var jarPath by remember { mutableStateOf(settings.engineJarPath) }
    var workingDir by remember { mutableStateOf(settings.workingDir) }
    var portText by remember { mutableStateOf(settings.embeddedPort.toString()) }

    var formMessage by remember { mutableStateOf<String?>(null) }
    var formError by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var probeState by remember { mutableStateOf<ProbeUiState?>(null) }

    // 按字段独立同步外部变化：顶栏切换主题/间隔时只重置对应输入，不覆盖用户正在编辑的连接参数。
    LaunchedEffect(settings.engineUrl) { engineUrl = settings.engineUrl }
    LaunchedEffect(settings.token) { token = settings.token }
    LaunchedEffect(settings.refreshIntervalSeconds) { intervalText = settings.refreshIntervalSeconds.toString() }
    LaunchedEffect(settings.darkTheme, settings.autoRefresh) {
        darkTheme = settings.darkTheme
        autoRefresh = settings.autoRefresh
    }
    LaunchedEffect(settings.engineJarPath, settings.workingDir, settings.embeddedPort) {
        jarPath = settings.engineJarPath
        workingDir = settings.workingDir
        portText = settings.embeddedPort.toString()
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            Text(
                text = "持久化位置：${SettingsStore.defaultSettingsPath()}（令牌仅写入 0600 权限文件，不写日志）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            SeverityBadge(
                text = if (settings.darkTheme) "深色主题" else "浅色主题",
                severityKey = "info",
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.lg),
            verticalAlignment = Alignment.Top,
        ) {
            SectionCard(
                title = "引擎连接与界面",
                subtitle = "保存后如果地址或令牌变化，会重新连接引擎并刷新数据",
                modifier = Modifier.weight(1f),
            ) {
                OutlinedTextField(
                    value = engineUrl,
                    onValueChange = { engineUrl = it; formError = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("引擎地址") },
                    placeholder = { Text("http://127.0.0.1:8080") },
                    singleLine = true,
                    isError = DesktopSettings.validateEngineUrl(engineUrl) != null &&
                        engineUrl.isNotBlank() && formError?.contains("地址") == true,
                )
                Spacer(Modifier.height(AluerSpacing.sm))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("访问令牌（可选，Bearer token）") },
                    placeholder = { Text("留空表示不携带 Authorization 头") },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showToken = !showToken }) {
                            Text(if (showToken) "隐藏" else "显示")
                        }
                    },
                    supportingText = {
                        Text("令牌仅用于 Authorization: Bearer，不会出现在日志或错误提示中")
                    },
                )
                Spacer(Modifier.height(AluerSpacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = { intervalText = it; formError = null },
                        modifier = Modifier.weight(1f),
                        label = { Text("刷新间隔（秒，1–300）") },
                        singleLine = true,
                    )
                    OutlinedButton(
                        onClick = {
                            if (testing) return@OutlinedButton
                            testing = true
                            probeState = null
                            scope.launch {
                                val result = appState.testConnection(engineUrl, token)
                                testing = false
                                probeState = when (result) {
                                    is ConnectionProbe.Success -> ProbeUiState(true, result.message)
                                    is ConnectionProbe.Failure -> ProbeUiState(false, result.message)
                                }
                            }
                        },
                        enabled = !testing,
                    ) { Text(if (testing) "测试中…" else "连接测试") }
                }
                probeState?.let { probe ->
                    Spacer(Modifier.height(AluerSpacing.sm))
                    if (probe.success) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        ) {
                            Text(
                                text = probe.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.fillMaxWidth().padding(AluerSpacing.sm),
                            )
                        }
                    } else {
                        InlineErrorBanner(message = "连接测试失败：${probe.message}")
                    }
                }
                Spacer(Modifier.height(AluerSpacing.md))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                        Text("自动刷新", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = autoRefresh, onCheckedChange = { autoRefresh = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                        Text("深色主题", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = darkTheme, onCheckedChange = { darkTheme = it })
                    }
                }
                Text(
                    text = "实时连接可用时会暂停定时刷新；关闭自动刷新后仍可手动刷新并接收实时更新。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (formError != null) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    InlineErrorBanner(message = formError ?: "")
                }
                if (formMessage != null && formError == null) {
                    Spacer(Modifier.height(AluerSpacing.sm))
                    Text(
                        text = formMessage ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(AluerSpacing.md))
                Button(
                    onClick = {
                        val interval = intervalText.trim().toIntOrNull()
                        val port = portText.trim().toIntOrNull()
                        val urlError = DesktopSettings.validateEngineUrl(engineUrl)
                        val intervalError = interval?.let { DesktopSettings.validateRefreshInterval(it) }
                            ?: "刷新间隔必须为整数"
                        val portError = when {
                            port == null -> "内嵌端口必须为整数"
                            port !in 0..65535 -> "内嵌端口必须在 0–65535 之间"
                            else -> null
                        }
                        val error = urlError ?: intervalError ?: portError
                        if (error != null) {
                            formError = error
                            formMessage = null
                        } else {
                            val updated = settings.copy(
                                engineUrl = engineUrl.trim(),
                                token = token,
                                refreshIntervalSeconds = interval ?: 5,
                                darkTheme = darkTheme,
                                autoRefresh = autoRefresh,
                                engineJarPath = jarPath.trim(),
                                workingDir = workingDir.trim(),
                                embeddedPort = port ?: 0,
                            )
                            val ok = appState.saveConnectionSettings(updated)
                            if (ok) {
                                formError = null
                                formMessage = "设置已保存并应用"
                            } else {
                                formError = "保存失败，请查看底部提示"
                                formMessage = null
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("保存并应用") }
            }

            if (!AluerPaths.isPackaged()) SectionCard(
                title = "本地引擎进程",
                subtitle = "启动独立的 Aluer 引擎进程，服务就绪后自动连接",
                modifier = Modifier.weight(1f),
                actions = {
                    val state = embeddedState
                    val (label, severity) = when (state) {
                        EmbeddedState.Stopped -> "未运行" to "unknown"
                        is EmbeddedState.Starting -> "启动中" to "warning"
                        is EmbeddedState.Running -> "运行中" to "success"
                        is EmbeddedState.Stopping -> "停止中" to "warning"
                        is EmbeddedState.Failed -> "启动失败" to "critical"
                        is EmbeddedState.Exited -> "已退出" to "critical"
                    }
                    SeverityBadge(text = label, severityKey = severity)
                },
            ) {
                val embeddedEditable = embeddedState !is EmbeddedState.Running && embeddedState !is EmbeddedState.Starting
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    OutlinedTextField(
                        value = jarPath,
                        onValueChange = { jarPath = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("引擎 JAR 路径") },
                        placeholder = { Text("留空自动查找构建目录中的可执行 JAR") },
                        singleLine = true,
                        enabled = embeddedEditable,
                    )
                    OutlinedButton(
                        enabled = embeddedEditable,
                        onClick = {
                            LocalFilePicker.chooseFile(
                                title = "选择引擎 JAR",
                                extensions = listOf("jar"),
                                description = "JAR 文件",
                                initialPath = jarPath,
                            )?.let { jarPath = it }
                        },
                    ) { Text("选择文件…") }
                }
                Spacer(Modifier.height(AluerSpacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    OutlinedTextField(
                        value = workingDir,
                        onValueChange = { workingDir = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("工作目录") },
                        placeholder = { Text("留空使用当前进程工作目录") },
                        singleLine = true,
                        enabled = embeddedEditable,
                    )
                    OutlinedButton(
                        enabled = embeddedEditable,
                        onClick = {
                            LocalFilePicker.chooseDirectory("选择引擎工作目录", workingDir)?.let { workingDir = it }
                        },
                    ) { Text("选择目录…") }
                }
                Spacer(Modifier.height(AluerSpacing.sm))
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it; formError = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("首选端口（0 = 自动探测空闲端口）") },
                    placeholder = { Text("8080") },
                    singleLine = true,
                    supportingText = { Text("首选端口被占用时会自动回退到系统分配的空闲端口") },
                    enabled = embeddedState !is EmbeddedState.Running && embeddedState !is EmbeddedState.Starting,
                )

                Spacer(Modifier.height(AluerSpacing.sm))
                EmbeddedStatusPanel(embeddedState)

                Spacer(Modifier.height(AluerSpacing.md))
                val starting = "embedded-start" in busyActions
                val stopping = "embedded-stop" in busyActions
                val isActive = embeddedState is EmbeddedState.Running || embeddedState is EmbeddedState.Starting
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Button(
                        onClick = {
                            val port = portText.trim().toIntOrNull()
                            when {
                                port == null || port !in 0..65535 -> {
                                    formError = "内嵌端口必须为 0–65535 的整数"
                                    formMessage = null
                                }
                                else -> {
                                    formError = null
                                    formMessage = null
                                    appState.startEmbedded(jarPath.trim(), workingDir.trim(), port)
                                }
                            }
                        },
                        enabled = !starting && !stopping && !isActive,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (starting) "启动中…" else "启动内嵌引擎") }
                    OutlinedButton(
                        onClick = { appState.stopEmbedded() },
                        enabled = !stopping && isActive,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(if (stopping) "停止中…" else "停止内嵌引擎") }
                }

                if (embeddedLogs.isNotEmpty()) {
                    Spacer(Modifier.height(AluerSpacing.md))
                    Text(
                        text = "内嵌引擎输出（最近 ${embeddedLogs.size} 行，已脱敏令牌）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(AluerSpacing.sm),
                        ) {
                            embeddedLogs.takeLast(80).forEach { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        SectionCard(
            title = "部署",
            subtitle = "服务端部署向导、平台安装与接管状态",
        ) {
            val status = setupState.data
            KeyValueRow("部署状态", if (onboarding.completed) "已完成（${onboarding.mode}）" else "未完成")
            KeyValueRow("服务端部署", if (status?.enabled == true) "已启用" else "未启用（远程模式或引擎未开启该功能）")
            if (status != null) {
                KeyValueRow("阶段", status.phase)
                if (status.platform.isNotBlank()) KeyValueRow("服务端品牌", status.platform, mono = true)
                if (status.gameVersion.isNotBlank()) KeyValueRow("游戏版本", status.gameVersion, mono = true)
                if (status.loaderVersion.isNotBlank()) KeyValueRow("构建 / 加载器", status.loaderVersion, mono = true)
                if (status.serverDir.isNotBlank()) KeyValueRow("服务端目录", status.serverDir, mono = true)
                KeyValueRow("服务端 / RCON / Agent", listOf("服务端" to status.serverRunning, "RCON" to status.rconConnected, "Agent" to status.agentConnected).joinToString(" · ") { (name, up) -> "$name${if (up) "已连接" else "未连接"}" })
                if (status.lastError.isNotBlank()) KeyValueRow("最近错误", status.lastError)
            } else if (setupState.error != null) {
                InlineErrorBanner(message = "读取部署状态失败，请确认引擎已连接后重试。")
            }
            Spacer(Modifier.height(AluerSpacing.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { appState.restartSetupWizard() }) { Text("打开部署") }
                OutlinedButton(onClick = { appState.refreshSetupStatus() }) { Text("刷新状态") }
            }
            Text(
                text = "重新打开部署向导不会删除已有服务端文件；在向导中可选择服务端品牌、重新安装或连接其他引擎。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        EngineConfigSection(appState)

        SectionCard(
            title = "连接诊断",
            subtitle = "排障时使用的实时连接、重连与接口信息",
        ) {
            KeyValueRow("实时流端点", "GET /api/console/stream/overview（event: overview）")
            KeyValueRow("重连策略", "断线后 1s → 2s → 4s … 指数退避，上限 30s；存活时暂停概览轮询")
            KeyValueRow("轮询回退", "SSE 断开或关闭时按刷新间隔轮询 /api/console/overview 与 /api/health")
            KeyValueRow("命令行参数", "--local / --remote / --engine-url / --token / --engine-jar / --agent-jar / --port / --verbose")
        }

        val resourcesDir = remember { System.getProperty("compose.application.resources.dir").orEmpty() }
        if (resourcesDir.isNotBlank()) {
            SectionCard(
                title = "许可与第三方声明",
                subtitle = "桌面运行时、开源组件及源码提供说明",
            ) {
                KeyValueRow("运行时", "JetBrains Runtime 21.0.13.1-b1163.136（GPLv2 + Classpath Exception）")
                KeyValueRow("本地许可目录", "$resourcesDir/licenses/JBR", mono = true)
                KeyValueRow("第三方声明", "$resourcesDir/THIRD-PARTY-NOTICES.md", mono = true)
                Text(
                    text = "桌面原生包附带 JBR 的完整 legal/ 声明与 JBR-SOURCE-OFFER.txt；Aluer 自身继续按 GPL-3.0 发布。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EmbeddedStatusPanel(state: EmbeddedState) {
    when (state) {
        EmbeddedState.Stopped -> {
            Text(
                text = "内嵌引擎未运行。填写配置后点击「启动内嵌引擎」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is EmbeddedState.Starting -> LoadingState(text = state.message)
        is EmbeddedState.Running -> {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(AluerSpacing.md)) {
                    Text("内嵌引擎运行中", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    KeyValueRow("PID", state.pid.toString(), mono = true)
                    KeyValueRow("端口", state.port.toString())
                    KeyValueRow("地址", state.baseUrl, mono = true)
                    KeyValueRow("JAR", state.jarPath, mono = true)
                }
            }
        }
        is EmbeddedState.Stopping -> Text(
            text = "正在停止内嵌引擎（PID ${state.pid}）…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        is EmbeddedState.Failed -> InlineErrorBanner(message = "启动失败：${state.message}")
        is EmbeddedState.Exited -> InlineErrorBanner(message = state.message)
    }
}

@Composable
private fun EngineConfigSection(appState: AppState) {
    val snapshotState by appState.configSnapshot.collectAsState()
    var query by remember { mutableStateOf("") }
    var selectedGroup by remember { mutableStateOf("engine") }
    var drafts by remember { mutableStateOf<Map<String, JsonElement>>(emptyMap()) }
    var textDrafts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var secretDrafts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var invalidFields by remember { mutableStateOf<Set<String>>(emptySet()) }
    var saveBusy by remember { mutableStateOf(false) }
    var restartInfo by remember { mutableStateOf<List<String>>(emptyList()) }
    var formMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snapshot = snapshotState.data

    LaunchedEffect(snapshot?.groups?.map { it.key }) {
        val keys = snapshot?.groups?.map { it.key }.orEmpty()
        if (selectedGroup !in keys && keys.isNotEmpty()) selectedGroup = keys.first()
    }

    SectionCard(
        title = "引擎全量配置",
        subtitle = "覆盖全部 serverguard.* / aluer.* 与引擎运行配置；保存到 ${snapshot?.configFile ?: "<Aluer目录>/data/config/aluer.yml"}，不再需要手工猜环境变量",
        actions = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                SeverityBadge(
                    text = when {
                        drafts.isEmpty() && secretDrafts.values.none { it.isNotBlank() } -> "无未保存修改"
                        else -> "有未保存修改"
                    },
                    severityKey = if (drafts.isEmpty() && secretDrafts.values.none { it.isNotBlank() }) "unknown" else "warning",
                )
                OutlinedButton(onClick = {
                    drafts = emptyMap(); textDrafts = emptyMap(); secretDrafts = emptyMap()
                    invalidFields = emptySet(); restartInfo = emptyList(); formMessage = null
                    appState.loadEngineConfig()
                }) { Text("刷新") }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
            if (snapshotState.error != null && snapshot == null) {
                InlineErrorBanner(message = "加载引擎配置失败，请检查引擎连接后重试。", details = snapshotState.error, onRetry = { appState.loadEngineConfig() })
            }
            if (snapshot == null && snapshotState.loading) {
                LoadingState(text = "正在加载引擎配置…")
            } else if (snapshot != null) {
                Text(
                    text = "数据目录：${snapshot.dataDir} · 配置文件：${snapshot.configFile}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (restartInfo.isNotEmpty()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "以下配置已持久化，将在下次启动 Aluer 后生效：${restartInfo.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(AluerSpacing.sm),
                        )
                    }
                }
                if (formMessage != null) {
                    Text(formMessage ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("搜索配置项（路径 / 标签 / 说明）") },
                        singleLine = true,
                    )
                    Button(
                        enabled = !saveBusy && invalidFields.isEmpty() &&
                            (drafts.isNotEmpty() || secretDrafts.values.any { it.isNotBlank() }),
                        onClick = {
                            if (invalidFields.isNotEmpty()) {
                                formMessage = "存在 JSON 格式错误的配置项：${invalidFields.joinToString(", ")}"
                                return@Button
                            }
                            val changes = LinkedHashMap<String, JsonElement>()
                            changes.putAll(drafts)
                            secretDrafts.forEach { (path, value) -> if (value.isNotBlank()) changes[path] = JsonPrimitive(value) }
                            if (changes.isEmpty()) {
                                formMessage = "没有需要保存的修改"
                                return@Button
                            }
                            saveBusy = true
                            formMessage = null
                            scope.launch {
                                val result = appState.saveEngineConfig(changes)
                                if (result.isSuccess) {
                                    drafts = emptyMap(); textDrafts = emptyMap(); secretDrafts = emptyMap()
                                    invalidFields = emptySet()
                                    restartInfo = result.getOrNull()?.restartRequired.orEmpty()
                                } else {
                                    formMessage = "保存失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
                                }
                                saveBusy = false
                            }
                        },
                    ) { Text(if (saveBusy) "保存中…" else "保存引擎配置") }
                    OutlinedButton(
                        enabled = drafts.isNotEmpty() || secretDrafts.isNotEmpty(),
                        onClick = {
                            drafts = emptyMap(); textDrafts = emptyMap(); secretDrafts = emptyMap()
                            invalidFields = emptySet(); formMessage = null
                        },
                    ) { Text("放弃更改") }
                }

                val allGroups = snapshot.groups
                val search = query.trim()
                val visibleGroups = remember(allGroups, selectedGroup, search) {
                    if (search.isEmpty()) {
                        allGroups.filter { it.key == selectedGroup }.ifEmpty { allGroups.take(1) }
                    } else {
                        allGroups.map { group ->
                            group.copy(
                                fields = group.fields.filter { field ->
                                    field.path.contains(search, ignoreCase = true) ||
                                        field.label.contains(search, ignoreCase = true) ||
                                        field.description.contains(search, ignoreCase = true) ||
                                        field.subgroup.contains(search, ignoreCase = true)
                                },
                            )
                        }.filter { it.fields.isNotEmpty() }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.width(220.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        allGroups.forEach { group ->
                            val selected = search.isEmpty() && group.key == selectedGroup
                            Surface(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedGroup = group.key
                                    query = ""
                                    formMessage = null
                                },
                                shape = MaterialTheme.shapes.small,
                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
                            ) {
                                Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                    Text(group.title, style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        "${group.fields.size} 项",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                    ) {
                        val total = visibleGroups.sumOf { it.fields.size }
                        Text(
                            text = if (search.isEmpty()) "共 ${visibleGroups.firstOrNull()?.fields?.size ?: 0} 项配置" else "搜索到 $total 项配置",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        visibleGroups.forEach { group ->
                            if (search.isNotEmpty()) {
                                Text(group.title, style = MaterialTheme.typography.titleSmall)
                            }
                            if (group.description.isNotBlank() && search.isEmpty()) {
                                Text(group.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            group.fields.forEach { field ->
                                ConfigFieldEditor(
                                    field = field,
                                    draft = drafts[field.path],
                                    textDraft = textDrafts[field.path],
                                    secretDraft = secretDrafts[field.path],
                                    invalid = field.path in invalidFields,
                                    onDraftChange = { value ->
                                        drafts = drafts + (field.path to value)
                                        invalidFields = invalidFields - field.path
                                        formMessage = null
                                    },
                                    onTextChange = { text ->
                                        textDrafts = textDrafts + (field.path to text)
                                        formMessage = null
                                    },
                                    onSecretChange = { text ->
                                        secretDrafts = secretDrafts + (field.path to text)
                                        formMessage = null
                                    },
                                    onInvalidChange = { isInvalid ->
                                        invalidFields = if (isInvalid) invalidFields + field.path else invalidFields - field.path
                                    },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigFieldEditor(
    field: ConfigFieldInfo,
    draft: JsonElement?,
    textDraft: String?,
    secretDraft: String?,
    invalid: Boolean,
    onDraftChange: (JsonElement) -> Unit,
    onTextChange: (String) -> Unit,
    onSecretChange: (String) -> Unit,
    onInvalidChange: (Boolean) -> Unit,
) {
    val effective = draft ?: field.value
    val effectiveText = (effective as? JsonPrimitive)?.contentOrNull ?: ""
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(field.label, style = MaterialTheme.typography.bodyMedium)
            if (field.restartRequired) SeverityBadge("需重启", "warning")
            if (field.secret) SeverityBadge("密钥", "info")
            if (field.subgroup.isNotBlank()) {
                Text(
                    field.subgroup,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (field.envAliases.isNotEmpty()) {
                Text(
                    "ENV: ${field.envAliases.joinToString(" / ")}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = field.path + if (field.description.isNotBlank()) " · ${field.description}" else "",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            field.secret -> OutlinedTextField(
                value = secretDraft.orEmpty(),
                onValueChange = onSecretChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (field.configured) "已配置（留空保持不变）" else "未配置") },
                placeholder = { Text("输入新值以覆盖；留空不修改") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            field.type == "boolean" -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            ) {
                val current = (draft as? JsonPrimitive)?.booleanOrNull
                    ?: (field.value as? JsonPrimitive)?.booleanOrNull
                    ?: field.configured
                Switch(checked = current, onCheckedChange = { onDraftChange(JsonPrimitive(it)) })
                Text(if (current) "true" else "false", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
            }
            field.options.isNotEmpty() -> {
                val current = textDraft ?: effectiveText.ifBlank { field.options.first() }
                OutlinedButton(onClick = {
                    val index = field.options.indexOfFirst { it.equals(current, ignoreCase = true) }
                    val next = field.options[(index + 1).mod(field.options.size)]
                    onTextChange(next)
                    onDraftChange(JsonPrimitive(next))
                }) { Text("$current（点击切换）") }
            }
            field.type == "list" || field.type == "json" -> {
                val shown = textDraft ?: effective?.toString().orEmpty()
                OutlinedTextField(
                    value = shown,
                    onValueChange = { text ->
                        onTextChange(text)
                        try {
                            onDraftChange(Json.parseToJsonElement(text))
                            onInvalidChange(false)
                        } catch (_: Exception) {
                            onInvalidChange(true)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (field.type == "list") "列表（JSON 数组）" else "JSON 对象") },
                    isError = invalid,
                    supportingText = if (invalid) { { Text("JSON 格式无效") } } else null,
                    minLines = 2,
                    maxLines = 6,
                )
            }
            else -> {
                val shown = textDraft ?: effectiveText
                OutlinedTextField(
                    value = shown,
                    onValueChange = { text ->
                        onTextChange(text)
                        onDraftChange(JsonPrimitive(text))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = field.type != "string" || shown.length < 80,
                    label = { Text(field.type) },
                )
            }
        }
    }
}
