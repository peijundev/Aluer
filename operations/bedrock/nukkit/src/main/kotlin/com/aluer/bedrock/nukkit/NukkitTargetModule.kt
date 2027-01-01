package com.aluer.bedrock.nukkit

import com.aluer.bedrock.common.BedrockCapabilities
import com.aluer.bedrock.common.BedrockDownloader
import com.aluer.bedrock.common.BedrockJavaRuntimeProvisioner
import com.aluer.bedrock.common.BedrockRuntimeException
import com.aluer.bedrock.common.BedrockTargetModule
import com.aluer.bedrock.common.CompatibilityIssue
import com.aluer.bedrock.common.CompatibilityReport
import com.aluer.bedrock.common.ConfigFiles
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.InstalledTarget
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchSpec
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.bedrock.common.RuntimeRequirement
import com.aluer.bedrock.common.TargetVersion
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.BedrockTargets
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import java.nio.file.Files
import java.nio.file.Path

/**
 * Nukkit 家族中的 PowerNukkitX 发行分支模块。
 *
 * <p>Nukkit 家族并非单一项目；这里只实现并声明 PowerNukkitX 3.0.8 的能力，其他分支
 * （Nukkit-MOT/Lumi/Cloudburst Nukkit）不得继承本模块声明。PowerNukkitX 需要 Java 21。</p>
 */
