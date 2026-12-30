package com.aluer.desktop.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 自托管安装任务信息。 */
data class SetupJob(
    val jobId: String = "",
    val phase: String = "",
    val status: String = "",
    val progress: Double = 0.0,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBps: Double = 0.0,
    val message: String = "",
    val error: String = "",
)

/** 默认自托管参数。 */
data class SetupDefaults(
    val serverDir: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
)

/** 本地 Java 运行时探测结果。 */
data class JavaRuntime(
    val path: String = "",
    val version: String = "",
    val majorVersion: Int = 0,
    val vendor: String = "",
    val managed: Boolean = false,
)

/** 自托管安装状态快照（与 /api/setup/status 对齐，宽松解析）。 */
data class SetupStatus(
    val enabled: Boolean = false,
    val phase: String = "NOT_CONFIGURED",
    val platform: String = "PAPER",
    val gameVersion: String = "",
    val loaderVersion: String = "",
    val paperVersion: String = "",
    val paperBuild: Int? = null,
    val serverDir: String = "",
    val serverRunning: Boolean = false,
    val rconConnected: Boolean = false,
    val rconPort: Int? = null,
    val agentConnected: Boolean = false,
    val agentId: String = "",
    val lastError: String = "",
    val activeJob: SetupJob? = null,
    val defaults: SetupDefaults = SetupDefaults(),
    val javaRuntimes: List<JavaRuntime> = emptyList(),
    val eulaAcceptedAt: Long? = null,
    val rconPasswordConfigured: Boolean = false,
    val autoStart: Boolean = true,
) {
    val isReady: Boolean get() = phase.equals("READY", ignoreCase = true)
    val isBusy: Boolean get() = activeJob?.let { it.status.equals("RUNNING", true) } == true
    val isFailed: Boolean get() = phase.equals("FAILED", ignoreCase = true)
}

/** Paper 版本目录项。 */
data class PaperVersionSummary(
    val version: String = "",
    val latestBuild: Int? = null,
    val channel: String = "",
    val sizeBytes: Long? = null,
    val javaMinimum: Int? = null,
    val supportStatus: String = "",
    val recommended: Boolean = false,
    val compatibleWithSelectedJava: Boolean = true,
    val prerelease: Boolean = false,
    val latestStableBuild: Int? = null,
    val versionGroup: String? = null,
)

/** Paper 版本目录响应。 */
data class PaperVersionCatalog(
    val versions: List<PaperVersionSummary> = emptyList(),
    val javaRuntimes: List<JavaRuntime> = emptyList(),
    val selectedJava: JavaRuntime? = null,
)

/** 单个 Paper build。 */
data class PaperBuildSummary(
    val id: Int = 0,
    val channel: String = "",
    val time: String = "",
    val name: String = "",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val url: String = "",
)

/** EULA 文档。 */
data class EulaDocument(
    val sourceUrl: String = "",
    val fetchedAt: Long = 0L,
    val text: String = "",
)

/** 解析自托管相关 JSON；字段缺失时使用安全默认值。 */
object SetupModels {
    fun parseJob(element: JsonElement?): SetupJob? {
        val obj = element as? JsonObject ?: return null
        return SetupJob(
            jobId = obj.str("jobId").ifBlank { obj.str("id") },
            phase = obj.str("phase"),
            status = obj.str("status"),
            progress = obj.doubleOr("progress", 0.0),
            progressPercent = obj.intOr("progressPercent", 0),
            downloadedBytes = obj.longOr("downloadedBytes", 0L),
            totalBytes = obj.longOr("totalBytes", 0L),
            speedBps = obj.doubleOr("speedBps", 0.0),
            message = obj.str("message"),
            error = obj.str("error"),
        )
    }

