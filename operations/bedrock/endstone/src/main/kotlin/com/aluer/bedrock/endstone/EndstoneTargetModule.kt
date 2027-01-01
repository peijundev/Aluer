package com.aluer.bedrock.endstone

import com.aluer.bedrock.common.BedrockCapabilities
import com.aluer.bedrock.common.BedrockDownloader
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
import com.aluer.bedrock.common.SafeArchives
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
 * Endstone 目标模块：BDS + Python/C++ 插件 API，要求 Python 3.11+（x86_64 Linux/Windows）。
 *
 * <p>一个独立的 Python venv 建在每个实例目录内；系统/托管/源码构建的 Python 只作为基础解释器。
 * Endstone 与 BDS 版本强对齐（0.11.18 ↔ BDS 1.26.71），安装前由本模块固定映射并校验 BDS SHA-256。</p>
 */
class EndstoneTargetModule(
    runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    cacheDir: Path = AluerPaths.cacheDir().resolve("bedrock").resolve("endstone"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    pythonProvisioner: RuntimeProvisioner? = null,
    private val bdsLinuxUrlOverride: String? = null,
    private val bdsWindowsUrlOverride: String? = null,
) : BedrockTargetModule {
    private val cacheDir: Path = cacheDir
    private val pythonProvisioner: RuntimeProvisioner = pythonProvisioner ?: PythonRuntimeProvisioner(
        runtimeStoreRoot = runtimeStoreRoot,
        cacheDir = AluerPaths.cacheDir().resolve("runtimes").resolve("python"),
        downloader = downloader,
    )

    override val id: String = BedrockTargets.ENDSTONE
    override val displayName: String = "Endstone"
    override val description: String = "为 BDS 提供 Python/C++ 插件 API 的服务端发行版。每个实例使用独立 Python venv，插件放入 plugins/（.whl / .so / .dll）。"
    override val role: String = "SERVER"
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
        pluginDirectory = "bedrock_server/plugins",
        pluginExtensions = listOf("whl", "so", "dll"),
    )
    override val runtimeRequirement: RuntimeRequirement = RuntimeRequirement(
        kind = RuntimeKinds.PYTHON,
        minVersion = "3.11",
        required = true,
        sources = listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED, RuntimeSources.SOURCE_BUILD),
        notes = listOf(
            "需要 64 位 x86_64 Python 3.11–3.15。",
            "可选择系统 Python、受管 CPython 或按固定配方源码构建 CPython。",
            "Endstone 不提供 RCON；控制台通过 Endstone CLI 的标准输入交互。",
        ),
    )
    override val requiresLicenseAcceptance: Boolean = true
    override val licenseTitle: String = "Minecraft 最终用户许可协议（BDS）"
    override val licenseSummary: String = "Endstone 运行在官方 BDS 之上；安装会下载并解压匹配版本的 Bedrock Dedicated Server，需同意 Mojang 的最终用户许可协议。"
    override val notes: List<String> = listOf(
        "当前模块对齐 Endstone 0.11.18 与 BDS 1.26.71（协议 1.26.70+）。",
        "每个实例在 .venv 中安装固定 endstone==0.11.18，不污染系统 Python。",
        "插件支持 Python wheel（.whl）与 C++ 共享库（.so/.dll）。",
    )
    override val installHint: String = "创建实例 venv → 安装固定 Endstone wheel → 下载指定版本 BDS 并校验 SHA-256 → 写入 Endstone/BDS 配置。"

    override fun supportedVersions(): List<TargetVersion> = listOf(
        TargetVersion("0.11.18", label = "0.11.18", note = "BDS 1.26.71 · Python 3.11–3.15", recommended = true),
    )

    override fun checkCompatibility(host: HostPlatform): CompatibilityReport {
        if ((!host.isLinux && !host.isWindows) || !host.isX64) {
            return CompatibilityReport.incompatible(
                "Endstone 提供 x86_64 Linux / Windows 构建，当前主机 ${host.label} 不受支持。",
                listOf(CompatibilityIssue("BLOCKER", "unsupported-platform", "需要 x86_64 Linux 或 Windows")),
            )
        }
        val system = pythonProvisioner.listSystem().filter { it.usable }
        if (system.isNotEmpty()) {
            val best = system.maxByOrNull { it.version }
            return CompatibilityReport.available(
                "检测到可用 Python（${best?.summary ?: "3.11+"}）；将基于它创建独立 venv。",
            )
        }
        val managed = pythonProvisioner.listManaged().any { it.usable }
        if (managed) {
            return CompatibilityReport.available("检测到受管 Python 运行时；可直接部署 Endstone。")
        }
        val recipe = pythonProvisioner.recipe(host)
        val recipeReady = recipe?.probe(host)?.ready == true
        val issues = mutableListOf(
            CompatibilityIssue(
                "INFO",
                "python-runtime",
                "未检测到 Python 3.11–3.15（64 位 x86_64）。可下载受管 CPython" +
                    if (recipeReady) "，或按固定配方源码构建 CPython。" else "；源码构建依赖不足，可在运行时页查看缺失项。",
            ),
        )
        return CompatibilityReport.needsRuntime(
            "需要 Python 3.11–3.15 运行时：可定位系统 Python、使用受管构建或源码构建。",
            issues,
        )
    }

    override fun runtimeProvisioner(): RuntimeProvisioner = pythonProvisioner

    override fun prepareConfig(
        instanceDir: Path,
        version: String,
        request: BedrockDeployRequest,
        runtime: RuntimeCandidate?,
        host: HostPlatform,
    ) {
        val bdsDir = instanceDir.resolve("bedrock_server")
        if (!Files.isDirectory(bdsDir)) return
        updateServerProperties(bdsDir, request)
        Files.createDirectories(bdsDir.resolve("plugins"))
    }

    override fun install(context: InstallContext): InstalledTarget {
        val version = context.version.ifBlank { recommendedVersion() }
        val release = bdsRelease(version)
            ?: throw BedrockRuntimeException("Endstone 模块不支持版本 $version（当前支持 ${supportedVersions().joinToString { it.version }}）")
        val runtime = context.runtime ?: throw BedrockRuntimeException("Endstone 需要 Python 运行时")
        if (!runtime.usable) throw BedrockRuntimeException("Python 运行时不可用：${runtime.issues.joinToString("；")}")

        Files.createDirectories(context.instanceDir)
        val venvDir = context.instanceDir.resolve(".venv")
        val venvPython = if (context.host.isWindows) venvDir.resolve("Scripts").resolve("python.exe") else venvDir.resolve("bin").resolve("python")
        if (!Files.isRegularFile(venvPython)) {
            context.progress(8, "创建 Endstone 实例虚拟环境")
            val result = CommandRunner.run(
                command = listOf(runtime.path, "-m", "venv", venvDir.toString()),
                workingDir = context.instanceDir,
                log = context.log,
                cancel = context.cancel,
                timeoutSeconds = 300L,
            )
            if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
            if (result.exitCode != 0 || !Files.isRegularFile(venvPython)) {
                throw BedrockRuntimeException("创建 Python venv 失败（exit=${result.exitCode}）: ${result.output.takeLast(500)}")
            }
        }
        ensurePip(venvPython, context)
        context.progress(25, "安装 endstone==$version 到实例 venv")
        val pip = CommandRunner.run(
            command = listOf(
                venvPython.toString(),
                "-m",
                "pip",
                "install",
                "--disable-pip-version-check",
                "--no-input",
                "endstone==$version",
            ),
            workingDir = context.instanceDir,
            log = context.log,
            cancel = context.cancel,
            timeoutSeconds = 1200L,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
        if (pip.exitCode != 0) {
            throw BedrockRuntimeException("安装 Endstone wheel 失败（exit=${pip.exitCode}）: ${pip.output.takeLast(600)}")
        }
        val endstoneExecutable = if (context.host.isWindows) venvDir.resolve("Scripts").resolve("endstone.exe")
        else venvDir.resolve("bin").resolve("endstone")
        if (!Files.isRegularFile(endstoneExecutable)) {
            throw BedrockRuntimeException("Endstone 安装后未找到启动脚本: $endstoneExecutable")
        }
        SafeArchives.markExecutable(endstoneExecutable)

        context.progress(60, "下载 BDS ${release.bdsVersion}")
        val bdsUrl = if (context.host.isWindows) {
            bdsWindowsUrlOverride ?: release.windowsUrl
        } else {
            bdsLinuxUrlOverride ?: release.linuxUrl
        }
        val bdsArchive = downloader.download(
            url = bdsUrl,
            target = cacheDir.resolve("bds-${release.bdsVersion}-${context.host.os}.zip"),
            expectedSha256 = if (context.host.isWindows) release.windowsSha256 else release.linuxSha256,
            onProgress = { done, total ->
                val pct = if (total > 0) (60 + done * 25 / total).coerceIn(60L, 85L).toInt() else 70
                context.progress(pct, "下载 BDS ${release.bdsVersion}（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
        val bdsDir = context.instanceDir.resolve("bedrock_server")
        // 解压共享缓存副本到实例目录；不把缓存路径暴露给实例
        SafeArchives.extractZip(bdsArchive, bdsDir, context.log)
        val exe = bdsDir.resolve(if (context.host.isWindows) "bedrock_server.exe" else "bedrock_server")
        if (!Files.isRegularFile(exe)) throw BedrockRuntimeException("BDS 解压后未找到 ${exe.fileName}")
        SafeArchives.markExecutable(exe)
        Files.writeString(bdsDir.resolve("version.txt"), release.bdsVersion + "\n")
        updateServerProperties(bdsDir, context.request)
        Files.createDirectories(bdsDir.resolve("plugins"))
        if (!Files.exists(context.instanceDir.resolve("endstone.toml"))) {
            Files.writeString(
                context.instanceDir.resolve("endstone.toml"),
                """
                [commands]
                log = true

                [settings]
                allow-client-packs = false
                connection-throttle = 4000
                """.trimIndent() + "\n",
            )
        }
        context.progress(94, "Endstone 配置完成")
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
                "bdsVersion" to release.bdsVersion,
                "endstoneVersion" to version,
                "bdsUrl" to bdsUrl,
            ),
        )
    }

    override fun launchSpec(context: LaunchContext): LaunchSpec {
        val venvDir = context.instanceDir.resolve(".venv")
        val endstoneExecutable = if (context.host.isWindows) venvDir.resolve("Scripts").resolve("endstone.exe")
        else venvDir.resolve("bin").resolve("endstone")
        if (!Files.isRegularFile(endstoneExecutable)) {
            throw BedrockRuntimeException("Endstone 启动脚本不存在: $endstoneExecutable")
        }
        val bdsDir = context.instanceDir.resolve("bedrock_server")
        if (!Files.isDirectory(bdsDir)) throw BedrockRuntimeException("BDS 目录不存在: $bdsDir")
        return LaunchSpec(
            command = listOf(
                endstoneExecutable.toAbsolutePath().normalize().toString(),
                "--server-folder",
                "bedrock_server",
                "--no-confirm",
            ),
            workingDir = context.instanceDir.toAbsolutePath().normalize(),
            environment = mapOf("PYTHONIOENCODING" to "UTF-8"),
            readyPattern = "Server started\\.|Done \\([^)]*\\)!",
            stopCommand = "stop",
            stopTimeoutSeconds = 30L,
        )
    }

    private fun ensurePip(venvPython: Path, context: InstallContext) {
        val check = CommandRunner.runCaptured(listOf(venvPython.toString(), "-m", "pip", "--version"), timeoutSeconds = 20L)
        if (check.exitCode == 0) return
        context.log("venv 缺少 pip，执行 ensurepip…")
        val result = CommandRunner.run(
            command = listOf(venvPython.toString(), "-m", "ensurepip", "--upgrade"),
            workingDir = context.instanceDir,
            log = context.log,
            cancel = context.cancel,
            timeoutSeconds = 180L,
        )
        if (result.exitCode != 0) {
            throw BedrockRuntimeException("无法在 venv 中初始化 pip: ${result.output.takeLast(400)}")
        }
    }

    private fun updateServerProperties(bdsDir: Path, request: BedrockDeployRequest) {
        val overrides = LinkedHashMap<String, String>()
        overrides["server-name"] = request.properties["server-name"]?.takeIf { it.isNotBlank() }
            ?: request.name.takeIf { it.isNotBlank() } ?: "Aluer Endstone"
        overrides["server-port"] = (request.serverPort ?: 19132).toString()
        overrides["enable-lan-visibility"] = request.properties["enable-lan-visibility"] ?: "false"
        val defaults = linkedMapOf(
            "server-name" to "Aluer Endstone",
            "server-port" to "19132",
            "enable-lan-visibility" to "false",
            "allow-list" to "false",
            "online-mode" to "true",
        )
        ConfigFiles.update(bdsDir.resolve("server.properties"), defaults, overrides)
    }

    private fun bdsRelease(endstoneVersion: String): EndstoneBdsRelease? = when (endstoneVersion) {
        "0.11.18" -> EndstoneBdsRelease(
            bdsVersion = "1.26.71",
            linuxUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.71.1.zip",
            linuxSha256 = "dfc2a3ff333d486442b774afac16ea1ef45bdb6f52bdd894add89573fbba2bb6",
            windowsUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-win/bedrock-server-1.26.71.1.zip",
            windowsSha256 = "eb4e3845b3d4bb31b4bbb520fa0c102e4106e2f94df3dd9b17dc57273d2d29ed",
        )
        else -> null
    }

    private data class EndstoneBdsRelease(
        val bdsVersion: String,
        val linuxUrl: String,
        val linuxSha256: String,
        val windowsUrl: String,
        val windowsSha256: String,
    )
}
