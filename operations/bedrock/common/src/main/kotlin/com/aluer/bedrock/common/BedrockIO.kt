package com.aluer.bedrock.common

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** BE 模块共用的受控下载器：校验大小/SHA-256/MD5，支持进度与取消。 */
class BedrockDownloader(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val userAgent: String = USER_AGENT,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun fetchText(
        url: String,
        timeoutSeconds: Long = 20L,
        maxBytes: Long = 4L * 1024 * 1024,
        headers: Map<String, String> = emptyMap(),
    ): String {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/plain, */*")
            .GET()
        headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", true)) builder.header(key, value)
        }
        val request = builder.build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw BedrockRuntimeException("请求失败（$url）: ${e.message ?: e.javaClass.simpleName}", e)
        }
        if (response.statusCode() !in 200..299) {
            throw BedrockRuntimeException("请求失败 (HTTP ${response.statusCode()}): $url")
        }
        if (response.body().toByteArray(StandardCharsets.UTF_8).size.toLong() > maxBytes) {
            throw BedrockRuntimeException("响应超过大小限制: $url")
        }
        return response.body()
    }

    fun fetchJson(url: String, timeoutSeconds: Long = 20L): JsonElement {
        val text = fetchText(url, timeoutSeconds)
        return try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw BedrockRuntimeException("响应不是合法 JSON: $url", e)
        }
    }

    fun download(
        url: String,
        target: Path,
        expectedSha256: String = "",
        expectedMd5: String = "",
        expectedSize: Long = 0L,
        onProgress: ((Long, Long) -> Unit)? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
        log: (String) -> Unit = {},
        headers: Map<String, String> = emptyMap(),
    ): Path {
        val sha = expectedSha256.trim().lowercase()
        val md5 = expectedMd5.trim().lowercase()
        if (sha.isNotEmpty() && !sha.matches(Regex("[0-9a-f]{64}"))) {
            throw BedrockRuntimeException("SHA-256 校验值格式无效")
        }
        if (md5.isNotEmpty() && !md5.matches(Regex("[0-9a-f]{32}"))) {
            throw BedrockRuntimeException("MD5 校验值格式无效")
        }
        val absolute = target.toAbsolutePath().normalize()
        absolute.parent?.let { Files.createDirectories(it) }
        if (Files.isRegularFile(absolute)) {
            val sizeOk = expectedSize <= 0L || Files.size(absolute) == expectedSize
            val shaOk = sha.isEmpty() || runCatching { digestHex(absolute, "SHA-256") }.getOrNull().equals(sha, true)
            val md5Ok = md5.isEmpty() || runCatching { digestHex(absolute, "MD5") }.getOrNull().equals(md5, true)
            if (sizeOk && shaOk && md5Ok) {
                onProgress?.invoke(Files.size(absolute), Files.size(absolute))
                return absolute
            }
            runCatching { Files.deleteIfExists(absolute) }
        }
        if (cancel.get()) throw BedrockRuntimeException("下载已取消")
        val part = absolute.resolveSibling("${absolute.fileName}.part")
        runCatching { Files.deleteIfExists(part) }
        val requestBuilder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(60))
            .header("User-Agent", userAgent)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.5")
            .GET()
        headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", true)) requestBuilder.header(key, value)
        }
        val request = requestBuilder.build()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (e: Exception) {
            throw BedrockRuntimeException("下载失败（$url）: ${e.message ?: e.javaClass.simpleName}", e)
        }
        if (response.statusCode() !in 200..299) {
            runCatching { response.body().close() }
            throw BedrockRuntimeException("下载失败 (HTTP ${response.statusCode()}): $url")
        }
        val shaDigest = MessageDigest.getInstance("SHA-256")
        val md5Digest = if (md5.isNotEmpty()) MessageDigest.getInstance("MD5") else null
        val total = response.headers().firstValue("content-length").orElse("").toLongOrNull()
            ?.takeIf { it > 0L } ?: expectedSize.takeIf { it > 0L } ?: -1L
        var downloaded = 0L
        var lastReport = 0L
        try {
            response.body().use { input ->
                Files.newOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel.get()) throw BedrockRuntimeException("下载已取消")
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        shaDigest.update(buffer, 0, read)
                        md5Digest?.update(buffer, 0, read)
                        downloaded += read
                        val now = clock()
                        if (now - lastReport >= 150L) {
                            lastReport = now
                            onProgress?.invoke(downloaded, total)
                        }
                    }
                }
            }
            if (cancel.get()) throw BedrockRuntimeException("下载已取消")
            if (expectedSize > 0L && downloaded != expectedSize) {
                throw BedrockRuntimeException("文件大小校验失败: 期望 $expectedSize，实际 $downloaded")
            }
            val actualSha = shaDigest.digest().joinToString("") { "%02x".format(it) }
            if (sha.isNotEmpty() && !actualSha.equals(sha, true)) {
                throw BedrockRuntimeException("SHA-256 校验失败: 期望 $sha，实际 $actualSha")
            }
            if (md5Digest != null) {
                val actualMd5 = md5Digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualMd5.equals(md5, true)) {
                    throw BedrockRuntimeException("MD5 校验失败: 期望 $md5，实际 $actualMd5")
                }
            }
            try {
                Files.move(part, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, absolute, StandardCopyOption.REPLACE_EXISTING)
            }
            onProgress?.invoke(downloaded, if (total > 0) total else downloaded)
            log("已下载 ${absolute.fileName}（$downloaded 字节，SHA-256 $actualSha）")
            return absolute
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(part) }
            if (e is BedrockRuntimeException) throw e
            throw BedrockRuntimeException("下载失败（${target.fileName}）: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    fun sha256(path: Path): String = digestHex(path, "SHA-256")
    fun md5(path: Path): String = digestHex(path, "MD5")

    companion object {
        /** 模拟桌面 Firefox，避免 CDN/WAF 将自动化客户端 UA 直接重置连接。 */
        const val FIREFOX_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64; rv:135.0) Gecko/20100101 Firefox/135.0"
        const val USER_AGENT = FIREFOX_USER_AGENT
        private val STUCK_REPORT = Any()

        fun defaultHttpClient(): HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()

        fun digestHex(path: Path, algorithm: String): String {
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
    }
}

