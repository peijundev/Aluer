package com.aluer.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerDesktopApp
import java.awt.Dimension

const val DESKTOP_APP_TITLE = "Aluer ServerUtility"

/**
 * 在 Aluer 本体 JVM 内启动 Compose GUI（与 Spring Boot 引擎 / Spring Shell 终端同进程）。
 *
 * WHY：Aluer 只发布两个产物——本体 `serverguard.jar`（GUI + CLI 合一）与 Agent 插件
 * `serverguard-agent.jar`。合并模式不再另起桌面进程或内嵌子进程，而是由 desktop Profile 下的
 * [com.aluer.server.desktop.DesktopGuiLauncher] 作为 Spring Bean 在独立线程调用本函数，
 * 传入实际监听地址与访问令牌；窗口关闭时本函数返回并回调 onExit，由 Spring 侧关闭上下文并退出 JVM。
 *
 * @param engineUrl 已就绪的本机引擎地址（如 `http://127.0.0.1:8080`）
 * @param token 引擎 API 访问令牌（来自引擎配置；空串表示未启用令牌）
 * @param onExit GUI 事件循环结束（窗口关闭）后的回调；由 Spring 侧负责关闭上下文与退出进程
 */
fun launchAluerDesktopInProcess(engineUrl: String, token: String, onExit: () -> Unit = {}) {
    val settingsStore = SettingsStore()
    val stored = settingsStore.load()
    // 保留主题/刷新偏好与已保存的远程目标；未配置远程目标时连接当前进程内引擎。
    val initialSettings = DesktopSettings.resolveInitialSettings(stored, engineUrl, token)
    val appState = AppState(initialSettings = initialSettings, settingsStore = settingsStore)
    appState.startLogStreaming()

    application(exitProcessOnExit = false) {
        val exitGracefully: () -> Unit = {
            runCatching { appState.shutdown() }
            javax.swing.SwingUtilities.invokeLater { exitApplication() }
        }
        Window(
            onCloseRequest = { appState.shutdownApplication(exitGracefully) },
            title = DESKTOP_APP_TITLE,
            icon = painterResource("logo.png"),
            state = rememberWindowState(width = 1440.dp, height = 900.dp),
        ) {
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(1180, 720)
            }
            AluerDesktopApp(appState, onExitApplication = exitGracefully)
        }
    }
    onExit()
}
