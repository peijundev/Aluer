package com.aluer.server.setup

import com.aluer.audit.SecurityAuditService
import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import com.aluer.selfhost.AgentPluginProvisioner
import com.aluer.selfhost.EnginePortProvider
import com.aluer.selfhost.EulaService
import com.aluer.selfhost.MinecraftServerProcessManager
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.PaperDownloadService
import com.aluer.selfhost.RconTakeoverService
import com.aluer.selfhost.SelfHostLogSink
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.SelfHostedStateStore
import com.aluer.selfhost.ServerPropertiesStore
import com.aluer.server.MinecraftAgentGateway
import com.aluer.server.logs.EngineLogHub
import com.aluer.server.logs.LogSecretRedactor
import com.aluer.service.RconClient
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.web.context.WebServerApplicationContext
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.nio.file.Path

/**
 * 自托管安装模块的 Spring 装配。
 *
 * selfhost 模块本身不依赖 Spring，这里集中创建 Bean 并接入引擎日志总线、
 * 密钥脱敏、审计服务与 Agent 连接状态。
 */
@Configuration(proxyBeanMethods = false)
class SelfHostConfig {

    @Bean
    fun selfHostLogSink(): SelfHostLogSink = SelfHostLogSink { entry ->
        EngineLogHub.hub.publish(entry)
    }

    @Bean
    fun selfHostEnginePortProvider(
        context: ApplicationContext,
        environment: Environment,
    ): EnginePortProvider = EnginePortProvider {
        val webPort = (context as? WebServerApplicationContext)?.webServer?.port
        if (webPort != null && webPort > 0) {
            webPort
        } else {
            environment.getProperty("local.server.port")?.toIntOrNull()?.takeIf { it > 0 }
                ?: environment.getProperty("server.port")?.toIntOrNull()?.takeIf { it > 0 }
                ?: 8080
        }
    }

    @Bean
    fun selfHostedStateStore(config: ServerGuardConfig): SelfHostedStateStore {
        val configured = config.selfhost.statePath.trim()
        val path = if (configured.isNotEmpty()) Path.of(configured) else SelfHostedStateStore.defaultPath()
        return SelfHostedStateStore(path)
    }

    @Bean
    fun paperApiClient(config: ServerGuardConfig): PaperApiClient = PaperApiClient(
        apiBaseUrl = config.selfhost.paper.apiBaseUrl,
        preferredVersion = config.selfhost.preferredVersion,
        cacheTtlSeconds = config.selfhost.apiCacheSeconds.toLong().coerceAtLeast(0),
    )

    @Bean
    fun paperDownloadService(): PaperDownloadService = PaperDownloadService()

    @Bean
    fun eulaService(): EulaService = EulaService()

    @Bean
    fun serverPropertiesStore(): ServerPropertiesStore = ServerPropertiesStore()

    @Bean
    fun agentPluginProvisioner(deployService: AgentDeployService): AgentPluginProvisioner =
        AgentPluginProvisioner(deployService)

    @Bean
    fun minecraftServerProcessManager(
        logSink: SelfHostLogSink,
        config: ServerGuardConfig,
    ): MinecraftServerProcessManager = MinecraftServerProcessManager(
        logSink = logSink,
        defaultStartupTimeoutSeconds = config.selfhost.startupTimeoutSeconds.toLong().takeIf { it > 0 } ?: 180L,
    )

    @Bean
    fun rconTakeoverService(
        config: ServerGuardConfig,
        rconClient: RconClient,
        logSink: SelfHostLogSink,
        auditProvider: ObjectProvider<SecurityAuditService>,
    ): RconTakeoverService = RconTakeoverService(
        config = config,
        rconClient = rconClient,
        logSink = logSink,
        secretRegistrar = { secret -> LogSecretRedactor.registerSecret(secret) },
        auditHook = { category, player, action, details ->
            auditProvider.ifAvailable?.logEvent(category, player, action, details)
        },
    )

    @Bean
    fun selfHostedSetupService(
        config: ServerGuardConfig,
        stateStore: SelfHostedStateStore,
        paperApiClient: PaperApiClient,
        downloadService: PaperDownloadService,
        eulaService: EulaService,
        serverPropertiesStore: ServerPropertiesStore,
        pluginProvisioner: AgentPluginProvisioner,
        processManager: MinecraftServerProcessManager,
        rconTakeover: RconTakeoverService,
        logSink: SelfHostLogSink,
        gateway: MinecraftAgentGateway,
        enginePortProvider: EnginePortProvider,
    ): SelfHostedSetupService = SelfHostedSetupService(
        config = config,
        stateStore = stateStore,
        paperApiClient = paperApiClient,
        downloadService = downloadService,
        eulaService = eulaService,
        serverPropertiesStore = serverPropertiesStore,
        pluginProvisioner = pluginProvisioner,
        processManager = processManager,
        rconTakeover = rconTakeover,
        logSink = logSink,
        agentConnectedProvider = { agentId -> gateway.isAgentConnected(agentId) },
        enginePortProvider = enginePortProvider,
        secretRegistrar = { secret -> LogSecretRedactor.registerSecret(secret) },
    )
}