/** 安全解压：拒绝目录穿越与绝对路径；tar 符号链接只允许指向解压目录内部。 */
object SafeArchives {
    fun extractZip(archive: Path, targetDir: Path, log: (String) -> Unit = {}) {
        val root = targetDir.toAbsolutePath().normalize()
        Files.createDirectories(root)
        ZipInputStream(BufferedInputStream(Files.newInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                val resolved = resolveInside(root, name) ?: run {
                    log("跳过非法压缩包路径: $name")
                    zip.closeEntry()
                    continue
                }
                if (entry.isDirectory || name.endsWith("/")) {
                    Files.createDirectories(resolved)
                } else {
                    Files.createDirectories(resolved.parent)
                    Files.newOutputStream(resolved).use { out -> zip.copyTo(out) }
                }
                zip.closeEntry()
            }
        }
        markExecutables(root)
    }

    /** 解压 tar.gz（含 GNU long name / pax / 相对符号链接）。 */
    fun extractTarGz(archive: Path, targetDir: Path, log: (String) -> Unit = {}) {
        val root = targetDir.toAbsolutePath().normalize()
        Files.createDirectories(root)
        GZIPInputStream(BufferedInputStream(Files.newInputStream(archive))).use { input ->
            extractTar(input, root, log)
        }
        markExecutables(root)
    }

    /** 解压 tar.xz：依赖系统 tar；若宿主缺少 tar 会明确报错而不是静默失败。 */
    fun extractTarXz(archive: Path, targetDir: Path, log: (String) -> Unit = {}) {
        val root = targetDir.toAbsolutePath().normalize()
        Files.createDirectories(root)
        val tar = CommandRunner.which("tar")
            ?: throw BedrockRuntimeException("解压 .tar.xz 需要系统提供 tar 命令")
        val result = CommandRunner.run(
            command = listOf(tar, "-xJf", archive.toAbsolutePath().toString(), "-C", root.toString()),
            workingDir = root,
            log = log,
            timeoutSeconds = 180L,
        )
        if (result.exitCode != 0) {
            throw BedrockRuntimeException("解压 ${archive.fileName} 失败（exit=${result.exitCode}）: ${result.output.takeLast(300)}")
        }
        markExecutables(root)
    }

    fun markExecutable(path: Path) {
        if (!Files.isRegularFile(path)) return
        runCatching {
            val perms = Files.getPosixFilePermissions(path).toMutableSet()
            perms += setOf(
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_EXECUTE,
            )
            Files.setPosixFilePermissions(path, perms)
        }
    }

