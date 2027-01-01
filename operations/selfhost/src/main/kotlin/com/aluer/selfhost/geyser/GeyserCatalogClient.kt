package com.aluer.selfhost.geyser

import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.DownloadException
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.SetupException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** 解析后的 Geyser / Floodgate / Fabric API 产物。 */
data class ResolvedGeyserArtifact(
    val project: String,
    val version: String,
    val buildId: Int? = null,
    val fileName: String,
    val url: String,
    val sha256: String = "",
    val sha512: String = "",
    val sizeBytes: Long? = null,
    val source: String,
    val warning: String? = null,
) {
    val versionLabel: String
        get() = if (buildId != null && !version.contains("-b$buildId")) "$version (build $buildId)" else version
}

/**
 * Geyser/Floodgate 上游目录客户端。
 *
 * <p>Geyser 优先通过 Modrinth 按平台 loader 与实例游戏版本解析；Metadata 不可用或没有版本时回退
 * GeyserMC 官方 API（最新构建，可能不匹配旧游戏版本并给出警告）。Floodgate 在 Fabric/NeoForge
 * 使用 Modrinth（官方下载 API 只提供 spigot/velocity/bungee），在 Spigot/Velocity 使用官方 API。
 * 下载地址、SHA-256/SHA-512 与大小均来自上游元数据。</p>
 */
