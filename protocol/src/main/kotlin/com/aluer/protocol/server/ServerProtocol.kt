package com.aluer.protocol.server

import com.aluer.protocol.setup.SetupJobDto
import kotlinx.serialization.Serializable

/** 单个受管 Paper 实例的对外摘要（不含 RCON 密码与 Agent token 明文）。 */
@Serializable
data class ServerInstanceDto(
    val id: String = "",
    val name: String = "",
    val phase: String = "NOT_CONFIGURED",
    val paperVersion: String = "",
    val paperBuild: Int? = null,
    val serverDir: String = "",
    val serverRunning: Boolean = false,
    val rconConnected: Boolean = false,
    val agentConnected: Boolean = false,
    val agentId: String = "",
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
    val memoryMb: Int = 2048,
    val autoStart: Boolean = true,
    val lastError: String? = null,
    val activeJob: SetupJobDto? = null,
    val job: SetupJobDto? = null,
    val eulaAcceptedAt: Long? = null,
    val javaPath: String = "",
    val managedJava: Boolean = false,
    val jvmFlags: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val default: Boolean = false,
    val enabled: Boolean = false,
    val platform: String = "PAPER",
    val gameVersion: String = "",
    val loaderVersion: String = "",
    val supportsRcon: Boolean = true,
    val supportsAgent: Boolean = true,
    val requiresEula: Boolean = true,
    val configFormat: String = "properties",
    val addonKind: String = "plugin",
    val addonDirectory: String = "plugins",
    val proxy: Boolean = false,
    /** 逻辑体系：JAVA / BEDROCK；旧 JE 实例反序列化后默认 JAVA。 */
    val edition: String = "JAVA",
    /** BE 目标 ID（BDS / ENDSTONE / NUKKIT ...）；JE 实例留空。 */
    val bedrockTarget: String = "",
    /** BE 目标声明的真实能力清单；JE 实例为 null，继续使用上方 JE 字段。 */
    val capabilities: com.aluer.protocol.deployment.DeploymentCapabilitiesDto? = null,
    val runtimeKind: String = "",
    val runtimeSource: String = "",
    val runtimeVersion: String = "",
    val runtimePath: String = "",
    val maintenanceStatus: String = "ACTIVE",
    val extraPort: Int? = null,
)

@Serializable
data class ServerInstancesResponse(
    val items: List<ServerInstanceDto> = emptyList(),
    val defaultInstanceId: String = "",
    val enabled: Boolean = false,
    val javaRuntimes: List<com.aluer.protocol.setup.JavaRuntimeDto> = emptyList(),
)

@Serializable
data class ServerCreateInstanceRequest(
    val id: String = "",
    val name: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int? = null,
    val rconPort: Int? = null,
    val autoStart: Boolean = true,
    val paperVersion: String = "",
    val platform: String = "PAPER",
    val gameVersion: String = "",
    val loaderVersion: String = "",
)

@Serializable
data class ServerUpdateInstanceRequest(
    val name: String? = null,
    val memoryMb: Int? = null,
    val serverPort: Int? = null,
    val rconPort: Int? = null,
    val autoStart: Boolean? = null,
    val jvmFlags: List<String>? = null,
)

@Serializable
data class ServerDownloadRequest(
    val version: String = "",
    val buildId: Int? = null,
    val memoryMb: Int? = null,
    val serverPort: Int? = null,
    val rconPort: Int? = null,
    val javaPath: String? = null,
    val platform: String? = null,
    val gameVersion: String? = null,
    val loaderVersion: String? = null,
    val installGeyser: Boolean = false,
    val installFloodgate: Boolean = false,
    val geyserBedrockPort: Int? = null,
)

