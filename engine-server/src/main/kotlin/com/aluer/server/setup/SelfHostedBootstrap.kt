package com.aluer.server.setup

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.setup.SetupPhases
import com.aluer.selfhost.AgentPluginProvisioner
import com.aluer.selfhost.EnginePortProvider
import com.aluer.selfhost.MinecraftServerProcessManager
import com.aluer.selfhost.RconTakeoverService
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.SelfHostedStateStore
import com.aluer.server.logs.LogSecretRedactor
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.nio.file.Path

/**
 * 自托管服务端启动恢复引导。
 *
 * - 启动时读取状态文件，将 workingDir/RCON/agentToken 等应用到核心 ServerGuardConfig，
 *   并把密钥登记到日志脱敏器；
 * - 应用就绪后同步插件 config.yml 的 server-url 为当前引擎实际端口；
 * - 若上次状态为 READY/STOPPED 且 autoStart 开启且服务端未运行（或 RCON 未连接），异步重启并重新接管；
 * - 容器关闭时停止受管服务端并清理 RCON/进程管理器。
 */
@Component
class SelfHostedBootstrap(
    private val config: ServerGuardConfig,
    private val stateStore: SelfHostedStateStore,
    private val setupService: SelfHostedSetupService,
    private val rconTakeover: RconTakeoverService,
    private val pluginProvisioner: AgentPluginProvisioner,
    private val processManager: MinecraftServerProcessManager,
    private val enginePortProvider: EnginePortProvider,
) {
    private val logger = LoggerFactory.getLogger(SelfHostedBootstrap::class.java)

    @PostConstruct
    fun init() {
        val state = stateStore.load() ?: return
        registerSecrets(state)
        runCatching { rconTakeover.applyState(state) }
            .onFailure { logger.warn("应用自托管状态到核心配置失败: {}", it.message) }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun onApplicationReady() {
        val state = stateStore.load() ?: return
        val enginePort = runCatching { enginePortProvider.port() }.getOrDefault(8080)
        if (state.serverDir.isNotBlank()) {
            val serverUrl = "ws://127.0.0.1:$enginePort/agent/v2"
            runCatching { pluginProvisioner.syncServerUrl(Path.of(state.serverDir), serverUrl) }
                .onFailure { logger.debug("同步 Agent 插件 server-url 失败: {}", it.message) }
        }
        runCatching { rconTakeover.applyState(state) }

        if (!config.selfhost.isEnabled()) {
            return
        }
        if ((state.phase == SetupPhases.READY || state.phase == SetupPhases.STOPPED) && state.autoStart) {
            val running = processManager.isRunning()
            val connected = rconTakeover.isConnected()
            if (!running || !connected) {
                logger.info(
                    "检测到自托管服务端状态为 READY（running={}，rconConnected={}），异步恢复启动并接管",
                    running,
                    connected,
                )
                try {
                    setupService.initialize()
                } catch (e: Exception) {
                    logger.warn("自托管服务端自动恢复启动失败: {}", e.message)
                }
            }
        }
    }

    @PreDestroy
    fun shutdown() {
        runCatching { setupService.shutdown() }
        runCatching { rconTakeover.shutdown() }
        runCatching { processManager.shutdown() }
    }

    private fun registerSecrets(state: com.aluer.selfhost.SelfHostedState) {
        LogSecretRedactor.registerSecret(state.rconPassword)
        LogSecretRedactor.registerSecret(state.agentToken)
    }
}
