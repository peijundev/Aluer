package com.aluer.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.data.StreamState
import com.aluer.desktop.embedded.EmbeddedState
import com.aluer.desktop.state.AppPage
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.ConnectionKind
import com.aluer.desktop.state.ConnectionStatus
import com.aluer.desktop.state.DeploymentWizardMode
import com.aluer.desktop.ui.pages.AboutPage
import com.aluer.desktop.ui.pages.AcpPage
import com.aluer.desktop.ui.pages.AgentsPage
import com.aluer.desktop.ui.pages.AuditPage
import com.aluer.desktop.ui.pages.EnvironmentPage
import com.aluer.desktop.ui.pages.HooksPage
import com.aluer.desktop.ui.pages.LogsPage
import com.aluer.desktop.ui.pages.ModulesPage
import com.aluer.desktop.ui.pages.NetworkPage
import com.aluer.desktop.ui.pages.OverviewPage
import com.aluer.desktop.ui.pages.ServerPage
import com.aluer.desktop.ui.pages.SettingsPage
import com.aluer.desktop.ui.settings.SettingsGlyph
import com.aluer.desktop.ui.settings.SettingsGlyphIcon
import com.aluer.desktop.ui.settings.SettingsIconButton
import com.aluer.desktop.ui.settings.SettingsSearchBar
import com.aluer.desktop.ui.settings.SettingsPageTopBar
import com.aluer.desktop.ui.setup.SetupWizard

/** Android 设置首页导航分组；顺序与平板/折叠屏设置首页一致。 */
data class SettingsNavSection(val title: String, val pages: List<AppPage>)

/** 单个设置入口：标题、摘要与搜索别名（供 Android 设置式搜索过滤）。 */
data class SettingsNavEntry(
    val page: AppPage,
    val label: String,
    val summary: String,
    val keywords: List<String>,
)

/** 左侧设置列表分组（纯函数，供 UI 与单元测试共用）。 */
fun settingsNavSections(): List<SettingsNavSection> = listOf(
    SettingsNavSection(
        title = "运行",
        pages = listOf(AppPage.OVERVIEW, AppPage.SERVER, AppPage.AGENTS),
    ),
    SettingsNavSection(
        title = "自动化",
        pages = listOf(AppPage.ACP, AppPage.HOOKS, AppPage.ENVIRONMENT),
    ),
    SettingsNavSection(
        title = "安全",
        pages = listOf(AppPage.MODULES, AppPage.NETWORK, AppPage.AUDIT),
    ),
    SettingsNavSection(
        title = "排障",
        pages = listOf(AppPage.LOGS),
    ),
    SettingsNavSection(
        title = "系统",
        pages = listOf(AppPage.SETTINGS, AppPage.ABOUT),
    ),
)

