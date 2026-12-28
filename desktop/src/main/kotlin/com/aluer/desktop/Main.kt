package com.aluer.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.aluer.desktop.config.DesktopSettings
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerDesktopApp
import java.awt.Dimension

const val DESKTOP_APP_TITLE = "Aluer Nebula Console"

/**
 * 在 Aluer 本体 JVM 内启动 Compose GUI（与 Spring Boot 引擎 / Spring Shell 终端同进程）。
 *
 * WHY：Aluer 只发布两个产物——本体 `serverguard.jar`（GUI + CLI 合一）与 Agent 插件
 * `serverguard-agent.jar`。合并模式不再另起桌面进程或内嵌子进程，而是由 [com.aluer.launcher.AluerLauncher]
 * 在后台线程启动 Spring Boot 引擎，就绪后把实际监听地址与访问令牌传入本函数，在调用线程（主线程）
 * 运行 Compose 事件循环；窗口关闭时本函数返回，由启动器关闭 Spring 上下文并退出 JVM。
 *
 * @param engineUrl 已就绪的本机引擎地址（如 `http://127.0.0.1:8080`）
 * @param token 引擎 API 访问令牌（来自引擎配置；空串表示未启用令牌）
 */
fun launchAluerDesktopInProcess(engineUrl: String, token: String) {
    val settingsStore = SettingsStore()
    val stored = settingsStore.load()
    // 保留用户既有主题/刷新偏好，但连接目标固定为当前合并进程内的引擎。
    val initialSettings = stored.copy(
        engineUrl = engineUrl,
        token = token,
        launchMode = DesktopSettings.MODE_REMOTE,
        embedded = false,
    ).normalized()
    val appState = AppState(initialSettings = initialSettings, settingsStore = settingsStore)
    appState.startLogStreaming()

    application {
        Window(
            onCloseRequest = {
                runCatching { appState.shutdown() }
                exitApplication()
            },
            title = DESKTOP_APP_TITLE,
            state = rememberWindowState(width = 1440.dp, height = 900.dp),
        ) {
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(1180, 720)
            }
            AluerDesktopApp(appState)
        }
    }
}
