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
import com.aluer.desktop.data.JavaRuntime
import com.aluer.desktop.data.PlatformLoaderCatalog
import com.aluer.desktop.data.PlatformVersionCatalog
import com.aluer.desktop.data.PlatformVersionOption
import com.aluer.desktop.data.ServerPlatformOption
import com.aluer.desktop.data.SetupStatus
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DataState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ErrorState
import com.aluer.desktop.ui.JavaRuntimeSelector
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

private enum class WizardStep { WELCOME, PLATFORM, REMOTE, VERSION, DOWNLOADING, EULA, INITIALIZING, DONE }

private fun formatSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "-"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.ROOT, "%.1f MB", mb)
}

/**
 * 首次启动部署向导。
 *
 * 入口：欢迎页（部署本地服务端 / 连接已有引擎）→ 选择服务端品牌（Paper/Purpur/Folia/Leaves/Leaf/Velocity/Fabric/Forge/NeoForge）
 * → 版本与构建/加载器选择 → 黑色安装终端下载/安装器 →
 * 按平台能力展示 EULA 或自动跳过 → 初始化/Agent 注入/启动/RCON 或控制台接管 → 完成进入控制台。
 */
@Composable
fun SetupWizard(appState: AppState) {
    val setupState by appState.setupStatus.collectAsState()
    val platformsState by appState.serverPlatforms.collectAsState()
    val versionsState by appState.platformVersions.collectAsState()
    val loadersState by appState.platformLoaders.collectAsState()
    val javaRuntimesState by appState.serverJavaRuntimes.collectAsState()
    val eulaState by appState.eula.collectAsState()
    val logsState by appState.logs.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val scope = rememberCoroutineScope()

    // 进入部署向导即直接展示服务端品牌选择（入口/连接已有引擎仍可通过“返回”或“连接已有引擎”访问）
    var step by remember { mutableStateOf(WizardStep.PLATFORM) }
    var selectedPlatformId by remember { mutableStateOf("") }
    var autoHandledNoEula by remember { mutableStateOf(false) }
    val status = setupState.data
    val selectedPlatform = platformsState.data?.firstOrNull { it.id == selectedPlatformId }

    LaunchedEffect(Unit) {
        appState.startLogStreaming()
        appState.startSetupPolling()
        appState.refreshSetupStatus()
        appState.loadServerPlatforms()
    }
    DisposableEffect(Unit) {
        onDispose { appState.stopSetupPolling() }
    }

    LaunchedEffect(status?.platform) {
        if (selectedPlatformId.isBlank() && !status?.platform.isNullOrBlank()) {
            selectedPlatformId = status?.platform.orEmpty()
        }
    }

    // 由服务端状态机驱动步骤恢复/自动推进。
    LaunchedEffect(status?.phase, status?.platform, status?.gameVersion) {
        val phase = status?.phase?.uppercase().orEmpty()
        when (phase) {
            "DOWNLOADING", "INSTALLING" -> step = WizardStep.DOWNLOADING
            "EULA_PENDING" -> {
                val platformId = status?.platform?.ifBlank { selectedPlatformId }.orEmpty()
                val platformOption = platformsState.data?.firstOrNull { it.id.equals(platformId, ignoreCase = true) }
                val requiresEula = platformOption?.requiresEula
                    ?: com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platformId).requiresEula
                if (!requiresEula) {
                    // 无 EULA 平台（Velocity 等）：下载完成即自动进入初始化，不展示 EULA 页面
                    if (!autoHandledNoEula && step != WizardStep.INITIALIZING && step != WizardStep.DONE) {
                        autoHandledNoEula = true
                        step = WizardStep.INITIALIZING
                        appState.agreeEula()
                    }
                } else if (step != WizardStep.INITIALIZING && step != WizardStep.DONE) {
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
                            step = WizardStep.PLATFORM
                            appState.loadServerPlatforms()
                        },
                        onSelectRemote = { step = WizardStep.REMOTE },
                    )
                    WizardStep.PLATFORM -> PlatformStep(
                        platformsState = platformsState,
                        selectedId = selectedPlatformId,
                        status = status,
                        onSelect = { selectedPlatformId = it },
                        onBack = { step = WizardStep.WELCOME },
                        onSelectRemote = { step = WizardStep.REMOTE },
                        onRetry = { appState.loadServerPlatforms() },
                        onNext = { platform ->
                            selectedPlatformId = platform.id
                            autoHandledNoEula = false
                            step = WizardStep.VERSION
                            appState.loadPlatformVersions(platform.id, false)
                        },
                    )
                    WizardStep.REMOTE -> RemoteConnectStep(
                        appState = appState,
                        onBack = { step = WizardStep.WELCOME },
                    )
                    WizardStep.VERSION -> VersionStep(
                        appState = appState,
                        platform = selectedPlatform,
                        setupState = setupState,
                        versionsState = versionsState,
                        loadersState = loadersState,
                        javaRuntimesState = javaRuntimesState,
                        busy = "setup-download" in busyActions,
                        onBack = { step = WizardStep.PLATFORM },
                        onDownload = { platformId, gameVersion, loaderVersion, serverDir, memoryMb, serverPort, rconPort, javaPath ->
                            autoHandledNoEula = false
                            step = WizardStep.DOWNLOADING
                            appState.startSelfHostDownload(
                                version = gameVersion,
                                serverDir = serverDir,
                                memoryMb = memoryMb,
                                serverPort = serverPort,
                                rconPort = rconPort,
                                javaPath = javaPath,
                                platform = platformId,
                                loaderVersion = loaderVersion,
                            )
                        },
                    )
                    WizardStep.DOWNLOADING -> DownloadStep(
                        appState = appState,
                        status = status,
                        setupState = setupState,
                        logs = logsState.entries,
                        busyActions = busyActions,
                        platform = selectedPlatform,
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
                        platform = selectedPlatform,
                    )
                    WizardStep.DONE -> DoneStep(
                        appState = appState,
                        status = status,
                        platform = selectedPlatform,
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
        WizardStep.PLATFORM -> 0
        WizardStep.VERSION -> 1
        WizardStep.DOWNLOADING -> 2
        WizardStep.EULA -> 3
        WizardStep.INITIALIZING -> 4
        WizardStep.DONE -> 5
    }
    val labels = listOf("选择品牌", "选择版本", "下载安装", "EULA", "初始化接管", "完成")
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
                Text("Aluer ServerUtility 部署", style = MaterialTheme.typography.titleLarge)
                Text(
                    "选择服务端品牌与版本，自动下载、配置、启动并接管服务端",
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
                title = "部署本地服务端",
                subtitle = "支持 Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge；按所选品牌下载安装、配置并自动接管。",
                modifier = Modifier.weight(1f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = when {
                            status == null -> "等待引擎就绪…"
                            !status.enabled -> "当前引擎未启用自托管功能（需由桌面本地启动器启动，或设置 SERVERGUARD_SELFHOST_ENABLED=true）。"
                            status.isReady -> "检测到已部署的服务端（${status.platform} ${status.gameVersion.ifBlank { status.paperVersion }}，${status.serverDir}）。"
                            else -> "下一步选择服务端品牌（Paper / Purpur / Folia / Leaves / Leaf / Velocity / Fabric / Forge / NeoForge）。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onSelectSelfHost,
                        enabled = status?.enabled == true,
                    ) { Text(if (status?.isReady == true) "查看 / 重新部署" else "选择服务端品牌") }
                }
            }
            SectionCard(
                title = "连接已有引擎",
                subtitle = "已有远程或本机运行的 Aluer 引擎？输入地址与访问令牌即可进入控制台。",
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
                    if (status.platform.isNotBlank() && status.platform != "PAPER") append(" · ${status.platform}")
                    if (status.gameVersion.isNotBlank()) append(" · ${status.gameVersion}")
                    else if (status.paperVersion.isNotBlank()) append(" · ${status.paperVersion}")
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
private fun PlatformStep(
    platformsState: DataState<List<ServerPlatformOption>>,
    selectedId: String,
    status: SetupStatus?,
    onSelect: (String) -> Unit,
    onBack: () -> Unit,
    onSelectRemote: () -> Unit,
    onRetry: () -> Unit,
    onNext: (ServerPlatformOption) -> Unit,
) {
    val platforms = platformsState.data.orEmpty()
    val selected = platforms.firstOrNull { it.id == selectedId }
    val lockedPlatform = status?.platform?.takeIf {
        !status.phase.isBlank() && !status.phase.equals("NOT_CONFIGURED", true)
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("选择服务端品牌", style = MaterialTheme.typography.titleMedium)
                Text(
                    "选择要部署到本机的 Minecraft 服务端或跨服代理；不同品牌对应不同的插件/模组目录、配置格式与 Agent 支持。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onSelectRemote) { Text("连接已有引擎") }
        }
        when {
            platformsState.loading && platforms.isEmpty() -> LoadingState(text = "正在加载服务端平台目录…", modifier = Modifier.fillMaxWidth())
            platformsState.error != null && platforms.isEmpty() -> ErrorState(
                message = "加载平台目录失败：${platformsState.error}",
                modifier = Modifier.fillMaxWidth(),
                onRetry = onRetry,
            )
            platforms.isEmpty() -> Text(
                "未找到可用服务端平台；请确认引擎已启用自托管功能。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                platforms.chunked(2).forEach { rowItems ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        rowItems.forEach { platform ->
                            val isSelected = platform.id == selectedId
                            val enabled = lockedPlatform == null || lockedPlatform.equals(platform.id, ignoreCase = true)
                            Surface(
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled) {
                                    if (enabled) onSelect(platform.id)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = when {
                                    isSelected -> MaterialTheme.colorScheme.secondaryContainer
                                    !enabled -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(platform.displayName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        if (isSelected) Text("✓", color = MaterialTheme.colorScheme.primary)
                                        if (!enabled) SeverityBadge("已有实例", "neutral")
                                        if (platform.proxy) SeverityBadge("代理", "info")
                                    }
                                    Text(platform.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (platform.supportsRcon) SeverityBadge("RCON", "success")
                                        if (platform.supportsAgent) SeverityBadge("Agent", "info")
                                        if (platform.requiresEula) SeverityBadge("EULA", "warning")
                                        SeverityBadge(
                                            if (platform.addonKind == "mod") "mods/" else "plugins/",
                                            "neutral",
                                        )
                                        SeverityBadge(if (platform.configFormat == "toml") "velocity.toml" else "server.properties", "neutral")
                                    }
                                }
                            }
                        }
                        if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (lockedPlatform != null) {
                    Text(
                        "默认部署实例已属于 $lockedPlatform（${status?.gameVersion?.ifBlank { status?.paperVersion }.orEmpty()}），不支持原地切换平台；如需部署其他品牌，请前往“服务器”页新建实例。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("返回") }
            Button(enabled = selected != null, onClick = { selected?.let(onNext) }) {
                Text("下一步：${selected?.displayName ?: "选择品牌"} 版本")
            }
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
    platform: ServerPlatformOption?,
    setupState: DataState<SetupStatus>,
    versionsState: DataState<PlatformVersionCatalog>,
    loadersState: DataState<PlatformLoaderCatalog>,
    javaRuntimesState: DataState<List<JavaRuntime>>,
    busy: Boolean,
    onBack: () -> Unit,
    onDownload: (String, String, String, String, Int, Int, Int, String) -> Unit,
) {
    val platformId = platform?.id ?: "PAPER"
    val displayName = platform?.displayName ?: "Paper"
    val status = setupState.data
    val versionCatalog = versionsState.data?.takeIf { it.platform.isBlank() || it.platform.equals(platformId, ignoreCase = true) }
    val versions = remember(versionCatalog) {
        versionCatalog?.versions.orEmpty().sortedWith(
            compareByDescending<PlatformVersionOption> { it.recommended }
                .thenByDescending { versionSortKey(it.version) },
        )
    }
    val defaultDir = status?.defaults?.serverDir?.takeIf { it.isNotBlank() }
        ?: AluerPaths.instanceDir(AluerPaths.DEFAULT_INSTANCE_ID).toString()
    var selectedVersion by remember(platformId) { mutableStateOf("") }
    var selectedLoader by remember(platformId) { mutableStateOf("") }
    var serverDir by remember { mutableStateOf(defaultDir) }
    var memoryText by remember { mutableStateOf((status?.defaults?.memoryMb ?: 2048).toString()) }
    var serverPortText by remember { mutableStateOf((status?.defaults?.serverPort ?: 25565).toString()) }
    var rconPortText by remember { mutableStateOf((status?.defaults?.rconPort ?: 25575).toString()) }
    var javaPath by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val loaderCatalog = loadersState.data?.takeIf {
        (it.platform.isBlank() || it.platform.equals(platformId, ignoreCase = true)) && it.gameVersion == selectedVersion
    }
    val loaders = loaderCatalog?.loaders.orEmpty()
    val selectedVersionInfo = versions.firstOrNull { it.version == selectedVersion }

    LaunchedEffect(platformId) {
        appState.loadPlatformVersions(platformId, false)
        appState.detectSetupJavaRuntimes()
    }
    LaunchedEffect(versions, selectedVersion) {
        if (selectedVersion.isBlank() && versions.isNotEmpty()) {
            selectedVersion = versionCatalog?.recommendedVersion
                ?.takeIf { v -> versions.any { it.version == v } }
                ?: versions.firstOrNull { it.recommended }?.version
                ?: versions.first().version
        }
    }
    LaunchedEffect(platformId, selectedVersion) {
        if (selectedVersion.isNotBlank()) appState.loadPlatformLoaders(platformId, selectedVersion, false)
    }
    LaunchedEffect(loaderCatalog, selectedVersion, selectedLoader) {
        if (selectedVersion.isNotBlank() && loaderCatalog != null && loaders.isNotEmpty()) {
            val stillValid = loaders.any { it.id == selectedLoader }
            if (!stillValid) {
                selectedLoader = loaderCatalog.recommendedLoaderVersion?.takeIf { id -> loaders.any { it.id == id } }
                    ?: loaders.firstOrNull { it.recommended }?.id
                    ?: loaders.first().id
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("选择 $displayName 服务端版本", style = MaterialTheme.typography.titleMedium)
        Text(
            text = when {
                platform?.proxy == true -> "版本目录来自 ${displayName} 上游元数据；选择版本与构建，下载后自动初始化并进入控制台模式（无 RCON/Agent）。"
                platform?.addonKind == "mod" -> "版本目录来自 ${displayName} 上游元数据；选择 Minecraft 版本与加载器/构建，缺少兼容 Java 时自动下载托管 Temurin。"
                else -> "版本目录来自 ${displayName} 上游元数据；选择版本与构建（支持 1.17+ 全部稳定版），缺少兼容 Java 时自动下载托管 Temurin。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            versionsState.loading && versionCatalog == null -> LoadingState(modifier = Modifier.fillMaxWidth(), text = "正在加载 $displayName 版本目录…")
            versionsState.error != null && versionCatalog == null -> ErrorState(
                message = "加载 $displayName 版本失败：${versionsState.error}",
                modifier = Modifier.fillMaxWidth(),
                onRetry = { appState.loadPlatformVersions(platformId, false) },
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
                                if (versionsState.loading) {
                                    Text("正在加载 $displayName 版本列表…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    Text("没有可用的 $displayName 版本列表", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            versions.forEach { item ->
                                val isSelected = item.version == selectedVersion
                                Surface(
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                                        selectedVersion = item.version
                                        selectedLoader = ""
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
                                                Text("$displayName ${item.version}", style = MaterialTheme.typography.titleSmall)
                                                if (item.recommended) SeverityBadge("推荐", "success")
                                                if (item.prerelease) SeverityBadge("预发布", "warning")
                                            }
                                            Text(
                                                text = buildString {
                                                    item.javaMinimum?.let { append("Java ≥ $it") }
                                                    item.supportStatus?.takeIf { it.isNotBlank() }?.let {
                                                        if (isNotEmpty()) append(" · ")
                                                        append(it)
                                                    }
                                                }.ifBlank { "上游稳定版本" },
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
                        selectedVersionInfo?.let { item ->
                            SectionCard(
                                title = "已选择 $displayName ${item.version}",
                                subtitle = when (platform?.id) {
                                    "FORGE", "NEOFORGE" -> "将下载 installer 并执行 --installServer，之后使用 argfile 启动"
                                    "FABRIC" -> "将下载 Fabric server launcher JAR 与匹配的 loader"
                                    "VELOCITY" -> "将下载 Velocity 代理 JAR，无需 EULA/RCON"
                                    else -> "将下载服务端 JAR 并校验完整性"
                                },
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Java 最低要求: ${item.javaMinimum ?: loaderCatalog?.javaMinimum ?: "-"}", style = MaterialTheme.typography.bodySmall)
                                    item.supportStatus?.takeIf { it.isNotBlank() }?.let {
                                        Text("支持状态: $it", style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (loaderCatalog?.recommendedJvmFlags?.isNotEmpty() == true) {
                                        Text(
                                            "推荐 JVM 参数: ${loaderCatalog.recommendedJvmFlags.joinToString(" ").take(200)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        if (selectedVersion.isNotBlank()) {
                            Text("选择构建 / 加载器", style = MaterialTheme.typography.titleSmall)
                            when {
                                loadersState.loading && loaderCatalog == null -> Text("正在加载构建 / 加载器…", style = MaterialTheme.typography.bodySmall)
                                loadersState.error != null && loaderCatalog == null -> Text(
                                    "加载构建 / 加载器失败：${loadersState.error}",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                loaders.isEmpty() -> Text("没有可用的构建 / 加载器", style = MaterialTheme.typography.bodySmall)
                                else -> Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        loaders.take(80).forEach { loader ->
                                            val isSelected = loader.id == selectedLoader
                                            Surface(
                                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                                                    selectedLoader = loader.id
                                                    localError = null
                                                },
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Column(Modifier.weight(1f)) {
                                                        Text(
                                                            text = loader.id + if (loader.recommended) " · 推荐" else "",
                                                            style = MaterialTheme.typography.bodySmall,
                                                        )
                                                        Text(
                                                            text = buildString {
                                                                if (loader.channel.isNotBlank()) append(loader.channel)
                                                                loader.name.takeIf { it.isNotBlank() }?.let {
                                                                    if (isNotEmpty()) append(" · ")
                                                                    append(it.take(80))
                                                                }
                                                            }.ifBlank { "最新构建" },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                    if (isSelected) Text("✓", color = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                        }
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
                                    label = { Text(if (platform?.proxy == true) "代理端口" else "服务器端口") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                if (platform?.supportsRcon != false) {
                                    OutlinedTextField(
                                        value = rconPortText,
                                        onValueChange = { rconPortText = it.filter(Char::isDigit) },
                                        label = { Text("RCON 端口") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        val requiredJava = selectedVersionInfo?.javaMinimum ?: loaderCatalog?.javaMinimum
                        JavaRuntimeSelector(
                            runtimes = javaRuntimesState.data.orEmpty(),
                            selectedPath = javaPath,
                            onSelect = { javaPath = it; localError = null },
                            onRefresh = { appState.detectSetupJavaRuntimes() },
                            loading = javaRuntimesState.loading,
                            requiredMajor = requiredJava,
                        )
                        OutlinedTextField(
                            value = javaPath,
                            onValueChange = { javaPath = it; localError = null },
                            label = { Text("手动指定 Java 可执行文件路径（可选）") },
                            placeholder = { Text("留空则使用自动选择/托管 Java") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (platform?.requiresEula == false) {
                            Text(
                                "${displayName} 无需 Minecraft EULA，下载完成后将自动初始化并启动（控制台模式）。",
                                color = MaterialTheme.colorScheme.tertiary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (platform?.addonKind == "mod") {
                            Text(
                                "该平台使用 mods/ 模组目录；部署初始化时会按平台与版本注入 Aluer 原生 Agent Mod（缺失匹配产物时降级为 RCON 托管）。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            OutlinedButton(onClick = onBack) { Text("返回选择品牌") }
            Button(
                enabled = !busy && selectedVersion.isNotBlank() && status?.enabled != false,
                onClick = {
                    val memory = memoryText.toIntOrNull()
                    val serverPort = serverPortText.toIntOrNull()
                    val rconPort = if (platform?.supportsRcon == false) {
                        // 代理平台不使用 RCON；保持与后端端口校验兼容
                        val preferred = rconPortText.toIntOrNull() ?: 25575
                        if (preferred == serverPort) (if (preferred == 25575) 25574 else 25575) else preferred
                    } else {
                        rconPortText.toIntOrNull() ?: 25575
                    }
                    val minJava = selectedVersionInfo?.javaMinimum ?: loaderCatalog?.javaMinimum
                    val selectedRuntime = javaPath.trim().takeIf { it.isNotEmpty() }?.let { path ->
                        javaRuntimesState.data.orEmpty().firstOrNull { it.path == path }
                    }
                    val javaTooOld = minJava != null && selectedRuntime != null &&
                        selectedRuntime.majorVersion in 1 until minJava
                    when {
                        selectedVersion.isBlank() -> localError = "请选择 $displayName 版本"
                        serverDir.isBlank() -> localError = "安装目录不能为空"
                        memory == null || memory < 256 -> localError = "内存至少 256 MB"
                        serverPort == null || serverPort !in 1..65535 -> localError = "服务器端口必须在 1–65535 之间"
                        rconPort !in 1..65535 -> localError = "RCON 端口必须在 1–65535 之间"
                        platform?.supportsRcon != false && serverPort == rconPort -> localError = "服务器端口与 RCON 端口不能相同"
                        javaTooOld -> localError = "所选 Java ${selectedRuntime?.majorVersion} 低于 $displayName $selectedVersion 要求的 Java ≥ $minJava"
                        else -> onDownload(
                            platformId,
                            selectedVersion,
                            selectedLoader,
                            serverDir.trim(),
                            memory,
                            serverPort,
                            rconPort,
                            javaPath.trim(),
                        )
                    }
                },
            ) {
                val action = when (platform?.id) {
                    "FORGE", "NEOFORGE" -> "下载并运行安装器"
                    "VELOCITY" -> "下载并初始化代理"
                    else -> "下载并继续"
                }
                Text(if (busy) "正在提交…" else action)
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
    platform: ServerPlatformOption?,
    onBack: () -> Unit,
) {
    val phase = status?.phase?.uppercase().orEmpty()
    val job = status?.activeJob
    val failed = status?.isFailed == true || setupState.error != null
    val platformId = status?.platform?.ifBlank { platform?.id.orEmpty() }.orEmpty().ifBlank { "PAPER" }
    val displayName = platform?.displayName ?: com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platformId).displayName
    val gameVersion = status?.gameVersion?.ifBlank { status?.paperVersion.orEmpty() }.orEmpty()
    val installing = phase == "INSTALLING"
    val awaitingEula = phase == "EULA_PENDING" &&
        (platform?.requiresEula ?: com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platformId).requiresEula)
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (installing) "正在运行 $displayName 安装器" else "正在下载 $displayName 服务端",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    if (gameVersion.isNotBlank() || status?.serverDir?.isNotBlank() == true) {
                        "$displayName $gameVersion · ${status?.serverDir.orEmpty()}"
                    } else {
                        "安装终端实时输出"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SeverityBadge(
                text = when {
                    failed -> "部署失败"
                    awaitingEula -> "下载完成，等待 EULA"
                    phase == "EULA_PENDING" -> "下载完成"
                    installing -> "安装器中"
                    else -> "下载中"
                },
                severityKey = if (failed) "critical" else if (phase == "EULA_PENDING") "success" else "warning",
            )
        }
        InstallerConsole(
            entries = installerLogs(logs),
            title = "Aluer Installer · $displayName $gameVersion",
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
                ) { Text(if (installing) "取消安装" else "取消下载") }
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
    platform: ServerPlatformOption?,
) {
    val phase = status?.phase?.uppercase().orEmpty()
    val failed = phase == "FAILED"
    val platformId = status?.platform?.ifBlank { platform?.id.orEmpty() }.orEmpty().ifBlank { "PAPER" }
    val platformInfo = com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platformId)
    val displayName = platform?.displayName ?: platformInfo.displayName
    val supportsRcon = platform?.supportsRcon ?: platformInfo.supportsRcon
    val supportsAgent = platform?.supportsAgent ?: platformInfo.supportsAgent
    val steps = listOf(
        "写入配置" + if (platform?.requiresEula != false) " / EULA" else "",
        if (supportsAgent) "注入 Aluer Agent" else "准备控制台",
        "启动 $displayName 服务端",
        if (supportsRcon) "连接 RCON 接管" else "确认控制台就绪",
        if (supportsAgent) "Agent 上线" else "部署完成",
    )
    val stepIndex = when (phase) {
        "INITIALIZING" -> 0
        "STARTING_SERVER" -> 2
        "CONNECTING_RCON" -> 3
        "READY" -> 5
        else -> 0
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("自动初始化 $displayName 服务端并接管", style = MaterialTheme.typography.titleMedium)
                Text(
                    buildString {
                        append("初始化 → ")
                        if (supportsAgent) append("注入 Aluer Agent → ")
                        append("启动 $displayName → ")
                        append(if (supportsRcon) "RCON 接管" else "控制台模式就绪")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SeverityBadge(
                text = when {
                    phase == "READY" -> "部署完成"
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
private fun DoneStep(appState: AppState, status: SetupStatus?, platform: ServerPlatformOption?) {
    val platformId = status?.platform?.ifBlank { platform?.id.orEmpty() }.orEmpty().ifBlank { "PAPER" }
    val platformInfo = com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platformId)
    val displayName = platform?.displayName ?: platformInfo.displayName
    val supportsRcon = platform?.supportsRcon ?: platformInfo.supportsRcon
    val supportsAgent = platform?.supportsAgent ?: platformInfo.supportsAgent
    val gameVersion = status?.gameVersion.orEmpty().ifBlank { status?.paperVersion.orEmpty() }.ifBlank { "-" }
    val loaderVersion = status?.loaderVersion.orEmpty().ifBlank { "-" }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionCard(
            title = "$displayName 服务端已部署就绪",
            subtitle = if (supportsAgent) "Aluer 已接管服务端并完成 Agent 注入" else "Aluer 已接管服务端（控制台模式）",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("服务端品牌：${platformInfo.displayName}", style = MaterialTheme.typography.bodyMedium)
                Text("游戏版本：$gameVersion", style = MaterialTheme.typography.bodyMedium)
                Text("构建 / 加载器：$loaderVersion", style = MaterialTheme.typography.bodyMedium)
                Text("安装目录：${status?.serverDir.orEmpty().ifBlank { "-" }}", style = MaterialTheme.typography.bodyMedium)
                Text("服务端进程：${if (status?.serverRunning == true) "运行中" else "未运行"}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (supportsRcon) "RCON 接管：${if (status?.rconConnected == true) "已连接" else "未连接"}"
                    else "控制台模式：${if (status?.serverRunning == true) "已就绪" else "未运行"}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    when {
                        !supportsAgent -> "Agent：该平台为跨服入口端，不启用 Agent"
                        status?.agentConnected == true -> "Agent：已上线"
                        else -> "Agent：已注入，待上线"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Button(onClick = { appState.completeOnboarding("selfhosted") }) { Text("进入控制台") }
    }
}
