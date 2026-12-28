package com.aluer.selfhost

import com.aluer.protocol.setup.EulaDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant

@Serializable
data class EulaDocument(
    val sourceUrl: String,
    val fetchedAt: Long,
    val text: String,
)

/**
 * Minecraft EULA 获取、缓存与同意文件写入服务。
 *
 * - 从官方页面获取 HTML 并提取可读正文，缓存到 `~/.aluer/cache/minecraft-eula.json`；
 * - 抓取失败时若存在缓存则回退旧缓存，否则抛出带可读错误信息的 [EulaUnavailableException]；
 * - 只有显式调用 {@link #writeAcceptance} 才写入 `eula.txt`，获取/展示 EULA 绝不自动同意。
 */
open class EulaService(
    private val cacheDir: Path = defaultCacheDir(),
    private val primaryUrl: String = PRIMARY_EULA_URL,
    private val fallbackUrl: String = FALLBACK_EULA_URL,
    private val cacheTtlSeconds: Long = 24 * 3600L,
    private val httpClient: HttpClient = PaperApiClient.defaultHttpClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val allowStaleOnError: Boolean = true,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val cacheFile: Path
        get() = cacheDir.resolve("minecraft-eula.json")

    /** 获取 EULA 正文；命中新鲜缓存时不发起网络请求。 */
    open fun getEula(): EulaDto {
        val now = clock()
        val cached = loadCache()
        if (cached != null && now >= cached.fetchedAt && now - cached.fetchedAt <= cacheTtlSeconds * 1000L) {
            return EulaDto(cached.sourceUrl, cached.fetchedAt, cached.text, cached = true)
        }

        val errors = ArrayList<String>()
        for (url in listOf(primaryUrl, fallbackUrl).filter { it.isNotBlank() }.distinct()) {
            try {
                val fetched = fetch(url)
                saveCache(fetched)
                return EulaDto(fetched.sourceUrl, fetched.fetchedAt, fetched.text, cached = false)
            } catch (e: Exception) {
                errors.add("$url: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        if (allowStaleOnError && cached != null) {
            return EulaDto(cached.sourceUrl, cached.fetchedAt, cached.text, cached = true)
        }
        throw EulaUnavailableException(
            "无法获取 Minecraft EULA 正文: ${errors.joinToString("; ").ifEmpty { "未知错误" }}",
        )
    }

    /** 写入 eula.txt（仅由显式同意操作调用）。 */
    open fun writeAcceptance(serverDir: Path, acceptedAt: Long = clock()): Path {
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        Files.createDirectories(safeDir)
        val target = safeDir.resolve("eula.txt")
        val content = buildString {
            appendLine("#By changing the setting below to TRUE you are indicating your agreement to our EULA (https://aka.ms/MinecraftEULA).")
            appendLine("#Accepted by Aluer self-hosted setup at ${Instant.ofEpochMilli(acceptedAt)}")
            appendLine("eula=true")
        }
        val tmp = safeDir.resolve("eula.txt.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, content)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
        return target
    }

    private fun fetch(url: String): EulaDocument {
        val uri = runCatching { URI.create(url) }.getOrElse {
            throw EulaUnavailableException("EULA 地址无效: $url", it)
        }
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(15))
            .header("User-Agent", PaperApiClient.USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .GET()
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw EulaUnavailableException("获取 EULA 被中断", e)
        } catch (e: Exception) {
            throw EulaUnavailableException("网络请求失败（${e.message ?: e.javaClass.simpleName}）", e)
        }
        if (response.statusCode() !in 200..299) {
            throw EulaUnavailableException("EULA 页面返回 HTTP ${response.statusCode()}")
        }
        val text = HtmlTextExtractor.extract(response.body())
        if (text.isBlank()) {
            throw EulaUnavailableException("EULA 页面未包含可读正文")
        }
        val effectiveUrl = response.uri()?.toString()?.ifBlank { url } ?: url
        return EulaDocument(sourceUrl = effectiveUrl, fetchedAt = clock(), text = text)
    }

    private fun loadCache(): EulaDocument? {
        if (!Files.isRegularFile(cacheFile)) return null
        return runCatching {
            json.decodeFromString(EulaDocument.serializer(), Files.readString(cacheFile))
        }.getOrNull()
    }

    private fun saveCache(document: EulaDocument) {
        runCatching {
            Files.createDirectories(cacheDir)
            val tmp = cacheDir.resolve("minecraft-eula.json.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
            try {
                Files.writeString(tmp, json.encodeToString(EulaDocument.serializer(), document) + "\n")
                runCatching { Files.setPosixFilePermissions(tmp, SelfHostedStateStore.parsePermissions("rw-------")!!) }
                try {
                    Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING)
                }
                runCatching { Files.setPosixFilePermissions(cacheFile, SelfHostedStateStore.parsePermissions("rw-------")!!) }
            } finally {
                runCatching { Files.deleteIfExists(tmp) }
            }
        }
    }

    companion object {
        const val PRIMARY_EULA_URL = "https://www.minecraft.net/eula"
        const val FALLBACK_EULA_URL = "https://aka.ms/MinecraftEULA"

        fun defaultCacheDir(): Path {
            val override = System.getProperty("aluer.selfhost.cache")?.trim().orEmpty()
            if (override.isNotEmpty()) return Path.of(override)
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: "."
            return Path.of(home, ".aluer", "cache")
        }
    }
}
