package com.aluer.server.setup

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.setup.SetupPhases
import com.aluer.selfhost.AgentPluginProvisioner
import com.aluer.selfhost.EnginePortProvider
import com.aluer.selfhost.ServerInstanceManager
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.server.logs.LogSecretRedactor
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.nio.file.Path

/**
 * 多实例自托管启动恢复引导。
 *
 * - 启动时把各实例状态中的密钥登记到日志脱敏器，并同步默认主实例配置到核心 [ServerGuardConfig]；
 * - 以早于 Spring Shell 的有序 [ApplicationRunner] 为每个实例同步插件 `server-url`；
 * - 对 `autoStart=true` 且状态为 READY/STOPPED 且未运行/RCON 未连接的实例异步恢复启动并接管；
 * - 容器关闭时停止全部实例进程并清理 RCON/进程管理器。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1000)
class SelfHostedBootstrap(
    private val config: ServerGuardConfig,
    private val store: ServerInstanceStore,
    private val manager: ServerInstanceManager,
    private val pluginProvisioner: AgentPluginProvisioner,
    private val enginePortProvider: EnginePortProvider,
    private val logSecretRedactor: LogSecretRedactor,
) : ApplicationRunner {
    private val logger = LoggerFactory.getLogger(SelfHostedBootstrap::class.java)

    @PostConstruct
    fun init() {
        for (instance in store.list()) {
            registerSecrets(instance.state.rconPassword, instance.state.agentToken)
        }
        val defaultInstance = store.defaultInstance() ?: return
        runCatching { manager.managed(defaultInstance.id).rconTakeover.applyState(defaultInstance.state) }
            .onFailure { logger.warn("应用默认实例自托管配置失败: {}", it.message) }
    }

    override fun run(args: ApplicationArguments) {
        val enginePort = runCatching { enginePortProvider.port() }.getOrDefault(8080)
        val serverUrl = "ws://127.0.0.1:$enginePort/agent/v2"
        for (instance in store.list()) {
            val state = instance.state
            registerSecrets(state.rconPassword, state.agentToken)
            if (state.serverDir.isNotBlank()) {
                runCatching { pluginProvisioner.syncServerUrl(Path.of(state.serverDir), serverUrl) }
                    .onFailure { logger.debug("同步实例 {} Agent server-url 失败: {}", instance.id, it.message) }
            }
            if (store.defaultInstanceId() == instance.id) {
                runCatching { manager.managed(instance.id).rconTakeover.applyState(state) }
                    .onFailure { logger.debug("应用主实例配置失败: {}", it.message) }
            }
            if (!config.selfhost.isEnabled()) continue
            if ((state.phase == SetupPhases.READY || state.phase == SetupPhases.STOPPED) && state.autoStart) {
                val managed = manager.managed(instance.id)
                val running = managed.processManager.isRunning()
                val connected = managed.rconTakeover.isConnected()
                if (!running || !connected) {
                    logger.info(
                        "检测到实例 {} 状态为 READY/STOPPED（running={}，rconConnected={}），异步恢复启动并接管",
                        instance.id, running, connected,
                    )
                    try {
                        managed.setupService.initialize()
                    } catch (e: Exception) {
                        logger.warn("实例 {} 自托管恢复启动失败: {}", instance.id, e.message)
                    }
                }
            }
        }
    }

    @PreDestroy
    fun shutdown() {
        runCatching { manager.shutdown() }
    }

    private fun registerSecrets(rconPassword: String, agentToken: String) {
        logSecretRedactor.registerSecret(rconPassword)
        logSecretRedactor.registerSecret(agentToken)
    }
}
