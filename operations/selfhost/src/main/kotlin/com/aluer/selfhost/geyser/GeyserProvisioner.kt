package com.aluer.selfhost.geyser

import com.aluer.protocol.server.GeyserStatusDto
import com.aluer.protocol.server.ServerAddonMetadataDto
import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.AddonMetadataReader
import com.aluer.selfhost.DownloadException
import com.aluer.selfhost.ServerPropertiesStore
import com.aluer.selfhost.SetupException
import com.aluer.selfhost.SetupValidationException
import com.aluer.selfhost.VelocityConfigStore
import com.aluer.selfhost.platform.PlatformArtifactDownloader
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Geyser/Floodgate 安装参数（Bedrock 端口默认 19132）。 */
data class GeyserInstallOptions(
    val floodgate: Boolean = false,
    val bedrockPort: Int = 19132,
)

/** 安装完成报告。 */
data class GeyserInstallReport(
    val geyser: ResolvedGeyserArtifact,
    val floodgate: ResolvedGeyserArtifact? = null,
    val fabricApi: ResolvedGeyserArtifact? = null,
    val geyserTarget: Path,
    val floodgateTarget: Path? = null,
    val configPath: Path,
    val bedrockPort: Int,
    val javaPort: Int? = null,
    val authType: String,
    val warnings: List<String> = emptyList(),
    val floodgateKeyPending: Boolean = false,
)

/**
 * Geyser / Floodgate 安装、自动配置、状态检查与卸载。
 *
 * <p>流程：按平台与游戏版本解析产物 → 下载到缓存并校验 SHA-256/SHA-512 与大小 →
 * 原子复制到 plugins/ 或 mods/ → 清理旧版本同平台 JAR → 合并 Geyser config.yml
 * （compat 旧版 remote 与新版 java 配置段）→ 返回报告。下载全部成功后才写入服务端目录，
 * 任何下载/校验失败都不会留下半安装文件；取消会清理 .part。</p>
 */