/** 全部页面入口元数据（标题、摘要与搜索别名用于导航和过滤）。 */
fun settingsNavEntries(): List<SettingsNavEntry> = listOf(
    SettingsNavEntry(
        page = AppPage.OVERVIEW,
        label = "总览",
        summary = "当前状态、待处理事件与运行指标",
        keywords = listOf("overview", "首页", "状态", "健康", "防护模式", "dashboard"),
    ),
    SettingsNavEntry(
        page = AppPage.SERVER,
        label = "服务器",
        summary = "实例、控制台、配置与插件",
        keywords = listOf("server", "paper", "minecraft", "控制台", "广播", "实例", "motd", "图标", "玩家"),
    ),
    SettingsNavEntry(
        page = AppPage.AGENTS,
        label = "Agent 列表",
        summary = "已连接的服务端 Agent 与命令",
        keywords = listOf("agent", "agents", "插件", "minecraft", "命令", "采集端"),
    ),
    SettingsNavEntry(
        page = AppPage.ACP,
        label = "ACP 助手",
        summary = "连接 Claude Code / Codex 并管理提示词",
        keywords = listOf("acp", "claude", "codex", "prompt", "profile", "agent", "助手"),
    ),
    SettingsNavEntry(
        page = AppPage.HOOKS,
        label = "自动化规则",
        summary = "触发条件、动作与运行记录",
        keywords = listOf("hook", "hooks", "钩子", "触发器", "告警", "健康报告", "自动化"),
    ),
    SettingsNavEntry(
        page = AppPage.ENVIRONMENT,
        label = "环境配置",
        summary = "工作区、变量与 ACP 环境",
        keywords = listOf("environment", "env", "profile", "环境", "变量", "工作区", "dotenv"),
    ),
    SettingsNavEntry(
        page = AppPage.MODULES,
        label = "防护模块",
        summary = "防护模式、内核与扩展模块",
        keywords = listOf("module", "模块", "mirage", "kernel", "内核", "防护"),
    ),
    SettingsNavEntry(
        page = AppPage.NETWORK,
        label = "网络",
        summary = "风险 IP、连接事件与隔离",
        keywords = listOf("network", "ip", "网络", "隔离", "风险", "防火墙"),
    ),
    SettingsNavEntry(
        page = AppPage.AUDIT,
        label = "审计",
        summary = "安全事件与告警记录",
        keywords = listOf("audit", "审计", "日志", "告警", "事件"),
    ),
    SettingsNavEntry(
        page = AppPage.LOGS,
        label = "日志",
        summary = "引擎、服务端与安装器日志",
        keywords = listOf("log", "日志", "debug", "verbose", "minecraft", "安装器"),
    ),
    SettingsNavEntry(
        page = AppPage.SETTINGS,
        label = "设置",
        summary = "引擎连接、主题与配置",
        keywords = listOf("settings", "config", "配置", "主题", "令牌", "刷新", "连接", "环境变量"),
    ),
    SettingsNavEntry(
        page = AppPage.ABOUT,
        label = "关于",
        summary = "开发者、构建信息与开源许可",
        keywords = listOf("about", "关于", "作者", "开发者", "许可", "许可证", "license", "第三方", "开源", "peijun", "uimyora", "联系", "组件"),
    ),
)

/** 左右侧栏搜索：按标题、摘要与别名过滤全部页面。 */
fun filterSettingsNav(query: String, entries: List<SettingsNavEntry> = settingsNavEntries()): List<SettingsNavEntry> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return entries
    return entries.filter { entry ->
        entry.label.lowercase().contains(needle) ||
            entry.summary.lowercase().contains(needle) ||
            entry.page.title.lowercase().contains(needle) ||
            entry.page.subtitle.lowercase().contains(needle) ||
            entry.keywords.any { it.lowercase().contains(needle) }
    }
}

/** 过滤后按导航分组返回（保持分组顺序；空分组被移除）。 */
fun groupSettingsNav(
    entries: List<SettingsNavEntry> = settingsNavEntries(),
): List<Pair<SettingsNavSection, List<SettingsNavEntry>>> {
    val byPage = entries.associateBy { it.page }
    return settingsNavSections().mapNotNull { section ->
        val items = section.pages.mapNotNull { byPage[it] }
        if (items.isEmpty()) null else section to items
    }
}

/** 顶栏/侧栏共享的连接状态摘要（实时流 > 轮询 > 重连 > 连接中/异常 > 未连接）。 */
fun connectionSummary(connection: ConnectionStatus, streamState: StreamState): Pair<String, String> = when {
    streamState is StreamState.Connected -> "实时更新" to "success"
    streamState is StreamState.Reconnecting -> "实时连接重试中" to "warning"
    connection.kind == ConnectionKind.CONNECTED -> "定时刷新" to "success"
    connection.kind == ConnectionKind.CONNECTING || streamState is StreamState.Connecting -> "连接中" to "warning"
    connection.kind == ConnectionKind.DEGRADED -> "连接异常" to "warning"
    else -> "未连接" to "critical"
}

/**
 * 桌面客户端根界面：参考 Android 系统设置的 Material 3 双栏布局。
 *
 * 左侧为设置首页风格导航（状态卡 + 圆角搜索框 + 分组列表 + 选中 pill），
 * 右侧为 Android 大标题详情区（页面大标题 + 紧凑操作/溢出菜单 + 页面内容）。
 */