    fun parseStatus(element: JsonElement): SetupStatus {
        val root = element as? JsonObject ?: return SetupStatus()
        val nested = root.objOrNull("selfHosted") ?: root.objOrNull("state") ?: root
        val paperObj = nested.objOrNull("paper")
        val defaultsObj = root.objOrNull("defaults") ?: nested.objOrNull("defaults")
        val job = parseJob(root["activeJob"] ?: root["job"] ?: nested["activeJob"] ?: nested["job"])
        val phase = nested.str("phase").ifBlank { root.str("phase") }
        val version = nested.str("paperVersion").ifBlank { paperObj?.str("version").orEmpty() }
        val build = nested.intOrNull("paperBuild")
            ?: paperObj?.intOrNull("build")
            ?: paperObj?.intOrNull("id")
        return SetupStatus(
            enabled = root.boolOr("enabled", true),
            phase = phase.ifBlank { "NOT_CONFIGURED" },
            platform = nested.str("platform").ifBlank { "PAPER" },
            gameVersion = nested.str("gameVersion").ifBlank { version },
            loaderVersion = nested.str("loaderVersion"),
            paperVersion = version,
            paperBuild = build,
            serverDir = nested.str("serverDir").ifBlank { defaultsObj?.str("serverDir").orEmpty() },
            serverRunning = nested.boolOr("serverRunning", false),
            rconConnected = nested.boolOr("rconConnected", false),
            rconPort = nested.intOrNull("rconPort"),
            agentConnected = nested.boolOr("agentConnected", false),
            agentId = nested.str("agentId"),
            lastError = nested.str("lastError").ifBlank { nested.str("error") },
            activeJob = job,
            defaults = SetupDefaults(
                serverDir = defaultsObj?.str("serverDir").orEmpty(),
                memoryMb = defaultsObj?.intOr("memoryMb", 2048) ?: 2048,
                serverPort = defaultsObj?.intOr("serverPort", 25565) ?: 25565,
                rconPort = defaultsObj?.intOr("rconPort", 25575) ?: 25575,
            ),
            javaRuntimes = parseRuntimes(root["javaRuntimes"] ?: nested["javaRuntimes"]),
            eulaAcceptedAt = nested.longOrNull("eulaAcceptedAt"),
            rconPasswordConfigured = nested.boolOr("rconPasswordConfigured", false),
            autoStart = nested.boolOr("autoStart", true),
        )
    }

    fun parseRuntimes(element: JsonElement?): List<JavaRuntime> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonObject -> JavaRuntime(
                    path = item.str("path").ifBlank { item.str("home") },
                    version = item.text("version") ?: item.str("major"),
                    majorVersion = item.intOr("majorVersion", 0),
                    vendor = item.str("vendor"),
                    managed = item.boolOr("managed", false),
                )
                is JsonPrimitive -> JavaRuntime(path = "", version = item.content)
                else -> null
            }
        }
    }

    fun parsePaperVersion(item: JsonObject): PaperVersionSummary = PaperVersionSummary(
        version = item.str("version").ifBlank { item.str("id") },
        latestBuild = item.intOrNull("latestBuild") ?: item.intOrNull("latest_build") ?: item.intOrNull("build"),
        channel = item.str("channel"),
        sizeBytes = item.longOrNull("sizeBytes") ?: item.longOrNull("size"),
        javaMinimum = item.intOrNull("javaMinimum") ?: item.intOrNull("javaMin")
            ?: item.objOrNull("java")?.intOrNull("minimum"),
        supportStatus = item.str("supportStatus").ifBlank { item.str("support") },
        recommended = item.boolOr("recommended", false),
        compatibleWithSelectedJava = item.boolOr("compatibleWithSelectedJava", true),
        prerelease = item.boolOr("prerelease", false),
        latestStableBuild = item.intOrNull("latestStableBuild"),
        versionGroup = item.text("versionGroup"),
    )

    fun parsePaperCatalog(element: JsonElement): PaperVersionCatalog {
        val obj = element as? JsonObject
        val array = when (element) {
            is JsonArray -> element
            else -> obj?.arr("versions") ?: JsonArray(emptyList())
        }
        val versions = array.mapNotNull { (it as? JsonObject)?.let(::parsePaperVersion) }
            .filter { it.version.isNotBlank() }
        return PaperVersionCatalog(
            versions = versions,
            javaRuntimes = parseRuntimes(obj?.get("javaRuntimes")),
            selectedJava = obj?.objOrNull("selectedJava")?.let {
                JavaRuntime(
                    path = it.str("path").ifBlank { it.str("home") },
                    version = it.text("version") ?: it.str("major"),
                    majorVersion = it.intOr("majorVersion", 0),
                    vendor = it.str("vendor"),
                    managed = it.boolOr("managed", false),
                )
            },
        )
    }

    fun parseBuilds(element: JsonElement): List<PaperBuildSummary> {
        val obj = element as? JsonObject
        val array = when (element) {
            is JsonArray -> element
            else -> obj?.arr("builds") ?: JsonArray(emptyList())
        }
        return array.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            PaperBuildSummary(
                id = item.intOr("id", 0),
                channel = item.str("channel"),
                time = item.str("time"),
                name = item.str("name").ifBlank { "paper-${item.str("version")}-${item.intOr("id", 0)}.jar" },
                sizeBytes = item.longOr("sizeBytes", item.longOr("size", 0L)),
                sha256 = item.str("sha256"),
                url = item.str("url"),
            )
        }
    }

    fun parseEula(element: JsonElement): EulaDocument {
        val obj = element as? JsonObject ?: return EulaDocument()
        val nested = obj.objOrNull("eula") ?: obj
        return EulaDocument(
            sourceUrl = nested.str("sourceUrl").ifBlank { nested.str("url") },
            fetchedAt = nested.longOr("fetchedAt", 0L),
            text = nested.str("text").ifBlank { nested.str("content") },
        )
    }
}
