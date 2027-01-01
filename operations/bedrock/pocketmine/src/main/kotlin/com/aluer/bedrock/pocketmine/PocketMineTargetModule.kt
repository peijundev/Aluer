package com.aluer.bedrock.pocketmine

import com.aluer.bedrock.common.BedrockCapabilities
import com.aluer.bedrock.common.BedrockDownloader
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
import com.aluer.paths.AluerPaths
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.BedrockTargets
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * PocketMine-MP 遗留目标模块（已归档/EOL）。
 *
 * <p>最后版本 5.44.3 仅支持 Minecraft Bedrock 1.26.30；需要带 pmmpthread/chunkutils2 等扩展的
 * 专用 PHP。只提供遗留部署并明确显示 EOL 状态，不冒充受维护目标。</p>
 */
class PocketMineTargetModule(
    runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    cacheDir: Path = AluerPaths.cacheDir().resolve("bedrock").resolve("pocketmine"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    phpProvisioner: RuntimeProvisioner? = null,
    private val pharUrlOverride: String? = null,
    private val pharSha256Override: String? = null,
) : BedrockTargetModule {
    private val cacheDir: Path = cacheDir
    private val phpProvisioner: RuntimeProvisioner = phpProvisioner ?: PhpRuntimeProvisioner(
        runtimeStoreRoot = runtimeStoreRoot,
        cacheDir = AluerPaths.cacheDir().resolve("runtimes").resolve("php"),
        downloader = downloader,
    )

    override val id: String = BedrockTargets.POCKETMINE
    override val displayName: String = "PocketMine-MP"
    override val description: String = "PHP 基岩版服务端。项目已归档停止维护（EOL），仅支持 Minecraft Bedrock 1.26.30；需要带 PMMP 专用扩展的 PHP 8.1–8.4。"
    override val role: String = "SERVER"
    override val maintenanceStatus: String = "EOL"
    override val capabilities: BedrockCapabilities = BedrockCapabilities(
        lifecycle = true,
        stdinConsole = true,
        logs = true,
        configEditing = true,
        networkProtection = true,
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
        pluginExtensions = listOf("phar"),
    )
    override val runtimeRequirement: RuntimeRequirement = RuntimeRequirement(
        kind = RuntimeKinds.PHP,
        minVersion = "8.1",
        required = true,
        sources = listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED, RuntimeSources.SOURCE_BUILD),
        notes = listOf(
            "系统 PHP 必须为 64 位 8.1–8.4 且包含 pmmpthread、chunkutils2、encoding、leveldb、libdeflate、igbinary、morton、yaml 等扩展。",
            "托管来源使用 PMMP PHP-Binaries 官方构建；源码构建使用固定提交的 PMMP compile.sh 编译 PHP 8.2 与专用扩展。",
        ),
    )
    override val notes: List<String> = listOf(
        "PocketMine-MP 已归档（EOL），最后版本 5.44.3 仅支持 Bedrock 1.26.30。",
        "PHP 插件为 .phar，放入 plugins/；无 RCON，控制台通过 stdin 交互。",
        "新部署建议改用 Endstone 或 PowerNukkitX；本模块仅用于迁移或保留旧服。",
    )
    override val installHint: String = "校验 PHP 8.1–8.4 与 PMMP 扩展 → 下载 PocketMine-MP 5.44.3 PHAR（校验 SHA-256）→ 写入 server.properties 并创建 plugins/。"

    override fun supportedVersions(): List<TargetVersion> = listOf(
        TargetVersion("5.44.3", label = "5.44.3（EOL）", note = "Minecraft Bedrock 1.26.30 · 最后归档版本", recommended = true),
    )

    override fun checkCompatibility(host: HostPlatform): CompatibilityReport {
        val issues = ArrayList<CompatibilityIssue>()
        issues += CompatibilityIssue("WARNING", "eol", "PocketMine-MP 已于 2026-07-09 归档，不再接收安全与协议更新。")
        if ((!host.isLinux && !host.isWindows) || !host.isX64) {
            issues += CompatibilityIssue("BLOCKER", "unsupported-platform", "PocketMine 模块仅支持 x86_64 Linux / Windows")
            return CompatibilityReport.incompatible("当前主机 ${host.label} 不支持 PocketMine-MP 遗留部署。", issues)
        }
        val system = phpProvisioner.listSystem().filter { it.usable }
        if (system.isNotEmpty()) {
            return CompatibilityReport.available(
                "检测到可用的系统 PHP（${system.first().summary}）；PocketMine-MP 已 EOL，仅建议遗留部署。",
                issues,
            )
        }
        if (phpProvisioner.listManaged().any { it.usable }) {
            return CompatibilityReport.available(
                "检测到可用的受管 PMMP PHP；PocketMine-MP 已 EOL，仅建议遗留部署。",
                issues,
            )
        }
        val missingSystem = phpProvisioner.listSystem().firstOrNull()
        if (missingSystem != null) {
            issues += CompatibilityIssue(
                "INFO",
                "php-incompatible",
                "系统 PHP 不可用于 PocketMine：${missingSystem.issues.joinToString("；")}",
            )
        }
        return CompatibilityReport.needsRuntime(
            "需要带 PMMP 扩展的 PHP 8.1–8.4（当前未找到合格系统 PHP，可使用受管构建或源码构建）。",
            issues,
        )
    }

    override fun runtimeProvisioner(): RuntimeProvisioner = phpProvisioner

    override fun prepareConfig(
        instanceDir: Path,
        version: String,
        request: BedrockDeployRequest,
        runtime: RuntimeCandidate?,
        host: HostPlatform,
    ) {
        writeServerConfig(instanceDir, request)
    }

    override fun install(context: InstallContext): InstalledTarget {
        val version = context.version.ifBlank { recommendedVersion() }
        if (version != "5.44.3") {
            throw BedrockRuntimeException("PocketMine 模块只提供最后归档版本 5.44.3，不支持 $version")
        }
        val runtime = context.runtime ?: throw BedrockRuntimeException("PocketMine 需要带专用扩展的 PHP 运行时")
        if (!runtime.usable) throw BedrockRuntimeException("PHP 运行时不可用：${runtime.issues.joinToString("；")}")
        val url = pharUrlOverride
            ?: "https://github.com/pmmp/PocketMine-MP/releases/download/$version/PocketMine-MP.phar"
        val sha = pharSha256Override
            ?: "d8b4d87a64124d83659f629c87d6a8e0e142192f6c719fe4684272ff44105539"
        context.progress(10, "下载 PocketMine-MP $version")
        val downloaded = downloader.download(
            url = url,
            target = cacheDir.resolve("PocketMine-MP-$version.phar"),
            expectedSha256 = sha,
            onProgress = { done, total ->
                val pct = if (total > 0) (10 + done * 60 / total).coerceIn(10L, 70L).toInt() else 30
                context.progress(pct, "下载 PocketMine-MP $version（${done / 1024} KB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
        Files.createDirectories(context.instanceDir)
        Files.copy(downloaded, context.instanceDir.resolve("PocketMine-MP.phar"), StandardCopyOption.REPLACE_EXISTING)
        Files.createDirectories(context.instanceDir.resolve("plugins"))
        writeServerConfig(context.instanceDir, context.request)
        context.progress(92, "PocketMine-MP 配置完成")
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
            metadata = mapOf("bdsProtocol" to "1.26.30", "phpVersion" to runtime.version, "downloadUrl" to url),
        )
    }

    override fun launchSpec(context: LaunchContext): LaunchSpec {
        val runtime = context.runtime ?: throw BedrockRuntimeException("PocketMine 缺少 PHP 运行时")
        val phar = context.instanceDir.resolve("PocketMine-MP.phar")
        if (!Files.isRegularFile(phar)) throw BedrockRuntimeException("PocketMine-MP.phar 不存在: $phar")
        return LaunchSpec(
            command = listOf(
                runtime.path,
                phar.toAbsolutePath().normalize().toString(),
                "--no-wizard",
                "--disable-ansi",
            ),
            workingDir = context.instanceDir.toAbsolutePath().normalize(),
            environment = buildMap {
                put("PM_MP_DISABLE_UPDATE_CHECK", "1")
                if (!context.host.isWindows) {
                    val libDir = Path.of(runtime.path).toAbsolutePath().normalize().parent?.parent?.resolve("lib")
                    if (libDir != null && Files.isDirectory(libDir)) {
                        put("LD_LIBRARY_PATH", libDir.toString())
                    }
                }
            },
            readyPattern = "Done \\([^)]*\\)!|Server started",
            stopCommand = "stop",
            stopTimeoutSeconds = 30L,
        )
    }

    private fun writeServerConfig(instanceDir: Path, request: BedrockDeployRequest) {
        val defaults = linkedMapOf(
            "motd" to (request.name.takeIf { it.isNotBlank() } ?: "Aluer PocketMine-MP"),
            "server-port" to "19132",
            "server-ip" to "0.0.0.0",
            "max-players" to "20",
            "gamemode" to "0",
            "difficulty" to "1",
            "level-name" to "world",
            "white-list" to "off",
            "enable-query" to "on",
            "auto-save" to "on",
            "xbox-auth" to "on",
        )
        val overrides = LinkedHashMap<String, String>()
        overrides["server-port"] = (request.serverPort ?: 19132).toString()
        request.properties["motd"]?.takeIf { it.isNotBlank() }?.let { overrides["motd"] = it }
        request.properties["xbox-auth"]?.takeIf { it.isNotBlank() }?.let { overrides["xbox-auth"] = it }
        ConfigFiles.update(instanceDir.resolve("server.properties"), defaults, overrides)
    }
}
