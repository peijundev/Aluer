package com.aluer.web

import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.protocol.log.LogProtocolJson
import com.aluer.protocol.server.ServerAddonOperationResponse
import com.aluer.protocol.server.ServerAddonsResponse
import com.aluer.protocol.server.GeyserInstallRequest
import com.aluer.protocol.server.GeyserOperationResponse
import com.aluer.protocol.server.GeyserStatusDto
import com.aluer.protocol.server.ServerBroadcastRequest
import com.aluer.protocol.server.ServerCommandRequest
import com.aluer.protocol.server.ServerCommandResponse
import com.aluer.protocol.server.ServerConfigDto
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.protocol.server.ServerConfigUpdateResponse
import com.aluer.protocol.server.ServerCreateInstanceRequest
import com.aluer.protocol.server.ServerDownloadRequest
import com.aluer.protocol.server.ServerIconUpdateRequest
import com.aluer.protocol.server.ServerInstanceDto
import com.aluer.protocol.server.ServerInstancesResponse
import com.aluer.protocol.server.ServerJavaEnsureRequest
import com.aluer.protocol.server.ServerJavaRuntimesResponse
import com.aluer.protocol.server.ServerOperationResponse
import com.aluer.protocol.server.ServerPlayerActionRequest
import com.aluer.protocol.server.ServerPlayerActionResponse
import com.aluer.protocol.server.ServerPlayersResponse
import com.aluer.protocol.server.ServerUpdateInstanceRequest
import com.aluer.selfhost.ManagedJavaRuntimeManager
import com.aluer.selfhost.SetupConflictException
import com.aluer.selfhost.SetupDisabledException
import com.aluer.selfhost.SetupException
import com.aluer.selfhost.SetupValidationException
import com.aluer.protocol.server.ServerPlatformsResponse
import com.aluer.protocol.server.ServerPlatformLoadersResponse
import com.aluer.protocol.server.ServerPlatformVersionsResponse
import com.aluer.selfhost.ServerInstanceManager
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.selfhost.platform.PlatformCatalogService
import com.aluer.server.logs.LogHub
import com.aluer.server.deployment.BedrockDeploymentService
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 多实例 Paper 服务器管理接口（实例 CRUD、安装/版本切换、电源、控制台、广播、玩家原生控制、托管 Java）。
 *
 * <p>所有 `/api` 接口由 [ApiTokenFilter] 统一鉴权；运行期实例操作委托给
 * [ServerInstanceManager]，与旧单实例 `/api/setup/` 接口并行可用。</p>
 */
