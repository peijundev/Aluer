package com.aluer.desktop.ui.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aluer.desktop.data.JavaRuntime
import com.aluer.desktop.data.PaperBuildSummary
import com.aluer.desktop.data.PaperVersionSummary
import com.aluer.desktop.data.ServerConfigEntryInfo
import com.aluer.desktop.data.ServerConfigInfo
import com.aluer.desktop.data.ServerAddonInfo
import com.aluer.desktop.data.ServerAddonsInfo
import com.aluer.desktop.data.ServerGeyserInfo
import com.aluer.desktop.data.ServerConfigSaveResult
import com.aluer.desktop.data.ServerInstanceInfo
import com.aluer.desktop.data.PlatformLoaderOption
import com.aluer.desktop.data.PlatformVersionOption
import com.aluer.protocol.server.ServerPlatform
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.DataState
import com.aluer.desktop.ui.AluerSpacing
import com.aluer.desktop.ui.ConfirmDialog
import com.aluer.desktop.ui.EmptyState
import com.aluer.desktop.ui.InlineErrorBanner
import com.aluer.desktop.ui.JavaRuntimeSelector
import com.aluer.desktop.ui.canAcceptEula
import com.aluer.desktop.ui.isEulaScrolledToBottom
import com.aluer.desktop.ui.KeyValueRow
import com.aluer.desktop.ui.LoadingState
import com.aluer.desktop.ui.LocalFilePicker
import com.aluer.desktop.ui.SectionCard
import com.aluer.desktop.ui.SeverityBadge
import com.aluer.desktop.ui.log.LogPalette
import com.aluer.desktop.ui.setup.InstallerConsole
import com.aluer.protocol.log.LogSources

/**
 * 服务器管理页：多平台实例列表、安装/版本选择、插件/模组、启停重启、实时控制台、广播与玩家原生控制。
 */
@Composable
fun ServerPage(appState: AppState) {
    val instancesState by appState.serverInstances.collectAsState()
    val selectedId by appState.selectedServerId.collectAsState()
    val playersState by appState.serverPlayers.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val lastCommand by appState.lastServerCommand.collectAsState()
    val versionsState by appState.paperVersions.collectAsState()
    val buildsState by appState.paperBuilds.collectAsState()
    val eulaState by appState.eula.collectAsState()
    val javaRuntimesState by appState.serverJavaRuntimes.collectAsState()
    val configState by appState.serverConfig.collectAsState()
    val configSaveResult by appState.serverConfigSaveResult.collectAsState()
    val addonsState by appState.serverAddons.collectAsState()
    val geyserState by appState.serverGeyser.collectAsState()
    val platformVersionsState by appState.platformVersions.collectAsState()
    val platformLoadersState by appState.platformLoaders.collectAsState()

    val payload = instancesState.data
    val instances = payload?.items.orEmpty()
    val selected = instances.firstOrNull { it.id == selectedId } ?: instances.firstOrNull()

    var confirmStop by remember { mutableStateOf<ServerInstanceInfo?>(null) }
    var confirmRestart by remember { mutableStateOf<ServerInstanceInfo?>(null) }
    var confirmDelete by remember { mutableStateOf<ServerInstanceInfo?>(null) }
    var deleteFiles by remember { mutableStateOf(false) }
    var pendingPlayerAction by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var broadcastText by remember { mutableStateOf("") }
    var commandText by remember { mutableStateOf("") }
    var showSwitchVersion by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (versionsState.data == null && !versionsState.loading) appState.loadPaperVersions(false)
    }
    LaunchedEffect(selected?.id, selected?.isInitialized, selected?.isBedrock) {
        if (selected != null && (selected.isInitialized || selected.isBedrock)) {
            appState.loadServerConfig(selected.id)
            if (!selected.isBedrock || selected.capabilities?.addonsSupported == true) {
                appState.loadServerAddons(selected.id)
            }
            if (!selected.isBedrock) {
                appState.loadServerGeyser(selected.id)
            }
        }
    }
    LaunchedEffect(selected?.id, selected?.phase) {
        // 无 EULA 平台（Velocity）下载完成后直接初始化，不展示 EULA 页面
        if (selected != null && !selected.requiresEula && selected.phase.equals("EULA_PENDING", true)) {
            appState.initializeServerInstance(selected.id)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
        ) {
            Text(
                "共 ${instances.size} 个服务端实例 · 默认：${instances.firstOrNull { it.default }?.name ?: "-"}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { appState.refreshServerInstances() }) { Text("刷新") }
            Button(onClick = { appState.openDeploymentWizard() }) { Text("新建实例") }
        }

        if (instancesState.error != null) {
            InlineErrorBanner(
                message = "加载服务端实例失败，请检查引擎连接后重试。",
                details = instancesState.error,
                onRetry = { appState.refreshServerInstances() },
            )
        }
        if (payload?.enabled == false) {
            InlineErrorBanner(message = "当前引擎未启用服务端部署功能。请从 Aluer 桌面端启动，或在服务端开启部署功能后重试。")
        }

        when {
            instances.isEmpty() && instancesState.loading -> LoadingState(text = "正在加载服务器实例…", modifier = Modifier.fillMaxWidth())
            instances.isEmpty() -> EmptyState(
                title = "还没有服务端实例",
                description = "点击“新建实例”进入部署向导：Java Edition 与 Bedrock Edition 分开入口，按系统兼容性与目标能力选择运行时和版本",
            )
            else -> Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                verticalAlignment = Alignment.Top,
            ) {
                InstanceListCard(
                    appState = appState,
                    instances = instances,
                    selectedId = selected?.id,
                    modifier = Modifier.width(280.dp).fillMaxHeight(),
                )
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                ) {
                    if (selected == null) {
                        EmptyState(title = "未选择实例", description = "从左侧选择一个实例")
                    } else if (selected.isBedrock) {
                        BedrockInstanceDetail(
                            appState = appState,
                            instance = selected,
                            commandText = commandText,
                            onCommandTextChange = { commandText = it },
                            busy = busyActions,
                            lastOutput = lastCommand?.takeIf { it.command.isNotBlank() }?.output.orEmpty(),
                            onStop = { confirmStop = selected },
                            onRestart = { confirmRestart = selected },
                            onDelete = { deleteFiles = false; confirmDelete = selected },
                        )
                    } else {
                        InstanceHeaderCard(
                            appState = appState,
                            instance = selected,
                            busy = busyActions,
                            onStop = { confirmStop = selected },
                            onRestart = { confirmRestart = selected },
                            onDelete = { deleteFiles = false; confirmDelete = selected },
                        )
                        InstallOrEulaPanel(
                            appState = appState,
                            instance = selected,
                            versionsState = versionsState,
                            buildsState = buildsState,
                            eulaState = eulaState,
                            javaRuntimesState = javaRuntimesState,
                            platformVersionsState = platformVersionsState,
                            platformLoadersState = platformLoadersState,
                            busy = busyActions,

                        )
                        if (selected.isInitialized) {
                            if (showSwitchVersion) {
                                if (selected.platform == "PAPER") {
                                    SwitchVersionPanel(
                                        appState = appState,
                                        instance = selected,
                                        versionsState = versionsState,
                                        buildsState = buildsState,
                                        javaRuntimesState = javaRuntimesState,
                                        busy = busyActions,
                                        onClose = { showSwitchVersion = false },
                                    )
                                } else {
                                    PlatformInstallPanel(
                                        appState = appState,
                                        instance = selected,
                                        versionsState = platformVersionsState,
                                        loadersState = platformLoadersState,
                                        javaRuntimesState = javaRuntimesState,
                                        busy = busyActions,
                                    )
                                    TextButton(onClick = { showSwitchVersion = false }) { Text("收起版本切换") }
                                }
                            } else {
                                val platformName = ServerPlatform.fromIdOrDefault(selected.platform).displayName
                                TextButton(onClick = { showSwitchVersion = true }) { Text("切换 $platformName 版本 / 构建") }
                            }
                            ServerConfigCard(
                                appState = appState,
                                instance = selected,
                                state = configState,
                                saveResult = configSaveResult,
                                busy = busyActions,
                            )
                            GeyserCard(
                                appState = appState,
                                instance = selected,
                                state = geyserState,
                                busy = busyActions,
                            )
                            ServerAddonsCard(
                                appState = appState,
                                instance = selected,
                                state = addonsState,
                                busy = busyActions,
                            )
                            ConsoleCard(
                                appState = appState,
                                instance = selected,
                                commandText = commandText,
                                onCommandTextChange = { commandText = it },
                                busy = busyActions,
                                lastOutput = lastCommand?.takeIf { it.command.isNotBlank() }?.output.orEmpty(),
                            )
                            BroadcastCard(
                                instance = selected,
                                text = broadcastText,
                                onTextChange = { broadcastText = it },
                                busy = "server-broadcast-${selected.id}" in busyActions,
                                onSend = {
                                    appState.broadcastServer(selected.id, broadcastText)
                                    broadcastText = ""
                                },
                            )
                            PlayersCard(
                                appState = appState,
                                instance = selected,
                                playersState = playersState,
                                busy = busyActions,
                                onAction = { player, action -> pendingPlayerAction = Triple(selected.id, player, action) },
                            )
                        }
                    }
                }
            }
        }
    }

    confirmStop?.let { instance ->
        ConfirmDialog(
            title = "停止服务器",
            message = if (instance.isBedrock) {
                "确定要停止基岩版实例 ${instance.name}（${instance.id}）吗？将向控制台发送 stop，超时后终止进程。"
            } else {
                "确定要优雅停止实例 ${instance.name}（${instance.id}）吗？服务端将执行 stop 并断开 RCON/Agent 连接。"
            },
            confirmLabel = "停止服务器",
            danger = true,
            onConfirm = {
                appState.stopServerInstance(instance.id)
                confirmStop = null
            },
            onDismiss = { confirmStop = null },
        )
    }
    confirmRestart?.let { instance ->
        ConfirmDialog(
            title = "重启服务器",
            message = if (instance.isBedrock) {
                "实例 ${instance.name} 将先停止，再按当前版本、运行时与配置重新启动。"
            } else {
                "实例 ${instance.name} 将先优雅停止，再按当前版本与配置重新启动并重新接管 RCON。"
            },
            confirmLabel = "重启服务器",
            onConfirm = {
                appState.restartServerInstance(instance.id)
                confirmRestart = null
            },
            onDismiss = { confirmRestart = null },
        )
    }
    confirmDelete?.let { instance ->
        ConfirmDialog(
            title = "删除实例",
            message = "确定删除实例 ${instance.name}（${instance.id}）？删除后无法恢复。默认只移除实例配置，不删除服务端目录。",
            confirmLabel = "删除实例",
            danger = true,
            onConfirm = {
                appState.deleteServerInstance(instance.id, deleteFiles)
                confirmDelete = null
            },
            onDismiss = { confirmDelete = null },
            extraContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Checkbox(checked = deleteFiles, onCheckedChange = { deleteFiles = it })
                    Text("同时删除实例目录（${instance.serverDir}）", style = MaterialTheme.typography.bodySmall)
                }
            },
        )
    }
    pendingPlayerAction?.let { (instanceId, player, action) ->
        val actionLabel = when (action) {
            "kick" -> "踢出"
            "ban" -> "封禁"
            "ban-ip" -> "封禁 IP"
            "pardon" -> "解封"
            "pardon-ip" -> "解除 IP 封禁"
            "op" -> "授予 OP"
            "deop" -> "移除 OP"
            "whitelist-add" -> "加入白名单"
            "whitelist-remove" -> "移出白名单"
            "kill" -> "击杀"
            else -> action
        }
        ConfirmDialog(
            title = "$actionLabel · $player",
            message = "将通过服务器 RCON/控制台执行原生命令：$actionLabel $player",
            confirmLabel = "确认执行",
            danger = action == "ban" || action == "ban-ip" || action == "kick",
            showReason = true,
            requireReason = action == "ban" || action == "ban-ip" || action == "kick",
            reasonLabel = "原因",
            onConfirm = { reason ->
                appState.runServerPlayerAction(instanceId, player, action, reason)
                pendingPlayerAction = null
            },
            onDismiss = { pendingPlayerAction = null },
        )
    }
}