@Composable
fun AluerDesktopApp(appState: AppState, onExitApplication: () -> Unit = {}) {
    val settings by appState.settings.collectAsState()
    val remoteTarget = DesktopSettings.isRemoteTarget(settings)
    val page by appState.currentPage.collectAsState()
    val connection by appState.connection.collectAsState()
    val streamState by appState.streamState.collectAsState()
    val embeddedState by appState.embeddedState.collectAsState()
    val onboarding by appState.onboarding.collectAsState()
    val deploymentWizard by appState.deploymentWizard.collectAsState()
    val busyActions by appState.busyActions.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var searchQuery by remember { mutableStateOf("") }
    var confirmStopAll by remember { mutableStateOf(false) }
    var confirmShutdown by remember { mutableStateOf(false) }
    val stoppingAll = "server-stop-all" in busyActions
    val shuttingDown = "app-shutdown" in busyActions
    // 稳定回调引用：避免日志/状态更新触发根重组时重建 lambda，导致侧栏与导航项跟着重组
    val onSearchChange = remember { { value: String -> searchQuery = value } }
    val onSelectPage: (AppPage) -> Unit = remember(appState) {
        { target ->
            appState.selectPage(target)
            searchQuery = ""
        }
    }
    val onStopAllServers = remember { { confirmStopAll = true } }
    val onShutdownAluer = remember { { confirmShutdown = true } }

    LaunchedEffect(appState) {
        appState.messages.collect { message ->
            snackbarHostState.showSnackbar(
                message = message.text,
                withDismissAction = true,
            )
        }
    }

    AluerTheme(darkTheme = settings.darkTheme) {
        Box(modifier = Modifier.fillMaxSize()) {
            val addInstanceWizard = deploymentWizard?.mode == DeploymentWizardMode.ADD_INSTANCE
            if (addInstanceWizard) {
                Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
                    SetupWizard(
                        appState = appState,
                        mode = DeploymentWizardMode.ADD_INSTANCE,
                        onCancel = { appState.closeDeploymentWizard() },
                    )
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            } else if (!onboarding.completed) {
                Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
                    SetupWizard(appState)
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            } else {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
                    ) {
                        SettingsSidePane(
                            selectedPage = page,
                            connection = connection,
                            streamState = streamState,
                            embeddedState = embeddedState,
                            searchQuery = searchQuery,
                            onSearchChange = onSearchChange,
                            onSelect = onSelectPage,
                            stoppingAll = stoppingAll,
                            shuttingDown = shuttingDown,
                            onStopAllServers = onStopAllServers,
                            onShutdownAluer = onShutdownAluer,
                        )
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            SettingsTopBarArea(
                                appState = appState,
                                page = page,
                                connection = connection,
                                streamState = streamState,
                                embeddedState = embeddedState,
                                darkTheme = settings.darkTheme,
                                autoRefresh = settings.autoRefresh,
                                intervalSeconds = settings.refreshIntervalSeconds,
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 28.dp),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth()
                                        .widthIn(max = AluerDensity.settingsContentMaxWidth)
                                        .padding(bottom = 16.dp),
                                ) {
                                    when (page) {
                                        AppPage.OVERVIEW -> OverviewPage(appState)
                                        AppPage.SERVER -> ServerPage(appState)
                                        AppPage.AGENTS -> AgentsPage(appState)
                                        AppPage.ACP -> AcpPage(appState)
                                        AppPage.HOOKS -> HooksPage(appState)
                                        AppPage.ENVIRONMENT -> EnvironmentPage(appState)
                                        AppPage.MODULES -> ModulesPage(appState)
                                        AppPage.NETWORK -> NetworkPage(appState)
                                        AppPage.AUDIT -> AuditPage(appState)
                                        AppPage.LOGS -> LogsPage(appState)
                                        AppPage.SETTINGS -> SettingsPage(appState)
                                        AppPage.ABOUT -> AboutPage()
                                    }
                                }
                            }
                        }
                    }
                }
            }
            TaskLogHost(appState)
        }

        if (onboarding.completed && deploymentWizard == null && confirmStopAll) {
            ConfirmStopAllDialog(
                appState = appState,
                onConfirm = {
                    confirmStopAll = false
                    appState.stopAllServers()
                },
                onDismiss = { confirmStopAll = false },
            )
        }
        if (onboarding.completed && deploymentWizard == null && confirmShutdown) {
            ConfirmDialog(
                title = "关闭 Aluer？",
                message = if (remoteTarget) {
                    "当前连接远程引擎：将只关闭本机桌面客户端与本地承载进程，不会停止远程引擎或远程服务端。"
                } else {
                    "将先停止所有运行中的服务器，然后关闭桌面客户端与引擎。"
                },
                confirmLabel = "关闭 Aluer",
                danger = true,
                onConfirm = {
                    confirmShutdown = false
                    appState.shutdownApplication(onExitApplication)
                },
                onDismiss = { confirmShutdown = false },
            )
        }
    }
}

