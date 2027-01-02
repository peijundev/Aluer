package com.aluer.selfhost.platform

import com.aluer.protocol.server.ServerPlatform
import com.aluer.protocol.server.ServerPlatformLoaderDto
import com.aluer.protocol.server.ServerPlatformLoadersResponse
import com.aluer.protocol.server.ServerPlatformVersionDto
import com.aluer.protocol.server.ServerPlatformVersionsResponse
import com.aluer.selfhost.SetupValidationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** 统一解析后的平台产物描述（下载/安装阶段使用）。 */
data class ResolvedPlatformArtifact(
    val platform: ServerPlatform,
    val gameVersion: String,
    val loaderVersion: String,
    val buildId: Int?,
    val url: String,
    val fileName: String,
    val sha256: String = "",
    val md5: String = "",
    val sizeBytes: Long? = null,
    val javaMinimum: Int = 17,
    val recommendedJvmFlags: List<String> = emptyList(),
    /** JAR：直接作为启动 JAR；INSTALLER：需运行 java -jar installer --installServer。 */
    val artifactType: String = "JAR",
)

/**
 * 多平台版本/构建/加载器目录服务。
 *
 * <p>聚合 PaperMC Fill v3（Paper/Folia/Velocity）、Purpur API、LeavesMC v2 API、Leaf GitHub Releases、
 * Fabric Meta、Forge Maven/Promotions 与 NeoForge Maven 元数据；每个上游响应按 TTL 缓存。
 * HTTP 客户端可注入以便本地夹具测试。</p>
 */