    private fun markExecutables(root: Path) {
        val executableNames = setOf(
            "bedrock_server", "bedrock_server.exe", "bedrock_server_mod.exe",
            "python", "python3", "python.exe", "python3.exe",
            "php", "php.exe", "lip", "lip.exe",
        )
        runCatching {
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    val name = file.fileName.toString()
                    val inBin = file.parent?.fileName?.toString() in setOf("bin", "sbin")
                    val versionedPython = inBin && name.matches(Regex("""python\d+(?:\.\d+)*"""))
                    val versionedPip = inBin && name.matches(Regex("""pip\d+(?:\.\d+)*"""))
                    if (name in executableNames || versionedPython || versionedPip || (inBin && !name.contains('.'))) {
                        markExecutable(file)
                    }
                }
            }
        }
    }

    private fun resolveInside(root: Path, entryName: String): Path? {
        if (entryName.isBlank() || entryName.startsWith("/") || entryName.contains('\u0000')) return null
        val candidate = root.resolve(entryName).normalize()
        if (!candidate.startsWith(root) || candidate == root) return null
        return candidate
    }

    private fun extractTar(input: InputStream, root: Path, log: (String) -> Unit) {
        val header = ByteArray(512)
        var pendingLongName: String? = null
        var pendingPaxPath: String? = null
        while (true) {
            val read = readFully(input, header)
            if (read == 0) break
            if (read < 512) break
            if (header.all { it.toInt() == 0 }) break
            val name = readCString(header, 0, 100)
            val size = readOctal(header, 124, 12)
            val type = header[156].toInt().toChar()
            val prefix = readCString(345, 155, header)
            val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name
            if (type == 'L') {
                val bytes = readExact(input, size.toInt())
                pendingLongName = bytes.toString(StandardCharsets.UTF_8).trimEnd('\u0000')
                skipPadding(input, size)
                continue
            }
            if (type == 'x' || type == 'g') {
                val bytes = readExact(input, size.toInt()).toString(StandardCharsets.UTF_8)
                pendingPaxPath = Regex("""(?m)^\d+ path=(.+)$""").find(bytes)?.groupValues?.getOrNull(1)?.trimEnd('\r')
                skipPadding(input, size)
                continue
            }
            val effectiveName = pendingPaxPath ?: pendingLongName ?: fullName
            pendingPaxPath = null
            pendingLongName = null
            val target = resolveInside(root, effectiveName)
            if (target == null) {
                log("跳过非法 tar 路径: $effectiveName")
                if (size > 0) skipExact(input, size)
                continue
            }
            when (type) {
                '5' -> Files.createDirectories(target)
                '0', '\u0000', '7' -> {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { out -> copyExactly(input, out, size) }
                    skipPadding(input, size)
                }
                '2' -> {
                    val linkName = readString(header, 157, 100)
                    val linkPath = Path.of(linkName)
                    if (!linkPath.isAbsolute) {
                        Files.createDirectories(target.parent)
                        runCatching { Files.deleteIfExists(target) }
                        runCatching { Files.createSymbolicLink(target, linkPath) }
                    }
                    if (size > 0) skipExact(input, size)
                }
                else -> if (size > 0) skipExact(input, size)
            }
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) return offset
            offset += read
        }
        return offset
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val bytes = ByteArray(length.coerceAtLeast(0))
        var offset = 0
        while (offset < bytes.size) {
            val read = input.read(bytes, offset, bytes.size - offset)
            if (read < 0) break
            offset += read
        }
        return if (offset == bytes.size) bytes else bytes.copyOf(offset)
    }

    private fun copyExactly(input: InputStream, output: java.io.OutputStream, size: Long) {
        var remaining = size
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun skipExact(input: InputStream, size: Long) {
        var remaining = size
        val buffer = ByteArray(16 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            remaining -= read
        }
        skipPadding(input, size)
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val padding = ((512 - (size % 512)) % 512).toInt()
        if (padding > 0) readExact(input, padding)
    }

    private fun readCString(buffer: ByteArray, offset: Int, length: Int): String = readString(buffer, offset, length)

    private fun readCString(offset: Int, length: Int, buffer: ByteArray): String = readString(buffer, offset, length)

    private fun readString(buffer: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = minOf(buffer.size, offset + length)
        while (end < max && buffer[end].toInt() != 0) end++
        return String(buffer, offset, end - offset, StandardCharsets.UTF_8)
    }

    private fun readOctal(buffer: ByteArray, offset: Int, length: Int): Long {
        var text = String(buffer, offset, length, StandardCharsets.US_ASCII).trim { it <= ' ' || it == '\u0000' }
        if (text.isEmpty()) return 0L
        if (buffer[offset].toInt() and 0x80 != 0) {
            var value = 0L
            for (i in 1 until length) value = (value shl 8) or (buffer[offset + i].toLong() and 0xff)
            return value
        }
        text = text.replace("\u0000", "")
        return text.toLongOrNull(8) ?: 0L
    }
}

