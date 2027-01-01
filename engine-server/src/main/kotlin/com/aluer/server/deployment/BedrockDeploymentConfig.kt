package com.aluer.server.deployment

import com.aluer.bedrock.bds.BdsTargetModule
import com.aluer.bedrock.common.BedrockJavaRuntimeProvisioner
import com.aluer.bedrock.common.BedrockTargetModule
import com.aluer.bedrock.endlink.EndlinkTargetModule
import com.aluer.bedrock.endstone.EndstoneTargetModule
import com.aluer.bedrock.endstone.PythonRuntimeProvisioner
import com.aluer.bedrock.levilamina.LeviLaminaTargetModule
import com.aluer.bedrock.levilamina.LipRuntimeProvisioner
import com.aluer.bedrock.nukkit.NukkitTargetModule
import com.aluer.bedrock.pocketmine.PhpRuntimeProvisioner
import com.aluer.bedrock.pocketmine.PocketMineTargetModule
import com.aluer.config.AluerProperties
import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.server.logs.LogHub
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.nio.file.Path

/** BE 目标模块的 Spring 注册容器（避免把 List<BedrockTargetModule> 作为裸 Bean 注入产生歧义）。 */
class BedrockModuleRegistry(val modules: List<BedrockTargetModule>)

/** 基岩版目标模块与部署编排的 Spring 装配。 */
@Configuration(proxyBeanMethods = false)
class BedrockDeploymentConfig {

    @Bean
    fun bedrockModuleRegistry(properties: AluerProperties): BedrockModuleRegistry {
        val baseDir = resolveBaseDir(properties)
        val dataDir = AluerPaths.dataDirPath(baseDir)
        val runtimeRoot = dataDir.resolve("runtimes")
        val cacheRoot = AluerPaths.cacheDir(dataDir).resolve("bedrock")
        val runtimeCache = AluerPaths.cacheDir(dataDir).resolve("runtimes")

        val pythonProvisioner = PythonRuntimeProvisioner(
            runtimeStoreRoot = runtimeRoot,
            cacheDir = runtimeCache.resolve("python"),
        )
        val phpProvisioner = PhpRuntimeProvisioner(
            runtimeStoreRoot = runtimeRoot,
            cacheDir = runtimeCache.resolve("php"),
        )
        val lipProvisioner = LipRuntimeProvisioner(
            runtimeStoreRoot = runtimeRoot,
            cacheDir = runtimeCache.resolve("lip"),
        )
        val java21 = BedrockJavaRuntimeProvisioner(
            runtimeStoreRoot = runtimeRoot,
            cacheDir = runtimeCache,
            minMajor = 21,
        )
        val java17 = BedrockJavaRuntimeProvisioner(
            runtimeStoreRoot = runtimeRoot,
            cacheDir = runtimeCache,
            minMajor = 17,
        )
        return BedrockModuleRegistry(
            listOf(
                BdsTargetModule(cacheDir = cacheRoot.resolve("bds")),
                EndstoneTargetModule(
                    runtimeStoreRoot = runtimeRoot,
                    cacheDir = cacheRoot.resolve("endstone"),
                    pythonProvisioner = pythonProvisioner,
                ),
                NukkitTargetModule(
                    runtimeStoreRoot = runtimeRoot,
                    cacheDir = cacheRoot.resolve("nukkit"),
                    javaProvisioner = java21,
                ),
                EndlinkTargetModule(
                    runtimeStoreRoot = runtimeRoot,
                    cacheDir = cacheRoot.resolve("endlink"),
                    javaProvisioner = java17,
                ),
                LeviLaminaTargetModule(
                    runtimeStoreRoot = runtimeRoot,
                    cacheDir = cacheRoot.resolve("levilamina"),
                    lipProvisioner = lipProvisioner,
                ),
                PocketMineTargetModule(
                    runtimeStoreRoot = runtimeRoot,
                    cacheDir = cacheRoot.resolve("pocketmine"),
                    phpProvisioner = phpProvisioner,
                ),
            ),
        )
    }

    @Bean
    fun bedrockInstanceStore(properties: AluerProperties): BedrockInstanceStore {
        val baseDir = resolveBaseDir(properties)
        val dataDir = AluerPaths.dataDirPath(baseDir)
        return BedrockInstanceStore(
            path = dataDir.resolve("state").resolve("bedrock-instances.json"),
            serverRoot = AluerPaths.serverRoot(baseDir),
        )
    }

    @Bean
    fun bedrockDeploymentService(
        config: ServerGuardConfig,
        registry: BedrockModuleRegistry,
        store: BedrockInstanceStore,
        jeStore: ServerInstanceStore,
        logHub: LogHub,
        properties: AluerProperties,
    ): BedrockDeploymentService {
        val baseDir = resolveBaseDir(properties)
        val dataDir = AluerPaths.dataDirPath(baseDir)
        return BedrockDeploymentService(
            config = config,
            modules = registry.modules,
            store = store,
            jeStore = jeStore,
            logHub = logHub,
            runtimeStoreRoot = dataDir.resolve("runtimes"),
            cacheDir = AluerPaths.cacheDir(dataDir).resolve("runtimes"),
        )
    }

    private fun resolveBaseDir(properties: AluerProperties): Path {
        val configuredHome = properties.home.trim().ifEmpty {
            System.getenv(AluerPaths.HOME_ENV)?.trim().orEmpty().ifEmpty {
                System.getProperty(AluerPaths.HOME_PROPERTY, "").trim()
            }
        }
        return AluerPaths.resolveAluerBaseDir(configuredHome = configuredHome.ifEmpty { null })
    }
}
