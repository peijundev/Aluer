package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.geyser.GeyserInstallOptions
import com.aluer.selfhost.geyser.GeyserInstallReport
import com.aluer.selfhost.geyser.GeyserProvisioner
import com.aluer.selfhost.platform.PlatformArtifactDownloader
import com.aluer.selfhost.platform.PlatformCatalogService
import com.aluer.protocol.setup.DownloadRequestDto
import com.aluer.protocol.setup.JavaRuntimeDto
import com.aluer.protocol.setup.SetupDefaultsDto
import com.aluer.protocol.setup.SetupJobDto
import com.aluer.protocol.setup.SetupJobStatus
import com.aluer.protocol.setup.SetupPhases
import com.aluer.protocol.setup.SetupStatusDto
import com.aluer.util.PortAllocator
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class StartOperationResult(
    val job: SetupJobDto?,
    val status: SetupStatusDto,
    val message: String? = null,
)

/**
 * 自托管服务端安装状态机。
 *
 * 阶段流转：
 * NOT_CONFIGURED → DOWNLOADING → EULA_PENDING → INITIALIZING → STARTING_SERVER → CONNECTING_RCON → READY
 * 任意阶段失败 → FAILED（支持重试）；停止受管服务端 → STOPPED。
 *
 * 设计要点：单后台任务串行执行（下载与初始化互斥）、状态持久化、线程安全状态读取、
 * 通过 [subscribe] 向 SSE 订阅者发布状态变化；所有密钥只写入 0600 状态文件并登记脱敏。
 */
