package com.aluer.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.aluer.desktop.cli.LaunchArgs
import com.aluer.desktop.config.SettingsStore
import com.aluer.desktop.state.AppState
import com.aluer.desktop.ui.AluerDesktopApp
import java.awt.Dimension
import kotlin.system.exitProcess

const val DESKTOP_APP_TITLE = "Aluer Nebula Console"

/**
 * Compose Multiplatform Desktop 客户端入口。
 *
 * 启动顺序：
 * 1. 解析 `--engine-url`、`--token`、`--embedded`、`--engine-jar`、`--port`；
 * 2. 读取 `~/.aluer/desktop-settings.json` 并合并命令行覆盖项；
 * 3. 创建 [AppState]（立即发起 SSE/轮询）；
 * 4. 若启用内嵌模式，异步拉起 serverguard.jar 子进程，就绪后自动切换引擎地址并重连；
 * 5. 打开 Material 3 窗口；关闭窗口或 JVM 退出时回收 SSE 与内嵌子进程。
 *
 * 令牌只存在于内存与 0600 权限的设置文件中，入口不打印任何参数值。
 */
fun main(args: Array<String>) {
    val launchArgs = try {
        LaunchArgs.parse(args)
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message ?: "命令行参数不合法")
        System.err.println(LaunchArgs.USAGE)
        exitProcess(2)
    }

    val settingsStore = SettingsStore()
    val initialSettings = settingsStore.load().mergedWith(launchArgs)
    val appState = AppState(initialSettings = initialSettings, settingsStore = settingsStore)

    // JVM 被 SIGTERM 等外部信号终止时也确保内嵌引擎子进程被回收。
    val shutdownHook = Thread({ appState.shutdown() }, "aluer-desktop-shutdown")
    runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }

    if (initialSettings.embedded) {
        appState.startEmbedded(
            jarPath = initialSettings.engineJarPath,
            workingDir = initialSettings.workingDir,
            port = initialSettings.embeddedPort,
        )
    }

    application {
        Window(
            onCloseRequest = {
                runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
                appState.shutdown()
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
