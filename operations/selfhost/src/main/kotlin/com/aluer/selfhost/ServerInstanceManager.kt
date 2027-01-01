package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import com.aluer.protocol.server.GeyserInstallRequest
import com.aluer.protocol.server.GeyserOperationResponse
import com.aluer.protocol.server.GeyserStatusDto
import com.aluer.protocol.server.ServerCommandResponse
import com.aluer.protocol.server.ServerConfigDto
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.protocol.server.ServerConfigUpdateResponse
import com.aluer.protocol.server.ServerConfigEntryDto
import com.aluer.protocol.server.ServerCreateInstanceRequest
import com.aluer.protocol.server.ServerAddonOperationResponse
import com.aluer.protocol.server.ServerAddonsResponse
import com.aluer.protocol.server.ServerDownloadRequest
import com.aluer.protocol.server.ServerIconInfoDto
import com.aluer.protocol.server.ServerInstanceDto
import com.aluer.protocol.server.ServerOperationResponse
import com.aluer.protocol.server.ServerPlayerActionRequest
import com.aluer.protocol.server.ServerPlayerActionResponse
import com.aluer.protocol.server.ServerPlayersResponse
import com.aluer.protocol.server.ServerPlatform
import com.aluer.protocol.server.ServerUpdateInstanceRequest
import com.aluer.protocol.setup.DownloadRequestDto
import com.aluer.protocol.setup.SetupPhases
import com.aluer.util.PortAllocator
import com.aluer.service.RconClient
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import com.aluer.selfhost.geyser.GeyserInstallOptions
import com.aluer.selfhost.geyser.GeyserInstallReport
import com.aluer.selfhost.geyser.GeyserProvisioner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 多实例 Paper 服务端管理器。
 *
 * <p>每个实例拥有独立的目录、进程管理器、RCON 端点与自托管状态机
 * （复用 [SelfHostedSetupService] 现有下载/EULA/初始化逻辑）；本类负责实例 CRUD、
 * 启停/重启、控制台命令、广播与原生玩家管理命令。</p>
 */
