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
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** 单个受管 Paper 实例（包含其独立状态、密钥与目录）。 */
@Serializable
data class ServerInstance(
    val id: String,
    val name: String = id,
    val state: SelfHostedState = SelfHostedState(),
    /** 是否使用 Aluer 托管的 Java 运行时（路径位于 `<dataDir>/java`）。 */
    val managedJava: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
data class ServerInstancesFile(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val defaultInstanceId: String = AluerPaths.DEFAULT_INSTANCE_ID,
    val instances: List<ServerInstance> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

/**
 * 多实例注册表与状态持久化。
 *
 * <p>存储位于 `<AluerDir>/data/state/instances.json`（0600 原子写），每个实例的
 * [SelfHostedState] 独立保存；旧单实例 `selfhost.json` 会在首次加载时迁移为 `default` 实例。
 * 实例目录统一位于 `<AluerDir>/server/<instanceId>/`。</p>
 */
class ServerInstanceStore(
    val path: Path = AluerPaths.instancesStateFile(),
    val serverRoot: Path = AluerPaths.serverRoot(),
    private val legacyStateFile: Path? = AluerPaths.dataDirPath().resolve("selfhost.json"),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : SelfHostedStateRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val lock = Any()
    private var stateFile: ServerInstancesFile = ServerInstancesFile()
    private val portCursor = AtomicLong(0L)

    init {
        loadFromDisk()
    }

    fun list(): List<ServerInstance> = synchronized(lock) { stateFile.instances.toList() }

    fun get(id: String): ServerInstance? = synchronized(lock) { stateFile.instances.firstOrNull { it.id == id } }

    fun defaultInstanceId(): String = synchronized(lock) { stateFile.defaultInstanceId }

    fun defaultInstance(): ServerInstance? = get(defaultInstanceId()) ?: list().firstOrNull()

    fun findByAgentId(agentId: String): ServerInstance? {
        val target = agentId.trim()
        if (target.isEmpty()) return null
        return synchronized(lock) {
            stateFile.instances.firstOrNull { it.state.agentId == target }
        }
    }

    fun findByServerDir(dir: Path): ServerInstance? {
        val normalized = dir.toAbsolutePath().normalize()
        return synchronized(lock) {
            stateFile.instances.firstOrNull { item ->
                item.state.serverDir.isNotBlank() &&
                    runCatching { Path.of(item.state.serverDir).toAbsolutePath().normalize() }.getOrNull() == normalized
            }
        }
    }

    fun ensureDefaultInstance(): ServerInstance = synchronized(lock) {
        stateFile.instances.firstOrNull { it.id == stateFile.defaultInstanceId }?.let { return it }
        stateFile.instances.firstOrNull()?.let { first ->
            stateFile = stateFile.copy(defaultInstanceId = first.id)
            persistLocked()
            return first
        }
        val now = clock()
        val id = AluerPaths.DEFAULT_INSTANCE_ID
        val instance = ServerInstance(
            id = id,
            name = "默认实例",
            state = SelfHostedState(
                phase = SetupPhases.NOT_CONFIGURED,
                serverDir = AluerPaths.instanceDir(id, serverRoot.parent ?: serverRoot).toString(),
                createdAt = now,
                updatedAt = now,
            ),
            createdAt = now,
            updatedAt = now,
        )
        // serverDir 按传入的 serverRoot 精确计算，避免 baseDir 推断偏差
        val fixed = instance.copy(state = instance.state.copy(serverDir = serverRoot.resolve(id).toAbsolutePath().normalize().toString()))
        stateFile = stateFile.copy(defaultInstanceId = id, instances = stateFile.instances + fixed)
        persistLocked()
        fixed
    }

    /** 创建实例；id 为空时自动生成 slug。 */
    fun create(
        name: String,
        id: String? = null,
        memoryMb: Int = 2048,
        serverPort: Int? = null,
        rconPort: Int? = null,
        autoStart: Boolean = true,
        paperVersion: String = "",
        platform: String = "PAPER",
        gameVersion: String = "",
        loaderVersion: String = "",
    ): ServerInstance = synchronized(lock) {
        val safePlatform = com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platform)
        val safeGameVersion = gameVersion.trim().ifEmpty { paperVersion.trim() }
        val safeName = name.trim().ifEmpty { "${safePlatform.displayName} 实例" }
        val instanceId = id?.trim()?.takeIf { it.isNotEmpty() }?.also { validateInstanceId(it) }
            ?: generateInstanceId(safeName)
        require(stateFile.instances.none { it.id == instanceId }) { "实例 ID 已存在: $instanceId" }
        validateInstanceId(instanceId)
        val now = clock()
        val allocatedServerPort = serverPort?.takeIf { it in 1..65535 } ?: allocatePortLocked(existingServerPortsLocked(), 25565)
        val allocatedRconPort = rconPort?.takeIf { it in 1..65535 }
            ?: allocatePortLocked(existingRconPortsLocked() + allocatedServerPort, 25575)
        require(allocatedServerPort != allocatedRconPort) { "serverPort 与 rconPort 不能相同" }
        val usedPorts = stateFile.instances.flatMap { listOf(it.state.serverPort, it.state.rconPort) }.toSet()
        require(allocatedServerPort !in usedPorts) { "端口 $allocatedServerPort 已被其他实例占用" }
        require(allocatedRconPort !in usedPorts) { "端口 $allocatedRconPort 已被其他实例占用" }
        val serverDir = serverRoot.resolve(instanceId).toAbsolutePath().normalize()
        val state = SelfHostedState(
            phase = SetupPhases.NOT_CONFIGURED,
            platform = safePlatform.id,
            gameVersion = safeGameVersion,
            loaderVersion = loaderVersion.trim(),
            paperVersion = safeGameVersion,
            serverDir = serverDir.toString(),
            memoryMb = memoryMb.coerceIn(MinecraftServerProcessManager.MIN_MEMORY_MB, MinecraftServerProcessManager.MAX_MEMORY_MB),
            serverPort = allocatedServerPort,
            rconHost = "127.0.0.1",
            rconPort = allocatedRconPort,
            autoStart = autoStart,
            createdAt = now,
            updatedAt = now,
        )
        val instance = ServerInstance(
            id = instanceId,
            name = safeName,
            state = state,
            createdAt = now,
            updatedAt = now,
        )
        stateFile = stateFile.copy(instances = stateFile.instances + instance)
        persistLocked()
        instance
    }

    fun update(instance: ServerInstance): ServerInstance = synchronized(lock) {
        val existing = stateFile.instances.firstOrNull { it.id == instance.id }
            ?: throw IllegalArgumentException("未找到实例: ${instance.id}")
        val updated = instance.copy(
            createdAt = existing.createdAt,
            updatedAt = clock(),
            state = instance.state.copy(updatedAt = clock()),
        )
        stateFile = stateFile.copy(
            instances = stateFile.instances.map { if (it.id == instance.id) updated else it },
        )
        persistLocked()
        updated
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        if (stateFile.instances.none { it.id == id }) return false
        val remaining = stateFile.instances.filterNot { it.id == id }
        val nextDefault = if (stateFile.defaultInstanceId == id) {
            remaining.firstOrNull()?.id ?: AluerPaths.DEFAULT_INSTANCE_ID
        } else {
            stateFile.defaultInstanceId
        }
        stateFile = stateFile.copy(defaultInstanceId = nextDefault, instances = remaining)
        persistLocked()
        true
    }

    fun setDefault(id: String): Boolean = synchronized(lock) {
        if (stateFile.instances.none { it.id == id }) return false
        stateFile = stateFile.copy(defaultInstanceId = id)
        persistLocked()
        true
    }

    /** 为指定实例提供 [SelfHostedStateRepository] 适配器（读写其独立 state）。 */
    fun stateRepository(id: String): SelfHostedStateRepository = object : SelfHostedStateRepository {
        override fun load(): SelfHostedState? = get(id)?.state

        override fun save(state: SelfHostedState) {
            synchronized(lock) {
                val existing = stateFile.instances.firstOrNull { it.id == id } ?: return
                val now = clock()
                val updated = existing.copy(
                    state = state.copy(updatedAt = now),
                    updatedAt = now,
                )
                stateFile = stateFile.copy(
                    instances = stateFile.instances.map { if (it.id == id) updated else it },
                )
                persistLocked()
            }
        }
    }

    /** 兼容旧 Store 的 load/save 入口：读写默认实例。 */
    override fun load(): SelfHostedState? = defaultInstance()?.state

    override fun save(state: SelfHostedState) {
        val target = defaultInstance()?.id ?: ensureDefaultInstance().id
        stateRepository(target).save(state)
    }

    fun validatePorts(serverPort: Int, rconPort: Int, excludeId: String? = null) {
        require(serverPort in 1..65535) { "serverPort 无效: $serverPort" }
        require(rconPort in 1..65535) { "rconPort 无效: $rconPort" }
        require(serverPort != rconPort) { "serverPort 与 rconPort 不能相同: $serverPort" }
        synchronized(lock) {
            val others = stateFile.instances.filter { it.id != excludeId }
            require(others.none { it.state.serverPort == serverPort || it.state.rconPort == serverPort }) {
                "端口 $serverPort 已被其他实例占用"
            }
            require(others.none { it.state.serverPort == rconPort || it.state.rconPort == rconPort }) {
                "端口 $rconPort 已被其他实例占用"
            }
        }
    }

    fun nextSuggestedPorts(excludeId: String? = null): Pair<Int, Int> = synchronized(lock) {
        val usedServer = stateFile.instances.filter { it.id != excludeId }.flatMap {
            listOf(it.state.serverPort, it.state.rconPort)
        }.toSet()
        val server = allocatePortLocked(usedServer, 25565)
        val rcon = allocatePortLocked(usedServer + server, 25575)
        server to rcon
    }

    private fun existingServerPortsLocked(): Set<Int> =
        stateFile.instances.map { it.state.serverPort }.toSet()

    private fun existingRconPortsLocked(): Set<Int> =
        stateFile.instances.map { it.state.rconPort }.toSet()

    private fun allocatePortLocked(used: Set<Int>, start: Int): Int {
        val busy = used.toMutableSet()
        var candidate = start
        var attempts = 0
        while (candidate in 1..65535 && attempts < 65535) {
            if (candidate !in busy) return candidate
            candidate++
            if (candidate > 65535) candidate = 20000
            attempts++
        }
        throw IllegalStateException("无法分配空闲端口")
    }

    private fun generateInstanceId(name: String): String {
        val base = name.lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-', '_')
            .take(24)
            .ifEmpty { "server" }
        var candidate = base
        var index = 2
        while (stateFile.instances.any { it.id == candidate }) {
            candidate = "${base.take(22)}-$index"
            index++
        }
        return candidate
    }

    private fun loadFromDisk() {
        synchronized(lock) {
            if (Files.isRegularFile(path)) {
                val loaded = runCatching {
                    json.decodeFromString(ServerInstancesFile.serializer(), Files.readString(path))
                }.getOrNull()
                if (loaded != null && loaded.schemaVersion <= ServerInstancesFile.CURRENT_SCHEMA_VERSION) {
                    val normalized = loaded.copy(
                        schemaVersion = ServerInstancesFile.CURRENT_SCHEMA_VERSION,
                        instances = loaded.instances.map { instance ->
                            val st = instance.state
                            val platform = com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(st.platform)
                            val gameVersion = st.gameVersion.ifBlank { st.paperVersion }
                            instance.copy(
                                state = st.copy(
                                    platform = platform.id,
                                    gameVersion = gameVersion,
                                    loaderVersion = st.loaderVersion.ifBlank { st.paperBuild?.toString().orEmpty() },
                                    paperVersion = st.paperVersion.ifBlank { gameVersion },
                                ),
                            )
                        },
                    )
                    stateFile = normalized
                    if (normalized != loaded) {
                        runCatching { persistLocked() }
                    }
                } else if (loaded != null) {
                    backupCorrupt()
                }
            } else {
                migrateLegacyStateLocked()
            }
            if (stateFile.instances.isEmpty()) {
                ensureDefaultInstance()
            }
        }
    }

    /** 把旧单实例 selfhost.json 转换为 default 实例，并把旧文件重命名为 .migrated。 */
    private fun migrateLegacyStateLocked() {
        val legacy = legacyStateFile ?: return
        if (!Files.isRegularFile(legacy)) return
        val legacyState = runCatching {
            json.decodeFromString(SelfHostedState.serializer(), Files.readString(legacy))
        }.getOrNull()
        if (legacyState != null) {
            val now = clock()
            val dir = legacyState.serverDir.trim().ifEmpty {
                serverRoot.resolve(AluerPaths.DEFAULT_INSTANCE_ID).toAbsolutePath().normalize().toString()
            }
            val migratedState = legacyState.copy(
                platform = com.aluer.protocol.server.ServerPlatform.PAPER.id,
                gameVersion = legacyState.gameVersion.ifBlank { legacyState.paperVersion },
                serverDir = dir,
                phase = legacyState.phase.ifBlank { SetupPhases.NOT_CONFIGURED },
                createdAt = legacyState.createdAt.takeIf { it > 0 } ?: now,
                updatedAt = now,
            )
            val instance = ServerInstance(
                id = AluerPaths.DEFAULT_INSTANCE_ID,
                name = "默认实例",
                state = migratedState,
                createdAt = migratedState.createdAt,
                updatedAt = now,
            )
            stateFile = ServerInstancesFile(
                schemaVersion = ServerInstancesFile.CURRENT_SCHEMA_VERSION,
                defaultInstanceId = instance.id,
                instances = listOf(instance),
            )
            persistLocked()
            runCatching {
                Files.move(legacy, legacy.resolveSibling("selfhost.json.migrated"), StandardCopyOption.REPLACE_EXISTING)
            }
        } else {
            backupLegacy(legacy)
        }
    }

    private fun persistLocked() {
        val parent = path.toAbsolutePath().parent
        if (parent != null) {
            Files.createDirectories(parent)
            restrict(parent, "rwx------")
        }
        val tmp = path.resolveSibling("${path.fileName}.tmp-${ProcessHandle.current().pid()}-${UUID.randomUUID()}")
        try {
            Files.writeString(tmp, json.encodeToString(ServerInstancesFile.serializer(), stateFile) + "\n")
            restrict(tmp, "rw-------")
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
            }
            restrict(path, "rw-------")
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun backupCorrupt() {
        if (!Files.exists(path)) return
        runCatching {
            Files.move(path, path.resolveSibling("${path.fileName}.corrupt-${clock()}"), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun backupLegacy(legacy: Path) {
        runCatching {
            Files.move(legacy, legacy.resolveSibling("${legacy.fileName}.corrupt-${clock()}"), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun restrict(target: Path, mode: String) {
        val permissions = SelfHostedStateStore.parsePermissions(mode) ?: return
        runCatching { Files.setPosixFilePermissions(target, permissions) }
    }

    companion object {
        private val INSTANCE_ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")

        fun validateInstanceId(id: String) {
            require(INSTANCE_ID_REGEX.matches(id)) {
                "实例 ID 不合法：'$id'（只允许小写字母、数字、下划线与连字符，长度 1–32，且以字母或数字开头）"
            }
        }
    }
}