class NukkitTargetModule(
    runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    cacheDir: Path = com.aluer.paths.AluerPaths.cacheDir().resolve("bedrock").resolve("nukkit"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    javaProvisioner: RuntimeProvisioner? = null,
    private val assetUrlOverride: String? = null,
    private val assetSha256Override: String? = null,
) : BedrockTargetModule {
    private val cacheDir: Path = cacheDir
    private val javaProvisioner: RuntimeProvisioner = javaProvisioner ?: BedrockJavaRuntimeProvisioner(
        runtimeStoreRoot = runtimeStoreRoot,
        cacheDir = com.aluer.paths.AluerPaths.cacheDir().resolve("runtimes"),
        minMajor = 21,
    )

    override val id: String = BedrockTargets.NUKKIT
    override val displayName: String = "PowerNukkitX"
    override val description: String = "Java 基岩版服务端分支（Nukkit 家族）。选择 PowerNukkitX 3.0.8 发行版，支持 Java 插件与 RCON；不同 Nukkit 分支的能力互不继承。"
    override val role: String = "SERVER"
    override val capabilities: BedrockCapabilities = BedrockCapabilities(
        lifecycle = true,
        stdinConsole = true,
        logs = true,
        configEditing = true,
        networkProtection = true,
        // PowerNukkitX 3.0.8 源码只保留 legacy RCON 配置键，没有 RCON 服务实现；不声明该能力。
        rcon = false,
        agent = false,
        plugins = true,
        mods = false,
        versionSwitch = false,
        backup = false,
        gameplaySecurity = false,
        proxyBackends = false,
        geyser = false,
        eulaFile = false,
        pluginDirectory = "plugins",
        pluginExtensions = listOf("jar"),
    )
    override val runtimeRequirement: RuntimeRequirement = RuntimeRequirement(
        kind = RuntimeKinds.JAVA,
        minVersion = "21",
        required = true,
        sources = listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED),
        notes = listOf("PowerNukkitX 3.0.8 需要 Java 21；可定位系统 JDK 或由 Aluer 下载托管 Temurin 21。"),
    )
    override val notes: List<String> = listOf(
        "当前仅提供 PowerNukkitX 3.0.8（对应 Minecraft Bedrock 1.26.70 协议）。",
        "Java 插件放入 plugins/；服务器配置为 server.properties。",
        "PowerNukkitX 3.0.8 未实现 RCON 服务，控制台通过 stdin 交互；本模块不显示 RCON 状态。",
    )
    override val installHint: String = "下载 PowerNukkitX 3.0.8 发行 JAR，校验 SHA-256，写入 server.properties 与 RCON 配置。"

    override fun supportedVersions(): List<TargetVersion> = listOf(
        TargetVersion("3.0.8", label = "3.0.8", note = "Minecraft Bedrock 1.26.70 · Java 21", recommended = true),
    )

    override fun checkCompatibility(host: HostPlatform): CompatibilityReport {
        val issues = ArrayList<CompatibilityIssue>()
        if (!host.isX64) {
            issues += CompatibilityIssue("WARNING", "non-x64", "PowerNukkitX 官方主要验证 x86_64 环境；当前架构 ${host.arch} 可能不稳定。")
        }
        val usableSystem = javaProvisioner.listSystem().any { it.usable }
        if (usableSystem) {
            return CompatibilityReport.available(
                "检测到可用的 Java 21+ 系统运行时，可直接部署 PowerNukkitX。",
                issues,
            )
        }
        val managed = javaProvisioner.listManaged().any { it.usable }
        val statusIssues = issues + CompatibilityIssue(
            "INFO",
            "java-runtime",
            if (managed) "已存在托管 Java 21+，将直接复用。" else "未检测到 Java 21+；可选择受管 Temurin 21 下载。",
        )
        return if (managed) {
            CompatibilityReport.available("检测到受管 Java 21+ 运行时，可直接部署 PowerNukkitX。", issues)
        } else {
            CompatibilityReport.needsRuntime("需要 Java 21 运行时：可定位系统 JDK，或由 Aluer 托管下载 Temurin 21。", statusIssues)
        }
    }

    override fun runtimeProvisioner(): RuntimeProvisioner = javaProvisioner

    override fun prepareConfig(
        instanceDir: Path,
        version: String,
        request: BedrockDeployRequest,
        runtime: RuntimeCandidate?,
        host: HostPlatform,
    ) {
        writeProperties(instanceDir, request)
    }

    override fun install(context: InstallContext): InstalledTarget {
        val version = context.version.ifBlank { recommendedVersion() }
        if (supportedVersions().none { it.version == version }) {
            throw BedrockRuntimeException("PowerNukkitX 模块不支持版本 $version（当前支持 ${supportedVersions().joinToString { it.version }}）")
        }
        val runtime = context.runtime ?: throw BedrockRuntimeException("PowerNukkitX 需要 Java 21 运行时")
        if (!runtime.usable) {
            throw BedrockRuntimeException("Java 运行时不可用：${runtime.issues.joinToString("；")}")
        }
        val jarName = "powernukkitx.jar"
        val url = assetUrlOverride ?: "https://github.com/PowerNukkitX/PowerNukkitX/releases/download/$version/$jarName"
        val sha256 = assetSha256Override ?: "f8cbc33827b05d449b1186f8474fb515a76cf13440a11301cd4134f1ab902da5"
        context.progress(10, "下载 PowerNukkitX $version")
        val downloaded = downloader.download(
            url = url,
            target = cacheDir.resolve("$version-$jarName"),
            expectedSha256 = sha256,
            onProgress = { done, total ->
                val pct = if (total > 0) (10 + done * 60 / total).coerceIn(10L, 70L).toInt() else 30
                context.progress(pct, "下载 PowerNukkitX $version（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
        val target = context.instanceDir.resolve(jarName)
        Files.createDirectories(context.instanceDir)
        Files.copy(downloaded, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Files.createDirectories(context.instanceDir.resolve("plugins"))
        writeProperties(context.instanceDir, context.request)
        context.progress(90, "PowerNukkitX 配置完成")
        val launch = launchSpec(
            LaunchContext(
                instanceDir = context.instanceDir,
                version = version,
                host = context.host,
                runtime = runtime,
                request = com.aluer.bedrock.common.LaunchRequest(
                    serverPort = context.request.serverPort ?: 19132,
                    rconPort = 0,
                    extraPort = context.request.extraPort,
                    memoryMb = context.request.memoryMb ?: 2048,
                ),
            ),
        )
        return InstalledTarget(
            version = version,
            runtime = runtime,
            launch = launch,
            metadata = mapOf("jarName" to jarName, "downloadUrl" to url),
        )
    }

    override fun launchSpec(context: LaunchContext): LaunchSpec {
        val runtime = context.runtime ?: throw BedrockRuntimeException("PowerNukkitX 缺少 Java 运行时")
        val jar = context.instanceDir.resolve("powernukkitx.jar")
        if (!Files.isRegularFile(jar)) throw BedrockRuntimeException("PowerNukkitX JAR 不存在: $jar")
        val memory = context.request.memoryMb.coerceIn(128, 1_048_576)
        return LaunchSpec(
            command = listOf(
                runtime.path,
                "-Xms${memory}M",
                "-Xmx${memory}M",
                "-jar",
                jar.toAbsolutePath().normalize().toString(),
                "--skip-setup",
                "--accept-license",
                "--disable-ansi",
                "--language",
                "eng",
                "--port",
                context.request.serverPort.toString(),
            ),
            workingDir = context.instanceDir.toAbsolutePath().normalize(),
            readyPattern = """Done \([^)]*\)!""",
            stopCommand = "stop",
            stopTimeoutSeconds = 30L,
        )
    }

    private fun writeProperties(instanceDir: Path, request: BedrockDeployRequest) {
        val overrides = LinkedHashMap<String, String>()
        overrides["server-port"] = (request.serverPort ?: 19132).toString()
        request.properties["motd"]?.takeIf { it.isNotBlank() }?.let { overrides["motd"] = it }
        val defaults = linkedMapOf(
            "server-port" to "19132",
            "motd" to (request.name.takeIf { it.isNotBlank() } ?: "Aluer PowerNukkitX"),
            "language" to "eng",
            "online-mode" to "true",
            "max-players" to "20",
        )
        ConfigFiles.update(instanceDir.resolve("server.properties"), defaults = defaults, overrides = overrides)
    }
}
