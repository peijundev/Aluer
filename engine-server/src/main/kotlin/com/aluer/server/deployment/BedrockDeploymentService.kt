package com.aluer.server.deployment

import com.aluer.bedrock.common.BedrockDownloader
import com.aluer.bedrock.common.BedrockTargetModule
import com.aluer.bedrock.common.CommandRunner
import com.aluer.bedrock.common.CompatibilityReport
import com.aluer.bedrock.common.ConfigFiles
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchRequest
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.BedrockTargets
import com.aluer.protocol.deployment.CompatibilityStatuses
import com.aluer.protocol.deployment.DeploymentCapabilitiesDto
import com.aluer.protocol.deployment.DeploymentEditions
import com.aluer.protocol.deployment.DeploymentOperationResponse
import com.aluer.protocol.deployment.DeploymentRuntimesResponse
import com.aluer.protocol.deployment.DeploymentTargetDto
import com.aluer.protocol.deployment.DeploymentTargetsResponse
import com.aluer.protocol.deployment.DeploymentTaskDto
import com.aluer.protocol.deployment.DeploymentTaskStatuses
import com.aluer.protocol.deployment.RuntimePrepareRequest
import com.aluer.protocol.deployment.RuntimeSources
import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import com.aluer.protocol.server.ServerAddonDto
import com.aluer.protocol.server.ServerAddonOperationResponse
import com.aluer.protocol.server.ServerAddonsResponse
import com.aluer.protocol.server.ServerCommandResponse
import com.aluer.protocol.server.ServerConfigDto
import com.aluer.protocol.server.ServerConfigEntryDto
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.protocol.server.ServerConfigUpdateResponse
import com.aluer.protocol.server.ServerInstanceDto
import com.aluer.protocol.server.ServerOperationResponse
import com.aluer.protocol.server.ServerPlatform
import com.aluer.protocol.setup.SetupJobDto
import com.aluer.protocol.setup.SetupPhases
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.selfhost.SetupConflictException
import com.aluer.selfhost.SetupDisabledException
import com.aluer.selfhost.SetupException
import com.aluer.selfhost.SetupValidationException
import com.aluer.util.PortAllocator
import com.aluer.service.RconClient
import com.aluer.server.logs.LogHub
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.name

/**
 * 基岩版部署与实例编排。
 *
 * <p>只负责校验、任务编排、实例持久化、进程/RCON/配置/插件路由与回滚；
 * 目标差异全部委托给 [BedrockTargetModule] 实现。JE 与 BE 使用独立实例存储与字段，
 * 避免任何 BE 目标被误当成 Paper 等 Java 平台。</p>
 */
