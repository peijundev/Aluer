package com.aluer.bedrock.common

import com.aluer.paths.AluerPaths
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.CompatibilityStatuses
import com.aluer.protocol.deployment.DeploymentCapabilitiesDto
import com.aluer.protocol.deployment.DeploymentCompatibilityDto
import com.aluer.protocol.deployment.DeploymentCompatibilityIssueDto
import com.aluer.protocol.deployment.DeploymentTargetDto
import com.aluer.protocol.deployment.DeploymentTargetVersionDto
import com.aluer.protocol.deployment.RuntimeCandidateDto
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/** 当前引擎主机平台；所有兼容性判断都基于实际运行引擎的主机，而不是桌面客户端。 */
data class HostPlatform(val os: String, val arch: String) {
    val isLinux: Boolean get() = os == "linux"
    val isWindows: Boolean get() = os == "windows"
    val isMac: Boolean get() = os == "macos"
    val isX64: Boolean get() = arch == "x86_64"
    val label: String get() = "${osLabel()} / $arch"

    fun osLabel(): String = when (os) {
        "linux" -> "Linux"
        "windows" -> "Windows"
        "macos" -> "macOS"
        else -> os
    }

    companion object {
        fun detect(): HostPlatform {
            val osName = System.getProperty("os.name").orEmpty().lowercase()
            val os = when {
                osName.contains("win") -> "windows"
                osName.contains("mac") || osName.contains("darwin") -> "macos"
                osName.contains("linux") -> "linux"
                else -> osName.ifBlank { "unknown" }
            }
            val rawArch = System.getProperty("os.arch").orEmpty().lowercase()
            val arch = when (rawArch) {
                "amd64", "x86_64", "x64" -> "x86_64"
                "aarch64", "arm64" -> "aarch64"
                else -> rawArch.ifBlank { "unknown" }
            }
            return HostPlatform(os, arch)
        }
    }
}

/** 模块声明的能力清单；只有真正实现的能力才允许为 true。 */
data class BedrockCapabilities(
    val lifecycle: Boolean = true,
    val stdinConsole: Boolean = true,
    val logs: Boolean = true,
    val configEditing: Boolean = true,
    val networkProtection: Boolean = false,
    val rcon: Boolean = false,
    val agent: Boolean = false,
    val plugins: Boolean = false,
    val mods: Boolean = false,
    val versionSwitch: Boolean = false,
    val backup: Boolean = false,
    val gameplaySecurity: Boolean = false,
    val proxyBackends: Boolean = false,
    val geyser: Boolean = false,
    val eulaFile: Boolean = false,
    val pluginDirectory: String = "",
    val pluginExtensions: List<String> = emptyList(),
) {
    fun toDto(): DeploymentCapabilitiesDto = DeploymentCapabilitiesDto(
        lifecycle = lifecycle,
        stdinConsole = stdinConsole,
        logs = logs,
        configEditing = configEditing,
        networkProtection = networkProtection,
        rcon = rcon,
        agent = agent,
        plugins = plugins,
        mods = mods,
        versionSwitch = versionSwitch,
        backup = backup,
        gameplaySecurity = gameplaySecurity,
        proxyBackends = proxyBackends,
        geyser = geyser,
        eulaFile = eulaFile,
        pluginDirectory = pluginDirectory,
        pluginExtensions = pluginExtensions,
    )
}

data class RuntimeRequirement(
    val kind: String,
    val minVersion: String = "",
    val required: Boolean = kind != RuntimeKinds.NONE,
    val sources: List<String> = listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED),
    val notes: List<String> = emptyList(),
)

data class CompatibilityIssue(
    val severity: String = "INFO",
    val code: String = "",
    val message: String = "",
)

data class CompatibilityReport(
    val status: String,
    val summary: String,
    val issues: List<CompatibilityIssue> = emptyList(),
) {
    fun toDto(host: HostPlatform, requirement: RuntimeRequirement): DeploymentCompatibilityDto =
        DeploymentCompatibilityDto(
            status = status,
            summary = summary,
            os = host.os,
            arch = host.arch,
            runtimeKind = requirement.kind,
            runtimeMinVersion = requirement.minVersion,
            runtimeRequired = requirement.required,
            runtimeSources = requirement.sources,
            issues = issues.map {
                DeploymentCompatibilityIssueDto(severity = it.severity, code = it.code, message = it.message)
            },
        )

    companion object {
        fun available(summary: String, issues: List<CompatibilityIssue> = emptyList()): CompatibilityReport =
            CompatibilityReport(CompatibilityStatuses.AVAILABLE, summary, issues)

        fun experimental(summary: String, issues: List<CompatibilityIssue> = emptyList()): CompatibilityReport =
            CompatibilityReport(CompatibilityStatuses.EXPERIMENTAL, summary, issues)

        fun needsRuntime(summary: String, issues: List<CompatibilityIssue> = emptyList()): CompatibilityReport =
            CompatibilityReport(CompatibilityStatuses.NEEDS_RUNTIME, summary, issues)

        fun incompatible(summary: String, issues: List<CompatibilityIssue> = emptyList()): CompatibilityReport =
            CompatibilityReport(CompatibilityStatuses.INCOMPATIBLE, summary, issues)
    }
}