open class ServerInstanceManager(
    val store: ServerInstanceStore,
    private val config: ServerGuardConfig,
    private val paperApiClient: PaperApiClient,
    private val downloadService: PaperDownloadService,
    private val eulaService: EulaService,
    private val serverPropertiesStore: ServerPropertiesStore,
    private val pluginProvisioner: AgentPluginProvisioner,
    private val logPublisher: (LogEntry) -> Unit = {},
    private val agentConnectedProvider: (String) -> Boolean = { false },
    private val enginePortProvider: EnginePortProvider = EnginePortProvider { 8080 },
    private val secretRegistrar: (String) -> Unit = {},
    private val auditHook: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    private val managedJavaManager: ManagedJavaRuntimeManager? = null,
    private val platformCatalog: com.aluer.selfhost.platform.PlatformCatalogService? = null,
    private val geyserProvisioner: GeyserProvisioner = GeyserProvisioner(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val logger = LoggerFactory.getLogger(ServerInstanceManager::class.java)
    private val iconStore = ServerIconStore()
    private val addonManager = ServerAddonManager()
    private val instances = ConcurrentHashMap<String, ManagedInstance>()
    private val restarting = ConcurrentHashMap<String, AtomicBoolean>()
    private val restartExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-instance-restart").apply { isDaemon = true }
    }
    private val geyserTasks = ConcurrentHashMap<String, GeyserTask>()
    private val geyserExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-geyser-install").apply { isDaemon = true }
    }

    /** 单个实例的异步 Geyser 安装任务状态。 */
    private class GeyserTask(val restartRequested: Boolean) {
        val cancel = AtomicBoolean(false)
        @Volatile var running: Boolean = true
        @Volatile var message: String = "准备安装 Geyser…"
        @Volatile var progressPercent: Int = 0
        @Volatile var error: String? = null
        @Volatile var logs: List<String> = emptyList()
        val done = CountDownLatch(1)

        fun update(progress: Int? = null, nextMessage: String? = null) {
            synchronized(this) {
                if (progress != null) progressPercent = progress.coerceIn(0, 100)
                if (nextMessage != null) message = nextMessage
            }
        }

        fun appendLog(level: String, line: String) {
            synchronized(this) {
                logs = (logs + "[$level] $line").takeLast(120)
            }
        }

        fun finish(nextMessage: String, failure: String? = null) {
            synchronized(this) {
                running = false
                message = nextMessage
                error = failure
                if (failure == null) progressPercent = 100
            }
        }
    }

    /** 单个实例的运行时组件集合。 */
    inner class ManagedInstance(val id: String) {
        val logSink: SelfHostLogSink = SelfHostLogSink { entry ->
            val withInstance = entry.copy(fields = entry.fields + mapOf("instanceId" to id))
            try {
                logPublisher(withInstance)
            } catch (_: Throwable) {
                // 日志发布失败不影响实例运行
            }
        }

        val processManager: MinecraftServerProcessManager = MinecraftServerProcessManager(
            logSink = logSink,
            defaultStartupTimeoutSeconds = config.selfhost.startupTimeoutSeconds.toLong().takeIf { it > 0 } ?: 600L,
        )

        val rconClient: RconClient = RconClient(config)

        val rconTakeover: RconTakeoverService = RconTakeoverService(
            config = config,
            rconClient = rconClient,
            logSink = logSink,
            secretRegistrar = secretRegistrar,
            auditHook = auditHook,
            syncCoreConfig = store.defaultInstanceId() == id,
        )

        val setupService: SelfHostedSetupService = SelfHostedSetupService(
            config = config,
            stateStore = store.stateRepository(id),
            paperApiClient = paperApiClient,
            downloadService = downloadService,
            eulaService = eulaService,
            serverPropertiesStore = serverPropertiesStore,
            pluginProvisioner = pluginProvisioner,
            processManager = processManager,
            rconTakeover = rconTakeover,
            logSink = logSink,
            agentConnectedProvider = agentConnectedProvider,
            enginePortProvider = enginePortProvider,
            secretRegistrar = secretRegistrar,
            clock = clock,
            defaultServerDirProvider = {
                store.get(id)?.state?.serverDir
                    ?: store.serverRoot.resolve(id).toAbsolutePath().normalize().toString()
            },
            managedJavaManager = managedJavaManager,
            platformCatalog = platformCatalog,
            geyserProvisioner = geyserProvisioner,
            portReservedProvider = {
                store.list().asSequence()
                    .filter { it.id != id }
                    .flatMap { sequenceOf(it.state.serverPort, it.state.rconPort) }
                    .filter { it in 1..65535 }
                    .toSet()
            },
        )

        fun shutdown() {
            runCatching { setupService.shutdown() }
            runCatching { rconTakeover.shutdown() }
            runCatching { processManager.shutdown() }
            runCatching { rconClient.close() }
        }
    }

    fun ensureDefaultInstance(): ServerInstance = store.ensureDefaultInstance()

    /** 旧单实例 API 使用的默认实例服务。 */
    fun defaultSetupService(): SelfHostedSetupService = managed(store.ensureDefaultInstance().id).setupService

    fun managed(id: String): ManagedInstance = instances.computeIfAbsent(id) { ManagedInstance(it) }

    fun listInstances(): List<ServerInstance> {
        val list = store.list()
        val defaultId = store.defaultInstanceId()
        return list.sortedWith(compareBy<ServerInstance> { it.id != defaultId }.thenBy { it.createdAt }.thenBy { it.id })
    }

    fun getInstance(id: String): ServerInstance? = store.get(id)

    /** 是否存在正在运行的托管实例进程；供监控循环在服务端启动前跳过采集与告警。 */
    fun hasRunningInstance(): Boolean = instances.values.any { managed ->
        runCatching { managed.processManager.isRunning() }.getOrDefault(false)
    }

    fun instanceDto(instance: ServerInstance): ServerInstanceDto {
        val managed = managed(instance.id)
        val status = managed.setupService.status()
        val hasProcess = managed.processManager.isRunning()
        val rconConnected = managed.rconTakeover.isConnected() || status.rconConnected
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val gameVersion = instance.state.gameVersion.ifBlank { instance.state.paperVersion }
        return ServerInstanceDto(
            id = instance.id,
            name = instance.name,
            phase = status.phase,
            paperVersion = gameVersion,
            paperBuild = status.paperBuild ?: instance.state.paperBuild,
            serverDir = status.serverDir.ifBlank { instance.state.serverDir },
            serverRunning = hasProcess || status.serverRunning,
            rconConnected = rconConnected,
            agentConnected = status.agentConnected,
            agentId = status.agentId.ifBlank { instance.state.agentId },
            serverPort = status.serverPort,
            rconPort = status.rconPort ?: instance.state.rconPort,
            memoryMb = status.memoryMb,
            autoStart = status.autoStart,
            lastError = status.lastError ?: instance.state.lastError,
            activeJob = status.activeJob,
            job = status.job ?: status.activeJob,
            eulaAcceptedAt = status.eulaAcceptedAt ?: instance.state.eulaAcceptedAt,
            javaPath = status.javaPath.ifBlank { instance.state.javaPath },
            managedJava = instance.managedJava || isManagedJavaPath(status.javaPath.ifBlank { instance.state.javaPath }),
            jvmFlags = instance.state.jvmFlags,
            createdAt = instance.createdAt,
            updatedAt = instance.updatedAt,
            default = store.defaultInstanceId() == instance.id,
            enabled = config.selfhost.isEnabled(),
            platform = platform.id,
            gameVersion = gameVersion,
            loaderVersion = instance.state.loaderVersion,
            supportsRcon = platform.supportsRcon,
            supportsAgent = platform.supportsAgent,
            requiresEula = platform.requiresEula,
            configFormat = platform.configFormat,
            addonKind = platform.addonKind,
            addonDirectory = platform.addonDirectory,
            proxy = platform.proxy,
        )
    }

    fun listDtos(): List<ServerInstanceDto> = listInstances().map { instanceDto(it) }

    fun createDocumented(request: ServerCreateInstanceRequest): ServerInstanceDto {
        val instance = createInstance(request)
        return instanceDto(instance)
    }

    fun createInstance(request: ServerCreateInstanceRequest): ServerInstance {
        val requestedId = request.id.trim().takeIf { it.isNotEmpty() }
        if (requestedId != null) ServerInstanceStore.validateInstanceId(requestedId)
        val memory = request.memoryMb.takeIf { it > 0 } ?: config.selfhost.defaultMemoryMb.coerceAtLeast(256)
        if (memory < MinecraftServerProcessManager.MIN_MEMORY_MB || memory > MinecraftServerProcessManager.MAX_MEMORY_MB) {
            throw SetupValidationException("内存设置超出范围（${MinecraftServerProcessManager.MIN_MEMORY_MB}-${MinecraftServerProcessManager.MAX_MEMORY_MB} MB）: $memory")
        }
        request.serverPort?.let { if (it !in 1..65535) throw SetupValidationException("serverPort 无效: $it") }
        request.rconPort?.let { if (it !in 1..65535) throw SetupValidationException("rconPort 无效: $it") }
        val platform = ServerPlatform.fromIdOrDefault(request.platform)
        val version = request.gameVersion.trim().ifEmpty { request.paperVersion.trim() }
        if (version.isNotEmpty()) validateSupportedVersion(platform, version)
        val loaderVersion = request.loaderVersion.trim()
        // 部署前探测其他实例与真实本机端口占用；冲突时自动向后选择可用端口。
        val reservedPorts = store.list().asSequence()
            .flatMap { sequenceOf(it.state.serverPort, it.state.rconPort) }
            .filter { it in 1..65535 }
            .toMutableSet()
        fun choosePort(preferred: Int, field: String): Int {
            val selected = try {
                PortAllocator.selectAvailable(preferred, reservedPorts)
            } catch (e: IllegalStateException) {
                throw SetupException("无法为 $field 分配空闲端口", 500, e)
            }
            reservedPorts += selected
            return selected
        }
        val allocatedServerPort = choosePort(request.serverPort ?: 25565, "serverPort")
        val allocatedRconPort = choosePort(request.rconPort ?: 25575, "rconPort")
        val created = store.create(
            name = request.name.ifBlank { request.id.ifBlank { "${platform.displayName} 实例" } },
            id = requestedId,
            memoryMb = memory,
            serverPort = allocatedServerPort,
            rconPort = allocatedRconPort,
            autoStart = request.autoStart,
            paperVersion = version,
            platform = platform.id,
            gameVersion = version,
            loaderVersion = loaderVersion,
        )
        return created
    }

    fun updateInstance(id: String, request: ServerUpdateInstanceRequest): ServerInstance {
        val existing = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        val managed = instances[id]
        val running = managed?.processManager?.isRunning() == true
        val activeJob = managed?.setupService?.status()?.activeJob != null
        if (running || activeJob) {
            throw SetupConflictException("实例运行中或有任务进行中，无法修改配置")
        }
        val newState = existing.state.copy(
            memoryMb = (request.memoryMb ?: existing.state.memoryMb).also {
                if (it < MinecraftServerProcessManager.MIN_MEMORY_MB || it > MinecraftServerProcessManager.MAX_MEMORY_MB) {
                    throw SetupValidationException("内存设置超出范围: $it")
                }
            },
            serverPort = request.serverPort ?: existing.state.serverPort,
            rconPort = request.rconPort ?: existing.state.rconPort,
            autoStart = request.autoStart ?: existing.state.autoStart,
            jvmFlags = request.jvmFlags?.let { MinecraftServerProcessManager.validateJvmFlags(it) } ?: existing.state.jvmFlags,
        )
        store.validatePorts(newState.serverPort, newState.rconPort, excludeId = id)
        val updated = existing.copy(
            name = request.name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
            state = newState,
        )
        val saved = store.update(updated)
        instances[id]?.setupService?.updateInstanceParameters(
            memoryMb = newState.memoryMb,
            serverPort = newState.serverPort,
            rconPort = newState.rconPort,
            autoStart = newState.autoStart,
            jvmFlags = newState.jvmFlags,
        )
        return saved
    }

    /** 删除实例（可选删除实例目录）；运行中或任务进行中不允许删除。 */
    fun deleteInstance(id: String, deleteFiles: Boolean = false): Boolean {
        val instance = store.get(id) ?: return false
        ensureNoGeyserTask(id)
        val managed = instances[id]
        if (managed != null) {
            val status = managed.setupService.status()
            if (status.activeJob != null || managed.processManager.isRunning()) {
                throw SetupConflictException("实例运行中或有任务进行中，请先停止后再删除")
            }
        }
        instances.remove(id)?.shutdown()
        val deleted = store.delete(id)
        if (deleted && deleteFiles) {
            val dir = runCatching { Path.of(instance.state.serverDir).toAbsolutePath().normalize() }.getOrNull()
            val root = store.serverRoot.toAbsolutePath().normalize()
            if (dir != null && dir.startsWith(root) && dir != root) {
                deleteRecursively(dir)
            } else {
                logger.warn("跳过删除实例目录（不在 Aluer server 目录内）: {}", instance.state.serverDir)
            }
        }
        return deleted
    }

    fun setDefaultInstance(id: String): Boolean = store.setDefault(id)

    /** 开始下载/安装新版本 JAR（新实例首次安装）。 */
    fun startDownload(id: String, request: ServerDownloadRequest): ServerOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        val managed = managed(id)
        if (managed.processManager.isRunning()) {
            throw SetupConflictException("服务端正在运行，请先停止服务端再下载新版本")
        }
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        if (!request.platform.isNullOrBlank()) {
            val requested = ServerPlatform.fromId(request.platform)
                ?: throw SetupValidationException("不支持的平台: ${request.platform}")
            if (requested != platform) throw SetupValidationException("不支持原地切换平台，请新建实例")
        }
        val version = (request.gameVersion ?: request.version).trim().ifEmpty { request.version.trim() }
        if (version.isEmpty()) throw SetupValidationException("缺少服务端版本 (gameVersion/version)")
        validateSupportedVersion(platform, version)
        // 端口是否被本机占用由 setupService 在启动下载前自动探测并改选，避免直接拒绝部署。
        val sp = request.serverPort ?: instance.state.serverPort
        val rp = request.rconPort ?: instance.state.rconPort
        val memory = request.memoryMb ?: instance.state.memoryMb
        val serverDir = instance.state.serverDir.ifBlank { store.serverRoot.resolve(id).toAbsolutePath().normalize().toString() }
        val result = managed.setupService.startDownload(
            DownloadRequestDto(
                version = version,
                buildId = request.buildId,
                serverDir = serverDir,
                memoryMb = memory,
                serverPort = sp,
                rconPort = rp,
                javaPath = request.javaPath,
                platform = platform.id,
                loaderVersion = request.loaderVersion.orEmpty(),
                installGeyser = request.installGeyser,
                installFloodgate = request.installFloodgate,
                geyserBedrockPort = request.geyserBedrockPort,
            ),
        )
        return ServerOperationResponse(
            status = "ok",
            message = result.message ?: "已开始下载 ${platform.displayName} $version",
            instance = store.get(id)?.let { instanceDto(it) },
            jobId = result.job?.id,
        )
    }

    /**
     * 切换已有实例的 Paper 版本/build：停止服务端 → 下载新 JAR（失败回滚旧状态）→ 保留世界与配置。
     */
    fun switchVersion(id: String, request: ServerDownloadRequest): ServerOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        val managed = managed(id)
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        if (!request.platform.isNullOrBlank()) {
            val requested = ServerPlatform.fromId(request.platform)
                ?: throw SetupValidationException("不支持的平台: ${request.platform}")
            if (requested != platform) throw SetupValidationException("不支持原地切换平台，请新建实例")
        }
        val version = (request.gameVersion ?: request.version).trim().ifEmpty { request.version.trim() }
        if (version.isEmpty()) throw SetupValidationException("缺少服务端版本 (gameVersion/version)")
        validateSupportedVersion(platform, version)
        val currentStatus = managed.setupService.status()
        if (currentStatus.activeJob != null) throw SetupConflictException("已有任务正在进行")
        if (instance.state.jarName.isBlank() || instance.state.eulaAcceptedAt == null) {
            throw SetupConflictException("实例尚未完成初始化，请先完成首次安装")
        }
        if (managed.processManager.isRunning()) {
            managed.setupService.stopServer()
        }
        val oldState = store.get(id)?.state ?: instance.state
        val sp = request.serverPort ?: oldState.serverPort
        val rp = request.rconPort ?: oldState.rconPort
        store.validatePorts(sp, rp, excludeId = id)
        val memory = request.memoryMb ?: oldState.memoryMb
        val serverDir = oldState.serverDir.ifBlank { store.serverRoot.resolve(id).toAbsolutePath().normalize().toString() }
        val result = managed.setupService.startDownload(
            DownloadRequestDto(
                version = version,
                buildId = request.buildId,
                serverDir = serverDir,
                memoryMb = memory,
                serverPort = sp,
                rconPort = rp,
                javaPath = request.javaPath,
                platform = platform.id,
                loaderVersion = request.loaderVersion.orEmpty(),
            ),
            preserveEula = oldState.eulaAcceptedAt != null,
            rollbackOnFailure = oldState,
        )
        return ServerOperationResponse(
            status = "ok",
            message = result.message ?: "已开始切换到 ${platform.displayName} $version",
            instance = store.get(id)?.let { instanceDto(it) },
            jobId = result.job?.id,
        )
    }

    fun agreeEula(id: String): ServerOperationResponse {
        val managed = managedRequire(id)
        val result = managed.setupService.agreeEula()
        return ServerOperationResponse(
            status = "ok",
            message = result.message ?: "已同意 EULA，开始初始化服务端",
            instance = store.get(id)?.let { instanceDto(it) },
            jobId = result.job?.id,
        )
    }

    fun declineEula(id: String): ServerInstanceDto {
        managedRequire(id).setupService.declineEula()
        return store.get(id)?.let { instanceDto(it) } ?: throw SetupValidationException("未找到实例: $id")
    }

    fun initialize(id: String): ServerOperationResponse {
        val managed = managedRequire(id)
        val result = managed.setupService.initialize()
        return ServerOperationResponse(
            status = "ok",
            message = result.message ?: "开始初始化服务端",
            instance = store.get(id)?.let { instanceDto(it) },
            jobId = result.job?.id,
        )
    }

    /** 中断当前实例的下载/初始化/启动任务。 */
    fun cancelTask(id: String): ServerOperationResponse {
        val managed = managedRequire(id)
        val cancelled = managed.setupService.cancelActiveTask()
        return ServerOperationResponse(
            status = "ok",
            message = if (cancelled) "已请求中断任务" else "当前没有可中断的任务",
            instance = store.get(id)?.let { instanceDto(it) },
        )
    }

    /** 兼容旧接口：等价于中断当前任务。 */
    fun cancelDownload(id: String): ServerOperationResponse = cancelTask(id)

    fun startServer(id: String): ServerOperationResponse {
        ensureNoGeyserTask(id)
        val managed = managedRequire(id)
        val result = managed.setupService.startServer()
        return ServerOperationResponse(
            status = "ok",
            message = result.message ?: "已提交启动服务端任务",
            instance = store.get(id)?.let { instanceDto(it) },
            jobId = result.job?.id,
        )
    }

    fun stopServer(id: String): ServerOperationResponse {
        ensureNoGeyserTask(id)
        val managed = managedRequire(id)
        val status = managed.setupService.stopServer()
        return ServerOperationResponse(
            status = "ok",
            message = if (status.serverRunning) "服务端仍在停止中" else "服务端已停止",
            instance = store.get(id)?.let { instanceDto(it) },
        )
    }

    /** 异步重启：停止当前进程后重新启动并重新接管 RCON；结果通过实例状态轮询查看。 */
    fun restartServer(id: String): ServerOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        val managed = managed(id)
        val status = managed.setupService.status()
        if (status.activeJob != null) throw SetupConflictException("已有任务正在进行")
        if (instance.state.jarName.isBlank() || instance.state.eulaAcceptedAt == null) {
            throw SetupConflictException("实例尚未初始化，无法重启")
        }
        val flag = restarting.computeIfAbsent(id) { AtomicBoolean(false) }
        if (!flag.compareAndSet(false, true)) {
            throw SetupConflictException("实例正在重启中")
        }
        restartExecutor.execute {
            try {
                if (managed.processManager.isRunning() || managed.rconTakeover.isConnected()) {
                    runCatching { managed.setupService.stopServer() }
                        .onFailure { publishConsole(managed, LogLevels.ERROR, "重启前停止服务端失败: ${it.message}") }
                }
                if (config.selfhost.isEnabled()) {
                    managed.setupService.startServer()
                }
            } catch (e: Exception) {
                publishConsole(managed, LogLevels.ERROR, "重启服务端失败: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                flag.set(false)
            }
        }
        audit("system", "RESTART_INSTANCE", "instance=$id")
        return ServerOperationResponse(
            status = "ok",
            message = "已提交重启任务",
            instance = store.get(id)?.let { instanceDto(it) },
        )
    }

    // ─── Geyser / Floodgate ────────────────────────────

    /** 部署向导用：按平台与游戏版本解析 Geyser/Floodgate 上游可用性。 */
    fun geyserAvailability(platform: ServerPlatform, gameVersion: String): GeyserStatusDto =
        geyserProvisioner.availability(platform, gameVersion)

    /** 读取实例 Geyser/Floodgate 状态、自动配置与上游可用性。 */
    fun geyserStatus(id: String): GeyserStatusDto = geyserStatusInternal(id, resolveAvailability = true)

    private fun geyserStatusInternal(id: String, resolveAvailability: Boolean): GeyserStatusDto {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val managed = managed(id)
        val state = instance.state
        val platform = ServerPlatform.fromIdOrDefault(state.platform)
        val gameVersion = state.gameVersion.ifBlank { state.paperVersion }
        val task = geyserTasks[id]
        val base = geyserProvisioner.status(
            serverDir = resolveServerDir(instance),
            platform = platform,
            gameVersion = gameVersion,
            serverPort = state.serverPort,
            serverRunning = managed.processManager.isRunning(),
            resolveAvailability = resolveAvailability && task?.running != true,
        )
        return overlayGeyserTask(base.copy(instanceId = id), task)
    }

    /**
     * 异步安装/更新 Geyser（可选 Floodgate）并自动配置。
     *
     * <p>运行中的实例必须显式 `restart=true`：任务先优雅停止服务端，再安装并在完成后重启。
     * [wait] 为 true 时阻塞到任务结束（CLI 使用），否则立即返回并可通过 [geyserStatus] 轮询进度。</p>
     */
    fun installGeyser(id: String, request: GeyserInstallRequest, wait: Boolean = false): GeyserOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val managed = managed(id)
        val state = instance.state
        val platform = ServerPlatform.fromIdOrDefault(state.platform)
        val serverDir = resolveServerDir(instance)
        val gameVersion = state.gameVersion.ifBlank { state.paperVersion }
        val bedrockPort = request.bedrockPort ?: GeyserProvisioner.DEFAULT_BEDROCK_PORT
        geyserProvisioner.validateInstallRequest(platform, state.serverPort, state.rconPort, request.floodgate, bedrockPort)

        if (managed.setupService.status().activeJob != null) {
            throw SetupConflictException("实例已有下载/初始化任务正在进行，请等待完成后再安装 Geyser")
        }
        val running = managed.processManager.isRunning() || managed.rconTakeover.isConnected()
        if (running && !request.restart) {
            throw SetupConflictException("服务端正在运行，请先停止服务端，或勾选自动重启后再安装 Geyser")
        }
        if (geyserTasks[id]?.running == true) {
            throw SetupConflictException("该实例已有 Geyser 安装任务正在进行")
        }

        val task = GeyserTask(restartRequested = running && request.restart)
        geyserTasks[id] = task
        geyserExecutor.execute {
            fun publish(level: String, line: String) {
                task.appendLog(level, line)
                publishInstallerLog(
                    managed.logSink,
                    LogLevels.normalize(level),
                    "[Geyser] $line",
                    fields = mapOf("console" to "true"),
                )
            }
            try {
                if (task.cancel.get()) throw SetupException("Geyser 安装已中断", 499)
                if (running) {
                    task.update(2, "停止服务端以安装 Geyser…")
                    publish("INFO", "正在优雅停止服务端…")
                    managed.setupService.stopServer()
                    if (managed.processManager.isRunning()) {
                        throw SetupException("服务端未能在安装前停止，已取消 Geyser 安装", 500)
                    }
                    publish("INFO", "服务端已停止")
                }
                val report = geyserProvisioner.install(
                    serverDir = serverDir,
                    platform = platform,
                    gameVersion = gameVersion,
                    serverPort = state.serverPort,
                    options = GeyserInstallOptions(request.floodgate, bedrockPort),
                    rconPort = state.rconPort,
                    log = { level, line -> publish(level, line) },
                    progress = { percent, message -> task.update(percent, message) },
                    cancel = task.cancel,
                )
                if (task.cancel.get()) throw SetupException("Geyser 安装已中断", 499)
                val summary = geyserInstallSummary(report)
                if (running) {
                    task.update(99, "重新启动服务端…")
                    publish("INFO", "Geyser 配置完成，正在重新启动服务端…")
                    managed.setupService.startServer()
                }
                task.finish(if (running) "$summary，已提交服务端重启任务" else summary)
                publish("INFO", if (running) "$summary，已提交服务端重启任务" else summary)
                audit("system", "GEYSER_INSTALL", "instance=$id floodgate=${request.floodgate} port=$bedrockPort")
            } catch (e: Exception) {
                if (task.cancel.get()) {
                    val message = "Geyser 安装已中断"
                    task.finish(message, message)
                    publish("WARN", message)
                    if (running && !managed.processManager.isRunning()) {
                        runCatching {
                            managed.setupService.startServer()
                            publish("INFO", "已提交服务端重新启动任务")
                        }.onFailure { failure ->
                            publish("WARN", "Geyser 中断后重新启动服务端失败: ${failure.message ?: failure.javaClass.simpleName}")
                        }
                    }
                } else {
                    val message = e.message ?: e.javaClass.simpleName
                    task.finish("Geyser 安装失败", message)
                    publish("ERROR", "Geyser 安装失败: $message")
                }
            } finally {
                task.done.countDown()
            }
        }

        if (wait) {
            val finished = try {
                task.done.await(15, TimeUnit.MINUTES)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw SetupException("等待 Geyser 安装被中断", 499, e)
            }
            if (!finished) throw SetupException("等待 Geyser 安装超时（15 分钟）", 504)
            task.error?.let { throw SetupException("Geyser 安装失败: $it", 500) }
            return GeyserOperationResponse(
                status = "ok",
                message = task.message,
                geyser = geyserStatusInternal(id, resolveAvailability = false),
            )
        }
        return GeyserOperationResponse(
            status = "started",
            message = "已开始安装 Geyser${if (request.floodgate) " 与 Floodgate" else ""}",
            geyser = geyserStatus(id),
        )
    }

    /** 中断正在进行的 Geyser 安装任务。 */
    fun cancelGeyser(id: String): GeyserOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val task = geyserTasks[id] ?: throw SetupValidationException("该实例没有进行中的 Geyser 安装任务")
        if (!task.running) throw SetupConflictException("Geyser 安装任务已结束")
        task.cancel.set(true)
        task.update(nextMessage = "正在中断 Geyser 安装…")
        return GeyserOperationResponse(
            status = "ok",
            message = "已请求中断 Geyser 安装",
            geyser = geyserStatus(instance.id),
        )
    }

    /** 卸载 Geyser/Floodgate（默认保留配置目录），运行中禁止卸载。 */
    fun uninstallGeyser(id: String, removeConfig: Boolean = false): GeyserOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val managed = managed(id)
        if (managed.processManager.isRunning() || managed.rconTakeover.isConnected()) {
            throw SetupConflictException("服务端正在运行，请先停止服务端后再卸载 Geyser/Floodgate")
        }
        if (managed.setupService.status().activeJob != null) {
            throw SetupConflictException("实例已有任务正在进行")
        }
        if (geyserTasks[id]?.running == true) throw SetupConflictException("Geyser 安装任务正在进行")
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val removed = geyserProvisioner.uninstall(resolveServerDir(instance), platform, removeConfig)
        geyserTasks.remove(id)
        val message = "已卸载 Geyser/Floodgate（删除 $removed 个文件${if (removeConfig) "与配置目录" else "，配置已保留"}）"
        publishInstallerLog(
            managed.logSink,
            LogLevels.INFO,
            "[Geyser] $message",
            fields = mapOf("console" to "true"),
        )
        audit("system", "GEYSER_UNINSTALL", "instance=$id removeConfig=$removeConfig removed=$removed")
        return GeyserOperationResponse(
            status = "ok",
            message = message,
            geyser = geyserStatusInternal(id, resolveAvailability = false),
        )
    }

    private fun overlayGeyserTask(base: GeyserStatusDto, task: GeyserTask?): GeyserStatusDto {
        if (task == null) return base
        return base.copy(
            installing = task.running,
            installProgressPercent = task.progressPercent,
            installMessage = task.message,
            installError = task.error,
            installLogs = task.logs.toList(),
            restartRequired = base.restartRequired || (task.restartRequested && task.running),
        )
    }

    private fun geyserInstallSummary(report: GeyserInstallReport): String = buildString {
        append("Geyser ${report.geyser.versionLabel} 已安装并自动配置（Bedrock ${report.bedrockPort}，auth-type=${report.authType}）")
        report.floodgate?.let { append("；Floodgate ${it.versionLabel} 已安装") }
        if (report.floodgateKeyPending) append("；首次启动后如基岩玩家无法连接请重启服务端一次")
    }

    fun executeConsoleCommand(id: String, command: String): ServerCommandResponse {
        val cleaned = validateCommand(command, 1024)
        val managed = managedRequire(id)
        val executed = executeOnInstance(managed, cleaned)
        publishConsole(managed, LogLevels.INFO, "> $cleaned")
        if (executed.output.isNotBlank()) {
            publishConsole(managed, LogLevels.INFO, executed.output.take(4000))
        }
        audit("console", "CONSOLE_COMMAND", "instance=$id command=${cleaned.take(200)}")
        return ServerCommandResponse(
            command = cleaned,
            output = executed.output,
            transport = executed.transport,
            ok = true,
        )
    }

    fun broadcast(id: String, message: String): ServerCommandResponse {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) throw SetupValidationException("广播内容不能为空")
        if (trimmed.length > 512) throw SetupValidationException("广播内容过长（最多 512 字符）")
        val singleLine = sanitizeText(trimmed, 512)
        if (singleLine.isEmpty()) throw SetupValidationException("广播内容不能为空")
        val command = "say $singleLine"
        val managed = managedRequire(id)
        val executed = executeOnInstance(managed, command)
        publishConsole(managed, LogLevels.INFO, "[广播] $singleLine")
        audit("console", "BROADCAST", "instance=$id message=${singleLine.take(200)}")
        return ServerCommandResponse(command = command, output = executed.output, transport = executed.transport, ok = true)
    }

    fun listPlayers(id: String): ServerPlayersResponse {
        val managed = managedRequire(id)
        val response = try {
            executeOnInstance(managed, "list")
        } catch (e: Exception) {
            return ServerPlayersResponse(available = false, raw = e.message.orEmpty())
        }
        val raw = response.output.trim()
        if (raw.isEmpty()) return ServerPlayersResponse(available = false, raw = "")
        return parsePlayerList(raw)
    }

    fun playerAction(id: String, player: String, request: ServerPlayerActionRequest): ServerPlayerActionResponse {
        val name = player.trim()
        val action = request.action.trim().lowercase()
        val reason = sanitizeText(request.reason, 120)
        val value = sanitizeText(request.value, 80)
        val targetIsIp = action == "ban-ip" || action == "pardon-ip"
        if (targetIsIp && isIpAddress(name)) {
            // IP 目标允许
        } else {
            validatePlayerName(name)
        }
        val command = when (action) {
            "kick" -> "kick $name${if (reason.isNotEmpty()) " $reason" else ""}"
            "ban" -> "ban $name${if (reason.isNotEmpty()) " $reason" else ""}"
            "ban-ip" -> "ban-ip $name${if (reason.isNotEmpty()) " $reason" else ""}"
            "pardon" -> "pardon $name"
            "pardon-ip" -> "pardon-ip $name"
            "op" -> "op $name"
            "deop" -> "deop $name"
            "whitelist-add" -> "whitelist add $name"
            "whitelist-remove" -> "whitelist remove $name"
            "kill" -> "kill $name"
            "gamemode" -> {
                val mode = value.ifEmpty { "survival" }
                if (!Regex("(?i)^(survival|creative|adventure|spectator|[0-3])$").matches(mode)) {
                    throw SetupValidationException("不支持的 gamemode: $mode")
                }
                "gamemode $mode $name"
            }
            "teleport" -> {
                if (value.isBlank()) throw SetupValidationException("teleport 需要目标参数（value）")
                "tp $name $value"
            }
            else -> throw SetupValidationException("不支持的玩家操作: $action")
        }
        val managed = managedRequire(id)
        val executed = executeOnInstance(managed, command)
        publishConsole(managed, LogLevels.INFO, "[玩家操作] $command")
        if (executed.output.isNotBlank()) publishConsole(managed, LogLevels.INFO, executed.output.take(2000))
        audit(name, "PLAYER_${action.uppercase().replace('-', '_')}", "instance=$id output=${executed.output.take(160)}")
        return ServerPlayerActionResponse(
            action = action,
            player = name,
            command = command,
            output = executed.output,
            ok = true,
        )
    }

    fun whitelist(id: String, action: String): ServerCommandResponse {
        val command = when (action.trim().lowercase()) {
            "on" -> "whitelist on"
            "off" -> "whitelist off"
            "list" -> "whitelist list"
            else -> throw SetupValidationException("不支持的 whitelist 操作: $action（on/off/list）")
        }
        val managed = managedRequire(id)
        val executed = executeOnInstance(managed, command)
        audit("console", "WHITELIST_${action.uppercase()}", "instance=$id")
        return ServerCommandResponse(command = command, output = executed.output, transport = executed.transport, ok = true)
    }

    // ─── 服务器配置（server.properties）与图标（server-icon.png） ───

    /** 读取实例平台配置（server.properties 或 velocity.toml，不包含 RCON/密钥受保护键）与服务器图标信息。 */
    fun getServerConfig(id: String): ServerConfigDto {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val serverDir = resolveServerDir(instance)
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val icon = iconStore.read(serverDir)?.toDto() ?: ServerIconInfoDto()
        val running = instances[id]?.processManager?.isRunning() == true
        if (platform.configFormat == "toml") {
            val raw = VelocityConfigStore.read(serverDir)
            val safe = raw.filterKeys { it !in VELOCITY_PROTECTED_KEYS }
            return ServerConfigDto(
                instanceId = id,
                serverDir = serverDir.toString(),
                running = running,
                serverPort = instance.state.serverPort,
                rconPort = instance.state.rconPort,
                properties = safe,
                entries = velocityEntries(safe),
                icon = icon,
            )
        }
        val rawProperties = serverPropertiesStore.read(serverDir)
        val safeProperties = rawProperties.filterKeys { it !in ServerPropertiesSchema.PROTECTED_KEYS }
        return ServerConfigDto(
            instanceId = id,
            serverDir = serverDir.toString(),
            running = running,
            serverPort = instance.state.serverPort,
            rconPort = instance.state.rconPort,
            properties = safeProperties,
            entries = ServerPropertiesSchema.entries(safeProperties),
            icon = icon,
        )
    }

    private fun velocityEntries(props: Map<String, String>): List<ServerConfigEntryDto> {
        val defs = listOf(
            Triple("motd", "string", "代理 MOTD（服务器简介）"),
            Triple("online-mode", "boolean", "正版验证"),
            Triple("show-max-players", "int", "服务器列表显示最大玩家数"),
            Triple("player-info-forwarding-mode", "enum", "玩家信息转发模式"),
        )
        val result = ArrayList<ServerConfigEntryDto>()
        for ((key, type, label) in defs) {
            val value = props[key] ?: when (key) {
                "motd" -> "A Velocity Server"
                "online-mode" -> "true"
                "show-max-players" -> "500"
                "player-info-forwarding-mode" -> "none"
                else -> ""
            }
            result.add(
                ServerConfigEntryDto(
                    key = key,
                    value = value,
                    type = type,
                    label = label,
                    description = "",
                    group = "velocity",
                    groupTitle = "Velocity 代理设置",
                    options = if (key == "player-info-forwarding-mode") listOf("none", "legacy", "bungeecord", "modern") else emptyList(),
                    minValue = if (key == "show-max-players") 1 else null,
                    maxValue = if (key == "show-max-players") 100000 else null,
                ),
            )
        }
        for ((key, value) in props) {
            if (defs.any { it.first == key }) continue
            result.add(
                ServerConfigEntryDto(
                    key = key, value = value, type = "string", label = key,
                    description = "velocity.toml 其他属性", group = "custom", groupTitle = "其他属性",
                ),
            )
        }
        return result
    }

    /**
     * 修改 server.properties 中的可编辑项（MOTD、online-mode、difficulty、白名单等）。
     *
     * 文件采用保留式合并写入；实例运行中时配置需重启后生效，可传 `restart=true` 自动提交重启任务。
     */
    fun updateServerConfig(id: String, request: ServerConfigUpdateRequest): ServerConfigUpdateResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val managed = instances[id]
        if (managed?.setupService?.status()?.activeJob != null) {
            throw SetupConflictException("实例有任务进行中，无法修改服务器配置")
        }
        val serverDir = resolveServerDir(instance)
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val normalized = LinkedHashMap<String, String>()
        if (platform.configFormat == "toml") {
            for ((key, value) in request.properties) {
                val k = key.trim()
                if (k in VELOCITY_PROTECTED_KEYS) throw SetupValidationException("$k 由 Aluer 实例管理维护，不能通过通用配置修改")
                val v = normalizeVelocityProperty(k, value)
                normalized[k] = v
            }
        } else {
            for ((key, value) in request.properties) {
                normalized[key.trim()] = ServerPropertiesSchema.normalizeProperty(key, value)
            }
        }
        val existing = if (platform.configFormat == "toml") VelocityConfigStore.read(serverDir) else serverPropertiesStore.read(serverDir)
        val changed = LinkedHashMap<String, String>()
        for ((key, value) in normalized) {
            if (existing[key] != value) changed[key] = value
        }
        if (changed.isNotEmpty()) {
            if (platform.configFormat == "toml") VelocityConfigStore.write(serverDir, changed) else serverPropertiesStore.write(serverDir, changed)
            audit("console", "UPDATE_SERVER_CONFIG", "instance=$id keys=${changed.keys.joinToString(",")}")
        }
        val running = managed?.processManager?.isRunning() == true
        val shouldRestart = request.restart && changed.isNotEmpty() && running
        if (shouldRestart) {
            runCatching { restartServer(id) }
                .onFailure { logger.warn("保存服务器配置后自动重启实例 {} 失败: {}", id, it.message) }
        }
        return ServerConfigUpdateResponse(
            status = if (changed.isEmpty()) "unchanged" else "saved",
            restartRequired = running && changed.isNotEmpty(),
            restarting = shouldRestart,
            changedKeys = changed.keys.toList(),
            config = getServerConfig(id),
        )
    }

    /** 设置服务器图标（Base64 PNG，必须为 64x64 且不超过 512 KB）。 */
    fun updateServerIcon(id: String, pngBase64: String, restart: Boolean = false): ServerConfigUpdateResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val managed = instances[id]
        if (managed?.setupService?.status()?.activeJob != null) {
            throw SetupConflictException("实例有任务进行中，无法修改服务器图标")
        }
        val raw = pngBase64.trim()
        val encoded = if (raw.startsWith("data:", ignoreCase = true) && raw.contains("base64,")) {
            raw.substringAfter("base64,").trim()
        } else {
            raw
        }
        if (encoded.isEmpty()) throw SetupValidationException("图标内容不能为空")
        if (encoded.length > 1024 * 1024) throw SetupValidationException("图标文件过大（最多 512 KB）")
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw SetupValidationException("图标 Base64 内容无效", e)
        }
        val serverDir = resolveServerDir(instance)
        val previous = iconStore.read(serverDir)
        val saved = iconStore.save(serverDir, bytes)
        val changed = previous?.sha256 != saved.sha256
        if (changed) audit("console", "UPDATE_SERVER_ICON", "instance=$id size=${saved.bytes.size}")
        return finishIconUpdate(id, changed, restart)
    }

    /** 删除服务器图标 server-icon.png。 */
    fun deleteServerIcon(id: String, restart: Boolean = false): ServerConfigUpdateResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val managed = instances[id]
        if (managed?.setupService?.status()?.activeJob != null) {
            throw SetupConflictException("实例有任务进行中，无法修改服务器图标")
        }
        val serverDir = resolveServerDir(instance)
        val deleted = iconStore.delete(serverDir)
        if (deleted) audit("console", "DELETE_SERVER_ICON", "instance=$id")
        return finishIconUpdate(id, deleted, restart)
    }

    // ─── 插件/模组管理 ────────────────────────────────

    // 受保护 Agent 文件名：Bukkit 插件名 + 各平台原生 Agent Mod 命名约定均在 ServerAddonManager 内按前缀保护。
    private fun protectedAddonNames(): Set<String> = setOf(
        config.minecraft.agentJarName.trim().ifEmpty { "aluer-serverutility-agent-bukkit.jar" },
        AgentPluginProvisioner.DEFAULT_AGENT_JAR_NAME,
        "aluer-serverutility-agent-bukkit.jar",
        "serverguard-agent.jar",
    )

    fun listAddons(id: String): ServerAddonsResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        return addonManager.list(
            resolveServerDir(instance), platform,
            instances[id]?.processManager?.isRunning() == true,
            protectedAddonNames(),
        )
    }

    fun uploadAddon(
        id: String,
        fileName: String,
        input: java.io.InputStream,
        replace: Boolean = false,
        restart: Boolean = false,
    ): ServerAddonOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        if (instances[id]?.setupService?.status()?.activeJob != null) {
            throw SetupConflictException("实例有任务进行中，无法修改插件/模组")
        }
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val serverDir = resolveServerDir(instance)
        val running = instances[id]?.processManager?.isRunning() == true
        val change = addonManager.upload(serverDir, platform, fileName, input, replace, protectedAddonNames())
        audit("console", "ADDON_UPLOAD", "instance=$id file=$fileName")
        return finishAddonChange(id, platform, serverDir, running, change, restart)
    }

    fun toggleAddon(id: String, fileName: String, restart: Boolean = false): ServerAddonOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        if (instances[id]?.setupService?.status()?.activeJob != null) {
            throw SetupConflictException("实例有任务进行中，无法修改插件/模组")
        }
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val serverDir = resolveServerDir(instance)
        val running = instances[id]?.processManager?.isRunning() == true
        val change = addonManager.toggle(serverDir, platform, fileName, protectedAddonNames())
        audit("console", "ADDON_TOGGLE", "instance=$id file=$fileName enabled=${change.enabled}")
        return finishAddonChange(id, platform, serverDir, running, change, restart)
    }

    fun deleteAddon(id: String, fileName: String, restart: Boolean = false): ServerAddonOperationResponse {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        ensureNoGeyserTask(id)
        if (instances[id]?.setupService?.status()?.activeJob != null) {
            throw SetupConflictException("实例有任务进行中，无法修改插件/模组")
        }
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        val serverDir = resolveServerDir(instance)
        val running = instances[id]?.processManager?.isRunning() == true
        val change = addonManager.delete(serverDir, platform, fileName, protectedAddonNames())
        audit("console", "ADDON_DELETE", "instance=$id file=$fileName")
        return finishAddonChange(id, platform, serverDir, running, change, restart)
    }

    fun addonFile(id: String, fileName: String): Path {
        val instance = store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        val platform = ServerPlatform.fromIdOrDefault(instance.state.platform)
        return addonManager.readFile(resolveServerDir(instance), platform, fileName)
    }

    private fun finishAddonChange(
        id: String,
        platform: ServerPlatform,
        serverDir: Path,
        running: Boolean,
        change: ServerAddonManager.AddonChange,
        restart: Boolean,
    ): ServerAddonOperationResponse {
        val changed = change.changedFiles.isNotEmpty()
        val shouldRestart = restart && changed && running
        if (shouldRestart) {
            runCatching { restartServer(id) }
                .onFailure { logger.warn("修改插件/模组后自动重启实例 {} 失败: {}", id, it.message) }
        }
        return ServerAddonOperationResponse(
            status = if (!changed) "unchanged" else "saved",
            message = change.message,
            restartRequired = running && changed,
            restarting = shouldRestart,
            changedFiles = change.changedFiles,
            addons = addonManager.list(serverDir, platform, running, protectedAddonNames()),
        )
    }

    private fun normalizeVelocityProperty(key: String, raw: String): String = when (key) {
        "online-mode" -> when (raw.trim().lowercase()) {
            "true" -> "true"
            "false" -> "false"
            else -> throw SetupValidationException("online-mode 必须为 true/false")
        }
        "show-max-players" -> {
            val n = raw.trim().toIntOrNull() ?: throw SetupValidationException("show-max-players 必须为整数")
            if (n !in 1..100000) throw SetupValidationException("show-max-players 超出范围（1..100000）")
            n.toString()
        }
        "player-info-forwarding-mode" -> {
            val v = raw.trim().lowercase()
            if (v !in setOf("none", "legacy", "bungeecord", "modern")) {
                throw SetupValidationException("player-info-forwarding-mode 仅支持 none/legacy/bungeecord/modern")
            }
            v
        }
        "motd" -> {
            val v = raw.replace("\r\n", "\n").replace("\r", "\n")
            if (v.length > 1024) throw SetupValidationException("motd 过长（最多 1024 字符）")
            v
        }
        else -> {
            if (!Regex("^[A-Za-z0-9_.-]{1,128}$").matches(key)) throw SetupValidationException("非法配置键: $key")
            if (raw.length > 2048) throw SetupValidationException("$key 值过长")
            raw
        }
    }

    /** 读取 server-icon.png 原始字节（供 GET 图标接口）。 */
    fun serverIconBytes(id: String): ByteArray? {
        val instance = store.get(id) ?: return null
        return iconStore.read(resolveServerDir(instance))?.bytes
    }

    private fun finishIconUpdate(id: String, changed: Boolean, restart: Boolean): ServerConfigUpdateResponse {
        val running = instances[id]?.processManager?.isRunning() == true
        val shouldRestart = restart && changed && running
        if (shouldRestart) {
            runCatching { restartServer(id) }
                .onFailure { logger.warn("保存服务器图标后自动重启实例 {} 失败: {}", id, it.message) }
        }
        return ServerConfigUpdateResponse(
            status = if (changed) "saved" else "unchanged",
            restartRequired = running && changed,
            restarting = shouldRestart,
            changedKeys = if (changed) listOf(ServerIconStore.FILE_NAME) else emptyList(),
            config = getServerConfig(id),
        )
    }

    private fun resolveServerDir(instance: ServerInstance): Path {
        val raw = instance.state.serverDir.trim()
        val path = if (raw.isNotEmpty()) Path.of(raw) else store.serverRoot.resolve(instance.id)
        return ServerPropertiesStore.validateServerDirPath(path)
    }

    /** 获取实例当前 RCON 客户端（供测试/诊断）。 */
    fun rconClient(id: String): RconClient = managedRequire(id).rconClient

    fun shutdown() {
        restartExecutor.shutdownNow()
        geyserExecutor.shutdownNow()
        for (managed in instances.values) {
            runCatching { managed.shutdown() }
        }
        instances.clear()
    }

    private fun managedRequire(id: String): ManagedInstance {
        store.get(id) ?: throw SetupValidationException("未找到实例: $id")
        return managed(id)
    }

    private fun ensureNoGeyserTask(id: String) {
        if (geyserTasks[id]?.running == true) {
            throw SetupConflictException("该实例有 Geyser 安装任务正在进行，请等待完成后再操作")
        }
    }

    private data class ConsoleResult(val output: String, val transport: String)

    private fun executeOnInstance(managed: ManagedInstance, command: String): ConsoleResult {
        val rcon = managed.rconClient
        if (managed.rconTakeover.isConnected() || runCatching { rcon.connect() }.getOrDefault(false)) {
            val out = rcon.executeCommand(command)
            return ConsoleResult(out.orEmpty(), "rcon")
        }
        if (managed.processManager.sendCommand(command)) {
            return ConsoleResult("", "console")
        }
        if (!managed.processManager.isRunning()) {
            throw SetupException("服务端未运行，无法执行命令", 409)
        }
        throw SetupException("RCON 未连接且无法写入服务端控制台", 503)
    }

    private fun publishConsole(managed: ManagedInstance, level: String, message: String) {
        publishInstallerLog(managed.logSink, level, message, fields = mapOf("console" to "true"))
    }

    private fun audit(player: String, action: String, details: String) {
        runCatching { auditHook("SERVER_MANAGEMENT", player, action, details) }
    }

    private fun validateSupportedVersion(platform: ServerPlatform, version: String) {
        if (!com.aluer.selfhost.platform.PlatformVersionRules.isValidGameVersion(platform, version)) {
            if (platform.proxy) throw SetupValidationException("无效的 ${platform.displayName} 版本: $version")
            throw SetupValidationException("仅支持 Minecraft 1.17 及以上版本: $version")
        }
    }

    private fun validatePlayerName(name: String) {
        if (!Regex("^[A-Za-z0-9_]{1,16}$").matches(name)) {
            throw SetupValidationException("玩家名不合法: $name（仅允许 1–16 位字母、数字、下划线）")
        }
    }

    private fun isIpAddress(value: String): Boolean =
        Regex("^(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$").matches(value) ||
            value.contains(':') && Regex("^[0-9A-Fa-f:]+$").matches(value)

    private fun sanitizeText(raw: String, maxLength: Int): String =
        raw.replace(Regex("[\\r\\n\\u0000-\\u001f\\u007f]"), " ").trim().take(maxLength)

    private fun validateCommand(raw: String, maxLength: Int): String {
        val command = raw.trim()
        if (command.isEmpty()) throw SetupValidationException("命令不能为空")
        if (command.length > maxLength) throw SetupValidationException("命令过长（最多 $maxLength 字符）")
        if (command.contains('\n') || command.contains('\r') || command.contains('\u0000')) {
            throw SetupValidationException("命令不能包含换行或控制字符")
        }
        return command
    }

    private fun isManagedJavaPath(path: String): Boolean {
        if (path.isBlank()) return false
        val root = AluerPaths.managedJavaRoot().toAbsolutePath().normalize()
        val target = runCatching { Path.of(path).toAbsolutePath().normalize() }.getOrNull() ?: return false
        return target.startsWith(root)
    }

    private fun deleteRecursively(dir: Path) {
        if (!Files.exists(dir)) return
        runCatching {
            Files.walk(dir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
            }
        }
    }

    companion object {
        private val VELOCITY_PROTECTED_KEYS = setOf("bind", "forwarding-secret-file")

        private val PLAYER_LIST_PATTERNS = listOf(
            Regex("(?i)There are (\\d+) of a max(?: of)? (\\d+) players online:?\\s*(.*)"),
            Regex("(?i)There are (\\d+)/(\\d+) players online:?\\s*(.*)"),
        )

        /** 解析 Paper `list` 输出（兼容 1.17+ 常见格式）。 */
        fun parsePlayerList(raw: String): ServerPlayersResponse {
            val text = raw.trim()
            for (pattern in PLAYER_LIST_PATTERNS) {
                val match = pattern.find(text)
                if (match != null) {
                    val count = match.groupValues[1].toIntOrNull() ?: 0
                    val max = match.groupValues[2].toIntOrNull() ?: 0
                    val namesRaw = match.groupValues[3].trim()
                    val names = namesRaw.split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    return ServerPlayersResponse(
                        players = names,
                        count = count,
                        max = max,
                        raw = text,
                        available = true,
                    )
                }
            }
            return ServerPlayersResponse(players = emptyList(), count = 0, max = 0, raw = text, available = false)
        }
    }
}
