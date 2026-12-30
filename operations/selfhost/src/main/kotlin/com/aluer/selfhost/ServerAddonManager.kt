package com.aluer.selfhost

import com.aluer.protocol.server.ServerAddonDto
import com.aluer.protocol.server.ServerAddonOperationResponse
import com.aluer.protocol.server.ServerAddonsResponse
import com.aluer.protocol.server.ServerPlatform
import kotlinx.serialization.json.JsonObject
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/** 插件/模组（Addon）管理：列表、上传、启停、删除与受保护 Agent 文件保护。 */
open class ServerAddonManager(
    private val maxUploadBytes: Long = defaultMaxUploadBytes(),
) {
    data class AddonChange(
        val changedFiles: List<String>,
        val enabled: Boolean? = null,
        val message: String = "",
    )

    fun list(
        serverDir: Path,
        platform: ServerPlatform,
        running: Boolean,
        protectedNames: Set<String> = emptySet(),
    ): ServerAddonsResponse {
        val dir = resolveAddonDir(serverDir, platform, enabled = true)
        val disabledDir = resolveAddonDir(serverDir, platform, enabled = false)
        val items = ArrayList<ServerAddonDto>()
        val isMod = platform.addonKind == "mod"
        items.addAll(readDirectory(dir, enabled = true, protectedNames, isMod))
        items.addAll(readDirectory(disabledDir, enabled = false, protectedNames, isMod))
        items.sortWith(compareByDescending<ServerAddonDto> { it.enabled }.thenBy { it.fileName.lowercase() })
        return ServerAddonsResponse(
            platform = platform.id,
            kind = platform.addonKind,
            directory = platform.addonDirectory,
            disabledDirectory = "${platform.addonDirectory}-disabled",
            maxUploadBytes = maxUploadBytes,
            running = running,
            items = items,
        )
    }

    fun upload(
        serverDir: Path,
        platform: ServerPlatform,
        rawFileName: String,
        input: InputStream,
        replace: Boolean,
        protectedNames: Set<String> = emptySet(),
    ): AddonChange {
        val fileName = sanitizeFileName(rawFileName)
        if (isProtected(fileName, platform, protectedNames)) {
            throw SetupValidationException("$fileName 是 Aluer 托管的内置 Agent 文件，禁止替换")
        }
        val enabledDir = resolveAddonDir(serverDir, platform, enabled = true)
        val disabledDir = resolveAddonDir(serverDir, platform, enabled = false)
        Files.createDirectories(enabledDir)
        val target = enabledDir.resolve(fileName)
        val disabledTarget = disabledDir.resolve(fileName)
        ensureNoSymlink(enabledDir, target)
        if (!replace && (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || Files.exists(disabledTarget, LinkOption.NOFOLLOW_LINKS))) {
            throw SetupConflictException("${platform.addonKind} 文件已存在: $fileName（如需覆盖请设置 replace=true）")
        }
        val tmp = enabledDir.resolve("$fileName.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        var total = 0L
        try {
            Files.newOutputStream(tmp).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > maxUploadBytes) {
                        throw SetupValidationException(
                            "上传文件过大（上限 ${maxUploadBytes / (1024 * 1024)} MB）",
                        )
                    }
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
            if (total <= 0) throw SetupValidationException("上传文件为空")
            AddonMetadataReader.validateZip(tmp)
            moveReplacing(tmp, target)
            runCatching { Files.setPosixFilePermissions(target, setOf(
                java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                java.nio.file.attribute.PosixFilePermission.OTHERS_READ,
            )) }
            if (Files.exists(disabledTarget, LinkOption.NOFOLLOW_LINKS)) {
                runCatching { Files.deleteIfExists(disabledTarget) }
            }
            return AddonChange(listOf(fileName), enabled = true, message = "已上传 ${platform.addonKind}: $fileName")
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    fun toggle(
        serverDir: Path,
        platform: ServerPlatform,
        rawFileName: String,
        protectedNames: Set<String> = emptySet(),
    ): AddonChange {
        val fileName = sanitizeFileName(rawFileName)
        if (isProtected(fileName, platform, protectedNames)) {
            throw SetupValidationException("$fileName 是 Aluer 托管的内置 Agent 文件，禁止启用/禁用")
        }
        val enabledDir = resolveAddonDir(serverDir, platform, enabled = true)
        val disabledDir = resolveAddonDir(serverDir, platform, enabled = false)
        val enabledTarget = enabledDir.resolve(fileName)
        val disabledTarget = disabledDir.resolve(fileName)
        ensureNoSymlink(enabledDir, enabledTarget)
        ensureNoSymlink(disabledDir, disabledTarget)
        return when {
            Files.isRegularFile(enabledTarget, LinkOption.NOFOLLOW_LINKS) -> {
                Files.createDirectories(disabledDir)
                moveReplacing(enabledTarget, disabledTarget)
                AddonChange(listOf(fileName), enabled = false, message = "已禁用 ${platform.addonKind}: $fileName")
            }
            Files.isRegularFile(disabledTarget, LinkOption.NOFOLLOW_LINKS) -> {
                Files.createDirectories(enabledDir)
                moveReplacing(disabledTarget, enabledTarget)
                AddonChange(listOf(fileName), enabled = true, message = "已启用 ${platform.addonKind}: $fileName")
            }
            else -> throw SetupValidationException("未找到 ${platform.addonKind} 文件: $fileName")
        }
    }

    fun delete(
        serverDir: Path,
        platform: ServerPlatform,
        rawFileName: String,
        protectedNames: Set<String> = emptySet(),
    ): AddonChange {
        val fileName = sanitizeFileName(rawFileName)
        if (isProtected(fileName, platform, protectedNames)) {
            throw SetupValidationException("$fileName 是 Aluer 托管的内置 Agent 文件，禁止删除")
        }
        val enabledDir = resolveAddonDir(serverDir, platform, enabled = true)
        val disabledDir = resolveAddonDir(serverDir, platform, enabled = false)
        val candidates = listOf(enabledDir.resolve(fileName), disabledDir.resolve(fileName))
        for (candidate in candidates) {
            ensureNoSymlink(candidate.parent, candidate)
            if (Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                Files.delete(candidate)
                return AddonChange(listOf(fileName), message = "已删除 ${platform.addonKind}: $fileName")
            }
        }
        throw SetupValidationException("未找到 ${platform.addonKind} 文件: $fileName")
    }

    fun readFile(
        serverDir: Path,
        platform: ServerPlatform,
        rawFileName: String,
    ): Path {
        val fileName = sanitizeFileName(rawFileName)
        val enabled = resolveAddonDir(serverDir, platform, true).resolve(fileName)
        ensureNoSymlink(enabled.parent, enabled)
        if (Files.isRegularFile(enabled, LinkOption.NOFOLLOW_LINKS)) return enabled
        val disabled = resolveAddonDir(serverDir, platform, false).resolve(fileName)
        ensureNoSymlink(disabled.parent, disabled)
        if (Files.isRegularFile(disabled, LinkOption.NOFOLLOW_LINKS)) return disabled
        throw SetupValidationException("未找到 ${platform.addonKind} 文件: $fileName")
    }

    fun response(
        serverDir: Path,
        platform: ServerPlatform,
        running: Boolean,
        protectedNames: Set<String>,
        change: AddonChange,
        restart: Boolean,
    ): ServerAddonOperationResponse = ServerAddonOperationResponse(
        status = if (change.changedFiles.isEmpty()) "unchanged" else "saved",
        message = change.message,
        restartRequired = running && change.changedFiles.isNotEmpty(),
        restarting = false,
        changedFiles = change.changedFiles,
        addons = list(serverDir, platform, running, protectedNames),
    )

    private fun readDirectory(
        dir: Path,
        enabled: Boolean,
        protectedNames: Set<String>,
        isMod: Boolean,
    ): List<ServerAddonDto> {
        if (!Files.isDirectory(dir)) return emptyList()
        return runCatching {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(it) }
                    .filter { it.fileName.toString().endsWith(".jar", ignoreCase = true) }
                    .map { path -> toDto(path, enabled, protectedNames, isMod) }
                    .toList()
            }
        }.getOrDefault(emptyList())
    }

    private fun toDto(path: Path, enabled: Boolean, protectedNames: Set<String>, isMod: Boolean): ServerAddonDto {
        val fileName = path.fileName.toString()
        val metadata = AddonMetadataReader.read(path)
        val protected = isProtectedName(fileName, protectedNames)
        return ServerAddonDto(
            fileName = fileName,
            name = metadata.name.ifBlank { fileName.removeSuffix(".jar") },
            version = metadata.version,
            description = metadata.description,
            authors = metadata.authors,
            sizeBytes = runCatching { Files.size(path) }.getOrDefault(0L),
            sha256 = runCatching { sha256(path) }.getOrDefault(""),
            enabled = enabled,
            managed = protected,
            protected = protected,
            isMod = isMod,
            modifiedAt = runCatching { Files.getLastModifiedTime(path).toMillis() }.getOrDefault(0L),
            metadata = metadata,
        )
    }

    private fun resolveAddonDir(serverDir: Path, platform: ServerPlatform, enabled: Boolean): Path {
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        val name = if (enabled) platform.addonDirectory else "${platform.addonDirectory}-disabled"
        return safeDir.resolve(name).normalize()
    }

    private fun sanitizeFileName(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty() || name == "." || name == ".." || name.contains('/') || name.contains('\\') ||
            name.contains('\u0000') || name.contains("..")
        ) {
            throw SetupValidationException("非法的文件名: $raw")
        }
        if (!Regex("^[A-Za-z0-9][A-Za-z0-9._+ -]{0,198}\\.jar$").matches(name)) {
            throw SetupValidationException("仅允许上传 .jar 文件（文件名仅含字母/数字/._+- 空格）: $raw")
        }
        if (name.startsWith(".")) throw SetupValidationException("文件名不能以点开头: $raw")
        return name
    }

    private fun ensureNoSymlink(parent: Path, target: Path) {
        if (Files.isSymbolicLink(target)) throw SetupValidationException("拒绝操作符号链接: ${target.fileName}")
        if (Files.exists(parent) && Files.isSymbolicLink(parent)) throw SetupValidationException("拒绝操作符号链接目录: ${parent.fileName}")
    }

    private fun isProtected(fileName: String, platform: ServerPlatform, protectedNames: Set<String>): Boolean =
        isProtectedName(fileName, protectedNames)

    private fun isProtectedName(fileName: String, protectedNames: Set<String>): Boolean {
        if (fileName in protectedNames) return true
        val lower = fileName.lowercase(Locale.ROOT)
        return lower == "serverguard-agent.jar" ||
            lower.startsWith("aluer-serverutility-agent-") ||
            lower == "aluer-serverutility-agent-bukkit.jar"
    }

    private fun moveReplacing(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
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

    companion object {
        fun defaultMaxUploadBytes(): Long {
            val mb = System.getenv("ALUER_ADDON_MAX_UPLOAD_MB")?.toLongOrNull()
                ?: System.getProperty("aluer.addon.maxUploadMb")?.toLongOrNull()
                ?: 100L
            return mb.coerceIn(1L, 2048L) * 1024L * 1024L
        }
    }
}