@RestController
@RequestMapping("/api/server")
class ServerController(
    private val config: ServerGuardConfig,
    private val manager: ServerInstanceManager,
    private val store: ServerInstanceStore,
    private val logHub: LogHub,
    private val javaRuntimeManager: ManagedJavaRuntimeManager,
    private val platformCatalog: PlatformCatalogService,
    private val bedrock: BedrockDeploymentService,
) {
    private val streamExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-server-console-stream").apply { isDaemon = true }
    }

    // ─── 平台目录 ─────────────────────────────────────

    @GetMapping("/platforms")
    fun platforms(): ServerPlatformsResponse = ServerPlatformsResponse(
        items = com.aluer.protocol.server.ServerPlatform.entries.map { it.toDto() },
    )

    @GetMapping("/platforms/{platform}/versions")
    fun platformVersions(
        @PathVariable platform: String,
        @RequestParam(defaultValue = "false") includePrereleases: Boolean,
    ): ServerPlatformVersionsResponse {
        val resolved = com.aluer.protocol.server.ServerPlatform.fromId(platform)
            ?: throw SetupValidationException("不支持的平台: $platform")
        return platformCatalog.listVersions(resolved, includePrereleases)
    }

    @GetMapping("/platforms/{platform}/versions/{gameVersion}/loaders")
    fun platformLoaders(
        @PathVariable platform: String,
        @PathVariable gameVersion: String,
        @RequestParam(defaultValue = "false") includePrereleases: Boolean,
    ): ServerPlatformLoadersResponse {
        val resolved = com.aluer.protocol.server.ServerPlatform.fromId(platform)
            ?: throw SetupValidationException("不支持的平台: $platform")
        return platformCatalog.listLoaders(resolved, gameVersion, includePrereleases)
    }

    // ─── Geyser / Floodgate 版本可用性 ─────────────────

    @GetMapping("/geyser/availability")
    fun geyserAvailability(
        @RequestParam platform: String,
        @RequestParam gameVersion: String,
    ): GeyserStatusDto {
        requireEnabled()
        val resolved = com.aluer.protocol.server.ServerPlatform.fromId(platform)
            ?: throw SetupValidationException("不支持的平台: $platform")
        return manager.geyserAvailability(resolved, gameVersion)
    }

    // ─── 实例列表与 CRUD ─────────────────────────────

    @GetMapping("/instances")
    fun listInstances(): ServerInstancesResponse = ServerInstancesResponse(
        items = manager.listDtos() + bedrock.listDtos(),
        defaultInstanceId = store.defaultInstanceId(),
        enabled = config.selfhost.isEnabled(),
        javaRuntimes = javaRuntimeManager.allRuntimes(),
    )

    @GetMapping("/instances/{id}")
    fun getInstance(@PathVariable id: String): ResponseEntity<ServerInstanceDto> {
        bedrock.find(id)?.let { return ResponseEntity.ok(bedrock.instanceDto(it)) }
        val instance = store.get(id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(manager.instanceDto(instance))
    }

    @PostMapping("/instances")
    fun createInstance(@RequestBody request: ServerCreateInstanceRequest): ResponseEntity<ServerInstanceDto> {
        requireEnabled()
        val created = manager.createDocumented(request)
        return ResponseEntity.status(HttpStatus.CREATED).body(created)
    }

    @PutMapping("/instances/{id}")
    fun updateInstance(
        @PathVariable id: String,
        @RequestBody request: ServerUpdateInstanceRequest,
    ): ServerInstanceDto {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) {
            return bedrock.update(id, request.name, request.memoryMb, request.autoStart)
        }
        val updated = manager.updateInstance(id, request)
        return manager.instanceDto(updated)
    }

    @DeleteMapping("/instances/{id}")
    fun deleteInstance(
        @PathVariable id: String,
        @RequestParam(defaultValue = "false") deleteFiles: Boolean,
    ): Map<String, Any?> {
        requireEnabled()
        val deleted = if (bedrock.isBedrockInstance(id)) {
            bedrock.delete(id, deleteFiles)
        } else {
            manager.deleteInstance(id, deleteFiles)
        }
        if (!deleted) {
            throw SetupValidationException("未找到实例: $id")
        }
        return linkedMapOf("status" to "ok", "id" to id, "deletedFiles" to deleteFiles)
    }

    @PostMapping("/instances/{id}/default")
    fun setDefault(@PathVariable id: String): Map<String, Any?> {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) throw SetupValidationException("基岩版实例不支持设为 Java 默认实例")
        if (!manager.setDefaultInstance(id)) {
            throw SetupValidationException("未找到实例: $id")
        }
        return linkedMapOf("status" to "ok", "defaultInstanceId" to id)
    }

    // ─── 安装/版本/EULA/初始化 ────────────────────────

    @PostMapping("/instances/{id}/download")
    fun download(
        @PathVariable id: String,
        @RequestBody request: ServerDownloadRequest,
    ): ResponseEntity<ServerOperationResponse> {
        requireEnabled()
        val result = manager.startDownload(id, request)
        return ResponseEntity.status(if (result.jobId != null) HttpStatus.ACCEPTED else HttpStatus.OK).body(result)
    }

    @PostMapping("/instances/{id}/version")
    fun switchVersion(
        @PathVariable id: String,
        @RequestBody request: ServerDownloadRequest,
    ): ResponseEntity<ServerOperationResponse> {
        requireEnabled()
        val result = manager.switchVersion(id, request)
        return ResponseEntity.status(if (result.jobId != null) HttpStatus.ACCEPTED else HttpStatus.OK).body(result)
    }

    @PostMapping("/instances/{id}/download/cancel")
    fun cancelDownload(@PathVariable id: String): ServerOperationResponse {
        requireEnabled()
        return manager.cancelTask(id)
    }

    @PostMapping("/instances/{id}/task/cancel")
    fun cancelTask(@PathVariable id: String): ServerOperationResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.cancelTaskForInstance(id)
        return manager.cancelTask(id)
    }

    @PostMapping("/instances/{id}/eula/agree")
    fun agreeEula(@PathVariable id: String): ResponseEntity<ServerOperationResponse> {
        requireEnabled()
        val result = manager.agreeEula(id)
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result)
    }

    @PostMapping("/instances/{id}/eula/decline")
    fun declineEula(@PathVariable id: String): ServerInstanceDto {
        requireEnabled()
        return manager.declineEula(id)
    }

    @PostMapping("/instances/{id}/initialize")
    fun initialize(@PathVariable id: String): ResponseEntity<ServerOperationResponse> {
        requireEnabled()
        val result = manager.initialize(id)
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result)
    }

    // ─── 电源管理 ─────────────────────────────────────

    @PostMapping("/instances/{id}/start")
    fun start(@PathVariable id: String): ServerOperationResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.start(id)
        return manager.startServer(id)
    }

    @PostMapping("/instances/{id}/stop")
    fun stop(@PathVariable id: String): ServerOperationResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.stop(id)
        return manager.stopServer(id)
    }

    @PostMapping("/instances/{id}/restart")
    fun restart(@PathVariable id: String): ServerOperationResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.restart(id)
        return manager.restartServer(id)
    }

    // ─── 控制台 ───────────────────────────────────────

    @PostMapping("/instances/{id}/console/command")
    fun consoleCommand(
        @PathVariable id: String,
        @RequestBody request: ServerCommandRequest,
    ): ServerCommandResponse = if (bedrock.isBedrockInstance(id)) {
        bedrock.sendCommand(id, request.command)
    } else {
        manager.executeConsoleCommand(id, request.command)
    }

    @GetMapping("/instances/{id}/console/history")
    fun consoleHistory(
        @PathVariable id: String,
        @RequestParam(defaultValue = "500") limit: Int,
    ): Map<String, Any?> {
        if (store.get(id) == null && !bedrock.isBedrockInstance(id)) throw SetupValidationException("未找到实例: $id")
        val page = logHub.history(limit = limit.coerceIn(1, 2000), instanceId = id)
        return linkedMapOf(
            "items" to page.items,
            "latestSeq" to page.latestSeq,
            "oldestSeq" to page.oldestSeq,
            "dropped" to page.dropped,
        )
    }

    @GetMapping(value = ["/instances/{id}/console/stream"], produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun consoleStream(
        @PathVariable id: String,
        @RequestParam(required = false) afterSeq: Long?,
        @RequestHeader(value = "Last-Event-ID", required = false) lastEventId: String?,
    ): ResponseEntity<SseEmitter> {
        if (store.get(id) == null && !bedrock.isBedrockInstance(id)) throw SetupValidationException("未找到实例: $id")
        val emitter = SseEmitter(0L)
        val resumeAfter = afterSeq ?: lastEventId?.trim()?.toLongOrNull() ?: 0L
        val subscription = logHub.subscribe(source = null, instanceId = id, queueCapacity = 512)
        val closed = AtomicBoolean(false)
        val close = { if (closed.compareAndSet(false, true)) subscription.close() }
        emitter.onCompletion(close)
        emitter.onTimeout { close(); runCatching { emitter.complete() } }
        emitter.onError { close() }
        streamExecutor.execute {
            try {
                emitter.send(
                    SseEmitter.event().name("ready").data(
                        mapOf("instanceId" to id, "latestSeq" to logHub.latestSeq(), "oldestSeq" to logHub.oldestSeq()),
                        MediaType.APPLICATION_JSON,
                    ),
                )
                if (resumeAfter > 0) {
                    val replay = logHub.entriesAfter(
                        afterSeq = resumeAfter,
                        source = null,
                        jobId = null,
                        limit = 2000,
                        instanceId = id,
                    )
                    for (entry in replay) {
                        emitter.send(SseEmitter.event().name("log").id(entry.seq.toString()).data(LogProtocolJson.encode(entry)))
                    }
                }
                var heartbeat = System.currentTimeMillis()
                while (!closed.get()) {
                    val entry = try {
                        subscription.poll(250L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt(); null
                    }
                    if (entry != null) {
                        emitter.send(SseEmitter.event().name("log").id(entry.seq.toString()).data(LogProtocolJson.encode(entry)))
                    }
                    val now = System.currentTimeMillis()
                    if (now - heartbeat >= 15_000L) {
                        heartbeat = now
                        emitter.send(SseEmitter.event().comment("heartbeat"))
                    }
                }
            } catch (_: Exception) {
                close()
                runCatching { emitter.complete() }
            }
        }
        return ResponseEntity.ok()
            .header("Cache-Control", "no-cache")
            .header("X-Accel-Buffering", "no")
            .body(emitter)
    }

    // ─── 广播 / 玩家 ──────────────────────────────────

    @PostMapping("/instances/{id}/broadcast")
    fun broadcast(
        @PathVariable id: String,
        @RequestBody request: ServerBroadcastRequest,
    ): ServerCommandResponse {
        if (bedrock.isBedrockInstance(id)) {
            val text = request.message.replace(Regex("[\r\n]+"), " ").trim()
            if (text.isEmpty()) throw SetupValidationException("广播内容不能为空")
            val result = bedrock.sendCommand(id, "say $text")
            return result.copy(command = "say $text")
        }
        return manager.broadcast(id, request.message)
    }

    @GetMapping("/instances/{id}/players")
    fun players(@PathVariable id: String): ServerPlayersResponse {
        if (bedrock.isBedrockInstance(id)) {
            return ServerPlayersResponse(available = false)
        }
        return manager.listPlayers(id)
    }

    @PostMapping("/instances/{id}/players/{player}/action")
    fun playerAction(
        @PathVariable id: String,
        @PathVariable player: String,
        @RequestBody request: ServerPlayerActionRequest,
    ): ServerPlayerActionResponse = manager.playerAction(id, player, request)

    @PostMapping("/instances/{id}/whitelist")
    fun whitelist(
        @PathVariable id: String,
        @RequestBody body: Map<String, String>,
    ): ServerCommandResponse = manager.whitelist(id, body["action"].orEmpty())

    // ─── 服务器配置（server.properties）与图标 ─────────

    @GetMapping("/instances/{id}/config")
    fun getConfig(@PathVariable id: String): ServerConfigDto =
        if (bedrock.isBedrockInstance(id)) bedrock.getConfig(id) else manager.getServerConfig(id)

    @PutMapping("/instances/{id}/config")
    fun updateConfig(
        @PathVariable id: String,
        @RequestBody request: ServerConfigUpdateRequest,
    ): ServerConfigUpdateResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.updateConfig(id, request)
        return manager.updateServerConfig(id, request)
    }

    @GetMapping("/instances/{id}/icon")
    fun getIcon(@PathVariable id: String): ResponseEntity<ByteArray> {
        val bytes = manager.serverIconBytes(id)
            ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok()
            .contentType(MediaType.IMAGE_PNG)
            .header("Cache-Control", "no-cache")
            .body(bytes)
    }

    @PutMapping("/instances/{id}/icon")
    fun updateIcon(
        @PathVariable id: String,
        @RequestBody request: ServerIconUpdateRequest,
    ): ServerConfigUpdateResponse {
        requireEnabled()
        return manager.updateServerIcon(id, request.pngBase64, request.restart)
    }

    @DeleteMapping("/instances/{id}/icon")
    fun deleteIcon(
        @PathVariable id: String,
        @RequestParam(defaultValue = "false") restart: Boolean,
    ): ServerConfigUpdateResponse {
        requireEnabled()
        return manager.deleteServerIcon(id, restart)
    }

    // ─── Geyser / Floodgate 基岩版互通 ─────────────────

    @GetMapping("/instances/{id}/geyser")
    fun geyserStatus(@PathVariable id: String): GeyserStatusDto {
        requireEnabled()
        return manager.geyserStatus(id)
    }

    @PostMapping("/instances/{id}/geyser/cancel")
    fun cancelGeyser(@PathVariable id: String): GeyserOperationResponse {
        requireEnabled()
        return manager.cancelGeyser(id)
    }

    @PostMapping("/instances/{id}/geyser/install")
    fun installGeyser(
        @PathVariable id: String,
        @RequestBody request: GeyserInstallRequest,
    ): ResponseEntity<GeyserOperationResponse> {
        requireEnabled()
        val result = manager.installGeyser(id, request, wait = false)
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result)
    }

    @DeleteMapping("/instances/{id}/geyser")
    fun uninstallGeyser(
        @PathVariable id: String,
        @RequestParam(defaultValue = "false") removeConfig: Boolean,
    ): GeyserOperationResponse {
        requireEnabled()
        return manager.uninstallGeyser(id, removeConfig)
    }

    // ─── 插件 / 模组管理 ────────────────────────────

    @GetMapping("/instances/{id}/addons")
    fun listAddons(@PathVariable id: String): ServerAddonsResponse =
        if (bedrock.isBedrockInstance(id)) bedrock.listAddons(id) else manager.listAddons(id)

    @PostMapping("/instances/{id}/addons")
    fun uploadAddon(
        @PathVariable id: String,
        @RequestParam filename: String,
        @RequestParam(defaultValue = "false") replace: Boolean,
        @RequestParam(defaultValue = "false") restart: Boolean,
        request: HttpServletRequest,
    ): ServerAddonOperationResponse {
        requireEnabled()
        return request.inputStream.use { input ->
            if (bedrock.isBedrockInstance(id)) bedrock.uploadAddon(id, filename, input, replace, restart)
            else manager.uploadAddon(id, filename, input, replace, restart)
        }
    }

    @PostMapping("/instances/{id}/addons/{fileName}/toggle")
    fun toggleAddon(
        @PathVariable id: String,
        @PathVariable fileName: String,
        @RequestParam(defaultValue = "false") restart: Boolean,
    ): ServerAddonOperationResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.toggleAddon(id, fileName, restart)
        return manager.toggleAddon(id, fileName, restart)
    }

    @DeleteMapping("/instances/{id}/addons/{fileName}")
    fun deleteAddon(
        @PathVariable id: String,
        @PathVariable fileName: String,
        @RequestParam(defaultValue = "false") restart: Boolean,
    ): ServerAddonOperationResponse {
        requireEnabled()
        if (bedrock.isBedrockInstance(id)) return bedrock.deleteAddon(id, fileName, restart)
        return manager.deleteAddon(id, fileName, restart)
    }

    @GetMapping("/instances/{id}/addons/{fileName}/download")
    fun downloadAddon(
        @PathVariable id: String,
        @PathVariable fileName: String,
    ): ResponseEntity<ByteArray> {
        val isBedrock = bedrock.isBedrockInstance(id)
        val path = if (isBedrock) bedrock.addonFile(id, fileName) else manager.addonFile(id, fileName)
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(if (isBedrock) "application/octet-stream" else "application/java-archive"))
            .body(java.nio.file.Files.readAllBytes(path))
    }

    // ─── 托管 Java ────────────────────────────────────

    @GetMapping("/java/runtimes")
    fun javaRuntimes(): ServerJavaRuntimesResponse = ServerJavaRuntimesResponse(
        runtimes = javaRuntimeManager.allRuntimes(),
        managedJavaRoot = AluerPaths.managedJavaRoot().toString(),
    )

    @PostMapping("/java/ensure")
    fun ensureJava(@RequestBody request: ServerJavaEnsureRequest): Map<String, Any?> {
        if (request.majorVersion !in 8..64) {
            throw SetupValidationException("majorVersion 无效: ${request.majorVersion}")
        }
        Thread({
            runCatching { javaRuntimeManager.provision(request.majorVersion) }
        }, "aluer-java-provision-${request.majorVersion}").apply { isDaemon = true }.start()
        return linkedMapOf("status" to "started", "majorVersion" to request.majorVersion)
    }

    @DeleteMapping("/java/runtimes")
    fun deleteJavaRuntime(@RequestParam path: String): Map<String, Any?> {
        val deleted = javaRuntimeManager.deleteManagedRuntime(java.nio.file.Path.of(path))
        return linkedMapOf("status" to "ok", "deleted" to deleted)
    }

    private fun requireEnabled() {
        if (!config.selfhost.isEnabled()) throw SetupDisabledException()
    }

    @ExceptionHandler(SetupDisabledException::class)
    fun handleDisabled(e: SetupDisabledException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "自托管功能未启用")),
        )

    @ExceptionHandler(SetupConflictException::class)
    fun handleConflict(e: SetupConflictException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.CONFLICT).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "当前状态冲突")),
        )

    @ExceptionHandler(SetupValidationException::class)
    fun handleValidation(e: SetupValidationException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "请求参数无效")),
        )

    @ExceptionHandler(SetupException::class)
    fun handleSetup(e: SetupException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(e.httpStatus).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "操作失败")),
        )

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadable(e: HttpMessageNotReadableException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            linkedMapOf("status" to "error", "message" to "请求体 JSON 格式无效"),
        )

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(e: IllegalArgumentException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            linkedMapOf("status" to "error", "message" to (e.message ?: "请求参数无效")),
        )
}