data class BuildDependency(
    val name: String,
    val required: Boolean = true,
    val found: Boolean,
    val hint: String = "",
    val version: String = "",
)

data class RecipeAvailability(
    val supported: Boolean,
    val reason: String = "",
    val dependencies: List<BuildDependency> = emptyList(),
) {
    val ready: Boolean get() = supported && dependencies.filter { it.required }.all { it.found }
}

/** 受信的版本化源码构建配方；只从 Aluer 代码库内固定配方和校验过的源码包执行。 */
interface SourceBuildRecipe {
    val label: String
    val description: String
    val version: String
    fun probe(host: HostPlatform = HostPlatform.detect()): RecipeAvailability

    /** 在 [installDir] 中构建并返回运行时可执行文件路径。 */
    fun build(context: ProvisionContext, installDir: Path): Path
}

data class ProvisionContext(
    val host: HostPlatform,
    val runtimeStoreRoot: Path = defaultRuntimesRoot(),
    val cacheDir: Path = AluerPaths.cacheDir().resolve("runtimes"),
    val log: (String) -> Unit = {},
    val progress: (Int, String) -> Unit = { _, _ -> },
    val cancel: AtomicBoolean = AtomicBoolean(false),
    val environment: Map<String, String> = emptyMap(),
) {
    fun runtimeDir(kind: String, version: String): Path =
        runtimeStoreRoot.resolve(kind.lowercase()).resolve(version).resolve("${host.os}-${host.arch}")

    companion object {
        fun defaultRuntimesRoot(): Path = AluerPaths.dataDirPath().resolve("runtimes")
    }
}

data class RuntimeCandidate(
    val kind: String,
    val version: String,
    val path: String,
    val source: String,
    val managed: Boolean,
    val usable: Boolean,
    val summary: String,
    val issues: List<String> = emptyList(),
) {
    fun toDto(): RuntimeCandidateDto = RuntimeCandidateDto(
        kind = kind,
        version = version,
        path = path,
        source = source,
        managed = managed,
        usable = usable,
        summary = summary,
        issues = issues,
    )
}

class BedrockRuntimeException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** 运行时供应 SPI：系统探测、受管下载、源码构建三种来源由各目标模块独立提供。 */
interface RuntimeProvisioner {
    val kind: String
    val defaultVersion: String get() = ""

    fun listSystem(): List<RuntimeCandidate>
    fun listManaged(): List<RuntimeCandidate>
    fun recipe(host: HostPlatform = HostPlatform.detect()): SourceBuildRecipe? = null
    fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate
    fun buildFromSource(context: ProvisionContext): RuntimeCandidate

    fun resolve(
        source: String,
        version: String = "",
        path: String = "",
        context: ProvisionContext = ProvisionContext(HostPlatform.detect()),
    ): RuntimeCandidate {
        val normalizedSource = source.trim().uppercase().ifBlank { RuntimeSources.SYSTEM }
        return when (normalizedSource) {
            RuntimeSources.SYSTEM -> resolveSystem(path, context)
            RuntimeSources.MANAGED -> resolveManaged(version.ifBlank { defaultVersion }, context)
            RuntimeSources.SOURCE_BUILD -> resolveSourceBuild(context)
            else -> throw BedrockRuntimeException("不支持的运行时来源: $source")
        }
    }

    fun resolveSystem(path: String, context: ProvisionContext): RuntimeCandidate {
        val requested = path.trim()
        if (requested.isEmpty()) {
            val best = listSystem().filter { it.usable }.maxByOrNull { it.version }
                ?: throw BedrockRuntimeException(
                    "${kind} 运行时未检测到可用系统版本；请安装后重试，或改用托管运行时/源码构建",
                )
            return best
        }
        val normalized = normalizePath(requested)
        val match = listSystem().firstOrNull {
            normalizePath(it.path) == normalized || normalizePath(it.path).startsWith("$normalized/")
        } ?: throw BedrockRuntimeException("指定的 $kind 运行时不存在或无法识别: $requested")
        if (!match.usable) {
            val reasons = match.issues.joinToString("；").ifBlank { "不满足版本或扩展要求" }
            throw BedrockRuntimeException("系统 $kind 运行时不可用（${match.path}）：$reasons")
        }
        return match
    }

    fun resolveManaged(version: String, context: ProvisionContext): RuntimeCandidate {
        val wanted = version.trim()
        listManaged().firstOrNull {
            it.usable && (wanted.isEmpty() || versionMatches(it.version, wanted))
        }?.let { return it }
        return provisionManaged(wanted, context)
    }

