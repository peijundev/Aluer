package com.aluer.server.logs

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import jakarta.annotation.PostConstruct
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/**
 * 运行时日志级别（Verbose/Debug）管理。
 *
 * 默认 INFO；开启 Verbose 后将 root 与 com.aluer 提升到 DEBUG，com.aluer.selfhost 提升到 TRACE，
 * 从而在 GUI 日志页与终端看到全量 Debug/Verbose 输出。状态持久化到 ~/.aluer/logging.json。
 */
@Service
class LogLevelService(
    @Value("\${serverguard.logging.verbose:false}")
    private val initialVerbose: Boolean = false,
    private val statePath: Path = defaultStatePath(),
) {
    @Volatile
    private var verbose: Boolean = initialVerbose

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    @Serializable
    private data class LoggingState(val verbose: Boolean = false)

    @PostConstruct
    fun init() {
        val persisted = loadPersisted()
        verbose = persisted ?: initialVerbose
        applyLevels(verbose)
    }

    fun isVerbose(): Boolean = verbose

    fun effectiveSettings(): Map<String, Any> = mapOf(
        "verbose" to verbose,
        "level" to if (verbose) "DEBUG" else "INFO",
        "rootLevel" to currentLevel(),
        "comAulerLevel" to currentLoggerLevel("com.aluer"),
    )

    /** 设置 Verbose 并持久化；返回更新后的有效设置。 */
    fun setVerbose(enabled: Boolean): Map<String, Any> {
        verbose = enabled
        applyLevels(enabled)
        persist(enabled)
        return effectiveSettings()
    }

    private fun applyLevels(enabled: Boolean) {
        val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return
        val root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
        val comAuler = context.getLogger("com.aluer")
        val selfhost = context.getLogger("com.aluer.selfhost")
        if (enabled) {
            root.level = Level.DEBUG
            comAuler.level = Level.DEBUG
            selfhost.level = Level.TRACE
        } else {
            root.level = Level.INFO
            comAuler.level = Level.INFO
            selfhost.level = Level.INFO
        }
    }

    private fun currentLevel(): String {
        val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return "INFO"
        return context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).level?.levelStr ?: "INFO"
    }

    private fun currentLoggerLevel(name: String): String {
        val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return "INFO"
        return context.getLogger(name).level?.levelStr ?: "INFO"
    }

    private fun loadPersisted(): Boolean? {
        if (!Files.isRegularFile(statePath)) return null
        return runCatching {
            json.decodeFromString(LoggingState.serializer(), Files.readString(statePath)).verbose
        }.getOrNull()
    }

    private fun persist(enabled: Boolean) {
        runCatching {
            val parent = statePath.toAbsolutePath().parent
            if (parent != null) {
                Files.createDirectories(parent)
                restrict(parent, "rwx------")
            }
            val tmp = statePath.resolveSibling("${statePath.fileName}.tmp-${ProcessHandle.current().pid()}")
            Files.writeString(tmp, json.encodeToString(LoggingState.serializer(), LoggingState(enabled)) + "\n")
            restrict(tmp, "rw-------")
            try {
                Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, statePath, StandardCopyOption.REPLACE_EXISTING)
            }
            restrict(statePath, "rw-------")
        }
    }

    private fun restrict(path: Path, mode: String) {
        if (mode.length != 9) return
        val perms = mutableSetOf<PosixFilePermission>()
        fun add(ch: Char, r: PosixFilePermission, w: PosixFilePermission, x: PosixFilePermission) {
            when (ch) {
                'r' -> perms.add(r)
                'w' -> perms.add(w)
                'x' -> perms.add(x)
            }
        }
        add(mode[0], PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        add(mode[1], PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        add(mode[2], PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        add(mode[3], PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
        add(mode[4], PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
        add(mode[5], PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
        add(mode[6], PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
        add(mode[7], PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
        add(mode[8], PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
        runCatching { Files.setPosixFilePermissions(path, perms) }
    }

    companion object {
        fun defaultStatePath(): Path {
            val override = System.getProperty("aluer.logging.state")?.trim()
            if (!override.isNullOrEmpty()) return Paths.get(override)
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: "."
            return Paths.get(home, ".aluer", "logging.json")
        }
    }
}