/** 实例 Geyser/Floodgate 安装状态与自动配置摘要。 */
@Serializable
data class GeyserStatusDto(
    val instanceId: String = "",
    val platform: String = "",
    val gameVersion: String = "",
    val supported: Boolean = false,
    val unsupportedReason: String? = null,
    val geyserAvailable: Boolean = false,
    val geyserUnavailableReason: String? = null,
    val geyserInstalled: Boolean = false,
    val geyserVersion: String = "",
    val geyserFile: String = "",
    val floodgateSupported: Boolean = false,
    val floodgateAvailable: Boolean = false,
    val floodgateUnavailableReason: String? = null,
    val floodgateInstalled: Boolean = false,
    val floodgateVersion: String = "",
    val floodgateFile: String = "",
    val fabricApiRequired: Boolean = false,
    val fabricApiInstalled: Boolean = false,
    val bedrockPort: Int = 19132,
    val javaPort: Int = 0,
    val authType: String = "",
    val configPath: String = "",
    val floodgateConfigPath: String = "",
    val serverRunning: Boolean = false,
    val restartRequired: Boolean = false,
    val warnings: List<String> = emptyList(),
    val installing: Boolean = false,
    val installProgressPercent: Int = 0,
    val installMessage: String = "",
    val installError: String? = null,
    val installLogs: List<String> = emptyList(),
)

@Serializable
data class GeyserInstallRequest(
    val floodgate: Boolean = false,
    val bedrockPort: Int? = null,
    val restart: Boolean = false,
)

@Serializable
data class GeyserOperationResponse(
    val status: String = "ok",
    val message: String = "",
    val geyser: GeyserStatusDto? = null,
    val jobId: String? = null,
)

@Serializable
data class ServerOperationResponse(
    val status: String = "ok",
    val message: String = "",
    val instance: ServerInstanceDto? = null,
    val jobId: String? = null,
)

@Serializable
data class ServerCommandRequest(
    val command: String = "",
)

@Serializable
data class ServerCommandResponse(
    val command: String = "",
    val output: String = "",
    val transport: String = "",
    val ok: Boolean = true,
)

@Serializable
data class ServerBroadcastRequest(
    val message: String = "",
)

@Serializable
data class ServerPlayersResponse(
    val players: List<String> = emptyList(),
    val count: Int = 0,
    val max: Int = 0,
    val raw: String = "",
    val available: Boolean = false,
)

@Serializable
data class ServerPlayerActionRequest(
    val action: String = "",
    val reason: String = "",
    val value: String = "",
)

@Serializable
data class ServerPlayerActionResponse(
    val action: String = "",
    val player: String = "",
    val command: String = "",
    val output: String = "",
    val ok: Boolean = true,
)

@Serializable
data class ServerJavaEnsureRequest(
    val majorVersion: Int = 21,
)

@Serializable
data class ServerJavaRuntimesResponse(
    val runtimes: List<com.aluer.protocol.setup.JavaRuntimeDto> = emptyList(),
    val managedJavaRoot: String = "",
)

/** 单个 server.properties 可编辑字段（附类型/分组/校验元数据）。 */
@Serializable
data class ServerConfigEntryDto(
    val key: String = "",
    val value: String = "",
    val type: String = "string",
    val label: String = "",
    val description: String = "",
    val group: String = "advanced",
    val groupTitle: String = "",
    val options: List<String> = emptyList(),
    val minValue: Int? = null,
    val maxValue: Int? = null,
    val restartRequired: Boolean = true,
)

/** 服务器图标（server-icon.png，Minecraft 要求 64x64 PNG）信息。 */
@Serializable
data class ServerIconInfoDto(
    val present: Boolean = false,
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val sha256: String = "",
    /** 直接可用于 img/Compose 预览的 data URL（data:image/png;base64,...）。 */
    val dataUrl: String = "",
)

/** GET /api/server/instances/{id}/config 响应。 */
@Serializable
data class ServerConfigDto(
    val instanceId: String = "",
    val serverDir: String = "",
    val running: Boolean = false,
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
    val properties: Map<String, String> = emptyMap(),
    val entries: List<ServerConfigEntryDto> = emptyList(),
    val icon: ServerIconInfoDto = ServerIconInfoDto(),
)

/** PUT /api/server/instances/{id}/config 请求：仅提交需要修改的键值。 */
@Serializable
data class ServerConfigUpdateRequest(
    val properties: Map<String, String> = emptyMap(),
    /** 运行中时保存完成后是否自动重启实例使配置生效。 */
    val restart: Boolean = false,
)

