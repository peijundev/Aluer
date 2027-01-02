package com.aluer.desktop.app

import com.aluer.ServerGuardApplication
import com.aluer.desktop.DesktopFatalError
import com.aluer.paths.AluerPaths
import kotlin.system.exitProcess

/**
 * 桌面原生包入口。
 *
 * WHY：默认的 [ServerGuardApplication] 同时服务 CLI、服务端和 GUI 三种形态；原生桌面包需要
 * 固定 GUI 语义、无终端运行、用户级数据目录、独立本地端口与单实例保护。这里只设置打包模式
 * 和进程级默认值，真正的 Spring Boot/Compose 启动仍复用同一个主类，避免维护两套应用逻辑。
 */
object DesktopEntrypoint {
    const val GUI_FLAG: String = "--gui"
    const val SHELL_ENABLED_PROPERTY: String = "spring.shell.interactive.enabled"
    const val PORT_PROPERTY: String = "server.port"
    const val AWT_TOOLKIT_PROPERTY: String = "awt.toolkit.name"
    const val AWT_TOOLKIT_ENV: String = "ALUER_AWT_TOOLKIT"

    /** 原生桌面包默认进入 desktop Profile；显式 Spring Profile/SVC 仍由 [ServerGuardApplication] 处理。 */
    @JvmStatic
    fun desktopArgs(args: Array<String>): Array<String> =
        arrayOf(GUI_FLAG) + args.filterNot { it == GUI_FLAG }

    @JvmStatic
    fun main(args: Array<String>) {
        System.setProperty(AluerPaths.PACKAGED_PROPERTY, "true")
        // 原生包从图形启动器启动时没有可交互终端，不启动 Spring Shell，避免与 GUI 争抢标准输入。
        System.setProperty(SHELL_ENABLED_PROPERTY, "false")
        // 本地引擎选空闲端口；显式 --server.port 仍由命令行参数覆盖。
        if (args.none { it == "--$PORT_PROPERTY" || it.startsWith("--$PORT_PROPERTY=") }) {
            System.setProperty(PORT_PROPERTY, "0")
        }
        // Wayland 回退/强制选择：只接受 JBR 支持的 WLToolkit/XToolkit；未设置时使用 JBR 默认。
        System.getenv(AWT_TOOLKIT_ENV)?.trim()?.takeIf { it.isNotEmpty() }?.let { toolkit ->
            System.setProperty(AWT_TOOLKIT_PROPERTY, toolkit)
        }

        val dataDir = runCatching { AluerPaths.dataDirPath() }.getOrNull()
        if (dataDir != null) {
            when (val lock = DesktopInstanceLock.acquire(dataDir)) {
                DesktopInstanceLock.Result.Acquired -> Unit
                DesktopInstanceLock.Result.AlreadyRunning -> {
                    DesktopFatalError.showDialog(
                        "Aluer 已在运行",
                        "已有一个 Aluer 实例使用数据目录：\n$dataDir\n\n请切换到已打开的窗口；如需并行运行，请为另一个实例设置不同的 ALUER_HOME。",
                    )
                    exitProcess(0)
                }
                is DesktopInstanceLock.Result.Failed -> {
                    // 无法加锁不应阻止首次启动；交给后续启动流程在数据目录写入失败时给出错误。
                    System.err.println("[Aluer] 桌面实例锁不可用：${lock.message}")
                }
            }
        }

        try {
            ServerGuardApplication.main(desktopArgs(args))
        } catch (t: Throwable) {
            DesktopFatalError.report("Aluer 启动失败", t)
            exitProcess(1)
        }
    }
}

fun main(args: Array<String>) = DesktopEntrypoint.main(args)
