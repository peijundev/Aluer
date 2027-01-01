package com.aluer.server.deployment

import com.aluer.paths.AluerPaths
import com.aluer.protocol.setup.SetupPhases
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/** 单个 BE 实例持久化记录。JE 与 BE 使用独立存储文件，互不解释对方的平台字段。 */
@Serializable
data class BedrockInstanceRecord(
    val id: String,
    val name: String = id,
    val target: String,
    val version: String = "",
    val phase: String = SetupPhases.NOT_CONFIGURED,
    val serverDir: String = "",
    val runtimeKind: String = "NONE",
    val runtimePath: String = "",
    val runtimeVersion: String = "",
    val runtimeSource: String = "",
    val serverPort: Int = 19132,
    val rconPort: Int = 0,
    val extraPort: Int? = null,
    val memoryMb: Int = 2048,
    val autoStart: Boolean = true,
    val acceptedLicense: Boolean = false,
    val licenseAcceptedAt: Long? = null,
    val rconPassword: String = "",
    val metadata: Map<String, String> = emptyMap(),
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
data class BedrockInstancesFile(
    val schemaVersion: Int = 1,
    val instances: List<BedrockInstanceRecord> = emptyList(),
)

/** 基岩版实例注册表：`<AluerDir>/data/state/bedrock-instances.json`（0600 原子写）。 */
class BedrockInstanceStore(
    val path: Path = AluerPaths.dataDirPath().resolve("state").resolve("bedrock-instances.json"),
    val serverRoot: Path = AluerPaths.serverRoot(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val lock = Any()
    private var file: BedrockInstancesFile = BedrockInstancesFile()

    init {
        load()
    }

    fun list(): List<BedrockInstanceRecord> = synchronized(lock) { file.instances.toList() }
    fun get(id: String): BedrockInstanceRecord? = synchronized(lock) { file.instances.firstOrNull { it.id == id } }

    fun create(record: BedrockInstanceRecord): BedrockInstanceRecord = synchronized(lock) {
        require(file.instances.none { it.id == record.id }) { "实例 ID 已存在: ${record.id}" }
        val now = clock()
        val created = record.copy(
            createdAt = if (record.createdAt > 0) record.createdAt else now,
            updatedAt = now,
        )
        file = file.copy(instances = file.instances + created)
        persist()
        created
    }

    fun update(record: BedrockInstanceRecord): BedrockInstanceRecord = synchronized(lock) {
        val existing = file.instances.firstOrNull { it.id == record.id }
            ?: throw IllegalArgumentException("未找到 BE 实例: ${record.id}")
        val updated = record.copy(createdAt = existing.createdAt, updatedAt = clock())
        file = file.copy(instances = file.instances.map { if (it.id == record.id) updated else it })
        persist()
        updated
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        if (file.instances.none { it.id == id }) return false
        file = file.copy(instances = file.instances.filterNot { it.id == id })
        persist()
        true
    }

    fun usedPorts(): Set<Int> = synchronized(lock) {
        file.instances.flatMap { record ->
            listOfNotNull(
                record.serverPort.takeIf { it > 0 },
                record.rconPort.takeIf { it > 0 },
                record.extraPort,
            )
        }.toSet()
    }

    private fun load() {
        synchronized(lock) {
            if (!Files.isRegularFile(path)) return
            val loaded = runCatching {
                json.decodeFromString(BedrockInstancesFile.serializer(), Files.readString(path))
            }.getOrNull()
            if (loaded != null && loaded.schemaVersion in 1..CURRENT_SCHEMA_VERSION) {
                file = loaded.copy(schemaVersion = CURRENT_SCHEMA_VERSION)
            }
        }
    }

    private fun persist() {
        val absolute = path.toAbsolutePath().normalize()
        absolute.parent?.let {
            Files.createDirectories(it)
            restrict(it, "rwx------")
        }
        val tmp = absolute.resolveSibling("${absolute.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, json.encodeToString(BedrockInstancesFile.serializer(), file) + "\n")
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

    private fun restrict(target: Path, mode: String) {
        val permissions = parsePermissions(mode) ?: return
        runCatching { Files.setPosixFilePermissions(target, permissions) }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        private fun parsePermissions(mode: String): Set<PosixFilePermission>? {
            if (mode.length != 9) return null
            val set = mutableSetOf<PosixFilePermission>()
            fun add(ch: Char, r: PosixFilePermission, w: PosixFilePermission, x: PosixFilePermission) {
                when (ch) {
                    'r' -> set.add(r)
                    'w' -> set.add(w)
                    'x' -> set.add(x)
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
            return set
        }
    }
}
