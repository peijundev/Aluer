package com.aluer.server.desktop

import com.aluer.config.ServerGuardConfig
import com.aluer.desktop.DesktopFatalError
import com.aluer.desktop.launchAluerDesktopInProcess
import com.aluer.launcher.AluerProfiles
import com.aluer.paths.AluerPaths
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.web.context.WebServerApplicationContext
import org.springframework.boot.SpringApplication
import org.springframework.context.ApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Profile
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * desktop Profile 下的 Compose GUI 启动器。
 *
 * <p>作为高优先级的 [ApplicationRunner] 在交互式 Spring Shell 之前运行：在独立线程中打开 GUI，
 * 本方法立即返回，主线程随后按标准 Spring Shell 流程进入终端提示符，因此终端与 GUI 同时可用。
 * 窗口关闭后通过回调关闭 Spring 上下文（触发 @PreDestroy 优雅停止受管 Paper 与调度器）并退出进程。</p>
 */
@Component
@Profile(AluerProfiles.DESKTOP)
@ConditionalOnProperty(prefix = "aluer.desktop", name = ["enabled"], havingValue = "true", matchIfMissing = true)
@Order(Ordered.HIGHEST_PRECEDENCE)
class DesktopGuiLauncher(
    private val applicationContext: ApplicationContext,
    private val config: ServerGuardConfig,
) : ApplicationRunner {
    private val logger = LoggerFactory.getLogger(DesktopGuiLauncher::class.java)
    private val exiting = AtomicBoolean(false)

    override fun run(args: ApplicationArguments) {
        val baseUrl = "http://${resolveHost()}:${resolvePort()}"
        val token = config.dashboard.apiToken.trim()
        val uiThread = Thread({
            try {
                launchAluerDesktopInProcess(baseUrl, token) {
                    exitApplication()
                }
            } catch (t: Throwable) {
                logger.error(
                    "Aluer GUI 启动失败：{}",
                    t.message ?: t.javaClass.name,
                    t,
                )
                if (AluerPaths.isPackaged()) {
                    // 原生桌面包没有可用的交互式终端；不能像 JAR 模式那样静默退回 CLI。
                    DesktopFatalError.report("Aluer 桌面界面启动失败", t)
                    exitApplication(failureCode = 1)
                    return@Thread
                }
                logger.info("继续以终端 CLI 模式运行")
            }
        }, "aluer-desktop-ui")
        uiThread.isDaemon = false
        uiThread.start()
        logger.info("Compose GUI 已启动，连接引擎 {}", baseUrl)
    }

    private fun exitApplication(failureCode: Int? = null) {
        if (!exiting.compareAndSet(false, true)) return
        val code = runCatching {
            val context = applicationContext
            if (context is ConfigurableApplicationContext) SpringApplication.exit(context) else 0
        }.getOrElse {
            logger.warn("关闭 Spring 上下文时出现异常: {}", it.message)
            1
        }
        exitProcess(failureCode ?: code)
    }

    private fun resolvePort(): Int {
        val webPort = (applicationContext as? WebServerApplicationContext)?.webServer?.port
        if (webPort != null && webPort > 0) return webPort
        val environment = applicationContext.environment
        return environment.getProperty("local.server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: environment.getProperty("server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: 8080
    }

    private fun resolveHost(): String {
        val raw = applicationContext.environment.getProperty("server.address").orEmpty().trim()
        if (raw.isEmpty() || raw == "0.0.0.0" || raw == "::" || raw == "[::]") return "127.0.0.1"
        if (raw == "localhost" || raw == "127.0.0.1") return "127.0.0.1"
        if (raw == "::1" || raw == "[::1]") return "[::1]"
        return raw
    }
}
