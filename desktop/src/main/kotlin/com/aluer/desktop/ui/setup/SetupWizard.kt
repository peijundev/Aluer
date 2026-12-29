package com.aluer.desktop.ui.setup

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aluer.desktop.data.ConnectionProbe
import com.aluer.desktop.data.EulaDocument
import com.aluer.desktop.data.PaperVersionSummary
import com.aluer.desktop.data.SetupStatus
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.log.LogPalette
import com.aluer.paths.AluerPaths
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogSources
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.system.exitProcess

private enum class WizardStep { WELCOME, REMOTE, VERSION, DOWNLOADING, EULA, INITIALIZING, DONE }

private fun formatSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "-"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.ROOT, "%.1f MB", mb)
}

/**
 * 首次启动配置向导。
 *
 * 入口：欢迎页（自托管 / 连接已有引擎）→ Paper 版本选择 → 黑色安装终端下载 →
 * EULA 展示与同意/退出 → 自动初始化/插件注入/启动/RCON 接管 → 完成进入控制台。
 *
 * TODO(aluer-setup): 在真实 Paper 1.21.1 服务端上完成本地端到端打靶验证（下载/EULA/注入/RCON/Agent 上线）。
 */
@Composable
fun SetupWizard(appState: AppState) {
    val setupState by appState.setupStatus.collectAsState()
    val versionsState by appState.paperVersions.collectAsState()
    val eulaState by appState.eula.collectAsState()
    val logsState by appState.logs.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(WizardStep.WELCOME) }
    val status = setupState.data

    LaunchedEffect(Unit) {
        appState.startLogStreaming()
        appState.startSetupPolling()
        appState.refreshSetupStatus()
    }
    DisposableEffect(Unit) {
        onDispose { appState.stopSetupPolling() }
    }

    // 由服务端状态机驱动步骤恢复/自动推进。
    LaunchedEffect(status?.phase) {
        val phase = status?.phase?.uppercase().orEmpty()
        when (phase) {
            "DOWNLOADING" -> step = WizardStep.DOWNLOADING
            "EULA_PENDING" -> {
                if (step != WizardStep.INITIALIZING && step != WizardStep.DONE) {
                    step = WizardStep.EULA
                    appState.loadEula()
                }
            }
            "INITIALIZING", "STARTING_SERVER", "CONNECTING_RCON" -> step = WizardStep.INITIALIZING
            "READY" -> step = WizardStep.DONE
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerLowest,
                            MaterialTheme.colorScheme.surfaceContainerLow,
                        )
                    )
                ),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 1120.dp)
                    .fillMaxSize()
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                WizardHeader(step = step)
                when (step) {
                    WizardStep.WELCOME -> WelcomeStep(
                        appState = appState,
                        setupState = setupState,
                        onRefresh = { appState.refreshSetupStatus() },
                        onSelectSelfHost = {
                            step = WizardStep.VERSION
                            appState.loadPaperVersions()
                        },
                        onSelectRemote = { step = WizardStep.REMOTE },
                    )
                    WizardStep.REMOTE -> RemoteConnectStep(
                        appState = appState,
                        onBack = { step = WizardStep.WELCOME },
                    )
                    WizardStep.VERSION -> VersionStep(
                        appState = appState,
                        setupState = setupState,
                        versionsState = versionsState,
                        busy = "setup-download" in busyActions,
                        onBack = { step = WizardStep.WELCOME },
                        onDownload = { version, serverDir, memoryMb, serverPort, rconPort, javaPath ->
                            step = WizardStep.DOWNLOADING
                            appState.startSelfHostDownload(
                                version = version,
                                serverDir = serverDir,
                                memoryMb = memoryMb,
                                serverPort = serverPort,
                                rconPort = rconPort,
                                javaPath = javaPath,
                            )
                        },
                    )
                    WizardStep.DOWNLOADING -> DownloadStep(
                        appState = appState,
                        status = status,
                        setupState = setupState,
                        logs = logsState.entries,
                        busyActions = busyActions,
                        onBack = { step = WizardStep.VERSION },
                    )
                    WizardStep.EULA -> EulaStep(
                        appState = appState,
                        status = status,
                        eulaState = eulaState,
                        busyActions = busyActions,
                    )
                    WizardStep.INITIALIZING -> ProvisionStep(
                        appState = appState,
                        status = status,
                        logs = logsState.entries,
                        busyActions = busyActions,
                    )
                    WizardStep.DONE -> DoneStep(
                        appState = appState,
                        status = status,
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardHeader(step: WizardStep) {
    val stepIndex = when (step) {
        WizardStep.WELCOME -> 0
        WizardStep.REMOTE -> 0
        WizardStep.VERSION -> 1
        WizardStep.DOWNLOADING -> 2
        WizardStep.EULA -> 3
        WizardStep.INITIALIZING -> 4
        WizardStep.DONE -> 5
    }
    val labels = listOf("入口", "选择版本", "下载", "同意 EULA", "初始化接管", "完成")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(
                painter = painterResource("logo.png"),
                contentDescription = "Aluer",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
            )
            Column {
                Text("Aluer ServerGuard 配置向导", style = MaterialTheme.typography.titleLarge)
                Text(
                    "首次启动：可连接已有引擎，或自托管安装并自动接管 Paper 服务端",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            labels.forEachIndexed { index, label ->
                val done = index < stepIndex
                val current = index == stepIndex
                Surface(
                    shape = RoundedCornerShape(50),
                    color = when {
                        current -> MaterialTheme.colorScheme.primary
                        done -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ) {
                    Text(
                        text = if (done) "✓ $label" else "$index $label",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (current) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep(
    appState: AppState,
    setupState: com.aluer.desktop.state.DataState<SetupStatus>,
    onRefresh: () -> Unit,
    onSelectSelfHost: () -> Unit,
    onSelectRemote: () -> Unit,
) {
    val status = setupState.data
    val connection by appState.connection.collectAsState()
    val embedded by appState.embeddedState.collectAsState()
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when {
            status == null && setupState.loading -> LoadingState(
                modifier = Modifier.fillMaxWidth(),
                text = "正在连接本地引擎（Spring Boot 引擎终端应已打开）…",
            )
            status == null && setupState.error != null -> ErrorState(
                message = "无法读取自托管状态：${setupState.error}",
                modifier = Modifier.fillMaxWidth(),
                onRetry = onRefresh,
            )
            else -> Unit
        }
        if (status != null) {
            InlineEngineSummary(status, embedded.toString(), connection.message)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            SectionCard(
                title = "自托管（本机安装 Paper 服务端）",
                subtitle = "向导会下载 Paper、展示并确认 EULA、初始化服务端、注入 Aluer 监控插件，并自动连接 RCON 接管。",
                modifier = Modifier.weight(1f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = when {
                            status == null -> "等待引擎就绪…"
                            !status.enabled -> "当前引擎未启用自托管功能（需由桌面本地启动器启动，或设置 SERVERGUARD_SELFHOST_ENABLED=true）。"
                            status.isReady -> "检测到已安装的自托管服务端（${status.paperVersion}，${status.serverDir}）。"
                            else -> "推荐：Paper 1.21.1（Agent 兼容基线）；默认目录 ~/aluer-server，可自定义。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onSelectSelfHost,
                        enabled = status?.enabled == true,
                    ) { Text(if (status?.isReady == true) "查看 / 重新配置" else "进入自托管安装") }
                }
            }
            SectionCard(
                title = "连接已有引擎",
                subtitle = "已有远程或本机运行的 ServerGuard 引擎？输入地址与访问令牌即可进入控制台。",
                modifier = Modifier.weight(1f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "适合已部署引擎或远程管理节点；不会在本机下载或启动 Minecraft 服务端。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onSelectRemote) { Text("连接已有引擎") }
                }
            }
        }
    }
}

@Composable
private fun InlineEngineSummary(status: SetupStatus, embeddedState: String, connectionMessage: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SeverityBadge(
                text = status.phase,
                severityKey = when {
                    status.isReady -> "success"
                    status.isFailed -> "critical"
                    status.isBusy -> "warning"
                    else -> "info"
                },
            )
            Text(
                text = buildString {
                    append("引擎：").append(connectionMessage)
                    if (status.paperVersion.isNotBlank()) append(" · Paper ${status.paperVersion}")
                    if (status.serverDir.isNotBlank()) append(" · ${status.serverDir}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RemoteConnectStep(appState: AppState, onBack: () -> Unit) {
    val settings by appState.settings.collectAsState()
    var url by remember { mutableStateOf(settings.engineUrl) }
    var token by remember { mutableStateOf(settings.token) }
    var showToken by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    SectionCard(
        title = "连接已有引擎",
        subtitle = "输入远程引擎地址与访问令牌（Bearer Token，可留空）",
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; error = null },
                label = { Text("引擎地址") },
                placeholder = { Text("http://127.0.0.1:8080") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it; error = null },
                label = { Text("访问令牌（可选）") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "隐藏" else "显示") } },
                modifier = Modifier.fillMaxWidth(),
            )
            if (message != null) {
                Text(message!!, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
            }
            if (error != null) {
                Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onBack) { Text("返回") }
                OutlinedButton(
                    onClick = {
                        if (testing) return@OutlinedButton
                        testing = true
                        error = null
                        message = null
                        scope.launch {
                            when (val probe = appState.testConnection(url, token)) {
                                is ConnectionProbe.Success -> message = probe.message
                                is ConnectionProbe.Failure -> error = probe.message
                            }
                            testing = false
                        }
                    },
                    enabled = !testing,
                ) { Text(if (testing) "正在测试…" else "测试连接") }
                Button(
                    onClick = {
                        if (testing) return@Button
                        testing = true
                        error = null
                        scope.launch {
                            when (val probe = appState.testConnection(url, token)) {
                                is ConnectionProbe.Success -> {
                                    val ok = appState.completeRemoteOnboarding(url, token)
                                    if (!ok) error = "保存连接设置失败"
                                }
                                is ConnectionProbe.Failure -> error = probe.message
                            }
                            testing = false
                        }
                    },
                    enabled = !testing,
                ) { Text("连接并进入控制台") }
            }
        }
    }
}

@Composable
private fun VersionStep(
    appState: AppState,
    setupState: com.aluer.desktop.state.DataState<SetupStatus>,
    versionsState: com.aluer.desktop.state.DataState<com.aluer.desktop.data.PaperVersionCatalog>,
    busy: Boolean,
    onBack: () -> Unit,
    onDownload: (String, String, Int, Int, Int, String) -> Unit,
) {
    val status = setupState.data
    val catalog = versionsState.data
    val defaultDir = status?.defaults?.serverDir?.takeIf { it.isNotBlank() }
        ?: AluerPaths.instanceDir(AluerPaths.DEFAULT_INSTANCE_ID).toString()
    val versions = remember(catalog) {
        catalog?.versions.orEmpty().sortedWith(
            compareByDescending<PaperVersionSummary> { it.recommended }
                .thenByDescending { versionSortKey(it.version) },
        )
    }
    var selectedVersion by remember(versions) {
        mutableStateOf(versions.firstOrNull { it.recommended && it.compatibleWithSelectedJava }?.version
            ?: versions.firstOrNull { it.compatibleWithSelectedJava }?.version
            ?: versions.firstOrNull()?.version
            ?: "")
    }
    var serverDir by remember { mutableStateOf(defaultDir) }
    var memoryText by remember { mutableStateOf((status?.defaults?.memoryMb ?: 2048).toString()) }
    var serverPortText by remember { mutableStateOf((status?.defaults?.serverPort ?: 25565).toString()) }
    var rconPortText by remember { mutableStateOf((status?.defaults?.rconPort ?: 25575).toString()) }
    var javaPath by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val selected = versions.firstOrNull { it.version == selectedVersion }

    LaunchedEffect(Unit) {
        if (versionsState.data == null && !versionsState.loading) appState.loadPaperVersions()
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("选择 Paper 服务端版本", style = MaterialTheme.typography.titleMedium)
        Text(
            "版本目录来自 PaperMC Fill v3 实时元数据（支持 Paper 1.17+ 全部稳定版；可在服务器管理页选择预发布版与任意 build）。缺少兼容 Java 时将自动下载 Temurin 到 Aluer data/java。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            versionsState.loading && catalog == null -> LoadingState(modifier = Modifier.fillMaxWidth(), text = "正在加载 Paper 版本目录…")
            versionsState.error != null && catalog == null -> ErrorState(
                message = "加载 Paper 版本失败：${versionsState.error}",
                modifier = Modifier.fillMaxWidth(),
                onRetry = { appState.loadPaperVersions() },
            )
            else -> {
                Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Surface(
                        modifier = Modifier.weight(1.1f).fillMaxSize(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (versions.isEmpty()) {
                                Text("没有可用的 Paper 版本列表", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            versions.forEach { item ->
                                val enabled = item.compatibleWithSelectedJava
                                val isSelected = item.version == selectedVersion
                                Surface(
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled) {
                                        selectedVersion = item.version
                                        localError = null
                                    },
                                    color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                    border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("Paper ${item.version}", style = MaterialTheme.typography.titleSmall)
                                                if (item.recommended) SeverityBadge("推荐", "success")
                                                if (!item.compatibleWithSelectedJava) SeverityBadge("Java 不满足", "critical")
                                            }
                                            Text(
                                                text = buildString {
                                                    item.latestBuild?.let { append("build $it · ") }
                                                    if (item.channel.isNotBlank()) append("${item.channel} · ")
                                                    append(formatSize(item.sizeBytes))
                                                    item.javaMinimum?.let { append(" · Java ≥ $it") }
                                                    if (item.supportStatus.isNotBlank()) append(" · ${item.supportStatus}")
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (isSelected) Text("✓", color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f).fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        selected?.let { item ->
                            SectionCard(title = "已选择 Paper ${item.version}", subtitle = "将下载最新稳定 build 并校验 SHA-256") {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Build: ${item.latestBuild ?: "最新"}", style = MaterialTheme.typography.bodySmall)
                                    Text("Channel: ${item.channel.ifBlank { "-" }} · 大小 ${formatSize(item.sizeBytes)}", style = MaterialTheme.typography.bodySmall)
                                    Text("Java 最低要求: ${item.javaMinimum ?: "-"} · Paper 支持状态: ${item.supportStatus.ifBlank { "-" }}", style = MaterialTheme.typography.bodySmall)
                                    if (item.compatibleWithSelectedJava) {
                                        Text("当前 Java 运行时满足要求", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = serverDir,
                            onValueChange = { serverDir = it; localError = null },
                            label = { Text("服务端安装目录") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = { showAdvanced = !showAdvanced }) {
                            Text(if (showAdvanced) "收起高级选项" else "高级选项（内存 / 端口 / Java 路径）")
                        }
                        if (showAdvanced) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = memoryText,
                                    onValueChange = { memoryText = it.filter(Char::isDigit) },
                                    label = { Text("内存 MB") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = serverPortText,
                                    onValueChange = { serverPortText = it.filter(Char::isDigit) },
                                    label = { Text("服务器端口") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = rconPortText,
                                    onValueChange = { rconPortText = it.filter(Char::isDigit) },
                                    label = { Text("RCON 端口") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            OutlinedTextField(
                                value = javaPath,
                                onValueChange = { javaPath = it },
                                label = { Text("Java 可执行文件路径（留空使用默认）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (localError != null) {
                            Text(localError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (status != null && !status.enabled) {
                            Text(
                                "当前引擎未启用自托管功能，无法下载。",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("返回") }
            Button(
                enabled = !busy && selected != null && selected.compatibleWithSelectedJava && status?.enabled != false,
                onClick = {
                    val memory = memoryText.toIntOrNull()
                    val serverPort = serverPortText.toIntOrNull()
                    val rconPort = rconPortText.toIntOrNull()
                    when {
                        selectedVersion.isBlank() -> localError = "请选择 Paper 版本"
                        serverDir.isBlank() -> localError = "安装目录不能为空"
                        memory == null || memory < 256 -> localError = "内存至少 256 MB"
                        serverPort == null || serverPort !in 1..65535 -> localError = "服务器端口必须在 1–65535 之间"
                        rconPort == null || rconPort !in 1..65535 -> localError = "RCON 端口必须在 1–65535 之间"
                        serverPort == rconPort -> localError = "服务器端口与 RCON 端口不能相同"
                        else -> onDownload(selectedVersion, serverDir.trim(), memory, serverPort, rconPort, javaPath.trim())
                    }
                },
            ) {
                Text(if (busy) "正在提交…" else "下载并继续")
            }
        }
    }
}

private fun versionSortKey(version: String): String {
    val parts = Regex("\\d+").findAll(version).map { it.value.padStart(4, '0') }.toList()
    return parts.joinToString(".")
}

private fun installerLogs(entries: List<LogEntry>, includeMinecraft: Boolean = true): List<LogEntry> {
    val filtered = entries.filter {
        it.source == LogSources.INSTALLER || (includeMinecraft && it.source == LogSources.MINECRAFT)
    }
    return filtered.takeLast(600)
}

@Composable
private fun DownloadStep(
    appState: AppState,
    status: SetupStatus?,
    setupState: com.aluer.desktop.state.DataState<SetupStatus>,
    logs: List<LogEntry>,
    busyActions: Set<String>,
    onBack: () -> Unit,
) {
    val phase = status?.phase?.uppercase().orEmpty()
    val job = status?.activeJob
    val failed = status?.isFailed == true || setupState.error != null
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("正在下载 Paper 服务端", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (status?.paperVersion?.isNotBlank() == true) "Paper ${status.paperVersion} · ${status.serverDir}" else "安装终端实时输出",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SeverityBadge(
                text = when {
                    failed -> "下载失败"
                    phase == "EULA_PENDING" -> "下载完成，等待 EULA"
                    else -> "下载中"
                },
                severityKey = if (failed) "critical" else if (phase == "EULA_PENDING") "success" else "warning",
            )
        }
        InstallerConsole(
            entries = installerLogs(logs),
            title = "Aluer Installer · Paper ${status?.paperVersion.orEmpty()}",
            job = job,
            modifier = Modifier.weight(1f),
            height = 420.dp,
            emptyText = "正在准备下载…",
        )
        if (failed) {
            ErrorState(
                message = status?.lastError?.ifBlank { setupState.error ?: "下载失败" } ?: "下载失败",
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = onBack,
                enabled = !status?.isBusy.orFalse() && "setup-download-cancel" !in busyActions,
            ) { Text("返回选择版本") }
            if (status?.isBusy == true) {
                OutlinedButton(
                    onClick = { appState.cancelDownload() },
                    enabled = "setup-download-cancel" !in busyActions,
                ) { Text("取消下载") }
            }
            if (failed) {
                OutlinedButton(onClick = { appState.refreshSetupStatus() }) { Text("重新检查状态") }
            }
        }
    }
}

private fun Boolean?.orFalse(): Boolean = this == true

@Composable
private fun EulaStep(
    appState: AppState,
    status: SetupStatus?,
    eulaState: com.aluer.desktop.state.DataState<EulaDocument>,
    busyActions: Set<String>,
) {
    val eula = eulaState.data
    var agreed by remember { mutableStateOf(false) }
    val busy = "setup-eula-agree" in busyActions
    LaunchedEffect(Unit) {
        if (eulaState.data == null && !eulaState.loading) appState.loadEula()
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Minecraft 最终用户许可协议（EULA）", style = MaterialTheme.typography.titleMedium)
        Text(
            "同意后将自动初始化服务端并启动；选择“退出”不会写入 eula.txt、不会启动服务端，并关闭 Aluer。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            when {
                eulaState.loading && eula == null -> LoadingState(modifier = Modifier.fillMaxSize(), text = "正在获取官方 EULA 文本…")
                eulaState.error != null && eula == null -> ErrorState(
                    message = "获取 EULA 失败：${eulaState.error}",
                    modifier = Modifier.padding(16.dp),
                    onRetry = { appState.loadEula() },
                )
                eula == null -> LoadingState(modifier = Modifier.fillMaxSize(), text = "等待 EULA 文本…")
                else -> Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                    Text(
                        text = "来源: ${eula.sourceUrl.ifBlank { "https://www.minecraft.net/eula" }} · 获取时间: ${com.aluer.desktop.ui.Format.timestamp(eula.fetchedAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = eula.text.ifBlank { "（EULA 文本为空）" },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { agreed = !agreed }.padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(checked = agreed, onCheckedChange = { agreed = it })
            Text("我已阅读并同意 Minecraft EULA 的全部条款", style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    appState.declineEulaAndExit {
                        appState.shutdown()
                        exitProcess(0)
                    }
                },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("退出") }
            Button(
                onClick = { appState.agreeEula() },
                enabled = agreed && !busy && eula != null,
            ) { Text(if (busy) "正在写入 EULA…" else "同意并继续") }
        }
    }
}

@Composable
private fun ProvisionStep(
    appState: AppState,
    status: SetupStatus?,
    logs: List<LogEntry>,
    busyActions: Set<String>,
) {
    val phase = status?.phase?.uppercase().orEmpty()
    val failed = phase == "FAILED"
    val steps = listOf(
        "写入 EULA / server.properties",
        "注入 Aluer Agent 插件",
        "启动 Paper 服务端",
        "连接 RCON 接管",
        "Agent 上线",
    )
    val stepIndex = when (phase) {
        "INITIALIZING" -> 0
        "STARTING_SERVER" -> 2
        "CONNECTING_RCON" -> 3
        "READY" -> 5
        else -> if (failed) 0 else 0
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("自动初始化服务端并接管", style = MaterialTheme.typography.titleMedium)
                Text(
                    "初始化 → 注入 Aluer 监控插件 → 启动 Paper → RCON 接管 → Agent 上线",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SeverityBadge(
                text = when {
                    phase == "READY" -> "初始化完成"
                    failed -> "初始化失败"
                    phase == "CONNECTING_RCON" -> "RCON 接管中"
                    phase == "STARTING_SERVER" -> "服务端启动中"
                    else -> "初始化中"
                },
                severityKey = when {
                    phase == "READY" -> "success"
                    failed -> "critical"
                    else -> "warning"
                },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            steps.forEachIndexed { index, label ->
                val done = index < stepIndex || phase == "READY"
                val current = index == stepIndex && phase != "READY" && !failed
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    color = when {
                        done -> MaterialTheme.colorScheme.secondaryContainer
                        current -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ) {
                    Text(
                        text = (if (done) "✓ " else if (current) "● " else "○ ") + label,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (done) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        InstallerConsole(
            entries = installerLogs(logs),
            title = "Aluer Installer · 初始化与 RCON 接管",
            job = status?.activeJob,
            modifier = Modifier.weight(1f),
            height = 380.dp,
            emptyText = "正在初始化服务端…",
        )
        if (failed) {
            ErrorState(
                message = status?.lastError?.ifBlank { "初始化失败" } ?: "初始化失败",
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (failed) {
                Button(
                    onClick = { appState.retryInitialize() },
                    enabled = "setup-initialize" !in busyActions,
                ) { Text(if ("setup-initialize" in busyActions) "正在重试…" else "重试初始化") }
            }
            if (phase == "READY") {
                Button(onClick = { appState.completeOnboarding("selfhosted") }) { Text("进入控制台") }
            }
        }
    }
}

@Composable
private fun DoneStep(appState: AppState, status: SetupStatus?) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionCard(title = "自托管服务端已就绪", subtitle = "Aluer 已接管服务端并完成 Agent 插件注入") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Paper 版本：${status?.paperVersion.orEmpty().ifBlank { "-" }}", style = MaterialTheme.typography.bodyMedium)
                Text("安装目录：${status?.serverDir.orEmpty().ifBlank { "-" }}", style = MaterialTheme.typography.bodyMedium)
                Text("服务端进程：${if (status?.serverRunning == true) "运行中" else "未运行"}", style = MaterialTheme.typography.bodyMedium)
                Text("RCON 接管：${if (status?.rconConnected == true) "已连接" else "未连接"}", style = MaterialTheme.typography.bodyMedium)
                Text("Agent 插件：${if (status?.agentConnected == true) "已上线" else "已注入，待上线"}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Button(onClick = { appState.completeOnboarding("selfhosted") }) { Text("进入控制台") }
    }
}
