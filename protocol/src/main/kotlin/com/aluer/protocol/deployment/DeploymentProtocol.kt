package com.aluer.protocol.deployment

import kotlinx.serialization.Serializable

/** 部署领域的两套逻辑体系；JE 与 BE 的流程与能力互不继承。 */
object DeploymentEditions {
    const val JAVA = "JAVA"
    const val BEDROCK = "BEDROCK"
}

/** 基岩版生态目标 ID（每个目标都有独立后端模块与运行时策略）。 */
object BedrockTargets {
    const val BDS = "BDS"
    const val LEVILAMINA = "LEVILAMINA"
    const val ENDSTONE = "ENDSTONE"
    const val NUKKIT = "NUKKIT"
    const val POCKETMINE = "POCKETMINE"
    const val ENDLINK = "ENDLINK"
}

/** 运行时种类。NONE 表示目标直接运行原生二进制，不需要外部语言运行时。 */
object RuntimeKinds {
    const val NONE = "NONE"
    const val JAVA = "JAVA"
    const val PYTHON = "PYTHON"
    const val PHP = "PHP"
    const val LIP = "LIP"
    const val WINE = "WINE"
}

/** 运行时来源：定位系统运行时、Aluer 托管下载、或在本机按固定配方源码编译。 */
object RuntimeSources {
    const val SYSTEM = "SYSTEM"
    const val MANAGED = "MANAGED"
    const val SOURCE_BUILD = "SOURCE_BUILD"
}

object CompatibilityStatuses {
    const val AVAILABLE = "AVAILABLE"
    const val NEEDS_RUNTIME = "NEEDS_RUNTIME"
    const val EXPERIMENTAL = "EXPERIMENTAL"
    const val INCOMPATIBLE = "INCOMPATIBLE"
}

object DeploymentTaskStatuses {
    const val RUNNING = "RUNNING"
    const val SUCCEEDED = "SUCCEEDED"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"
}

/**
 * 目标实际提供的能力清单。
 *
 * <p>桌面端只渲染声明为 true 的入口；不支持的能力不显示卡片、按钮或“未连接”占位。
 * 能力清单必须由后端模块的真实实现支撑，不能在 UI 层硬编码。</p>
 */
@Serializable
data class DeploymentCapabilitiesDto(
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
)

@Serializable
data class DeploymentCompatibilityIssueDto(
    val severity: String = "WARNING",
    val code: String = "",
    val message: String = "",
)

@Serializable
data class DeploymentCompatibilityDto(
    val status: String = CompatibilityStatuses.AVAILABLE,
    val summary: String = "",
    val os: String = "",
    val arch: String = "",
    val runtimeKind: String = RuntimeKinds.NONE,
    val runtimeMinVersion: String = "",
    val runtimeRequired: Boolean = false,
    val runtimeSources: List<String> = emptyList(),
    val issues: List<DeploymentCompatibilityIssueDto> = emptyList(),
)

@Serializable
data class DeploymentTargetVersionDto(
    val version: String = "",
    val label: String = "",
    val note: String = "",
    val prerelease: Boolean = false,
    val recommended: Boolean = false,
)

@Serializable
data class DeploymentTargetDto(
    val id: String = "",
    val edition: String = DeploymentEditions.BEDROCK,
    val displayName: String = "",
    val description: String = "",
    val role: String = "SERVER",
    val maintenanceStatus: String = "ACTIVE",
    val compatibility: DeploymentCompatibilityDto = DeploymentCompatibilityDto(),
    val capabilities: DeploymentCapabilitiesDto = DeploymentCapabilitiesDto(),
    val versions: List<DeploymentTargetVersionDto> = emptyList(),
    val recommendedVersion: String = "",
    val requiresLicenseAcceptance: Boolean = false,
    val licenseTitle: String = "",
    val licenseSummary: String = "",
    val installHint: String = "",
    val notes: List<String> = emptyList(),
    val securityNotice: String = "",
)

@Serializable
data class DeploymentTargetsResponse(
    val edition: String = DeploymentEditions.BEDROCK,
    val os: String = "",
    val arch: String = "",
    val targets: List<DeploymentTargetDto> = emptyList(),
)

@Serializable
data class RuntimeCandidateDto(
    val kind: String = RuntimeKinds.NONE,
    val version: String = "",
    val path: String = "",
    val source: String = RuntimeSources.SYSTEM,
    val managed: Boolean = false,
    val usable: Boolean = false,
    val summary: String = "",
    val issues: List<String> = emptyList(),
)

@Serializable
data class BuildDependencyDto(
    val name: String = "",
    val required: Boolean = true,
    val found: Boolean = false,
    val hint: String = "",
    val version: String = "",
)

@Serializable
data class RuntimeRecipeDto(
    val supported: Boolean = false,
    val label: String = "",
    val description: String = "",
    val version: String = "",
    val ready: Boolean = false,
    val unavailableReason: String = "",
    val dependencies: List<BuildDependencyDto> = emptyList(),
)

@Serializable
data class DeploymentRuntimesResponse(
    val target: String = "",
    val runtimeKind: String = RuntimeKinds.NONE,
    val runtimeStorePath: String = "",
    val defaultVersion: String = "",
    val system: List<RuntimeCandidateDto> = emptyList(),
    val managed: List<RuntimeCandidateDto> = emptyList(),
    val recipe: RuntimeRecipeDto = RuntimeRecipeDto(),
)

@Serializable
data class RuntimePrepareRequest(
    val target: String = "",
    val source: String = RuntimeSources.MANAGED,
    val version: String = "",
    val path: String = "",
)

@Serializable
data class BedrockDeployRequest(
    val name: String = "",
    val id: String = "",
    val target: String = "",
    val version: String = "",
    val runtimeSource: String = RuntimeSources.MANAGED,
    val runtimePath: String = "",
    val runtimeVersion: String = "",
    val serverPort: Int? = null,
    val extraPort: Int? = null,
    val rconPort: Int? = null,
    val memoryMb: Int? = null,
    val autoStart: Boolean = true,
    val acceptLicense: Boolean = false,
    /** 额外配置覆盖（例如 Endlink 的 backend.host/backend.port）。 */
    val properties: Map<String, String> = emptyMap(),
)

@Serializable
data class DeploymentTaskDto(
    val id: String = "",
    val kind: String = "INSTALL",
    val target: String = "",
    val instanceId: String = "",
    val phase: String = "PREPARING",
    val status: String = DeploymentTaskStatuses.RUNNING,
    val progressPercent: Int = 0,
    val message: String = "",
    val logs: List<String> = emptyList(),
    val error: String? = null,
    val runtimePath: String = "",
    val runtimeVersion: String = "",
    val runtimeSource: String = "",
    val startedAt: Long = 0L,
    val finishedAt: Long? = null,
)

@Serializable
data class DeploymentOperationResponse(
    val status: String = "ok",
    val message: String = "",
    val task: DeploymentTaskDto? = null,
    val instance: com.aluer.protocol.server.ServerInstanceDto? = null,
)

@Serializable
data class BedrockAddonUploadResult(
    val status: String = "ok",
    val message: String = "",
    val addons: com.aluer.protocol.server.ServerAddonsResponse? = null,
)