/**
 * 任务日志弹窗宿主：仅在有前台任务时订阅日志流。
 *
 * WHY：日志流每批更新都会刷新 `logs` 状态；把订阅限制在此处，根组件与页面不再因日志刷屏而重组。
 */
@Composable
private fun TaskLogHost(appState: AppState) {
    val task by appState.taskProgress.collectAsState()
    task?.let { current ->
        val logsState by appState.logs.collectAsState()
        TaskLogOverlay(
            task = current,
            globalLogs = logsState.entries,
            onDismiss = { appState.dismissTask() },
            onInterrupt = { appState.interruptActiveTask() },
        )
    }
}

/** 关闭全部服务器确认框：仅在弹窗可见时读取实例列表统计运行中数量。 */
@Composable
private fun ConfirmStopAllDialog(
    appState: AppState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val serverInstances by appState.serverInstances.collectAsState()
    val runningServers = serverInstances.data?.items?.count { it.serverRunning || it.rconConnected } ?: 0
    ConfirmDialog(
        title = "关闭所有服务器？",
        message = if (runningServers > 0) {
            "将依次优雅停止 $runningServers 个运行中的服务器实例；单个失败不会影响其余实例。"
        } else {
            "当前未检测到运行中的服务器，将刷新实例状态。"
        },
        confirmLabel = "关闭所有服务器",
        danger = true,
        onConfirm = { onConfirm() },
        onDismiss = onDismiss,
    )
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.VerticalDivider(color: Color) {
    Box(modifier = Modifier.fillMaxHeight().width(1.dp).background(color))
}

/** 左侧 Android 设置首页：应用/状态卡 + 搜索框 + 分组导航列表。 */
@Composable
private fun SettingsSidePane(
    selectedPage: AppPage,
    connection: ConnectionStatus,
    streamState: StreamState,
    embeddedState: EmbeddedState,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onSelect: (AppPage) -> Unit,
    stoppingAll: Boolean,
    shuttingDown: Boolean,
    onStopAllServers: () -> Unit,
    onShutdownAluer: () -> Unit,
) {
    val topState = connectionSummary(connection, streamState)
    val entries = remember(searchQuery) { filterSettingsNav(searchQuery) }
    val grouped = remember(entries) { groupSettingsNav(entries) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.width(AluerDensity.settingsPaneWidth).fillMaxHeight(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Image(
                    painter = painterResource("logo.png"),
                    contentDescription = "Aluer",
                    contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.size(34.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "控制台",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Aluer ServerUtility",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = LocalAluerSemanticColors.current.colorFor(topState.second).copy(alpha = 0.14f),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                        StatusDot(topState.second, size = 8.dp)
                    }
                }
            }

            // Android 设置的设备/状态摘要卡
            Surface(
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusDot(topState.second, size = 8.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "引擎${topState.first}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = connection.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (embeddedState !is EmbeddedState.Stopped) {
                        val label = when (embeddedState) {
                            is EmbeddedState.Running -> "内嵌 :${embeddedState.port}"
                            is EmbeddedState.Starting -> "启动中"
                            is EmbeddedState.Stopping -> "停止中"
                            is EmbeddedState.Failed -> "失败"
                            is EmbeddedState.Exited -> "已退出"
                            EmbeddedState.Stopped -> ""
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            SettingsSearchBar(
                value = searchQuery,
                onValueChange = onSearchChange,
                modifier = Modifier.padding(horizontal = 16.dp),
                placeholder = "搜索页面",
            )
            Spacer(Modifier.height(8.dp))

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
            ) {
                if (grouped.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SettingsGlyphIcon(
                                SettingsGlyph.SEARCH,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                Modifier.size(28.dp),
                            )
                            Text("未找到页面", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "试试“服务器”“日志”“ACP”或“配置”",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    grouped.forEach { (section, sectionEntries) ->
                        item(key = "section-${section.title}") {
                            Text(
                                text = section.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 28.dp, end = 24.dp, top = 14.dp, bottom = 6.dp),
                            )
                        }
                        items(sectionEntries.size, key = { index -> sectionEntries[index].page.name }) { index ->
                            val entry = sectionEntries[index]
                            SettingsNavItem(
                                entry = entry,
                                selected = entry.page == selectedPage,
                                onClick = { onSelect(entry.page) },
                            )
                        }
                    }
                }
                item(key = "version-footer") {
                    Text(
                        text = "Aluer ServerUtility · 版本 7.0.0",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 28.dp, end = 24.dp, top = 16.dp, bottom = 8.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onStopAllServers,
                    enabled = !stoppingAll && !shuttingDown,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(if (stoppingAll) "正在停止…" else "停止全部服务端", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(
                    onClick = onShutdownAluer,
                    enabled = !stoppingAll && !shuttingDown,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                ) {
                    Text(if (shuttingDown) "正在退出…" else "退出 Aluer", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun SettingsNavItem(
    entry: SettingsNavEntry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(AluerDensity.settingsIconSize)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                NavGlyph(
                    page = entry.page,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 右侧 Android 大标题顶栏：页面标题/说明 + 连接状态 + 刷新 + 溢出菜单。 */
@Composable
private fun SettingsTopBarArea(
    appState: AppState,
    page: AppPage,
    connection: ConnectionStatus,
    streamState: StreamState,
    embeddedState: EmbeddedState,
    darkTheme: Boolean,
    autoRefresh: Boolean,
    intervalSeconds: Int,
) {
    val topState = connectionSummary(connection, streamState)
    var overflowOpen by remember { mutableStateOf(false) }
    SettingsPageTopBar(
        title = page.title,
        subtitle = page.subtitle,
        actions = {
            if (embeddedState !is EmbeddedState.Stopped) {
                val (label, severity) = when (embeddedState) {
                    is EmbeddedState.Running -> "内嵌 :${embeddedState.port}" to "success"
                    is EmbeddedState.Starting -> "内嵌启动中" to "warning"
                    is EmbeddedState.Stopping -> "内嵌停止中" to "warning"
                    is EmbeddedState.Failed -> "内嵌失败" to "critical"
                    is EmbeddedState.Exited -> "内嵌已退出" to "critical"
                    EmbeddedState.Stopped -> "" to "unknown"
                }
                SeverityBadge(text = label, severityKey = severity)
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = LocalAluerSemanticColors.current.colorFor(topState.second).copy(alpha = 0.14f),
                border = BorderStroke(
                    1.dp,
                    LocalAluerSemanticColors.current.colorFor(topState.second).copy(alpha = 0.35f),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(topState.second, size = 7.dp)
                    Text(
                        text = topState.first,
                        style = MaterialTheme.typography.labelMedium,
                        color = LocalAluerSemanticColors.current.colorFor(topState.second),
                    )
                }
            }
            SettingsIconButton(
                glyph = SettingsGlyph.REFRESH,
                contentDescription = "刷新",
                onClick = { appState.refreshCurrent() },
            )
            Box {
                SettingsIconButton(
                    glyph = SettingsGlyph.MORE,
                    contentDescription = "更多操作",
                    onClick = { overflowOpen = true },
                )
                DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (darkTheme) "切换为浅色主题" else "切换为深色主题") },
                        leadingIcon = {
                            SettingsGlyphIcon(
                                glyph = if (darkTheme) SettingsGlyph.SUN else SettingsGlyph.MOON,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            overflowOpen = false
                            appState.toggleTheme()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (autoRefresh) "关闭自动刷新" else "开启自动刷新") },
                        leadingIcon = {
                            SettingsGlyphIcon(
                                glyph = if (autoRefresh) SettingsGlyph.CHECK else SettingsGlyph.REFRESH,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            overflowOpen = false
                            appState.setAutoRefresh(!autoRefresh)
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    (listOf(3, 5, 10, 30, 60) + intervalSeconds).distinct().sorted().forEach { seconds ->
                        DropdownMenuItem(
                            text = { Text(if (seconds == intervalSeconds) "✓ 刷新间隔 ${seconds} 秒" else "刷新间隔 ${seconds} 秒") },
                            onClick = {
                                overflowOpen = false
                                appState.setRefreshInterval(seconds)
                            },
                        )
                    }
                }
            }
            if (autoRefresh) {
                Text(
                    text = "${intervalSeconds}s",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

/**
 * 手绘导航图标。
 *
 * WHY：Compose Material3 不强制依赖 material-icons-extended，手绘 22dp 线性图标体积小、
 * 不增加网络下载依赖，且跟随选中态着色。
 */
@Composable
private fun NavGlyph(page: AppPage, color: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.7.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        when (page) {
            AppPage.OVERVIEW -> {
                val gap = 2.4.dp.toPx()
                val cell = (w - gap) / 2f
                for (row in 0..1) for (col in 0..1) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(col * (cell + gap), row * (cell + gap)),
                        size = Size(cell, cell),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                        style = stroke,
                    )
                }
            }
            AppPage.SERVER -> {
                for (i in 0..1) {
                    val top = h * (0.16f + i * 0.42f)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(w * 0.12f, top),
                        size = Size(w * 0.76f, h * 0.28f),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                        style = stroke,
                    )
                    drawCircle(
                        color = color,
                        radius = w * 0.04f,
                        center = Offset(w * 0.24f, top + h * 0.14f),
                    )
                }
            }
            AppPage.AGENTS -> {
                drawCircle(color = color, radius = w * 0.17f, center = Offset(w / 2f, h * 0.32f), style = stroke)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.2f, h * 0.56f),
                    size = Size(w * 0.6f, h * 0.32f),
                    cornerRadius = CornerRadius(w * 0.2f),
                    style = stroke,
                )
            }
            AppPage.ACP -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.1f, h * 0.16f),
                    size = Size(w * 0.8f, h * 0.54f),
                    cornerRadius = CornerRadius(3.dp.toPx()),
                    style = stroke,
                )
                val dot = 1.4.dp.toPx()
                for (k in -1..1) {
                    drawCircle(color = color, radius = dot, center = Offset(w / 2f + k * 4.5.dp.toPx(), h * 0.43f))
                }
                drawLine(color, Offset(w * 0.3f, h * 0.7f), Offset(w * 0.25f, h * 0.86f), strokeWidth = 1.7.dp.toPx())
                drawLine(color, Offset(w * 0.3f, h * 0.7f), Offset(w * 0.42f, h * 0.7f), strokeWidth = 1.7.dp.toPx())
            }
            AppPage.HOOKS -> {
                // 链接环：两段圆角矩形叠加表示 Hook 绑定关系。
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.08f, h * 0.28f),
                    size = Size(w * 0.54f, h * 0.28f),
                    cornerRadius = CornerRadius(h * 0.14f),
                    style = stroke,
                )
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.38f, h * 0.46f),
                    size = Size(w * 0.54f, h * 0.28f),
                    cornerRadius = CornerRadius(h * 0.14f),
                    style = stroke,
                )
            }
            AppPage.ENVIRONMENT -> {
                // 三层堆叠表示环境配置档案。
                for (i in 0..2) {
                    val y = h * (0.22f + i * 0.2f)
                    val path = Path().apply {
                        moveTo(w * 0.5f, y)
                        lineTo(w * 0.9f, y + h * 0.12f)
                        lineTo(w * 0.5f, y + h * 0.24f)
                        lineTo(w * 0.1f, y + h * 0.12f)
                        close()
                    }
                    drawPath(path, color = color, style = stroke)
                }
            }
            AppPage.MODULES -> {
                for (i in 0..2) {
                    val y = h * (0.24f + i * 0.24f)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(w * 0.12f, y),
                        size = Size(w * 0.76f, h * 0.14f),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                        style = stroke,
                    )
                }
            }
            AppPage.NETWORK -> {
                drawCircle(color = color, radius = w * 0.38f, center = Offset(w / 2f, h / 2f), style = stroke)
                drawOvalStroke(color, Offset(w * 0.27f, h * 0.12f), Size(w * 0.46f, h * 0.76f), stroke)
                drawLine(color, Offset(w * 0.12f, h / 2f), Offset(w * 0.88f, h / 2f), strokeWidth = 1.7.dp.toPx())
                drawLine(color, Offset(w * 0.2f, h * 0.3f), Offset(w * 0.8f, h * 0.3f), strokeWidth = 1.4.dp.toPx())
                drawLine(color, Offset(w * 0.2f, h * 0.7f), Offset(w * 0.8f, h * 0.7f), strokeWidth = 1.4.dp.toPx())
            }
            AppPage.AUDIT -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.22f, h * 0.1f),
                    size = Size(w * 0.56f, h * 0.8f),
                    cornerRadius = CornerRadius(2.5.dp.toPx()),
                    style = stroke,
                )
                for (i in 0..2) {
                    val y = h * (0.32f + i * 0.16f)
                    drawLine(color, Offset(w * 0.34f, y), Offset(w * 0.66f, y), strokeWidth = 1.6.dp.toPx())
                }
            }
            AppPage.LOGS -> {
                // 终端窗口：矩形框 + 提示符箭头与光标线
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.08f, h * 0.14f),
                    size = Size(w * 0.84f, h * 0.72f),
                    cornerRadius = CornerRadius(3.dp.toPx()),
                    style = stroke,
                )
                drawLine(
                    color,
                    Offset(w * 0.24f, h * 0.36f),
                    Offset(w * 0.36f, h * 0.5f),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                drawLine(
                    color,
                    Offset(w * 0.36f, h * 0.5f),
                    Offset(w * 0.24f, h * 0.64f),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                drawLine(
                    color,
                    Offset(w * 0.46f, h * 0.64f),
                    Offset(w * 0.7f, h * 0.64f),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            AppPage.ABOUT -> {
                drawCircle(color = color, radius = w * 0.38f, center = Offset(w / 2f, h / 2f), style = stroke)
                val dot = 1.25.dp.toPx()
                drawCircle(color = color, radius = dot, center = Offset(w / 2f, h * 0.28f))
                drawLine(
                    color,
                    Offset(w / 2f, h * 0.44f),
                    Offset(w / 2f, h * 0.72f),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            AppPage.SETTINGS -> {
                drawCircle(color = color, radius = w * 0.17f, center = Offset(w / 2f, h / 2f), style = stroke)
                drawCircle(color = color, radius = w * 0.32f, center = Offset(w / 2f, h / 2f), style = stroke)
                for (i in 0 until 8) {
                    val angle = Math.toRadians(i * 45.0)
                    val cos = kotlin.math.cos(angle).toFloat()
                    val sin = kotlin.math.sin(angle).toFloat()
                    drawLine(
                        color = color,
                        start = Offset(w / 2f + cos * w * 0.32f, h / 2f + sin * h * 0.32f),
                        end = Offset(w / 2f + cos * w * 0.42f, h / 2f + sin * h * 0.42f),
                        strokeWidth = 1.8.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** drawOval 没有直接带 Stroke 的便捷扩展，补一个仅描边椭圆的辅助函数。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawOvalStroke(
    color: Color,
    topLeft: Offset,
    size: Size,
    stroke: Stroke,
) {
    drawOval(color = color, topLeft = topLeft, size = size, style = stroke)
}
