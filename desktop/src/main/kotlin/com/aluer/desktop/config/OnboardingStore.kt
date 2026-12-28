package com.aluer.desktop.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/** 首次启动向导完成标记。 */
@Serializable
data class OnboardingState(
    val completed: Boolean = false,
    val mode: String = "",
    val completedAt: Long = 0L,
    val wizardVersion: Int = CURRENT_WIZARD_VERSION,
) {
    companion object {
        const val CURRENT_WIZARD_VERSION = 1
    }
}

/**
 * 首次启动向导状态存储（~/.aluer/onboarding.json）。
 *
 * 文件缺失/损坏视为尚未完成；完成标记在向导成功结束或选择连接已有引擎后写入。
 * 与桌面设置文件分离，避免“重置设置”误触发向导或相反。
 */
class OnboardingStore(
    private val path: Path = defaultPath(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun filePath(): Path = path

    fun load(): OnboardingState {
        if (!Files.exists(path)) return OnboardingState()
        return runCatching {
            json.decodeFromString(OnboardingState.serializer(), Files.readString(path, StandardCharsets.UTF_8))
        }.getOrDefault(OnboardingState())
    }

    fun markCompleted(mode: String, completedAt: Long = System.currentTimeMillis()) {
        save(OnboardingState(completed = true, mode = mode, completedAt = completedAt))
    }

    fun reset() {
        save(OnboardingState(completed = false))
    }

    private fun save(state: OnboardingState) {
        val parent = path.toAbsolutePath().parent
        if (parent != null) {
            Files.createDirectories(parent)
        }
        val tmp = path.resolveSibling("${path.fileName}.tmp-${ProcessHandle.current().pid()}")
        Files.writeString(tmp, json.encodeToString(OnboardingState.serializer(), state) + "\n", StandardCharsets.UTF_8)
        bestEffortPermissions(tmp, "rw-------")
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        }
        bestEffortPermissions(path, "rw-------")
    }

    private fun bestEffortPermissions(target: Path, mode: String) {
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
        runCatching { Files.setPosixFilePermissions(target, perms) }
    }

    companion object {
        fun defaultPath(): Path {
            val override = System.getProperty("aluer.onboarding.path")?.trim()
            if (!override.isNullOrEmpty()) return Paths.get(override)
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: "."
            return Paths.get(home, ".aluer", "onboarding.json")
        }
    }
}
