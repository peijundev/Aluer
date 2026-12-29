package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.log.LogLevels
import com.aluer.service.RconClient
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

data class TakeoverResult(
    val success: Boolean,
    val listResponse: String?,
    val attempts: Int,
    val message: String,
)

/**
 * RCON 接管服务。
 *
 * 职责：
 * - 将自托管状态应用到核心 [ServerGuardConfig]（workingDir、RCON、agentToken、autoInject、agentJarPath）；
 * - 在超时时间内按 500ms 间隔重试连接 RCON，认证后执行 `list` 验证；
 * - 接管成功后维护断线自动重连；
 * - 记录安装器日志与可选审计事件（不输出任何密码/token 明文）。
 */
open class RconTakeoverService(
    private val config: ServerGuardConfig,
    private val rconClient: RconClient,
    private val logSink: SelfHostLogSink = Slf4jSelfHostLogSink,
    private val secretRegistrar: (String) -> Unit = {},
    private val auditHook: (category: String, player: String, action: String, details: String) -> Unit = { _, _, _, _ -> },
    private val retryIntervalMs: Long = 500L,
    private val reconnectCheckIntervalSeconds: Long = 5L,
    /** 是否把实例状态写回全局 ServerGuardConfig（单实例/默认主实例兼容使用）。 */
    private val syncCoreConfig: Boolean = true,
) {
    @Volatile
    private var takeoverActive: Boolean = false

    @Volatile
    private var scheduler: ScheduledExecutorService? = null

    /** 应用自托管状态到核心配置。 */
    open fun applyState(state: SelfHostedState) {
        if (state.rconPassword.isNotBlank()) {
            config.minecraft.rcon.password = state.rconPassword
            secretRegistrar(state.rconPassword)
        }
        if (state.agentToken.isNotBlank()) {
            config.minecraft.agentToken = state.agentToken
            secretRegistrar(state.agentToken)
        }
        config.minecraft.rcon.setEnabled(true)
        if (state.rconHost.isNotBlank()) {
            config.minecraft.rcon.host = state.rconHost.trim()
        }
        if (state.rconPort in 1..65535) {
            config.minecraft.rcon.port = state.rconPort
        }
        config.minecraft.setAutoInject(true)
        if (state.serverDir.isNotBlank()) {
            config.minecraft.workingDir = state.serverDir
            val jarName = config.minecraft.agentJarName.trim().ifEmpty { AgentPluginProvisioner.DEFAULT_AGENT_JAR_NAME }
            val deployedJar = runCatching { Path.of(state.serverDir).resolve("plugins").resolve(jarName) }.getOrNull()
            if (deployedJar != null && Files.isRegularFile(deployedJar)) {
                config.minecraft.agentJarPath = deployedJar.toString()
            }
        }
    }

    /**
     * 接管 RCON：更新配置 → 重试连接 → 认证后执行 list 验证。
     *
     * @param timeoutSeconds 默认使用 config.serverguard.selfhost.rcon-timeout-seconds
     */
    open fun takeover(state: SelfHostedState, timeoutSeconds: Long? = null): TakeoverResult {
        if (syncCoreConfig) applyState(state)
        val host = state.rconHost.trim().ifEmpty { "127.0.0.1" }
        val port = state.rconPort
        val passwordConfigured = state.rconPassword.isNotBlank()
        if (syncCoreConfig && passwordConfigured) {
            secretRegistrar(state.rconPassword)
            if (state.agentToken.isNotBlank()) secretRegistrar(state.agentToken)
        }
        if (!syncCoreConfig && passwordConfigured) {
            secretRegistrar(state.rconPassword)
            if (state.agentToken.isNotBlank()) secretRegistrar(state.agentToken)
            rconClient.setEndpoint(host, port, state.rconPassword)
        }
        if (!passwordConfigured) {
            val message = "RCON 接管失败：未配置 RCON 密码"
            publishInstallerLog(logSink, LogLevels.ERROR, message)
            audit("RCON_TAKEOVER_FAILED", message)
            return TakeoverResult(false, null, 0, message)
        }
        val timeout = timeoutSeconds?.takeIf { it > 0 }
            ?: config.selfhost.rconTimeoutSeconds.toLong().coerceAtLeast(1)
        val deadline = System.currentTimeMillis() + timeout * 1000L
        var attempts = 0
        var lastError = "未尝试连接"

        while (System.currentTimeMillis() <= deadline) {
            attempts++
            if (rconClient.connect()) {
                val result = runCatching { rconClient.executeCommand("list") }.getOrNull()
                if (result != null && !isRconFailure(result) && result.trim().isNotEmpty()) {
                    takeoverActive = true
                    ensureReconnectMonitor()
                    val message = "RCON 接管成功：$host:$port（认证并验证 list，尝试 $attempts 次）"
                    publishInstallerLog(logSink, LogLevels.INFO, message)
                    audit("RCON_TAKEOVER", "RCON connected host=$host port=$port attempts=$attempts")
                    return TakeoverResult(true, result, attempts, message)
                }
                lastError = "RCON list 验证失败: ${result?.take(120)?.ifBlank { "(空响应)" } ?: "无响应"}"
                rconClient.close()
            } else {
                lastError = "RCON 连接或认证失败"
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            try {
                Thread.sleep(minOf(retryIntervalMs.coerceAtLeast(1), remaining))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                lastError = "RCON 接管被中断"
                break
            }
        }

        takeoverActive = false
        val message = "RCON 接管失败（${timeout}s 超时，尝试 $attempts 次）：$lastError"
        publishInstallerLog(logSink, LogLevels.ERROR, message)
        audit("RCON_TAKEOVER_FAILED", message)
        return TakeoverResult(false, null, attempts, message)
    }

    /** 显式断开 RCON 并暂停自动重连。 */
    open fun disconnect() {
        takeoverActive = false
        runCatching { rconClient.close() }
    }

    open fun isConnected(): Boolean = takeoverActive && rconClient.isConnected()

    /** 停止重连调度并关闭连接（引擎关闭时调用）。 */
    open fun shutdown() {
        disconnect()
        val current = scheduler
        scheduler = null
        if (current != null) {
            current.shutdownNow()
        }
    }

    private fun ensureReconnectMonitor() {
        if (scheduler != null) return
        synchronized(this) {
            if (scheduler != null) return
            val created = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "selfhost-rcon-reconnect").apply { isDaemon = true }
            }
            scheduler = created
            val interval = reconnectCheckIntervalSeconds.coerceAtLeast(1)
            created.scheduleWithFixedDelay({
                try {
                    if (!takeoverActive) return@scheduleWithFixedDelay
                    if (rconClient.isConnected()) {
                        val probe = runCatching { rconClient.executeCommand("list") }.getOrNull()
                        if (probe != null && !isRconFailure(probe) && probe.trim().isNotEmpty()) {
                            return@scheduleWithFixedDelay
                        }
                        rconClient.close()
                    }
                    if (rconClient.connect()) {
                        val verified = runCatching { rconClient.executeCommand("list") }.getOrNull()
                        if (verified != null && !isRconFailure(verified) && verified.trim().isNotEmpty()) {
                            publishInstallerLog(logSink, LogLevels.INFO, "RCON 断线后已自动重连")
                            audit("RCON_RECONNECTED", "RCON connection restored")
                        } else {
                            rconClient.close()
                        }
                    }
                } catch (_: Exception) {
                    // 周期任务不能因单次异常终止
                }
            }, interval, interval, TimeUnit.SECONDS)
        }
    }

    private fun isRconFailure(result: String): Boolean {
        val lower = result.lowercase()
        return lower.startsWith("failed:") || lower.contains("unknown request")
    }

    private fun audit(action: String, details: String) {
        runCatching { auditHook("SELFHOST", "system", action, details) }
    }
}