@Composable
private fun InstanceListCard(
    appState: AppState,
    instances: List<ServerInstanceInfo>,
    selectedId: String?,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        title = "实例列表",
        subtitle = "${instances.size} 个实例 · 默认：${instances.firstOrNull { it.default }?.name ?: "-"}",
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            instances.forEach { instance ->
                val selected = instance.id == selectedId
                Surface(
                    modifier = Modifier.fillMaxWidth().clickable { appState.selectServerInstance(instance.id) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier.padding(AluerSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(instance.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            if (instance.default) SeverityBadge("默认", "info")
                            SeverityBadge(
                                text = when {
                                    instance.isBusy -> "任务中"
                                    instance.serverRunning -> "运行中"
                                    instance.isFailed -> "失败"
                                    instance.phase == "STOPPED" -> "已停止"
                                    else -> instance.phase
                                },
                                severityKey = when {
                                    instance.isFailed -> "critical"
                                    instance.serverRunning -> "success"
                                    instance.isBusy -> "warning"
                                    else -> "unknown"
                                },
                            )
                        }
                        Text(
                            text = if (instance.isBedrock) {
                                "BE · ${instance.bedrockTarget.ifBlank { instance.platform }} · ${instance.paperVersion.ifBlank { "未选择版本" }}"
                            } else {
                                "${instance.id} · ${instance.paperVersion.ifBlank { "未选择版本" }}${instance.paperBuild?.let { " b$it" }.orEmpty()}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (instance.isBedrock) {
                                "端口 ${instance.serverPort}" +
                                    (instance.capabilities?.rcon?.takeIf { it }?.let { " / RCON ${instance.rconPort}" } ?: "") +
                                    " · ${instance.runtimeKind.ifBlank { "NATIVE" }}"
                            } else {
                                "端口 ${instance.serverPort} / RCON ${instance.rconPort} · ${instance.memoryMb} MB"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InstanceHeaderCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    busy: Set<String>,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onDelete: () -> Unit,
) {
    SectionCard(
        title = instance.name,
        subtitle = "实例 ID：${instance.id} · 目录：${instance.serverDir}",
        actions = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!instance.default) {
                    TextButton(onClick = { appState.setDefaultServerInstance(instance.id) }) { Text("设为默认") }
                }
                val startBusy = "server-start-${instance.id}" in busy
                val stopBusy = "server-stop-${instance.id}" in busy
                val restartBusy = "server-restart-${instance.id}" in busy
                if (instance.serverRunning) {
                    Button(
                        onClick = onRestart,
                        enabled = !instance.isBusy && !restartBusy,
                    ) { Text(if (restartBusy) "重启中…" else "重启") }
                    OutlinedButton(
                        onClick = onStop,
                        enabled = !instance.isBusy && !stopBusy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(if (stopBusy) "停止中…" else "停止") }
                } else {
                    Button(
                        onClick = { appState.startServerInstance(instance.id) },
                        enabled = instance.isInitialized && !instance.isBusy && !startBusy,
                    ) { Text(if (startBusy) "启动中…" else "启动") }
                }
                TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            KeyValueRow("阶段", instance.phase)
            KeyValueRow(
                "服务端版本",
                "${ServerPlatform.fromIdOrDefault(instance.platform).displayName} " +
                    instance.gameVersion.ifBlank { instance.paperVersion }.ifBlank { "-" } +
                    instance.loaderVersion.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty(),
            )
            KeyValueRow("服务端", if (instance.serverRunning) "运行中" else "未运行")
            KeyValueRow("RCON", if (instance.rconConnected) "已连接" else "未连接")
            KeyValueRow("Agent", if (instance.agentConnected) "已连接" else "未连接")
            KeyValueRow("端口", "Game ${instance.serverPort} / RCON ${instance.rconPort}")
            KeyValueRow("内存", "${instance.memoryMb} MB")
            KeyValueRow("Java", instance.javaPath.ifBlank { "自动选择（缺少时自动下载 Temurin 到 data/java）" } + if (instance.managedJava) " [托管]" else "", mono = true)
            if (instance.jvmFlags.isNotEmpty()) {
                KeyValueRow("JVM 参数", instance.jvmFlags.joinToString(" "), mono = true)
            }
            instance.lastError?.takeIf { it.isNotBlank() }?.let { error ->
                Text("最近错误：$error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            instance.activeJob?.takeIf { it.status.equals("RUNNING", true) }?.let { job ->
                Spacer(Modifier.height(4.dp))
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
                    ) {
                        Text(if ("server-task-cancel-${instance.id}" in busy) "正在中断…" else "中断任务")
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallOrEulaPanel(
    appState: AppState,
    instance: ServerInstanceInfo,
    versionsState: DataState<com.aluer.desktop.data.PaperVersionCatalog>,
    buildsState: DataState<List<PaperBuildSummary>>,
    eulaState: DataState<com.aluer.desktop.data.EulaDocument>,
    javaRuntimesState: DataState<List<JavaRuntime>>,
    platformVersionsState: DataState<com.aluer.desktop.data.PlatformVersionCatalog>,
    platformLoadersState: DataState<com.aluer.desktop.data.PlatformLoaderCatalog>,
    busy: Set<String>,
) {
    val phase = instance.phase.uppercase()
    if (phase == "EULA_PENDING") {
        if (instance.requiresEula) EulaPanel(appState, instance, eulaState, busy)
        else LoadingState(text = "正在初始化 ${instance.platform}…", modifier = Modifier.fillMaxWidth())
        return
    }
    if (phase == "DOWNLOADING" || phase == "INSTALLING" || phase == "INITIALIZING" || phase == "STARTING_SERVER" || phase == "CONNECTING_RCON") {
        SectionCard(
            title = "安装进度 · ${instance.name}",
            subtitle = "${ServerPlatform.fromIdOrDefault(instance.platform).displayName} " +
                "${instance.gameVersion.ifBlank { instance.paperVersion }.ifBlank { "-" }} · ${instance.serverDir}",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("当前阶段：$phase · 任务：${instance.activeJob?.message ?: "-"} ${instance.activeJob?.progressPercent ?: 0}%")
                OutlinedButton(
                    enabled = "server-task-cancel-${instance.id}" !in busy,
                    onClick = { appState.interruptServerTask(instance.id) },
                ) {
                    Text(if ("server-task-cancel-${instance.id}" in busy) "正在中断…" else "中断任务")
                }
            }
        }
        return
    }
    if (instance.isInitialized) return
    if (instance.platform != "PAPER") {
        PlatformInstallPanel(
            appState = appState,
            instance = instance,
            versionsState = platformVersionsState,
            loadersState = platformLoadersState,
            javaRuntimesState = javaRuntimesState,
            busy = busy,
        )
        return
    }

    // NOT_CONFIGURED / FAILED：展示版本选择与安装参数
    var includePrereleases by remember { mutableStateOf(false) }
    var selectedVersion by remember(versionsState.data, includePrereleases) {
        val items = versionsState.data?.versions.orEmpty()
        val recommended = items.firstOrNull { it.recommended } ?: items.firstOrNull { !it.prerelease } ?: items.firstOrNull()
        mutableStateOf(instance.paperVersion.ifBlank { recommended?.version.orEmpty() })
    }
    var selectedBuildId by remember(buildsState.data) {
        val builds = buildsState.data.orEmpty()
        val recommended = builds.firstOrNull { !it.channel.equals("EXPERIMENTAL", true) } ?: builds.firstOrNull()
        mutableStateOf(recommended?.id)
    }
    var memoryText by remember { mutableStateOf(instance.memoryMb.toString()) }
    var serverPortText by remember { mutableStateOf(instance.serverPort.toString()) }
    var rconPortText by remember { mutableStateOf(instance.rconPort.toString()) }
    var javaPath by remember { mutableStateOf(instance.javaPath) }
    var installGeyser by remember(instance.id) { mutableStateOf(false) }
    var installFloodgate by remember(instance.id) { mutableStateOf(false) }
    var geyserPortText by remember { mutableStateOf("19132") }
    var localError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedVersion, includePrereleases) {
        if (selectedVersion.isNotBlank()) appState.loadPaperBuilds(selectedVersion, includePrereleases)
    }

    SectionCard(
        title = "安装 Paper 服务端",
        subtitle = "选择 Paper 1.17+ 版本与构建；缺少兼容 Java 时将自动下载 Temurin 到 Aluer data/java",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
            ) {
                Text("显示预发布版本（rc/pre）", style = MaterialTheme.typography.bodySmall)
                Switch(checked = includePrereleases, onCheckedChange = {
                    includePrereleases = it
                    appState.loadPaperVersions(it)
                })
                TextButton(onClick = { appState.loadPaperVersions(includePrereleases) }) { Text("刷新版本目录") }
            }
            if (versionsState.loading && versionsState.data == null) {
                LoadingState(text = "正在加载 Paper 版本目录…")
            } else if (versionsState.error != null && versionsState.data == null) {
                InlineErrorBanner(message = "加载版本列表失败，请检查网络后重试。", details = versionsState.error, onRetry = { appState.loadPaperVersions(includePrereleases) })
            } else {
                val versions = versionsState.data?.versions.orEmpty()
                if (versions.isEmpty()) {
                    Text("没有可用的 Paper 1.17+ 版本", style = MaterialTheme.typography.bodySmall)
                } else {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            versions.forEach { item ->
                                VersionRow(
                                    item = item,
                                    selected = item.version == selectedVersion,
                                    onClick = {
                                        selectedVersion = item.version
                                        selectedBuildId = null
                                        localError = null
                                    },
                                )
                            }
                        }
                    }
                }
                val selectedSummary = versions.firstOrNull { it.version == selectedVersion }
                selectedSummary?.let { summary ->
                    Text(
                        text = buildString {
                            append("已选择 Paper ${summary.version}")
                            summary.versionGroup?.let { append(" · 分组 $it") }
                            summary.javaMinimum?.let { append(" · Java ≥ $it") }
                            if (summary.supportStatus.isNotBlank()) append(" · 支持状态 ${summary.supportStatus}")
                            if (summary.prerelease) append(" · 预发布")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    // Java runtime 选择、检测与自动下载
                    val requiredJava = summary.javaMinimum ?: 21
                    val runtimes = javaRuntimesState.data.orEmpty()
                    val compatible = runtimes.filter { it.majorVersion >= requiredJava }
                    JavaRuntimeSelector(
                        runtimes = runtimes,
                        selectedPath = javaPath,
                        onSelect = { javaPath = it; localError = null },
                        onRefresh = { appState.refreshServerJavaRuntimes() },
                        loading = javaRuntimesState.loading,
                        requiredMajor = summary.javaMinimum,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = javaPath,
                            onValueChange = { javaPath = it; localError = null },
                            label = { Text("手动指定 Java 路径（可选）") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                val extensions = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
                                    listOf("exe")
                                } else {
                                    emptyList()
                                }
                                LocalFilePicker.chooseFile(
                                    title = "选择 Java 可执行文件",
                                    extensions = extensions,
                                    description = "Java 可执行文件",
                                    initialPath = javaPath,
                                )?.let { javaPath = it; localError = null }
                            },
                        ) { Text("选择文件…") }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                    ) {
                        Text(
                            text = if (compatible.isNotEmpty()) {
                                "可用 Java：${compatible.joinToString(", ") { "${it.majorVersion}${if (it.managed) "(托管)" else ""}" }}"
                            } else {
                                "未检测到兼容 Java $requiredJava+，将自动下载 Temurin 到 Aluer data/java"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { appState.ensureServerJava(targetJavaFeature(requiredJava)) },
                            enabled = "server-java-${targetJavaFeature(requiredJava)}" !in busy,
                        ) { Text("准备 Java ${targetJavaFeature(requiredJava)}") }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("构建（Build）", style = MaterialTheme.typography.titleSmall)
                when {
                    buildsState.loading && buildsState.data == null -> Text("正在加载构建列表…", style = MaterialTheme.typography.bodySmall)
                    buildsState.error != null -> InlineErrorBanner(
                        message = "加载构建列表失败，请检查网络后重试。",
                        details = buildsState.error,
                    )
                    else -> {
                        val builds = buildsState.data.orEmpty()
                        if (builds.isEmpty()) {
                            Text("暂无构建信息（默认使用最新稳定构建）", style = MaterialTheme.typography.bodySmall)
                        } else {
                            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp).verticalScroll(rememberScrollState())) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    builds.take(20).forEach { build ->
                                        val selected = build.id == selectedBuildId
                                        Surface(
                                            modifier = Modifier.fillMaxWidth().clickable { selectedBuildId = build.id },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                            border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text("build ${build.id}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                                                Text(build.channel.ifBlank { "STABLE" }, style = MaterialTheme.typography.labelSmall)
                                                Text("${build.sizeBytes / 1024 / 1024} MB", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                if (build.time.isNotBlank()) {
                                                    Text(build.time.take(10), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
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
                    label = { Text("游戏端口") },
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
            GeyserDeployOptions(
                platform = ServerPlatform.fromIdOrDefault(instance.platform),
                installGeyser = installGeyser,
                onInstallGeyserChange = {
                    installGeyser = it
                    if (!it) installFloodgate = false
                    localError = null
                },
                installFloodgate = installFloodgate,
                onInstallFloodgateChange = { installFloodgate = it },
                bedrockPortText = geyserPortText,
                onBedrockPortChange = { geyserPortText = it.filter(Char::isDigit); localError = null },
            )
            localError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                val downloadBusy = "server-download-${instance.id}" in busy
                Button(
                    enabled = !downloadBusy && selectedVersion.isNotBlank() && instance.enabled,
                    onClick = {
                        val memory = memoryText.toIntOrNull()
                        val sp = serverPortText.toIntOrNull()
                        val rp = rconPortText.toIntOrNull()
                        val geyserPort = geyserPortText.toIntOrNull()
                        when {
                            selectedVersion.isBlank() -> localError = "请选择 Paper 版本"
                            memory == null || memory < 128 -> localError = "内存至少 128 MB"
                            sp == null || sp !in 1..65535 -> localError = "游戏端口必须在 1–65535 之间"
                            rp == null || rp !in 1..65535 -> localError = "RCON 端口必须在 1–65535 之间"
                            sp == rp -> localError = "游戏端口与 RCON 端口不能相同"
                            installGeyser && (geyserPort == null || geyserPort !in 1..65535) -> localError = "Geyser Bedrock 端口必须在 1–65535 之间"
                            installGeyser && geyserPort == sp -> localError = "Geyser Bedrock 端口不能与游戏端口相同"
                            installGeyser && geyserPort == rp -> localError = "Geyser Bedrock 端口不能与 RCON 端口相同"
                            else -> {
                                localError = null
                                appState.downloadToServerInstance(
                                    instance.id,
                                    selectedVersion,
                                    selectedBuildId,
                                    memory,
                                    sp,
                                    rp,
                                    javaPath.trim().ifBlank { null },
                                    installGeyser = installGeyser,
                                    installFloodgate = installGeyser && installFloodgate,
                                    geyserBedrockPort = if (installGeyser) geyserPort else null,
                                )
                            }
                        }
                    },
                ) { Text(if (downloadBusy) "正在提交…" else "下载并安装 Paper ${selectedVersion.ifBlank { "" }}") }
                if (instance.isFailed && instance.eulaAcceptedAt != null) {
                    OutlinedButton(
                        onClick = { appState.initializeServerInstance(instance.id) },
                        enabled = !instance.isBusy,
                    ) { Text("重试初始化") }
                }
                Text(
                    "初始化会自动写入 eula.txt（需同意 EULA）、server.properties（RCON）、注入 Agent 插件并接管 RCON",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VersionRow(item: PaperVersionSummary, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.secondary) else null,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Paper ${item.version}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            if (item.recommended) SeverityBadge("推荐", "success")
            if (item.prerelease) SeverityBadge("预发布", "warning")
            item.javaMinimum?.let { Text("Java ≥ $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item.latestBuild?.let { Text("build $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (item.supportStatus.isNotBlank()) {
                Text(item.supportStatus, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun EulaPanel(
    appState: AppState,
    instance: ServerInstanceInfo,
    eulaState: DataState<com.aluer.desktop.data.EulaDocument>,
    busy: Set<String>,
) {
    val preserved = instance.eulaAcceptedAt != null
    val eula = eulaState.data
    val eulaText = eula?.text.orEmpty()
    val hasText = eulaText.isNotBlank()
    var agreed by remember(instance.id, eulaText) { mutableStateOf(false) }
    var reachedBottom by remember(instance.id, eulaText) { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val busyAgree = "server-eula-agree-${instance.id}" in busy
    val atBottom = isEulaScrolledToBottom(scrollState.value, scrollState.maxValue)
    val readyToAgree = canAcceptEula(eulaText, reachedBottom)
    val canAgree = readyToAgree && agreed && !busyAgree && eula != null

    LaunchedEffect(instance.id) { appState.loadEula() }
    LaunchedEffect(eulaText) {
        scrollState.scrollTo(0)
        if (hasText && atBottom) reachedBottom = true
    }
    LaunchedEffect(scrollState.value, scrollState.maxValue, eulaText) {
        if (canAcceptEula(eulaText, reachedBottom = atBottom)) reachedBottom = true
    }

    SectionCard(
        title = "Minecraft EULA · ${instance.name}",
        subtitle = if (preserved) "该实例此前已同意 EULA（版本切换保留）；继续即可重新初始化服务端"
        else "在继续初始化前，请完整阅读以下协议；滚动至文档底部并勾选同意后，才会写入 eula.txt 并启动初始化。",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!preserved) {
                when {
                    eulaState.loading && eula == null -> LoadingState(text = "正在获取官方 EULA…")
                    eulaState.error != null && eula == null -> InlineErrorBanner(
                        message = "获取 EULA 失败，请检查网络后重试。",
                        details = eulaState.error,
                        onRetry = { appState.loadEula() },
                    )
                    eula != null -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth().height(300.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            "MINECRAFT END USER LICENSE AGREEMENT",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = 0.5.sp),
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            "官方文档来源：${eula.sourceUrl.ifBlank { "https://www.minecraft.net/eula" }}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    SeverityBadge(
                                        text = when {
                                            !hasText -> "文本为空"
                                            reachedBottom -> "已阅读至底部"
                                            else -> "请阅读至底部"
                                        },
                                        severityKey = if (reachedBottom) "success" else "warning",
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                if (hasText) {
                                    Text(
                                        text = eulaText,
                                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .verticalScroll(scrollState)
                                            .padding(horizontal = 18.dp, vertical = 14.dp),
                                    )
                                } else {
                                    Text(
                                        "当前 EULA 文本为空，无法确认已完整阅读。请重新获取协议文本后再继续。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(18.dp),
                                    )
                                }
                            }
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = if (readyToAgree) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                if (readyToAgree) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.outlineVariant,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = agreed,
                                    onCheckedChange = { agreed = it },
                                    enabled = readyToAgree && !busyAgree,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "我已完整阅读并同意 Minecraft EULA 的全部条款",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (readyToAgree) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        when {
                                            !hasText -> "协议文本不可用，无法确认阅读。"
                                            !reachedBottom -> "请先将协议全文滚动至最底部，之后才能勾选同意。"
                                            else -> "已到达文档底部；同意后 Aluer 会写入 eula.txt 并继续初始化。"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (readyToAgree) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                    Button(
                        onClick = { appState.agreeServerEula(instance.id) },
                        enabled = canAgree,
                    ) { Text(if (busyAgree) "正在提交…" else "同意并继续") }
                    OutlinedButton(onClick = { appState.declineServerEula(instance.id) }) { Text("暂不接受（退出）") }
                }
            } else {
                Button(
                    onClick = { appState.agreeServerEula(instance.id) },
                    enabled = !busyAgree,
                ) { Text(if (busyAgree) "正在继续…" else "继续初始化（沿用已同意 EULA）") }
            }
        }
    }
}

@Composable
private fun SwitchVersionPanel(
    appState: AppState,
    instance: ServerInstanceInfo,
    versionsState: DataState<com.aluer.desktop.data.PaperVersionCatalog>,
    buildsState: DataState<List<PaperBuildSummary>>,
    javaRuntimesState: DataState<List<JavaRuntime>>,
    busy: Set<String>,
    onClose: () -> Unit,
) {
    var includePrereleases by remember { mutableStateOf(false) }
    val versions = versionsState.data?.versions.orEmpty()
    var selectedVersion by remember(versionsState.data) {
        mutableStateOf(versions.firstOrNull { it.version == instance.paperVersion }?.version ?: versions.firstOrNull()?.version.orEmpty())
    }
    var selectedBuildId by remember(buildsState.data) {
        mutableStateOf(buildsState.data.orEmpty().firstOrNull { !it.channel.equals("EXPERIMENTAL", true) }?.id)
    }
    var localError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedVersion, includePrereleases) {
        if (selectedVersion.isNotBlank()) appState.loadPaperBuilds(selectedVersion, includePrereleases)
    }
    SectionCard(
        title = "切换 Paper 版本",
        subtitle = "营业中实例会先优雅停止；保留世界、插件、server.properties 与已同意 EULA；失败自动回滚到原版本",
        actions = { TextButton(onClick = onClose) { Text("关闭") } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("显示预发布", style = MaterialTheme.typography.bodySmall)
                Switch(checked = includePrereleases, onCheckedChange = {
                    includePrereleases = it
                    appState.loadPaperVersions(it)
                })
                TextButton(onClick = { appState.loadPaperVersions(includePrereleases) }) { Text("刷新版本") }
            }
            if (versions.isEmpty()) {
                Text("版本目录加载中或无可用版本", style = MaterialTheme.typography.bodySmall)
            } else {
                Box(modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        versions.forEach { item ->
                            VersionRow(item = item, selected = item.version == selectedVersion, onClick = {
                                selectedVersion = item.version
                                selectedBuildId = null
                                localError = null
                            })
                        }
                    }
                }
                val builds = buildsState.data.orEmpty()
                if (builds.isNotEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().heightIn(max = 100.dp).verticalScroll(rememberScrollState())) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            builds.take(15).forEach { build ->
                                val selected = build.id == selectedBuildId
                                Surface(
                                    modifier = Modifier.fillMaxWidth().clickable { selectedBuildId = build.id },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                ) {
                                    Text(
                                        "build ${build.id} · ${build.channel.ifBlank { "STABLE" }} · ${build.sizeBytes / 1024 / 1024} MB",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            localError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val switchBusy = "server-version-${instance.id}" in busy
                Button(
                    enabled = !switchBusy && selectedVersion.isNotBlank(),
                    onClick = {
                        if (selectedVersion.isBlank()) localError = "请选择 Paper 版本" else {
                            localError = null
                            appState.switchServerVersion(
                                instance.id,
                                selectedVersion,
                                selectedBuildId,
                                instance.memoryMb,
                                instance.serverPort,
                                instance.rconPort,
                                instance.javaPath.trim().ifBlank { null },
                            )
                        }
                    },
                ) { Text(if (switchBusy) "正在提交…" else "下载并切换版本") }
                Text("当前：${instance.paperVersion.ifBlank { "-" }} build ${instance.paperBuild ?: "-"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ConsoleCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    busy: Set<String>,
    lastOutput: String,
) {
    // 仅控制台卡片订阅日志流，避免整个服务器页随每批日志重组
    val logsState by appState.logs.collectAsState()
    val entries = remember(logsState.entries, instance.id) {
        val all = logsState.entries
        val matched = ArrayList<com.aluer.protocol.log.LogEntry>(800)
        // 反向扫描：只取最近 800 条匹配日志，遇到足够数量即停止
        for (index in all.indices.reversed()) {
            val entry = all[index]
            if (entry.fields["instanceId"] == instance.id &&
                (entry.source == LogSources.MINECRAFT || entry.source == LogSources.INSTALLER)
            ) {
                matched.add(entry)
                if (matched.size >= 800) break
            }
        }
        matched.reverse()
        matched
    }
    SectionCard(
        title = "服务器控制台 · ${instance.name}",
        subtitle = if (instance.isBedrock) {
            "实时输出目标进程日志；命令通过 stdin 控制台执行（${instance.bedrockTarget.ifBlank { instance.platform }}）"
        } else {
            "实时输出 Paper 日志；输入原生命令（list / tps / say / save-all / whitelist ...）"
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            InstallerConsole(
                entries = entries,
                title = "Minecraft Console · ${instance.id}",
                job = instance.activeJob,
                height = 320.dp,
                emptyText = if (instance.serverRunning) "等待服务端输出…（也包含本实例安装/控制台日志）" else "服务端未运行",
            )
            lastOutput.takeIf { it.isNotBlank() }?.let { output ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = LogPalette.consoleBackground,
                    border = BorderStroke(1.dp, LogPalette.consoleBorder),
                ) {
                    Text(
                        text = output.take(4000),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = LogPalette.defaultText,
                        modifier = Modifier.padding(AluerSpacing.sm),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = commandText,
                    onValueChange = onCommandTextChange,
                    modifier = Modifier.weight(1f),
                    label = { Text("控制台命令") },
                    placeholder = { Text("例如：list / tps / say 欢迎来到服务器 / whitelist list") },
                    singleLine = true,
                )
                val sendBusy = "server-command-${instance.id}" in busy
                Button(
                    enabled = !sendBusy && commandText.isNotBlank() && instance.serverRunning,
                    onClick = {
                        appState.sendServerCommand(instance.id, commandText)
                        onCommandTextChange("")
                    },
                ) { Text(if (sendBusy) "执行中…" else "发送") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("快捷：", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val quickCommands = if (instance.isBedrock && instance.proxy) {
                    listOf("help", "list", "greload", "maintenance status")
                } else if (instance.isBedrock) {
                    listOf("list", "save", "say 欢迎", "whitelist list")
                } else {
                    listOf("list", "tps", "save-all", "whitelist list", "plugins")
                }
                quickCommands.forEach { cmd ->
                    TextButton(
                        enabled = instance.serverRunning && "server-command-${instance.id}" !in busy,
                        onClick = { appState.sendServerCommand(instance.id, cmd) },
                    ) { Text(cmd, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }
}

@Composable
internal fun BroadcastCard(
    instance: ServerInstanceInfo,
    text: String,
    onTextChange: (String) -> Unit,
    busy: Boolean,
    onSend: () -> Unit,
) {
    SectionCard(
        title = "服务器广播",
        subtitle = "以服务器身份（say）向全部在线玩家广播消息",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.weight(1f),
                label = { Text("广播内容") },
                placeholder = { Text("将从服务器控制台以 [Server] 身份发送") },
                singleLine = true,
            )
            Button(
                enabled = !busy && text.isNotBlank() && instance.serverRunning,
                onClick = onSend,
            ) { Text(if (busy) "广播中…" else "广播") }
        }
    }
}

@Composable
private fun PlayersCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    playersState: DataState<com.aluer.desktop.data.ServerPlayersInfo>,
    busy: Set<String>,
    onAction: (String, String) -> Unit,
) {
    SectionCard(
        title = "在线玩家与原生控制",
        subtitle = "通过 RCON 执行 list / kick / ban / pardon / op / deop / whitelist 等 MC 原生命令",
        actions = {
            TextButton(
                enabled = instance.serverRunning,
                onClick = { appState.refreshServerPlayers() },
            ) { Text("刷新玩家") }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("白名单：", style = MaterialTheme.typography.bodySmall)
                listOf("on" to "开启", "off" to "关闭", "list" to "查看").forEach { (action, label) ->
                    OutlinedButton(
                        enabled = instance.serverRunning && "server-whitelist-$action" !in busy,
                        onClick = { appState.whitelistServer(instance.id, action) },
                    ) { Text(label) }
                }
            }
            val players = playersState.data
            when {
                !instance.serverRunning -> Text("服务端未运行", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                players == null && playersState.loading -> LoadingState(text = "正在查询在线玩家…")
                players == null && playersState.error != null -> InlineErrorBanner(message = "查询在线玩家失败。", details = playersState.error, onRetry = { appState.refreshServerPlayers() })
                players != null && !players.available -> Text(
                    text = "无法解析 list 输出${if (players.raw.isNotBlank()) "：${players.raw.take(200)}" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                players != null -> {
                    Text(
                        "在线 ${players.count}/${players.max}：${players.players.joinToString(", ").ifBlank { "无" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    players.players.forEach { player ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(player, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                listOf(
                                    "kick" to "踢出",
                                    "ban" to "封禁",
                                    "pardon" to "解封",
                                    "op" to "OP",
                                    "deop" to "DEOP",
                                    "whitelist-add" to "白名单+",
                                    "whitelist-remove" to "白名单-",
                                ).forEach { (action, label) ->
                                    TextButton(
                                        enabled = "server-player-$action-$player" !in busy,
                                        onClick = { onAction(player, action) },
                                    ) { Text(label, style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }
                    }
                    if (players.players.isEmpty()) {
                        Text("当前没有在线玩家", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerConfigCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    state: DataState<ServerConfigInfo>,
    saveResult: ServerConfigSaveResult?,
    busy: Set<String>,
) {
    val config = state.data?.takeIf { it.instanceId == instance.id }
    var draft by remember(instance.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var iconPath by remember(instance.id) { mutableStateOf("") }
    var showCustom by remember(instance.id) { mutableStateOf(false) }
    LaunchedEffect(config) {
        if (config != null) {
            draft = config.entries.associate { it.key to it.value }
        }
    }

    SectionCard(
        title = "服务器配置（server.properties）",
        subtitle = "MOTD / 服务器图标 / 正版验证 / 难度与玩法 / 网络参数；保存后多数设置需重启服务端生效",
    ) {
        when {
            config == null && state.loading -> LoadingState(text = "正在读取 server.properties…", modifier = Modifier.fillMaxWidth())
            config == null && state.error != null -> InlineErrorBanner(
                message = "读取服务器配置失败，请重试。",
                details = state.error,
                onRetry = { appState.loadServerConfig(instance.id) },
            )
            config == null -> EmptyState(title = "暂无服务器配置", description = "初始化实例后可编辑 server.properties")
            else -> Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(AluerSpacing.md),
            ) {
                // 服务器图标
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
                ) {
                    if (config.icon.present) {
                        val bitmap = remember(config.icon.dataUrl) { decodeServerIcon(config.icon.dataUrl) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = "服务器图标",
                                modifier = Modifier.size(64.dp),
                            )
                        } else {
                            Box(
                                modifier = Modifier.size(64.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center,
                            ) { Text("无效图标", style = MaterialTheme.typography.labelSmall) }
                        }
                    } else {
                        Box(
                            modifier = Modifier.size(64.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center,
                        ) { Text("无图标", style = MaterialTheme.typography.labelSmall) }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("服务器图标（server-icon.png）", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Minecraft 要求 64×64 PNG，最大 512 KB；上传/删除后运行中服务器需重启生效",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                        ) {
                            OutlinedTextField(
                                value = iconPath,
                                onValueChange = { iconPath = it },
                                modifier = Modifier.weight(1f),
                                label = { Text("本地 PNG 文件路径") },
                                singleLine = true,
                            )
                            OutlinedButton(
                                onClick = {
                                    LocalFilePicker.chooseFile(
                                        title = "选择服务器图标",
                                        extensions = listOf("png"),
                                        description = "PNG 图片",
                                        initialPath = iconPath,
                                    )?.let { iconPath = it }
                                },
                            ) { Text("选择文件…") }
                            OutlinedButton(
                                enabled = iconPath.isNotBlank() && "server-icon-upload-${instance.id}" !in busy,
                                onClick = { appState.uploadServerIcon(instance.id, iconPath) },
                            ) { Text(if ("server-icon-upload-${instance.id}" in busy) "上传中…" else "上传图标") }
                            if (config.icon.present) {
                                TextButton(
                                    enabled = "server-icon-delete-${instance.id}" !in busy,
                                    onClick = { appState.deleteServerIcon(instance.id) },
                                ) { Text("删除图标") }
                            }
                        }
                    }
                }

                val result = saveResult?.takeIf { it.config.instanceId == instance.id && it.config.instanceId.isNotBlank() }
                if (result != null) {
                    val message = when {
                        result.changedKeys.isEmpty() -> "配置未变化"
                        result.restarting -> "已保存配置，正在重启服务端使配置生效"
                        result.restartRequired -> "已保存配置；服务端正在运行，需要重启后生效（可点击“保存并重启生效”）"
                        else -> "已保存配置，将在下次启动服务端时生效"
                    }
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result.restartRequired || result.restarting) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    )
                }

                val grouped = remember(config.entries) { config.entries.groupBy { it.group } }
                val orderedGroups = remember(grouped) {
                    val groupOrder = listOf("basic", "world", "network", "custom")
                    grouped.keys.sortedBy { key -> groupOrder.indexOf(key).let { if (it < 0) 99 else it } }
                }
                for (groupKey in orderedGroups) {
                    val entries = grouped[groupKey].orEmpty()
                    if (entries.isEmpty()) continue
                    if (groupKey == "custom" && !showCustom) continue
                    HorizontalDivider()
                    Text(
                        entries.first().groupTitle.ifBlank { groupKey },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    entries.forEach { entry ->
                        ConfigEntryField(
                            entry = entry,
                            value = draft[entry.key] ?: entry.value,
                            onChange = { newValue -> draft = draft + (entry.key to newValue) },
                        )
                    }
                }
                if (grouped.containsKey("custom")) {
                    val count = grouped["custom"].orEmpty().size
                    TextButton(onClick = { showCustom = !showCustom }) {
                        Text(if (showCustom) "收起其他属性" else "展开其他属性（$count）")
                    }
                }

                val changed = config.entries.mapNotNull { entry ->
                    val current = draft[entry.key] ?: entry.value
                    if (current != entry.value) entry.key to current else null
                }.toMap()
                val saving = "server-config-save-${instance.id}" in busy
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Button(
                        enabled = changed.isNotEmpty() && !saving,
                        onClick = { appState.saveServerConfig(instance.id, changed, restart = false) },
                    ) { Text(if (saving) "保存中…" else if (changed.isEmpty()) "保存配置" else "保存配置（${changed.size} 项）") }
                    if (instance.serverRunning) {
                        OutlinedButton(
                            enabled = changed.isNotEmpty() && !saving,
                            onClick = { appState.saveServerConfig(instance.id, changed, restart = true) },
                        ) { Text("保存并重启生效") }
                    }
                    TextButton(
                        enabled = changed.isNotEmpty() && !saving,
                        onClick = { draft = config.entries.associate { it.key to it.value } },
                    ) { Text("重置未保存更改") }
                    TextButton(
                        enabled = !saving,
                        onClick = { appState.loadServerConfig(instance.id) },
                    ) { Text("重新加载") }
                }
            }
        }
    }
}

@Composable
private fun ConfigEntryField(
    entry: ServerConfigEntryInfo,
    value: String,
    onChange: (String) -> Unit,
) {
    when (entry.type) {
        "boolean" -> Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.label, style = MaterialTheme.typography.bodyMedium)
                if (entry.description.isNotBlank()) {
                    Text(entry.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Switch(checked = value.equals("true", ignoreCase = true), onCheckedChange = { onChange(it.toString()) })
        }
        "enum" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.label, style = MaterialTheme.typography.bodyMedium)
            var expanded by remember(entry.key) { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { expanded = true }) {
                    Text(value.ifBlank { entry.options.firstOrNull().orEmpty().ifBlank { "请选择" } })
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    entry.options.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option) },
                            onClick = {
                                expanded = false
                                onChange(option)
                            },
                        )
                    }
                }
            }
            if (entry.description.isNotBlank()) {
                Text(entry.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.label, style = MaterialTheme.typography.bodyMedium)
            val rangeHint = if (entry.minValue != null || entry.maxValue != null) {
                "取值范围 ${entry.minValue ?: "-"}..${entry.maxValue ?: "-"}"
            } else ""
            OutlinedTextField(
                value = value,
                onValueChange = { newValue ->
                    val allowed = entry.type != "int" || Regex("^-?\\d*$").matches(newValue)
                    if (allowed) onChange(newValue)
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = entry.key != "motd",
                maxLines = if (entry.key == "motd") 6 else 1,
                supportingText = {
                    val hint = listOf(entry.description, rangeHint).filter { it.isNotBlank() }.joinToString(" · ")
                    if (hint.isNotBlank()) Text(hint)
                },
            )
        }
    }
}

private fun decodeServerIcon(dataUrl: String): ImageBitmap? {
    if (dataUrl.isBlank()) return null
    return runCatching {
        val encoded = if (dataUrl.contains("base64,")) dataUrl.substringAfter("base64,") else dataUrl
        val bytes = java.util.Base64.getDecoder().decode(encoded)
        org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()
}

@Composable
private fun GeyserDeployOptions(
    platform: ServerPlatform,
    installGeyser: Boolean,
    onInstallGeyserChange: (Boolean) -> Unit,
    installFloodgate: Boolean,
    onInstallFloodgateChange: (Boolean) -> Unit,
    bedrockPortText: String,
    onBedrockPortChange: (String) -> Unit,
) {
    if (!platform.supportsGeyser) {
        Text(
            "${platform.displayName} 上游没有 Geyser/Floodgate 产物，无法安装基岩版互通。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(checked = installGeyser, onCheckedChange = onInstallGeyserChange)
            Column {
                Text("安装 Geyser（基岩版互通）", style = MaterialTheme.typography.titleSmall)
                Text(
                    "下载匹配版本的 Geyser 并自动配置 Bedrock 端口、Java 地址/端口与 auth-type",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (installGeyser) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = installFloodgate && platform.supportsFloodgate,
                    enabled = platform.supportsFloodgate,
                    onCheckedChange = { onInstallFloodgateChange(it && platform.supportsFloodgate) },
                )
                Text(
                    if (platform.supportsFloodgate) "同时安装 Floodgate（正版服允许基岩玩家加入）"
                    else "${platform.displayName} 当前不支持 Floodgate",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedTextField(
                value = bedrockPortText,
                onValueChange = onBedrockPortChange,
                label = { Text("Geyser Bedrock 端口") },
                supportingText = {
                    Text(
                        if (installFloodgate && platform.supportsFloodgate) "将自动设置 auth-type=floodgate"
                        else "将按服务器正版验证设置自动写入 auth-type",
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun GeyserCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    state: DataState<ServerGeyserInfo>,
    busy: Set<String>,
) {
    val platform = ServerPlatform.fromIdOrDefault(instance.platform)
    val data = state.data?.takeIf { it.instanceId == instance.id }
    val installing = "server-geyser-install-${instance.id}" in busy || data?.installing == true
    val removing = "server-geyser-remove-${instance.id}" in busy
    var localError by remember(instance.id) { mutableStateOf<String?>(null) }
    var floodgate by remember(instance.id, data?.floodgateInstalled, data?.configPath) {
        mutableStateOf(data?.floodgateInstalled ?: false)
    }
    var portText by remember(instance.id, data?.configPath, data?.bedrockPort) {
        mutableStateOf((data?.bedrockPort ?: 19132).toString())
    }
    var restart by remember(instance.id, instance.serverRunning) { mutableStateOf(instance.serverRunning) }
    var confirmRemove by remember { mutableStateOf(false) }
    var removeConfig by remember { mutableStateOf(false) }

    SectionCard(
        title = "基岩版互通（Geyser / Floodgate）",
        subtitle = "自动下载匹配构建并写入 Bedrock/Java/auth-type 配置；保留 config.yml 其他自定义项",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                state.error != null && data == null -> InlineErrorBanner(
                    message = "读取 Geyser 状态失败，请重试。",
                    details = state.error,
                    onRetry = { appState.loadServerGeyser(instance.id) },
                )
                data == null -> LoadingState(text = "正在读取 Geyser 状态…")
                !data.supported -> Text(
                    data.unsupportedReason ?: "${platform.displayName} 不支持 Geyser/Floodgate",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    Text(
                        "Geyser: " + when {
                            data.geyserInstalled -> "已安装 ${data.geyserVersion.ifBlank { data.geyserFile }}"
                            data.geyserAvailable -> "未安装（可安装）"
                            else -> "当前不可安装"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!data.geyserInstalled && !data.geyserAvailable && !data.geyserUnavailableReason.isNullOrBlank()) {
                        Text(
                            "Geyser 解析失败：${data.geyserUnavailableReason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        "Floodgate: " + when {
                            !data.floodgateSupported -> "当前平台不支持"
                            data.floodgateInstalled -> "已安装 ${data.floodgateVersion.ifBlank { data.floodgateFile }}"
                            data.floodgateAvailable -> "未安装（可安装）"
                            else -> "当前不可用${data.floodgateUnavailableReason?.let { "：$it" }.orEmpty()}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (data.fabricApiRequired) {
                        Text(
                            "Fabric API: ${if (data.fabricApiInstalled) "已安装" else "缺失（安装 Geyser 时将自动下载匹配版本）"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "Bedrock 端口 ${data.bedrockPort} · Java 端口 ${data.javaPort.takeIf { it > 0 } ?: "-"} · " +
                            "auth-type ${data.authType.ifBlank { "-" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (data.configPath.isNotBlank()) {
                        Text(
                            "配置：${data.configPath}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    data.warnings.forEach { warning ->
                        Text("提示：$warning", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    if (installing) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "安装中 ${data.installProgressPercent}% · ${data.installMessage.ifBlank { "正在安装…" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                enabled = !removing && "server-geyser-cancel-${instance.id}" !in busy,
                                onClick = { appState.interruptServerGeyser(instance.id) },
                            ) { Text(if ("server-geyser-cancel-${instance.id}" in busy) "正在中断…" else "中断安装") }
                        }
                    } else if (!data.installError.isNullOrBlank()) {
                        Text(
                            "最近一次安装失败：${data.installError}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (data.geyserAvailable) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(
                                checked = floodgate && data.floodgateSupported && data.floodgateAvailable,
                                enabled = !installing && !removing && data.floodgateSupported && data.floodgateAvailable,
                                onCheckedChange = { floodgate = it && data.floodgateSupported && data.floodgateAvailable },
                            )
                            Text(
                                when {
                                    !data.floodgateSupported -> "当前平台不支持 Floodgate"
                                    !data.floodgateAvailable -> "Floodgate 当前不可用${data.floodgateUnavailableReason?.let { "：$it" }.orEmpty()}"
                                    data.floodgateInstalled -> "保留 / 更新 Floodgate（auth-type=floodgate）"
                                    else -> "同时安装 Floodgate（正版服允许基岩玩家加入）"
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = portText,
                                onValueChange = { portText = it.filter(Char::isDigit); localError = null },
                                label = { Text("Geyser Bedrock 端口") },
                                singleLine = true,
                                enabled = !installing && !removing,
                                modifier = Modifier.weight(1f),
                            )
                            if (instance.serverRunning) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = restart, onCheckedChange = { restart = it; localError = null }, enabled = !installing)
                                    Text("安装后自动重启", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (instance.serverRunning && !restart) {
                            Text(
                                "服务端正在运行：请勾选“安装后自动重启”，或先停止服务端再安装。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        localError?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                enabled = !installing && !removing && !instance.isBusy &&
                                    (!instance.serverRunning || restart),
                                onClick = {
                                    val port = portText.toIntOrNull()
                                    when {
                                        port == null || port !in 1..65535 -> localError = "Bedrock 端口必须在 1–65535 之间"
                                        port == instance.serverPort -> localError = "Bedrock 端口不能与服务器端口相同"
                                        platform.supportsRcon && port == instance.rconPort -> localError = "Bedrock 端口不能与 RCON 端口相同"
                                        instance.serverRunning && !restart -> localError = "服务端正在运行，请勾选自动重启或先停止服务端"
                                        else -> {
                                            localError = null
                                            appState.installServerGeyser(
                                                id = instance.id,
                                                floodgate = floodgate && data.floodgateSupported && data.floodgateAvailable,
                                                bedrockPort = port,
                                                restart = restart && instance.serverRunning,
                                            )
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    when {
                                        installing -> "正在安装 ${data.installProgressPercent}%"
                                        data.geyserInstalled -> "更新 / 重新配置 Geyser"
                                        floodgate && data.floodgateSupported && data.floodgateAvailable -> "安装 Geyser + Floodgate"
                                        else -> "安装 Geyser"
                                    },
                                )
                            }
                            OutlinedButton(
                                enabled = !installing && !removing,
                                onClick = { appState.loadServerGeyser(instance.id) },
                            ) { Text("刷新状态") }
                            if (data.geyserInstalled || data.floodgateInstalled) {
                                TextButton(
                                    enabled = !installing && !removing && !instance.serverRunning,
                                    onClick = { removeConfig = false; confirmRemove = true },
                                ) { Text("卸载") }
                            }
                        }
                    } else {
                        OutlinedButton(onClick = { appState.loadServerGeyser(instance.id) }) { Text("重新解析 / 刷新状态") }
                    }
                }
            }
        }
    }

    if (confirmRemove) {
        ConfirmDialog(
            title = "卸载 Geyser / Floodgate",
            message = "将删除实例中的 Geyser 与 Floodgate JAR；默认保留配置目录以便重新安装。",
            confirmLabel = "卸载",
            danger = true,
            extraContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
                ) {
                    Checkbox(checked = removeConfig, onCheckedChange = { removeConfig = it })
                    Text("同时删除 Geyser / Floodgate 配置目录", style = MaterialTheme.typography.bodySmall)
                }
            },
            onConfirm = {
                appState.uninstallServerGeyser(instance.id, removeConfig)
                confirmRemove = false
            },
            onDismiss = { confirmRemove = false },
        )
    }
}

@Composable
private fun PlatformInstallPanel(
    appState: AppState,
    instance: ServerInstanceInfo,
    versionsState: DataState<com.aluer.desktop.data.PlatformVersionCatalog>,
    loadersState: DataState<com.aluer.desktop.data.PlatformLoaderCatalog>,
    javaRuntimesState: DataState<List<JavaRuntime>>,
    busy: Set<String>,
) {
    val platform = ServerPlatform.fromIdOrDefault(instance.platform)
    var includePrereleases by remember(instance.id) { mutableStateOf(false) }
    var selectedVersion by remember(instance.id) { mutableStateOf(instance.gameVersion) }
    var selectedLoader by remember(instance.id) { mutableStateOf(instance.loaderVersion) }
    var memoryText by remember { mutableStateOf(instance.memoryMb.toString()) }
    var serverPortText by remember { mutableStateOf(instance.serverPort.toString()) }
    var rconPortText by remember { mutableStateOf(instance.rconPort.toString()) }
    var javaPath by remember { mutableStateOf(instance.javaPath) }
    var installGeyser by remember(instance.id) { mutableStateOf(false) }
    var installFloodgate by remember(instance.id) { mutableStateOf(false) }
    var geyserPortText by remember { mutableStateOf("19132") }
    var localError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(platform.id, includePrereleases) {
        appState.loadPlatformVersions(platform.id, includePrereleases)
    }
    LaunchedEffect(platform.id, selectedVersion, includePrereleases) {
        if (selectedVersion.isNotBlank()) appState.loadPlatformLoaders(platform.id, selectedVersion, includePrereleases)
    }
    LaunchedEffect(versionsState.data?.recommendedVersion, selectedVersion) {
        if (selectedVersion.isBlank()) {
            selectedVersion = versionsState.data?.recommendedVersion
                ?: versionsState.data?.versions?.firstOrNull { it.recommended }?.version
                ?: versionsState.data?.versions?.firstOrNull()?.version.orEmpty()
        }
    }
    LaunchedEffect(loadersState.data?.recommendedLoaderVersion, selectedLoader, selectedVersion) {
        if (selectedVersion.isNotBlank()) {
            val data = loadersState.data
            if (data != null && data.gameVersion == selectedVersion && selectedLoader.isBlank()) {
                selectedLoader = data.recommendedLoaderVersion ?: data.loaders.firstOrNull()?.id.orEmpty()
            }
        }
    }

    SectionCard(
        title = if (instance.isInitialized) "切换 ${platform.displayName} 版本" else "安装 ${platform.displayName}",
        subtitle = platform.description,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                Text("显示预发布版本", style = MaterialTheme.typography.bodySmall)
                Switch(checked = includePrereleases, onCheckedChange = {
                    includePrereleases = it
                    appState.loadPlatformVersions(platform.id, it)
                })
                TextButton(onClick = { appState.loadPlatformVersions(platform.id, includePrereleases) }) { Text("刷新版本目录") }
            }
            when {
                versionsState.loading && versionsState.data == null -> LoadingState(text = "正在加载 ${platform.displayName} 版本目录…")
                versionsState.error != null && versionsState.data == null -> InlineErrorBanner(
                    message = "加载版本目录失败，请检查网络后重试。",
                    details = versionsState.error,
                    onRetry = { appState.loadPlatformVersions(platform.id, includePrereleases) },
                )
                else -> {
                    val versions = versionsState.data?.versions.orEmpty()
                    Text("选择版本", style = MaterialTheme.typography.titleSmall)
                    Box(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            versions.forEach { version ->
                                PlatformVersionRow(
                                    version = version,
                                    selected = version.version == selectedVersion,
                                    onClick = {
                                        selectedVersion = version.version
                                        selectedLoader = ""
                                        localError = null
                                    },
                                )
                            }
                        }
                    }
                    if (selectedVersion.isNotBlank()) {
                        Text("选择构建 / 加载器", style = MaterialTheme.typography.titleSmall)
                        when {
                            loadersState.loading && loadersState.data == null -> Text("正在加载构建/加载器…", style = MaterialTheme.typography.bodySmall)
                            loadersState.error != null -> InlineErrorBanner(
                                message = "加载构建列表失败，请检查网络后重试。",
                                details = loadersState.error,
                            )
                            else -> {
                                val loaders = loadersState.data?.loaders.orEmpty()
                                Box(Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState())) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        loaders.take(40).forEach { loader ->
                                            Surface(
                                                modifier = Modifier.fillMaxWidth().clickable { selectedLoader = loader.id },
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (loader.id == selectedLoader) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                            ) {
                                                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        "${loader.id} · ${loader.channel}${if (loader.recommended) " · 推荐" else ""}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    if (loader.id == selectedLoader) Text("✓", color = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                        }
                                    }
                                }
                                loadersState.data?.recommendedJvmFlags?.takeIf { it.isNotEmpty() }?.let { flags ->
                                    Text("推荐 JVM 参数：${flags.joinToString(" ").take(160)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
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
                    label = { Text("游戏端口") },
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
            if (!instance.isInitialized) {
                GeyserDeployOptions(
                    platform = platform,
                    installGeyser = installGeyser,
                    onInstallGeyserChange = {
                        installGeyser = it
                        if (!it) installFloodgate = false
                        localError = null
                    },
                    installFloodgate = installFloodgate,
                    onInstallFloodgateChange = { installFloodgate = it },
                    bedrockPortText = geyserPortText,
                    onBedrockPortChange = { geyserPortText = it.filter(Char::isDigit); localError = null },
                )
            }
            val requiredJavaMajor = versionsState.data?.versions
                ?.firstOrNull { it.version == selectedVersion }?.javaMinimum
            JavaRuntimeSelector(
                runtimes = javaRuntimesState.data.orEmpty(),
                selectedPath = javaPath,
                onSelect = { javaPath = it; localError = null },
                onRefresh = { appState.refreshServerJavaRuntimes() },
                loading = javaRuntimesState.loading,
                requiredMajor = requiredJavaMajor,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = javaPath,
                    onValueChange = { javaPath = it; localError = null },
                    label = { Text("手动指定 Java 路径（可选）") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        val extensions = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
                            listOf("exe")
                        } else {
                            emptyList()
                        }
                        LocalFilePicker.chooseFile(
                            title = "选择 Java 可执行文件",
                            extensions = extensions,
                            description = "Java 可执行文件",
                            initialPath = javaPath,
                        )?.let { javaPath = it; localError = null }
                    },
                ) { Text("选择文件…") }
            }
            localError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            val downloading = "server-download-${instance.id}" in busy
            Button(
                enabled = !downloading && selectedVersion.isNotBlank(),
                onClick = {
                    val memory = memoryText.toIntOrNull()
                    val sp = serverPortText.toIntOrNull()
                    val rp = rconPortText.toIntOrNull()
                    val geyserPort = geyserPortText.toIntOrNull()
                    val geyserRequested = !instance.isInitialized && installGeyser
                    when {
                        memory == null || memory < 128 -> localError = "内存至少 128 MB"
                        sp == null || sp !in 1..65535 -> localError = "游戏端口无效"
                        rp == null || rp !in 1..65535 -> localError = "RCON 端口无效"
                        geyserRequested && !platform.supportsGeyser -> localError = "${platform.displayName} 不支持 Geyser"
                        geyserRequested && (geyserPort == null || geyserPort !in 1..65535) -> localError = "Geyser Bedrock 端口必须在 1–65535 之间"
                        geyserRequested && geyserPort == sp -> localError = "Geyser Bedrock 端口不能与游戏端口相同"
                        geyserRequested && platform.supportsRcon && geyserPort == rp -> localError = "Geyser Bedrock 端口不能与 RCON 端口相同"
                        else -> {
                            localError = null
                            if (instance.isInitialized) {
                                appState.switchServerVersion(
                                    instance.id, selectedVersion, null, memory, sp, rp,
                                    javaPath.trim().takeIf { it.isNotEmpty() }, selectedLoader,
                                )
                            } else {
                                appState.downloadToServerInstance(
                                    instance.id, selectedVersion, null, memory, sp, rp,
                                    javaPath.trim().takeIf { it.isNotEmpty() }, selectedLoader,
                                    installGeyser = geyserRequested,
                                    installFloodgate = geyserRequested && installFloodgate && platform.supportsFloodgate,
                                    geyserBedrockPort = if (geyserRequested) geyserPort else null,
                                )
                            }
                        }
                    }
                },
            ) {
                Text(
                    if (downloading) "正在提交…"
                    else if (instance.isInitialized) "切换并安装 ${platform.displayName} ${selectedVersion.ifBlank { "" }}"
                    else "下载并安装 ${platform.displayName} ${selectedVersion.ifBlank { "" }}",
                )
            }
            if (!platform.requiresEula) {
                Text("该平台无需 Mojang EULA，下载完成后将自动初始化并启动（控制台模式）。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PlatformVersionRow(version: PlatformVersionOption, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(version.version, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (version.recommended) Text("推荐", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            version.javaMinimum?.let { Text("Java $it+", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (version.prerelease) Text("预发布", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

@Composable
internal fun ServerAddonsCard(
    appState: AppState,
    instance: ServerInstanceInfo,
    state: DataState<ServerAddonsInfo>,
    busy: Set<String>,
) {
    val data = state.data?.takeIf { it.instanceId == instance.id }
    var uploadPath by remember(instance.id) { mutableStateOf("") }
    val kindLabel = if (instance.addonKind == "mod") "Mods" else "插件"
    val extensions = instance.capabilities?.pluginExtensions.orEmpty().ifEmpty { listOf("jar") }
    val extLabel = extensions.joinToString(" / ") { ".$it" }
    val directory = instance.capabilities?.pluginDirectory?.ifBlank { instance.addonDirectory } ?: instance.addonDirectory
    SectionCard(
        title = if (instance.isBedrock) "$kindLabel（$directory）" else "插件 / 模组（${data?.kind ?: instance.addonKind}）",
        subtitle = if (instance.isBedrock) {
            "$directory/ · 支持上传 $extLabel、启用/禁用与删除；运行中修改需重启生效"
        } else {
            "$directory/ · 支持上传 .jar、启用/禁用与删除；运行中修改需重启生效"
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm)) {
                OutlinedTextField(
                    value = uploadPath,
                    onValueChange = { uploadPath = it },
                    label = { Text("本地 $extLabel 文件路径") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        LocalFilePicker.chooseFile(
                            title = "选择${kindLabel}文件",
                            extensions = extensions,
                            description = kindLabel,
                            initialPath = uploadPath,
                        )?.let { uploadPath = it }
                    },
                ) { Text("选择文件…") }
                OutlinedButton(
                    enabled = uploadPath.isNotBlank() && "server-addon-upload-${instance.id}" !in busy,
                    onClick = { appState.uploadServerAddon(instance.id, uploadPath) },
                ) { Text(if ("server-addon-upload-${instance.id}" in busy) "上传中…" else "上传${kindLabel}") }
            }
            when {
                data == null && state.loading -> LoadingState(text = "正在读取${kindLabel}目录…", modifier = Modifier.fillMaxWidth())
                data == null && state.error != null -> InlineErrorBanner(
                    message = "读取${kindLabel}失败，请重试。",
                    details = state.error,
                    onRetry = { appState.loadServerAddons(instance.id) },
                )
                data == null || data.items.isEmpty() -> Text(
                    "暂无${kindLabel}；上传 $extLabel 到 $directory/ 后将在下次启动加载。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    data.items.forEach { addon ->
                        AddonRow(appState, instance, addon, busy)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddonRow(appState: AppState, instance: ServerInstanceInfo, addon: ServerAddonInfo, busy: Set<String>) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AluerSpacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = addon.name + if (addon.version.isNotBlank()) " v${addon.version}" else "",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = buildString {
                    append(addon.fileName)
                    append(" · ${addon.sizeBytes / 1024} KB")
                    if (addon.loader.isNotBlank()) append(" · ${addon.loader}")
                    if (addon.authors.isNotEmpty()) append(" · ${addon.authors.joinToString(",")}")
                    if (addon.protected) append(" · Aluer 托管受保护")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        Switch(
            checked = addon.enabled,
            onCheckedChange = { appState.toggleServerAddon(instance.id, addon.fileName) },
            enabled = !addon.protected && "server-addon-toggle-${instance.id}-${addon.fileName}" !in busy,
        )
        TextButton(
            enabled = !addon.protected && "server-addon-delete-${instance.id}-${addon.fileName}" !in busy,
            onClick = { appState.deleteServerAddon(instance.id, addon.fileName) },
        ) { Text("删除") }
    }
}

private fun targetJavaFeature(required: Int): Int = when {
    required <= 17 -> 17
    required <= 21 -> 21
    required <= 25 -> 25
    else -> required
}
