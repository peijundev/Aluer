package com.aluer.bedrock.endstone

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
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Endstone Python 运行时供应器。
 *
 * <p>支持三种来源：SYSTEM 探测并校验系统 Python（3.11–3.15、64 位、x86_64 ABI）；
 * MANAGED 下载 astral-sh/python-build-standalone 的固定 CPython 构建并校验摘要；
 * SOURCE_BUILD 使用版本化 CPython 3.12.7 配方在本机编译带共享库的解释器。</p>
 */
class PythonRuntimeProvisioner(
    private val runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    private val cacheDir: Path = AluerPaths.cacheDir().resolve("runtimes").resolve("python"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    private val releaseApiUrl: String = DEFAULT_RELEASE_API_URL,
    private val sourceRecipe: SourceBuildRecipe = CPythonSourceBuildRecipe(downloader, cacheDir),
    private val systemCandidatesProvider: (() -> List<String>)? = null,
) : RuntimeProvisioner {
    override val kind: String = RuntimeKinds.PYTHON
    override val defaultVersion: String = "3.12"

    override fun listSystem(): List<RuntimeCandidate> {
        val candidates = systemCandidatesProvider?.invoke() ?: discoverSystemCommands()
        val seen = LinkedHashSet<String>()
        val results = ArrayList<RuntimeCandidate>()
        for (command in candidates) {
            val resolved = CommandRunner.which(command) ?: if (command.contains('/') && Files.isRegularFile(Path.of(command))) command else null
            if (resolved == null) continue
            val probe = probePython(resolved, RuntimeSources.SYSTEM, managed = false) ?: continue
            if (seen.add(probe.path)) results += probe
        }
        return results.sortedWith(
            compareByDescending<RuntimeCandidate> { it.usable }.thenByDescending { versionSortKey(it.version) },
        )
    }

    override fun listManaged(): List<RuntimeCandidate> = scanManaged()

    override fun recipe(host: HostPlatform): SourceBuildRecipe? = sourceRecipe

    override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate {
        val wanted = version.ifBlank { defaultVersion }
        listManaged().firstOrNull { it.usable && RuntimeProvisioner.versionMatches(it.version, wanted) }?.let { return it }
        if (!context.host.isX64 || (!context.host.isLinux && !context.host.isWindows)) {
            throw BedrockRuntimeException("受管 Python 仅支持 x86_64 Linux / Windows 主机，当前为 ${context.host.label}")
        }
        val locksDir = runtimeStoreRoot.resolve(RuntimeKinds.PYTHON.lowercase()).resolve(".locks")
        Files.createDirectories(locksDir)
        val lockFile = locksDir.resolve("${wanted.replace(Regex("[^A-Za-z0-9._-]"), "_")}-${context.host.os}-${context.host.arch}.lock")
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                listManaged().firstOrNull { it.usable && RuntimeProvisioner.versionMatches(it.version, wanted) }?.let { return it }
                return provisionManagedLocked(wanted, context)
            }
        }
    }

    private fun provisionManagedLocked(wanted: String, context: ProvisionContext): RuntimeCandidate {
        val asset = resolveReleaseAsset(wanted, context.host)
        val installVersion = asset.version
        val installDir = context.runtimeDir(RuntimeKinds.PYTHON, installVersion)
        if (Files.isDirectory(installDir)) {
            findPythonExecutable(installDir)?.let { exe ->
                probePython(exe.toString(), RuntimeSources.MANAGED, managed = true)?.takeIf { it.usable }?.let { return it }
            }
            deleteRecursively(installDir)
        }
        context.progress(5, "下载受管 Python $installVersion（${asset.fileName}）")
        val archive = downloader.download(
            url = asset.url,
            target = cacheDir.resolve(asset.fileName),
            expectedSha256 = asset.sha256,
            expectedSize = asset.size,
            onProgress = { done, total ->
                val pct = if (total > 0) (5 + done * 60 / total).coerceIn(5L, 65L).toInt() else 20
                context.progress(pct, "下载 Python $installVersion（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("下载受管 Python 已取消")
        val staging = installDir.resolveSibling(".staging-python-${System.nanoTime()}")
        try {
            Files.createDirectories(staging)
            context.progress(70, "解压 Python $installVersion")
            SafeArchives.extractTarGz(archive, staging, context.log)
            val stagedExe = findPythonExecutable(staging)
                ?: throw BedrockRuntimeException("解压后的 Python 归档中未找到解释器")
            val extractedRoot = locatePythonRoot(staging, stagedExe)
            Files.createDirectories(installDir.parent)
            if (Files.exists(installDir)) deleteRecursively(installDir)
            Files.move(extractedRoot, installDir, StandardCopyOption.REPLACE_EXISTING)
            Files.writeString(installDir.resolve(".aluer-source"), RuntimeSources.MANAGED + "\n")
            val exe = findPythonExecutable(installDir)
                ?: throw BedrockRuntimeException("安装后的 Python 未找到可执行文件")
            SafeArchives.markExecutable(exe)
            val candidate = probePython(exe.toString(), RuntimeSources.MANAGED, managed = true)
                ?: throw BedrockRuntimeException("安装后的 Python 无法执行版本探测")
            if (!candidate.usable) {
                throw BedrockRuntimeException("受管 Python 校验失败：${candidate.issues.joinToString("；")}")
            }
            context.progress(100, "受管 Python ${candidate.version} 已就绪")
            return candidate
        } catch (e: Exception) {
            runCatching { deleteRecursively(installDir) }
            if (e is BedrockRuntimeException) throw e
            throw BedrockRuntimeException("安装受管 Python 失败：${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            runCatching { deleteRecursively(staging) }
        }
    }

    override fun buildFromSource(context: ProvisionContext): RuntimeCandidate {
        val availability = sourceRecipe.probe(context.host)
        if (!availability.supported) {
            throw BedrockRuntimeException(availability.reason.ifBlank { "当前系统不支持 Python 源码构建" })
        }
        if (!availability.ready) {
            val missing = availability.dependencies.filter { it.required && !it.found }.joinToString("、") { it.name }
            throw BedrockRuntimeException("Python 源码构建缺少依赖：$missing")
        }
        val installDir = context.runtimeDir(RuntimeKinds.PYTHON, sourceRecipe.version)
        val lockFile = runtimeStoreRoot.resolve(RuntimeKinds.PYTHON.lowercase()).resolve(".locks")
            .resolve("source-${sourceRecipe.version}-${context.host.os}-${context.host.arch}.lock")
        Files.createDirectories(lockFile.parent)
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                listManaged().firstOrNull {
                    it.usable && it.source == RuntimeSources.SOURCE_BUILD && RuntimeProvisioner.versionMatches(it.version, sourceRecipe.version)
                }?.let { return it }
                if (Files.isDirectory(installDir)) deleteRecursively(installDir)
                context.progress(5, "准备构建 Python ${sourceRecipe.version}")
                sourceRecipe.build(context, installDir)
                Files.writeString(installDir.resolve(".aluer-source"), RuntimeSources.SOURCE_BUILD + "\n")
                val exe = findPythonExecutable(installDir)
                    ?: throw BedrockRuntimeException("源码构建完成但未找到 Python 可执行文件")
                SafeArchives.markExecutable(exe)
                val candidate = probePython(exe.toString(), RuntimeSources.SOURCE_BUILD, managed = true)
                    ?: throw BedrockRuntimeException("源码构建的 Python 无法执行版本探测")
                if (!candidate.usable) {
                    throw BedrockRuntimeException("源码构建的 Python 校验失败：${candidate.issues.joinToString("；")}")
                }
                context.progress(100, "Python ${candidate.version} 源码构建完成")
                return candidate
            }
        }
    }

    private fun scanManaged(): List<RuntimeCandidate> {
        val root = runtimeStoreRoot.resolve(RuntimeKinds.PYTHON.lowercase())
        if (!Files.isDirectory(root)) return emptyList()
        val results = ArrayList<RuntimeCandidate>()
        runCatching {
            Files.walk(root, 4).use { stream ->
                stream.filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
                    .forEach { versionDir ->
                        val versionParent = versionDir.parent
                        if (versionParent == null || versionParent == root) return@forEach
                        if (!versionDir.fileName.toString().matches(Regex(".*-.*"))) return@forEach
                        val exe = findPythonExecutable(versionDir) ?: return@forEach
                        val markers = runCatching { Files.readString(versionDir.resolve(".aluer-source")) }.getOrDefault("")
                        val source = when {
                            markers.contains(RuntimeSources.SOURCE_BUILD) -> RuntimeSources.SOURCE_BUILD
                            else -> RuntimeSources.MANAGED
                        }
                        probePython(exe.toString(), source, managed = true)?.let { results += it }
                    }
            }
        }
        return results.distinctBy { it.path }.sortedWith(
            compareByDescending<RuntimeCandidate> { it.usable }.thenByDescending { versionSortKey(it.version) },
        )
    }

    private fun probePython(executable: String, source: String, managed: Boolean): RuntimeCandidate? {
        val normalized = runCatching { Path.of(executable).toAbsolutePath().normalize().toString() }.getOrDefault(executable)
        val result = CommandRunner.runCaptured(
            listOf(
                normalized,
                "-c",
                "import json,sys,platform,struct;print(json.dumps({'v':platform.python_version(),'bits':struct.calcsize('P')*8,'machine':platform.machine(),'exec':sys.executable,'impl':platform.python_implementation()}))",
            ),
            timeoutSeconds = 8L,
        )
        if (result.exitCode != 0) return null
        val line = result.output.lineSequence().lastOrNull { it.trim().startsWith("{") }?.trim() ?: return null
        val obj = runCatching { JsonObjectParser.parse(line) }.getOrNull() ?: return null
        val version = obj["v"]?.takeIf { it.isNotBlank() } ?: return null
        val bits = obj["bits"]?.toIntOrNull() ?: 0
        val machine = obj["machine"].orEmpty().lowercase()
        val realExec = obj["exec"]?.takeIf { it.isNotBlank() } ?: normalized
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }
        val major = parts.getOrNull(0) ?: 0
        val minor = parts.getOrNull(1) ?: 0
        val issues = ArrayList<String>()
        if (major != 3 || minor !in 11..15) issues += "需要 Python 3.11–3.15，当前为 $version"
        if (bits != 64) issues += "需要 64 位 Python，当前为 ${if (bits > 0) "${bits} 位" else "未知"}"
        if (!machine.contains("x86_64") && !machine.contains("amd64")) {
            issues += "Endstone wheel 需要 x86_64 ABI，当前 Python 架构为 ${machine.ifBlank { "未知" }}"
        }
        return RuntimeCandidate(
            kind = RuntimeKinds.PYTHON,
            version = version,
            path = normalized,
            source = source,
            managed = managed,
            usable = issues.isEmpty(),
            summary = "Python $version (${bits}-bit · $machine)",
            issues = issues,
        )
    }

    private fun resolveReleaseAsset(wanted: String, host: HostPlatform): ReleaseAsset {
        val minor = parseMinor(wanted) ?: "3.12"
        val triple = when {
            host.isLinux -> "x86_64-unknown-linux-gnu"
            host.isWindows -> "x86_64-pc-windows-msvc"
            else -> throw BedrockRuntimeException("受管 Python 仅支持 Linux / Windows x86_64")
        }
        val fetched = runCatching {
            val root = downloader.fetchJson(releaseApiUrl, timeoutSeconds = 20L) as? JsonObject
                ?: throw BedrockRuntimeException("Python 构建发布信息格式无效")
            val assets = root["assets"] as? JsonArray ?: JsonArray(emptyList())
            for (item in assets) {
                val obj = item as? JsonObject ?: continue
                val name = (obj["name"] as? JsonPrimitive)?.content.orEmpty()
                if (!name.startsWith("cpython-$minor.")) continue
                if (!name.endsWith("-$triple-install_only.tar.gz")) continue
                if (name.contains("stripped") || name.contains("debug")) continue
                val url = (obj["browser_download_url"] as? JsonPrimitive)?.content.orEmpty()
                if (url.isBlank()) continue
                val digest = (obj["digest"] as? JsonPrimitive)?.content.orEmpty().removePrefix("sha256:")
                val size = (obj["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
                val version = Regex("""cpython-(\d+\.\d+\.\d+)""").find(name)?.groupValues?.getOrNull(1) ?: wanted
                return ReleaseAsset(name, url, digest, size, version)
            }
            throw BedrockRuntimeException("发布信息中未找到 Python $minor（$triple）构建")
        }.getOrNull()
        if (fetched != null) return fetched
        // 固定回退构建（2026-12-15，CPython 3.12.16）
        if (!wanted.startsWith("3.12")) {
            throw BedrockRuntimeException("无法解析受管 Python $wanted 的发布资产，且没有对应固定回退构建")
        }
        val fallback = when {
            host.isLinux -> ReleaseAsset(
                fileName = "cpython-3.12.16+20261215-x86_64-unknown-linux-gnu-install_only.tar.gz",
                url = "https://github.com/astral-sh/python-build-standalone/releases/download/20261215/cpython-3.12.16%2B20261215-x86_64-unknown-linux-gnu-install_only.tar.gz",
                sha256 = "bcf13b51a5db1de95ae4e72498c0d46f14dd79a7fee55b58cb7f4166687b9093",
                size = 59846364L,
                version = "3.12.16",
            )
            host.isWindows -> ReleaseAsset(
                fileName = "cpython-3.12.16+20261215-x86_64-pc-windows-msvc-install_only.tar.gz",
                url = "https://github.com/astral-sh/python-build-standalone/releases/download/20261215/cpython-3.12.16%2B20261215-x86_64-pc-windows-msvc-install_only.tar.gz",
                sha256 = "b5bd28026facbca690b9bd546d98e638a1fa9351298de0896f0d31073c4e7a81",
                size = 47572318L,
                version = "3.12.16",
            )
            else -> throw BedrockRuntimeException("受管 Python 仅支持 Linux / Windows x86_64")
        }
        return fallback
    }

    private fun discoverSystemCommands(): List<String> {
        val command = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "python.exe" else "python3"
        val list = ArrayList<String>()
        list += command
        if (!command.contains("exe")) list += "python"
        list += "/usr/bin/python3"
        list += "/usr/local/bin/python3"
        list += "/opt/homebrew/bin/python3"
        val home = System.getProperty("user.home").orEmpty()
        if (home.isNotBlank()) {
            list += "$home/.pyenv/shims/python3"
            list += "$home/miniconda3/bin/python3"
            list += "$home/anaconda3/bin/python3"
        }
        return list
    }

    private fun findPythonExecutable(root: Path): Path? {
        val candidates = listOf(
            root.resolve("bin").resolve("python3"),
            root.resolve("bin").resolve("python"),
            root.resolve("python.exe"),
            root.resolve("python3.exe"),
            root.resolve("Scripts").resolve("python.exe"),
        )
        candidates.firstOrNull { Files.isRegularFile(it) }?.let { return it }
        var found: Path? = null
        runCatching {
            Files.walk(root, 5).use { stream ->
                found = stream.filter { Files.isRegularFile(it) }
                    .filter { it.fileName.toString() in setOf("python3", "python", "python.exe") }
                    .findFirst().orElse(null)
            }
        }
        return found
    }

    private fun locatePythonRoot(staging: Path, exe: Path): Path {
        val normalizedExe = exe.toAbsolutePath().normalize()
        val candidates = ArrayList<Path>()
        candidates.add(staging)
        runCatching {
            Files.walk(staging, 2).use { stream ->
                stream.filter { Files.isDirectory(it) }.forEach { candidates.add(it) }
            }
        }
        return candidates.firstOrNull { dir ->
            listOf(
                dir.resolve("python.exe"),
                dir.resolve("python3.exe"),
                dir.resolve("Scripts").resolve("python.exe"),
                dir.resolve("bin").resolve("python3"),
                dir.resolve("bin").resolve("python"),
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

    private data class ReleaseAsset(
        val fileName: String,
        val url: String,
        val sha256: String,
        val size: Long,
        val version: String,
    )

    private object JsonObjectParser {
        fun parse(line: String): Map<String, String> {
            val element = kotlinx.serialization.json.Json.parseToJsonElement(line) as? JsonObject ?: return emptyMap()
            return element.mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() }
        }
    }

    companion object {
        const val DEFAULT_RELEASE_API_URL = "https://api.github.com/repos/astral-sh/python-build-standalone/releases/latest"
    }
}

/** CPython 3.12.7 源码构建配方（Linux、POSIX 工具链）。 */
class CPythonSourceBuildRecipe(
    private val downloader: BedrockDownloader,
    private val cacheDir: Path,
) : SourceBuildRecipe {
    override val label: String = "从源码构建 CPython 3.12"
    override val description: String = "下载并校验 Python 3.12.7 官方源码包，配置 --enable-shared 后编译安装到 Aluer 运行时目录。"
    override val version: String = "3.12.7"

    override fun probe(host: HostPlatform): RecipeAvailability {
        if (!host.isLinux || !host.isX64) {
            return RecipeAvailability(false, "CPython 源码构建配方仅支持 x86_64 Linux（其他平台请使用系统或托管运行时）")
        }
        val dependencies = listOf(
            compilerDependency(),
            toolDependency("make", "编译需要 GNU make"),
            headerDependency("zlib", listOf("/usr/include/zlib.h", "/usr/local/include/zlib.h"), "安装 zlib 开发包（例如 zlib1g-dev）"),
            headerDependency("OpenSSL", listOf("/usr/include/openssl/ssl.h", "/usr/local/include/openssl/ssl.h"), "安装 OpenSSL 开发包（例如 libssl-dev）"),
            headerDependency("libffi", listOf("/usr/include/ffi.h", "/usr/include/x86_64-linux-gnu/ffi.h", "/usr/local/include/ffi.h"), "安装 libffi 开发包（例如 libffi-dev）"),
        )
        return RecipeAvailability(true, "", dependencies)
    }

    override fun build(context: ProvisionContext, installDir: Path): Path {
        val staging = cacheDir.resolve("build-cpython-$version-${System.nanoTime()}")
        val archive = downloader.download(
            url = SOURCE_URL,
            target = cacheDir.resolve(SOURCE_FILE),
            expectedMd5 = SOURCE_MD5,
            expectedSize = SOURCE_SIZE,
            onProgress = { done, total ->
                val pct = if (total > 0) (5 + done * 15 / total).coerceIn(5L, 20L).toInt() else 10
                context.progress(pct, "下载 CPython $version 源码（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        try {
            Files.createDirectories(staging)
            context.progress(22, "解压 CPython $version 源码")
            SafeArchives.extractTarGz(archive, staging, context.log)
            val sourceRoot = Files.list(staging).use { stream ->
                stream.filter { Files.isDirectory(it) && it.fileName.toString().startsWith("Python-") }
                    .findFirst().orElse(null)
            } ?: throw BedrockRuntimeException("CPython 源码包中未找到源码目录")
            Files.createDirectories(installDir.parent)
            val prefix = installDir.toAbsolutePath().normalize().toString()
            context.progress(28, "配置 CPython $version")
            val configure = CommandRunner.run(
                command = listOf(
                    "./configure",
                    "--prefix=$prefix",
                    "--enable-shared",
                    "--with-ensurepip=install",
                    "LDFLAGS=-Wl,-rpath,$prefix/lib",
                ),
                workingDir = sourceRoot,
                log = context.log,
                cancel = context.cancel,
                timeoutSeconds = 600L,
            )
            if (context.cancel.get()) throw BedrockRuntimeException("Python 源码构建已取消")
            if (configure.exitCode != 0) {
                if (configure.timedOut) throw BedrockRuntimeException("CPython configure 超时")
                throw BedrockRuntimeException("CPython configure 失败（exit=${configure.exitCode}）: ${configure.output.takeLast(500)}")
            }
            val jobs = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            context.progress(35, "编译 CPython $version（make -j$jobs）")
            val make = CommandRunner.run(
                command = listOf("make", "-j$jobs"),
                workingDir = sourceRoot,
                log = context.log,
                cancel = context.cancel,
            )
            if (context.cancel.get()) throw BedrockRuntimeException("Python 源码构建已取消")
            if (make.exitCode != 0) {
                throw BedrockRuntimeException("CPython 编译失败（exit=${make.exitCode}）: ${make.output.takeLast(500)}")
            }
            context.progress(90, "安装 CPython $version")
            val install = CommandRunner.run(
                command = listOf("make", "install"),
                workingDir = sourceRoot,
                log = context.log,
                cancel = context.cancel,
                timeoutSeconds = 600L,
            )
            if (install.exitCode != 0) {
                throw BedrockRuntimeException("CPython 安装失败（exit=${install.exitCode}）: ${install.output.takeLast(500)}")
            }
            val exe = installDir.resolve("bin/python3")
            if (!Files.isRegularFile(exe)) {
                throw BedrockRuntimeException("CPython 安装后未找到 $exe")
            }
            SafeArchives.markExecutable(exe)
            return exe
        } catch (e: Exception) {
            runCatching {
                if (Files.exists(installDir)) {
                    Files.walk(installDir).use { stream ->
                        stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
                    }
                }
            }
            throw e
        } finally {
            runCatching {
                if (Files.exists(staging)) {
                    Files.walk(staging).use { stream ->
                        stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
                    }
                }
            }
        }
    }

    private fun compilerDependency(): BuildDependency {
        val cc = CommandRunner.which("cc") ?: CommandRunner.which("gcc")
        val version = cc?.let { runCatching { CommandRunner.runCaptured(listOf(it, "--version"), timeoutSeconds = 5L).output.lineSequence().firstOrNull() }.getOrNull() }.orEmpty()
        return BuildDependency("C 编译器 (cc/gcc)", required = true, found = cc != null, hint = "安装 gcc 或 clang", version = version)
    }

    private fun toolDependency(name: String, hint: String): BuildDependency {
        val path = CommandRunner.which(name)
        val version = path?.let { runCatching { CommandRunner.runCaptured(listOf(it, "--version"), timeoutSeconds = 5L).output.lineSequence().firstOrNull() }.getOrNull() }.orEmpty()
        return BuildDependency(name, required = true, found = path != null, hint = hint, version = version)
    }

    private fun headerDependency(name: String, paths: List<String>, hint: String): BuildDependency {
        val found = paths.any { Files.isRegularFile(Path.of(it)) }
        return BuildDependency("$name 开发头文件", required = true, found = found, hint = hint)
    }

    companion object {
        const val SOURCE_URL = "https://www.python.org/ftp/python/3.12.7/Python-3.12.7.tgz"
        const val SOURCE_FILE = "Python-3.12.7.tgz"
        const val SOURCE_MD5 = "5d0c0e4c6a022a87165a9addcd869109"
        const val SOURCE_SIZE = 27016272L
    }
}
