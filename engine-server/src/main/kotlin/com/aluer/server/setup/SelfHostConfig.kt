package com.aluer.server.setup

import com.aluer.audit.SecurityAuditService
import com.aluer.config.AluerProperties
import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import com.aluer.paths.AluerPaths
import com.aluer.selfhost.AgentPluginProvisioner
import com.aluer.selfhost.EnginePortProvider
import com.aluer.selfhost.EulaService
import com.aluer.selfhost.ManagedJavaRuntimeManager
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.PaperDownloadService
import com.aluer.selfhost.SelfHostLogSink
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.ServerInstanceManager
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.selfhost.ServerPropertiesStore
import com.aluer.selfhost.geyser.GeyserCatalogClient
import com.aluer.selfhost.geyser.GeyserProvisioner
import com.aluer.selfhost.platform.PlatformCatalogService
import com.aluer.server.MinecraftAgentGateway
import com.aluer.server.logs.LogHub
import com.aluer.server.logs.LogSecretRedactor
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.web.context.WebServerApplicationContext
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import java.nio.file.Path

/**
 * 自托管/多实例模块的 Spring 装配。
 *
 * <p>selfhost 模块本身不依赖 Spring；这里集中创建多实例注册表、每实例运行时所需共享服务、
 * Java 托管运行时管理器，并把默认实例的 [SelfHostedSetupService] 暴露为旧单实例接口的兼容 Bean。</p>
 */
@Configuration(proxyBeanMethods = false)
class SelfHostConfig {

    @Bean
    fun selfHostLogSink(logHub: LogHub): SelfHostLogSink = SelfHostLogSink { entry ->
        logHub.publish(entry)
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
    fun serverInstanceStore(
        config: ServerGuardConfig,
        properties: AluerProperties,
    ): ServerInstanceStore {
        val configured = config.selfhost.statePath.trim()
        val path = if (configured.isNotEmpty()) Path.of(configured) else AluerPaths.instancesStateFile()
        val baseDir = resolveBaseDir(properties)
        val serverRoot = AluerPaths.serverRoot(baseDir)
        val legacyFile = AluerPaths.dataDirPath(baseDir).resolve("selfhost.json")
        return ServerInstanceStore(path = path, serverRoot = serverRoot, legacyStateFile = legacyFile)
    }

    @Bean
    fun paperApiClient(config: ServerGuardConfig): PaperApiClient = PaperApiClient(
        apiBaseUrl = config.selfhost.paper.apiBaseUrl,
        preferredVersion = config.selfhost.preferredVersion,
        cacheTtlSeconds = config.selfhost.apiCacheSeconds.toLong().coerceAtLeast(0),
    )

    @Bean
    fun platformCatalogService(config: ServerGuardConfig): PlatformCatalogService = PlatformCatalogService(
        fillBaseUrl = config.selfhost.paper.apiBaseUrl.ifBlank { "https://fill.papermc.io/v3" },
        cacheTtlSeconds = config.selfhost.apiCacheSeconds.toLong().coerceAtLeast(0),
    )

    @Bean
    fun geyserCatalogClient(): GeyserCatalogClient = GeyserCatalogClient()

    @Bean
    fun geyserProvisioner(catalog: GeyserCatalogClient): GeyserProvisioner = GeyserProvisioner(catalog = catalog)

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
    fun managedJavaRuntimeManager(
        config: ServerGuardConfig,
        properties: AluerProperties,
    ): ManagedJavaRuntimeManager {
        val baseDir = resolveBaseDir(properties)
        return ManagedJavaRuntimeManager(
            javaRoot = AluerPaths.managedJavaRoot(AluerPaths.dataDirPath(baseDir)),
            cacheDir = AluerPaths.cacheDir(AluerPaths.dataDirPath(baseDir)).resolve("java"),
            autoProvision = config.selfhost.isAutoProvisionJava,
        )
    }

    @Bean
    fun serverInstanceManager(
        store: ServerInstanceStore,
        config: ServerGuardConfig,
        paperApiClient: PaperApiClient,
        downloadService: PaperDownloadService,
        eulaService: EulaService,
        serverPropertiesStore: ServerPropertiesStore,
        pluginProvisioner: AgentPluginProvisioner,
        logHub: LogHub,
        gateway: MinecraftAgentGateway,
        enginePortProvider: EnginePortProvider,
        logSecretRedactor: LogSecretRedactor,
        auditProvider: ObjectProvider<SecurityAuditService>,
        managedJavaManager: ManagedJavaRuntimeManager,
        platformCatalog: PlatformCatalogService,
        geyserProvisioner: GeyserProvisioner,
        properties: AluerProperties,
    ): ServerInstanceManager = ServerInstanceManager(
        store = store,
        config = config,
        paperApiClient = paperApiClient,
        downloadService = downloadService,
        eulaService = eulaService,
        serverPropertiesStore = serverPropertiesStore,
        pluginProvisioner = pluginProvisioner,
        logPublisher = { entry -> logHub.publish(entry) },
        agentConnectedProvider = { agentId -> gateway.isAgentConnected(agentId) },
        enginePortProvider = enginePortProvider,
        secretRegistrar = { secret -> logSecretRedactor.registerSecret(secret) },
        auditHook = { category, player, action, details ->
            auditProvider.ifAvailable?.logEvent(category, player, action, details)
        },
        managedJavaManager = managedJavaManager,
        platformCatalog = platformCatalog,
        geyserProvisioner = geyserProvisioner,
    )

    /** 旧单实例 API/Bean 兼容：委托默认实例。 */
    @Bean
    fun selfHostedSetupService(manager: ServerInstanceManager): SelfHostedSetupService =
        manager.defaultSetupService()

    private fun resolveBaseDir(properties: AluerProperties): Path {
        val configuredHome = properties.home.trim().ifEmpty {
            System.getenv(AluerPaths.HOME_ENV)?.trim().orEmpty().ifEmpty {
                System.getProperty(AluerPaths.HOME_PROPERTY, "").trim()
            }
        }
        return AluerPaths.resolveAluerBaseDir(configuredHome = configuredHome.ifEmpty { null })
    }
}
