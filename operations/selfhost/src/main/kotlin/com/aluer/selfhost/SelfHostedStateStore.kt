package com.aluer.selfhost

import com.aluer.paths.AluerPaths
import com.aluer.protocol.setup.SetupPhases
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

@Serializable
data class SelfHostedState(
    val schemaVersion: Int = SelfHostedStateStore.CURRENT_SCHEMA_VERSION,
    val phase: String = SetupPhases.NOT_CONFIGURED,
    /** 平台类型（ServerPlatform.id），旧实例默认 PAPER。 */
    val platform: String = "PAPER",
    /** 游戏版本（Paper/Purpur/Folia/Fabric/Forge/NeoForge 为 MC 版本；Velocity 为代理版本线）。 */
    val gameVersion: String = "",
    /** 平台 loader/build 版本（Fabric loader / Forge / NeoForge / Velocity build 等；Paper build 见 paperBuild）。 */
    val loaderVersion: String = "",
    val paperVersion: String = "",
    val paperBuild: Int? = null,
    val paperChannel: String = "",
    val jarName: String = "",
    val paperSha256: String = "",
    val serverDir: String = "",
    val javaPath: String = "",
    val memoryMb: Int = 2048,
    val serverPort: Int = 25565,
    val rconHost: String = "127.0.0.1",
    val rconPort: Int = 25575,
    val rconPassword: String = "",
    val agentId: String = "",
    val agentToken: String = "",
    val eulaAcceptedAt: Long? = null,
    val autoStart: Boolean = true,
    /** 版本/实例的额外 JVM 参数（例如 Fill v3 推荐 flags），不含 -Xms/-Xmx。 */
    val jvmFlags: List<String> = emptyList(),
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** 单个实例自托管状态持久化接口；多实例存储为每个实例提供独立适配器。 */
interface SelfHostedStateRepository {
    fun load(): SelfHostedState?
    fun save(state: SelfHostedState)
}

/**
 * 自托管状态持久化存储。
 *
 * - 默认路径 `<AluerDir>/data/selfhost.json`，可通过系统属性 `aluer.selfhost.state` 覆盖；
 * - 写入采用临时文件 + 原子移动，POSIX 权限 0600（目录 0700）；
 * - 加载到损坏 JSON 时将原文件备份为 `<file>.corrupt-<timestamp>` 并返回 null。
 */
class SelfHostedStateStore(
    val path: Path = defaultPath(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : SelfHostedStateRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 加载状态；文件不存在或损坏（已备份）时返回 null。 */
    override fun load(): SelfHostedState? {
        if (!Files.isRegularFile(path)) return null
        return try {
            val content = Files.readString(path)
            if (content.isBlank()) {
                backupCorrupt()
                return null
            }
            val decoded = json.decodeFromString(SelfHostedState.serializer(), content)
            if (decoded.schemaVersion > CURRENT_SCHEMA_VERSION) {
                backupCorrupt()
                return null
            }
            if (decoded.schemaVersion < 1) {
                backupCorrupt()
                return null
            }
            decoded
        } catch (e: Exception) {
            backupCorrupt()
            null
        }
    }

    /** 原子保存状态，并限制为 0600 权限。 */
    override fun save(state: SelfHostedState) {
        val absolute = path.toAbsolutePath()
        val parent = absolute.parent
        if (parent != null) {
            Files.createDirectories(parent)
            restrict(parent, "rwx------")
        }
        val tmp = absolute.resolveSibling(
            "${absolute.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}",
        )
        try {
            Files.writeString(tmp, json.encodeToString(SelfHostedState.serializer(), state) + "\n")
            restrict(tmp, "rw-------")
            try {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING)
            }
            restrict(absolute, "rw-------")
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    /** 将损坏的状态文件重命名备份，返回备份路径；无文件时返回 null。 */
    fun backupCorrupt(): Path? {
        if (!Files.exists(path)) return null
        return runCatching {
            val absolute = path.toAbsolutePath()
            var suffix = clock()
            var backup = absolute.resolveSibling("${absolute.fileName}.corrupt-$suffix")
            var counter = 1
            while (Files.exists(backup)) {
                backup = absolute.resolveSibling("${absolute.fileName}.corrupt-$suffix-$counter")
                counter++
            }
            try {
                Files.move(absolute, backup, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.copy(absolute, backup, StandardCopyOption.REPLACE_EXISTING)
                Files.deleteIfExists(absolute)
            }
            restrict(backup, "rw-------")
            backup
        }.getOrNull()
    }

    private fun restrict(target: Path, mode: String) {
        val permissions = parsePermissions(mode) ?: return
        runCatching {
            Files.setPosixFilePermissions(target, permissions)
        }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
        const val STATE_PROPERTY = "aluer.selfhost.state"

        fun defaultPath(): Path {
            val override = System.getProperty(STATE_PROPERTY)?.trim().orEmpty()
            if (override.isNotEmpty()) {
                return Path.of(override)
            }
            return AluerPaths.dataDirPath().resolve("selfhost.json")
        }

        fun parsePermissions(mode: String): Set<PosixFilePermission>? {
            if (mode.length != 9) return null
            val permissions = mutableSetOf<PosixFilePermission>()
            fun apply(index: Int, r: PosixFilePermission, w: PosixFilePermission, x: PosixFilePermission) {
                when (mode[index]) {
                    'r' -> permissions.add(r)
                    'w' -> permissions.add(w)
                    'x' -> permissions.add(x)
                }
            }
            apply(0, PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
            apply(1, PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
            apply(2, PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
            apply(3, PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
            apply(4, PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
            apply(5, PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
            apply(6, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
            apply(7, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
            apply(8, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
            return permissions
        }
    }
}
