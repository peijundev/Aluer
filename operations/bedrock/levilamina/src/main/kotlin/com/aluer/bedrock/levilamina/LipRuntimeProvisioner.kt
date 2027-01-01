package com.aluer.bedrock.levilamina

import com.aluer.bedrock.common.BedrockDownloader
import com.aluer.bedrock.common.BedrockRuntimeException
import com.aluer.bedrock.common.CommandRunner
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.ProvisionContext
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

/** LeviLamina 依赖的 lip 工具链供应器（系统定位或受管下载；不提供源码构建）。 */
class LipRuntimeProvisioner(
    private val runtimeStoreRoot: Path = ProvisionContext.defaultRuntimesRoot(),
    private val cacheDir: Path = AluerPaths.cacheDir().resolve("runtimes").resolve("lip"),
    private val downloader: BedrockDownloader = BedrockDownloader(),
    private val releaseApiUrl: String = DEFAULT_RELEASE_API_URL,
    private val systemCandidatesProvider: (() -> List<String>)? = null,
) : RuntimeProvisioner {
    override val kind: String = RuntimeKinds.LIP
    override val defaultVersion: String = "0.50.0"

    override fun listSystem(): List<RuntimeCandidate> {
        val candidates = systemCandidatesProvider?.invoke() ?: listOf("lip", "lip.exe", "/usr/local/bin/lip", "/usr/bin/lip")
        val results = ArrayList<RuntimeCandidate>()
        val seen = LinkedHashSet<String>()
        for (command in candidates) {
            val resolved = CommandRunner.which(command) ?: if (command.contains('/') && Files.isRegularFile(Path.of(command))) command else null
            if (resolved == null) continue
            probeLip(resolved, RuntimeSources.SYSTEM, managed = false)?.let { if (seen.add(it.path)) results += it }
        }
        return results.sortedWith(compareByDescending<RuntimeCandidate> { it.usable }.thenBy { it.path })
    }

    override fun listManaged(): List<RuntimeCandidate> {
        val root = runtimeStoreRoot.resolve(RuntimeKinds.LIP.lowercase())
        if (!Files.isDirectory(root)) return emptyList()
        val results = ArrayList<RuntimeCandidate>()
        runCatching {
            Files.walk(root, 4).use { stream ->
                stream.filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
                    .forEach { dir ->
                        val parent = dir.parent
                        if (parent == null || parent == root) return@forEach
                        if (!dir.fileName.toString().matches(Regex(".*-.*"))) return@forEach
                        val exe = findLipExecutable(dir) ?: return@forEach
                        probeLip(exe.toString(), RuntimeSources.MANAGED, managed = true)?.let { results += it }
                    }
            }
        }
        return results.distinctBy { it.path }.sortedWith(compareByDescending<RuntimeCandidate> { it.usable }.thenBy { it.path })
    }

    override fun recipe(host: HostPlatform): SourceBuildRecipe? = null

    override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate {
        val wanted = version.ifBlank { defaultVersion }
        listManaged().firstOrNull { it.usable && RuntimeProvisioner.versionMatches(it.version, wanted) }?.let { return it }
        if (!context.host.isX64 || (!context.host.isLinux && !context.host.isWindows)) {
            throw BedrockRuntimeException("lip 受管构建仅支持 x86_64 Linux / Windows，当前为 ${context.host.label}")
        }
        val minor = parseVersion(wanted)
        val locksDir = runtimeStoreRoot.resolve(RuntimeKinds.LIP.lowercase()).resolve(".locks")
        Files.createDirectories(locksDir)
        val lockFile = locksDir.resolve("$minor-${context.host.os}-${context.host.arch}.lock")
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                listManaged().firstOrNull { it.usable && RuntimeProvisioner.versionMatches(it.version, minor) }?.let { return it }
                return provisionLocked(minor, context)
            }
        }
    }

    private fun provisionLocked(version: String, context: ProvisionContext): RuntimeCandidate {
        val asset = resolveAsset(version, context.host)
        val installDir = context.runtimeDir(RuntimeKinds.LIP, version)
        if (Files.isDirectory(installDir)) {
            findLipExecutable(installDir)?.let { exe ->
                probeLip(exe.toString(), RuntimeSources.MANAGED, managed = true)?.takeIf { it.usable }?.let { return it }
            }
            deleteRecursively(installDir)
        }
        context.progress(5, "下载 lip $version（${asset.fileName}）")
        val archive = downloader.download(
            url = asset.url,
            target = cacheDir.resolve(asset.fileName),
            expectedSha256 = asset.sha256,
            expectedSize = asset.size,
            onProgress = { done, total ->
                val pct = if (total > 0) (5 + done * 60 / total).coerceIn(5L, 65L).toInt() else 20
                context.progress(pct, "下载 lip $version")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("下载 lip 已取消")
        val staging = installDir.resolveSibling(".staging-lip-${System.nanoTime()}")
        try {
            Files.createDirectories(staging)
            context.progress(70, "解压 lip $version")
            if (asset.fileName.endsWith(".zip", ignoreCase = true)) {
                SafeArchives.extractZip(archive, staging, context.log)
            } else {
                SafeArchives.extractTarXz(archive, staging, context.log)
            }
            val exe = findLipExecutable(staging)
                ?: throw BedrockRuntimeException("lip 归档中未找到可执行文件")
            val extractedRoot = if (exe.parent == staging) staging else (exe.parent ?: staging)
            Files.createDirectories(installDir.parent)
            if (Files.exists(installDir)) deleteRecursively(installDir)
            Files.move(extractedRoot, installDir, StandardCopyOption.REPLACE_EXISTING)
            val installed = findLipExecutable(installDir)
                ?: throw BedrockRuntimeException("安装后的 lip 未找到可执行文件")
            SafeArchives.markExecutable(installed)
            Files.writeString(installDir.resolve(".aluer-source"), RuntimeSources.MANAGED + "\n")
            val candidate = probeLip(installed.toString(), RuntimeSources.MANAGED, managed = true)
                ?: throw BedrockRuntimeException("安装后的 lip 无法执行 --version")
            if (!candidate.usable) throw BedrockRuntimeException("托管 lip 校验失败")
            context.progress(100, "lip ${candidate.version} 已就绪")
            return candidate
        } catch (e: Exception) {
            runCatching { deleteRecursively(installDir) }
            if (e is BedrockRuntimeException) throw e
            throw BedrockRuntimeException("安装 lip 失败：${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            runCatching { deleteRecursively(staging) }
        }
    }

    override fun buildFromSource(context: ProvisionContext): RuntimeCandidate =
        throw BedrockRuntimeException("lip 不提供源码构建配方；请使用系统 lip 或受管下载")

    private fun probeLip(executable: String, source: String, managed: Boolean): RuntimeCandidate? {
        val normalized = runCatching { Path.of(executable).toAbsolutePath().normalize().toString() }.getOrDefault(executable)
        val result = CommandRunner.runCaptured(listOf(normalized, "--version"), timeoutSeconds = 8L)
        if (result.exitCode != 0) return null
        val version = Regex("""(\d+\.\d+\.\d+(?:[-+][A-Za-z0-9.-]+)?)""").find(result.output)?.groupValues?.getOrNull(1) ?: "unknown"
        return RuntimeCandidate(
            kind = RuntimeKinds.LIP,
            version = version,
            path = normalized,
            source = source,
            managed = managed,
            usable = true,
            summary = "lip $version",
        )
    }

    private fun resolveAsset(version: String, host: HostPlatform): LipAsset {
        val fileName = when {
            host.isLinux -> "lip-$version-linux-x64.tar.xz"
            host.isWindows -> "lip-$version-win-x64.zip"
            else -> throw BedrockRuntimeException("lip 受管构建仅支持 Linux / Windows x86_64")
        }
        val fetched = runCatching {
            val root = downloader.fetchJson(releaseApiUrl, timeoutSeconds = 20L) as? JsonObject
                ?: throw BedrockRuntimeException("lip 发布信息格式无效")
            val assets = root["assets"] as? JsonArray ?: JsonArray(emptyList())
            for (item in assets) {
                val obj = item as? JsonObject ?: continue
                val name = (obj["name"] as? JsonPrimitive)?.content.orEmpty()
                if (name != fileName) continue
                val url = (obj["browser_download_url"] as? JsonPrimitive)?.content.orEmpty()
                if (url.isBlank()) continue
                val digest = (obj["digest"] as? JsonPrimitive)?.content.orEmpty().removePrefix("sha256:")
                val size = (obj["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
                return LipAsset(fileName, url, digest, size)
            }
            throw BedrockRuntimeException("lip 发布信息中未找到 $fileName")
        }.getOrNull()
        if (fetched != null) return fetched
        if (version == "0.50.0") {
            return when {
                host.isLinux -> LipAsset(
                    fileName = "lip-0.50.0-linux-x64.tar.xz",
                    url = "https://github.com/LiteLDev/lip/releases/download/v0.50.0/lip-0.50.0-linux-x64.tar.xz",
                    sha256 = "0ee93fe5be6bacd2a81765ecfc64bd048da2c35b42a2629513c7ac0d57a47ef5",
                    size = 9791976L,
                )
                host.isWindows -> LipAsset(
                    fileName = "lip-0.50.0-win-x64.zip",
                    url = "https://github.com/LiteLDev/lip/releases/download/v0.50.0/lip-0.50.0-win-x64.zip",
                    sha256 = "52b892a7819159c5678ee9ddd744db62f039ec568f629edf054fbde87ad326d9",
                    size = 10896406L,
                )
                else -> throw BedrockRuntimeException("lip 受管构建仅支持 Linux / Windows x86_64")
            }
        }
        throw BedrockRuntimeException("无法解析 lip $version 的发布资产")
    }

    private fun findLipExecutable(root: Path): Path? {
        listOf(root.resolve("lip"), root.resolve("lip.exe")).firstOrNull { Files.isRegularFile(it) }?.let { return it }
        var found: Path? = null
        runCatching {
            Files.walk(root, 3).use { stream ->
                found = stream.filter { Files.isRegularFile(it) && it.fileName.toString() in setOf("lip", "lip.exe") }.findFirst().orElse(null)
            }
        }
        return found
    }

    private fun parseVersion(version: String): String =
        Regex("""(\d+\.\d+\.\d+)""").find(version)?.groupValues?.getOrNull(1)
            ?: version.removePrefix("v").ifBlank { defaultVersion }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private data class LipAsset(val fileName: String, val url: String, val sha256: String, val size: Long)

    companion object {
        const val DEFAULT_RELEASE_API_URL = "https://api.github.com/repos/LiteLDev/lip/releases/latest"
    }
}