/** PUT/DELETE 图标请求。 */
@Serializable
data class ServerIconUpdateRequest(
    val pngBase64: String = "",
    val restart: Boolean = false,
)

/** 保存服务器配置/图标后的响应。 */
@Serializable
data class ServerConfigUpdateResponse(
    val status: String = "saved",
    /** 修改已写入文件，但实例正在运行，需要重启后生效。 */
    val restartRequired: Boolean = false,
    /** 已按请求触发自动重启任务。 */
    val restarting: Boolean = false,
    val changedKeys: List<String> = emptyList(),
    val config: ServerConfigDto = ServerConfigDto(),
)

/** 平台能力描述（GET /api/server/platforms）。 */
@Serializable
data class ServerPlatformDto(
    val id: String = "",
    val displayName: String = "",
    val description: String = "",
    val supportsRcon: Boolean = true,
    val supportsAgent: Boolean = true,
    val agentKind: String? = null,
    val requiresEula: Boolean = true,
    val addonKind: String = "plugin",
    val addonDirectory: String = "plugins",
    val configFormat: String = "properties",
    val proxy: Boolean = false,
    val playerActions: List<String> = emptyList(),
    val supportsGeyser: Boolean = true,
    val supportsFloodgate: Boolean = true,
)

@Serializable
data class ServerPlatformsResponse(
    val items: List<ServerPlatformDto> = emptyList(),
)

@Serializable
data class ServerPlatformVersionDto(
    val version: String = "",
    val displayName: String = "",
    val recommended: Boolean = false,
    val prerelease: Boolean = false,
    val javaMinimum: Int? = null,
    val supportStatus: String? = null,
    val latestLoaderVersion: String? = null,
)

@Serializable
data class ServerPlatformVersionsResponse(
    val platform: String = "",
    val versions: List<ServerPlatformVersionDto> = emptyList(),
    val recommendedVersion: String? = null,
    val includePrereleases: Boolean = false,
)

@Serializable
data class ServerPlatformLoaderDto(
    val id: String = "",
    val version: String = "",
    val channel: String = "STABLE",
    val time: String? = null,
    val name: String = "",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val url: String = "",
    val recommended: Boolean = false,
)

@Serializable
data class ServerPlatformLoadersResponse(
    val platform: String = "",
    val gameVersion: String = "",
    val javaMinimum: Int? = null,
    val supportStatus: String? = null,
    val recommendedLoaderVersion: String? = null,
    val recommendedJvmFlags: List<String> = emptyList(),
    val includePrereleases: Boolean = false,
    val loaders: List<ServerPlatformLoaderDto> = emptyList(),
)

/** 插件/模组元数据（从 JAR 元数据文件只读解析）。 */
@Serializable
data class ServerAddonMetadataDto(
    val name: String = "",
    val version: String = "",
    val description: String = "",
    val authors: List<String> = emptyList(),
    val loader: String = "",
    val main: String = "",
    val entrypoints: List<String> = emptyList(),
)

@Serializable
data class ServerAddonDto(
    val fileName: String = "",
    val name: String = "",
    val version: String = "",
    val description: String = "",
    val authors: List<String> = emptyList(),
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val enabled: Boolean = true,
    val managed: Boolean = false,
    val protected: Boolean = false,
    val isMod: Boolean = false,
    val modifiedAt: Long = 0L,
    val metadata: ServerAddonMetadataDto = ServerAddonMetadataDto(),
)

@Serializable
data class ServerAddonsResponse(
    val instanceId: String = "",
    val platform: String = "PAPER",
    val kind: String = "plugin",
    val directory: String = "plugins",
    val disabledDirectory: String = "plugins-disabled",
    val maxUploadBytes: Long = 104857600L,
    val running: Boolean = false,
    val items: List<ServerAddonDto> = emptyList(),
)

@Serializable
data class ServerAddonOperationResponse(
    val status: String = "ok",
    val message: String = "",
    val restartRequired: Boolean = false,
    val restarting: Boolean = false,
    val changedFiles: List<String> = emptyList(),
    val addons: ServerAddonsResponse = ServerAddonsResponse(),
)
