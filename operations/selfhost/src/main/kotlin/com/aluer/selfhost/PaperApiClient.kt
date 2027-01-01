package com.aluer.selfhost

import com.aluer.protocol.setup.JavaRuntimeDto
import com.aluer.protocol.setup.PaperBuildDto
import com.aluer.protocol.setup.PaperVersionDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class PaperCatalog(
    val versions: List<PaperVersionDto>,
    val recommendedVersion: String?,
)

data class PaperVersionInfo(
    val version: String,
    val javaMinimum: Int?,
    val supportStatus: String?,
    val buildIds: List<Int>,
    val recommendedJvmFlags: List<String> = emptyList(),
)

/**
 * PaperMC Fill v3 API 客户端。
 *
 * 端点：
 * - GET /projects/paper 获取按主版本分组稳定的版本目录（过滤 pre/rc/snapshot 等预发布版本）；
 * - GET /projects/paper/versions/{version} 获取 java.version.minimum、support.status 与 builds 列表；
 * - GET /projects/paper/versions/{version}/builds 获取构建列表及 downloads["server:default"]。
 *
 * 所有响应按 TTL 缓存；网络/解析/HTTP 错误统一转换为带上下文的 [PaperApiException]。
 */
open class PaperApiClient(
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val preferredVersion: String = DEFAULT_PREFERRED_VERSION,
    private val cacheTtlSeconds: Long = 300L,
    private val javaRuntimeProvider: () -> List<JavaRuntimeDto> = { JavaRuntimeDetector.detect() },
    private val httpClient: HttpClient = defaultHttpClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class CacheEntry<T>(val value: T, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry<Any>>()

    @Volatile
    private var runtimeCache: Pair<Long, List<JavaRuntimeDto>>? = null

    private val baseUrl: String = apiBaseUrl.trim().trimEnd('/').ifEmpty { DEFAULT_API_BASE_URL }
    private val preferred: String = preferredVersion.trim().ifEmpty { DEFAULT_PREFERRED_VERSION }

    fun clearCache() {
        cache.clear()
    }

    /** 当前配置的推荐基线版本。 */
    open fun preferredVersion(): String = preferred

    /** 本地 Java 运行时列表（缓存 60 秒）。 */
    open fun localJavaRuntimes(): List<JavaRuntimeDto> {
        val now = clock()
        runtimeCache?.let { cached ->
            if (now - cached.first in 0..RUNTIME_CACHE_TTL_MS) {
                return cached.second
            }
        }
        val detected = try {
            javaRuntimeProvider().sortedWith(compareByDescending<JavaRuntimeDto> { it.majorVersion }.thenBy { it.path })
        } catch (_: Exception) {
            emptyList()
        }
        runtimeCache = now to detected
        return detected
    }

    /** 清理本地 Java 探测缓存并立即重新扫描系统运行时。 */
    open fun refreshLocalJavaRuntimes(): List<JavaRuntimeDto> {
        runtimeCache = null
        return localJavaRuntimes()
    }

    /**
     * 获取 Paper 1.17+ 版本目录（按版本号降序），并结合本地/托管 Java 运行时标记兼容性与推荐版本。
     *
     * @param includePrereleases 是否包含 rc/pre/snapshot 等预发布版本（默认仅稳定版）
     */
    @JvmOverloads
    open fun getCatalog(includePrereleases: Boolean = false): PaperCatalog {
        val allEntries = parseProjectVersions()
        val entries = allEntries.filter { (version, _) -> includePrereleases || !isPrereleaseVersion(version) }
        val infos = fetchVersionInfos(entries.map { it.first })
        val runtimes = localJavaRuntimes()

        fun compatible(info: PaperVersionInfo?): Boolean {
            val minimum = info?.javaMinimum ?: return true
            return runtimes.any { it.majorVersion >= minimum }
        }

        val stableEntries = entries.filter { !isPrereleaseVersion(it.first) }.ifEmpty { entries }
        val recommended = if (preferred.isNotEmpty()
            && entries.any { it.first == preferred }
            && compatible(infos[preferred])
        ) {
            preferred
        } else {
            stableEntries.firstOrNull { compatible(infos[it.first]) }?.first
                ?: entries.firstOrNull { compatible(infos[it.first]) }?.first
        }

        val versions = entries.map { (version, group) ->
            val info = infos[version]
            val compatibleFlag = compatible(info)
            PaperVersionDto(
                version = version,
                versionGroup = group,
                latestBuild = info?.buildIds?.maxOrNull(),
                channel = if (isPrereleaseVersion(version)) "PRERELEASE" else "STABLE",
                sizeBytes = null,
                javaMinimum = info?.javaMinimum,
                supportStatus = info?.supportStatus,
                compatible = compatibleFlag,
                compatibleWithSelectedJava = compatibleFlag,
                recommended = version == recommended,
                prerelease = isPrereleaseVersion(version),
                latestStableBuild = info?.buildIds?.maxOrNull(),
            )
        }
        return PaperCatalog(versions = versions, recommendedVersion = recommended)
    }

    /** 获取单个版本元数据（带缓存）。 */
    open fun getVersionInfo(version: String): PaperVersionInfo {
        val normalized = version.trim()
        if (normalized.isEmpty()) {
            throw SetupValidationException("version 不能为空")
        }
        val key = "version:$normalized"
        cached(key)?.let { return it as PaperVersionInfo }
        val root = getJson("/projects/paper/versions/${encodePathSegment(normalized)}").jsonObjectOrThrow(
            "PaperMC API 版本元数据格式无效: $normalized",
        )
        val versionObj = root["version"]?.asObjectOrNull() ?: root
        val id = versionObj["id"].asString() ?: versionObj["version"].asString() ?: normalized
        val javaObj = versionObj["java"].asObjectOrNull() ?: root["java"].asObjectOrNull()
        val javaMinimum = javaObj?.get("version").asObjectOrNull()?.get("minimum").asInt()
            ?: javaObj?.get("minimum").asInt()
            ?: versionObj["javaMinimum"].asInt()
            ?: root["javaMinimum"].asInt()
        val supportStatus = versionObj["support"].asObjectOrNull()?.get("status").asString()
            ?: versionObj["supportStatus"].asString()
            ?: root["support"].asObjectOrNull()?.get("status").asString()
            ?: root["supportStatus"].asString()
        val buildIds = (root["builds"] as? JsonArray)?.mapNotNull { it.asInt() } ?: emptyList()
        val recommendedJvmFlags = javaObj?.get("flags").asObjectOrNull()?.get("recommended")
            ?.let { it as? JsonArray }
            ?.mapNotNull { it.asString()?.trim()?.takeIf { flag -> flag.isNotEmpty() } }
            ?: emptyList()
        val info = PaperVersionInfo(
            version = id,
            javaMinimum = javaMinimum,
            supportStatus = supportStatus,
            buildIds = buildIds,
            recommendedJvmFlags = recommendedJvmFlags,
        )
        putCache(key, info)
        return info
    }

    /** 获取指定版本的构建列表（按 build id 降序）；includePrereleases=true 时包含实验/预发布 build。 */
    @JvmOverloads
    open fun listBuilds(version: String, includePrereleases: Boolean = false): List<PaperBuildDto> {
        val normalized = version.trim()
        if (normalized.isEmpty()) {
            throw SetupValidationException("version 不能为空")
        }
        val key = "builds:$normalized:${if (includePrereleases) "all" else "stable"}"
        @Suppress("UNCHECKED_CAST")
        cached(key)?.let { return it as List<PaperBuildDto> }

        val root = getJson("/projects/paper/versions/${encodePathSegment(normalized)}/builds")
        val array: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> root["builds"] as? JsonArray
                ?: throw PaperApiException("PaperMC API 构建列表格式无效: $normalized")
            else -> throw PaperApiException("PaperMC API 构建列表格式无效: $normalized")
        }

        val builds = ArrayList<PaperBuildDto>()
        for (element in array) {
            val obj = element.asObjectOrNull() ?: continue
            val id = obj["id"].asInt() ?: obj["build"].asInt() ?: continue
            val channel = obj["channel"].asString()?.trim()?.ifEmpty { null } ?: "STABLE"
            if (!includePrereleases && isPrereleaseChannel(channel)) continue
            val downloads = obj["downloads"].asObjectOrNull()
            val download = downloads?.get("server:default")?.asObjectOrNull()
                ?: downloads?.entries?.firstOrNull { (k, v) ->
                    (k.startsWith("server", ignoreCase = true) || k.contains("server", ignoreCase = true)) && v is JsonObject
                }?.value?.asObjectOrNull()
                ?: continue
            val name = download["name"].asString()?.trim().orEmpty()
            val sha256 = download["checksums"].asObjectOrNull()?.get("sha256")
                .let { it.asString() ?: it?.asObjectOrNull()?.get("sha256").asString() }
                ?.trim()
                ?.lowercase()
                .orEmpty()
            val size = download["size"].asLong() ?: 0L
            val rawUrl = download["url"].asString()?.trim().orEmpty()
            if (name.isEmpty() || sha256.isEmpty() || rawUrl.isEmpty()) continue
            val resolvedUrl = resolveDownloadUrl(rawUrl)
            val safeSize = if (size > 0) size else 0L
            builds.add(
                PaperBuildDto(
                    id = id,
                    channel = channel,
                    time = obj["time"].asString(),
                    name = name,
                    size = safeSize,
                    sizeBytes = safeSize,
                    sha256 = sha256,
                    url = resolvedUrl,
                ),
            )
        }
        if (builds.isEmpty()) {
            throw PaperApiException("版本 $normalized 没有可用的 Paper 服务端构建")
        }
        val sorted = builds.sortedWith(compareByDescending<PaperBuildDto> { it.id })
        putCache(key, sorted)
        return sorted
    }

    private fun parseProjectVersions(): List<Pair<String, String?>> {
        val key = "project:paper"
        @Suppress("UNCHECKED_CAST")
        cached(key)?.let { return it as List<Pair<String, String?>> }

        val root = getJson("/projects/paper").jsonObjectOrThrow("PaperMC API 项目元数据格式无效")
        val versionsField = root["versions"]
        val entries = ArrayList<Pair<String, String?>>()
        when (versionsField) {
            is JsonObject -> {
                for ((group, value) in versionsField) {
                    val array = value as? JsonArray ?: continue
                    for (item in array) {
                        val version = item.asString()?.trim().orEmpty()
                        if (version.isNotEmpty()) {
                            entries.add(version to group)
                        }
                    }
                }
            }
            is JsonArray -> {
                for (item in versionsField) {
                    val version = item.asString()?.trim().orEmpty()
                    if (version.isNotEmpty()) {
                        entries.add(version to null)
                    }
                }
            }
            else -> throw PaperApiException("PaperMC API 项目元数据缺少 versions 字段")
        }

        val filtered = entries
            .filter { (version, _) -> isModernPaperVersion(version) }
            .distinctBy { it.first }
            .sortedWith { a, b -> compareVersionStringsDesc(a.first, b.first) }
        if (filtered.isEmpty()) {
            throw PaperApiException("PaperMC API 未返回任何 1.17+ 可用版本")
        }
        putCache(key, filtered)
        return filtered
    }

    private fun fetchVersionInfos(versions: List<String>): Map<String, PaperVersionInfo> {
        if (versions.isEmpty()) return emptyMap()
        val result = ConcurrentHashMap<String, PaperVersionInfo>()
        val pool = Executors.newFixedThreadPool(minOf(8, versions.size)) { runnable ->
            Thread(runnable, "selfhost-paper-api").apply { isDaemon = true }
        }
        try {
            val futures = versions.map { version ->
                pool.submit {
                    runCatching { getVersionInfo(version) }.getOrNull()?.let { info ->
                        result[version] = info
                    }
                }
            }
            futures.forEach { runCatching { it.get(30, TimeUnit.SECONDS) } }
        } finally {
            pool.shutdownNow()
        }
        return result
    }

    private fun getJson(path: String): JsonElement {
        val uri = URI.create(baseUrl + path)
        val request = HttpRequest.newBuilder(uri)
            .timeout(REQUEST_TIMEOUT)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .GET()
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw PaperApiException("请求 PaperMC API 被中断: $uri", e)
        } catch (e: Exception) {
            throw PaperApiException("无法连接 PaperMC API ($uri): ${e.message ?: e.javaClass.simpleName}", e)
        }
        if (response.statusCode() !in 200..299) {
            val body = response.body().orEmpty().take(300).replace('\n', ' ')
            throw PaperApiException(
                "PaperMC API 请求失败 (HTTP ${response.statusCode()}) $uri" + if (body.isNotBlank()) ": $body" else "",
            )
        }
        return try {
            Json.parseToJsonElement(response.body())
        } catch (e: Exception) {
            throw PaperApiException("无法解析 PaperMC API 响应 ($uri): ${e.message}", e)
        }
    }

    private fun resolveDownloadUrl(rawUrl: String): String {
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) return rawUrl
        return runCatching { URI.create(baseUrl).resolve(rawUrl).toString() }.getOrDefault(rawUrl)
    }

    private fun cached(key: String): Any? {
        val entry = cache[key] ?: return null
        if (clock() >= entry.expiresAt) {
            cache.remove(key, entry)
            return null
        }
        return entry.value
    }

    private fun putCache(key: String, value: Any) {
        val ttl = cacheTtlSeconds.coerceAtLeast(0) * 1000L
        if (ttl <= 0) return
        cache[key] = CacheEntry(value, clock() + ttl)
    }

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

    private fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

    private fun JsonElement?.asString(): String? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.content
    }

    private fun JsonElement?.asInt(): Int? = this.asString()?.trim()?.toIntOrNull()

    private fun JsonElement?.asLong(): Long? = this.asString()?.trim()?.toLongOrNull()

    private fun JsonObject.jsonObjectOrThrow(message: String): JsonObject = this

    private fun JsonElement.jsonObjectOrThrow(message: String): JsonObject =
        this as? JsonObject ?: throw PaperApiException(message)

    companion object {
        const val DEFAULT_API_BASE_URL = "https://fill.papermc.io/v3"
        const val DEFAULT_PREFERRED_VERSION = ""
        const val USER_AGENT = "AluerServerGuard/6.0.0 (selfhost)"

        /** 文件/网页下载使用 Firefox 浏览器 UA，API 请求仍保留 Aluer 产品 UA。 */
        const val DOWNLOAD_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64; rv:135.0) Gecko/20100101 Firefox/135.0"
        private const val RUNTIME_CACHE_TTL_MS = 60_000L
        private val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(15)
        private val PRERELEASE_VERSION_REGEX =
            Regex("(?i)(^|[-_.])(pre|preview|rc|snapshot|beta|alpha)\\d*($|[-_.])")
        private val PRERELEASE_CHANNELS = setOf(
            "EXPERIMENTAL",
            "ALPHA",
            "BETA",
            "SNAPSHOT",
            "PRE_RELEASE",
            "PRERELEASE",
            "RC",
            "CANARY",
        )

        fun defaultHttpClient(): HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()

        fun isPrereleaseVersion(version: String): Boolean = PRERELEASE_VERSION_REGEX.containsMatchIn(version)

        /** 仅支持 Paper 1.17 及以上版本（含 26.x 等新版本号体系）。 */
        fun isModernPaperVersion(version: String): Boolean {
            val parts = versionParts(version)
            val major = parts.getOrNull(0) ?: return false
            if (major > 1) return true
            if (major < 1) return false
            return (parts.getOrNull(1) ?: 0) >= 17
        }

        fun isPrereleaseChannel(channel: String): Boolean = channel.trim().uppercase() in PRERELEASE_CHANNELS

        fun compareVersionStringsDesc(a: String, b: String): Int {
            val partsA = versionParts(a)
            val partsB = versionParts(b)
            val max = maxOf(partsA.size, partsB.size)
            for (i in 0 until max) {
                val left = partsB.getOrElse(i) { 0 }
                val right = partsA.getOrElse(i) { 0 }
                if (left != right) return left.compareTo(right)
            }
            return b.compareTo(a)
        }

        private fun versionParts(version: String): List<Int> =
            Regex("\\d+").findAll(version.substringBefore('-')).mapNotNull { it.value.toIntOrNull() }.toList()
    }
}
