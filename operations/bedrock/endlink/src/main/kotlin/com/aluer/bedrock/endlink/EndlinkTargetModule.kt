package com.aluer.bedrock.endlink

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
 * Endlink 基岩版代理目标模块。
 *
 * <p>Endlink 是代理，不是服务端：这里不声明世界、后端插件、RCON、Geyser 或游戏内反作弊。
 * 配置层会强制提示后端离线模式与隔离要求，并声明 NetherNet 的 TCP/UDP 端口模型。</p>
 */
class EndlinkTargetModule(
    runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    cacheDir: Path = com.aluer.paths.AluerPaths.cacheDir().resolve("bedrock").resolve("endlink"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    javaProvisioner: RuntimeProvisioner? = null,
    private val assetUrlOverride: String? = null,
    private val assetSha256Override: String? = null,
) : BedrockTargetModule {
    private val cacheDir: Path = cacheDir
    private val javaProvisioner: RuntimeProvisioner = javaProvisioner ?: BedrockJavaRuntimeProvisioner(
        runtimeStoreRoot = runtimeStoreRoot,
        cacheDir = com.aluer.paths.AluerPaths.cacheDir().resolve("runtimes"),
        minMajor = 17,
    )

    override val id: String = BedrockTargets.ENDLINK
    override val displayName: String = "Endlink"
    override val description: String = "基岩版代理（类 Velocity）。负责 Xbox 认证、后端路由、维护模式与 NetherNet 信令/媒体端口；后端必须离线且只允许代理访问。"
    override val role: String = "PROXY"
    override val capabilities: BedrockCapabilities = BedrockCapabilities(
        lifecycle = true,
        stdinConsole = true,
        logs = true,
        configEditing = true,
        networkProtection = false,
        rcon = false,
        agent = false,
        plugins = false,
        mods = false,
        versionSwitch = false,
        backup = false,
        gameplaySecurity = false,
        proxyBackends = true,
        geyser = false,
        eulaFile = false,
    )
    override val runtimeRequirement: RuntimeRequirement = RuntimeRequirement(
        kind = RuntimeKinds.JAVA,
        minVersion = "17",
        required = true,
        sources = listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED),
        notes = listOf("Endlink 0.9.0 使用 Java 17 编译；Java 17+ 均可运行。"),
    )
    override val notes: List<String> = listOf(
        "客户端 1.26.40–1.26.70；后端支持 BDS、Endstone、PowerNukkitX。",
        "监听端口为 UDP（RakNet）；NetherNet 需要同一端口 TCP 信令与默认 listener.port+8 的 UDP 媒体端口。",
        "控制台支持 stop、greload、send、maintenance 等命令。",
    )
    override val securityNotice: String =
        "Endlink 会代玩家完成 Xbox 认证，并向 BDS/Endstone/PowerNukkitX 后端伪造离线登录。" +
            "后端必须设置 online-mode=false，并且只能允许代理访问（本机回环、私有网络隔离或 Endstone + EndlinkGuard）。" +
            "切勿把后端端口直接暴露到公网。可在 config.properties 中启用后端验证并配置共享密钥。"
    override val installHint: String = "下载 Endlink.jar，写入 config.properties 的监听/后端/NetherNet 配置并启动代理。"

    override fun supportedVersions(): List<TargetVersion> = listOf(
        TargetVersion("0.9.0", label = "0.9.0", note = "客户端 1.26.40–1.26.70", recommended = true),
    )

    override fun checkCompatibility(host: HostPlatform): CompatibilityReport {
        val issues = ArrayList<CompatibilityIssue>()
        if (!host.isX64) {
            issues += CompatibilityIssue("WARNING", "non-x64", "Endlink 官方主要验证 x86_64；当前架构 ${host.arch} 可能需要自行验证原生库。")
        }
        val usable = javaProvisioner.listSystem().any { it.usable }
        val managed = javaProvisioner.listManaged().any { it.usable }
        return when {
            usable -> CompatibilityReport.available("检测到可用的 Java 17+ 系统运行时，可部署 Endlink 代理。", issues)
            managed -> CompatibilityReport.available("检测到受管 Java 17+ 运行时，可部署 Endlink 代理。", issues)
            else -> CompatibilityReport.needsRuntime(
                "需要 Java 17 运行时：可定位系统 JDK，或由 Aluer 托管下载 Temurin 17。",
                issues + CompatibilityIssue("INFO", "java-runtime", "未检测到 Java 17+ 运行时"),
            )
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
        writeConfig(instanceDir, request)
    }

    override fun install(context: InstallContext): InstalledTarget {
        val version = context.version.ifBlank { recommendedVersion() }
        if (supportedVersions().none { it.version == version }) {
            throw BedrockRuntimeException("Endlink 模块不支持版本 $version")
        }
        val runtime = context.runtime ?: throw BedrockRuntimeException("Endlink 需要 Java 17+ 运行时")
        if (!runtime.usable) throw BedrockRuntimeException("Java 运行时不可用：${runtime.issues.joinToString("；")}")
        val url = assetUrlOverride ?: "https://github.com/luibara2/endlink/releases/download/v$version/Endlink.jar"
        val sha256 = assetSha256Override
            ?: if (version == "0.9.0") "a5473b491b0e6cdd347e974330951593c407bb18ca953ee7c063f7bdbfbcebc7" else ""
        context.progress(10, "下载 Endlink $version")
        val downloaded = downloader.download(
            url = url,
            target = cacheDir.resolve("$version-Endlink.jar"),
            expectedSha256 = sha256,
            onProgress = { done, total ->
                val pct = if (total > 0) (10 + done * 60 / total).coerceIn(10L, 70L).toInt() else 30
                context.progress(pct, "下载 Endlink $version（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
        Files.createDirectories(context.instanceDir)
        Files.copy(
            downloaded,
            context.instanceDir.resolve("Endlink.jar"),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
        Files.createDirectories(context.instanceDir.resolve("plugins"))
        writeConfig(context.instanceDir, context.request)
        context.progress(90, "Endlink 配置完成")
        val launch = launchSpec(
            LaunchContext(
                instanceDir = context.instanceDir,
                version = version,
                host = context.host,
                runtime = runtime,
                request = com.aluer.bedrock.common.LaunchRequest(
                    serverPort = context.request.serverPort ?: 19132,
                    rconPort = 0,
                    extraPort = context.request.extraPort ?: backendPort(context.request),
                    memoryMb = context.request.memoryMb ?: 2048,
                ),
            ),
        )
        return InstalledTarget(
            version = version,
            runtime = runtime,
            launch = launch,
            metadata = mapOf("jarName" to "Endlink.jar", "downloadUrl" to url),
        )
    }

    override fun launchSpec(context: LaunchContext): LaunchSpec {
        val runtime = context.runtime ?: throw BedrockRuntimeException("Endlink 缺少 Java 运行时")
        val jar = context.instanceDir.resolve("Endlink.jar")
        if (!Files.isRegularFile(jar)) throw BedrockRuntimeException("Endlink.jar 不存在: $jar")
        val memory = context.request.memoryMb.coerceIn(128, 1_048_576)
        return LaunchSpec(
            command = listOf(
                runtime.path,
                "-Xms${memory}M",
                "-Xmx${memory}M",
                "-jar",
                jar.toAbsolutePath().normalize().toString(),
                "config.properties",
            ),
            workingDir = context.instanceDir.toAbsolutePath().normalize(),
            readyPattern = "Endlink .* listening on",
            stopCommand = "stop",
            stopTimeoutSeconds = 30L,
        )
    }

    private fun writeConfig(instanceDir: Path, request: BedrockDeployRequest) {
        val listenerPort = request.serverPort ?: 19132
        val backendPort = request.properties["backend.port"]?.toIntOrNull()
            ?: request.extraPort?.takeIf { it in 1..65535 }
            ?: backendPort(request)
        val backendHost = request.properties["backend.host"]?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
        val backendName = request.properties["backend.name"]?.takeIf { it.isNotBlank() } ?: "default"
        val defaults = linkedMapOf(
            "listener.host" to (request.properties["listener.host"] ?: "0.0.0.0"),
            "listener.port" to listenerPort.toString(),
            "backend.name" to backendName,
            "backend.host" to backendHost,
            "backend.port" to backendPort.toString(),
            "backends" to backendName,
            "nethernet.enabled" to (request.properties["nethernet.enabled"] ?: "true"),
            "nethernet.port" to (request.properties["nethernet.port"] ?: "0"),
            "nethernet.icePort" to (request.properties["nethernet.icePort"] ?: "0"),
            "nethernet.https.requireTls" to (request.properties["nethernet.https.requireTls"] ?: "false"),
            "maintenance.enabled" to (request.properties["maintenance.enabled"] ?: "false"),
        )
        val overrides = LinkedHashMap(defaults)
        // 允许 properties 覆盖任意配置（如 backendVerification.*）
        request.properties.forEach { (key, value) ->
            if (key != "rcon.password" && value.isNotBlank() && key != "backend.port" && key != "backend.host" && key != "backend.name") {
                overrides[key] = value
            }
        }
        ConfigFiles.update(instanceDir.resolve("config.properties"), defaults = defaults, overrides = overrides)
    }

    private fun backendPort(request: BedrockDeployRequest): Int {
        val listener = request.serverPort ?: 19132
        val candidate = if (listener == 19133) 19134 else 19133
        return candidate
    }
}
