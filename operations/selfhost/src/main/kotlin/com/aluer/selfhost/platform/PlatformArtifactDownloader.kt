package com.aluer.selfhost.platform

import com.aluer.selfhost.DownloadException
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.ServerPropertiesStore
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

data class PlatformDownloadResult(
    val target: Path?,
    val fileName: String,
    val sha256: String,
    val size: Long,
    val reused: Boolean,
    val cancelled: Boolean = false,
)

/** 平台通用产物下载器：支持 SHA-256 / SHA-512 / MD5 / 大小可选校验与取消、进度回调。 */
class PlatformArtifactDownloader(
    private val httpClient: HttpClient = PaperApiClient.defaultHttpClient(),
    private val progressIntervalMs: Long = 120L,
    private val progressByteStep: Long = 128L * 1024L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun download(
        url: String,
        fileName: String,
        serverDir: Path,
        expectedSha256: String = "",
        expectedMd5: String = "",
        expectedSize: Long? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
        onProgress: ((Long, Long) -> Unit)? = null,
        expectedSha512: String = "",
    ): PlatformDownloadResult {
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        val safeName = validateFileName(fileName)
        val expectedSha = expectedSha256.trim().lowercase()
        val expectedSha512Norm = expectedSha512.trim().lowercase()
        val expectedMd5Norm = expectedMd5.trim().lowercase()
        if (expectedSha.isNotEmpty() && !expectedSha.matches(Regex("[0-9a-f]{64}"))) {
            throw DownloadException("SHA-256 校验值格式无效: $expectedSha256")
        }
        if (expectedSha512Norm.isNotEmpty() && !expectedSha512Norm.matches(Regex("[0-9a-f]{128}"))) {
            throw DownloadException("SHA-512 校验值格式无效: $expectedSha512")
        }
        if (expectedMd5Norm.isNotEmpty() && !expectedMd5Norm.matches(Regex("[0-9a-f]{32}"))) {
            throw DownloadException("MD5 校验值格式无效: $expectedMd5")
        }
        Files.createDirectories(safeDir)
        val target = safeDir.resolve(safeName)
        if (Files.isRegularFile(target) && (expectedSha.isNotEmpty() || expectedSha512Norm.isNotEmpty() || expectedSize != null)) {
            val existingSha = runCatching { sha256(target) }.getOrNull()
            val existingSha512 = if (expectedSha512Norm.isNotEmpty()) runCatching { sha512(target) }.getOrNull() else null
            val existingSize = runCatching { Files.size(target) }.getOrDefault(-1L)
            val shaOk = expectedSha.isEmpty() || existingSha.equals(expectedSha, ignoreCase = true)
            val sha512Ok = expectedSha512Norm.isEmpty() || existingSha512.equals(expectedSha512Norm, ignoreCase = true)
            val sizeOk = expectedSize == null || expectedSize <= 0 || existingSize == expectedSize
            if (shaOk && sha512Ok && sizeOk && existingSha != null) {
                onProgress?.invoke(existingSize, existingSize)
                return PlatformDownloadResult(target, safeName, existingSha, existingSize, reused = true)
            }
        }
        val part = safeDir.resolve("$safeName.part")
        runCatching { Files.deleteIfExists(part) }
        if (cancel.get()) {
            return PlatformDownloadResult(null, safeName, expectedSha, 0L, reused = false, cancelled = true)
        }
        val uri = runCatching { URI.create(url) }.getOrElse { throw DownloadException("下载地址无效: $url", it) }
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(60))
            .header("User-Agent", PaperApiClient.DOWNLOAD_USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.5")
            .GET()
            .build()
        val shaDigest = MessageDigest.getInstance("SHA-256")
        val sha512Digest = if (expectedSha512Norm.isNotEmpty()) MessageDigest.getInstance("SHA-512") else null
        val md5Digest = if (expectedMd5Norm.isNotEmpty()) MessageDigest.getInstance("MD5") else null
        var downloaded = 0L
        var lastAt = 0L
        var lastBytes = 0L
        var input: java.io.InputStream? = null
        try {
            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
            if (response.statusCode() !in 200..299) {
                runCatching { response.body().close() }
                throw DownloadException("下载失败 (HTTP ${response.statusCode()}): $url")
            }
            input = response.body()
            val total = response.headers().firstValue("content-length").orElse("").toLongOrNull()
                ?: expectedSize ?: -1L
            onProgress?.invoke(0L, total)
            Files.newOutputStream(part).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancel.get()) throw DownloadCancelled()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    output.write(buffer, 0, read)
                    shaDigest.update(buffer, 0, read)
                    sha512Digest?.update(buffer, 0, read)
                    md5Digest?.update(buffer, 0, read)
                    downloaded += read
                    val now = clock()
                    if (onProgress != null && (now - lastAt >= progressIntervalMs || downloaded - lastBytes >= progressByteStep)) {
                        lastAt = now
                        lastBytes = downloaded
                        onProgress(downloaded, total)
                    }
                }
                output.flush()
            }
            input.close()
            input = null
            if (cancel.get()) throw DownloadCancelled()
            if (expectedSize != null && expectedSize > 0 && downloaded != expectedSize) {
                throw DownloadException("文件大小校验失败: 期望 $expectedSize 字节，实际 $downloaded 字节 ($safeName)")
            }
            val actualSha = shaDigest.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha.isNotEmpty() && !actualSha.equals(expectedSha, ignoreCase = true)) {
                throw DownloadException("SHA-256 校验失败: $safeName")
            }
            if (sha512Digest != null) {
                val actualSha512 = sha512Digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha512.equals(expectedSha512Norm, ignoreCase = true)) {
                    throw DownloadException("SHA-512 校验失败: $safeName")
                }
            }
            if (md5Digest != null) {
                val actualMd5 = md5Digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualMd5.equals(expectedMd5Norm, ignoreCase = true)) {
                    throw DownloadException("MD5 校验失败: $safeName")
                }
            }
            try {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING)
            }
            onProgress?.invoke(downloaded, if (total > 0) total else downloaded)
            return PlatformDownloadResult(target, safeName, actualSha, downloaded, reused = false)
        } catch (_: DownloadCancelled) {
            runCatching { Files.deleteIfExists(part) }
            return PlatformDownloadResult(null, safeName, expectedSha, downloaded, reused = false, cancelled = true)
        } catch (e: DownloadException) {
            runCatching { Files.deleteIfExists(part) }
            throw e
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(part) }
            throw DownloadException("下载失败 ($safeName): ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            runCatching { input?.close() }
        }
    }

    fun cleanupPart(serverDir: Path, fileName: String): Boolean =
        runCatching { Files.deleteIfExists(serverDir.resolve("$fileName.part")) }.getOrDefault(false)

    fun sha256(path: Path): String = digestHex(path, "SHA-256")

    fun sha512(path: Path): String = digestHex(path, "SHA-512")

    private fun digestHex(path: Path, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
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

    private fun validateFileName(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed == "." || trimmed == ".." ||
            trimmed.contains('\u0000')
        ) {
            throw DownloadException("非法的产物文件名: $name")
        }
        return trimmed
    }

    private class DownloadCancelled : RuntimeException()
}
