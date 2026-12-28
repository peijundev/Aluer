package com.aluer.launcher

import com.aluer.ServerGuardApplication
import com.aluer.desktop.launchAluerDesktopInProcess
import org.springframework.boot.SpringApplication
import org.springframework.boot.web.context.WebServerApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import java.awt.GraphicsEnvironment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * Aluer 本体统一入口：同一个 `serverguard.jar` 同时提供 Spring Boot/Spring Shell CLI 与 Compose GUI。
 *
 * 启动策略：
 * - 默认在存在图形显示环境时同时启动终端（Spring Boot 日志 + Spring Shell）与 GUI；
 *   无显示环境（服务器、systemd、容器、无头 CI）自动只启动 CLI。
 * - `--headless` / `--no-gui` / `--cli` 强制仅 CLI；`--gui` 强制启用 GUI（即使未探测到显示环境，
 *   由 Compose 自行报错并回退/提示）。
 * - GUI 模式下先在后台线程运行 [ServerGuardApplication.start]（保留终端日志与 Spring Shell），
 *   待 Web 容器与 Spring 上下文就绪后取实际端口和 API 令牌，再在主线程启动 Compose；
 *   关闭 GUI 后关闭 Spring 上下文并退出进程。
 * - 纯 CLI 模式下行为与原先 `com.aluer.ServerGuardApplication` 完全一致。
 */
object AluerLauncher {
    private const val STARTUP_WAIT_SECONDS = 180L

    /** JVM 入口。 */
    @JvmStatic
    fun main(args: Array<String>) {
        val parsed = parseArgs(args)
        if (!parsed.gui) {
            ServerGuardApplication.start(parsed.springArgs.toTypedArray())
            return
        }

        // 合并 GUI 的本地产品默认开启自托管入口；显式环境变量/系统属性优先。
        enableSelfHostForLocalGui()

        val contextRef = AtomicReference<ConfigurableApplicationContext?>()
        val failureRef = AtomicReference<Throwable?>()
        val ready = CountDownLatch(1)
        val engineThread = Thread({
            try {
                // Spring Shell 交互式 runner 会阻塞 SpringApplication.run 直到终端退出；
                // 使用 ApplicationStartedEvent 回调在 Web 容器就绪后立即通知主线程启动 GUI。
                ServerGuardApplication.start(parsed.springArgs.toTypedArray()) { started ->
                    contextRef.set(started)
                    ready.countDown()
                }
                ready.countDown()
            } catch (t: Throwable) {
                failureRef.set(t)
                ready.countDown()
            }
        }, "aluer-engine-main")
        engineThread.isDaemon = false
        engineThread.start()

        if (!ready.await(STARTUP_WAIT_SECONDS, TimeUnit.SECONDS)) {
            System.err.println("Aluer 引擎启动超时（${STARTUP_WAIT_SECONDS} 秒）")
            exitProcess(1)
        }
        val context = contextRef.get()
        if (context == null) {
            System.err.println("Aluer 引擎启动失败：")
            failureRef.get()?.printStackTrace()
            exitProcess(1)
        }

        val port = resolvePort(context)
        val host = resolveHost(context)
        val token = context.environment.getProperty("serverguard.dashboard.api-token", "").trim()
        val baseUrl = "http://$host:$port"

        try {
            launchAluerDesktopInProcess(baseUrl, token)
        } catch (t: Throwable) {
            System.err.println("Aluer GUI 启动失败，继续以终端 CLI 模式运行：${t.message ?: t.javaClass.name}")
            // 不关闭 Spring 上下文，保持 Spring Shell / Web 服务运行（CLI 回退）。
            return
        }

        runCatching { SpringApplication.exit(context) }
        runCatching { context.close() }
        exitProcess(0)
    }

    private data class ParsedArgs(
        val springArgs: List<String>,
        val gui: Boolean,
    )

    private fun parseArgs(args: Array<String>): ParsedArgs {
        val springArgs = ArrayList<String>(args.size)
        var forceGui = false
        var forceHeadless = false
        for (arg in args) {
            when (arg) {
                "--gui" -> forceGui = true
                "--headless", "--no-gui", "--cli" -> forceHeadless = true
                else -> springArgs.add(arg)
            }
        }
        val envHeadless = isTrueEnv("ALUER_HEADLESS") || isTrueEnv("SERVERGUARD_HEADLESS")
        val gui = !forceHeadless && !envHeadless && (forceGui || isGuiEnvironmentAvailable())
        return ParsedArgs(springArgs, gui)
    }

    private fun isTrueEnv(name: String): Boolean {
        val value = System.getenv(name)?.trim()?.lowercase().orEmpty()
        return value == "1" || value == "true" || value == "yes"
    }

    private fun isGuiEnvironmentAvailable(): Boolean {
        if (runCatching { GraphicsEnvironment.isHeadless() }.getOrDefault(true)) return false
        val os = System.getProperty("os.name").orEmpty().lowercase()
        if (os.contains("win") || os.contains("mac")) return true
        return !System.getenv("DISPLAY").isNullOrBlank() || !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()
    }

    private fun enableSelfHostForLocalGui() {
        if (!System.getenv("SERVERGUARD_SELFHOST_ENABLED").isNullOrBlank()) return
        if (!System.getProperty("serverguard.selfhost.enabled").isNullOrBlank()) return
        System.setProperty("serverguard.selfhost.enabled", "true")
    }

    private fun resolvePort(context: ConfigurableApplicationContext): Int {
        (context as? WebServerApplicationContext)?.webServer?.port?.takeIf { it > 0 }?.let { return it }
        return context.environment.getProperty("local.server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: context.environment.getProperty("server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: 8080
    }

    private fun resolveHost(context: ConfigurableApplicationContext): String {
        val raw = context.environment.getProperty("server.address").orEmpty().trim()
        if (raw.isEmpty() || raw == "0.0.0.0" || raw == "::" || raw == "[::]") return "127.0.0.1"
        if (raw == "localhost" || raw == "127.0.0.1" || raw == "::1") return if (raw == "::1") "[::1]" else "127.0.0.1"
        return raw
    }
}
