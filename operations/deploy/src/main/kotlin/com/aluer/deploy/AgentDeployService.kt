package com.aluer.deploy

import com.aluer.config.ServerGuardConfig
import com.aluer.monitor.ServerDirectoryResolver
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.yaml.snakeyaml.Yaml
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

/**
 * Agent 插件自动注入服务（协议 v2 架构）。
 *
 * <p>WHY：M2 阶段 Agent 已是独立 Gradle 模块 `agent-plugin` 产出的标准 Bukkit 插件 JAR
 * （`serverguard-agent.jar`），不再需要在运行时从引擎 fat jar 反射抽取类重新打包。
 * 本服务改为直接定位并复制该独立 JAR 到 Minecraft 服务端 `plugins/` 目录，同时校验
 * SHA-256、提取 plugin.yml 版本信息并写入校验边车文件，便于运维确认部署版本。</p>
 *
 * <p>自动更新策略：目标文件不存在或内容哈希与源 JAR 不一致时覆盖部署；已一致时跳过复制，
 * 避免每次启动无意义改写文件（服务端热加载场景下可减少不必要触发）。</p>
 */
@Component
class AgentDeployService(
    private val config: ServerGuardConfig,
    private val directoryResolver: ServerDirectoryResolver
) {

    private val logger = LoggerFactory.getLogger(AgentDeployService::class.java)

    /** 周期补注入执行器（守护线程，避免阻塞引擎正常关闭）。 */
    private val retryScheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "agent-deploy-retry").apply { isDaemon = true }
        }

    /** 测试与默认构造兼容：使用独立目录解析器。 */
    constructor() : this(ServerGuardConfig())

    /** 仅配置构造函数（测试兼容）。 */
    constructor(config: ServerGuardConfig) : this(config, ServerDirectoryResolver(config))

    /**
     * 引擎启动时自动注入（若配置启用）。
     *
     * <p>仅执行「复制插件 JAR 到 plugins 目录」这一无损动作，不主动重启服务器；
     * 工作目录不存在时记录日志，不影响引擎正常启动。</p>
     */
    @PostConstruct
    fun autoDeploy() {
        if (!config.minecraft.isAutoInject) {
            logger.info("Agent 自动注入已禁用（serverguard.minecraft.auto-inject=false）")
            return
        }
        val result = deploy()
        if (result.isSuccess) {
            logger.info("Agent 插件已自动注入到服务端: {}（version={}, sha256={}）", result.targetPath, result.version ?: "unknown", result.sha256?.take(12))
        } else {
            logger.info("Agent 自动注入未执行: {}", result.message)
        }

        // 启动周期补注入：解决「引擎先于服务端启动」时首轮无法定位工作目录的时序错位
        val interval = maxOf(1, config.minecraft.checkIntervalSeconds).toLong()
        retryScheduler.scheduleWithFixedDelay(this::retryDeploy, interval, interval, TimeUnit.SECONDS)
    }

    /**
     * 周期补注入：当服务端已运行且 plugins/ 下尚无 Agent JAR 时补注入一次。
     */
    private fun retryDeploy() {
        try {
            val workingDir = directoryResolver.resolveWorkingDir()
            if (!needsDeploy(workingDir, config.minecraft.agentJarName)) {
                return
            }
            val result = deployTo(workingDir!!, config.minecraft.agentJarName)
            if (result.isSuccess) {
                logger.info("Agent 插件已补注入到服务端: {}（重启服务端后生效）", result.targetPath)
            } else {
                // 启动阶段 autoDeploy 已提示；周期重试失败降为 DEBUG，避免服务端未就绪时刷屏
                logger.debug("Agent 插件补注入未执行: {}", result.message)
            }
        } catch (e: Exception) {
            // 周期任务不能因单次异常而终止整个调度
            logger.warn("Agent 周期补注入检查异常: {}", e.message)
        }
    }

    /**
     * 按当前配置注入 Agent 插件到 Minecraft 服务端 plugins 目录。
     */
    fun deploy(): DeployResult {
        val workingDir = directoryResolver.resolveWorkingDir()
            ?: return DeployResult.failure("无法定位服务端工作目录（进程未运行且未配置 working-dir）")
        return deployTo(workingDir, config.minecraft.agentJarName)
    }

    /**
     * 将指定 Agent 插件 JAR 部署到工作目录的 plugins/ 子目录。
     *
     * @param workingDir Minecraft 服务端工作目录（含 plugins/ 子目录）
     * @param agentJarName 目标插件 JAR 文件名
     */
    fun deployTo(workingDir: Path?, agentJarName: String?): DeployResult {
        if (workingDir == null || !Files.isDirectory(workingDir)) {
            return DeployResult.failure("Minecraft 工作目录不存在: $workingDir")
        }
        if (agentJarName.isNullOrBlank()) {
            return DeployResult.failure("Agent JAR 文件名为空")
        }
        val sourceJar = resolveAgentJar()
            ?: return DeployResult.failure(
                "未找到 Agent 插件 JAR：请先执行 ./gradlew :agent-plugin:jar，或配置 serverguard.minecraft.agent-jar-path / 环境变量 SERVERGUARD_AGENT_JAR_PATH"
            )
        return try {
            val sourceHash = sha256(sourceJar)
            val pluginsDir = workingDir.resolve("plugins")
            Files.createDirectories(pluginsDir)
            val target = pluginsDir.resolve(agentJarName)
            val info = readPluginInfo(sourceJar)

            if (Files.isRegularFile(target) && sha256(target) == sourceHash) {
                writeChecksumSidecar(target, sourceHash)
                return DeployResult.success(
                    target,
                    sha256 = sourceHash,
                    version = info.version,
                    mainClass = info.mainClass,
                    message = "Agent 插件已是最新: $target"
                )
            }

            // 先写临时文件再原子替换，避免服务端读取到半截 JAR
            val tmp = target.resolveSibling("${target.fileName}.tmp")
            Files.copy(sourceJar, tmp, StandardCopyOption.REPLACE_EXISTING)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Exception) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            writeChecksumSidecar(target, sourceHash)
            logger.info("Agent JAR 已部署: {} (version={}, main={}, sha256={})", target, info.version, info.mainClass, sourceHash)
            DeployResult.success(
                target,
                sha256 = sourceHash,
                version = info.version,
                mainClass = info.mainClass,
                message = "已部署到 $target"
            )
        } catch (e: Exception) {
            logger.error("Agent 插件注入失败", e)
            DeployResult.failure("注入失败: ${e.message}")
        }
    }

    /**
     * 查找待部署的 Agent 插件 JAR。
     *
     * <p>查找顺序：配置路径 → 系统属性 serverguard.agent.jar → 环境变量 SERVERGUARD_AGENT_JAR_PATH
     * → 引擎 JAR 同级目录 serverguard-agent.jar → 当前工作目录 serverguard-agent.jar。
     * 返回第一个存在的普通文件；全部不存在返回 null。</p>
     */
    fun resolveAgentJar(): Path? {
        val toolsDir = EmbeddedAgentExtractor.ensureExtracted().toolsDir
        val configured = config.minecraft.agentJarPath.trim()
        val candidates = mutableListOf<Path>()
        if (configured.isNotEmpty()) {
            // 显式配置的路径具有最高权威性：配置了但文件不存在时直接返回 null，
            // 避免静默回退到其他同名 JAR 导致部署版本与预期不一致
            val configuredPath = Path.of(configured)
            return if (Files.isRegularFile(configuredPath)) configuredPath else null
        }
        val property = System.getProperty("serverguard.agent.jar")?.trim().orEmpty()
        if (property.isNotEmpty()) {
            candidates.add(Path.of(property))
        }
        val envPath = System.getenv("SERVERGUARD_AGENT_JAR_PATH")?.trim().orEmpty()
        if (envPath.isNotEmpty()) {
            candidates.add(Path.of(envPath))
        }
        candidates.add(toolsDir.resolve(DEFAULT_AGENT_JAR_NAME))
        engineJarDirectory()?.let { dir ->
            candidates.add(dir.resolve(DEFAULT_AGENT_JAR_NAME))
            candidates.add(dir.resolve("tools").resolve(DEFAULT_AGENT_JAR_NAME))
            candidates.add(dir.resolve("agents").resolve("bukkit").resolve(DEFAULT_AGENT_JAR_NAME))
            // 旧产物名兼容（deprecated）
            candidates.add(dir.resolve(LEGACY_AGENT_JAR_NAME))
        }
        candidates.add(Path.of(DEFAULT_AGENT_JAR_NAME))
        candidates.add(Path.of("agent-plugin", "build", "libs", DEFAULT_AGENT_JAR_NAME))
        candidates.add(Path.of("dist", "agents", "bukkit", DEFAULT_AGENT_JAR_NAME))
        candidates.add(Path.of("dist", LEGACY_AGENT_JAR_NAME))
        candidates.add(Path.of("agent-plugin", "build", "libs", LEGACY_AGENT_JAR_NAME))

        return candidates.firstOrNull { Files.isRegularFile(it) }
    }

    /**
     * 查找指定平台与 Minecraft 版本的本地原生 Agent 产物（Fabric/Forge/NeoForge）。
     *
     * 查找顺序：环境变量 `ALUER_AGENT_DIR` / 系统属性 `aluer.agent.dir` →
     * 引擎 JAR 同级 `agents/<platform>/<mc>/ 下 JAR`、`agents/<platform>/` 目录 JAR →
     * 当前工作目录 `dist/agents/...`、`agents/...` 与各模组模块 build/libs。
     * 文件名或所在目录必须包含匹配的 Minecraft 版本，避免注入不兼容加载器的构建。
     */
    fun resolvePlatformAgentJar(platformId: String, gameVersion: String): Path? {
        val platform = platformId.trim().lowercase()
        val version = gameVersion.trim()
        if (platform.isEmpty() || version.isEmpty()) return null
        val roots = mutableListOf<Path>()
        val customDir = System.getenv("ALUER_AGENT_DIR")?.trim().orEmpty()
            .ifEmpty { System.getProperty("aluer.agent.dir")?.trim().orEmpty() }
        if (customDir.isNotEmpty()) roots.add(Path.of(customDir))
        val toolsDir = EmbeddedAgentExtractor.ensureExtracted().toolsDir
        roots.add(toolsDir)
        engineJarDirectory()?.let { dir ->
            roots.add(dir.resolve("tools"))
            roots.add(dir.resolve("agents"))
        }
        roots.add(Path.of("tools"))
        roots.add(Path.of("dist", "agents"))
        roots.add(Path.of("agents"))
        roots.add(Path.of("dist"))
        val module = when (platform) {
            "fabric" -> "agent-fabric"
            "forge" -> "agent-forge"
            "neoforge" -> "agent-neoforge"
            else -> null
        }
        if (module != null) {
            roots.add(Path.of(module, "build", "libs"))
            roots.add(Path.of(module, "build", "dist", "agents"))
        }
        val candidates = ArrayList<Path>()
        for (root in roots) {
            if (!Files.isDirectory(root)) continue
            val platformDir = root.resolve(platform)
            if (Files.isDirectory(platformDir)) {
                val versionDir = platformDir.resolve(version)
                if (Files.isDirectory(versionDir)) {
                    candidates.addAll(listJars(versionDir))
                }
                candidates.addAll(
                    listJars(platformDir).filter { path ->
                        val name = path.fileName.toString()
                        name.contains("-$version") || name.contains("_$version") || name.contains(version)
                    },
                )
            }
            // 兼容直接位于 tools/ 或 agent 模块 build/libs 下的平铺产物
            candidates.addAll(
                listJars(root).filter { path ->
                    val name = path.fileName.toString().lowercase()
                    val platformMatches = if (platform == "forge") {
                        name.contains("agent-forge-") || (name.contains("-forge-") && !name.contains("neoforge"))
                    } else {
                        name.contains("agent-$platform-") || name.contains("-$platform-")
                    }
                    platformMatches && name.contains(version) && !name.endsWith("-sources.jar")
                },
            )
            // 兼容 agents/<platform>/<mc>/ 之外的一层嵌套目录
            runCatching {
                Files.list(root).use { stream ->
                    stream.filter { Files.isDirectory(it) }.forEach { sub ->
                        val subPlatform = sub.resolve(platform)
                        if (Files.isDirectory(subPlatform)) {
                            val versionDir = subPlatform.resolve(version)
                            if (Files.isDirectory(versionDir)) candidates.addAll(listJars(versionDir))
                        }
                    }
                }
            }
        }
        return candidates.distinct().firstOrNull { Files.isRegularFile(it) }
    }

    private fun listJars(dir: Path): List<Path> = runCatching {
        Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar", ignoreCase = true) }
                .filter { !it.fileName.toString().endsWith("-sources.jar", ignoreCase = true) }
                .filter { !it.fileName.toString().endsWith("-javadoc.jar", ignoreCase = true) }
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    /**
     * 将平台原生 Agent 产物原子部署到 `mods/`（Fabric/Forge/NeoForge 通用）。
     */
    fun deployPlatformTo(workingDir: Path?, platformId: String, gameVersion: String, sourceJar: Path): DeployResult {
        if (workingDir == null || !Files.isDirectory(workingDir)) {
            return DeployResult.failure("Minecraft 工作目录不存在: $workingDir")
        }
        if (!Files.isRegularFile(sourceJar)) {
            return DeployResult.failure("平台 Agent 产物不存在: $sourceJar")
        }
        val platform = platformId.trim().lowercase()
        val version = gameVersion.trim()
        val sourceName = sourceJar.fileName.toString()
        val targetName = if (sourceName.startsWith("aluer-serverutility-agent-") || sourceName.startsWith("serverguard-agent-")) {
            sourceName
        } else {
            "aluer-serverutility-agent-$platform-$version.jar"
        }
        return try {
            val sourceHash = sha256(sourceJar)
            val modsDir = workingDir.resolve("mods")
            Files.createDirectories(modsDir)
            val target = modsDir.resolve(targetName)
            if (Files.isRegularFile(target) && sha256(target) == sourceHash) {
                writeChecksumSidecar(target, sourceHash)
                return DeployResult.success(
                    target,
                    sha256 = sourceHash,
                    message = "平台 Agent Mod 已是最新: $target",
                )
            }
            val tmp = target.resolveSibling("${target.fileName}.tmp")
            Files.copy(sourceJar, tmp, StandardCopyOption.REPLACE_EXISTING)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Exception) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            writeChecksumSidecar(target, sourceHash)
            logger.info("平台 Agent Mod 已部署: {} (sha256={})", target, sourceHash)
            DeployResult.success(
                target,
                sha256 = sourceHash,
                message = "已部署平台 Agent Mod 到 $target",
            )
        } catch (e: Exception) {
            logger.error("平台 Agent Mod 注入失败", e)
            DeployResult.failure("注入平台 Agent Mod 失败: ${e.message}")
        }
    }

    /**
     * 判断是否需要（补）注入 Agent 插件（纯逻辑，便于测试）。
     *
     * <p>工作目录为 null、文件名为空或目标 JAR 已存在时返回 false；仅当服务端运行中且
     * plugins/ 下缺失 Agent JAR 时返回 true。</p>
     */
    fun isUpToDate(workingDir: Path?, agentJarName: String?, sourceJar: Path): Boolean {
        if (workingDir == null || agentJarName.isNullOrBlank() || !Files.isRegularFile(sourceJar)) {
            return false
        }
        val target = workingDir.resolve("plugins").resolve(agentJarName)
        if (!Files.isRegularFile(target)) {
            return false
        }
        return try {
            sha256(target) == sha256(sourceJar)
        } catch (e: Exception) {
            false
        }
    }

    /** 读取 JAR 内 plugin.yml 的名称、版本与主类；缺失或解析失败返回空信息。 */
    data class PluginInfo(val name: String? = null, val version: String? = null, val mainClass: String? = null)

    private fun readPluginInfo(jar: Path): PluginInfo {
        return try {
            JarFile(jar.toFile()).use { jarFile ->
                val entry = jarFile.getJarEntry("plugin.yml") ?: return PluginInfo()
                val content = jarFile.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                @Suppress("UNCHECKED_CAST")
                val map = Yaml().load<Map<String, Any?>>(content) ?: emptyMap()
                PluginInfo(
                    name = map["name"]?.toString(),
                    version = map["version"]?.toString(),
                    mainClass = map["main"]?.toString()
                )
            }
        } catch (e: Exception) {
            logger.debug("读取 Agent plugin.yml 失败 {}: {}", jar, e.message)
            PluginInfo()
        }
    }

    private fun writeChecksumSidecar(target: Path, hash: String) {
        try {
            Files.writeString(target.resolveSibling("${target.fileName}.sha256"), "$hash  ${target.fileName}\n")
        } catch (e: Exception) {
            logger.debug("写入 Agent 校验文件失败: {}", e.message)
        }
    }

    /** 计算文件 SHA-256（小写十六进制）。 */
    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 定位当前引擎 JAR 所在目录；开发环境下为 classes 目录时可能返回 null。 */
    private fun engineJarDirectory(): Path? {
        return try {
            val location = AgentDeployService::class.java.protectionDomain?.codeSource?.location ?: return null
            val path = Path.of(location.toURI())
            if (Files.isRegularFile(path)) path.parent else null
        } catch (e: Exception) {
            null
        }
    }

    /** Agent 注入结果。 */
    class DeployResult private constructor(
        val isSuccess: Boolean,
        val targetPath: String?,
        val message: String,
        val sha256: String?,
        val version: String?,
        val mainClass: String?
    ) {
        override fun toString(): String = if (isSuccess) message else "注入失败: $message"

        companion object {
            @JvmStatic
            fun success(
                target: Path,
                sha256: String? = null,
                version: String? = null,
                mainClass: String? = null,
                message: String = "已部署到 $target"
            ): DeployResult = DeployResult(
                isSuccess = true,
                targetPath = target.toString(),
                message = message,
                sha256 = sha256,
                version = version,
                mainClass = mainClass
            )

            @JvmStatic
            fun failure(message: String): DeployResult =
                DeployResult(false, null, message, null, null, null)
        }
    }

    companion object {
        private const val DEFAULT_AGENT_JAR_NAME = "aluer-serverutility-agent-bukkit.jar"
        private const val LEGACY_AGENT_JAR_NAME = "serverguard-agent.jar"

        /**
         * 判断是否需要（补）注入 Agent 插件（纯逻辑，便于测试与 Java 调用）。
         */
        @JvmStatic
        fun needsDeploy(workingDir: Path?, agentJarName: String?): Boolean {
            if (workingDir == null) {
                return false
            }
            if (agentJarName.isNullOrBlank()) {
                return false
            }
            return !Files.isRegularFile(workingDir.resolve("plugins").resolve(agentJarName))
        }
    }
}