open class SelfHostedSetupService(
    private val config: ServerGuardConfig,
    private val stateStore: SelfHostedStateRepository,
    private val paperApiClient: PaperApiClient,
    private val downloadService: PaperDownloadService,
    private val eulaService: EulaService,
    private val serverPropertiesStore: ServerPropertiesStore,
    private val pluginProvisioner: AgentPluginProvisioner,
    private val processManager: MinecraftServerProcessManager,
    private val rconTakeover: RconTakeoverService,
    private val logSink: SelfHostLogSink = Slf4jSelfHostLogSink,
    private val agentConnectedProvider: (String) -> Boolean = { false },
    private val enginePortProvider: EnginePortProvider = EnginePortProvider { 8080 },
    private val secretRegistrar: (String) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val agentWaitTimeoutSeconds: Long = 15L,
    /** 默认安装目录提供器；由 Spring 装配注入，缺省按 Aluer 所在目录解析。 */
    private val defaultServerDirProvider: () -> String = { DefaultAluerPaths.defaultServerDir() },
    /** 自托管 Java 运行时管理器；为空时使用本地 Java 探测。 */
    private val managedJavaManager: ManagedJavaRuntimeManager? = null,
    /** 多平台版本/构建目录服务；为空时仅支持 PAPER 旧流程。 */
    private val platformCatalog: PlatformCatalogService? = null,
    private val platformDownloader: PlatformArtifactDownloader = PlatformArtifactDownloader(),
    private val geyserProvisioner: GeyserProvisioner = GeyserProvisioner(),
    /** 其他实例已保留的端口；部署时优先避开这些端口，避免与已存在实例冲突。 */
    private val portReservedProvider: () -> Set<Int> = { emptySet() },
) {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(SetupStatusDto) -> Unit>()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "selfhost-setup-worker").apply { isDaemon = true }
    }
    private val shutdownDone = AtomicBoolean(false)

    @Volatile
    private var state: SelfHostedState = SelfHostedState()

    @Volatile
    private var currentJob: SetupJobDto? = null

    @Volatile
    private var taskRunning: Boolean = false

    @Volatile
    private var shuttingDown: Boolean = false

    @Volatile
    private var cancelFlag: AtomicBoolean? = null

    private var activeFuture: Future<*>? = null

    init {
        loadInitialState()
        processManager.onProcessExit = { code, expected -> handleProcessExit(code, expected) }
    }

    // ─── 状态查询与订阅 ─────────────────────────────

    /**
     * 检测可供自托管部署选择的 Java 运行时。
     *
     * 默认合并系统 Java 与 Aluer 托管 Java；`refresh=true` 会绕过缓存重新扫描，
     * 供部署向导的“重新检测”操作使用。
     */
    fun detectJavaRuntimes(refresh: Boolean = false): List<JavaRuntimeDto> {
        val local = runCatching {
            if (refresh) paperApiClient.refreshLocalJavaRuntimes() else paperApiClient.localJavaRuntimes()
        }.getOrDefault(emptyList())
        val managed = runCatching { managedJavaManager?.detectManagedRuntimes().orEmpty() }.getOrDefault(emptyList())
        val combined = LinkedHashMap<String, JavaRuntimeDto>()
        for (runtime in managed + local) {
            val key = runCatching { Path.of(runtime.path).toAbsolutePath().normalize().toString() }
                .getOrElse { runtime.path }
            combined.putIfAbsent(key, runtime)
        }
        return combined.values.sortedWith(
            compareByDescending<JavaRuntimeDto> { it.managed }.thenByDescending { it.majorVersion }.thenBy { it.path },
        )
    }

    open fun status(): SetupStatusDto {
        val snapshot = state
        val job = currentJob
        val runtimes = runCatching { paperApiClient.localJavaRuntimes() }.getOrDefault(emptyList())
        val defaults = buildDefaults()
        val running = runCatching { processManager.isRunning() }.getOrDefault(false)
        val rconConnected = runCatching { rconTakeover.isConnected() }.getOrDefault(false)
        val agentConnected = snapshot.agentId.isNotBlank() &&
            runCatching { agentConnectedProvider(snapshot.agentId) }.getOrDefault(false)
        return SetupStatusDto(
            enabled = config.selfhost.isEnabled(),
            phase = snapshot.phase,
            paperVersion = snapshot.paperVersion,
            paperBuild = snapshot.paperBuild,
            serverDir = snapshot.serverDir,
            serverRunning = running,
            running = running,
            rconConnected = rconConnected,
            rconPort = snapshot.rconPort.takeIf { it > 0 },
            agentConnected = agentConnected,
            agentId = snapshot.agentId,
            lastError = snapshot.lastError,
            activeJob = job,
            job = job,
            defaults = defaults,
            javaRuntimes = runtimes,
            rconPasswordConfigured = snapshot.rconPassword.isNotBlank(),
            eulaAcceptedAt = snapshot.eulaAcceptedAt,
            autoStart = snapshot.autoStart,
            paperChannel = snapshot.paperChannel,
            jarName = snapshot.jarName,
            paperSha256 = snapshot.paperSha256,
            javaPath = snapshot.javaPath,
            memoryMb = snapshot.memoryMb,
            serverPort = snapshot.serverPort,
            rconHost = snapshot.rconHost,
            agentTokenConfigured = snapshot.agentToken.isNotBlank(),
            createdAt = snapshot.createdAt,
            updatedAt = snapshot.updatedAt,
            platform = snapshot.platform,
            gameVersion = snapshot.gameVersion,
            loaderVersion = snapshot.loaderVersion,
        )
    }

    /** 更新实例可编辑参数（内存/端口/自动启动/JVM 参数），同步内存状态与持久化。 */
    open fun updateInstanceParameters(
        memoryMb: Int? = null,
        serverPort: Int? = null,
        rconPort: Int? = null,
        autoStart: Boolean? = null,
        jvmFlags: List<String>? = null,
    ) {
        synchronized(lock) {
            val next = state.copy(
                memoryMb = memoryMb ?: state.memoryMb,
                serverPort = serverPort ?: state.serverPort,
                rconPort = rconPort ?: state.rconPort,
                autoStart = autoStart ?: state.autoStart,
                jvmFlags = jvmFlags?.let { MinecraftServerProcessManager.validateJvmFlags(it) } ?: state.jvmFlags,
                updatedAt = clock(),
            )
            state = next
            stateStore.save(next)
        }
        emit()
    }

    /** 当前内部状态（含密钥，仅供服务端内部/测试使用，不得直接返回给 API）。 */
    internal fun currentState(): SelfHostedState = state

    fun currentJobSnapshot(): SetupJobDto? = currentJob

    /** 订阅状态变化（SSE）；调用方负责关闭返回句柄。 */
    fun subscribe(listener: (SetupStatusDto) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    private fun emit() {
        if (listeners.isEmpty()) return
        val snapshot = runCatching { status() }.getOrNull() ?: return
        for (listener in listeners) {
            runCatching { listener(snapshot) }
        }
    }

    open fun buildDefaults(): SetupDefaultsDto = SetupDefaultsDto(
        serverDir = defaultServerDir(),
        memoryMb = config.selfhost.defaultMemoryMb.takeIf { it > 0 } ?: 2048,
        serverPort = 25565,
        rconPort = 25575,
        rconHost = "127.0.0.1",
        enabled = config.selfhost.isEnabled(),
        preferredPaperVersion = paperApiClient.preferredVersion(),
    )

    private fun defaultServerDir(): String {
        val configured = config.selfhost.serverDirDefault.trim()
        if (configured.isNotEmpty()) return configured
        // 默认安装目录由 AluerPaths 解析到 <AluerDir>/server/<id>；状态与缓存同样位于 <AluerDir>/data。
        return defaultServerDirProvider()
    }

    // ─── 下载阶段 ─────────────────────────────

    /**
     * 发起异步下载任务：校验请求 → 生成/保留密钥 → DOWNLOADING → 完成后 EULA_PENDING。
     *
     * @throws SetupDisabledException 自托管功能未启用
     * @throws SetupValidationException 请求参数不合法
     * @throws SetupConflictException 已有任务运行或服务端正在运行
     */
    open fun startDownload(
        request: DownloadRequestDto,
        /** 版本切换等场景：保留已同意的 EULA 与 server.properties/世界目录，不重新要求 EULA。 */
        preserveEula: Boolean = false,
        /** 失败/取消时回滚到该状态（版本切换事务性回滚）；为 null 时保持原有失败行为。 */
        rollbackOnFailure: SelfHostedState? = null,
    ): StartOperationResult {
        requireEnabled()
        val version = request.version.trim()
        if (version.isEmpty()) {
            throw SetupValidationException("缺少服务端版本 (version/gameVersion)")
        }
        val currentPlatform = ServerPlatform.fromIdOrDefault(state.platform)
        val requestedPlatform = if (request.platform.isBlank()) currentPlatform else ServerPlatform.fromId(request.platform)
            ?: throw SetupValidationException("不支持的平台: ${request.platform}")
        if (requestedPlatform != currentPlatform && state.phase != SetupPhases.NOT_CONFIGURED) {
            throw SetupValidationException("实例平台为 ${currentPlatform.displayName}，不支持原地切换平台；请新建实例")
        }
        if (!com.aluer.selfhost.platform.PlatformVersionRules.isValidGameVersion(requestedPlatform, version)) {
            throw SetupValidationException(
                if (requestedPlatform.proxy) "无效的 ${requestedPlatform.displayName} 版本: $version"
                else "仅支持 Minecraft 1.17 及以上版本: $version",
            )
        }
        val platform = requestedPlatform
        val memoryMb = if (request.memoryMb > 0) request.memoryMb else (config.selfhost.defaultMemoryMb.takeIf { it > 0 } ?: 2048)
        if (memoryMb < MinecraftServerProcessManager.MIN_MEMORY_MB || memoryMb > MinecraftServerProcessManager.MAX_MEMORY_MB) {
            throw SetupValidationException(
                "memoryMb 超出范围（${MinecraftServerProcessManager.MIN_MEMORY_MB}-${MinecraftServerProcessManager.MAX_MEMORY_MB}）: $memoryMb",
            )
        }
        val requestedServerPort = request.serverPort.takeIf { it > 0 } ?: 25565
        val requestedRconPort = request.rconPort.takeIf { it > 0 } ?: 25575
        if (requestedServerPort !in 1..65535) throw SetupValidationException("serverPort 无效: $requestedServerPort")
        if (requestedRconPort !in 1..65535) throw SetupValidationException("rconPort 无效: $requestedRconPort")
        if (requestedServerPort == requestedRconPort) throw SetupValidationException("serverPort 与 rconPort 不能相同: $requestedServerPort")
        if (request.installFloodgate && !request.installGeyser) {
            throw SetupValidationException("安装 Floodgate 需要同时勾选安装 Geyser")
        }
        val requestedGeyserRaw = request.geyserBedrockPort
        if (request.installGeyser && requestedGeyserRaw != null &&
            (requestedGeyserRaw == requestedServerPort || requestedGeyserRaw == requestedRconPort)
        ) {
            throw SetupValidationException("Geyser Bedrock 端口不能与服务端或 RCON 端口相同: $requestedGeyserRaw")
        }
        val requestedGeyserPort = if (request.installGeyser) {
            (request.geyserBedrockPort ?: GeyserProvisioner.DEFAULT_BEDROCK_PORT).also {
                if (it !in 1..65535) throw SetupValidationException("geyserBedrockPort 无效: $it")
            }
        } else null

        // 部署前同时检查实例保留端口与本机 TCP/UDP 占用，被占用时自动改用其他空闲端口。
        val usedPorts = runCatching { portReservedProvider() }.getOrDefault(emptySet()).toMutableSet()
        val portNotes = ArrayList<String>()
        fun choosePort(preferred: Int, label: String): Int {
            val selected = try {
                PortAllocator.selectAvailable(preferred, usedPorts)
            } catch (e: IllegalStateException) {
                throw SetupException("无法为 $label 分配空闲端口", 500, e)
            }
            if (selected != preferred) {
                portNotes += "$label 首选端口 $preferred 已被占用，自动改用 $selected"
            }
            usedPorts += selected
            return selected
        }
        val serverPort = choosePort(requestedServerPort, "serverPort")
        val rconPort = choosePort(requestedRconPort, "rconPort")
        val geyserBedrockPort = requestedGeyserPort?.let { preferred ->
            // 用户显式把 Geyser 端口配置成服务端或 RCON 端口时保留为配置错误，交给 validateInstallRequest 拒绝。
            if (preferred == serverPort || preferred == rconPort) preferred else choosePort(preferred, "geyserBedrockPort")
        }
        if (request.installGeyser) {
            geyserProvisioner.validateInstallRequest(
                platform = platform,
                serverPort = serverPort,
                rconPort = rconPort,
                floodgate = request.installFloodgate,
                bedrockPort = geyserBedrockPort,
            )
        }
        val serverDirRaw = request.serverDir.trim().ifEmpty { defaultServerDir() }
        val serverDir = ServerPropertiesStore.validateServerDir(serverDirRaw)
        val requestedJava = request.javaPath?.trim()?.takeIf { it.isNotEmpty() }
        if (requestedJava != null) {
            val javaFile = runCatching { Path.of(requestedJava) }.getOrNull()
                ?: throw SetupValidationException("javaPath 无效: $requestedJava")
            if (!Files.isRegularFile(javaFile)) {
                throw SetupValidationException("指定的 Java 路径不存在: $requestedJava")
            }
            if (!Files.isExecutable(javaFile)) {
                throw SetupValidationException("指定的 Java 不可执行: $requestedJava")
            }
        }

        val now = clock()
        val createdJob = synchronized(lock) {
            if (shuttingDown) throw SetupConflictException("服务已关闭")
            if (taskRunning) {
                throw SetupConflictException("已有任务正在进行: ${currentJob?.message ?: currentJob?.type ?: "unknown"}")
            }
            if (processManager.isRunning()) {
                throw SetupConflictException("服务端正在运行，无法重新安装")
            }
            val current = state
            if (current.phase == SetupPhases.DOWNLOADING || current.phase == SetupPhases.INITIALIZING ||
                current.phase == SetupPhases.STARTING_SERVER || current.phase == SetupPhases.CONNECTING_RCON
            ) {
                throw SetupConflictException("当前状态 ${current.phase} 不允许开始下载")
            }

            val agentId = current.agentId.ifBlank { UUID.randomUUID().toString() }
            val agentToken = current.agentToken.ifBlank { randomSecret(32) }
            val rconPassword = current.rconPassword.ifBlank { randomSecret(24) }
            registerSecrets(current.copy(agentToken = agentToken, rconPassword = rconPassword, agentId = agentId))

            val jobId = UUID.randomUUID().toString()
            val job = SetupJobDto(
                id = jobId,
                jobId = jobId,
                type = "download",
                phase = SetupPhases.DOWNLOADING,
                status = SetupJobStatus.RUNNING,
                message = "准备下载 ${platform.displayName} $version",
                startedAt = now,
            )
            val next = current.copy(
                phase = SetupPhases.DOWNLOADING,
                platform = platform.id,
                gameVersion = version,
                loaderVersion = request.loaderVersion.trim(),
                paperVersion = version,
                paperBuild = request.buildId,
                paperChannel = "",
                jarName = "",
                paperSha256 = "",
                serverDir = serverDir.toString(),
                javaPath = requestedJava.orEmpty(),
                memoryMb = memoryMb,
                serverPort = serverPort,
                rconHost = "127.0.0.1",
                rconPort = rconPort,
                rconPassword = rconPassword,
                agentId = agentId,
                agentToken = agentToken,
                eulaAcceptedAt = if (preserveEula) current.eulaAcceptedAt else null,
                autoStart = current.autoStart,
                lastError = null,
                createdAt = if (current.createdAt > 0) current.createdAt else now,
                updatedAt = now,
            )
            state = next
            stateStore.save(next)
            currentJob = job
            taskRunning = true
            val cancel = AtomicBoolean(false)
            cancelFlag = cancel
            val taskRequest = request.copy(
                version = version,
                serverDir = next.serverDir,
                memoryMb = memoryMb,
                serverPort = serverPort,
                rconPort = rconPort,
                geyserBedrockPort = if (request.installGeyser) geyserBedrockPort else request.geyserBedrockPort,
                javaPath = requestedJava,
                platform = platform.id,
                loaderVersion = request.loaderVersion.trim(),
            )
            activeFuture = executor.submit { runDownloadTask(jobId, taskRequest, cancel, rollbackOnFailure) }
            job
        }
        publishInstallerLog(logSink, LogLevels.INFO, "开始下载 ${platform.displayName} $version（任务 ${createdJob.id.take(8)}）", createdJob.id)
        portNotes.forEach { note -> publishInstallerLog(logSink, LogLevels.INFO, "端口自动调整：$note", createdJob.id) }
        emit()
        return StartOperationResult(createdJob, status())
    }

    /**
     * 中断当前下载/初始化/启动任务。
     *
     * 下载按取消标志协作退出；初始化/启动还会中断执行线程，尽快结束等待进程就绪或 RCON 接管。
     * 无活动任务时返回 false。
     */
    open fun cancelActiveTask(): Boolean {
        val jobId: String?
        val jobType: String
        val futureToInterrupt: Future<*>?
        synchronized(lock) {
            val flag = cancelFlag
            val job = currentJob
            if (!taskRunning || flag == null || job == null || job.status != SetupJobStatus.RUNNING) {
                return false
            }
            flag.set(true)
            jobId = job.id
            jobType = job.type
            val snapshot = state
            if (job.type == "download" && snapshot.jarName.isNotBlank() && snapshot.serverDir.isNotBlank()) {
                runCatching {
                    downloadService.cleanupPart(Path.of(snapshot.serverDir), snapshot.jarName)
                }
            }
            val message = when (job.type) {
                "download" -> "正在中断下载..."
                "initialize" -> "正在中断初始化..."
                "start" -> "正在中断启动..."
                else -> "正在中断任务..."
            }
            currentJob = job.copy(message = message)
            futureToInterrupt = if (job.type == "download") null else activeFuture
        }
        if (jobType != "download") {
            // 唤醒阻塞在进程启动等待 / RCON 重试上的初始化线程；异常路径会把任务标记为已中断。
            runCatching { futureToInterrupt?.cancel(true) }
        }
        publishInstallerLog(
            logSink,
            LogLevels.WARN,
            when (jobType) {
                "download" -> "收到中断下载请求"
                "initialize" -> "收到中断初始化请求"
                "start" -> "收到中断启动请求"
                else -> "收到中断任务请求"
            },
            jobId,
        )
        emit()
        return true
    }

    /** 兼容旧调用方：取消当前任务（下载/初始化/启动）。 */
    open fun cancelDownload(): Boolean = cancelActiveTask()

    private fun runDownloadTask(
        jobId: String,
        request: DownloadRequestDto,
        cancel: AtomicBoolean,
        rollbackOnFailure: SelfHostedState? = null,
    ) {
        try {
            checkCancelled(cancel)
            val platform = ServerPlatform.fromIdOrDefault(request.platform)
            if (platform != ServerPlatform.PAPER) {
                performPlatformDownload(jobId, request, platform, cancel, rollbackOnFailure)
                return
            }
            val version = request.version
            val info = paperApiClient.getVersionInfo(version)
            val minJava = info.javaMinimum
            val javaPath = resolveJavaPath(request.javaPath, minJava, version, jobId, cancel)
            checkCancelled(cancel)
            updateState { it.copy(javaPath = javaPath, jvmFlags = info.recommendedJvmFlags, updatedAt = clock()) }

            val builds = paperApiClient.listBuilds(version)
            val build = if (request.buildId != null) {
                builds.firstOrNull { it.id == request.buildId }
                    ?: throw SetupValidationException("Paper $version 不存在构建 ${request.buildId}")
            } else {
                builds.first()
            }
            if (build.name.isBlank() || build.name.contains('/') || build.name.contains('\\') || !build.name.endsWith(".jar")) {
                throw DownloadException("Paper 构建返回了非法的文件名: ${build.name}")
            }
            if (!build.sha256.matches(Regex("[0-9a-fA-F]{64}"))) {
                throw DownloadException("Paper 构建缺少有效的 SHA-256 校验值: ${build.name}")
            }
            checkCancelled(cancel)
            updateState {
                it.copy(
                    paperBuild = build.id,
                    paperChannel = build.channel,
                    jarName = build.name,
                    paperSha256 = build.sha256.lowercase(),
                    updatedAt = clock(),
                )
            }
            val expectedSize = build.size.takeIf { it > 0 }
            updateJob(jobId) {
                it.copy(
                    phase = SetupPhases.DOWNLOADING,
                    message = "下载 ${build.name}",
                    totalBytes = expectedSize ?: -1L,
                )
            }
            publishInstallerLog(
                logSink,
                LogLevels.INFO,
                "开始下载 Paper $version build ${build.id}: ${build.name}（${expectedSize ?: 0} 字节）",
                jobId,
            )

            val serverDir = Path.of(state.serverDir)
            var lastTime = clock()
            var lastBytes = 0L
            val progressListener: (Long, Long) -> Unit = { downloaded, total ->
                val now = clock()
                val elapsed = now - lastTime
                val delta = (downloaded - lastBytes).coerceAtLeast(0)
                val speed = if (elapsed > 0) (delta * 1000L / elapsed) else 0L
                if (elapsed > 0) {
                    lastTime = now
                    lastBytes = downloaded
                }
                val totalForJob = if (total > 0) total else (expectedSize ?: -1L)
                val percent = if (totalForJob > 0) ((downloaded * 100L) / totalForJob).toInt().coerceIn(0, 100) else 0
                updateJob(jobId) {
                    it.copy(
                        downloadedBytes = downloaded,
                        bytesDownloaded = downloaded,
                        totalBytes = totalForJob,
                        progressPercent = percent,
                        progress = percent / 100.0,
                        speedBps = speed,
                        message = if (percent > 0) "下载中 $percent%" else "下载中",
                    )
                }
            }

            val result = downloadService.download(
                url = build.url,
                expectedSha256 = build.sha256,
                expectedSize = expectedSize,
                serverDir = serverDir,
                jarName = build.name,
                cancel = cancel,
                jobId = jobId,
                onProgress = progressListener,
            )
            if (result.cancelled || cancel.get()) {
                handleDownloadCancelled(jobId)
                return
            }

            val geyserReport = installGeyserDuringDeployment(
                jobId = jobId,
                request = request,
                platform = platform,
                serverDir = serverDir,
                gameVersion = request.version,
                cancel = cancel,
            )
            val baseMessage = if (result.reused) "已复用本地 Paper JAR（SHA-256 一致）" else "下载完成并通过 SHA-256 校验"
            val message = baseMessage + geyserSummary(geyserReport)
            finishJob(jobId, SetupJobStatus.SUCCEEDED, message = message, phaseOverride = SetupPhases.EULA_PENDING)
            updateState {
                it.copy(
                    phase = SetupPhases.EULA_PENDING,
                    jarName = result.jarName,
                    paperSha256 = result.sha256,
                    lastError = null,
                    updatedAt = clock(),
                )
            }
            publishInstallerLog(logSink, LogLevels.INFO, "$message: ${result.jarName}", jobId)
        } catch (e: TaskCancelledException) {
            handleDownloadCancelled(jobId)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            handleDownloadCancelled(jobId)
        } catch (e: Exception) {
            if (cancel.get()) {
                handleDownloadCancelled(jobId)
                return
            }
            val snapshot = state
            if (snapshot.jarName.isNotBlank() && snapshot.serverDir.isNotBlank()) {
                runCatching { downloadService.cleanupPart(Path.of(snapshot.serverDir), snapshot.jarName) }
            }
            val message = readableMessage(e)
            if (rollbackOnFailure != null) {
                finishJob(
                    jobId,
                    SetupJobStatus.FAILED,
                    message = "版本切换失败，已回滚到原版本: $message",
                    error = message,
                    phaseOverride = rollbackOnFailure.phase,
                )
                updateState { rollbackOnFailure.copy(lastError = message, updatedAt = clock()) }
                publishInstallerLog(logSink, LogLevels.ERROR, "版本切换失败，已回滚到原版本: $message", jobId)
            } else {
                finishJob(jobId, SetupJobStatus.FAILED, message = message, error = message, phaseOverride = SetupPhases.FAILED)
                updateState { it.copy(phase = SetupPhases.FAILED, lastError = message, updatedAt = clock()) }
                publishInstallerLog(logSink, LogLevels.ERROR, "下载失败: $message", jobId)
            }
        } finally {
            synchronized(lock) {
                taskRunning = false
                cancelFlag = null
                activeFuture = null
            }
            emit()
        }
    }

    private fun handleDownloadCancelled(jobId: String) {
        val snapshot = state
        if (snapshot.jarName.isNotBlank() && snapshot.serverDir.isNotBlank()) {
            runCatching { downloadService.cleanupPart(Path.of(snapshot.serverDir), snapshot.jarName) }
        }
        finishJob(jobId, SetupJobStatus.CANCELLED, message = "下载已取消", phaseOverride = SetupPhases.NOT_CONFIGURED)
        updateState { it.copy(phase = SetupPhases.NOT_CONFIGURED, lastError = null, updatedAt = clock()) }
        publishInstallerLog(logSink, LogLevels.WARN, "下载已取消，已清理 .part 临时文件", jobId)
    }

    // ─── 多平台下载 / 安装器 ───────────────────────────

    private fun performPlatformDownload(
        jobId: String,
        request: DownloadRequestDto,
        platform: ServerPlatform,
        cancel: AtomicBoolean,
        rollbackOnFailure: SelfHostedState?,
    ) {
        val catalog = platformCatalog
            ?: throw SetupException("平台目录服务未初始化，无法下载 ${platform.displayName}", 500)
        val loaderHint = request.loaderVersion.trim().takeIf { it.isNotEmpty() }
        val artifact = catalog.resolveArtifact(platform, request.version, loaderHint, request.buildId)
        val javaPath = resolveJavaPath(request.javaPath, artifact.javaMinimum, request.version, jobId, cancel)
        checkCancelled(cancel)
        val serverDir = Path.of(state.serverDir)
        updateState {
            it.copy(
                platform = platform.id,
                gameVersion = request.version,
                loaderVersion = artifact.loaderVersion,
                jarName = artifact.fileName,
                paperSha256 = "",
                javaPath = javaPath,
                jvmFlags = artifact.recommendedJvmFlags,
                updatedAt = clock(),
            )
        }
        val expectedSize = artifact.sizeBytes
        updateJob(jobId) {
            it.copy(
                phase = if (artifact.artifactType == "INSTALLER") SetupPhases.INSTALLING else SetupPhases.DOWNLOADING,
                message = "下载 ${artifact.fileName}",
                totalBytes = expectedSize ?: -1L,
            )
        }
        publishInstallerLog(
            logSink,
            LogLevels.INFO,
            "开始下载 ${platform.displayName} ${request.version}（${artifact.fileName}，loader/build=${artifact.loaderVersion}，${expectedSize ?: 0} 字节）",
            jobId,
        )
        var lastTime = clock()
        var lastBytes = 0L
        val progressListener: (Long, Long) -> Unit = { downloaded, total ->
            val now = clock()
            val elapsed = now - lastTime
            val delta = (downloaded - lastBytes).coerceAtLeast(0)
            val speed = if (elapsed > 0) (delta * 1000L / elapsed) else 0L
            if (elapsed > 0) {
                lastTime = now
                lastBytes = downloaded
            }
            val totalForJob = if (total > 0) total else (expectedSize ?: -1L)
            val percent = if (totalForJob > 0) ((downloaded * 100L) / totalForJob).toInt().coerceIn(0, 100) else 0
            updateJob(jobId) {
                it.copy(
                    downloadedBytes = downloaded,
                    bytesDownloaded = downloaded,
                    totalBytes = totalForJob,
                    progressPercent = percent,
                    progress = percent / 100.0,
                    speedBps = speed,
                    message = if (percent > 0) "下载中 $percent%" else "下载中",
                )
            }
        }
        val result = platformDownloader.download(
            url = artifact.url,
            fileName = artifact.fileName,
            serverDir = serverDir,
            expectedSha256 = artifact.sha256,
            expectedMd5 = artifact.md5,
            expectedSize = expectedSize,
            cancel = cancel,
            onProgress = progressListener,
        )
        if (result.cancelled || cancel.get()) {
            handleDownloadCancelled(jobId)
            return
        }
        if (artifact.artifactType == "INSTALLER") {
            updateState {
                it.copy(
                    phase = SetupPhases.INSTALLING,
                    jarName = artifact.fileName,
                    paperSha256 = result.sha256,
                    updatedAt = clock(),
                )
            }
            updateJob(jobId) {
                it.copy(phase = SetupPhases.INSTALLING, message = "运行 ${platform.displayName} 安装器", progressPercent = 100, progress = 1.0)
            }
            runPlatformInstaller(jobId, platform, serverDir, javaPath, serverDir.resolve(artifact.fileName), artifact, cancel)
        }
        val geyserReport = installGeyserDuringDeployment(
            jobId = jobId,
            request = request,
            platform = platform,
            serverDir = serverDir,
            gameVersion = request.version,
            cancel = cancel,
        )
        val baseMessage = if (result.reused) "已复用本地文件（${artifact.fileName}）" else "下载完成（${artifact.fileName}）"
        val message = baseMessage + geyserSummary(geyserReport)
        finishJob(jobId, SetupJobStatus.SUCCEEDED, message = message, phaseOverride = SetupPhases.EULA_PENDING)
        val now = clock()
        updateState {
            it.copy(
                phase = SetupPhases.EULA_PENDING,
                platform = platform.id,
                gameVersion = request.version,
                loaderVersion = artifact.loaderVersion,
                jarName = artifact.fileName,
                paperSha256 = result.sha256,
                // 代理服无需 Mojang EULA：直接标记可初始化，由状态机自动进入启动阶段
                eulaAcceptedAt = if (!platform.requiresEula) (it.eulaAcceptedAt ?: now) else it.eulaAcceptedAt,
                lastError = null,
                updatedAt = now,
            )
        }
        publishInstallerLog(logSink, LogLevels.INFO, "$message: ${artifact.fileName}", jobId)
    }

    private fun installGeyserDuringDeployment(
        jobId: String,
        request: DownloadRequestDto,
        platform: ServerPlatform,
        serverDir: Path,
        gameVersion: String,
        cancel: AtomicBoolean,
    ): GeyserInstallReport? {
        if (!request.installGeyser) return null
        checkCancelled(cancel)
        val options = GeyserInstallOptions(
            floodgate = request.installFloodgate,
            bedrockPort = request.geyserBedrockPort ?: GeyserProvisioner.DEFAULT_BEDROCK_PORT,
        )
        updateJob(jobId) {
            it.copy(
                phase = SetupPhases.DOWNLOADING,
                message = "安装 Geyser${if (options.floodgate) " + Floodgate" else ""}",
                progressPercent = 0,
                progress = 0.0,
            )
        }
        publishInstallerLog(
            logSink,
            LogLevels.INFO,
            "开始安装 Geyser${if (options.floodgate) " 与 Floodgate" else ""}（Bedrock 端口 ${options.bedrockPort}）",
            jobId,
        )
        val report = geyserProvisioner.install(
            serverDir = serverDir,
            platform = platform,
            gameVersion = gameVersion,
            serverPort = request.serverPort,
            options = options,
            rconPort = request.rconPort,
            cancel = cancel,
            log = { level, message -> publishInstallerLog(logSink, level, "[Geyser] $message", jobId) },
            progress = { percent, message ->
                updateJob(jobId) {
                    it.copy(
                        phase = SetupPhases.DOWNLOADING,
                        message = message,
                        progressPercent = percent.coerceIn(0, 100),
                        progress = (percent.coerceIn(0, 100)) / 100.0,
                    )
                }
            },
        )
        return report
    }

    private fun geyserSummary(report: GeyserInstallReport?): String {
        if (report == null) return ""
        return buildString {
            append("；Geyser ${report.geyser.versionLabel} 已安装")
            report.floodgate?.let { append(" + Floodgate ${it.versionLabel}") }
            if (report.floodgateKeyPending) append("（首次启动后如未连接请重启一次）")
        }
    }

    private fun runPlatformInstaller(
        jobId: String,
        platform: ServerPlatform,
        serverDir: Path,
        javaPath: String,
        installer: Path,
        artifact: com.aluer.selfhost.platform.ResolvedPlatformArtifact,
        cancel: AtomicBoolean,
    ) {
        if (!Files.isRegularFile(installer)) throw SetupException("安装器文件不存在: $installer", 500)
        publishInstallerLog(logSink, LogLevels.INFO, "正在运行 ${platform.displayName} 安装器: ${installer.fileName}", jobId)
        updateJob(jobId) { it.copy(phase = SetupPhases.INSTALLING, message = "运行 ${platform.displayName} 安装器（首次需下载依赖库）") }
        val builder = ProcessBuilder(javaPath, "-jar", installer.toAbsolutePath().toString(), "--installServer")
            .directory(serverDir.toFile())
            .redirectErrorStream(true)
        runCatching { builder.redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))) }
        val process = try {
            builder.start()
        } catch (e: Exception) {
            throw SetupException("启动 ${platform.displayName} 安装器失败: ${e.message ?: e.javaClass.simpleName}", 500, e)
        }
        val watchdog = Thread({
            while (process.isAlive) {
                if (cancel.get()) {
                    runCatching { process.destroy() }
                    Thread.sleep(1500)
                    if (process.isAlive) runCatching { process.destroyForcibly() }
                    break
                }
                try {
                    Thread.sleep(300)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "selfhost-installer-cancel").apply { isDaemon = true; start() }
        var lastLine = ""
        try {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) {
                        lastLine = line.trim()
                        publishInstallerLog(logSink, LogLevels.INFO, line, jobId)
                        if (lastLine.length <= 200) {
                            updateJob(jobId) { it.copy(phase = SetupPhases.INSTALLING, message = "安装器: $lastLine") }
                        }
                    }
                }
            }
            val finished = process.waitFor(15, java.util.concurrent.TimeUnit.MINUTES)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                throw SetupException("${platform.displayName} 安装器执行超时（15 分钟）", 500)
            }
            if (cancel.get()) throw SetupException("${platform.displayName} 安装已取消", 499)
            val code = process.exitValue()
            if (code != 0) {
                throw SetupException("${platform.displayName} 安装器退出码 $code${if (lastLine.isNotBlank()) ": $lastLine" else ""}", 500)
            }
            val argFile = MinecraftServerProcessManager.resolvePlatformArgFile(
                platform, serverDir, artifact.gameVersion, artifact.loaderVersion,
            ) ?: throw SetupException(
                "${platform.displayName} 安装器未生成启动参数文件（libraries/.../${artifact.loaderVersion}/unix_args.txt），请查看安装日志",
                500,
            )
            publishInstallerLog(logSink, LogLevels.INFO, "${platform.displayName} 安装完成，启动参数文件: ${serverDir.relativize(argFile)}", jobId)
        } catch (e: Exception) {
            if (process.isAlive) runCatching { process.destroyForcibly() }
            throw e
        } finally {
            watchdog.interrupt()
        }
    }

    // ─── EULA 与初始化 ─────────────────────────────

    /**
     * 同意 EULA：写入 eula.txt 并自动启动初始化任务。
     * 仅允许在 EULA_PENDING 或可重试状态（已同意过 EULA 的 FAILED/STOPPED/READY）调用。
     */
    open fun agreeEula(): StartOperationResult {
        requireEnabled()
        val platform = ServerPlatform.fromIdOrDefault(state.platform)
        val now = clock()
        val createdJob = synchronized(lock) {
            if (shuttingDown) throw SetupConflictException("服务已关闭")
            if (taskRunning) {
                throw SetupConflictException("已有任务正在进行: ${currentJob?.message ?: currentJob?.type ?: "unknown"}")
            }
            val current = state
            val existingAcceptedAt = current.eulaAcceptedAt
            val retryable = (current.phase == SetupPhases.FAILED ||
                current.phase == SetupPhases.STOPPED ||
                current.phase == SetupPhases.READY) &&
                existingAcceptedAt != null && current.jarName.isNotBlank()
            if (current.phase != SetupPhases.EULA_PENDING && !retryable) {
                throw SetupConflictException(
                    "当前状态 ${current.phase} 不允许同意 EULA" +
                        if (current.phase == SetupPhases.NOT_CONFIGURED) "，请先下载服务端" else "",
                )
            }
            if (current.serverDir.isBlank()) {
                throw SetupConflictException("尚未配置服务端目录")
            }
            val acceptedAt = existingAcceptedAt ?: now
            if (platform.requiresEula) {
                eulaService.writeAcceptance(Path.of(current.serverDir), acceptedAt)
            }
            val next = current.copy(
                eulaAcceptedAt = acceptedAt,
                lastError = null,
                updatedAt = now,
            )
            state = next
            stateStore.save(next)
            publishInstallerLog(
                logSink,
                LogLevels.INFO,
                if (platform.requiresEula) "已同意 Minecraft EULA，eula.txt 已写入" else "${platform.displayName} 无需 Minecraft EULA，继续初始化",
                null,
            )
            startInitializeTaskLocked("initialize", "初始化服务端")
        }
        emit()
        return StartOperationResult(createdJob, status())
    }

    /** 拒绝 EULA：不写 eula.txt，回到 NOT_CONFIGURED。 */
    open fun declineEula(): SetupStatusDto {
        requireEnabled()
        synchronized(lock) {
            if (taskRunning) {
                throw SetupConflictException("已有任务正在进行")
            }
            if (state.phase != SetupPhases.EULA_PENDING) {
                throw SetupConflictException("当前状态 ${state.phase} 不允许拒绝 EULA")
            }
            val next = state.copy(phase = SetupPhases.NOT_CONFIGURED, lastError = null, updatedAt = clock())
            state = next
            stateStore.save(next)
        }
        publishInstallerLog(logSink, LogLevels.INFO, "用户拒绝 Minecraft EULA，未写入 eula.txt")
        emit()
        return status()
    }

    /**
     * 初始化/重试：校验 JAR → 写 server.properties → 注入 Agent 插件 → 启动服务端 → RCON 接管。
     */
    open fun initialize(): StartOperationResult {
        requireEnabled()
        val createdJob = synchronized(lock) {
            if (shuttingDown) throw SetupConflictException("服务已关闭")
            if (taskRunning) {
                throw SetupConflictException("已有任务正在进行: ${currentJob?.message ?: currentJob?.type ?: "unknown"}")
            }
            val current = state
            if (current.eulaAcceptedAt == null) {
                throw SetupConflictException("尚未同意 Minecraft EULA，请先完成 EULA 同意步骤")
            }
            if (current.jarName.isBlank() || current.serverDir.isBlank()) {
                throw SetupConflictException("尚未完成服务端下载")
            }
            if (current.phase == SetupPhases.READY && processManager.isRunning() && rconTakeover.isConnected()) {
                throw SetupConflictException("服务端已就绪并运行中")
            }
            val allowed = current.phase == SetupPhases.EULA_PENDING ||
                current.phase == SetupPhases.FAILED ||
                current.phase == SetupPhases.STOPPED ||
                current.phase == SetupPhases.READY
            if (!allowed) {
                throw SetupConflictException("当前状态 ${current.phase} 不允许初始化")
            }
            startInitializeTaskLocked("initialize", "初始化服务端")
        }
        emit()
        return StartOperationResult(createdJob, status())
    }

    private fun startInitializeTaskLocked(type: String, message: String): SetupJobDto {
        val now = clock()
        val jobId = UUID.randomUUID().toString()
        val job = SetupJobDto(
            id = jobId,
            jobId = jobId,
            type = type,
            phase = SetupPhases.INITIALIZING,
            status = SetupJobStatus.RUNNING,
            message = message,
            startedAt = now,
        )
        val next = state.copy(phase = SetupPhases.INITIALIZING, lastError = null, updatedAt = now)
        state = next
        stateStore.save(next)
        currentJob = job
        taskRunning = true
        val cancel = AtomicBoolean(false)
        cancelFlag = cancel
        activeFuture = executor.submit { runInitializeTask(jobId, cancel) }
        return job
    }

    private fun runInitializeTask(jobId: String, cancel: AtomicBoolean) {
        try {
            checkCancelled(cancel)
            val snapshot = state
            val platform = ServerPlatform.fromIdOrDefault(snapshot.platform)
            val serverDir = ServerPropertiesStore.validateServerDirPath(Path.of(snapshot.serverDir))
            val jarPath = serverDir.resolve(snapshot.jarName)
            if (!Files.isRegularFile(jarPath)) {
                throw SetupConflictException("服务端 JAR 不存在: $jarPath，请重新下载")
            }
            if (snapshot.paperSha256.isNotBlank()) {
                val actualHash = downloadService.sha256(jarPath)
                if (!actualHash.equals(snapshot.paperSha256, ignoreCase = true)) {
                    throw SetupException("服务端 JAR SHA-256 与记录不一致，请重新下载: ${snapshot.jarName}", 500)
                }
            }
            if (platform.requiresEula) {
                val acceptedAt = snapshot.eulaAcceptedAt
                    ?: throw SetupConflictException("尚未同意 Minecraft EULA")
                if (!Files.isRegularFile(serverDir.resolve("eula.txt"))) {
                    eulaService.writeAcceptance(serverDir, acceptedAt)
                }
            }
            if (platform.configFormat == "toml") {
                VelocityConfigStore.ensureInitialized(serverDir, snapshot.serverPort)
                publishInstallerLog(
                    logSink,
                    LogLevels.INFO,
                    "已初始化 velocity.toml（bind=0.0.0.0:${snapshot.serverPort}，代理模式无 RCON/EULA）",
                    jobId,
                )
            } else {
                serverPropertiesStore.write(
                    serverDir,
                    linkedMapOf(
                        "server-port" to snapshot.serverPort.toString(),
                        "enable-rcon" to "true",
                        "rcon.port" to snapshot.rconPort.toString(),
                        "rcon.password" to snapshot.rconPassword,
                    ),
                )
                publishInstallerLog(
                    logSink,
                    LogLevels.INFO,
                    "已更新 server.properties（server-port=${snapshot.serverPort}, enable-rcon=true, rcon.port=${snapshot.rconPort}）",
                    jobId,
                )
            }

            if (platform.supportsAgent && platform.agentKind == "BUKKIT") {
                val enginePort = runCatching { enginePortProvider.port() }.getOrDefault(8080)
                val serverUrl = "ws://127.0.0.1:$enginePort/agent/v2"
                val agentJarName = config.minecraft.agentJarName.trim().ifEmpty { AgentPluginProvisioner.DEFAULT_AGENT_JAR_NAME }
                val provision = pluginProvisioner.provision(
                    serverDir = serverDir,
                    agentId = snapshot.agentId,
                    agentToken = snapshot.agentToken,
                    serverUrl = serverUrl,
                    agentJarName = agentJarName,
                )
                publishInstallerLog(
                    logSink,
                    LogLevels.INFO,
                    "已注入 Aluer Agent 插件: ${provision.agentJarPath}（配置: ${provision.configPath}）",
                    jobId,
                )
            } else if (platform.supportsAgent) {
                val enginePort = runCatching { enginePortProvider.port() }.getOrDefault(8080)
                val serverUrl = "ws://127.0.0.1:$enginePort/agent/v2"
                val provision = pluginProvisioner.provisionPlatform(
                    serverDir = serverDir,
                    platform = platform,
                    gameVersion = snapshot.gameVersion.ifBlank { snapshot.paperVersion },
                    loaderVersion = snapshot.loaderVersion,
                    agentId = snapshot.agentId,
                    agentToken = snapshot.agentToken,
                    serverUrl = serverUrl,
                )
                if (provision != null) {
                    publishInstallerLog(
                        logSink,
                        LogLevels.INFO,
                        "已注入 ${platform.displayName} Agent Mod: ${provision.agentJarPath}（配置: ${provision.configPath}）",
                        jobId,
                    )
                } else {
                    publishInstallerLog(
                        logSink,
                        LogLevels.WARN,
                        "未找到匹配 ${platform.displayName} ${snapshot.gameVersion.ifBlank { snapshot.paperVersion }} 的原生 Agent Mod 产物" +
                            "（可构建 ${platform.id.lowercase()} Agent 模块或设置 ALUER_AGENT_DIR）；当前降级为 RCON/控制台托管",
                        jobId,
                    )
                }
            } else {
                publishInstallerLog(logSink, LogLevels.INFO, "${platform.displayName} 无原生 Agent（跨服入口端），使用控制台模式托管", jobId)
            }
            checkCancelled(cancel)

            updateState { it.copy(phase = SetupPhases.STARTING_SERVER, lastError = null, updatedAt = clock()) }
            updateJob(jobId) { it.copy(phase = SetupPhases.STARTING_SERVER, message = "启动 ${platform.displayName} 服务端") }
            publishInstallerLog(logSink, LogLevels.INFO, "正在启动 ${platform.displayName} 服务端 (${snapshot.jarName})", jobId)

            val javaPath = if (snapshot.javaPath.isNotBlank()) {
                snapshot.javaPath
            } else {
                val selected = resolveJavaPath(null, null, versionLabel = snapshot.paperVersion, jobId = jobId, cancel = cancel)
                updateState { it.copy(javaPath = selected, updatedAt = clock()) }
                selected
            }
            val startupTimeout = config.selfhost.startupTimeoutSeconds.toLong().takeIf { it > 0 } ?: 600L
            val startResult = processManager.start(
                serverDir = serverDir,
                javaPath = javaPath,
                memoryMb = snapshot.memoryMb,
                jarName = snapshot.jarName,
                timeoutSeconds = startupTimeout,
                jobId = jobId,
                jvmFlags = snapshot.jvmFlags,
                platform = platform.id,
                loaderVersion = snapshot.loaderVersion,
                gameVersion = snapshot.gameVersion.ifBlank { snapshot.paperVersion },
            )
            if (!startResult.started) {
                throw SetupException(startResult.message, 500)
            }
            publishInstallerLog(logSink, LogLevels.INFO, "服务端启动完成: ${startResult.message}", jobId)
            checkCancelled(cancel)

            if (platform.supportsRcon) {
                updateState { it.copy(phase = SetupPhases.CONNECTING_RCON, lastError = null, updatedAt = clock()) }
                updateJob(jobId) { it.copy(phase = SetupPhases.CONNECTING_RCON, message = "连接 RCON 接管服务端") }
                publishInstallerLog(logSink, LogLevels.INFO, "正在连接 RCON 并执行 list 验证", jobId)

                val takeover = rconTakeover.takeover(
                    state,
                    config.selfhost.rconTimeoutSeconds.toLong().takeIf { it > 0 } ?: 30L,
                )
                if (!takeover.success) {
                    throw SetupException(takeover.message, 500)
                }
                finishJob(
                    jobId,
                    SetupJobStatus.SUCCEEDED,
                    message = "初始化完成，RCON 已接管服务端",
                    phaseOverride = SetupPhases.READY,
                )
                updateState { it.copy(phase = SetupPhases.READY, lastError = null, updatedAt = clock()) }
                publishInstallerLog(logSink, LogLevels.INFO, "自托管服务端初始化完成，RCON 已接管", jobId)
            } else {
                finishJob(
                    jobId,
                    SetupJobStatus.SUCCEEDED,
                    message = "${platform.displayName} 已就绪（控制台模式，无 RCON/Agent）",
                    phaseOverride = SetupPhases.READY,
                )
                updateState { it.copy(phase = SetupPhases.READY, lastError = null, updatedAt = clock()) }
                publishInstallerLog(logSink, LogLevels.INFO, "${platform.displayName} 初始化完成，控制台模式就绪", jobId)
            }
            spawnAgentWait(jobId, snapshot.agentId)
        } catch (e: TaskCancelledException) {
            publishInstallerLog(logSink, LogLevels.WARN, "初始化任务已中断", jobId)
            runCatching { processManager.stop(10) }
            if (!shuttingDown) {
                val message = "初始化任务已中断"
                finishJob(jobId, SetupJobStatus.CANCELLED, message = message, error = message, phaseOverride = SetupPhases.FAILED)
                updateState { it.copy(phase = SetupPhases.FAILED, lastError = message, updatedAt = clock()) }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            publishInstallerLog(logSink, LogLevels.WARN, "初始化任务已中断", jobId)
            runCatching { processManager.stop(10) }
            if (!shuttingDown) {
                val message = "初始化任务已中断"
                finishJob(jobId, SetupJobStatus.CANCELLED, message = message, error = message, phaseOverride = SetupPhases.FAILED)
                updateState { it.copy(phase = SetupPhases.FAILED, lastError = message, updatedAt = clock()) }
            }
        } catch (e: Exception) {
            if (shuttingDown) return
            if (cancel.get()) {
                publishInstallerLog(logSink, LogLevels.WARN, "初始化任务已中断", jobId)
                runCatching { processManager.stop(10) }
                val message = "初始化任务已中断"
                finishJob(jobId, SetupJobStatus.CANCELLED, message = message, error = message, phaseOverride = SetupPhases.FAILED)
                updateState { it.copy(phase = SetupPhases.FAILED, lastError = message, updatedAt = clock()) }
                return
            }
            val message = readableMessage(e)
            finishJob(jobId, SetupJobStatus.FAILED, message = message, error = message, phaseOverride = SetupPhases.FAILED)
            updateState { it.copy(phase = SetupPhases.FAILED, lastError = message, updatedAt = clock()) }
            publishInstallerLog(logSink, LogLevels.ERROR, "初始化失败: $message", jobId)
        } finally {
            synchronized(lock) {
                taskRunning = false
                cancelFlag = null
                activeFuture = null
            }
            emit()
        }
    }

    // ─── 服务端启停 ─────────────────────────────

    /** 启动受管服务端（异步任务）；已处于 READY 且运行中时返回当前状态。 */
    open fun startServer(): StartOperationResult {
        requireEnabled()
        val createdJob = synchronized(lock) {
            if (shuttingDown) throw SetupConflictException("服务已关闭")
            if (taskRunning) {
                throw SetupConflictException("已有任务正在进行: ${currentJob?.message ?: currentJob?.type ?: "unknown"}")
            }
            val current = state
            if (current.eulaAcceptedAt == null || current.jarName.isBlank()) {
                throw SetupConflictException("服务端尚未初始化，请先完成下载并同意 EULA")
            }
            if (current.phase == SetupPhases.READY && processManager.isRunning() && rconTakeover.isConnected()) {
                null
            } else {
                val allowed = current.phase == SetupPhases.READY ||
                    current.phase == SetupPhases.STOPPED ||
                    current.phase == SetupPhases.FAILED
                if (!allowed) {
                    throw SetupConflictException("当前状态 ${current.phase} 不允许启动服务端")
                }
                startInitializeTaskLocked("start", "启动服务端")
            }
        }
        emit()
        return StartOperationResult(
            createdJob,
            status(),
            if (createdJob == null) "服务端已在运行" else null,
        )
    }

    /** 停止受管服务端并断开 RCON；同步返回最新状态。 */
    open fun stopServer(): SetupStatusDto {
        requireEnabled()
        synchronized(lock) {
            if (taskRunning) {
                throw SetupConflictException("任务进行中，无法停止服务端")
            }
        }
        val stopResult = try {
            processManager.stop(30)
        } catch (e: Exception) {
            throw SetupException("停止服务端失败: ${e.message ?: e.javaClass.simpleName}", 500, e)
        }
        runCatching { rconTakeover.disconnect() }
        synchronized(lock) {
            val current = state
            val stoppablePhase = current.phase == SetupPhases.READY ||
                current.phase == SetupPhases.CONNECTING_RCON ||
                current.phase == SetupPhases.STARTING_SERVER ||
                current.phase == SetupPhases.INITIALIZING ||
                current.phase == SetupPhases.FAILED ||
                current.phase == SetupPhases.STOPPED
            val next = if (stoppablePhase && !processManager.isRunning()) {
                current.copy(phase = SetupPhases.STOPPED, lastError = null, updatedAt = clock())
            } else {
                current.copy(updatedAt = clock())
            }
            state = next
            stateStore.save(next)
        }
        publishInstallerLog(
            logSink,
            LogLevels.INFO,
            if (stopResult.stopped) "服务端已停止（${stopResult.message}）" else "服务端未运行",
        )
        emit()
        return status()
    }

    /** 停止受管服务端并释放任务执行器（引擎关闭时调用）。 */
    open fun shutdown() {
        if (!shutdownDone.compareAndSet(false, true)) return
        shuttingDown = true
        cancelFlag?.set(true)
        activeFuture?.cancel(true)
        executor.shutdownNow()
        runCatching { rconTakeover.disconnect() }
        runCatching { processManager.stop(10) }
        synchronized(lock) {
            val current = state
            if (current.phase == SetupPhases.READY ||
                current.phase == SetupPhases.STARTING_SERVER ||
                current.phase == SetupPhases.CONNECTING_RCON ||
                current.phase == SetupPhases.INITIALIZING
            ) {
                val next = current.copy(phase = SetupPhases.STOPPED, updatedAt = clock())
                state = next
                runCatching { stateStore.save(next) }
            }
        }
        emit()
    }

    // ─── 内部辅助 ─────────────────────────────

    private fun loadInitialState() {
        val now = clock()
        val loaded = stateStore.load()
        if (loaded == null) {
            state = SelfHostedState(createdAt = now, updatedAt = now)
            return
        }
        registerSecrets(loaded)
        val migrated = loaded.copy(
            platform = com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(loaded.platform).id,
            gameVersion = loaded.gameVersion.ifBlank { loaded.paperVersion },
            loaderVersion = loaded.loaderVersion.ifBlank { loaded.paperBuild?.toString().orEmpty() },
        )
        val sanitized = when (migrated.phase) {
            SetupPhases.DOWNLOADING -> migrated.copy(
                phase = SetupPhases.FAILED,
                lastError = "上次下载任务被中断，请重新开始下载",
                updatedAt = now,
            )
            SetupPhases.INSTALLING -> migrated.copy(
                phase = SetupPhases.FAILED,
                lastError = "上次安装任务被中断，请重新开始安装",
                updatedAt = now,
            )
            SetupPhases.INITIALIZING,
            SetupPhases.STARTING_SERVER,
            SetupPhases.CONNECTING_RCON,
            -> migrated.copy(
                phase = SetupPhases.FAILED,
                lastError = "上次初始化任务未完成，可重试初始化",
                updatedAt = now,
            )
            else -> migrated
        }
        state = sanitized
        if (sanitized != loaded) {
            runCatching { stateStore.save(sanitized) }
        }
    }

    private fun registerSecrets(snapshot: SelfHostedState) {
        runCatching { secretRegistrar(snapshot.rconPassword) }
        runCatching { secretRegistrar(snapshot.agentToken) }
    }

    private fun requireEnabled() {
        if (!config.selfhost.isEnabled()) {
            throw SetupDisabledException()
        }
    }

    private fun updateState(transform: (SelfHostedState) -> SelfHostedState): SelfHostedState {
        val updated = synchronized(lock) {
            val next = transform(state).copy(updatedAt = clock())
            state = next
            stateStore.save(next)
            next
        }
        emit()
        return updated
    }

    private fun updateJob(jobId: String, transform: (SetupJobDto) -> SetupJobDto) {
        val current = currentJob ?: return
        if (current.id != jobId) return
        currentJob = transform(current)
        emit()
    }

    private fun finishJob(
        jobId: String,
        status: String,
        message: String,
        error: String? = null,
        phaseOverride: String? = null,
    ) {
        val now = clock()
        val current = currentJob ?: return
        if (current.id != jobId) return
        val completed = status == SetupJobStatus.SUCCEEDED
        synchronized(lock) {
            // 与任务状态一并清除运行标志：避免失败刚可见时立即重试被“已有任务正在进行”拒绝。
            taskRunning = false
            cancelFlag = null
            activeFuture = null
            currentJob = current.copy(
                status = status,
                message = message,
                error = error,
                finishedAt = now,
                phase = phaseOverride ?: state.phase,
                progress = if (completed) 1.0 else current.progress,
                progressPercent = if (completed) 100 else current.progressPercent,
            )
        }
        emit()
    }

    private fun resolveJavaPath(
        requested: String?,
        minJava: Int?,
        versionLabel: String = "",
        jobId: String? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
    ): String {
        if (!requested.isNullOrBlank()) {
            val trimmed = requested.trim()
            val path = runCatching { Path.of(trimmed) }.getOrNull()
                ?: throw SetupValidationException("javaPath 无效: $requested")
            if (!Files.isRegularFile(path)) {
                throw SetupValidationException("指定的 Java 路径不存在: $trimmed")
            }
            if (!Files.isExecutable(path)) {
                throw SetupValidationException("指定的 Java 不可执行: $trimmed")
            }
            val major = JavaRuntimeDetector.detectMajorVersion(path.toAbsolutePath().normalize().toString())
            if (minJava != null && major != null && major < minJava) {
                throw SetupValidationException(
                    "指定的 Java 版本 ($major) 低于服务端 $versionLabel 要求的最低 Java 版本 $minJava",
                )
            }
            return path.toAbsolutePath().normalize().toString()
        }
        val localRuntimes = paperApiClient.localJavaRuntimes()
        if (minJava == null) {
            val firstManaged = managedJavaManager?.detectManagedRuntimes()?.firstOrNull()
            if (firstManaged != null) return firstManaged.path
            return localRuntimes.firstOrNull()?.path
                ?: throw SetupException("未检测到本地 Java 运行时，请安装 Java 或通过 javaPath 指定", 400)
        }
        if (managedJavaManager != null && config.selfhost.isAutoProvisionJava) {
            val progress: (Long, Long) -> Unit = { downloaded, total ->
                if (jobId != null) {
                    val percent = if (total > 0) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                    updateJob(jobId) {
                        it.copy(
                            message = "准备 Java 运行时（Temurin）$percent%",
                            downloadedBytes = downloaded,
                            bytesDownloaded = downloaded,
                            totalBytes = if (total > 0) total else -1L,
                            progressPercent = percent,
                            progress = percent / 100.0,
                        )
                    }
                }
            }
            val runtime = managedJavaManager.ensureRuntime(
                requiredMajor = minJava,
                localRuntimes = localRuntimes,
                progress = progress,
                log = { message -> publishInstallerLog(logSink, LogLevels.INFO, message, jobId) },
                cancel = cancel,
            )
            return runtime.path
        }
        val runtimes = localRuntimes + (managedJavaManager?.detectManagedRuntimes() ?: emptyList())
        if (runtimes.isEmpty()) {
            throw SetupException("未检测到本地 Java 运行时，请安装 Java 或通过 javaPath 指定", 400)
        }
        val compatible = runtimes
            .filter { it.majorVersion >= minJava }
            .sortedWith(compareBy<JavaRuntimeDto> { it.majorVersion }.thenBy { it.path })
        val chosen = compatible.firstOrNull()
            ?: throw SetupException("本地 Java 运行时均低于服务端 $versionLabel 要求的最低版本 Java $minJava，请安装或指定 javaPath", 400)
        return chosen.path
    }

    private fun spawnAgentWait(jobId: String, agentId: String) {
        val timeout = agentWaitTimeoutSeconds
        if (timeout <= 0 || agentId.isBlank()) return
        Thread({
            val deadline = System.currentTimeMillis() + timeout * 1000L
            while (System.currentTimeMillis() < deadline) {
                if (runCatching { agentConnectedProvider(agentId) }.getOrDefault(false)) {
                    publishInstallerLog(logSink, LogLevels.INFO, "Agent 插件已连接引擎（agentId=$agentId）", jobId)
                    return@Thread
                }
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
            publishInstallerLog(
                logSink,
                LogLevels.WARN,
                "在 ${timeout}s 内未检测到 Agent 插件连接，RCON 已接管；可稍后查询状态",
                jobId,
            )
        }, "selfhost-agent-wait").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleProcessExit(exitCode: Int, expected: Boolean) {
        if (expected || shuttingDown) return
        val updated = synchronized(lock) {
            val current = state
            if (current.phase != SetupPhases.READY &&
                current.phase != SetupPhases.STARTING_SERVER &&
                current.phase != SetupPhases.CONNECTING_RCON &&
                current.phase != SetupPhases.INITIALIZING
            ) {
                return@synchronized null
            }
            val next = current.copy(
                phase = if (exitCode == 0) SetupPhases.STOPPED else SetupPhases.FAILED,
                lastError = if (exitCode == 0) null else "服务端进程异常退出 (exit=$exitCode)",
                updatedAt = clock(),
            )
            state = next
            runCatching { stateStore.save(next) }
            next
        }
        if (updated != null) {
            runCatching { rconTakeover.disconnect() }
            publishInstallerLog(
                logSink,
                if (exitCode == 0) LogLevels.INFO else LogLevels.WARN,
                if (exitCode == 0) "服务端进程已退出" else "服务端进程异常退出 (exit=$exitCode)",
            )
            emit()
        }
    }

    private fun checkCancelled(cancel: AtomicBoolean) {
        if (cancel.get() || Thread.currentThread().isInterrupted) {
            throw TaskCancelledException()
        }
    }

    private fun readableMessage(e: Throwable): String {
        val message = e.message?.trim().orEmpty()
        return when {
            message.isNotEmpty() -> message
            e is SetupException -> "安装流程失败"
            else -> e.javaClass.simpleName
        }
    }

    private fun randomSecret(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SECURE_RANDOM.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private class TaskCancelledException : RuntimeException()

    companion object {
        private val SECURE_RANDOM = SecureRandom()
    }
}
