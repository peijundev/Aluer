package com.aluer.selfhost

import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadResult(
    val target: Path?,
    val jarName: String,
    val sha256: String,
    val size: Long,
    val reused: Boolean,
    val cancelled: Boolean = false,
)

/**
 * Paper 服务端 JAR 流式下载服务。
 *
 * 特性：
 * - 写入 `<serverDir>/<jarName>.part`，边下载边计算 SHA-256；
 * - 完成后校验文件大小与 SHA-256，全部通过后原子移动到 `<serverDir>/<jarName>`；
 * - 支持取消（删除 .part）与节流进度回调；
 * - 目标文件已存在且 SHA-256 一致时直接复用，不重复下载。
 */
open class PaperDownloadService(
    private val httpClient: HttpClient = PaperApiClient.defaultHttpClient(),
    private val progressIntervalMs: Long = 100L,
    private val progressByteStep: Long = 64L * 1024L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * 下载文件到 serverDir。
     *
     * @throws DownloadException 下载失败、大小不符或校验失败（.part 会被清理）
     */
    open fun download(
        url: String,
        expectedSha256: String,
        expectedSize: Long?,
        serverDir: Path,
        jarName: String,
        cancel: AtomicBoolean = AtomicBoolean(false),
        jobId: String? = null,
        onProgress: ((Long, Long) -> Unit)? = null,
    ): DownloadResult {
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        val safeJarName = validateJarName(jarName)
        val expectedHash = expectedSha256.trim().lowercase()
        if (!expectedHash.matches(Regex("[0-9a-f]{64}"))) {
            throw DownloadException("缺少有效的 SHA-256 校验值: $jarName")
        }
        Files.createDirectories(safeDir)
        val target = safeDir.resolve(safeJarName)

        // 已有同哈希 JAR 直接复用
        if (Files.isRegularFile(target)) {
            val existingHash = runCatching { sha256(target) }.getOrNull()
            val existingSize = runCatching { Files.size(target) }.getOrDefault(-1L)
            val sizeOk = expectedSize == null || expectedSize <= 0 || existingSize == expectedSize
            if (existingHash != null && existingHash.equals(expectedHash, ignoreCase = true) && sizeOk) {
                onProgress?.invoke(existingSize, existingSize)
                return DownloadResult(target, safeJarName, existingHash, existingSize, reused = true)
            }
        }

        val part = safeDir.resolve("$safeJarName.part")
        runCatching { Files.deleteIfExists(part) }
        if (cancel.get()) {
            runCatching { Files.deleteIfExists(part) }
            return DownloadResult(null, safeJarName, expectedHash, 0L, reused = false, cancelled = true)
        }

        val apiUri = runCatching { URI.create(url) }.getOrElse {
            throw DownloadException("下载地址无效: $url", it)
        }
        val request = HttpRequest.newBuilder(apiUri)
            .timeout(Duration.ofSeconds(30))
            .header("User-Agent", PaperApiClient.DOWNLOAD_USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.5")
            .GET()
            .build()

        val digest = MessageDigest.getInstance("SHA-256")
        var downloaded = 0L
        var totalBytes = -1L
        var lastProgressAt = 0L
        var lastProgressBytes = 0L
        var input: InputStream? = null

        try {
            val response = try {
                httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw DownloadException("下载被中断: $url", e)
            } catch (e: Exception) {
                throw DownloadException("下载连接失败 ($url): ${e.message ?: e.javaClass.simpleName}", e)
            }
            if (response.statusCode() !in 200..299) {
                runCatching { response.body().close() }
                throw DownloadException("下载失败 (HTTP ${response.statusCode()}): $url")
            }
            input = response.body()
            totalBytes = response.headers().firstValue("content-length").orElse("").toLongOrNull()
                ?: expectedSize
                ?: -1L
            onProgress?.invoke(0L, totalBytes)

            Files.newOutputStream(part).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancel.get()) {
                        throw CancelledException()
                    }
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    downloaded += read
                    val now = clock()
                    if (onProgress != null && (now - lastProgressAt >= progressIntervalMs
                            || downloaded - lastProgressBytes >= progressByteStep)
                    ) {
                        lastProgressAt = now
                        lastProgressBytes = downloaded
                        onProgress.invoke(downloaded, totalBytes)
                    }
                }
                output.flush()
            }
            input.close()
            input = null

            if (cancel.get()) {
                throw CancelledException()
            }
            if (expectedSize != null && expectedSize > 0 && downloaded != expectedSize) {
                throw DownloadException("文件大小校验失败: 期望 $expectedSize 字节，实际 $downloaded 字节 ($safeJarName)")
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                throw DownloadException("SHA-256 校验失败: 期望 $expectedHash，实际 $actualHash ($safeJarName)")
            }

            try {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                throw DownloadException("无法移动下载文件到目标位置: ${e.message}", e)
            }
            onProgress?.invoke(downloaded, if (totalBytes > 0) totalBytes else downloaded)
            return DownloadResult(target, safeJarName, actualHash, downloaded, reused = false)
        } catch (e: CancelledException) {
            runCatching { Files.deleteIfExists(part) }
            return DownloadResult(null, safeJarName, expectedHash, downloaded, reused = false, cancelled = true)
        } catch (e: DownloadException) {
            runCatching { Files.deleteIfExists(part) }
            throw e
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(part) }
            throw DownloadException("下载失败 ($safeJarName): ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            runCatching { input?.close() }
        }
    }

    /** 清理指定 JAR 对应的 .part 临时文件。 */
    fun cleanupPart(serverDir: Path, jarName: String): Boolean {
        if (jarName.isBlank()) return false
        return runCatching {
            Files.deleteIfExists(serverDir.resolve("$jarName.part"))
        }.getOrDefault(false)
    }

    /** 计算文件 SHA-256（小写十六进制）。 */
    fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun validateJarName(jarName: String): String {
        val name = jarName.trim()
        if (name.isEmpty()) throw DownloadException("服务端 JAR 文件名为空")
        if (name.contains('/') || name.contains('\\') || name == "." || name == ".." || !name.endsWith(".jar")) {
            throw DownloadException("非法的服务端 JAR 文件名: $jarName")
        }
        return name
    }

    private class CancelledException : RuntimeException()
}