open class GeyserProvisioner(
    private val catalog: GeyserCatalogClient = GeyserCatalogClient(),
    private val downloader: PlatformArtifactDownloader = PlatformArtifactDownloader(),
    private val serverPropertiesStore: ServerPropertiesStore = ServerPropertiesStore(),
    private val cacheDirProvider: (Path) -> Path = { serverDir -> serverDir.resolve(".aluer/cache/geyser") },
    private val metadataReader: (Path) -> ServerAddonMetadataDto = { AddonMetadataReader.read(it) },
) {
    fun validateInstallRequest(
        platform: ServerPlatform,
        serverPort: Int,
        rconPort: Int,
        floodgate: Boolean,
        bedrockPort: Int? = null,
    ) {
        GeyserPlatformSupport.require(platform)
        if (floodgate && !GeyserPlatformSupport.supportsFloodgate(platform)) {
            throw SetupValidationException("${platform.displayName} 不支持 Floodgate")
        }
        val port = bedrockPort ?: DEFAULT_BEDROCK_PORT
        if (port !in 1..65535) throw SetupValidationException("Geyser Bedrock 端口必须在 1–65535 之间: $port")
        if (port == serverPort) {
            throw SetupValidationException("Geyser Bedrock 端口不能与服务器端口相同: $port")
        }
        if (platform.supportsRcon && port == rconPort) {
            throw SetupValidationException("Geyser Bedrock 端口不能与 RCON 端口相同: $port")
        }
    }

    open fun status(
        serverDir: Path,
        platform: ServerPlatform,
        gameVersion: String,
        serverPort: Int,
        serverRunning: Boolean = false,
        resolveAvailability: Boolean = true,
    ): GeyserStatusDto {
        val safeDir = runCatching { ServerPropertiesStore.validateServerDirPath(serverDir) }.getOrElse { serverDir.toAbsolutePath().normalize() }
        val spec = GeyserPlatformSupport.forPlatform(platform)
        if (spec == null) {
            return GeyserStatusDto(
                platform = platform.id,
                gameVersion = gameVersion,
                supported = false,
                unsupportedReason = "${platform.displayName} 上游没有 Geyser/Floodgate 产物",
                floodgateSupported = false,
                serverRunning = serverRunning,
                javaPort = if (platform.proxy) 0 else serverPort,
            )
        }
        val addonDir = safeDir.resolve(spec.addonDirectory)
        val geyserJar = findInstalledJar(addonDir, spec.geyserFilePrefix, "Geyser")
        val floodgateJar = findInstalledJar(addonDir, spec.floodgateFilePrefix, "Floodgate")
        val fabricApiInstalled = if (spec.requiresFabricApi) hasFabricApi(addonDir) else false
        val configPath = safeDir.resolve(spec.geyserConfigDir).resolve("config.yml")
        val config = readConfig(configPath)
        val floodgateConfigPath = safeDir.resolve(spec.floodgateConfigDir)
        val keyPending = floodgateJar != null && !Files.isRegularFile(floodgateConfigPath.resolve("key.pem"))

        val warnings = ArrayList<String>()
        if (spec.requiresFabricApi && !fabricApiInstalled && geyserJar != null) {
            warnings.add("缺少 Fabric API，Geyser Fabric 无法正常加载")
        }
        if (keyPending) {
            warnings.add("Floodgate 尚未生成 key.pem，首次启动后若 Geyser 无法连接基岩玩家，请重启服务器一次")
        }
        if (geyserJar == null && floodgateJar != null) {
            warnings.add("已安装 Floodgate 但未检测到 Geyser")
        }

        var geyserAvailable = true
        var geyserReason: String? = null
        var floodgateAvailable = spec.floodgateModrinthLoader != null || spec.floodgateDownloadKey != null
        var floodgateReason: String? = null
        if (resolveAvailability) {
            val resolved = resolveUpstreamAvailability(platform, gameVersion, floodgateAvailable)
            geyserAvailable = resolved.first.isSuccess
            geyserReason = resolved.first.exceptionOrNull()?.message ?: geyserReason
            if (floodgateAvailable) {
                floodgateAvailable = resolved.second.isSuccess
                floodgateReason = resolved.second.exceptionOrNull()?.message ?: floodgateReason
            }
        }

        return GeyserStatusDto(
            platform = platform.id,
            gameVersion = gameVersion,
            supported = true,
            geyserAvailable = geyserAvailable,
            geyserUnavailableReason = geyserReason,
            geyserInstalled = geyserJar != null,
            geyserVersion = geyserJar?.second?.version.orEmpty(),
            geyserFile = geyserJar?.first?.fileName?.toString().orEmpty(),
            floodgateSupported = GeyserPlatformSupport.supportsFloodgate(platform),
            floodgateAvailable = floodgateAvailable,
            floodgateUnavailableReason = floodgateReason,
            floodgateInstalled = floodgateJar != null,
            floodgateVersion = floodgateJar?.second?.version.orEmpty(),
            floodgateFile = floodgateJar?.first?.fileName?.toString().orEmpty(),
            fabricApiRequired = spec.requiresFabricApi,
            fabricApiInstalled = fabricApiInstalled,
            bedrockPort = config.bedrockPort ?: DEFAULT_BEDROCK_PORT,
            javaPort = config.javaPort ?: if (platform.proxy) 0 else serverPort,
            authType = config.authType,
            configPath = configPath.toString(),
            floodgateConfigPath = floodgateConfigPath.toString(),
            serverRunning = serverRunning,
            warnings = warnings,
        )
    }

    /** 仅解析上游可用性（部署向导在选择版本后调用，不读写服务端目录）。 */
    open fun availability(platform: ServerPlatform, gameVersion: String): GeyserStatusDto {
        if (GeyserPlatformSupport.forPlatform(platform) == null) {
            return GeyserStatusDto(
                platform = platform.id,
                gameVersion = gameVersion,
                supported = false,
                unsupportedReason = "${platform.displayName} 上游没有 Geyser/Floodgate 产物",
                floodgateSupported = false,
            )
        }
        if (gameVersion.isBlank()) {
            return GeyserStatusDto(
                platform = platform.id,
                gameVersion = gameVersion,
                supported = true,
                geyserAvailable = false,
                geyserUnavailableReason = "尚未选择游戏版本",
                floodgateSupported = GeyserPlatformSupport.supportsFloodgate(platform),
                floodgateAvailable = false,
                floodgateUnavailableReason = "尚未选择游戏版本",
            )
        }
        val (geyserResult, floodgateResult) = resolveUpstreamAvailability(platform, gameVersion, includeFloodgate = true)
        return GeyserStatusDto(
            platform = platform.id,
            gameVersion = gameVersion,
            supported = true,
            geyserAvailable = geyserResult.isSuccess,
            geyserUnavailableReason = geyserResult.exceptionOrNull()?.message,
            floodgateSupported = GeyserPlatformSupport.supportsFloodgate(platform),
            floodgateAvailable = floodgateResult.isSuccess,
            floodgateUnavailableReason = floodgateResult.exceptionOrNull()?.message,
        )
    }

    private fun resolveUpstreamAvailability(
        platform: ServerPlatform,
        gameVersion: String,
        includeFloodgate: Boolean,
    ): Pair<Result<ResolvedGeyserArtifact>, Result<ResolvedGeyserArtifact>> {
        val geyserFuture = CompletableFuture.supplyAsync { runCatching { catalog.resolveGeyser(platform, gameVersion) } }
        val floodgateFuture = if (includeFloodgate) {
            CompletableFuture.supplyAsync { runCatching { catalog.resolveFloodgate(platform, gameVersion) } }
        } else {
            null
        }
        val geyser = awaitUpstream(geyserFuture, "Geyser")
        val floodgate = floodgateFuture?.let { awaitUpstream(it, "Floodgate") }
            ?: Result.failure(SetupException("当前平台不支持 Floodgate", 400))
        return geyser to floodgate
    }

    private fun awaitUpstream(
        future: CompletableFuture<Result<ResolvedGeyserArtifact>>,
        label: String,
    ): Result<ResolvedGeyserArtifact> = try {
        future.get(AVAILABILITY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    } catch (e: Exception) {
        future.cancel(true)
        if (e is InterruptedException) Thread.currentThread().interrupt()
        Result.failure(SetupException("$label 上游解析超时或中断", 504, e))
    }

    open fun install(
        serverDir: Path,
        platform: ServerPlatform,
        gameVersion: String,
        serverPort: Int,
        options: GeyserInstallOptions = GeyserInstallOptions(),
        rconPort: Int = 25575,
        cancel: AtomicBoolean = AtomicBoolean(false),
        log: (String, String) -> Unit = { _, _ -> },
        progress: (Int, String) -> Unit = { _, _ -> },
    ): GeyserInstallReport {
        validateInstallRequest(platform, serverPort, rconPort, options.floodgate, options.bedrockPort)
        val spec = GeyserPlatformSupport.require(platform)
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        val bedrockPort = options.bedrockPort
        checkCancelled(cancel)

        progress(5, "解析 Geyser 构建")
        log("INFO", "正在解析 ${platform.displayName} Minecraft ${gameVersion.trim()} 的 Geyser 构建")
        val geyser = catalog.resolveGeyser(platform, gameVersion)
        log("INFO", "Geyser ${geyser.versionLabel}（来源 ${geyser.source}）")
        geyser.warning?.takeIf { it.isNotBlank() }?.let { log("WARN", it) }
        checkCancelled(cancel)

        val floodgate = if (options.floodgate) {
            progress(12, "解析 Floodgate 构建")
            val resolved = catalog.resolveFloodgate(platform, gameVersion)
            log("INFO", "Floodgate ${resolved.versionLabel}（来源 ${resolved.source}）")
            resolved.warning?.takeIf { it.isNotBlank() }?.let { log("WARN", it) }
            resolved
        } else {
            null
        }
        checkCancelled(cancel)

        val addonDir = safeDir.resolve(spec.addonDirectory)
        Files.createDirectories(addonDir)
        val fabricApi = if (spec.requiresFabricApi && !hasFabricApi(addonDir)) {
            progress(18, "解析 Fabric API")
            catalog.resolveFabricApi(gameVersion).also {
                log("INFO", "检测到缺少 Fabric API，将自动安装 ${it.version}（${it.source}）")
            }
        } else {
            null
        }
        checkCancelled(cancel)

        val cacheDir = cacheDirProvider(safeDir).toAbsolutePath().normalize()
        Files.createDirectories(cacheDir)
        var downloadedCount = 0
        val totalDownloads = 1 + (if (floodgate != null) 1 else 0) + (if (fabricApi != null) 1 else 0)
        val downloaded = LinkedHashMap<String, Path>()
        fun downloadWithProgress(stage: String, artifact: ResolvedGeyserArtifact) {
            val basePercent = 20 + (downloadedCount * 60 / totalDownloads)
            progress(basePercent, "下载 $stage ${artifact.versionLabel}")
            log("INFO", "开始下载 $stage ${artifact.versionLabel}（${artifact.fileName}）")
            val path = downloadArtifact(artifact, cacheDir, cancel) { downloadedBytes, total ->
                if (total > 0) {
                    val fileFraction = (downloadedBytes.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
                    val percent = (basePercent + (fileFraction * 60.0 / totalDownloads)).toInt().coerceIn(0, 95)
                    progress(percent, "下载 $stage ${artifact.versionLabel}（${(fileFraction * 100).toInt()}%）")
                }
            }
            log("INFO", "已完成 $stage 下载与校验: ${artifact.fileName}")
            downloaded[stage] = path
            downloadedCount += 1
            checkCancelled(cancel)
        }
        fabricApi?.let { downloadWithProgress("Fabric API", it) }
        downloadWithProgress("Geyser", geyser)
        floodgate?.let { downloadWithProgress("Floodgate", it) }

        progress(86, "安装文件到 ${spec.addonDirectory}/")
        fabricApi?.let { artifact ->
            val target = addonDir.resolve(artifact.fileName)
            copyAtomic(downloaded["Fabric API"] ?: cacheDir.resolve(artifact.fileName), target)
            log("INFO", "已安装 Fabric API: ${target.fileName}")
        }
        val geyserTarget = addonDir.resolve(spec.geyserFileName)
        copyAtomic(downloaded["Geyser"] ?: cacheDir.resolve(geyser.fileName), geyserTarget)
        log("INFO", "已安装 Geyser -> ${spec.addonDirectory}/${geyserTarget.fileName}")
        cleanOldJars(addonDir, spec.geyserFilePrefix, "Geyser", geyserTarget, log)

        var floodgateTarget: Path? = null
        if (floodgate != null) {
            val target = addonDir.resolve(spec.floodgateFileName)
            copyAtomic(downloaded["Floodgate"] ?: cacheDir.resolve(floodgate.fileName), target)
            floodgateTarget = target
            log("INFO", "已安装 Floodgate -> ${spec.addonDirectory}/${target.fileName}")
            cleanOldJars(addonDir, spec.floodgateFilePrefix, "Floodgate", target, log)
        } else {
            cleanOldJars(addonDir, spec.floodgateFilePrefix, "Floodgate", null, log)
        }
        checkCancelled(cancel)

        progress(94, "写入 Geyser 自动配置")
        val authType = if (floodgate != null) "floodgate" else onlineAuthType(safeDir, platform)
        val configPath = safeDir.resolve(spec.geyserConfigDir).resolve("config.yml")
        writeConfig(
            configPath = configPath,
            spec = spec,
            bedrockPort = bedrockPort,
            javaPort = if (platform.proxy) null else serverPort,
            authType = authType,
        )
        log(
            "INFO",
            "已写入 Geyser 配置: ${configPath}（bedrock.port=$bedrockPort, auth-type=$authType" +
                (if (!platform.proxy) ", java=127.0.0.1:$serverPort" else "") + "）",
        )

        val warnings = ArrayList<String>()
        geyser.warning?.takeIf { it.isNotBlank() }?.let(warnings::add)
        floodgate?.warning?.takeIf { it.isNotBlank() }?.let(warnings::add)
        val floodgateConfigDir = safeDir.resolve(spec.floodgateConfigDir)
        val keyPending = floodgateTarget != null && !Files.isRegularFile(floodgateConfigDir.resolve("key.pem"))
        if (floodgateTarget != null) {
            if (keyPending) {
                val hint = "Floodgate 首次启动时会生成 key.pem；若 Geyser 未连接基岩玩家，请重启服务端一次"
                warnings.add(hint)
                log("WARN", hint)
            } else {
                log("INFO", "已检测到 Floodgate 密钥: ${floodgateConfigDir.resolve("key.pem")}")
            }
        }
        log("INFO", "Geyser 安装与自动配置完成${if (floodgateTarget != null) "（已启用 Floodgate）" else ""}")
        progress(100, "Geyser 安装完成")
        return GeyserInstallReport(
            geyser = geyser,
            floodgate = floodgate,
            fabricApi = fabricApi,
            geyserTarget = geyserTarget,
            floodgateTarget = floodgateTarget,
            configPath = configPath,
            bedrockPort = bedrockPort,
            javaPort = if (platform.proxy) null else serverPort,
            authType = authType,
            warnings = warnings,
            floodgateKeyPending = keyPending,
        )
    }

    /** 卸载 Geyser/Floodgate JAR；`removeConfig=true` 时同时删除各自配置目录。返回删除的文件数。 */
    open fun uninstall(serverDir: Path, platform: ServerPlatform, removeConfig: Boolean = false): Int {
        val spec = GeyserPlatformSupport.require(platform)
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        val addonDir = safeDir.resolve(spec.addonDirectory)
        val disabledDir = safeDir.resolve("${spec.addonDirectory}-disabled")
        var removed = 0
        for (dir in listOf(addonDir, disabledDir)) {
            removed += deleteMatching(dir, spec.geyserFilePrefix, "Geyser")
            removed += deleteMatching(dir, spec.floodgateFilePrefix, "Floodgate")
        }
        if (removeConfig) {
            for (relative in listOf(spec.geyserConfigDir, spec.floodgateConfigDir)) {
                val target = safeDir.resolve(relative).toAbsolutePath().normalize()
                if (target.startsWith(safeDir) && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    deleteRecursively(target)
                }
            }
        }
        return removed
    }

    private fun downloadArtifact(
        artifact: ResolvedGeyserArtifact,
        cacheDir: Path,
        cancel: AtomicBoolean,
        onProgress: (Long, Long) -> Unit,
    ): Path {
        if (artifact.sha256.isBlank() && artifact.sha512.isBlank()) {
            throw DownloadException("上游未提供 ${artifact.fileName} 的校验值，已拒绝下载")
        }
        val result = downloader.download(
            url = artifact.url,
            fileName = artifact.fileName,
            serverDir = cacheDir,
            expectedSha256 = artifact.sha256,
            expectedSize = artifact.sizeBytes,
            cancel = cancel,
            onProgress = onProgress,
            expectedSha512 = artifact.sha512,
        )
        if (result.cancelled || cancel.get()) throw SetupException("Geyser 安装已取消", 499)
        val target = result.target ?: throw DownloadException("未生成 ${artifact.fileName}")
        if (!Files.isRegularFile(target)) throw DownloadException("下载文件不存在: ${artifact.fileName}")
        return target
    }

    private fun writeConfig(
        configPath: Path,
        spec: GeyserPlatformSpec,
        bedrockPort: Int,
        javaPort: Int?,
        authType: String,
    ) {
        Files.createDirectories(configPath.parent)
        val root: MutableMap<String, Any?> = if (Files.isRegularFile(configPath)) {
            val content = Files.readString(configPath)
            val loaded = runCatching { loadYaml(content) }.getOrElse { error ->
                throw SetupException("现有 Geyser 配置无法解析（${configPath}）: ${error.message ?: error.javaClass.simpleName}", 400, error)
            }
            when (loaded) {
                null -> LinkedHashMap()
                is Map<*, *> -> toMutableStringMap(loaded, "config.yml")
                else -> throw SetupException("现有 Geyser 配置根节点不是 YAML 映射: $configPath", 400)
            }
        } else {
            LinkedHashMap()
        }
        val bedrock = section(root, "bedrock")
        bedrock["port"] = bedrockPort

        val sectionName = when {
            root["java"] is Map<*, *> -> "java"
            root["remote"] is Map<*, *> -> "remote"
            else -> "java"
        }
        val javaSection = section(root, sectionName)
        javaSection["auth-type"] = authType
        if (javaPort != null) {
            javaSection["address"] = "127.0.0.1"
            javaSection["port"] = javaPort
        }

        val dumperOptions = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
            indent = 2
            width = 120
        }
        val yaml = Yaml(dumperOptions)
        val output = buildString {
            appendLine("# Geyser 配置（Aluer 自动配置 bedrock/java 核心项并保留其他自定义项）")
            append(yaml.dump(root))
        }
        atomicWrite(configPath, output)
    }

    private fun section(root: MutableMap<String, Any?>, name: String): MutableMap<String, Any?> {
        val existing = root[name]
        return when (existing) {
            null -> LinkedHashMap<String, Any?>().also { root[name] = it }
            is Map<*, *> -> toMutableStringMap(existing, name).also { root[name] = it }
            else -> throw SetupException("Geyser 配置段 $name 格式异常（应为映射）", 400)
        }
    }

    private fun toMutableStringMap(map: Map<*, *>, name: String): MutableMap<String, Any?> {
        val result = LinkedHashMap<String, Any?>()
        for ((key, value) in map) {
            val textKey = key?.toString() ?: throw SetupException("Geyser 配置 $name 段包含空键", 400)
            result[textKey] = when (value) {
                is Map<*, *> -> toMutableStringMap(value, "$name.$textKey")
                else -> value
            }
        }
        return result
    }

    private fun loadYaml(content: String): Any? {
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = true
            maxAliasesForCollections = 50
        }
        return Yaml(SafeConstructor(options)).load<Any?>(content)
    }

    private fun readConfig(configPath: Path): ConfigSnapshot {
        if (!Files.isRegularFile(configPath)) return ConfigSnapshot()
        return runCatching {
            val root = loadYaml(Files.readString(configPath)) as? Map<*, *> ?: return@runCatching ConfigSnapshot()
            val bedrock = root["bedrock"] as? Map<*, *>
            val java = (root["java"] as? Map<*, *>) ?: (root["remote"] as? Map<*, *>)
            ConfigSnapshot(
                bedrockPort = (bedrock?.get("port") as? Number)?.toInt(),
                javaPort = (java?.get("port") as? Number)?.toInt(),
                authType = java?.get("auth-type")?.toString()?.trim().orEmpty(),
            )
        }.getOrDefault(ConfigSnapshot())
    }

    private fun onlineAuthType(serverDir: Path, platform: ServerPlatform): String {
        if (platform.proxy) {
            val online = VelocityConfigStore.read(serverDir)["online-mode"]?.trim()?.lowercase()
            return if (online == "false") "offline" else "online"
        }
        val online = runCatching { serverPropertiesStore.read(serverDir)["online-mode"]?.trim()?.lowercase() }.getOrNull()
        return if (online == "false") "offline" else "online"
    }

    private fun hasFabricApi(addonDir: Path): Boolean {
        if (!Files.isDirectory(addonDir)) return false
        return listJars(addonDir).any { jar ->
            val name = jar.fileName.toString().lowercase()
            if (name.startsWith("fabric-api") || name.startsWith("fabric_api")) return@any true
            val meta = runCatching { metadataReader(jar) }.getOrNull()
            val metaName = meta?.name.orEmpty().lowercase()
            metaName == "fabric api" || metaName == "fabric-api"
        }
    }

    private fun findInstalledJar(dir: Path, prefix: String, projectName: String): Pair<Path, ServerAddonMetadataDto>? {
        if (!Files.isDirectory(dir)) return null
        val jars = listJars(dir)
        val byName = jars.firstOrNull { it.fileName.toString().lowercase().startsWith(prefix) }
        val candidates = ArrayList<Path>()
        if (byName != null) candidates.add(byName)
        candidates.addAll(jars.filter { it != byName })
        for (jar in candidates) {
            val meta = runCatching { metadataReader(jar) }.getOrNull() ?: ServerAddonMetadataDto()
            val matchesName = meta.name.equals(projectName, ignoreCase = true)
            if (jar.fileName.toString().lowercase().startsWith(prefix) || matchesName) {
                return jar to meta
            }
        }
        return null
    }

    private fun cleanOldJars(
        addonDir: Path,
        prefix: String,
        projectName: String,
        keep: Path?,
        log: (String, String) -> Unit,
    ) {
        val dirs = listOf(addonDir, addonDir.resolveSibling("${addonDir.fileName}-disabled"))
        for (dir in dirs) {
            if (!Files.isDirectory(dir)) continue
            for (jar in listJars(dir)) {
                if (keep != null && jar.toAbsolutePath().normalize() == keep.toAbsolutePath().normalize()) continue
                val fileName = jar.fileName.toString().lowercase()
                val meta = runCatching { metadataReader(jar) }.getOrNull()
                val matches = fileName.startsWith(prefix) || meta?.name.equals(projectName, ignoreCase = true)
                if (matches) {
                    runCatching {
                        Files.deleteIfExists(jar)
                        log("INFO", "已清理旧版 $projectName 文件: ${dir.fileName}/${jar.fileName}")
                    }.onFailure {
                        log("WARN", "清理旧版 $projectName 文件失败（${jar.fileName}）: ${it.message ?: it.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private fun deleteMatching(dir: Path, prefix: String, projectName: String): Int {
        if (!Files.isDirectory(dir)) return 0
        var removed = 0
        for (jar in listJars(dir)) {
            val fileName = jar.fileName.toString().lowercase()
            val meta = runCatching { metadataReader(jar) }.getOrNull()
            if (fileName.startsWith(prefix) || meta?.name.equals(projectName, ignoreCase = true)) {
                if (runCatching { Files.deleteIfExists(jar) }.getOrDefault(false)) removed += 1
            }
        }
        return removed
    }

    private fun listJars(dir: Path): List<Path> {
        if (!Files.isDirectory(dir)) return emptyList()
        return runCatching {
            val jars = Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(it) }
                    .filter { it.fileName.toString().endsWith(".jar", ignoreCase = true) }
                    .toList()
            }
            jars.sortedWith(compareBy { it.fileName.toString().lowercase() })
        }.getOrDefault(emptyList())
    }

    private fun copyAtomic(source: Path, target: Path) {
        Files.createDirectories(target.parent)
        val tmp = target.resolveSibling("${target.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun atomicWrite(target: Path, content: String) {
        val tmp = target.resolveSibling("${target.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, content)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun deleteRecursively(target: Path) {
        Files.walk(target).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { path -> runCatching { Files.deleteIfExists(path) } }
        }
    }

    private fun checkCancelled(cancel: AtomicBoolean) {
        if (cancel.get()) throw SetupException("Geyser 安装已取消", 499)
    }

    private data class ConfigSnapshot(
        val bedrockPort: Int? = null,
        val javaPort: Int? = null,
        val authType: String = "",
    )

    companion object {
        const val DEFAULT_BEDROCK_PORT = 19132
        private const val AVAILABILITY_TIMEOUT_SECONDS = 8L
    }
}
