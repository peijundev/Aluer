package com.aluer.protocol.setup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 自托管服务端配置向导的阶段常量。
 *
 * 使用字符串而非枚举，兼容桌面端手工解析 JSON 以及未知字段的前向兼容。
 */
object SetupPhases {
    const val NOT_CONFIGURED = "NOT_CONFIGURED"
    const val DOWNLOADING = "DOWNLOADING"
    const val INSTALLING = "INSTALLING"
    const val EULA_PENDING = "EULA_PENDING"
    const val INITIALIZING = "INITIALIZING"
    const val STARTING_SERVER = "STARTING_SERVER"
    const val CONNECTING_RCON = "CONNECTING_RCON"
    const val READY = "READY"
    const val STOPPED = "STOPPED"
    const val FAILED = "FAILED"

    val ALL: List<String> = listOf(
        NOT_CONFIGURED,
        DOWNLOADING,
        INSTALLING,
        EULA_PENDING,
        INITIALIZING,
        STARTING_SERVER,
        CONNECTING_RCON,
        READY,
        STOPPED,
        FAILED,
    )
}

/** 安装任务状态常量。 */
object SetupJobStatus {
    const val RUNNING = "RUNNING"
    const val SUCCEEDED = "SUCCEEDED"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"
}

/** 本地 Java 运行时描述。 */
@Serializable
data class JavaRuntimeDto(
    val path: String = "",
    val version: String = "",
    val majorVersion: Int = 0,
    val vendor: String = "",
    /** 是否由 Aluer 下载并托管在数据目录 java/ 下。 */
    val managed: Boolean = false,
)

/** Paper 版本目录条目。 */
@Serializable
data class PaperVersionDto(
    val version: String = "",
    val versionGroup: String? = null,
    val latestBuild: Int? = null,
    val channel: String = "STABLE",
    val sizeBytes: Long? = null,
    val javaMinimum: Int? = null,
    val supportStatus: String? = null,
    val compatible: Boolean = true,
    val compatibleWithSelectedJava: Boolean = true,
    val recommended: Boolean = false,
    /** 是否为预发布版本（rc/pre/snapshot 等）。 */
    val prerelease: Boolean = false,
    /** 最新稳定 build（若该版本无稳定 build 则为 null）。 */
    val latestStableBuild: Int? = null,
)

/** Paper 构建下载条目。 */
@Serializable
data class PaperBuildDto(
    val id: Int = 0,
    val channel: String = "STABLE",
    val time: String? = null,
    val name: String = "",
    val size: Long = 0L,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val url: String = "",
)

/** GET /api/setup/paper/versions 响应。 */
@Serializable
data class PaperVersionsResponse(
    val versions: List<PaperVersionDto> = emptyList(),
    val javaRuntimes: List<JavaRuntimeDto> = emptyList(),
    val selectedJava: JavaRuntimeDto? = null,
    val preferredVersion: String = "",
    val recommendedVersion: String? = null,
    val includePrereleases: Boolean = false,
)

/** GET /api/setup/paper/versions/{version}/builds 响应。 */
@Serializable
data class PaperBuildsResponse(
    val version: String = "",
    val javaMinimum: Int? = null,
    val supportStatus: String? = null,
    val recommendedBuildId: Int? = null,
    val recommendedJvmFlags: List<String> = emptyList(),
    val includePrereleases: Boolean = false,
    val builds: List<PaperBuildDto> = emptyList(),
)

/** EULA 文档响应。 */
@Serializable
data class EulaDto(
    val sourceUrl: String = "",
    val fetchedAt: Long = 0L,
    val text: String = "",
    val cached: Boolean = false,
)

/** 下载请求 DTO（与控制器请求体手工解析共用）。 */
@Serializable
data class DownloadRequestDto(
    val version: String = "",
    val buildId: Int? = null,
    val serverDir: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
    val javaPath: String? = null,
    val platform: String = "PAPER",
    val loaderVersion: String = "",
    val installGeyser: Boolean = false,
    val installFloodgate: Boolean = false,
    val geyserBedrockPort: Int? = null,
)

/**
 * 异步任务快照。
 *
 * 同时保留 `id`/`jobId`、`progress`(0..1)/`progressPercent`(0..100)、
 * `downloadedBytes`/`bytesDownloaded` 以兼容不同调用方。
 */
@Serializable
data class SetupJobDto(
    val id: String = "",
    val jobId: String = "",
    val type: String = "download",
    val phase: String = SetupPhases.DOWNLOADING,
    val status: String = SetupJobStatus.RUNNING,
    val progress: Double = 0.0,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBps: Long = 0L,
    val message: String = "",
    val error: String? = null,
    val startedAt: Long = 0L,
    val finishedAt: Long? = null,
)

/** 脱敏后的自托管状态（不含 RCON 密码与 Agent token 明文）。 */
@Serializable
data class SetupStateDto(
    val phase: String = SetupPhases.NOT_CONFIGURED,
    val paperVersion: String = "",
    val paperBuild: Int? = null,
    val paperChannel: String = "",
    val jarName: String = "",
    val paperSha256: String = "",
    val serverDir: String = "",
    val javaPath: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int = 25565,
    val rconHost: String = "127.0.0.1",
    val rconPort: Int = 25575,
    val rconPasswordSet: Boolean = false,
    val agentId: String = "",
    val agentTokenSet: Boolean = false,
    val eulaAcceptedAt: Long? = null,
    val autoStart: Boolean = true,
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** 向导默认值。 */
@Serializable
data class SetupDefaultsDto(
    val serverDir: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
    val rconHost: String = "127.0.0.1",
    val enabled: Boolean = false,
    val preferredPaperVersion: String = "1.21.1",
)

/**
 * GET /api/setup/status 响应（桌面向导契约字段置前，额外诊断字段靠后）。
 */
@Serializable
data class SetupStatusDto(
    val enabled: Boolean = false,
    val phase: String = SetupPhases.NOT_CONFIGURED,
    val paperVersion: String = "",
    val paperBuild: Int? = null,
    val serverDir: String = "",
    val serverRunning: Boolean = false,
    val running: Boolean = false,
    val rconConnected: Boolean = false,
    val rconPort: Int? = null,
    val agentConnected: Boolean = false,
    val agentId: String = "",
    val lastError: String? = null,
    val activeJob: SetupJobDto? = null,
    val job: SetupJobDto? = null,
    val defaults: SetupDefaultsDto = SetupDefaultsDto(),
    val javaRuntimes: List<JavaRuntimeDto> = emptyList(),
    val rconPasswordConfigured: Boolean = false,
    val eulaAcceptedAt: Long? = null,
    val autoStart: Boolean = true,
    // 额外诊断字段（桌面端可忽略）
    val paperChannel: String = "",
    val jarName: String = "",
    val paperSha256: String = "",
    val javaPath: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int = 25565,
    val rconHost: String = "127.0.0.1",
    val agentTokenConfigured: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val platform: String = "PAPER",
    val gameVersion: String = "",
    val loaderVersion: String = "",
)

/** 协议 JSON 编解码配置。 */
object SetupJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
}