class BedrockDeploymentService(
    private val config: ServerGuardConfig,
    modules: List<BedrockTargetModule>,
    val store: BedrockInstanceStore,
    private val jeStore: ServerInstanceStore?,
    private val logHub: LogHub,
    val runtimeStoreRoot: Path,
    val cacheDir: Path,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val logger = LoggerFactory.getLogger(BedrockDeploymentService::class.java)
    private val moduleMap: Map<String, BedrockTargetModule> = modules.associateBy { it.id.uppercase() }
    private val tasks = ConcurrentHashMap<String, DeploymentTask>()
    private val processes = ConcurrentHashMap<String, ProcessHolder>()
    private val rconClients = ConcurrentHashMap<String, RconClient>()
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-bedrock-deploy").apply { isDaemon = true }
    }
    private val operations = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-bedrock-ops").apply { isDaemon = true }
    }

    private inner class ProcessHolder {
        val manager = com.aluer.bedrock.common.BedrockProcessManager(
            logSink = { level, line -> publishProcessLog(currentId, level, line) },
            onExit = { code, expected -> handleProcessExit(currentId, code, expected) },
        )
        var currentId: String = ""
    }

    private class DeploymentTask(
        val id: String,
        val kind: String,
        val target: String,
        val instanceId: String,
        val startedAt: Long,
    ) {
        val cancel = AtomicBoolean(false)
        val logs = ArrayList<String>()
        @Volatile var phase: String = "PREPARING"
        @Volatile var status: String = DeploymentTaskStatuses.RUNNING
        @Volatile var progress: Int = 0
        @Volatile var message: String = "准备中"
        @Volatile var error: String? = null
        @Volatile var runtimePath: String = ""
        @Volatile var runtimeVersion: String = ""
        @Volatile var runtimeSource: String = ""
        @Volatile var finishedAt: Long? = null

        fun appendLog(line: String) {
            synchronized(logs) {
                logs.add(line.take(2000))
                while (logs.size > 500) logs.removeAt(0)
            }
        }

        @Synchronized
        fun snapshot(): DeploymentTaskDto = DeploymentTaskDto(
            id = id,
            kind = kind,
            target = target,
            instanceId = instanceId,
            phase = phase,
            status = status,
            progressPercent = progress.coerceIn(0, 100),
            message = message,
            logs = synchronized(logs) { logs.toList() },
            error = error,
            runtimePath = runtimePath,
            runtimeVersion = runtimeVersion,
            runtimeSource = runtimeSource,
            startedAt = startedAt,
            finishedAt = finishedAt,
        )
    }

    @PostConstruct
    fun restoreAutoStart() {
        if (!config.selfhost.isEnabled()) return
        val host = HostPlatform.detect()
        for (record in store.list()) {
            if (!record.autoStart) continue
            if (record.phase != SetupPhases.READY && record.phase != SetupPhases.STOPPED) continue
            val module = moduleMap[record.target.uppercase()] ?: continue
            if (module.checkCompatibility(host).status == CompatibilityStatuses.INCOMPATIBLE) continue
            operations.execute {
                runCatching { startInternal(record.id, null) }
                    .onFailure { logger.warn("恢复启动 BE 实例 {} 失败: {}", record.id, it.message) }
            }
        }
    }

    @PreDestroy
    fun shutdown() {
        processes.values.forEach { runCatching { it.manager.shutdown() } }
        rconClients.values.forEach { runCatching { it.close() } }
        rconClients.clear()
        executor.shutdownNow()
        operations.shutdownNow()
    }

    // ─── 目录与能力 ─────────────────────────────────────

    fun targets(edition: String? = null): DeploymentTargetsResponse {
        val host = HostPlatform.detect()
        val normalized = edition?.trim()?.uppercase().orEmpty()
        if (normalized == DeploymentEditions.JAVA) {
            return DeploymentTargetsResponse(
                edition = DeploymentEditions.JAVA,
                os = host.os,
                arch = host.arch,
                targets = ServerPlatform.entries.map { platform ->
                    DeploymentTargetDto(
                        id = platform.id,
                        edition = DeploymentEditions.JAVA,
                        displayName = platform.displayName,
                        description = platform.description,
                        role = if (platform.proxy) "PROXY" else "SERVER",
                        maintenanceStatus = "ACTIVE",
                        capabilities = DeploymentCapabilitiesDto(
                            lifecycle = true,
                            stdinConsole = true,
                            logs = true,
                            configEditing = true,
                            rcon = platform.supportsRcon,
                            agent = platform.supportsAgent,
                            plugins = platform.addonKind == "plugin",
                            mods = platform.addonKind == "mod",
                            geyser = platform.supportsGeyser,
                            eulaFile = platform.requiresEula,
                            proxyBackends = platform.proxy,
                            pluginDirectory = platform.addonDirectory,
                            pluginExtensions = listOf("jar"),
                        ),
                    )
                },
            )
        }
        val items = moduleMap.values.sortedBy { targetOrder(it.id) }.map { module ->
            runCatching { module.toDto(host) }.getOrElse { error ->
                DeploymentTargetDto(
                    id = module.id,
                    edition = DeploymentEditions.BEDROCK,
                    displayName = module.displayName,
                    description = module.description,
                    compatibility = module.checkCompatibility(host).let { report ->
                        com.aluer.protocol.deployment.DeploymentCompatibilityDto(
                            status = CompatibilityStatuses.INCOMPATIBLE,
                            summary = "检查兼容性失败：${error.message ?: error.javaClass.simpleName}",
                            os = host.os,
                            arch = host.arch,
                            runtimeKind = module.runtimeRequirement.kind,
                        )
                    },
                )
            }
        }
        return DeploymentTargetsResponse(
            edition = DeploymentEditions.BEDROCK,
            os = host.os,
            arch = host.arch,
            targets = items,
        )
    }

    private fun targetOrder(id: String): Int = when (id.uppercase()) {
        BedrockTargets.BDS -> 0
        BedrockTargets.ENDSTONE -> 1
        BedrockTargets.NUKKIT -> 2
        BedrockTargets.ENDLINK -> 3
        BedrockTargets.LEVILAMINA -> 4
        BedrockTargets.POCKETMINE -> 5
        else -> 99
    }

    fun runtimes(target: String): DeploymentRuntimesResponse {
        val module = requireModule(target)
        val provisioner = module.runtimeProvisioner()
        val kind = module.runtimeRequirement.kind
        if (!module.runtimeRequirement.required) {
            return DeploymentRuntimesResponse(
                target = module.id,
                runtimeKind = kind,
                runtimeStorePath = runtimeStoreRoot.toString(),
                defaultVersion = "",
                system = emptyList(),
                managed = emptyList(),
                recipe = com.aluer.protocol.deployment.RuntimeRecipeDto(
                    supported = false,
                    unavailableReason = "该目标直接运行原生二进制，不需要语言运行时",
                ),
            )
        }
        val host = HostPlatform.detect()
        val system = runCatching { provisioner.listSystem().map { it.toDto() } }.getOrElse { error ->
            listOf(
                com.aluer.protocol.deployment.RuntimeCandidateDto(
                    kind = kind,
                    source = RuntimeSources.SYSTEM,
                    usable = false,
                    summary = "探测系统运行时失败",
                    issues = listOf(error.message ?: error.javaClass.simpleName),
                ),
            )
        }
        val managed = runCatching { provisioner.listManaged().map { it.toDto() } }
            .getOrElse { emptyList() }
        val recipe = provisioner.recipe(host)?.let { sourceRecipe ->
            runCatching {
                val availability = sourceRecipe.probe(host)
                com.aluer.protocol.deployment.RuntimeRecipeDto(
                    supported = availability.supported,
                    label = sourceRecipe.label,
                    description = sourceRecipe.description,
                    version = sourceRecipe.version,
                    ready = availability.ready,
                    unavailableReason = availability.reason,
                    dependencies = availability.dependencies.map { dep ->
                        com.aluer.protocol.deployment.BuildDependencyDto(
                            name = dep.name,
                            required = dep.required,
                            found = dep.found,
                            hint = dep.hint,
                            version = dep.version,
                        )
                    },
                )
            }.getOrElse { error ->
                com.aluer.protocol.deployment.RuntimeRecipeDto(
                    supported = false,
                    label = sourceRecipe.label,
                    description = sourceRecipe.description,
                    version = sourceRecipe.version,
                    unavailableReason = error.message ?: error.javaClass.simpleName,
                )
            }
        } ?: com.aluer.protocol.deployment.RuntimeRecipeDto(
            supported = false,
            unavailableReason = "该运行时目前只开放系统定位与托管下载",
        )
        return DeploymentRuntimesResponse(
            target = module.id,
            runtimeKind = kind,
            runtimeStorePath = runtimeStoreRoot.toString(),
            defaultVersion = provisioner.defaultVersion,
            system = system,
            managed = managed,
            recipe = recipe,
        )
    }

    // ─── 运行时准备任务 ─────────────────────────────────

    fun prepareRuntime(request: RuntimePrepareRequest): DeploymentTaskDto {
        requireEnabled()
        val module = requireModule(request.target)
        if (!module.runtimeRequirement.required) {
            throw SetupValidationException("${module.displayName} 不需要语言运行时")
        }
        val source = request.source.trim().uppercase().ifBlank { RuntimeSources.MANAGED }
        if (source !in module.runtimeRequirement.sources) {
            throw SetupValidationException("${module.displayName} 不支持运行时来源 $source")
        }
        val task = newTask("RUNTIME", module.id, "")
        executor.execute {
            try {
                task.phase = "PREPARING"
                task.message = "准备 ${module.runtimeRequirement.kind} 运行时（$source）"
                val candidate = resolveRuntime(module, source, request.version, request.path, task, 0..100)
                task.runtimePath = candidate.path
                task.runtimeVersion = candidate.version
                task.runtimeSource = candidate.source
                task.progress = 100
                task.phase = "DONE"
                task.status = DeploymentTaskStatuses.SUCCEEDED
                task.message = "运行时已就绪：${candidate.summary}"
                task.finishedAt = clock()
            } catch (e: Exception) {
                failTask(task, if (task.cancel.get()) "任务已取消" else (e.message ?: e.javaClass.simpleName), cancelled = task.cancel.get())
            }
        }
        return task.snapshot()
    }

    fun task(id: String): DeploymentTaskDto =
        tasks[id]?.snapshot() ?: throw SetupValidationException("未找到部署任务: $id")

    fun cancelTask(id: String): DeploymentTaskDto {
        val task = tasks[id] ?: throw SetupValidationException("未找到部署任务: $id")
        task.cancel.set(true)
        task.message = "正在中断…"
        return task.snapshot()
    }

    private fun newTask(kind: String, target: String, instanceId: String): DeploymentTask {
        val id = "deploy-${UUID.randomUUID().toString().take(8)}"
        val task = DeploymentTask(id, kind, target, instanceId, clock())
        tasks[id] = task
        if (tasks.size > 100) {
            tasks.entries.filter { it.value.status != DeploymentTaskStatuses.RUNNING }
                .sortedBy { it.value.startedAt }
                .take(tasks.size - 100)
                .forEach { tasks.remove(it.key) }
        }
        return task
    }

    private fun taskLog(task: DeploymentTask, line: String) {
        task.appendLog(line)
        publishDeploymentLog(task.instanceId, task.target, line, task.id)
    }

    private fun publishDeploymentLog(instanceId: String, target: String, line: String, taskId: String = "") {
        runCatching {
            logHub.publish(
                LogEntry(
                    timestamp = clock(),
                    level = LogLevels.INFO,
                    source = LogSources.INSTALLER,
                    logger = "deployment",
                    thread = Thread.currentThread().name,
                    message = line,
                    fields = linkedMapOf(
                        "taskId" to taskId,
                        "instanceId" to instanceId,
                        "bedrockTarget" to target,
                    ).filterValues { it.isNotBlank() },
                ),
            )
        }
    }

    private fun failTask(task: DeploymentTask, message: String, cancelled: Boolean = false) {
        task.status = if (cancelled) DeploymentTaskStatuses.CANCELLED else DeploymentTaskStatuses.FAILED
        task.error = message
        task.message = if (cancelled) "任务已中断" else message
        task.phase = if (cancelled) "CANCELLED" else "FAILED"
        task.finishedAt = clock()
    }

    // ─── 部署 ──────────────────────────────────────────

    fun deploy(request: BedrockDeployRequest): DeploymentOperationResponse {
        requireEnabled()
        validateProperties(request.properties)
        val module = requireModule(request.target)
        val host = HostPlatform.detect()
        val compatibility = module.checkCompatibility(host)
        if (compatibility.status == CompatibilityStatuses.INCOMPATIBLE) {
            throw SetupValidationException("${module.displayName} 与当前系统不兼容：${compatibility.summary}")
        }
        if (module.requiresLicenseAcceptance && !request.acceptLicense) {
            throw SetupValidationException("部署 ${module.displayName} 前需要同意：${module.licenseTitle}")
        }
        val version = request.version.trim().ifBlank { module.recommendedVersion() }
        val versions = module.supportedVersions()
        if (versions.isNotEmpty() && versions.none { it.version == version }) {
            throw SetupValidationException("${module.displayName} 不支持版本 $version；可用版本：${versions.joinToString { it.version }}")
        }
        val runtimeSource = request.runtimeSource.trim().uppercase().ifBlank {
            if (module.runtimeRequirement.required) RuntimeSources.MANAGED else RuntimeSources.SYSTEM
        }
        if (module.runtimeRequirement.required && runtimeSource !in module.runtimeRequirement.sources) {
            throw SetupValidationException("${module.displayName} 不支持运行时来源 $runtimeSource")
        }
        val existing = store.get(request.id.trim())
        if (existing != null || (jeStore?.get(request.id.trim()) != null && request.id.isNotBlank())) {
            throw SetupValidationException("实例 ID 已存在: ${request.id.trim()}")
        }
        // 部署前探测实例保留端口与真实本机占用（TCP + UDP）；被占用时自动选择其他空闲端口。
        val usedPorts = occupiedPorts().toMutableSet()
        val portNotes = ArrayList<String>()
        val isProxy = module.role == "PROXY" || module.capabilities.proxyBackends
        val explicitIcePort = request.properties["nethernet.icePort"]?.toIntOrNull()?.takeIf { it > 0 }
        val netherNetEnabled = !request.properties["nethernet.enabled"].orEmpty().equals("false", ignoreCase = true)
        // Endlink 默认还会占用 listener.port + 8 作为 NetherNet UDP 媒体端口，选监听端口时一并避开。
        val proxyPortExtraCheck: java.util.function.IntPredicate? =
            if (isProxy && netherNetEnabled && explicitIcePort == null) {
                java.util.function.IntPredicate { port -> port + 8 <= PortAllocator.MAX_PORT && PortAllocator.isAvailable(port + 8) }
            } else null

        fun choosePort(requested: Int?, field: String, defaultPort: Int, extraCheck: java.util.function.IntPredicate? = null): Int {
            if (requested != null) validatePort(requested, field)
            val preferred = requested ?: defaultPort
            val selected = try {
                PortAllocator.selectAvailable(preferred, usedPorts, extraCheck)
            } catch (e: IllegalStateException) {
                throw SetupException("无法为 $field 分配空闲端口", 500, e)
            }
            if (selected != preferred) {
                portNotes += "$field 首选端口 $preferred 已被占用或冲突，自动改用 $selected"
            }
            usedPorts += selected
            return selected
        }

        val serverPort = choosePort(request.serverPort, "serverPort", 19132, proxyPortExtraCheck)
        val rconPort = if (module.capabilities.rcon) choosePort(request.rconPort, "rconPort", 25575) else 0
        val requestedExtra = request.extraPort
        val extraPort = when {
            requestedExtra != null -> choosePort(requestedExtra, "extraPort", requestedExtra)
            isProxy -> choosePort(null, "extraPort", if (serverPort == 19133) 19134 else 19133)
            else -> null
        }
        val effectiveProperties = if (isProxy && extraPort != null) {
            request.properties + ("backend.port" to extraPort.toString())
        } else {
            request.properties
        }
        val effectiveRequest = request.copy(
            serverPort = serverPort,
            rconPort = if (rconPort > 0) rconPort else null,
            extraPort = extraPort,
            properties = effectiveProperties,
        )
        val id = request.id.trim().takeIf { it.isNotEmpty() }?.also { validateInstanceId(it) }
            ?: generateInstanceId(request.name, module)
        val name = request.name.trim().ifBlank { "${module.displayName} 实例" }
        val memory = (request.memoryMb ?: 2048).also {
            if (it < 128 || it > 1_048_576) throw SetupValidationException("内存设置超出范围（128-1048576 MB）: $it")
        }
        val serverDir = store.serverRoot.resolve(id).toAbsolutePath().normalize()
        val now = clock()
        val record = BedrockInstanceRecord(
            id = id,
            name = name,
            target = module.id,
            version = version,
            phase = SetupPhases.INSTALLING,
            serverDir = serverDir.toString(),
            runtimeKind = module.runtimeRequirement.kind,
            runtimeSource = if (module.runtimeRequirement.required) runtimeSource else "",
            runtimeVersion = request.runtimeVersion.trim(),
            runtimePath = request.runtimePath.trim(),
            serverPort = serverPort,
            rconPort = rconPort,
            extraPort = extraPort,
            memoryMb = memory,
            autoStart = request.autoStart,
            acceptedLicense = request.acceptLicense,
            licenseAcceptedAt = if (request.acceptLicense) now else null,
            createdAt = now,
            updatedAt = now,
        )
        store.create(record)
        val task = newTask("INSTALL", module.id, id)
        portNotes.forEach { note -> taskLog(task, "端口自动调整：$note") }
        executor.execute { runDeploy(task, record, module, effectiveRequest, runtimeSource, host) }
        return DeploymentOperationResponse(
            status = "ok",
            message = "已开始部署 ${module.displayName} $version" +
                if (portNotes.isNotEmpty()) "（${portNotes.joinToString("；")}）" else "",
            task = task.snapshot(),
            instance = instanceDto(record),
        )
    }

    private fun runDeploy(
        task: DeploymentTask,
        record: BedrockInstanceRecord,
        module: BedrockTargetModule,
        request: BedrockDeployRequest,
        runtimeSource: String,
        host: HostPlatform,
    ) {
        var installed = false
        try {
            task.phase = "RUNTIME"
            task.message = "准备运行时"
            val runtime = if (module.runtimeRequirement.required) {
                resolveRuntime(
                    module = module,
                    source = runtimeSource,
                    version = request.runtimeVersion,
                    path = request.runtimePath,
                    task = task,
                    range = 0..30,
                )
            } else null
            if (task.cancel.get()) throw SetupException("任务已取消")
            @Suppress("UNCHECKED_CAST")
            var installedTarget: com.aluer.bedrock.common.InstalledTarget? = null
            task.phase = "INSTALLING"
            task.message = "安装 ${module.displayName} ${record.version}"
            task.progress = maxOf(task.progress, 32)
            val installLog: (String) -> Unit = { line -> taskLog(task, line) }
            val ctx = InstallContext(
                instanceDir = Path.of(record.serverDir),
                version = record.version,
                host = host,
                runtime = runtime,
                runtimeProvisioner = module.runtimeProvisioner(),
                request = request,
                log = installLog,
                progress = { pct, message ->
                    task.progress = (32 + (pct.coerceIn(0, 100) * 58 / 100)).coerceIn(32, 90)
                    task.message = message
                },
                cancel = task.cancel,
            )
            val target = module.install(ctx)
            installedTarget = target
            installed = true
            if (task.cancel.get()) throw SetupException("任务已取消")
            val installedRuntime = target.runtime ?: runtime
            val updated = record.copy(
                phase = SetupPhases.STOPPED,
                version = target.version,
                runtimeKind = module.runtimeRequirement.kind,
                runtimePath = installedRuntime?.path ?: record.runtimePath,
                runtimeVersion = installedRuntime?.version ?: record.runtimeVersion,
                runtimeSource = installedRuntime?.source ?: if (module.runtimeRequirement.required) runtimeSource else "",
                rconPassword = target.metadata["rconPassword"] ?: record.rconPassword,
                metadata = record.metadata + target.metadata,
                lastError = null,
            )
            store.update(updated)
            task.runtimePath = updated.runtimePath
            task.runtimeVersion = updated.runtimeVersion
            task.runtimeSource = updated.runtimeSource
            if (record.autoStart) {
                task.phase = "STARTING"
                task.message = "启动 ${module.displayName}"
                task.progress = 92
                startInternal(record.id, task)
            }
            task.progress = 100
            task.phase = "DONE"
            task.status = DeploymentTaskStatuses.SUCCEEDED
            task.message = "${module.displayName} ${target.version} 部署完成"
            task.finishedAt = clock()
            taskLog(task, task.message!!)
        } catch (e: Exception) {
            val cancelled = task.cancel.get()
            val message = e.message ?: e.javaClass.simpleName
            if (cancelled) {
                task.cancel.set(true)
            }
            if (!installed) {
                // 安装未完成：回滚实例记录与目录，不留下半成品
                runCatching { store.delete(record.id) }
                runCatching { deleteRecursively(Path.of(record.serverDir)) }
            } else {
                runCatching {
                    val latest = store.get(record.id)
                    if (latest != null) {
                        store.update(latest.copy(phase = SetupPhases.FAILED, lastError = message))
                    }
                }
            }
            taskLog(task, if (cancelled) "部署已中断" else "部署失败：$message")
            failTask(task, if (cancelled) "任务已中断" else message, cancelled = cancelled)
        }
    }

    private fun resolveRuntime(
        module: BedrockTargetModule,
        source: String,
        version: String,
        path: String,
        task: DeploymentTask,
        range: IntRange,
    ): RuntimeCandidate {
        val provisioner = module.runtimeProvisioner()
        val span = (range.last - range.first).coerceAtLeast(1)
        val context = ProvisionContext(
            host = HostPlatform.detect(),
            runtimeStoreRoot = runtimeStoreRoot,
            cacheDir = cacheDir,
            log = { line -> taskLog(task, line) },
            progress = { pct, message ->
                task.progress = (range.first + pct.coerceIn(0, 100) * span / 100).coerceIn(0, 100)
                task.message = message
            },
            cancel = task.cancel,
        )
        return provisioner.resolve(source, version, path, context)
    }

    /** 中断指定实例当前进行中的部署任务（运行时准备/安装/启动）。 */
    fun cancelTaskForInstance(id: String): ServerOperationResponse {
        val record = requireRecord(id)
        val runningTask = tasks.values
            .filter { it.instanceId == id && it.status == DeploymentTaskStatuses.RUNNING }
            .maxByOrNull { it.startedAt }
        val message = if (runningTask != null) {
            cancelTask(runningTask.id)
            "已请求中断任务"
        } else {
            "当前没有可中断的任务"
        }
        return ServerOperationResponse(
            status = "ok",
            message = message,
            instance = store.get(record.id)?.let(::instanceDto),
        )
    }

    // ─── 实例管理 ───────────────────────────────────────

    fun listDtos(): List<ServerInstanceDto> = store.list().sortedBy { it.createdAt }.map(::instanceDto)

    fun find(id: String): BedrockInstanceRecord? = store.get(id)
    fun isBedrockInstance(id: String): Boolean = store.get(id) != null

    fun instanceDto(record: BedrockInstanceRecord): ServerInstanceDto {
        val module = moduleMap[record.target.uppercase()]
        val capabilities = module?.capabilities?.toDto() ?: DeploymentCapabilitiesDto()
        val running = processes[record.id]?.manager?.isRunning() == true
        val rconConnected = if (capabilities.rcon && running) {
            runCatching { rconClientFor(record)?.connect() == true }.getOrDefault(false)
        } else false
        val phase = when {
            running && record.phase != SetupPhases.READY -> SetupPhases.READY
            else -> record.phase
        }
        val addonKind = when {
            capabilities.mods -> "mod"
            capabilities.plugins -> "plugin"
            else -> ""
        }
        return ServerInstanceDto(
            id = record.id,
            name = record.name,
            phase = phase,
            paperVersion = record.version,
            paperBuild = null,
            serverDir = record.serverDir,
            serverRunning = running,
            rconConnected = rconConnected,
            agentConnected = false,
            agentId = "",
            serverPort = record.serverPort,
            rconPort = record.rconPort,
            memoryMb = record.memoryMb,
            autoStart = record.autoStart,
            lastError = record.lastError,
            activeJob = tasks.values.filter { it.instanceId == record.id && it.status == DeploymentTaskStatuses.RUNNING }
                .maxByOrNull { it.startedAt }?.let { task ->
                    SetupJobDto(
                        id = task.id,
                        jobId = task.id,
                        type = task.kind.lowercase(),
                        phase = task.phase,
                        status = task.status,
                        progress = task.progress.coerceIn(0, 100) / 100.0,
                        progressPercent = task.progress.coerceIn(0, 100),
                        message = task.message,
                        error = task.error,
                        startedAt = task.startedAt,
                        finishedAt = task.finishedAt,
                    )
                },
            job = null,
            eulaAcceptedAt = record.licenseAcceptedAt,
            javaPath = if (record.runtimeKind == com.aluer.protocol.deployment.RuntimeKinds.JAVA) record.runtimePath else "",
            managedJava = record.runtimeSource == RuntimeSources.MANAGED &&
                record.runtimeKind == com.aluer.protocol.deployment.RuntimeKinds.JAVA,
            jvmFlags = emptyList(),
            createdAt = record.createdAt,
            updatedAt = record.updatedAt,
            default = false,
            enabled = config.selfhost.isEnabled(),
            platform = record.target,
            gameVersion = record.version,
            loaderVersion = "",
            supportsRcon = capabilities.rcon,
            supportsAgent = false,
            requiresEula = false,
            configFormat = "properties",
            addonKind = addonKind,
            addonDirectory = capabilities.pluginDirectory,
            proxy = module?.role == "PROXY" || capabilities.proxyBackends,
            edition = DeploymentEditions.BEDROCK,
            bedrockTarget = record.target,
            capabilities = capabilities,
            runtimeKind = record.runtimeKind,
            runtimeSource = record.runtimeSource,
            runtimeVersion = record.runtimeVersion,
            runtimePath = record.runtimePath,
            maintenanceStatus = module?.maintenanceStatus ?: "ACTIVE",
            extraPort = record.extraPort,
        )
    }

    fun start(id: String): ServerOperationResponse {
        requireEnabled()
        val record = requireRecord(id)
        val message = startInternal(id, null)
        return ServerOperationResponse(
            status = "ok",
            message = message,
            instance = store.get(id)?.let(::instanceDto),
        )
    }

    private fun startInternal(id: String, task: DeploymentTask?): String {
        val record = requireRecord(id)
        val module = requireModule(record.target)
        val holder = processes.computeIfAbsent(id) {
            ProcessHolder().also { h -> h.currentId = id }
        }
        if (holder.manager.isRunning()) return "实例已在运行"
        if (record.phase == SetupPhases.INSTALLING || record.phase == SetupPhases.NOT_CONFIGURED) {
            throw SetupConflictException("实例尚未安装完成，无法启动")
        }
        val runtime = runtimeFromRecord(record, module)
        val spec = module.launchSpec(
            LaunchContext(
                instanceDir = Path.of(record.serverDir),
                version = record.version,
                host = HostPlatform.detect(),
                runtime = runtime,
                request = LaunchRequest(
                    serverPort = record.serverPort,
                    rconPort = record.rconPort,
                    extraPort = record.extraPort,
                    memoryMb = record.memoryMb,
                    rconPassword = record.rconPassword,
                ),
            ),
        )
        if (task != null) {
            taskLog(task, "启动 ${module.displayName} ${record.version}")
        } else {
            publishDeploymentLog(record.id, module.id, "启动 ${module.displayName} ${record.version}")
        }
        val result = holder.manager.start(spec, timeoutSeconds = 600L)
        if (!result.started) {
            store.update(record.copy(phase = SetupPhases.FAILED, lastError = result.message))
            throw SetupException(result.message, 500)
        }
        store.update(record.copy(phase = SetupPhases.READY, lastError = null))
        return "实例已启动（pid=${result.pid}）"
    }

    fun stop(id: String): ServerOperationResponse {
        requireEnabled()
        val record = requireRecord(id)
        val holder = processes[id]
        val result = holder?.manager?.stop() ?: com.aluer.bedrock.common.BedrockStopResult(false, false, "实例未运行")
        rconClients.remove(id)?.let { runCatching { it.close() } }
        if (result.stopped) {
            store.update(record.copy(phase = SetupPhases.STOPPED, lastError = null))
        }
        return ServerOperationResponse(
            status = "ok",
            message = result.message,
            instance = store.get(id)?.let(::instanceDto),
        )
    }

    fun restart(id: String): ServerOperationResponse {
        requireEnabled()
        val record = requireRecord(id)
        processes[id]?.manager?.stop()
        rconClients.remove(id)?.let { runCatching { it.close() } }
        store.update(record.copy(phase = SetupPhases.STOPPED))
        val message = startInternal(id, null)
        return ServerOperationResponse(
            status = "ok",
            message = "实例已重启：$message",
            instance = store.get(id)?.let(::instanceDto),
        )
    }

    fun delete(id: String, deleteFiles: Boolean): Boolean {
        requireEnabled()
        val record = requireRecord(id)
        val holder = processes.remove(id)
        holder?.manager?.shutdown()
        rconClients.remove(id)?.let { runCatching { it.close() } }
        val deleted = store.delete(id)
        if (deleted && deleteFiles) {
            val dir = runCatching { Path.of(record.serverDir).toAbsolutePath().normalize() }.getOrNull()
            val root = store.serverRoot.toAbsolutePath().normalize()
            if (dir != null && dir.startsWith(root) && dir != root) {
                deleteRecursively(dir)
            }
        }
        return deleted
    }

    fun update(id: String, name: String?, memoryMb: Int?, autoStart: Boolean?): ServerInstanceDto {
        requireEnabled()
        val record = requireRecord(id)
        if (processes[id]?.manager?.isRunning() == true) {
            throw SetupConflictException("实例运行中，无法修改配置")
        }
        memoryMb?.let { if (it < 128 || it > 1_048_576) throw SetupValidationException("内存设置超出范围: $it") }
        val updated = store.update(
            record.copy(
                name = name?.trim()?.takeIf { it.isNotEmpty() } ?: record.name,
                memoryMb = memoryMb ?: record.memoryMb,
                autoStart = autoStart ?: record.autoStart,
            ),
        )
        return instanceDto(updated)
    }

    // ─── 控制台 / RCON ──────────────────────────────────

    fun sendCommand(id: String, command: String): ServerCommandResponse {
        val record = requireRecord(id)
        val cleaned = command.trim()
        if (cleaned.isEmpty() || cleaned.length > 1000 || cleaned.contains('\n') || cleaned.contains('\r')) {
            throw SetupValidationException("控制台命令无效")
        }
        val holder = processes[id]
        if (holder == null || !holder.manager.isRunning()) {
            throw SetupConflictException("实例未运行，无法执行命令")
        }
        val module = requireModule(record.target)
        if (module.capabilities.rcon) {
            val rcon = rconClientFor(record, create = true)
            if (rcon != null && runCatching { rcon.connect() }.getOrDefault(false)) {
                val output = runCatching { rcon.executeCommand(cleaned) }.getOrDefault("")
                return ServerCommandResponse(command = cleaned, output = output, transport = "rcon", ok = true)
            }
        }
        if (!holder.manager.sendCommand(cleaned)) {
            throw SetupException("无法写入服务端控制台", 503)
        }
        return ServerCommandResponse(command = cleaned, output = "", transport = "console", ok = true)
    }

    private fun rconClientFor(record: BedrockInstanceRecord, create: Boolean = false): RconClient? {
        rconClients[record.id]?.let { return it }
        if (!create) {
            val existing = rconClients[record.id]
            if (existing != null) return existing
        }
        if (record.rconPassword.isBlank() || record.rconPort <= 0) return null
        val client = rconClients.computeIfAbsent(record.id) {
            RconClient(config).also { rcon ->
                rcon.setEndpoint("127.0.0.1", record.rconPort, record.rconPassword)
            }
        }
        return client
    }

    private fun publishProcessLog(instanceId: String?, level: String, line: String) {
        val id = instanceId ?: return
        runCatching {
            logHub.publish(
                LogEntry(
                    timestamp = clock(),
                    level = LogLevels.normalize(level),
                    source = LogSources.MINECRAFT,
                    logger = "bedrock",
                    thread = Thread.currentThread().name,
                    message = line,
                    fields = mapOf("instanceId" to id, "console" to "true"),
                ),
            )
        }
    }

    private fun handleProcessExit(id: String, code: Int, expected: Boolean) {
        if (expected) return
        val record = store.get(id) ?: return
        if (record.phase == SetupPhases.STOPPED || record.phase == SetupPhases.INSTALLING) return
        runCatching {
            store.update(
                record.copy(
                    phase = if (code == 0) SetupPhases.STOPPED else SetupPhases.FAILED,
                    lastError = if (code == 0) null else "服务端进程意外退出 (exit=$code)",
                ),
            )
        }
    }

    // ─── 配置 ──────────────────────────────────────────

    fun getConfig(id: String): ServerConfigDto {
        val record = requireRecord(id)
        val path = configPath(record)
        val props = ConfigFiles.read(path)
        val entries = props.entries.map { (key, value) -> configEntry(key, value) }
        return ServerConfigDto(
            instanceId = record.id,
            serverDir = record.serverDir,
            running = processes[id]?.manager?.isRunning() == true,
            serverPort = record.serverPort,
            rconPort = record.rconPort,
            properties = props,
            entries = entries,
            icon = com.aluer.protocol.server.ServerIconInfoDto(),
        )
    }

    fun updateConfig(id: String, request: ServerConfigUpdateRequest): ServerConfigUpdateResponse {
        requireEnabled()
        val record = requireRecord(id)
        val path = configPath(record)
        val before = ConfigFiles.read(path)
        validateProperties(request.properties)
        val valid = request.properties
        val changed = valid.filter { (k, v) -> before[k] != v }
        if (changed.isNotEmpty()) {
            ConfigFiles.update(path, overrides = changed)
        }
        val running = processes[id]?.manager?.isRunning() == true
        var restarting = false
        if (changed.isNotEmpty() && running && request.restart) {
            restart(id)
            restarting = true
        }
        return ServerConfigUpdateResponse(
            status = "saved",
            restartRequired = changed.isNotEmpty() && running && !restarting,
            restarting = restarting,
            changedKeys = changed.keys.toList(),
            config = getConfig(id),
        )
    }

    private fun configPath(record: BedrockInstanceRecord): Path {
        val module = requireModule(record.target)
        val dir = Path.of(record.serverDir)
        return when (module.id.uppercase()) {
            BedrockTargets.ENDSTONE -> dir.resolve("bedrock_server").resolve("server.properties")
            BedrockTargets.ENDLINK -> dir.resolve("config.properties")
            else -> dir.resolve("server.properties")
        }
    }

    private fun configEntry(key: String, value: String): ServerConfigEntryDto {
        val boolean = value.equals("true", true) || value.equals("false", true)
        val int = value.toIntOrNull()
        return ServerConfigEntryDto(
            key = key,
            value = value,
            type = when {
                boolean -> "boolean"
                int != null -> "int"
                else -> "string"
            },
            label = key,
            description = "",
            group = "basic",
            groupTitle = "目标配置（文件：server.properties / config.properties）",
            restartRequired = true,
        )
    }

    // ─── 插件 / Mod 文件管理 ────────────────────────────

    fun listAddons(id: String): ServerAddonsResponse {
        val record = requireRecord(id)
        val module = requireModule(record.target)
        val caps = module.capabilities
        val kind = if (caps.mods) "mod" else "plugin"
        val relative = caps.pluginDirectory
        val dir = if (relative.isBlank()) null else Path.of(record.serverDir).resolve(relative).normalize()
        val items = ArrayList<ServerAddonDto>()
        val disabledDir = dir?.let { it.resolveSibling("${it.name}-disabled") }
        if (dir != null && Files.isDirectory(dir)) {
            Files.list(dir).use { stream ->
                stream.sorted().forEach { path ->
                    if (Files.isRegularFile(path) || Files.isDirectory(path)) {
                        items += addonDto(path, enabled = true, isMod = caps.mods)
                    }
                }
            }
        }
        if (disabledDir != null && Files.isDirectory(disabledDir)) {
            Files.list(disabledDir).use { stream ->
                stream.sorted().forEach { path ->
                    if (Files.isRegularFile(path) || Files.isDirectory(path)) {
                        items += addonDto(path, enabled = false, isMod = caps.mods)
                    }
                }
            }
        }
        return ServerAddonsResponse(
            instanceId = record.id,
            platform = record.target,
            kind = kind,
            directory = relative,
            disabledDirectory = relative.takeIf { it.isNotBlank() }?.let { "$it-disabled" } ?: "",
            running = processes[id]?.manager?.isRunning() == true,
            items = items,
        )
    }

    private fun addonDto(path: Path, enabled: Boolean, isMod: Boolean): ServerAddonDto {
        val isDirectory = Files.isDirectory(path)
        val size = if (isDirectory) directorySize(path) else runCatching { Files.size(path) }.getOrDefault(0L)
        val sha = if (isDirectory) "" else runCatching { sha256(path) }.getOrDefault("")
        val fileName = path.fileName.toString()
        return ServerAddonDto(
            fileName = fileName,
            name = fileName.substringBeforeLast('.', fileName),
            version = "",
            description = if (isDirectory) "目录型 Mod" else "",
            sizeBytes = size,
            sha256 = sha,
            enabled = enabled,
            managed = false,
            protected = false,
            isMod = isMod,
            modifiedAt = runCatching { Files.getLastModifiedTime(path).toMillis() }.getOrDefault(0L),
        )
    }

    fun uploadAddon(
        id: String,
        filename: String,
        input: java.io.InputStream,
        replace: Boolean,
        restart: Boolean,
    ): ServerAddonOperationResponse {
        requireEnabled()
        val record = requireRecord(id)
        val module = requireModule(record.target)
        val caps = module.capabilities
        if (!caps.plugins && !caps.mods) {
            throw SetupValidationException("${module.displayName} 不支持插件或 Mod")
        }
        val safeName = validateAddonName(filename)
        validateAddonExtension(safeName, caps.pluginExtensions, caps.mods)
        val dir = addonDirectory(record, module, create = true)
        val target = dir.resolve(safeName).normalize()
        if (!target.startsWith(dir)) throw SetupValidationException("非法插件文件名: $filename")
        if (Files.exists(target) && !replace) throw SetupConflictException("文件已存在: $safeName")
        val tmp = dir.resolve(".$safeName.tmp-${System.nanoTime()}")
        var total = 0L
        try {
            Files.newOutputStream(tmp).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_ADDON_BYTES) throw SetupValidationException("插件文件超过 100 MB 限制")
                    out.write(buffer, 0, read)
                }
            }
            if (total == 0L) throw SetupValidationException("上传文件为空")
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
        val running = processes[id]?.manager?.isRunning() == true
        if (restart && running) restart(id)
        return ServerAddonOperationResponse(
            status = "ok",
            message = "已上传 $safeName",
            restartRequired = running && !restart,
            restarting = running && restart,
            changedFiles = listOf(safeName),
            addons = listAddons(id),
        )
    }

    fun toggleAddon(id: String, fileName: String, restart: Boolean): ServerAddonOperationResponse {
        requireEnabled()
        val record = requireRecord(id)
        val module = requireModule(record.target)
        if (!module.capabilities.plugins && !module.capabilities.mods) {
            throw SetupValidationException("${module.displayName} 不支持插件或 Mod")
        }
        val safeName = validateAddonName(fileName)
        val activeDir = addonDirectory(record, module, create = true)
        val disabledDir = activeDir.resolveSibling("${activeDir.name}-disabled").also { Files.createDirectories(it) }
        val active = activeDir.resolve(safeName)
        val disabled = disabledDir.resolve(safeName)
        val (from, to, message) = when {
            Files.exists(active) -> Triple(active, disabled, "已禁用 $safeName")
            Files.exists(disabled) -> Triple(disabled, active, "已启用 $safeName")
            else -> throw SetupValidationException("未找到插件/Mod: $fileName")
        }
        if (Files.exists(to)) throw SetupConflictException("目标目录已存在同名文件: $safeName")
        Files.move(from, to)
        val running = processes[id]?.manager?.isRunning() == true
        if (restart && running) restart(id)
        return ServerAddonOperationResponse(
            status = "ok",
            message = message,
            restartRequired = running && !restart,
            restarting = running && restart,
            changedFiles = listOf(safeName),
            addons = listAddons(id),
        )
    }

    fun deleteAddon(id: String, fileName: String, restart: Boolean): ServerAddonOperationResponse {
        requireEnabled()
        val record = requireRecord(id)
        val module = requireModule(record.target)
        val safeName = validateAddonName(fileName)
        val activeDir = addonDirectory(record, module, create = false)
        val disabledDir = activeDir.resolveSibling("${activeDir.name}-disabled")
        val active = activeDir.resolve(safeName)
        val disabled = disabledDir.resolve(safeName)
        val target = when {
            Files.exists(active) -> active
            Files.exists(disabled) -> disabled
            else -> throw SetupValidationException("未找到插件/Mod: $fileName")
        }
        deleteRecursively(target)
        val running = processes[id]?.manager?.isRunning() == true
        if (restart && running) restart(id)
        return ServerAddonOperationResponse(
            status = "ok",
            message = "已删除 $fileName",
            restartRequired = running && !restart,
            restarting = running && restart,
            changedFiles = listOf(safeName),
            addons = listAddons(id),
        )
    }

    fun addonFile(id: String, fileName: String): Path {
        val record = requireRecord(id)
        val module = requireModule(record.target)
        if (!module.capabilities.plugins && !module.capabilities.mods) {
            throw SetupValidationException("${module.displayName} 不支持插件或 Mod")
        }
        val safeName = validateAddonName(fileName)
        val dir = addonDirectory(record, module, create = false)
        val active = dir.resolve(safeName).normalize()
        if (Files.isRegularFile(active)) return active
        val disabled = dir.resolveSibling("${dir.name}-disabled").resolve(safeName).normalize()
        if (Files.isRegularFile(disabled)) return disabled
        throw SetupValidationException("未找到插件/Mod: $fileName")
    }

    private fun addonDirectory(
        record: BedrockInstanceRecord,
        module: BedrockTargetModule,
        create: Boolean,
    ): Path {
        val relative = module.capabilities.pluginDirectory
        if (relative.isBlank()) throw SetupValidationException("${module.displayName} 未声明插件目录")
        val base = Path.of(record.serverDir).toAbsolutePath().normalize()
        val dir = base.resolve(relative).normalize()
        if (!dir.startsWith(base)) throw SetupValidationException("插件目录越界")
        if (create) Files.createDirectories(dir)
        return dir
    }

    private fun validateAddonName(fileName: String): String {
        val safe = fileName.trim()
        if (safe.isEmpty() || safe.length > 200 || safe == "." || safe == ".." ||
            safe.contains('/') || safe.contains('\\') || safe.contains('\u0000')
        ) {
            throw SetupValidationException("非法插件文件名: $fileName")
        }
        return safe
    }

    private fun validateAddonExtension(fileName: String, allowed: List<String>, mods: Boolean) {
        if (allowed.isEmpty()) return
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val normalized = allowed.map { it.trim().lowercase().removePrefix(".") }
        if (ext !in normalized) {
            val label = if (mods) "Mod" else "插件"
            throw SetupValidationException("不支持的 $label 格式: .$ext（允许：${normalized.joinToString("、") { ".$it" }}）")
        }
    }

    // ─── 基础工具 ───────────────────────────────────────

    private fun requireRecord(id: String): BedrockInstanceRecord =
        store.get(id) ?: throw SetupValidationException("未找到基岩版实例: $id")

    private fun requireModule(target: String): BedrockTargetModule =
        moduleMap[target.trim().uppercase()]
            ?: throw SetupValidationException("不支持的基岩版目标: $target")

    private fun requireEnabled() {
        if (!config.selfhost.isEnabled()) throw SetupDisabledException()
    }

    private fun runtimeFromRecord(record: BedrockInstanceRecord, module: BedrockTargetModule): RuntimeCandidate? {
        if (!module.runtimeRequirement.required) return null
        if (record.runtimePath.isBlank()) {
            // 让目标模块给出明确错误，例如需要重新准备运行时
            return RuntimeCandidate(
                kind = record.runtimeKind,
                version = record.runtimeVersion,
                path = "",
                source = record.runtimeSource.ifBlank { RuntimeSources.SYSTEM },
                managed = record.runtimeSource == RuntimeSources.MANAGED,
                usable = false,
                summary = "运行时缺失",
                issues = listOf("实例状态缺少运行时路径，请重新准备运行时"),
            )
        }
        return RuntimeCandidate(
            kind = record.runtimeKind,
            version = record.runtimeVersion,
            path = record.runtimePath,
            source = record.runtimeSource.ifBlank { RuntimeSources.SYSTEM },
            managed = record.runtimeSource == RuntimeSources.MANAGED,
            usable = true,
            summary = "${record.runtimeKind} ${record.runtimeVersion}",
        )
    }

    private fun occupiedPorts(): Set<Int> {
        val result = HashSet<Int>()
        result += store.usedPorts()
        jeStore?.list()?.forEach { instance ->
            result += instance.state.serverPort
            if (instance.state.rconPort > 0) result += instance.state.rconPort
        }
        return result
    }

    private fun validateProperties(properties: Map<String, String>) {
        if (properties.size > 200) throw SetupValidationException("配置项过多（最多 200 项）")
        properties.forEach { (key, value) ->
            if (key.isEmpty() || key.length > 200 || !Regex("^[A-Za-z0-9._-]+$").matches(key)) {
                throw SetupValidationException("非法配置键: $key")
            }
            if (value.length > 4096 || value.contains('\n') || value.contains('\r') || value.contains('\u0000')) {
                throw SetupValidationException("非法配置值: $key")
            }
        }
    }

    private fun validatePort(port: Int, field: String) {
        if (port !in 1..65535) throw SetupValidationException("$field 无效: $port")
    }

    private fun validateInstanceId(id: String) {
        if (!Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$").matches(id)) {
            throw SetupValidationException("实例 ID 仅允许字母、数字、下划线和连字符（最长 64）: $id")
        }
    }

    private fun generateInstanceId(name: String, module: BedrockTargetModule): String {
        val base = (name.trim().lowercase().ifBlank { module.id.lowercase() })
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-', '_')
            .take(32)
            .ifBlank { "bedrock" }
        val taken = (store.list().map { it.id } + (jeStore?.list()?.map { it.id } ?: emptyList())).toSet()
        var candidate = base
        var index = 2
        while (candidate in taken) {
            candidate = "${base.take(28)}-$index"
            index++
        }
        return candidate
    }

    private fun directorySize(dir: Path): Long = runCatching {
        Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.mapToLong { runCatching { Files.size(it) }.getOrDefault(0L) }.sum()
        }
    }.getOrDefault(0L)

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    companion object {
        const val MAX_ADDON_BYTES = 100L * 1024 * 1024
    }
}
