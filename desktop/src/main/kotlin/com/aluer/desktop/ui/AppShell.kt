package com.aluer.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aluer.desktop.data.StreamState
import com.aluer.desktop.embedded.EmbeddedState
import com.aluer.desktop.state.AppPage
import com.aluer.desktop.state.AppState
import com.aluer.desktop.state.ConnectionKind
import com.aluer.desktop.ui.pages.AcpPage
import com.aluer.desktop.ui.pages.AgentsPage
import com.aluer.desktop.ui.pages.AuditPage
import com.aluer.desktop.ui.pages.EnvironmentPage
import com.aluer.desktop.ui.pages.HooksPage
import com.aluer.desktop.ui.pages.LogsPage
import com.aluer.desktop.ui.pages.ModulesPage
import com.aluer.desktop.ui.pages.NetworkPage
import com.aluer.desktop.ui.pages.OverviewPage
import com.aluer.desktop.ui.pages.SettingsPage
import com.aluer.desktop.ui.setup.SetupWizard

/** 导航栏短标签；顶栏仍显示完整页面名与说明。 */
private fun navLabel(page: AppPage): String = when (page) {
    AppPage.OVERVIEW -> "总览"
    AppPage.AGENTS -> "Agents"
    AppPage.ACP -> "ACP"
    AppPage.HOOKS -> "Hooks"
    AppPage.ENVIRONMENT -> "环境"
    AppPage.MODULES -> "模块"
    AppPage.NETWORK -> "网络"
    AppPage.AUDIT -> "审计"
    AppPage.LOGS -> "日志"
    AppPage.SETTINGS -> "设置"
}

/**
 * 桌面客户端根界面：Material 3 主题 + 左侧 NavigationRail + 顶栏 + 当前页面 + Snackbar。
 *
 * WHY：把应用壳集中在此，页面只要实现自己的内容区即可；连接状态、自动刷新与主题切换
 * 始终固定在顶栏可见，符合运维控制台“全局态势随时可读”的交互要求。
 */
@Composable
fun AluerDesktopApp(appState: AppState) {
    val settings by appState.settings.collectAsState()
    val page by appState.currentPage.collectAsState()
    val connection by appState.connection.collectAsState()
    val streamState by appState.streamState.collectAsState()
    val embeddedState by appState.embeddedState.collectAsState()
    val onboarding by appState.onboarding.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(appState) {
        appState.messages.collect { message ->
            snackbarHostState.showSnackbar(
                message = message.text,
                withDismissAction = true,
            )
        }
    }

    AluerTheme(darkTheme = settings.darkTheme) {
        if (!onboarding.completed) {
            Box(modifier = Modifier.fillMaxSize()) {
                SetupWizard(appState)
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            return@AluerTheme
        }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(MaterialTheme.colorScheme.background),
            ) {
                AluerNavigationRail(page = page, onSelect = appState::selectPage)
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    AluerTopBar(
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
                            .padding(horizontal = AluerSpacing.xl, vertical = AluerSpacing.lg),
                    ) {
                        when (page) {
                            AppPage.OVERVIEW -> OverviewPage(appState)
                            AppPage.AGENTS -> AgentsPage(appState)
                            AppPage.ACP -> AcpPage(appState)
                            AppPage.HOOKS -> HooksPage(appState)
                            AppPage.ENVIRONMENT -> EnvironmentPage(appState)
                            AppPage.MODULES -> ModulesPage(appState)
                            AppPage.NETWORK -> NetworkPage(appState)
                            AppPage.AUDIT -> AuditPage(appState)
                            AppPage.LOGS -> LogsPage(appState)
                            AppPage.SETTINGS -> SettingsPage(appState)
                        }
                    }
                }
            }
        }
    }
}

/** 左侧 Material 3 NavigationRail，使用手绘 Canvas 图标避免额外图标库依赖。 */
@Composable
private fun AluerNavigationRail(page: AppPage, onSelect: (AppPage) -> Unit) {
    NavigationRail(
        modifier = Modifier
            .width(AluerDensity.navigationRailWidth)
            .fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        header = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(14.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "A",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Text(
                    text = "Aluer",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        AppPage.entries.forEach { item ->
            val selected = item == page
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(item) },
                icon = { NavGlyph(item, MaterialTheme.colorScheme.onSurface) },
                label = {
                    Text(
                        text = navLabel(item),
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                },
                alwaysShowLabel = true,
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

/**
 * 顶栏：页面标题、连接状态、自动刷新开关、刷新间隔、主题切换与手动刷新。
 */
@Composable
private fun AluerTopBar(
    appState: AppState,
    page: AppPage,
    connection: com.aluer.desktop.state.ConnectionStatus,
    streamState: StreamState,
    embeddedState: EmbeddedState,
    darkTheme: Boolean,
    autoRefresh: Boolean,
    intervalSeconds: Int,
) {
    val topState: Pair<String, String> = when {
        streamState is StreamState.Connected -> "实时流" to "success"
        connection.kind == ConnectionKind.CONNECTED -> "轮询" to "success"
        streamState is StreamState.Reconnecting -> "SSE 重连中" to "warning"
        connection.kind == ConnectionKind.CONNECTING || streamState is StreamState.Connecting -> "连接中" to "warning"
        connection.kind == ConnectionKind.DEGRADED -> "连接异常" to "warning"
        else -> "未连接" to "critical"
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().height(AluerDensity.topBarHeight),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = AluerSpacing.xl),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AluerSpacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = page.title, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                Text(
                    text = page.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            // 内嵌引擎状态仅在相关时出现，避免远程连接场景占位。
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
            // 连接状态胶囊：优先展示 SSE，其次 HTTP 轮询/异常。
            Surface(
                shape = RoundedCornerShape(50),
                color = LocalAluerSemanticColors.current.colorFor(topState.second).copy(alpha = 0.14f),
                border = BorderStroke(
                    1.dp,
                    LocalAluerSemanticColors.current.colorFor(topState.second).copy(alpha = 0.35f),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(topState.second, size = 7.dp)
                    Text(
                        text = topState.first,
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalAluerSemanticColors.current.colorFor(topState.second),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("自动刷新", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Switch(
                    checked = autoRefresh,
                    onCheckedChange = appState::setAutoRefresh,
                    modifier = Modifier.scale(0.8f),
                )
            }
            IntervalMenu(current = intervalSeconds, onSelect = appState::setRefreshInterval)
            OutlinedButton(onClick = { appState.toggleTheme() }) {
                Text(if (darkTheme) "浅色主题" else "深色主题")
            }
            Button(onClick = { appState.refreshCurrent() }) {
                Text("刷新")
            }
        }
    }
}

/** 刷新间隔下拉菜单（3 / 5 / 10 / 30 / 60 秒，并保留当前自定义值）。 */
@Composable
private fun IntervalMenu(current: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val options = remember(current) {
        (listOf(3, 5, 10, 30, 60) + current).distinct().sorted()
    }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text("间隔 ${current}s")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { seconds ->
                DropdownMenuItem(
                    text = { Text(if (seconds == current) "✓ ${seconds} 秒" else "$seconds 秒") },
                    onClick = {
                        expanded = false
                        onSelect(seconds)
                    },
                )
            }
        }
    }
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