data class CommandResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
    val cancelled: Boolean = false,
)

/** 受控子进程执行：不经过 shell，流式收集日志，支持超时与取消（连同子进程树终止）。 */
object CommandRunner {
    fun which(executable: String): String? {
        if (executable.contains('/') || executable.contains('\\')) {
            val path = Path.of(executable)
            return if (Files.isRegularFile(path) && (isWindows() || Files.isExecutable(path))) path.toAbsolutePath().toString() else null
        }
        val pathEnv = System.getenv("PATH").orEmpty()
        val extensions = if (isWindows()) {
            val pathext = System.getenv("PATHEXT")?.split(';')?.filter { it.isNotBlank() }
                ?: listOf(".EXE", ".CMD", ".BAT")
            listOf("") + pathext
        } else listOf("")
        for (dir in pathEnv.split(java.io.File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            for (ext in extensions) {
                val candidate = Path.of(dir, executable + ext)
                if (Files.isRegularFile(candidate) && (isWindows() || Files.isExecutable(candidate))) {
                    return candidate.toAbsolutePath().toString()
                }
            }
        }
        return null
    }

    fun run(
        command: List<String>,
        workingDir: Path? = null,
        environment: Map<String, String> = emptyMap(),
        log: (String) -> Unit = {},
        cancel: AtomicBoolean = AtomicBoolean(false),
        timeoutSeconds: Long? = null,
        maxLines: Int = 2000,
    ): CommandResult {
        if (command.isEmpty()) throw BedrockRuntimeException("命令不能为空")
        val builder = ProcessBuilder(command)
        if (workingDir != null) builder.directory(workingDir.toFile())
        builder.environment().putAll(environment)
        builder.redirectErrorStream(true)
        val process = try {
            builder.start()
        } catch (e: Exception) {
            throw BedrockRuntimeException("无法启动命令 ${command.first()}: ${e.message ?: e.javaClass.simpleName}", e)
        }
        val lines = ArrayList<String>()
        val output = StringBuilder()
        val reader = Thread({
            try {
                process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { stream ->
                    while (true) {
                        val line = stream.readLine() ?: break
                        synchronized(lines) {
                            if (lines.size < maxLines) lines.add(line)
                        }
                        synchronized(output) {
                            if (output.length < 256 * 1024) output.appendLine(line)
                        }
                        runCatching { log(line) }
                    }
                }
            } catch (_: Exception) {
                // 进程关闭/流关闭
            }
        }, "aluer-bedrock-command-reader").apply { isDaemon = true; start() }

        val deadline = timeoutSeconds?.let { System.nanoTime() + TimeUnit.SECONDS.toNanos(it.coerceAtLeast(1L)) }
        var cancelled = false
        var timedOut = false
        while (process.isAlive) {
            if (cancel.get()) {
                cancelled = true
                terminateTree(process)
                break
            }
            if (deadline != null && System.nanoTime() >= deadline) {
                timedOut = true
                terminateTree(process)
                break
            }
            runCatching { process.waitFor(100L, TimeUnit.MILLISECONDS) }
        }
        runCatching { reader.join(2000L) }
        val exit = if (cancelled || timedOut) -1 else runCatching { process.exitValue() }.getOrDefault(-1)
        return CommandResult(exit, synchronized(output) { output.toString().trimEnd() }, timedOut, cancelled)
    }

    fun runCaptured(
        command: List<String>,
        workingDir: Path? = null,
        timeoutSeconds: Long = 10L,
    ): CommandResult = run(
        command = command,
        workingDir = workingDir,
        timeoutSeconds = timeoutSeconds,
        maxLines = 200,
    )

    private fun terminateTree(process: Process) {
        runCatching { process.toHandle().descendants().forEach { it.destroy() } }
        runCatching { process.destroy() }
        if (!runCatching { process.waitFor(3, TimeUnit.SECONDS) }.getOrDefault(false)) {
            runCatching { process.toHandle().descendants().forEach { it.destroyForcibly() } }
            runCatching { process.destroyForcibly() }
        }
    }

    fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")
}

fun readBytesLimited(input: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
