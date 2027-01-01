package com.aluer.selfhost

import com.aluer.paths.AluerPaths
import com.aluer.protocol.setup.JavaRuntimeDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class ManagedJavaDownloadInfo(
    val featureVersion: Int,
    val version: String,
    val fileName: String,
    val downloadUrl: String,
    val sha256: String,
    val size: Long,
)

/**
 * 引擎自托管 Java 运行时管理器。
 *
 * <p>缺少与所选 Paper 版本兼容的 Java 时，从 Adoptium 官方 API 查询 Eclipse Temurin
 * JRE/JDK，校验 SHA-256 后安全解压到 `<AluerDir>/data/java/temurin-<major>-<os>-<arch>/`，
 * 完全自包含在 Aluer 目录内；同时探测本地系统 JDK 作为可选回退。</p>
 */
open class ManagedJavaRuntimeManager(
    private val javaRoot: Path = AluerPaths.managedJavaRoot(),
    private val cacheDir: Path = AluerPaths.cacheDir().resolve("java"),
    private val autoProvision: Boolean = true,
    private val metadataBaseUrl: String = DEFAULT_METADATA_BASE_URL,
    private val httpClient: HttpClient = PaperApiClient.defaultHttpClient(),
    private val osKey: String = detectOsKey(),
    private val archKey: String = detectArchKey(),
    private val imageType: String = "jre",
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val logger = LoggerFactory.getLogger(ManagedJavaRuntimeManager::class.java)

    /** 扫描数据目录 `<dataDir>/java` 下的托管运行时。 */
    open fun detectManagedRuntimes(): List<JavaRuntimeDto> {
        if (!Files.isDirectory(javaRoot)) return emptyList()
        val executable = if (osKey == "windows") "java.exe" else "java"
        val result = ArrayList<JavaRuntimeDto>()
        runCatching {
            Files.list(javaRoot).use { stream ->
                stream.filter { Files.isDirectory(it) }
                    .filter { !it.fileName.toString().startsWith(".") }
                    .forEach { dir ->
                        val javaPath = dir.resolve("bin").resolve(executable)
                        if (!Files.isRegularFile(javaPath)) return@forEach
                        val versionInfo = JavaRuntimeDetector.detectMajorVersion(javaPath.toString()) ?: return@forEach
                        val release = runCatching { Files.readString(dir.resolve("release")) }.getOrNull().orEmpty()
                        val versionText = Regex("""(?m)^JAVA_VERSION="?([^"\r\n]+)"?""").find(release)?.groupValues?.getOrNull(1)
                            ?: versionInfo.toString()
                        val vendor = Regex("""(?m)^IMPLEMENTOR="?([^"\r\n]+)"?""").find(release)?.groupValues?.getOrNull(1)
                            ?: "Eclipse Adoptium"
                        result.add(
                            JavaRuntimeDto(
                                path = javaPath.toAbsolutePath().normalize().toString(),
                                version = versionText,
                                majorVersion = versionInfo,
                                vendor = vendor,
                                managed = true,
                            )
                        )
                    }
            }
        }.onFailure { logger.debug("扫描托管 Java 失败: {}", it.message) }
        return result.sortedWith(compareByDescending<JavaRuntimeDto> { it.majorVersion }.thenBy { it.path })
    }

    /** 本地系统运行时 + 托管运行时的完整列表。 */
    open fun allRuntimes(local: List<JavaRuntimeDto> = JavaRuntimeDetector.detect()): List<JavaRuntimeDto> {
        val combined = LinkedHashMap<String, JavaRuntimeDto>()
        for (item in detectManagedRuntimes() + local) {
            combined.putIfAbsent(item.path, item)
        }
        return combined.values.sortedWith(
            compareByDescending<JavaRuntimeDto> { it.managed }.thenByDescending { it.majorVersion }.thenBy { it.path },
        )
    }

    /** 将 Paper 最低 Java 主版本映射到可用的 Temurin LTS 主版本。 */
    fun targetFeatureVersion(requiredMajor: Int): Int = when {
        requiredMajor <= 17 -> 17
        requiredMajor <= 21 -> 21
        requiredMajor <= 25 -> 25
        else -> requiredMajor
    }

    /**
     * 确保存在满足 [requiredMajor] 的托管 Java 运行时；缺失时（且允许自动安装）下载 Temurin。
     *
     * @param progress 下载/解压进度回调（已下载字节，总字节）
     * @param log 可读日志回调（不包含敏感信息）
     * @param cancel 取消标志
     */
    open fun ensureRuntime(
        requiredMajor: Int,
        localRuntimes: List<JavaRuntimeDto> = emptyList(),
        progress: ((Long, Long) -> Unit)? = null,
        log: ((String) -> Unit)? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
    ): JavaRuntimeDto {
        detectManagedRuntimes()
            .filter { it.majorVersion >= requiredMajor }
            .minByOrNull { it.majorVersion }
            ?.let { return it }

        if (autoProvision) {
            val feature = targetFeatureVersion(requiredMajor)
            try {
                return provision(feature, progress, log, cancel)
            } catch (e: TaskCancelledException) {
                throw e
            } catch (e: Exception) {
                val fallback = localRuntimes
                    .filter { it.majorVersion >= requiredMajor }
                    .minByOrNull { it.majorVersion }
                if (fallback != null) {
                    log?.invoke("托管 Java 下载失败（${e.message}），回退到本机 Java ${fallback.majorVersion}: ${fallback.path}")
                    return fallback
                }
                throw SetupException(
                    "缺少兼容 Java $requiredMajor+ 的运行时，自动下载 Temurin $feature 失败: ${e.message ?: e.javaClass.simpleName}",
                    500,
                    e,
                )
            }
        }
        return localRuntimes
            .filter { it.majorVersion >= requiredMajor }
            .minByOrNull { it.majorVersion }
            ?: throw SetupException(
                "未检测到兼容 Java $requiredMajor+ 的运行时；可开启自动下载托管 Java 或手动指定 javaPath",
                400,
            )
    }

    /** 下载并安装指定 Temurin 主版本到 Aluer 数据目录；已存在则直接复用。 */
    open fun provision(
        featureVersion: Int,
        progress: ((Long, Long) -> Unit)? = null,
        log: ((String) -> Unit)? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
    ): JavaRuntimeDto {
        detectManagedRuntimes()
            .firstOrNull { it.majorVersion == featureVersion }
            ?.let { return it }

        Files.createDirectories(javaRoot)
        val installDir = javaRoot.resolve("temurin-$featureVersion-$osKey-$archKey")
        if (Files.isDirectory(installDir)) {
            val existing = detectManagedRuntimes().firstOrNull { it.majorVersion == featureVersion }
            if (existing != null) return existing
        }

        log?.invoke("查询 Adoptium Temurin $featureVersion 元数据（os=$osKey, arch=$archKey）…")
        val info = fetchDownloadInfo(featureVersion)
        log?.invoke("准备下载 ${info.fileName}（${info.size} 字节）")
        val archive = downloadArchive(info, progress, log, cancel)
        val staging = javaRoot.resolve(".staging-$featureVersion-${clock()}")
        try {
            Files.createDirectories(staging)
            log?.invoke("正在解压 ${info.fileName} 到 ${installDir.fileName}…")
            if (info.fileName.endsWith(".zip", ignoreCase = true)) {
                extractZip(archive, staging)
            } else {
                extractTarGz(archive, staging)
            }
            val extractedRoot = findJavaHome(staging, featureVersion)
                ?: throw SetupException("下载的 Java 压缩包中未找到 bin/java", 500)
            if (Files.exists(installDir)) deleteRecursively(installDir)
            try {
                Files.move(extractedRoot, installDir, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(extractedRoot, installDir)
            }
            markJavaExecutable(installDir)
            log?.invoke("托管 Java $featureVersion 已安装: $installDir")
        } finally {
            runCatching { Files.deleteIfExists(archive) }
            runCatching { deleteRecursively(staging) }
        }
        return detectManagedRuntimes().firstOrNull { it.majorVersion == featureVersion }
            ?: throw SetupException("托管 Java $featureVersion 安装后未检测到可执行 java", 500)
    }

    /** 删除数据目录下的指定托管运行时（仅允许 `javaRoot` 内目录）。 */
    open fun deleteManagedRuntime(path: Path): Boolean {
        val normalized = path.toAbsolutePath().normalize()
        val root = javaRoot.toAbsolutePath().normalize()
        if (!normalized.startsWith(root) || normalized == root) {
            throw SetupValidationException("只能删除 Aluer 托管的 Java 运行时")
        }
        val javaPath = normalized.resolve("bin").resolve(if (osKey == "windows") "java.exe" else "java")
        if (!Files.isRegularFile(javaPath)) {
            throw SetupValidationException("无效的托管 Java 目录: $normalized")
        }
        return deleteRecursively(normalized)
    }

    /** 查询 Adoptium 最新可用构建元数据。 */
    open fun fetchDownloadInfo(featureVersion: Int): ManagedJavaDownloadInfo {
        val params = linkedMapOf(
            "architecture" to archKey,
            "heap_size" to "normal",
            "image_type" to imageType,
            "jvm_impl" to "hotspot",
            "os" to osKey,
            "project" to "jdk",
            "vendor" to "eclipse",
        )
        val query = params.entries.joinToString("&") { (k, v) ->
            "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
        }
        val url = "${metadataBaseUrl.trimEnd('/')}/assets/latest/$featureVersion/hotspot?$query"
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", PaperApiClient.DOWNLOAD_USER_AGENT)
            .header("Accept", "application/json")
            .GET()
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: Exception) {
            throw SetupException("无法连接 Adoptium API（$url）: ${e.message ?: e.javaClass.simpleName}", 502, e)
        }
        if (response.statusCode() !in 200..299) {
            throw SetupException("Adoptium API 请求失败 (HTTP ${response.statusCode()}): $url", 502)
        }
        val root = runCatching { Json.parseToJsonElement(response.body()) }.getOrNull()
        val assets: List<JsonObject> = when (root) {
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(root)
            else -> emptyList()
        }
        for (asset in assets) {
            val binary = asset["binary"] as? JsonObject ?: continue
            val pkg = binary["package"] as? JsonObject ?: continue
            val fileName = (pkg["name"] as? JsonPrimitive)?.content.orEmpty()
            val link = (pkg["link"] as? JsonPrimitive)?.content.orEmpty()
            val checksum = (pkg["checksum"] as? JsonPrimitive)?.content.orEmpty().trim().lowercase()
            val size = (pkg["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
            if (fileName.isEmpty() || link.isEmpty() || !checksum.matches(Regex("[0-9a-f]{64}"))) continue
            val versionObj = asset["version"] as? JsonObject
            val semver = (versionObj?.get("semver") as? JsonPrimitive)?.content
                ?: (asset["release_name"] as? JsonPrimitive)?.content.orEmpty()
            return ManagedJavaDownloadInfo(
                featureVersion = featureVersion,
                version = semver,
                fileName = fileName,
                downloadUrl = link,
                sha256 = checksum,
                size = size,
            )
        }
        throw SetupException("Adoptium API 未返回可用的 Java $featureVersion 构建（os=$osKey, arch=$archKey）", 502)
    }

    private fun downloadArchive(
        info: ManagedJavaDownloadInfo,
        progress: ((Long, Long) -> Unit)?,
        log: ((String) -> Unit)?,
        cancel: AtomicBoolean,
    ): Path {
        Files.createDirectories(cacheDir)
        val safeName = info.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = cacheDir.resolve(safeName)
        if (Files.isRegularFile(target)) {
            val existingHash = runCatching { sha256(target) }.getOrNull()
            if (existingHash != null && existingHash.equals(info.sha256, ignoreCase = true)) {
                progress?.invoke(Files.size(target), Files.size(target))
                return target
            }
            runCatching { Files.deleteIfExists(target) }
        }
        val part = cacheDir.resolve("$safeName.part")
        runCatching { Files.deleteIfExists(part) }
        val request = HttpRequest.newBuilder(URI.create(info.downloadUrl))
            .timeout(Duration.ofSeconds(60))
            .header("User-Agent", PaperApiClient.DOWNLOAD_USER_AGENT)
            .GET()
            .build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (e: Exception) {
            throw SetupException("下载 Java 失败: ${e.message ?: e.javaClass.simpleName}", 502, e)
        }
        if (response.statusCode() !in 200..299) {
            runCatching { response.body().close() }
            throw SetupException("下载 Java 失败 (HTTP ${response.statusCode()}): ${info.downloadUrl}", 502)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var downloaded = 0L
        val total = response.headers().firstValue("content-length").orElse("").toLongOrNull()
            ?: info.size.takeIf { it > 0 } ?: -1L
        try {
            response.body().use { input ->
                Files.newOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        if (cancel.get()) throw TaskCancelledException()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        val now = clock()
                        if (progress != null && (now - lastReport >= 150 || downloaded % (1024 * 1024) < buffer.size)) {
                            lastReport = now
                            progress.invoke(downloaded, total)
                        }
                    }
                }
            }
            if (cancel.get()) throw TaskCancelledException()
            if (info.size > 0 && downloaded != info.size) {
                throw SetupException("Java 压缩包大小校验失败: 期望 ${info.size}，实际 $downloaded", 502)
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(info.sha256, ignoreCase = true)) {
                throw SetupException("Java 压缩包 SHA-256 校验失败: 期望 ${info.sha256}，实际 $actual", 502)
            }
            try {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING)
            }
            progress?.invoke(downloaded, if (total > 0) total else downloaded)
            return target
        } catch (e: TaskCancelledException) {
            runCatching { Files.deleteIfExists(part) }
            throw e
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(part) }
            throw e
        }
    }

    private fun extractTarGz(archive: Path, targetDir: Path) {
        GZIPInputStream(BufferedInputStream(Files.newInputStream(archive))).use { gzip ->
            extractTar(gzip, targetDir)
        }
    }

    private fun extractTar(input: InputStream, targetDir: Path) {
        val root = targetDir.toAbsolutePath().normalize()
        val header = ByteArray(512)
        var pendingLongName: String? = null
        while (true) {
            val read = readFully(input, header)
            if (read == 0) break
            if (read < 512) break
            if (header.all { it.toInt() == 0 }) break
            var name = readCString(header, 0, 100)
            val size = readOctal(header, 124, 12)
            val typeFlag = header[156].toInt().toChar()
            val prefix = readCString(header, 345, 155)
            if (prefix.isNotEmpty()) name = "$prefix/$name"
            if (typeFlag == 'L') {
                val longNameBytes = readExact(input, size.toInt())
                pendingLongName = longNameBytes.toString(StandardCharsets.UTF_8).trimEnd('\u0000')
                skipPadding(input, size)
                continue
            }
            if (pendingLongName != null) {
                name = pendingLongName
                pendingLongName = null
            }
            if (typeFlag == 'x' || typeFlag == 'g') {
                readExact(input, size.toInt())
                skipPadding(input, size)
                continue
            }
            val target = safeResolve(root, name)
            if (target == null) {
                if (size > 0) skipExact(input, size)
                continue
            }
            when (typeFlag) {
                '5' -> Files.createDirectories(target)
                '0', '\u0000', '7' -> {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { out ->
                        copyExactly(input, out, size)
                    }
                    skipPadding(input, size)
                }
                '2' -> {
                    val linkName = readCString(header, 157, 100)
                    Files.createDirectories(target.parent)
                    val link = Path.of(linkName)
                    if (!link.isAbsolute) {
                        runCatching { Files.deleteIfExists(target) }
                        runCatching { Files.createSymbolicLink(target, link) }
                    }
                    if (size > 0) skipExact(input, size)
                }
                else -> {
                    if (size > 0) skipExact(input, size)
                }
            }
        }
    }

    private fun extractZip(archive: Path, targetDir: Path) {
        val root = targetDir.toAbsolutePath().normalize()
        ZipInputStream(BufferedInputStream(Files.newInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = safeResolve(root, entry.name)
                if (target == null) continue
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { out -> zip.copyTo(out) }
                }
                zip.closeEntry()
            }
        }
    }

    private fun safeResolve(root: Path, rawName: String): Path? {
        val normalizedName = rawName.replace('\\', '/').trimStart('/')
        if (normalizedName.isEmpty() || normalizedName.contains(':')) return null
        val target = root.resolve(normalizedName).normalize()
        if (!target.startsWith(root)) return null
        return target
    }

    private fun findJavaHome(staging: Path, featureVersion: Int): Path? {
        val executable = if (osKey == "windows") "java.exe" else "java"
        val direct = staging.resolve("bin").resolve(executable)
        if (Files.isRegularFile(direct)) return staging
        return runCatching {
            Files.walk(staging, 4).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString() == executable && it.parent?.fileName?.toString() == "bin" }
                    .findFirst()
                    .map { it.parent.parent }
                    .orElse(null)
            }
        }.getOrNull()
    }

    private fun markJavaExecutable(home: Path) {
        val executable = home.resolve("bin").resolve(if (osKey == "windows") "java.exe" else "java")
        if (!Files.exists(executable)) return
        runCatching {
            val perms = Files.getPosixFilePermissions(executable).toMutableSet()
            perms.addAll(
                listOf(
                    PosixFilePermission.OWNER_EXECUTE,
                    PosixFilePermission.GROUP_EXECUTE,
                    PosixFilePermission.OTHERS_EXECUTE,
                )
            )
            Files.setPosixFilePermissions(executable, perms)
        }
    }

    private fun readCString(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = minOf(offset + length, bytes.size)
        while (end < max && bytes[end].toInt() != 0) end++
        return String(bytes, offset, end - offset, StandardCharsets.UTF_8).trim()
    }

    private fun readOctal(bytes: ByteArray, offset: Int, length: Int): Long {
        val text = readCString(bytes, offset, length).trim()
        if (text.isEmpty()) return 0L
        return runCatching { text.toLong(8) }.getOrDefault(0L)
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArrayOutputStream(count.coerceAtLeast(0))
        val buffer = ByteArray(8192)
        var remaining = count
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun copyExactly(input: InputStream, output: java.io.OutputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw SetupException("Java 压缩包损坏：提前结束", 500)
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val remainder = (512 - (size % 512)) % 512
        if (remainder > 0) skipExact(input, remainder)
    }

    private fun skipExact(input: InputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            remaining -= read
        }
    }

    private fun sha256(path: Path): String {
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

    private fun deleteRecursively(path: Path): Boolean {
        if (!Files.exists(path)) return true
        return runCatching {
            Files.walk(path).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
            }
            true
        }.getOrDefault(false)
    }

    private class TaskCancelledException : RuntimeException("Java 下载已取消")

    companion object {
        const val DEFAULT_METADATA_BASE_URL = "https://api.adoptium.net/v3"

        fun detectOsKey(osName: String = System.getProperty("os.name").orEmpty().lowercase()): String = when {
            osName.contains("win") -> "windows"
            osName.contains("mac") || osName.contains("darwin") -> "mac"
            else -> "linux"
        }

        fun detectArchKey(archName: String = System.getProperty("os.arch").orEmpty().lowercase()): String = when (archName) {
            "amd64", "x86_64", "x64" -> "x64"
            "aarch64", "arm64" -> "aarch64"
            "x86", "i386", "i686" -> "x86"
            else -> archName.ifBlank { "x64" }
        }
    }
}