open class PlatformCatalogService(
    private val fillBaseUrl: String = "https://fill.papermc.io/v3",
    private val purpurBaseUrl: String = "https://api.purpurmc.org/v2/purpur",
    private val fabricMetaBaseUrl: String = "https://meta.fabricmc.net/v2",
    private val forgePromotionsUrl: String = "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json",
    private val forgeMavenBaseUrl: String = "https://maven.minecraftforge.net/net/minecraftforge/forge",
    private val neoForgeMavenBaseUrl: String = "https://maven.neoforged.net/releases/net/neoforged/neoforge",
    private val leavesBaseUrl: String = defaultSetting("ALUER_LEAVES_API", "aluer.leaves.api", "https://api.leavesmc.org/v2"),
    private val leafReleasesUrl: String = defaultSetting(
        "ALUER_LEAF_RELEASES_URL",
        "aluer.leaf.releases.url",
        "https://api.github.com/repos/Winds-Studio/Leaf/releases",
    ),
    private val githubToken: String? = defaultSetting("GITHUB_TOKEN", "aluer.github.token", "").ifBlank { null },
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlSeconds: Long = 300L,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<String, Pair<Long, Any>>()
    private val leafReleaseCache = ConcurrentHashMap<String, Pair<Long, Any>>()

    // ─── 版本目录 ─────────────────────────────────────

    open fun listVersions(platform: ServerPlatform, includePrereleases: Boolean = false): ServerPlatformVersionsResponse {
        val versions = when (platform) {
            ServerPlatform.PAPER, ServerPlatform.FOLIA, ServerPlatform.VELOCITY ->
                fillVersions(platform, includePrereleases)
            ServerPlatform.PURPUR -> purpurVersions(includePrereleases)
            ServerPlatform.LEAVES -> leavesVersions(includePrereleases)
            ServerPlatform.LEAF -> leafVersions(includePrereleases)
            ServerPlatform.FABRIC -> fabricVersions(includePrereleases)
            ServerPlatform.FORGE -> forgeVersions(includePrereleases)
            ServerPlatform.NEOFORGE -> neoForgeVersions(includePrereleases)
        }
        val recommended = versions.firstOrNull { it.recommended && !it.prerelease }?.version
            ?: versions.firstOrNull { !it.prerelease }?.version
            ?: versions.firstOrNull()?.version
        return ServerPlatformVersionsResponse(
            platform = platform.id,
            versions = versions,
            recommendedVersion = recommended,
            includePrereleases = includePrereleases,
        )
    }

    open fun listLoaders(
        platform: ServerPlatform,
        gameVersion: String,
        includePrereleases: Boolean = false,
    ): ServerPlatformLoadersResponse {
        if (!PlatformVersionRules.isValidGameVersion(platform, gameVersion)) {
            throw SetupValidationException("平台 ${platform.id} 不支持版本: $gameVersion")
        }
        return when (platform) {
            ServerPlatform.PAPER, ServerPlatform.FOLIA, ServerPlatform.VELOCITY -> fillLoaders(platform, gameVersion, includePrereleases)
            ServerPlatform.PURPUR -> purpurLoaders(gameVersion)
            ServerPlatform.LEAVES -> leavesLoaders(gameVersion, includePrereleases)
            ServerPlatform.LEAF -> leafLoaders(gameVersion, includePrereleases)
            ServerPlatform.FABRIC -> fabricLoaders(gameVersion, includePrereleases)
            ServerPlatform.FORGE -> forgeLoaders(gameVersion, includePrereleases)
            ServerPlatform.NEOFORGE -> neoForgeLoaders(gameVersion, includePrereleases)
        }
    }

    open fun resolveArtifact(
        platform: ServerPlatform,
        gameVersion: String,
        loaderVersion: String? = null,
        buildId: Int? = null,
    ): ResolvedPlatformArtifact {
        val loaders = listLoaders(platform, gameVersion, includePrereleases = false)
        val available = loaders.loaders.ifEmpty { listLoaders(platform, gameVersion, true).loaders }
        if (available.isEmpty()) throw SetupValidationException("平台 ${platform.displayName} 版本 $gameVersion 没有可用构建/加载器")
        val selected = when {
            loaderVersion != null && loaderVersion.isNotBlank() ->
                available.firstOrNull { it.id == loaderVersion || it.version == loaderVersion }
                    ?: throw SetupValidationException("平台 ${platform.displayName} $gameVersion 不存在 loader/build: $loaderVersion")
            buildId != null -> available.firstOrNull { it.id == buildId.toString() || it.version == buildId.toString() }
                ?: throw SetupValidationException("平台 ${platform.displayName} $gameVersion 不存在构建: $buildId")
            else -> available.firstOrNull { it.recommended } ?: available.first()
        }
        val javaMin = loaders.javaMinimum ?: PlatformVersionRules.javaMinimumFor(platform, gameVersion)
        val type = when (platform) {
            ServerPlatform.FORGE, ServerPlatform.NEOFORGE -> "INSTALLER"
            else -> "JAR"
        }
        return ResolvedPlatformArtifact(
            platform = platform,
            gameVersion = gameVersion,
            loaderVersion = selected.id.ifBlank { selected.version },
            buildId = buildId ?: selected.id.toIntOrNull(),
            url = selected.url,
            fileName = selected.name.ifBlank { "${platform.id.lowercase()}-$gameVersion-${selected.id}.jar" },
            sha256 = selected.sha256,
            sizeBytes = selected.sizeBytes.takeIf { it > 0 },
            javaMinimum = javaMin,
            recommendedJvmFlags = loaders.recommendedJvmFlags,
            artifactType = type,
        )
    }

    // ─── PaperMC Fill v3（Paper/Folia/Velocity） ─────

    private fun fillProject(platform: ServerPlatform): String = when (platform) {
        ServerPlatform.PAPER -> "paper"
        ServerPlatform.FOLIA -> "folia"
        ServerPlatform.VELOCITY -> "velocity"
        else -> platform.id.lowercase()
    }

    private fun fillVersions(platform: ServerPlatform, includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val project = fillProject(platform)
        val root = getJson("$fillBaseUrl/projects/$project").asObject()
        val versionsObj = root["versions"] as? JsonObject ?: JsonObject(emptyMap())
        val entries = LinkedHashMap<String, JsonElement>()
        for ((group, list) in versionsObj) {
            val values = (list as? JsonArray)?.mapNotNull { it.asString() }.orEmpty()
            if (values.isNotEmpty()) values.forEach { entries[it] = JsonPrimitive(group) } else entries[group] = JsonPrimitive(group)
        }
        val candidates = entries.keys
            .filter { includePrereleases || !isPrerelease(it) }
            .filter { platform == ServerPlatform.VELOCITY || ServerPlatform.isModernGameVersion(it) }
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val stable = candidates.filter { !isPrerelease(it) }
        val recommended = stable.firstOrNull() ?: candidates.firstOrNull()
        return candidates.map { version ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = isPrerelease(version),
                javaMinimum = PlatformVersionRules.javaMinimumFor(platform, version),
                latestLoaderVersion = null,
            )
        }
    }

    private fun fillLoaders(platform: ServerPlatform, gameVersion: String, includePrereleases: Boolean): ServerPlatformLoadersResponse {
        val project = fillProject(platform)
        val encoded = encode(gameVersion)
        val versionRoot = getJson("$fillBaseUrl/projects/$project/versions/$encoded").asObject()
        val versionObj = versionRoot["version"] as? JsonObject ?: versionRoot
        val javaObj = versionObj["java"] as? JsonObject
        val javaMin = (javaObj?.get("version") as? JsonObject)?.get("minimum").asInt()
            ?: javaObj?.get("minimum").asInt()
            ?: PlatformVersionRules.javaMinimumFor(platform, gameVersion)
        val flags = (javaObj?.get("flags") as? JsonObject)?.get("recommended")
            ?.let { it as? JsonArray }?.mapNotNull { it.asString()?.takeIf(String::isNotBlank) }.orEmpty()
        val support = (versionObj["support"] as? JsonObject)?.get("status").asString()
        val buildsRoot = getJson("$fillBaseUrl/projects/$project/versions/$encoded/builds")
        val buildArray = buildsRoot as? JsonArray ?: JsonArray(emptyList())
        val builds = buildArray.mapNotNull { element -> element as? JsonObject }.mapNotNull { parseFillBuild(it) }
            .filter { includePrereleases || !isPrereleaseChannel(it.channel) }
            .sortedByDescending { it.id.toIntOrNull() ?: 0 }
        val recommended = builds.firstOrNull { !isPrereleaseChannel(it.channel) } ?: builds.firstOrNull()
        val loaders = builds.map { build ->
            ServerPlatformLoaderDto(
                id = build.id,
                version = build.id,
                channel = build.channel,
                time = build.time,
                name = build.name,
                sizeBytes = build.size,
                sha256 = build.sha256,
                url = build.url,
                recommended = build.id == recommended?.id,
            )
        }
        return ServerPlatformLoadersResponse(
            platform = platform.id,
            gameVersion = gameVersion,
            javaMinimum = javaMin,
            supportStatus = support,
            recommendedLoaderVersion = recommended?.id,
            recommendedJvmFlags = flags,
            includePrereleases = includePrereleases,
            loaders = loaders,
        )
    }

    private data class FillBuild(
        val id: String, val channel: String, val time: String?, val name: String,
        val size: Long, val sha256: String, val url: String,
    )

    private fun parseFillBuild(obj: JsonObject): FillBuild? {
        val id = obj["id"].asString() ?: return null
        val downloads = obj["downloads"] as? JsonObject ?: return null
        val server = downloads["server:default"] as? JsonObject ?: return null
        val name = server["name"].asString() ?: return null
        val checksums = server["checksums"] as? JsonObject
        val sha256 = checksums?.get("sha256").asString().orEmpty()
        val url = server["url"].asString() ?: return null
        val size = server["size"].asLong() ?: 0L
        return FillBuild(
            id = id,
            channel = obj["channel"].asString() ?: "STABLE",
            time = obj["time"].asString(),
            name = name,
            size = size,
            sha256 = sha256,
            url = url,
        )
    }

    // ─── Purpur ──────────────────────────────────────

    private fun purpurVersions(includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val root = getJson(purpurBaseUrl).asObject()
        val versions = (root["versions"] as? JsonArray).orEmpty().mapNotNull { it.asString() }
            .filter { ServerPlatform.isModernGameVersion(it) }
            .filter { includePrereleases || !isPrerelease(it) }
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val recommended = (root["metadata"] as? JsonObject)?.get("current").asString()
            ?.takeIf { it in versions } ?: versions.firstOrNull()
        return versions.map { version ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = isPrerelease(version),
                javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.PURPUR, version),
            )
        }
    }

    private fun purpurLoaders(gameVersion: String): ServerPlatformLoadersResponse {
        val root = getJson("$purpurBaseUrl/${encode(gameVersion)}").asObject()
        val buildsObj = root["builds"] as? JsonObject
        val latest = buildsObj?.get("latest").asString()
        val all = (buildsObj?.get("all") as? JsonArray).orEmpty().mapNotNull { it.asString() }
        val ids = (all + listOfNotNull(latest)).distinct().sortedByDescending { it.toIntOrNull() ?: 0 }
        val loaders = ids.map { build ->
            ServerPlatformLoaderDto(
                id = build,
                version = build,
                channel = "STABLE",
                name = "purpur-$gameVersion-$build.jar",
                url = "$purpurBaseUrl/${encode(gameVersion)}/$build/download",
                recommended = build == latest || (latest == null && build == ids.firstOrNull()),
            )
        }
        return ServerPlatformLoadersResponse(
            platform = ServerPlatform.PURPUR.id,
            gameVersion = gameVersion,
            javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.PURPUR, gameVersion),
            recommendedLoaderVersion = latest ?: ids.firstOrNull(),
            loaders = loaders,
        )
    }

    // ─── Leaves（LeavesMC v2 API） ───────────────────

    private fun leavesVersions(includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val root = getJson("$leavesBaseUrl/projects/leaves").asObject()
        val versions = (root["versions"] as? JsonArray).orEmpty()
            .mapNotNull { it.asString() }
            .filter { ServerPlatform.isModernGameVersion(it) }
            .filter { includePrereleases || !isPrerelease(it) }
            .distinct()
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val recommended = versions.firstOrNull { !isPrerelease(it) } ?: versions.firstOrNull()
        return versions.map { version ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = isPrerelease(version),
                javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.LEAVES, version),
            )
        }
    }

    private fun leavesBuilds(gameVersion: String): List<LeavesBuild> {
        val encoded = encode(gameVersion)
        val root = getJson("$leavesBaseUrl/projects/leaves/versions/$encoded/builds").asObject()
        val builds = (root["builds"] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj["build"].asString()
                ?: obj["build"].asInt()?.toString()
                ?: obj["id"].asString()
                ?: return@mapNotNull null
            val downloads = obj["downloads"] as? JsonObject ?: return@mapNotNull null
            val app = downloads["application"] as? JsonObject ?: return@mapNotNull null
            val name = app["name"].asString() ?: "leaves-$gameVersion.jar"
            val sha256 = app["sha256"].asString().orEmpty()
            LeavesBuild(
                id = id,
                channel = obj["channel"].asString() ?: "default",
                time = obj["time"].asString(),
                promoted = obj["promoted"].asBoolean() ?: false,
                name = name,
                sha256 = sha256,
                url = "$leavesBaseUrl/projects/leaves/versions/$encoded/builds/$id/downloads/application",
            )
        }
        return builds.sortedWith(compareByDescending<LeavesBuild> { it.id.toIntOrNull() ?: 0 })
    }

    private fun leavesLoaders(gameVersion: String, includePrereleases: Boolean): ServerPlatformLoadersResponse {
        val builds = leavesBuilds(gameVersion).filter { includePrereleases || !isPrereleaseChannel(it.channel) }
        val recommended = builds.firstOrNull { it.promoted && !isPrereleaseChannel(it.channel) }
            ?: builds.firstOrNull { !isPrereleaseChannel(it.channel) }
            ?: builds.firstOrNull()
        val loaders = builds.map { build ->
            ServerPlatformLoaderDto(
                id = build.id,
                version = build.id,
                channel = build.channel.uppercase(),
                time = build.time,
                name = build.name,
                sha256 = build.sha256,
                url = build.url,
                recommended = build.id == recommended?.id,
            )
        }
        return ServerPlatformLoadersResponse(
            platform = ServerPlatform.LEAVES.id,
            gameVersion = gameVersion,
            javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.LEAVES, gameVersion),
            recommendedLoaderVersion = recommended?.id,
            includePrereleases = includePrereleases,
            loaders = loaders,
        )
    }

    private data class LeavesBuild(
        val id: String,
        val channel: String,
        val time: String?,
        val promoted: Boolean,
        val name: String,
        val sha256: String,
        val url: String,
    )

    // ─── Leaf（Winds-Studio GitHub Releases） ─────────

    @Suppress("UNCHECKED_CAST")
    private fun leafReleases(): List<LeafAsset> {
        val now = clock()
        leafReleaseCache["releases"]?.let { (at, value) ->
            if (now - at in 0..(cacheTtlSeconds * 1000L)) return value as List<LeafAsset>
        }
        val assets = ArrayList<LeafAsset>()
        for (page in 1..5) {
            val separator = if (leafReleasesUrl.contains('?')) "&" else "?"
            val url = "$leafReleasesUrl${separator}per_page=100&page=$page"
            val headers = buildMap {
                put("Accept", "application/vnd.github+json")
                githubToken?.let { token -> put("Authorization", "Bearer $token") }
            }
            val body = httpGetText(url, headers)
            val array = try {
                json.parseToJsonElement(body) as? JsonArray ?: JsonArray(emptyList())
            } catch (e: Exception) {
                throw SetupValidationException("Leaf Releases 返回非 JSON 数据: ${e.message}")
            }
            for (element in array) {
                val release = element as? JsonObject ?: continue
                val tag = release["tag_name"].asString()?.trim().orEmpty()
                val mc = tag.removePrefix("ver-").takeIf { tag.startsWith("ver-") && ServerPlatform.isModernGameVersion(it) }
                    ?: continue
                val time = release["published_at"].asString()
                val releaseAssets = (release["assets"] as? JsonArray).orEmpty()
                for (assetEl in releaseAssets) {
                    val asset = assetEl as? JsonObject ?: continue
                    val name = asset["name"].asString() ?: continue
                    val match = Regex("^leaf-" + Regex.escape(mc) + "-(\\d+)\\.jar$").matchEntire(name) ?: continue
                    val build = match.groupValues[1].toIntOrNull() ?: continue
                    val digest = asset["digest"].asString().orEmpty()
                    val sha256 = if (digest.startsWith("sha256:", ignoreCase = true)) digest.substringAfter(':') else ""
                    val downloadUrl = asset["browser_download_url"].asString() ?: continue
                    assets.add(
                        LeafAsset(
                            gameVersion = mc,
                            build = build,
                            name = name,
                            sha256 = sha256,
                            url = downloadUrl,
                            time = time,
                        ),
                    )
                }
            }
            if (array.size < 100) break
        }
        leafReleaseCache["releases"] = now to assets
        return assets
    }

    private fun leafVersions(includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val releases = leafReleases().filter { includePrereleases || !isPrerelease(it.gameVersion) }
        val versions = releases.map { it.gameVersion }.distinct()
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val recommended = versions.firstOrNull { !isPrerelease(it) } ?: versions.firstOrNull()
        return versions.map { version ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = isPrerelease(version),
                javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.LEAF, version),
            )
        }
    }

    private fun leafLoaders(gameVersion: String, includePrereleases: Boolean): ServerPlatformLoadersResponse {
        val assets = leafReleases()
            .filter { it.gameVersion == gameVersion }
            .filter { includePrereleases || !isPrerelease(gameVersion) }
            .sortedWith(compareByDescending<LeafAsset> { it.build })
        val recommended = assets.firstOrNull()
        val loaders = assets.map { asset ->
            ServerPlatformLoaderDto(
                id = asset.build.toString(),
                version = asset.build.toString(),
                channel = "STABLE",
                time = asset.time,
                name = asset.name,
                sha256 = asset.sha256,
                url = asset.url,
                recommended = asset.build == recommended?.build,
            )
        }
        return ServerPlatformLoadersResponse(
            platform = ServerPlatform.LEAF.id,
            gameVersion = gameVersion,
            javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.LEAF, gameVersion),
            recommendedLoaderVersion = recommended?.build?.toString(),
            includePrereleases = includePrereleases,
            loaders = loaders,
        )
    }

    private data class LeafAsset(
        val gameVersion: String,
        val build: Int,
        val name: String,
        val sha256: String,
        val url: String,
        val time: String?,
    )

    // ─── Fabric Meta ─────────────────────────────────

    private fun fabricVersions(includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val arr = getJson("$fabricMetaBaseUrl/versions/game") as? JsonArray ?: JsonArray(emptyList())
        val entries = arr.mapNotNull { it as? JsonObject }.mapNotNull { obj ->
            val version = obj["version"].asString() ?: return@mapNotNull null
            val stable = obj["stable"].asBoolean() ?: true
            if (!ServerPlatform.isModernGameVersion(version)) return@mapNotNull null
            if (!includePrereleases && !stable) return@mapNotNull null
            Triple(version, stable, isPrerelease(version))
        }.sortedWith { a, b -> compareVersionsDesc(a.first, b.first) }
        val recommended = entries.firstOrNull { it.second && !it.third }?.first ?: entries.firstOrNull()?.first
        return entries.map { (version, stable, pre) ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = pre || !stable,
                javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.FABRIC, version),
            )
        }
    }

    private fun fabricLoaders(gameVersion: String, includePrereleases: Boolean): ServerPlatformLoadersResponse {
        val arr = getJson("$fabricMetaBaseUrl/versions/loader/${encode(gameVersion)}") as? JsonArray ?: JsonArray(emptyList())
        val installerVersion = latestFabricInstallerVersion()
        val loaders = arr.mapNotNull { it as? JsonObject }.mapNotNull { obj ->
            val loader = obj["loader"] as? JsonObject ?: return@mapNotNull null
            val version = loader["version"].asString() ?: return@mapNotNull null
            val stable = loader["stable"].asBoolean() ?: true
            if (!includePrereleases && !stable) return@mapNotNull null
            ServerPlatformLoaderDto(
                id = version,
                version = version,
                channel = if (stable) "STABLE" else "BETA",
                name = "fabric-server-mc.$gameVersion-loader.$version-launcher.$installerVersion.jar",
                url = "$fabricMetaBaseUrl/versions/loader/${encode(gameVersion)}/${encode(version)}/${encode(installerVersion)}/server/jar",
                recommended = false,
            )
        }.sortedWith(compareByDescending<ServerPlatformLoaderDto> { loaderSortKey(it.version) })
        val recommended = loaders.firstOrNull { it.channel == "STABLE" }?.id ?: loaders.firstOrNull()?.id
        return ServerPlatformLoadersResponse(
            platform = ServerPlatform.FABRIC.id,
            gameVersion = gameVersion,
            javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.FABRIC, gameVersion),
            recommendedLoaderVersion = recommended,
            recommendedJvmFlags = emptyList(),
            includePrereleases = includePrereleases,
            loaders = loaders.map { it.copy(recommended = it.id == recommended) },
        )
    }

    private fun latestFabricInstallerVersion(): String {
        val arr = runCatching { getJson("$fabricMetaBaseUrl/versions/installer") }.getOrNull() as? JsonArray ?: return "1.0.3"
        val stable = arr.mapNotNull { it as? JsonObject }.firstOrNull { (it["stable"].asBoolean() ?: false) }
        return stable?.get("version").asString() ?: arr.firstOrNull()?.let { (it as? JsonObject)?.get("version").asString() } ?: "1.0.3"
    }

    private fun loaderSortKey(version: String): Long {
        val parts = version.split('-').first().split('.').mapNotNull { it.toIntOrNull() }
        var key = 0L
        for (i in 0..2) key = key * 1000 + (parts.getOrNull(i) ?: 0).coerceIn(0, 999)
        return key
    }

    // ─── Forge ───────────────────────────────────────

    private fun forgeMavenVersions(): List<String> {
        val xml = httpGetText("$forgeMavenBaseUrl/maven-metadata.xml")
        return Regex("<version>([^<]+)</version>").findAll(xml).map { it.groupValues[1].trim() }.toList()
    }

    private fun forgeVersions(includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val maven = forgeMavenVersions()
        val gameVersions = maven.mapNotNull { it.substringBefore('-').takeIf { v -> ServerPlatform.isModernGameVersion(v) } }.distinct()
            .filter { includePrereleases || !isPrerelease(it) }
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val recommended = gameVersions.firstOrNull { it == latestForgeGameVersion() } ?: gameVersions.firstOrNull()
        return gameVersions.map { version ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = isPrerelease(version),
                javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.FORGE, version),
            )
        }
    }

    private fun latestForgeGameVersion(): String? {
        val maven = runCatching { forgeMavenVersions() }.getOrDefault(emptyList())
        return maven.mapNotNull { it.substringBefore('-').takeIf { v -> ServerPlatform.isModernGameVersion(v) } }
            .maxWithOrNull(::compareVersionsDesc)
    }

    private fun forgeLoaders(gameVersion: String, includePrereleases: Boolean): ServerPlatformLoadersResponse {
        val maven = forgeMavenVersions()
        val versions = maven.filter { it.startsWith("$gameVersion-") }
            .mapNotNull { it.removePrefix("$gameVersion-").takeIf(String::isNotBlank) }
            .filter { includePrereleases || !isPrerelease(it) }
            .distinct()
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val promos = runCatching { getJson(forgePromotionsUrl).asObject()["promos"] as? JsonObject }.getOrNull()
        val recommended = promos?.get("$gameVersion-recommended").asString()
            ?: promos?.get("$gameVersion-latest").asString()
            ?: versions.firstOrNull()
        val fullVersion = { loader: String -> "$gameVersion-$loader" }
        val loaders = versions.map { loader ->
            val full = fullVersion(loader)
            ServerPlatformLoaderDto(
                id = loader,
                version = loader,
                channel = "STABLE",
                name = "forge-$full-installer.jar",
                url = "$forgeMavenBaseUrl/$full/forge-$full-installer.jar",
                recommended = loader == recommended,
            )
        }
        return ServerPlatformLoadersResponse(
            platform = ServerPlatform.FORGE.id,
            gameVersion = gameVersion,
            javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.FORGE, gameVersion),
            recommendedLoaderVersion = recommended ?: loaders.firstOrNull()?.id,
            includePrereleases = includePrereleases,
            loaders = loaders,
        )
    }

    // ─── NeoForge ────────────────────────────────────

    private fun neoForgeMavenVersions(): List<String> {
        val xml = httpGetText("$neoForgeMavenBaseUrl/maven-metadata.xml")
        return Regex("<version>([^<]+)</version>").findAll(xml).map { it.groupValues[1].trim() }.toList()
    }

    private fun neoForgePrefix(gameVersion: String): String {
        val parts = gameVersion.trim().removePrefix("1.").split('.')
        val minor = parts.getOrNull(0) ?: "0"
        val patch = parts.getOrNull(1) ?: "0"
        return "$minor.$patch."
    }

    private fun neoForgeVersions(includePrereleases: Boolean): List<ServerPlatformVersionDto> {
        val maven = runCatching { neoForgeMavenVersions() }.getOrDefault(emptyList())
        val gameVersions = maven.mapNotNull { version ->
            val parts = version.substringBefore('-').split('.')
            if (parts.size >= 3 && parts.all { it.toIntOrNull() != null }) {
                "1.${parts[0]}.${parts[1]}"
            } else if (parts.size >= 2 && parts[0].startsWith("26")) {
                parts[0]
            } else null
        }.filter { ServerPlatform.isModernGameVersion(it) }
            .filter { includePrereleases || !isPrerelease(it) }
            .distinct()
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val recommended = gameVersions.firstOrNull()
        return gameVersions.map { version ->
            ServerPlatformVersionDto(
                version = version,
                displayName = version,
                recommended = version == recommended,
                prerelease = isPrerelease(version),
                javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.NEOFORGE, version),
            )
        }
    }

    private fun neoForgeLoaders(gameVersion: String, includePrereleases: Boolean): ServerPlatformLoadersResponse {
        val prefix = neoForgePrefix(gameVersion)
        val versions = runCatching { neoForgeMavenVersions() }.getOrDefault(emptyList())
            .filter { it.startsWith(prefix) }
            .filter { includePrereleases || !isPrerelease(it) }
            .sortedWith { a, b -> compareVersionsDesc(a, b) }
        val recommended = versions.firstOrNull()
        val loaders = versions.take(200).map { version ->
            ServerPlatformLoaderDto(
                id = version,
                version = version,
                channel = "STABLE",
                name = "neoforge-$version-installer.jar",
                url = "$neoForgeMavenBaseUrl/$version/neoforge-$version-installer.jar",
                recommended = version == recommended,
            )
        }
        return ServerPlatformLoadersResponse(
            platform = ServerPlatform.NEOFORGE.id,
            gameVersion = gameVersion,
            javaMinimum = PlatformVersionRules.javaMinimumFor(ServerPlatform.NEOFORGE, gameVersion),
            recommendedLoaderVersion = recommended ?: loaders.firstOrNull()?.id,
            includePrereleases = includePrereleases,
            loaders = loaders,
        )
    }

    // ─── 通用 HTTP / 缓存 / 解析辅助 ─────────────────

    private fun getJson(url: String): JsonElement {
        val cached = cache[url]
        val now = clock()
        if (cached != null && now - cached.first in 0..(cacheTtlSeconds * 1000L)) {
            return cached.second as JsonElement
        }
        val body = httpGetText(url)
        val element = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            throw SetupValidationException("上游返回非 JSON 数据（$url）: ${e.message}")
        }
        cache[url] = now to element
        return element
    }

    private fun httpGetText(url: String, headers: Map<String, String> = emptyMap()): String {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", "Aluer-ServerUtility/7.1.0")
            .header("Accept", "application/json, application/xml, text/xml, */*")
        headers.forEach { (key, value) -> builder.header(key, value) }
        val request = builder.GET().build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: Exception) {
            throw SetupValidationException("访问上游目录失败（$url）: ${e.message ?: e.javaClass.simpleName}")
        }
        if (response.statusCode() !in 200..299) {
            val rateHint = if (response.statusCode() == 403 || response.statusCode() == 429) {
                "；如为 GitHub API 限流，可设置环境变量 GITHUB_TOKEN"
            } else ""
            throw SetupValidationException("上游目录返回 HTTP ${response.statusCode()}（$url）$rateHint")
        }
        return response.body().orEmpty()
    }

    private fun JsonElement?.asObject(): JsonObject =
        this as? JsonObject ?: throw SetupValidationException("上游数据格式无效：期望对象")

    private fun JsonElement?.asString(): String? = when (this) {
        is JsonPrimitive -> contentOrNull
        else -> null
    }

    private fun JsonElement?.asInt(): Int? = when (this) {
        is JsonPrimitive -> intOrNull ?: contentOrNull?.toIntOrNull()
        else -> null
    }

    private fun JsonElement?.asLong(): Long? = when (this) {
        is JsonPrimitive -> contentOrNull?.toLongOrNull()
        else -> null
    }

    private fun JsonElement?.asBoolean(): Boolean? = when (this) {
        is JsonPrimitive -> booleanOrNull ?: contentOrNull?.toBooleanStrictOrNull()
        else -> null
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, Charsets.UTF_8)

    private fun isPrerelease(version: String): Boolean =
        Regex("(?i)(alpha|beta|rc|pre|snapshot|dev|experimental)").containsMatchIn(version)

    private fun isPrereleaseChannel(channel: String): Boolean =
        channel.trim().uppercase() in setOf("ALPHA", "BETA", "EXPERIMENTAL", "PAPER_RC")

    private fun compareVersionsDesc(a: String, b: String): Int {
        val pa = a.split('-').first().split('.').mapNotNull { it.toIntOrNull() }
        val pb = b.split('-').first().split('.').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val cmp = (pb.getOrNull(i) ?: 0).compareTo(pa.getOrNull(i) ?: 0)
            if (cmp != 0) return cmp
        }
        return b.compareTo(a)
    }

    companion object {
        private fun defaultSetting(envKey: String, propertyKey: String, default: String): String =
            System.getProperty(propertyKey)?.trim()?.takeIf { it.isNotEmpty() }
                ?: System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }
                ?: default
    }
}