    fun resolveSourceBuild(context: ProvisionContext): RuntimeCandidate {
        val activeRecipe = recipe(context.host)
            ?: throw BedrockRuntimeException("$kind 未提供可在当前系统执行的源码构建配方")
        val availability = activeRecipe.probe(context.host)
        if (!availability.supported) {
            throw BedrockRuntimeException(availability.reason.ifBlank { "$kind 源码构建在当前系统不可用" })
        }
        if (!availability.ready) {
            val missing = availability.dependencies.filter { it.required && !it.found }
                .joinToString("、") { it.name }
            throw BedrockRuntimeException("源码构建缺少依赖：$missing")
        }
        listManaged().firstOrNull {
            it.usable && it.source == RuntimeSources.SOURCE_BUILD && versionMatches(it.version, activeRecipe.version)
        }?.let { return it }
        return buildFromSource(context)
    }

    private fun normalizePath(raw: String): String = runCatching {
        Path.of(raw).toAbsolutePath().normalize().toString().replace('\\', '/')
    }.getOrDefault(raw.replace('\\', '/').trimEnd('/'))

    companion object {
        fun versionMatches(actual: String, wanted: String): Boolean {
            val a = actual.trim().removePrefix("v")
            val w = wanted.trim().removePrefix("v")
            if (w.isEmpty()) return true
            return a == w || a.startsWith("$w.") || a.startsWith("$w-") || a.startsWith("$w+")
        }
    }
}

data class TargetVersion(
    val version: String,
    val label: String = version,
    val note: String = "",
    val prerelease: Boolean = false,
    val recommended: Boolean = false,
)

data class InstallContext(
    val instanceDir: Path,
    val version: String,
    val host: HostPlatform,
    val runtime: RuntimeCandidate?,
    val runtimeProvisioner: RuntimeProvisioner,
    val request: BedrockDeployRequest,
    val log: (String) -> Unit,
    val progress: (Int, String) -> Unit,
    val cancel: AtomicBoolean = AtomicBoolean(false),
)

data class LaunchRequest(
    val serverPort: Int,
    val rconPort: Int = 0,
    val extraPort: Int? = null,
    val memoryMb: Int = 2048,
    val rconPassword: String = "",
)

data class LaunchContext(
    val instanceDir: Path,
    val version: String,
    val host: HostPlatform,
    val runtime: RuntimeCandidate?,
    val request: LaunchRequest,
)

data class LaunchSpec(
    val command: List<String>,
    val workingDir: Path,
    val environment: Map<String, String> = emptyMap(),
    val readyPattern: String,
    val stopCommand: String = "stop",
    val stopTimeoutSeconds: Long = 30L,
)

data class InstalledTarget(
    val version: String,
    val runtime: RuntimeCandidate?,
    val launch: LaunchSpec,
    val metadata: Map<String, String> = emptyMap(),
)

/** 单个基岩版目标的完整领域模块。每个目标独立实现，禁止共享某目标的启动/下载假设。 */
interface BedrockTargetModule {
    val id: String
    val displayName: String
    val description: String
    val role: String get() = "SERVER"
    val maintenanceStatus: String get() = "ACTIVE"
    val capabilities: BedrockCapabilities
    val runtimeRequirement: RuntimeRequirement
    val requiresLicenseAcceptance: Boolean get() = false
    val licenseTitle: String get() = ""
    val licenseSummary: String get() = ""
    val notes: List<String> get() = emptyList()
    val securityNotice: String get() = ""
    val installHint: String get() = ""

    fun supportedVersions(): List<TargetVersion>
    fun recommendedVersion(): String = supportedVersions().firstOrNull { it.recommended }?.version
        ?: supportedVersions().firstOrNull()?.version.orEmpty()

    fun checkCompatibility(host: HostPlatform = HostPlatform.detect()): CompatibilityReport
    fun runtimeProvisioner(): RuntimeProvisioner

    /** 部署前写入目标默认配置；保留用户已有值。 */
    fun prepareConfig(instanceDir: Path, version: String, request: BedrockDeployRequest, runtime: RuntimeCandidate?, host: HostPlatform)

    /** 下载/安装目标本体（运行时已由编排层准备）。 */
    fun install(context: InstallContext): InstalledTarget

    /** 根据实例目录与运行时重建启动参数，用于重启与状态恢复。 */
    fun launchSpec(context: LaunchContext): LaunchSpec

    fun toDto(host: HostPlatform = HostPlatform.detect()): DeploymentTargetDto {
        val compatibility = checkCompatibility(host)
        return DeploymentTargetDto(
            id = id,
            edition = "BEDROCK",
            displayName = displayName,
            description = description,
            role = role,
            maintenanceStatus = maintenanceStatus,
            compatibility = compatibility.toDto(host, runtimeRequirement),
            capabilities = capabilities.toDto(),
            versions = supportedVersions().map {
                DeploymentTargetVersionDto(
                    version = it.version,
                    label = it.label,
                    note = it.note,
                    prerelease = it.prerelease,
                    recommended = it.recommended || it.version == recommendedVersion(),
                )
            },
            recommendedVersion = recommendedVersion(),
            requiresLicenseAcceptance = requiresLicenseAcceptance,
            licenseTitle = licenseTitle,
            licenseSummary = licenseSummary,
            installHint = installHint,
            notes = notes,
            securityNotice = securityNotice,
        )
    }
}
