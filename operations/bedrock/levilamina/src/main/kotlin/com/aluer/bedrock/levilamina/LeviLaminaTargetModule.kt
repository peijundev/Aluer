package com.aluer.bedrock.levilamina

import com.aluer.bedrock.common.BedrockCapabilities
import com.aluer.bedrock.common.BedrockRuntimeException
import com.aluer.bedrock.common.BedrockTargetModule
import com.aluer.bedrock.common.CommandRunner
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

/**
 * LeviLamina（BDS 的 C++ Mod Loader）目标模块。
 *
 * <p>LeviLamina 只加载 Windows 版 BDS，且版本与 BDS 强绑定。Windows 优先；Linux 通过 lip + Wine
 * 运行 Windows 服务端，明确标记为实验性。无内建 RCON、无原生插件 API；Mod 放入 mods/ 或由 lip 管理。</p>
 */
class LeviLaminaTargetModule(
    runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    cacheDir: Path = AluerPaths.cacheDir().resolve("bedrock").resolve("levilamina"),
    lipProvisioner: RuntimeProvisioner? = null,
    private val wineProbe: () -> String? = { CommandRunner.which("wine") },
    private val setupCommandOverride: ((List<String>, Path) -> Int)? = null,
) : BedrockTargetModule {
    private val lipProvisioner: RuntimeProvisioner = lipProvisioner ?: LipRuntimeProvisioner(
        runtimeStoreRoot = runtimeStoreRoot,
        cacheDir = cacheDir.resolve("lip"),
    )

    override val id: String = BedrockTargets.LEVILAMINA
    override val displayName: String = "LeviLamina"
    override val description: String = "BDS 的 C++ Mod Loader。版本与 BDS 强绑定（26.60.14 ↔ BDS 1.26.60）；仅加载 Windows 版 BDS，Linux 依赖 lip + Wine（实验性）。"
    override val role: String = "SERVER"
    override val capabilities: BedrockCapabilities = BedrockCapabilities(
        lifecycle = true,
        stdinConsole = true,
        logs = true,
        configEditing = true,
        networkProtection = true,
        rcon = false,
        agent = false,
        plugins = false,
        mods = true,
        versionSwitch = false,
        backup = false,
        gameplaySecurity = false,
        proxyBackends = false,
        geyser = false,
        eulaFile = false,
        pluginDirectory = "mods",
        pluginExtensions = listOf("zip", "jar", "dll", "lua", "js"),
    )
    override val runtimeRequirement: RuntimeRequirement = RuntimeRequirement(
        kind = RuntimeKinds.LIP,
        minVersion = "0.50",
        required = true,
        sources = listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED),
        notes = listOf(
            "使用 lip 工具链安装并锁定匹配的 BDS 与 LeviLamina 版本。",
            "Windows x64 直接运行；Linux x64 需要系统 Wine，属实验性支持。",
        ),
    )
    override val requiresLicenseAcceptance: Boolean = true
    override val licenseTitle: String = "Minecraft 最终用户许可协议（BDS / LeviLamina）"
    override val licenseSummary: String = "lip setup 会下载并安装匹配版本的 BDS 与 LeviLamina，并接受 Mojang EULA（--accept-eula）。"
    override val notes: List<String> = listOf(
        "当前模块锁定 LeviLamina 26.60.14 ↔ BDS 1.26.60；版本不匹配会导致加载失败。",
        "Windows x64 为受支持路径；Linux x64 通过 lip + Wine 运行 Windows BDS，仅实验性支持。",
        "Mod 位于 mods/；lip 状态记录在 .lip/state.json。无内建 RCON。",
    )
    override val installHint: String = "准备 lip 工具链 → lip setup --game 1.26.60 --loader levilamina@26.60.14 --accept-eula → 写入 server.properties 与 mods/。"

    override fun supportedVersions(): List<TargetVersion> = listOf(
        TargetVersion("26.60.14", label = "26.60.14", note = "BDS 1.26.60 · Windows x64（Linux 需 Wine）", recommended = true),
    )

    override fun checkCompatibility(host: HostPlatform): CompatibilityReport {
        if (!host.isX64 || (!host.isLinux && !host.isWindows)) {
            return CompatibilityReport.incompatible(
                "LeviLamina 仅支持 x86_64 Windows（Linux 需 lip + Wine），当前主机 ${host.label} 不可用。",
                listOf(CompatibilityIssue("BLOCKER", "unsupported-platform", "需要 x86_64 Windows 或带 Wine 的 Linux")),
            )
        }
        val issues = ArrayList<CompatibilityIssue>()
        val lipReady = lipProvisioner.listSystem().any { it.usable } || lipProvisioner.listManaged().any { it.usable }
        val winePath = if (host.isLinux) wineProbe() else null
        if (host.isLinux) {
            issues += CompatibilityIssue(
                "WARNING",
                "linux-wine",
                "Linux 上 LeviLamina 不是原生加载器，需要 lip 通过 Wine 运行 Windows BDS；仅推荐测试使用。",
            )
            if (winePath == null) {
                issues += CompatibilityIssue(
                    "WARNING",
                    "wine-missing",
                    "未检测到 Wine。请安装 Wine（例如 wine64）后再部署；否则安装会在启动阶段失败。",
                )
            }
            if (!lipReady) {
                issues += CompatibilityIssue("INFO", "lip-runtime", "未检测到 lip；可选择受管下载 lip 0.50.0。")
            }
            return CompatibilityReport.experimental(
                "Linux 实验性支持：需要 lip" + (if (winePath != null) " + Wine（已检测）" else " 与 Wine（当前未安装）") + "。",
                issues,
            )
        }
        // Windows
        if (lipReady) {
            return CompatibilityReport.available("检测到可用的 lip 工具链，可在 Windows x64 部署 LeviLamina。", issues)
        }
        return CompatibilityReport.needsRuntime(
            "需要 lip 工具链：可定位系统 lip，或由 Aluer 托管下载 lip 0.50.0。",
            issues + CompatibilityIssue("INFO", "lip-runtime", "未检测到 lip 工具链"),
        )
    }

    override fun runtimeProvisioner(): RuntimeProvisioner = lipProvisioner

    override fun prepareConfig(
        instanceDir: Path,
        version: String,
        request: BedrockDeployRequest,
        runtime: RuntimeCandidate?,
        host: HostPlatform,
    ) {
        writeServerProperties(instanceDir, request)
        Files.createDirectories(instanceDir.resolve("mods"))
    }

    override fun install(context: InstallContext): InstalledTarget {
        val version = context.version.ifBlank { recommendedVersion() }
        val bdsVersion = bdsVersionFor(version)
            ?: throw BedrockRuntimeException("LeviLamina 模块不支持版本 $version")
        val runtime = context.runtime ?: throw BedrockRuntimeException("LeviLamina 需要 lip 工具链")
        if (!runtime.usable) throw BedrockRuntimeException("lip 运行时不可用：${runtime.issues.joinToString("；")}")
        if (context.host.isLinux && wineProbe() == null) {
            throw BedrockRuntimeException("Linux 上部署 LeviLamina 需要系统 Wine（未检测到 wine 命令）")
        }
        Files.createDirectories(context.instanceDir)
        Files.createDirectories(context.instanceDir.resolve("mods"))
        context.progress(15, "使用 lip 安装 BDS $bdsVersion 与 LeviLamina $version")
        val command = listOf(
            runtime.path,
            "setup",
            "--game",
            bdsVersion,
            "--loader",
            "levilamina@$version",
            "--accept-eula",
        )
        val exitCode = if (setupCommandOverride != null) {
            setupCommandOverride.invoke(command, context.instanceDir)
        } else {
            val result = CommandRunner.run(
                command = command,
                workingDir = context.instanceDir,
                log = context.log,
                cancel = context.cancel,
                timeoutSeconds = 1200L,
            )
            if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
            if (result.exitCode != 0 && result.timedOut) throw BedrockRuntimeException("lip setup 超时")
            if (result.exitCode != 0) {
                throw BedrockRuntimeException("lip setup 失败（exit=${result.exitCode}）: ${result.output.takeLast(600)}")
            }
            result.exitCode
        }
        if (exitCode != 0) {
            throw BedrockRuntimeException("lip setup 失败（exit=$exitCode）")
        }
        val exe = context.instanceDir.resolve("bedrock_server_mod.exe")
        if (!Files.isRegularFile(exe)) {
            throw BedrockRuntimeException("lip setup 完成但未找到 bedrock_server_mod.exe（BDS/LeviLamina 版本可能不匹配）")
        }
        writeServerProperties(context.instanceDir, context.request)
        Files.createDirectories(context.instanceDir.resolve("mods"))
        context.progress(95, "LeviLamina 配置完成")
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
            metadata = mapOf(
                "bdsVersion" to bdsVersion,
                "levilaminaVersion" to version,
                "mode" to if (context.host.isLinux) "LIP_WINE" else "WINDOWS_NATIVE",
            ),
        )
    }

    override fun launchSpec(context: LaunchContext): LaunchSpec {
        val exe = context.instanceDir.resolve("bedrock_server_mod.exe")
        if (!Files.isRegularFile(exe)) throw BedrockRuntimeException("LeviLamina 可执行文件不存在: $exe")
        val command = if (context.host.isWindows) {
            listOf(exe.toAbsolutePath().normalize().toString())
        } else {
            val wine = wineProbe() ?: throw BedrockRuntimeException("LeviLamina 在 Linux 上需要系统 Wine")
            listOf(wine, exe.toAbsolutePath().normalize().toString())
        }
        return LaunchSpec(
            command = command,
            workingDir = context.instanceDir.toAbsolutePath().normalize(),
            readyPattern = "Server started\\.|Done \\([^)]*\\)!",
            stopCommand = "stop",
            stopTimeoutSeconds = 30L,
        )
    }

    private fun writeServerProperties(instanceDir: Path, request: BedrockDeployRequest) {
        val overrides = LinkedHashMap<String, String>()
        overrides["server-name"] = request.properties["server-name"]?.takeIf { it.isNotBlank() }
            ?: request.name.takeIf { it.isNotBlank() } ?: "Aluer LeviLamina"
        overrides["server-port"] = (request.serverPort ?: 19132).toString()
        overrides["enable-lan-visibility"] = request.properties["enable-lan-visibility"] ?: "false"
        val defaults = linkedMapOf(
            "server-name" to "Aluer LeviLamina",
            "server-port" to "19132",
            "enable-lan-visibility" to "false",
            "allow-list" to "false",
            "online-mode" to "true",
        )
        ConfigFiles.update(instanceDir.resolve("server.properties"), defaults, overrides)
    }

    private fun bdsVersionFor(version: String): String? = when (version) {
        "26.60.14" -> "1.26.60"
        else -> null
    }
}
