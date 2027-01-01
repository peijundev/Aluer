package com.aluer.web

import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.protocol.server.ServerJavaRuntimesResponse
import com.aluer.protocol.setup.DownloadRequestDto
import com.aluer.protocol.setup.EulaDto
import com.aluer.protocol.setup.JavaRuntimeDto
import com.aluer.protocol.setup.PaperBuildsResponse
import com.aluer.protocol.setup.PaperVersionsResponse
import com.aluer.protocol.setup.SetupStatusDto
import com.aluer.selfhost.EulaService
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.SetupDisabledException
import com.aluer.selfhost.SetupException
import com.aluer.selfhost.SetupValidationException
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自托管 Paper 服务端安装向导 REST/SSE 控制器。
 *
 * 所有接口位于 /api 路径下，由 ApiTokenFilter 统一鉴权。
 * 当 `serverguard.selfhost.enabled=false` 时，写操作返回 403，GET /api/setup/status 返回 enabled=false。
 */
@RestController
class SetupController(
    private val config: ServerGuardConfig,
    private val setupService: SelfHostedSetupService,
    private val paperApiClient: PaperApiClient,
    private val eulaService: EulaService,
    private val objectMapper: ObjectMapper,
) {
    private val streamExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "aluer-setup-stream").apply { isDaemon = true }
    }

    // ─── 状态与 SSE ─────────────────────────────

    @GetMapping("/api/setup/status")
    fun status(): SetupStatusDto = setupService.status()

    @GetMapping("/api/minecraft/server/status")
    fun serverStatus(): SetupStatusDto = setupService.status()

    @GetMapping("/api/setup/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(): ResponseEntity<SseEmitter> {
        val emitter = SseEmitter(0L)
        val queue = LinkedBlockingQueue<SetupStatusDto>(32)
        val closed = AtomicBoolean(false)
        val subscription = setupService.subscribe { snapshot ->
            if (closed.get()) return@subscribe
            if (!queue.offer(snapshot)) {
                queue.poll()
                queue.offer(snapshot)
            }
        }
        val close = {
            if (closed.compareAndSet(false, true)) {
                subscription.close()
            }
        }
        emitter.onCompletion(close)
        emitter.onTimeout {
            close()
            runCatching { emitter.complete() }
        }
        emitter.onError { close() }

        streamExecutor.execute {
            try {
                sendState(emitter, setupService.status())
                var lastHeartbeat = System.currentTimeMillis()
                while (!closed.get()) {
                    val snapshot = try {
                        queue.poll(250L, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        null
                    }
                    if (snapshot != null) {
                        sendState(emitter, snapshot)
                        lastHeartbeat = System.currentTimeMillis()
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastHeartbeat >= 15_000L) {
                            lastHeartbeat = now
                            emitter.send(SseEmitter.event().comment("heartbeat"))
                        }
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

    private fun sendState(emitter: SseEmitter, status: SetupStatusDto) {
        val json = objectMapper.writeValueAsString(status)
        emitter.send(SseEmitter.event().name("state").data(json))
    }

    // ─── Java 运行时检测 ─────────────────────────────────

    @GetMapping("/api/setup/java/runtimes")
    fun javaRuntimes(
        @RequestParam(defaultValue = "false") refresh: Boolean,
    ): ServerJavaRuntimesResponse = ServerJavaRuntimesResponse(
        runtimes = setupService.detectJavaRuntimes(refresh),
        managedJavaRoot = AluerPaths.managedJavaRoot().toString(),
    )

    // ─── Paper 版本与构建目录 ─────────────────────────────

    @GetMapping("/api/setup/paper/versions")
    fun paperVersions(
        @RequestParam(required = false) javaPath: String?,
        @RequestParam(defaultValue = "false") includePrereleases: Boolean,
    ): PaperVersionsResponse {
        val runtimes = paperApiClient.localJavaRuntimes()
        val catalog = paperApiClient.getCatalog(includePrereleases)
        val selected = selectJava(runtimes, javaPath, catalog)
        val versions = catalog.versions.map { version ->
            val minJava = version.javaMinimum
            val compatibleWithSelected = config.selfhost.isAutoProvisionJava ||
                selected == null ||
                minJava == null ||
                selected.majorVersion >= minJava
            version.copy(compatibleWithSelectedJava = compatibleWithSelected)
        }
        return PaperVersionsResponse(
            versions = versions,
            javaRuntimes = runtimes,
            selectedJava = selected,
            preferredVersion = paperApiClient.preferredVersion(),
            recommendedVersion = catalog.recommendedVersion,
            includePrereleases = includePrereleases,
        )
    }

    @GetMapping("/api/setup/paper/versions/{version}/builds")
    fun paperBuilds(
        @PathVariable version: String,
        @RequestParam(defaultValue = "false") includePrereleases: Boolean,
    ): PaperBuildsResponse {
        val info = paperApiClient.getVersionInfo(version)
        val builds = paperApiClient.listBuilds(version, includePrereleases)
        return PaperBuildsResponse(
            version = version,
            javaMinimum = info.javaMinimum,
            supportStatus = info.supportStatus,
            recommendedBuildId = builds.firstOrNull { !PaperApiClient.isPrereleaseChannel(it.channel) }?.id
                ?: builds.firstOrNull()?.id,
            recommendedJvmFlags = info.recommendedJvmFlags,
            includePrereleases = includePrereleases,
            builds = builds,
        )
    }

    private fun selectJava(
        runtimes: List<JavaRuntimeDto>,
        requestedPath: String?,
        catalog: com.aluer.selfhost.PaperCatalog,
    ): JavaRuntimeDto? {
        if (runtimes.isEmpty()) return null
        val requested = requestedPath?.trim().orEmpty()
        if (requested.isNotEmpty()) {
            val requestedNormalized = runCatching { Path.of(requested).toAbsolutePath().normalize().toString() }.getOrNull()
            runtimes.firstOrNull { runtime ->
                runtime.path == requested ||
                    (requestedNormalized != null &&
                        runCatching { Path.of(runtime.path).toAbsolutePath().normalize().toString() }.getOrNull() == requestedNormalized)
            }?.let { return it }
        }
        val recommendedVersion = catalog.recommendedVersion ?: paperApiClient.preferredVersion()
        val minJava = catalog.versions.firstOrNull { it.version == recommendedVersion }?.javaMinimum
            ?: runCatching { paperApiClient.getVersionInfo(recommendedVersion).javaMinimum }.getOrNull()
        if (minJava != null) {
            val compatible = runtimes
                .filter { it.majorVersion >= minJava }
                .sortedWith(compareBy<JavaRuntimeDto> { it.majorVersion }.thenBy { it.path })
            if (compatible.isNotEmpty()) return compatible.first()
        }
        return runtimes.first()
    }

    // ─── EULA ─────────────────────────────

    @GetMapping("/api/setup/eula")
    fun eula(): EulaDto = eulaService.getEula()

    @PostMapping("/api/setup/eula/agree")
    fun agreeEula(): ResponseEntity<SetupStatusDto> {
        requireEnabled()
        val result = setupService.agreeEula()
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result.status)
    }

    @PostMapping("/api/setup/eula/decline")
    fun declineEula(): ResponseEntity<SetupStatusDto> {
        requireEnabled()
        return ResponseEntity.ok(setupService.declineEula())
    }

    @PostMapping("/api/setup/initialize")
    fun initialize(): ResponseEntity<SetupStatusDto> {
        requireEnabled()
        val result = setupService.initialize()
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result.status)
    }

    // ─── 下载与安装 ─────────────────────────────

    @PostMapping("/api/setup/selfhost/download")
    fun startDownload(@RequestBody body: Map<String, Any?>): ResponseEntity<Map<String, Any?>> {
        requireEnabled()
        val version = (body["version"] ?: body["gameVersion"])?.toString()?.trim().orEmpty()
        val buildId = parseOptionalInt(body["buildId"])
        val platform = body["platform"]?.toString()?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: "PAPER"
        val loaderVersion = body["loaderVersion"]?.toString()?.trim().orEmpty()
        val serverDir = body["serverDir"]?.toString()?.trim().orEmpty()
        val memoryMb = parseOptionalInt(body["memoryMb"])
            ?: config.selfhost.defaultMemoryMb.takeIf { it > 0 }
            ?: 2048
        val serverPort = parseOptionalInt(body["serverPort"]) ?: 25565
        val rconPort = parseOptionalInt(body["rconPort"]) ?: 25575
        val javaPath = body["javaPath"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val installGeyser = parseOptionalBoolean(body["installGeyser"]) ?: false
        val installFloodgate = parseOptionalBoolean(body["installFloodgate"]) ?: false
        val geyserBedrockPort = parseOptionalInt(body["geyserBedrockPort"])
        val result = setupService.startDownload(
            DownloadRequestDto(
                version = version,
                buildId = buildId,
                serverDir = serverDir,
                memoryMb = memoryMb,
                serverPort = serverPort,
                rconPort = rconPort,
                javaPath = javaPath,
                platform = platform,
                loaderVersion = loaderVersion,
                installGeyser = installGeyser,
                installFloodgate = installFloodgate,
                geyserBedrockPort = geyserBedrockPort,
            ),
        )
        val response = linkedMapOf<String, Any?>(
            "jobId" to result.job?.id,
            "state" to result.status,
        )
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response)
    }

    @PostMapping("/api/setup/download/cancel")
    fun cancelDownload(): ResponseEntity<Map<String, Any?>> {
        requireEnabled()
        val cancelled = setupService.cancelActiveTask()
        return ResponseEntity.ok(
            linkedMapOf(
                "status" to "ok",
                "cancelled" to cancelled,
                "state" to setupService.status(),
            ),
        )
    }

    // ─── 服务端启停 ─────────────────────────────

    @PostMapping("/api/minecraft/server/start")
    fun startServer(): ResponseEntity<Map<String, Any?>> {
        requireEnabled()
        val result = setupService.startServer()
        val response = statusAsMap(result.status)
        val job = result.job
        if (job != null) {
            response["jobId"] = job.id
        }
        val httpStatus = if (job != null) HttpStatus.ACCEPTED else HttpStatus.OK
        return ResponseEntity.status(httpStatus).body(response)
    }

    @PostMapping("/api/minecraft/server/stop")
    fun stopServer(): ResponseEntity<Map<String, Any?>> {
        requireEnabled()
        val status = setupService.stopServer()
        return ResponseEntity.ok(statusAsMap(status))
    }

    private fun statusAsMap(status: SetupStatusDto): LinkedHashMap<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        val map = objectMapper.convertValue(status, LinkedHashMap::class.java) as LinkedHashMap<String, Any?>
        map["status"] = "ok"
        return map
    }

    private fun requireEnabled() {
        if (!config.selfhost.isEnabled()) {
            throw SetupDisabledException()
        }
    }

    private fun parseOptionalInt(value: Any?): Int? = when (value) {
        null -> null
        is Number -> value.toInt()
        is String -> value.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        else -> null
    }

    private fun parseOptionalBoolean(value: Any?): Boolean? = when (value) {
        null -> null
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String -> when (value.trim().lowercase()) {
            "true", "1", "yes", "y", "on" -> true
            "false", "0", "no", "n", "off", "" -> false
            else -> null
        }
        else -> null
    }

    @ExceptionHandler(SetupException::class)
    fun handleSetupException(e: SetupException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(e.httpStatus).body(
            linkedMapOf(
                "status" to "error",
                "message" to (e.message ?: "自托管安装失败"),
            ),
        )

    @ExceptionHandler(SetupValidationException::class)
    fun handleValidationException(e: SetupValidationException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(400).body(
            linkedMapOf(
                "status" to "error",
                "message" to (e.message ?: "请求参数无效"),
            ),
        )

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleUnreadableBody(e: HttpMessageNotReadableException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(400).body(
            linkedMapOf(
                "status" to "error",
                "message" to "请求体 JSON 格式无效",
            ),
        )

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(e: IllegalArgumentException): ResponseEntity<Map<String, Any?>> =
        ResponseEntity.status(400).body(
            linkedMapOf(
                "status" to "error",
                "message" to (e.message ?: "请求参数无效"),
            ),
        )
}