open class GeyserCatalogClient(
    private val modrinthBaseUrl: String = "https://api.modrinth.com/v2",
    private val geyserApiBaseUrl: String = "https://download.geysermc.org/v2",
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlSeconds: Long = 300L,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<String, Pair<Long, ResolvedGeyserArtifact>>()

    open fun clearCache() = cache.clear()

    open fun resolveGeyser(platform: ServerPlatform, gameVersion: String): ResolvedGeyserArtifact {
        val spec = GeyserPlatformSupport.require(platform)
        val version = gameVersion.trim()
        if (version.isEmpty()) throw SetupException("缺少游戏版本，无法解析 Geyser 兼容构建", 400)
        val cacheKey = "geyser:${platform.id}:${spec.geyserLoader}:$version"
        return cached(cacheKey) {
            val modrinth = runCatching { modrinthVersion("geyser", spec.geyserLoader, version) }.getOrNull()
            if (modrinth != null) {
                modrinth.copy(project = "geyser")
            } else {
                runCatching { officialLatest("geyser", spec.geyserDownloadKey, "geyser") }.getOrElse { officialError ->
                    throw SetupException(
                        "无法解析 Geyser 构建（平台 ${platform.displayName}，Minecraft $version）：" +
                            "${officialError.message ?: officialError.javaClass.simpleName}",
                        502,
                        officialError,
                    )
                }.let { fallback ->
                    fallback.copy(
                        fileName = spec.geyserFileName,
                        warning = "Modrinth 未找到适配 $version 的 Geyser 版本，已回退官方最新构建 ${fallback.versionLabel}，可能与当前游戏版本不兼容",
                    )
                }
            }
        }
    }

    open fun resolveFloodgate(platform: ServerPlatform, gameVersion: String): ResolvedGeyserArtifact {
        val spec = GeyserPlatformSupport.require(platform)
        val version = gameVersion.trim()
        if (version.isEmpty()) throw SetupException("缺少游戏版本，无法解析 Floodgate 兼容构建", 400)
        val loader = spec.floodgateModrinthLoader
        val officialKey = spec.floodgateDownloadKey
        val cacheKey = "floodgate:${platform.id}:${loader ?: officialKey}:$version"
        return cached(cacheKey) {
            if (loader != null) {
                val resolved = modrinthVersion("floodgate", loader, version)
                    ?: throw SetupException(
                        "Floodgate 暂无适配 ${platform.displayName} Minecraft $version 的版本",
                        502,
                    )
                resolved.copy(project = "floodgate", fileName = spec.floodgateFileName)
            } else {
                if (officialKey.isNullOrBlank()) throw SetupException("当前平台不支持 Floodgate", 400)
                val latest = officialLatest("floodgate", officialKey, "floodgate")
                latest.copy(
                    fileName = spec.floodgateFileName,
                    warning = "Floodgate 官方下载接口未按游戏版本筛选，已使用最新构建 ${latest.versionLabel}；若服务器无法加载请核对版本",
                )
            }
        }
    }

    open fun resolveFabricApi(gameVersion: String): ResolvedGeyserArtifact {
        val version = gameVersion.trim()
        if (version.isEmpty()) throw SetupException("缺少游戏版本，无法解析 Fabric API", 400)
        return cached("fabric-api:fabric:$version") {
            modrinthVersion("fabric-api", "fabric", version)
                ?: throw SetupException("Fabric API 暂无适配 Minecraft $version 的版本", 502)
        }
    }

    private fun cached(key: String, block: () -> ResolvedGeyserArtifact): ResolvedGeyserArtifact {
        val ttlMs = cacheTtlSeconds * 1000L
        if (ttlMs > 0) {
            val now = clock()
            cache[key]?.let { (at, value) ->
                if (now - at in 0 until ttlMs) return value
            }
        }
        val value = block()
        if (ttlMs > 0) cache[key] = clock() to value
        return value
    }

    private fun modrinthVersion(project: String, loader: String, gameVersion: String): ResolvedGeyserArtifact? {
        val loaders = encodeList(loader)
        val versions = encodeList(gameVersion)
        val root = getJson("$modrinthBaseUrl/project/${encode(project)}/version?loaders=$loaders&game_versions=$versions")
        val array = root as? JsonArray ?: JsonArray(emptyList())
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val status = obj.string("status")
            if (status.isNotBlank() && !status.equals("listed", ignoreCase = true)) continue
            val files = obj["files"] as? JsonArray ?: continue
            val file = files.mapNotNull { it as? JsonObject }
                .firstOrNull { it["primary"]?.let { p -> (p as? JsonPrimitive)?.booleanOrNull } == true }
                ?: files.mapNotNull { it as? JsonObject }.firstOrNull()
                ?: continue
            val url = file.string("url")
            if (url.isBlank()) continue
            val hashes = file["hashes"] as? JsonObject
            val versionNumber = obj.string("version_number")
            val version = obj.string("name").ifBlank { versionNumber }
            val buildId = Regex("-b(\\d+)$").find(versionNumber)?.groupValues?.getOrNull(1)?.toIntOrNull()
            return ResolvedGeyserArtifact(
                project = project,
                version = versionNumber.ifBlank { version },
                buildId = buildId,
                fileName = file.string("filename").ifBlank { "${project}.jar" },
                url = url,
                sha256 = hashes?.string("sha256").orEmpty(),
                sha512 = hashes?.string("sha512").orEmpty(),
                sizeBytes = (file["size"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 },
                source = "Modrinth",
            )
        }
        return null
    }

    private fun officialLatest(project: String, downloadKey: String, apiProject: String): ResolvedGeyserArtifact {
        val root = getJson("$geyserApiBaseUrl/projects/${encode(apiProject)}/versions/latest/builds/latest") as? JsonObject
            ?: throw DownloadException("GeyserMC 官方 API 返回了非对象响应")
        val version = root.string("version").ifBlank {
            throw DownloadException("GeyserMC 官方 API 未返回 $project 版本号")
        }
        val build = (root["build"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            ?: throw DownloadException("GeyserMC 官方 API 未返回 $project 构建号")
        val downloads = root["downloads"] as? JsonObject
            ?: throw DownloadException("GeyserMC 官方 API 未返回 $project 下载列表")
        val download = downloads[downloadKey] as? JsonObject
            ?: throw SetupException(
                "GeyserMC 官方 API 没有 $project 的 $downloadKey 平台产物（可用平台：${downloads.keys.joinToString("/")}）",
                502,
            )
        val fileName = download.string("name").ifBlank { "$project-$downloadKey.jar" }
        val sha256 = download.string("sha256")
        val url = "$geyserApiBaseUrl/projects/${encode(apiProject)}/versions/${encode(version)}/builds/$build/downloads/${encode(downloadKey)}"
        return ResolvedGeyserArtifact(
            project = project,
            version = version,
            buildId = build,
            fileName = fileName,
            url = url,
            sha256 = sha256,
            source = "GeyserMC",
        )
    }

    private fun getJson(url: String): JsonElement {
        val uri = runCatching { URI.create(url) }.getOrElse { throw DownloadException("上游地址无效: $url", it) }
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(25))
            .header("User-Agent", PaperApiClient.USER_AGENT)
            .header("Accept", "application/json")
            .GET()
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw DownloadException("请求上游元数据被中断: $url", e)
        } catch (e: Exception) {
            throw DownloadException("请求上游元数据失败: ${e.message ?: e.javaClass.simpleName}", e)
        }
        if (response.statusCode() !in 200..299) {
            throw DownloadException("上游元数据请求失败 (HTTP ${response.statusCode()}): $url")
        }
        return try {
            json.parseToJsonElement(response.body())
        } catch (e: Exception) {
            throw DownloadException("解析上游元数据失败: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private fun JsonObject.string(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
        .replace("+", "%20")

    private fun encodeList(value: String): String = encode("[\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\"]")
}
