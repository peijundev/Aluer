package com.aluer.bedrock.pocketmine

import com.aluer.bedrock.common.BedrockDownloader
import com.aluer.bedrock.common.BedrockRuntimeException
import com.aluer.bedrock.common.BuildDependency
import com.aluer.bedrock.common.CommandRunner
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RecipeAvailability
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.bedrock.common.SafeArchives
import com.aluer.bedrock.common.SourceBuildRecipe
import com.aluer.paths.AluerPaths
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * PocketMine-MP 专用 PHP 运行时供应器。
 *
 * <p>普通系统 PHP 通常缺少 PocketMine 要求的 pmmpthread / chunkutils2 / leveldb 等扩展，
 * 因此必须探测完整扩展集合后才会判定“可用”；托管来源使用 PMMP PHP-Binaries 构建；
 * 源码构建按固定提交的 PHP-Binaries compile.sh 配方编译 PHP 8.2 及其专用扩展。</p>
 */
class PhpRuntimeProvisioner(
    private val runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    private val cacheDir: Path = AluerPaths.cacheDir().resolve("runtimes").resolve("php"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    private val releaseApiBase: String = DEFAULT_RELEASE_API_BASE,
    private val sourceRecipe: SourceBuildRecipe = PocketMinePhpSourceBuildRecipe(downloader, cacheDir),
    private val systemCandidatesProvider: (() -> List<String>)? = null,
) : RuntimeProvisioner {
    override val kind: String = RuntimeKinds.PHP
    override val defaultVersion: String = "8.2"

    override fun listSystem(): List<RuntimeCandidate> {
        val candidates = systemCandidatesProvider?.invoke() ?: discoverSystemCommands()
        val seen = LinkedHashSet<String>()
        val results = ArrayList<RuntimeCandidate>()
        for (command in candidates) {
            val resolved = CommandRunner.which(command) ?: if (command.contains('/') && Files.isRegularFile(Path.of(command))) command else null
            if (resolved == null) continue
            val probe = probePhp(resolved, RuntimeSources.SYSTEM, managed = false) ?: continue
            if (seen.add(probe.path)) results += probe
        }
        return results.sortedWith(
            compareByDescending<RuntimeCandidate> { it.usable }.thenByDescending { versionSortKey(it.version) },
        )
    }

    override fun listManaged(): List<RuntimeCandidate> {
        val root = runtimeStoreRoot.resolve(RuntimeKinds.PHP.lowercase())
        if (!Files.isDirectory(root)) return emptyList()
        val results = ArrayList<RuntimeCandidate>()
        runCatching {
            Files.walk(root, 4).use { stream ->
                stream.filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
                    .forEach { dir ->
                        val parent = dir.parent
                        if (parent == null || parent == root) return@forEach
                        if (!dir.fileName.toString().matches(Regex(".*-.*"))) return@forEach
                        val exe = findPhpExecutable(dir) ?: return@forEach
                        val marker = runCatching { Files.readString(dir.resolve(".aluer-source")) }.getOrDefault("")
                        val source = if (marker.contains(RuntimeSources.SOURCE_BUILD)) RuntimeSources.SOURCE_BUILD else RuntimeSources.MANAGED
                        probePhp(exe.toString(), source, managed = true)?.let { results += it }
                    }
            }
        }
        return results.distinctBy { it.path }.sortedWith(
            compareByDescending<RuntimeCandidate> { it.usable }.thenByDescending { versionSortKey(it.version) },
        )
    }

    override fun recipe(host: HostPlatform): SourceBuildRecipe = sourceRecipe

    override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate {
        val wanted = version.ifBlank { defaultVersion }
        listManaged().firstOrNull { it.usable && RuntimeProvisioner.versionMatches(it.version, wanted) && it.source == RuntimeSources.MANAGED }
            ?.let { return it }
        if (!context.host.isX64 || (!context.host.isLinux && !context.host.isWindows)) {
            throw BedrockRuntimeException("PocketMine PHP 受管构建仅支持 x86_64 Linux / Windows，当前为 ${context.host.label}")
        }
        val minor = parseMinor(wanted) ?: defaultVersion
        if (minor !in SUPPORTED_MINORS) {
            throw BedrockRuntimeException("PocketMine PHP 仅支持 ${SUPPORTED_MINORS.joinToString("、")}，收到 $wanted")
        }
        val locksDir = runtimeStoreRoot.resolve(RuntimeKinds.PHP.lowercase()).resolve(".locks")
        Files.createDirectories(locksDir)
        val lockFile = locksDir.resolve("$minor-${context.host.os}-${context.host.arch}.lock")
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                listManaged().firstOrNull {
                    it.usable && RuntimeProvisioner.versionMatches(it.version, minor) && it.source == RuntimeSources.MANAGED
                }?.let { return it }
                return provisionManagedLocked(minor, context)
            }
        }
    }

    private fun provisionManagedLocked(minor: String, context: ProvisionContext): RuntimeCandidate {
        val asset = resolveReleaseAsset(minor, context.host)
        val installDir = context.runtimeDir(RuntimeKinds.PHP, minor)
        if (Files.isDirectory(installDir)) {
            findPhpExecutable(installDir)?.let { exe ->
                probePhp(exe.toString(), RuntimeSources.MANAGED, managed = true)?.takeIf { it.usable }?.let { return it }
            }
            deleteRecursively(installDir)
        }
        context.progress(5, "下载 PMMP PHP $minor（${asset.fileName}）")
        val archive = downloader.download(
            url = asset.url,
            target = cacheDir.resolve(asset.fileName),
            expectedSha256 = asset.sha256,
            expectedSize = asset.size,
            onProgress = { done, total ->
                val pct = if (total > 0) (5 + done * 60 / total).coerceIn(5L, 65L).toInt() else 20
                context.progress(pct, "下载 PMMP PHP $minor（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("下载 PHP 已取消")
        val staging = installDir.resolveSibling(".staging-php-${System.nanoTime()}")
        try {
            Files.createDirectories(staging)
            context.progress(70, "解压 PMMP PHP $minor")
            if (asset.fileName.endsWith(".zip", ignoreCase = true)) {
                SafeArchives.extractZip(archive, staging, context.log)
            } else {
                SafeArchives.extractTarGz(archive, staging, context.log)
            }
            val exe = findPhpExecutable(staging)
                ?: throw BedrockRuntimeException("PMMP PHP 归档中未找到 php 可执行文件")
            val extractedRoot = locatePhpRoot(staging, exe)
            Files.createDirectories(installDir.parent)
            if (Files.exists(installDir)) deleteRecursively(installDir)
            Files.move(extractedRoot, installDir, StandardCopyOption.REPLACE_EXISTING)
            Files.writeString(installDir.resolve(".aluer-source"), RuntimeSources.MANAGED + "\n")
            val installedExe = findPhpExecutable(installDir)
                ?: throw BedrockRuntimeException("安装后的 PHP 未找到可执行文件")
            SafeArchives.markExecutable(installedExe)
            val candidate = probePhp(installedExe.toString(), RuntimeSources.MANAGED, managed = true)
                ?: throw BedrockRuntimeException("安装后的 PHP 无法执行探测")
            if (!candidate.usable) {
                throw BedrockRuntimeException("PMMP PHP 校验失败：${candidate.issues.joinToString("；")}")
            }
            context.progress(100, "PMMP PHP ${candidate.version} 已就绪")
            return candidate
        } catch (e: Exception) {
            runCatching { deleteRecursively(installDir) }
            if (e is BedrockRuntimeException) throw e
            throw BedrockRuntimeException("安装 PMMP PHP 失败：${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            runCatching { deleteRecursively(staging) }
        }
    }

    override fun buildFromSource(context: ProvisionContext): RuntimeCandidate {
        val availability = sourceRecipe.probe(context.host)
        if (!availability.supported) {
            throw BedrockRuntimeException(availability.reason.ifBlank { "当前系统不支持 PHP 源码构建" })
        }
        if (!availability.ready) {
            val missing = availability.dependencies.filter { it.required && !it.found }.joinToString("、") { it.name }
            throw BedrockRuntimeException("PHP 源码构建缺少依赖：$missing")
        }
        val installDir = context.runtimeDir(RuntimeKinds.PHP, "8.2")
        val lockFile = runtimeStoreRoot.resolve(RuntimeKinds.PHP.lowercase()).resolve(".locks")
            .resolve("source-8.2-${context.host.os}-${context.host.arch}.lock")
        Files.createDirectories(lockFile.parent)
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                listManaged().firstOrNull {
                    it.usable && it.source == RuntimeSources.SOURCE_BUILD && RuntimeProvisioner.versionMatches(it.version, "8.2")
                }?.let { return it }
                if (Files.isDirectory(installDir)) deleteRecursively(installDir)
                context.progress(5, "准备按固定配方构建 PocketMine PHP 8.2")
                sourceRecipe.build(context, installDir)
                Files.writeString(installDir.resolve(".aluer-source"), RuntimeSources.SOURCE_BUILD + "\n")
                val exe = findPhpExecutable(installDir)
                    ?: throw BedrockRuntimeException("PHP 源码构建完成但未找到 php 可执行文件")
                SafeArchives.markExecutable(exe)
                val candidate = probePhp(exe.toString(), RuntimeSources.SOURCE_BUILD, managed = true)
                    ?: throw BedrockRuntimeException("源码构建的 PHP 无法执行探测")
                if (!candidate.usable) {
                    throw BedrockRuntimeException("源码构建的 PHP 缺少 PocketMine 必需扩展：${candidate.issues.joinToString("；")}")
                }
                context.progress(100, "PocketMine PHP ${candidate.version} 源码构建完成")
                return candidate
            }
        }
    }

    private fun probePhp(executable: String, source: String, managed: Boolean): RuntimeCandidate? {
        val normalized = runCatching { Path.of(executable).toAbsolutePath().normalize().toString() }.getOrDefault(executable)
        val script = """echo json_encode(["v"=>PHP_VERSION,"bits"=>PHP_INT_SIZE*8,"ext"=>get_loaded_extensions(),"m"=>php_uname("m")]);"""
        val result = CommandRunner.runCaptured(listOf(normalized, "-r", script), timeoutSeconds = 10L)
        if (result.exitCode != 0) return null
        val line = result.output.lineSequence().lastOrNull { it.trim().startsWith("{") }?.trim() ?: return null
        val obj = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return null
        val version = (obj["v"] as? JsonPrimitive)?.content ?: return null
        val bits = (obj["bits"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        val machine = (obj["m"] as? JsonPrimitive)?.content.orEmpty().lowercase()
        val extensions = (obj["ext"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.lowercase() }?.toSet().orEmpty()
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }
        val major = parts.getOrNull(0) ?: 0
        val minor = parts.getOrNull(1) ?: 0
        val issues = ArrayList<String>()
        if (major != 8 || minor !in 1..4) issues += "需要 PHP 8.1–8.4，当前为 $version"
        if (bits != 64) issues += "需要 64 位 PHP，当前为 ${if (bits > 0) "${bits} 位" else "未知"}"
        val missing = REQUIRED_EXTENSIONS.filter { it !in extensions }
        if (missing.isNotEmpty()) {
            issues += "缺少 PocketMine 必需扩展：${missing.joinToString("、")}"
        }
        return RuntimeCandidate(
            kind = RuntimeKinds.PHP,
            version = version,
            path = normalized,
            source = source,
            managed = managed,
            usable = issues.isEmpty(),
            summary = "PHP $version (${bits}-bit · $machine · ${extensions.size} 扩展)",
            issues = issues,
        )
    }

    private fun resolveReleaseAsset(minor: String, host: HostPlatform): PhpReleaseAsset {
        val fileName = when {
            host.isLinux -> "PHP-$minor-Linux-x86_64-PM5.tar.gz"
            host.isWindows -> "PHP-$minor-Windows-x64-PM5.zip"
            else -> throw BedrockRuntimeException("PMMP PHP 受管构建仅支持 Linux / Windows x86_64")
        }
        val tag = "pm5-php-$minor-latest"
        val apiUrl = "$releaseApiBase/$tag"
        val fetched = runCatching {
            val root = downloader.fetchJson(apiUrl, timeoutSeconds = 20L) as? JsonObject
                ?: throw BedrockRuntimeException("PMMP PHP 发布信息格式无效")
            val assets = root["assets"] as? JsonArray ?: JsonArray(emptyList())
            for (item in assets) {
                val obj = item as? JsonObject ?: continue
                val name = (obj["name"] as? JsonPrimitive)?.content.orEmpty()
                if (name != fileName) continue
                val url = (obj["browser_download_url"] as? JsonPrimitive)?.content.orEmpty()
                if (url.isBlank()) continue
                val digest = (obj["digest"] as? JsonPrimitive)?.content.orEmpty().removePrefix("sha256:")
                val size = (obj["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
                return PhpReleaseAsset(fileName, url, digest, size)
            }
            throw BedrockRuntimeException("发布信息中未找到 $fileName")
        }.getOrNull()
        if (fetched != null) return fetched
        if (minor == "8.2") {
            return when {
                host.isLinux -> PhpReleaseAsset(
                    fileName = "PHP-8.2-Linux-x86_64-PM5.tar.gz",
                    url = "https://github.com/pmmp/PHP-Binaries/releases/download/pm5-php-8.2-latest/PHP-8.2-Linux-x86_64-PM5.tar.gz",
                    sha256 = "000fc605878d24be3d6faa6991c0d3a39ae90a0f9ff24d9f4e4722ef823082fc",
                    size = 12270982L,
                )
                host.isWindows -> PhpReleaseAsset(
                    fileName = "PHP-8.2-Windows-x64-PM5.zip",
                    url = "https://github.com/pmmp/PHP-Binaries/releases/download/pm5-php-8.2-latest/PHP-8.2-Windows-x64-PM5.zip",
                    sha256 = "c9ca8505da43977d431267ffa782a7b5b077fca068ae2a9da81271c62ef18ba9",
                    size = 11734193L,
                )
                else -> throw BedrockRuntimeException("PMMP PHP 受管构建仅支持 Linux / Windows x86_64")
            }
        }
        throw BedrockRuntimeException("无法解析 PMMP PHP $minor 的发布资产")
    }

    private fun findPhpExecutable(root: Path): Path? {
        listOf(
            root.resolve("bin").resolve("php"),
            root.resolve("bin").resolve("php.exe"),
            root.resolve("php").resolve("php.exe"),
            root.resolve("php.exe"),
        ).firstOrNull { Files.isRegularFile(it) }?.let { return it }
        var found: Path? = null
        runCatching {
            Files.walk(root, 5).use { stream ->
                found = stream.filter { Files.isRegularFile(it) && it.fileName.toString() in setOf("php", "php.exe") }.findFirst().orElse(null)
            }
        }
        return found
    }

    private fun discoverSystemCommands(): List<String> {
        val cmd = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "php.exe" else "php"
        return listOf(cmd, "php", "/usr/bin/php", "/usr/local/bin/php", "/opt/homebrew/bin/php")
    }

    private fun locatePhpRoot(staging: Path, exe: Path): Path {
        val normalizedExe = exe.toAbsolutePath().normalize()
        val candidates = ArrayList<Path>()
        candidates.add(staging)
        runCatching {
            Files.walk(staging, 3).use { stream ->
                stream.filter { Files.isDirectory(it) }.forEach { candidates.add(it) }
            }
        }
        return candidates.firstOrNull { dir ->
            listOf(
                dir.resolve("php.exe"),
                dir.resolve("bin").resolve("php"),
                dir.resolve("bin").resolve("php.exe"),
            ).any { candidate -> Files.isRegularFile(candidate) && candidate.toAbsolutePath().normalize() == normalizedExe }
        } ?: staging
    }

    private fun parseMinor(version: String): String? {
        val match = Regex("""(\d+)\.(\d+)""").find(version) ?: return null
        return "${match.groupValues[1]}.${match.groupValues[2]}"
    }

    private fun versionSortKey(version: String): Long {
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }.take(3)
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        val patch = parts.getOrElse(2) { 0 }
        return major * 1_000_000L + minor * 1_000L + patch
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private data class PhpReleaseAsset(val fileName: String, val url: String, val sha256: String, val size: Long)

    companion object {
        const val DEFAULT_RELEASE_API_BASE = "https://api.github.com/repos/pmmp/PHP-Binaries/releases/tags"
        val SUPPORTED_MINORS = listOf("8.1", "8.2", "8.3", "8.4")
        val REQUIRED_EXTENSIONS = listOf(
            "pmmpthread", "chunkutils2", "encoding", "leveldb", "libdeflate",
            "igbinary", "morton", "yaml", "openssl", "curl", "zlib", "sockets",
            "pcntl", "posix", "ctype", "mbstring", "json",
        )
    }
}

/**
 * PocketMine PHP 8.2 源码构建配方：使用 PMMP PHP-Binaries 固定提交的 compile.sh 编译 PHP 与专用扩展。
 *
 * <p>脚本来源与 SHA-256 固定在 Aluer 代码中；下载后先校验摘要再执行，不接受用户提供脚本。</p>
 */
class PocketMinePhpSourceBuildRecipe(
    private val downloader: BedrockDownloader,
    private val cacheDir: Path,
) : SourceBuildRecipe {
    override val label: String = "从源码构建 PocketMine PHP 8.2"
    override val description: String = "使用 PMMP PHP-Binaries 固定提交（3296ff36）的编译脚本构建 PHP 8.2 与 pmmpthread/chunkutils2/leveldb 等专用扩展；耗时较长且需要完整 C/C++ 工具链。"
    override val version: String = "8.2"

    override fun probe(host: HostPlatform): RecipeAvailability {
        if (!host.isLinux || !host.isX64) {
            return RecipeAvailability(false, "PocketMine PHP 源码构建配方当前仅支持 x86_64 Linux（其他平台请使用系统或托管 PHP）")
        }
        val tools = listOf(
            "make" to "安装 build-essential 或 make",
            "gcc" to "安装 gcc",
            "g++" to "安装 g++",
            "autoconf" to "安装 autoconf",
            "automake" to "安装 automake",
            "m4" to "安装 m4",
            "bison" to "安装 bison",
            "re2c" to "安装 re2c",
            "git" to "安装 git",
            "cmake" to "安装 cmake",
            "pkg-config" to "安装 pkg-config",
            "libtool" to "安装 libtool / libtool-bin",
        )
        val deps = tools.map { (tool, hint) ->
            val path = CommandRunner.which(tool)
            BuildDependency(tool, required = true, found = path != null, hint = hint)
        } + BuildDependency(
            "curl 或 wget",
            required = true,
            found = CommandRunner.which("curl") != null || CommandRunner.which("wget") != null,
            hint = "安装 curl 或 wget（编译脚本用于下载依赖源码）",
        )
        return RecipeAvailability(true, "", deps)
    }

    override fun build(context: ProvisionContext, installDir: Path): Path {
        val workDir = cacheDir.resolve("build-php-$version-${System.nanoTime()}")
        val scriptFile = cacheDir.resolve("pmmp-php-binaries-$COMPILE_SCRIPT_COMMIT-compile.sh")
        val script = downloader.download(
            url = COMPILE_SCRIPT_URL,
            target = scriptFile,
            expectedSha256 = COMPILE_SCRIPT_SHA256,
            cancel = context.cancel,
            log = context.log,
            headers = mapOf("Accept" to "application/vnd.github.raw"),
        )
        try {
            Files.createDirectories(workDir)
            val executableScript = workDir.resolve("compile.sh")
            Files.copy(script, executableScript, StandardCopyOption.REPLACE_EXISTING)
            val jobs = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            context.progress(8, "启动 PocketMine PHP 源码构建（compile.sh -P5 -t linux64 -j$jobs）")
            val result = CommandRunner.run(
                command = listOf(
                    "bash",
                    executableScript.toString(),
                    "-P5",
                    "-t",
                    "linux64",
                    "-j",
                    jobs.toString(),
                    "-c",
                    cacheDir.resolve("php-build-cache").toString(),
                ),
                workingDir = workDir,
                log = context.log,
                cancel = context.cancel,
                timeoutSeconds = 5400L,
            )
            if (context.cancel.get()) throw BedrockRuntimeException("PHP 源码构建已取消")
            if (result.exitCode != 0) {
                val installLog = runCatching { Files.readString(workDir.resolve("install.log")) }.getOrDefault("")
                val tail = installLog.takeLast(700).ifBlank { result.output.takeLast(700) }
                throw BedrockRuntimeException("PMMP PHP 源码构建失败（exit=${result.exitCode}）: $tail")
            }
            val builtDir = workDir.resolve("bin").resolve("php7")
            if (!Files.isDirectory(builtDir.resolve("bin"))) {
                throw BedrockRuntimeException("PMPP PHP 构建完成但未找到 $builtDir/bin")
            }
            Files.createDirectories(installDir.parent)
            if (Files.exists(installDir)) {
                Files.walk(installDir).use { stream ->
                    stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
                }
            }
            Files.move(builtDir, installDir, StandardCopyOption.REPLACE_EXISTING)
            val builtExe = installDir.resolve("bin").resolve("php")
            if (!Files.isRegularFile(builtExe)) {
                throw BedrockRuntimeException("PMPP PHP 构建产物已安装但未找到 $builtExe")
            }
            context.log("PHP 源码构建产物已安装到 $installDir")
            return builtExe
        } finally {
            runCatching {
                if (Files.exists(workDir)) {
                    Files.walk(workDir).use { stream ->
                        stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
                    }
                }
            }
        }
    }

    companion object {
        const val COMPILE_SCRIPT_COMMIT = "3296ff36d9957b97733d71d2774fd6747d04c994"
        const val COMPILE_SCRIPT_URL =
            "https://api.github.com/repos/pmmp/PHP-Binaries/contents/compile.sh?ref=$COMPILE_SCRIPT_COMMIT"
        const val COMPILE_SCRIPT_SHA256 = "91f1524cc410752abf2223f8e7c9e5c2139b20f932b58d734e70a665c8536803"
    }
}
