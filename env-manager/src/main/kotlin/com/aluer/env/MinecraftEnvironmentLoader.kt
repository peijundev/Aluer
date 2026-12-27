package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.MinecraftConfig
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.Properties

/** 服务端 JAR 候选信息。 */
data class MinecraftJarInfo(
    val name: String,
    val path: Path,
    val sizeBytes: Long
)

/** 插件目录中单个 JAR 的信息。 */
data class PluginJarInfo(
    val name: String,
    val path: Path,
    val sizeBytes: Long
)

/** 世界目录检查结果；`hasLevelDat` 用于判断该目录是否确实是已生成的世界而非空目录。 */
data class WorldDirectoryInfo(
    val name: String,
    val path: Path,
    val exists: Boolean,
    val hasLevelDat: Boolean
)

/**
 * 最新日志摘要。
 *
 * WHY：只保留尾部若干行，避免把动辄数十 MB 的 latest.log 读进内存；`truncated` 标明是否因
 * 字节数或行数限制被截断，让 UI 能提示「仅显示日志尾部」。
 *
 * @property path 日志文件路径
 * @property sizeBytes 日志文件真实大小
 * @property tailLines 日志尾部若干行（按原顺序）
 * @property truncated 是否发生截断
 */
data class LatestLogInfo(
    val path: Path,
    val sizeBytes: Long,
    val tailLines: List<String>,
    val truncated: Boolean
) {
    /** 拼接后的尾部文本，便于直接展示或写入诊断报告。 */
    val tailSummary: String get() = tailLines.joinToString("\n")
}

/**
 * Agent 插件 JAR 检查结果。
 *
 * @property path 预期的 Agent JAR 路径（即使不存在也给出位置，便于定位部署问题）
 * @property exists 文件是否存在且为普通文件
 * @property sizeBytes 文件大小；不存在时为 null
 * @property sha256 十六进制小写 SHA-256；不存在或读取失败时为 null
 */
data class AgentJarInfo(
    val path: Path,
    val exists: Boolean,
    val sizeBytes: Long?,
    val sha256: String?
)

/** 配置文件存在性与大小。 */
data class ConfigFileInfo(
    val name: String,
    val path: Path,
    val exists: Boolean,
    val sizeBytes: Long?
)

/**
 * RCON 配置快照。
 *
 * WHY：只记录「是否配置密码 / 引用的环境变量名 / 开关与端口」，绝不保存 server.properties 中
 * 的明文密码，从数据结构上保证日志、UI、导出都不会泄露 RCON 凭据。
 */
data class RconSnapshot(
    /** RCON 主机（来自 Profile，server.properties 中不包含该字段）。 */
    val host: String,
    /** RCON 端口：server.properties 的 rcon.port 优先，否则使用 Profile 值。 */
    val port: Int,
    /** server.properties 中 enable-rcon 的值；未声明时为 null。 */
    val enabledInServerProperties: Boolean?,
    /** server.properties 中是否填写了非空 rcon.password。 */
    val passwordConfigured: Boolean,
    /** Profile 中声明的 RCON 密码环境变量名（变量名，不是密码）。 */
    val passwordRef: String,
    /** server.properties 中 broadcast-rcon-to-ops 的值；未声明时为 null。 */
    val broadcastToOps: Boolean?
)

/**
 * Minecraft 服务端目录的只读扫描快照。
 *
 * WHY：Environment Manager 需要在不启动、不修改服务端的前提下判断「这个目录是不是一个可用的
 * Minecraft 部署」：服务端 JAR、插件、世界、日志、Agent 插件、配置文件、端口与 RCON 配置
 * 都通过真实文件系统扫描得出，并且整个扫描过程只做读取/列目录/哈希，不写入任何文件。
 */
data class MinecraftServerSnapshot(
    /** 被扫描的服务端根目录（绝对路径）。 */
    val serverDir: Path,
    /** 服务端根目录是否存在且为目录。 */
    val serverDirExists: Boolean,
    /** 服务端 JAR 候选列表（根目录下命中服务端 JAR 命名规则的文件 + Profile 指定的 jarFile）。 */
    val serverJarCandidates: List<MinecraftJarInfo>,
    /** 最终选定的服务端 JAR：Profile 指定的 jarFile 优先，其次 paper/purpur/folia/spigot 等候选。 */
    val selectedServerJar: MinecraftJarInfo?,
    /** 插件目录路径（绝对路径）。 */
    val pluginsDir: Path,
    /** 插件目录是否存在且为目录。 */
    val pluginsDirExists: Boolean,
    /** 插件目录中的 JAR 文件列表（按文件名排序）。 */
    val pluginJars: List<PluginJarInfo>,
    /** 插件 JAR 数量。 */
    val pluginJarCount: Int,
    /** 世界目录检查结果（按 Profile worldDirs 顺序）。 */
    val worldDirectories: List<WorldDirectoryInfo>,
    /** 最新日志信息；未找到日志时为 null。 */
    val latestLog: LatestLogInfo?,
    /** Agent 插件 JAR 信息。 */
    val agentJar: AgentJarInfo,
    /** 常见服务端配置文件存在性与大小。 */
    val configFiles: List<ConfigFileInfo>,
    /** 生效的服务器端口：server.properties 的 server-port 优先，其次 Profile 的 port。 */
    val port: Int?,
    /** RCON 配置快照（不含明文密码）。 */
    val rcon: RconSnapshot,
    /** 扫描过程中的非致命警告（目录缺失、文件不可读、配置值非法等）。 */
    val warnings: List<String>
) {
    /** 是否存在至少一个已生成的世界目录（包含 level.dat）。 */
    fun hasGeneratedWorld(): Boolean = worldDirectories.any { it.exists && it.hasLevelDat }
}

/**
 * Minecraft 服务端环境扫描器。
 *
 * WHY：载入 Profile 时对服务端目录做一次真实扫描，可以提前发现部署问题（目录写错、服务端 JAR
 * 缺失、Agent 插件未安装、RCON 未启用等），而不必真正启动服务器。所有异常都转化为快照中的
 * warnings / 缺失字段，保证单个文件权限问题不会让整个环境载入崩溃。
 *
 * @param maxLogTailBytes 日志尾部最多读取的字节数（默认 16 KiB），控制内存占用
 * @param maxLogTailLines 日志尾部最多保留的行数（默认 50 行）
 * @param agentJarName 期望的 Agent 插件 JAR 文件名；与 agent-plugin 构建产物保持一致
 */
class MinecraftEnvironmentLoader(
    private val maxLogTailBytes: Int = DEFAULT_MAX_LOG_TAIL_BYTES,
    private val maxLogTailLines: Int = DEFAULT_MAX_LOG_TAIL_LINES,
    private val agentJarName: String = DEFAULT_AGENT_JAR_NAME
) {

    init {
        require(maxLogTailBytes > 0) { "maxLogTailBytes 必须为正数" }
        require(maxLogTailLines > 0) { "maxLogTailLines 必须为正数" }
        require(agentJarName.isNotBlank()) { "agentJarName 不能为空" }
    }

    companion object {
        const val DEFAULT_MAX_LOG_TAIL_BYTES: Int = 16 * 1024
        const val DEFAULT_MAX_LOG_TAIL_LINES: Int = 50

        /** agent-plugin 模块 `tasks.jar` 输出的固定文件名。 */
        const val DEFAULT_AGENT_JAR_NAME: String = "serverguard-agent.jar"

        /** 服务端根目录 JAR 的命名关键词，用于过滤掉无关的库/工具 JAR。 */
        private val SERVER_JAR_KEYWORDS = listOf(
            "server", "paper", "spigot", "purpur", "folia", "craftbukkit",
            "forge", "fabric", "quilt", "neoforge", "mohist", "arclight",
            "velocity", "waterfall", "bungeecord", "minecraft"
        )

        /** 常见服务端配置文件（相对 serverDir）；同时覆盖旧版根目录与 Paper 新版 config/ 布局。 */
        private val CONFIG_FILES = listOf(
            "server.properties",
            "bukkit.yml",
            "spigot.yml",
            "paper.yml",
            "paper-global.yml",
            "paper-world-defaults.yml",
            "config/paper-global.yml",
            "config/paper-world-defaults.yml",
            "commands.yml",
            "permissions.yml",
            "help.yml",
            "eula.txt",
            "ops.json",
            "whitelist.json",
            "banned-players.json",
            "banned-ips.json"
        )
    }

    /** 从 Profile 的 minecraft 配置扫描服务端目录。 */
    fun load(profile: EnvironmentProfile): MinecraftServerSnapshot = load(profile.minecraft)

    /**
     * 从 MinecraftConfig 扫描服务端目录。
     *
     * WHY：serverDir 未配置或路径非法时不抛异常，而是返回一个「目录不存在」的空快照，
     * 让就绪检查把原因归类为 Minecraft 服务器未就绪，而不是中断整个载入流程。
     */
    fun load(config: MinecraftConfig): MinecraftServerSnapshot {
        val rawDir = config.serverDir.trim()
        if (rawDir.isEmpty()) {
            val cwd = Path.of("").toAbsolutePath().normalize()
            return buildMissingSnapshot(cwd, config, listOf("Profile 未配置 minecraft.serverDir"))
        }
        val dir = try {
            Path.of(rawDir).toAbsolutePath().normalize()
        } catch (ex: InvalidPathException) {
            val cwd = Path.of("").toAbsolutePath().normalize()
            return buildMissingSnapshot(cwd, config, listOf("minecraft.serverDir 路径非法：$rawDir（${ex.message}）"))
        }
        return scan(dir, config)
    }

    /**
     * 扫描指定服务端目录。
     *
     * WHY：独立暴露 [`scan`] 便于测试与工具直接对任意目录生成快照；整个过程只读，不创建、
     * 不修改、不删除任何服务端文件。
     */
    fun scan(serverDir: Path, config: MinecraftConfig = MinecraftConfig()): MinecraftServerSnapshot {
        val dir = serverDir.toAbsolutePath().normalize()
        val warnings = mutableListOf<String>()

        // 目录本身不存在时无需继续扫描，直接返回缺失快照。
        if (!Files.exists(dir)) {
            warnings.add("Minecraft 服务端目录不存在：$dir")
            return buildMissingSnapshot(dir, config, warnings)
        }
        if (!Files.isDirectory(dir)) {
            warnings.add("Minecraft 服务端路径不是目录：$dir")
            return buildMissingSnapshot(dir, config, warnings)
        }

        // ---------- 插件目录与 Agent JAR 路径 ----------
        val pluginsDir = resolveConfigPath(dir, config.pluginsDir, "plugins", "minecraft.pluginsDir", warnings)
        val pluginsDirExists = Files.isDirectory(pluginsDir)
        if (!pluginsDirExists) {
            warnings.add("插件目录不存在：$pluginsDir")
        }

        // ---------- 服务端 JAR 候选 ----------
        val candidates = collectServerJarCandidates(dir, config, warnings)
        val selectedServerJar = selectServerJar(dir, config, candidates)
        if (selectedServerJar == null) {
            warnings.add("未找到服务端 JAR 候选：$dir")
        }

        // ---------- 插件 JAR 列表 ----------
        val pluginJars = if (pluginsDirExists) {
            listJars(pluginsDir, "插件目录", warnings).map { pluginPath ->
                PluginJarInfo(
                    name = pluginPath.fileName.toString(),
                    path = pluginPath,
                    sizeBytes = safeSize(pluginPath, warnings)
                )
            }
        } else {
            emptyList()
        }

        // ---------- Agent JAR ----------
        val agentJarPath = pluginsDir.resolve(agentJarName)
        val agentJar = inspectAgentJar(agentJarPath, warnings)

        // ---------- 世界目录 ----------
        // 过滤空白项，避免把空字符串解析成 serverDir 本身而误判为世界目录。
        val worldDirectories = config.worldDirs.map { it.trim() }.filter { it.isNotEmpty() }.map { name ->
            val path = resolveConfigPath(dir, name, name, "minecraft.worldDirs", warnings)
            val exists = Files.isDirectory(path)
            WorldDirectoryInfo(
                name = name,
                path = path,
                exists = exists,
                hasLevelDat = exists && Files.isRegularFile(path.resolve("level.dat"))
            )
        }

        // ---------- 最新日志 ----------
        val latestLog = inspectLatestLog(dir, config, warnings)

        // ---------- 常见配置文件 ----------
        val configFiles = CONFIG_FILES.map { name ->
            val path = dir.resolve(name).normalize()
            val exists = Files.isRegularFile(path)
            ConfigFileInfo(
                name = name,
                path = path,
                exists = exists,
                sizeBytes = if (exists) safeSize(path, warnings) else null
            )
        }

        // ---------- 端口与 RCON（解析 server.properties）----------
        val properties = readServerProperties(dir, warnings)
        var effectivePort: Int? = config.port.takeIf { it in 1..65535 }
        var rconEnabled: Boolean? = null
        var rconPort: Int = config.rcon.port.takeIf { it in 1..65535 } ?: 25575
        var rconPasswordConfigured = false
        var broadcastToOps: Boolean? = null

        if (properties != null) {
            properties.getProperty("server-port")?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val parsed = raw.toIntOrNull()
                if (parsed != null && parsed in 1..65535) {
                    effectivePort = parsed
                } else {
                    warnings.add("server.properties 中 server-port 非法：$raw，已回退 Profile 端口")
                }
            }
            properties.getProperty("enable-rcon")?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                rconEnabled = parseBoolean(raw)
                if (rconEnabled == null) {
                    warnings.add("server.properties 中 enable-rcon 非法：$raw")
                }
            }
            properties.getProperty("rcon.port")?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val parsed = raw.toIntOrNull()
                if (parsed != null && parsed in 1..65535) {
                    rconPort = parsed
                } else {
                    warnings.add("server.properties 中 rcon.port 非法：$raw，已回退 Profile 端口")
                }
            }
            // 注意：只判断是否非空，绝不把密码本身存入快照或 warning。
            properties.getProperty("rcon.password")?.let { password ->
                rconPasswordConfigured = password.isNotEmpty()
            }
            properties.getProperty("broadcast-rcon-to-ops")?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                broadcastToOps = parseBoolean(raw)
                if (broadcastToOps == null) {
                    warnings.add("server.properties 中 broadcast-rcon-to-ops 非法：$raw")
                }
            }
        }

        val rcon = RconSnapshot(
            host = config.rcon.host.trim().ifEmpty { "127.0.0.1" },
            port = rconPort,
            enabledInServerProperties = rconEnabled,
            passwordConfigured = rconPasswordConfigured,
            passwordRef = config.rcon.passwordRef,
            broadcastToOps = broadcastToOps
        )

        return MinecraftServerSnapshot(
            serverDir = dir,
            serverDirExists = true,
            serverJarCandidates = candidates,
            selectedServerJar = selectedServerJar,
            pluginsDir = pluginsDir,
            pluginsDirExists = pluginsDirExists,
            pluginJars = pluginJars,
            pluginJarCount = pluginJars.size,
            worldDirectories = worldDirectories,
            latestLog = latestLog,
            agentJar = agentJar,
            configFiles = configFiles,
            port = effectivePort,
            rcon = rcon,
            warnings = warnings
        )
    }

    /** 构造目录不存在/未配置时的空快照，字段与正常快照结构保持一致。 */
    private fun buildMissingSnapshot(
        serverDir: Path,
        config: MinecraftConfig,
        warnings: List<String>
    ): MinecraftServerSnapshot {
        val mutableWarnings = warnings.toMutableList()
        val dir = serverDir.toAbsolutePath().normalize()
        val pluginsDir = resolveConfigPath(dir, config.pluginsDir, "plugins", "minecraft.pluginsDir", mutableWarnings)
        val worlds = config.worldDirs.map { it.trim() }.filter { it.isNotEmpty() }.map { name ->
            val path = resolveConfigPath(dir, name, name, "minecraft.worldDirs", mutableWarnings)
            WorldDirectoryInfo(name = name, path = path, exists = false, hasLevelDat = false)
        }
        val configFiles = CONFIG_FILES.map { name ->
            ConfigFileInfo(name = name, path = dir.resolve(name).normalize(), exists = false, sizeBytes = null)
        }
        return MinecraftServerSnapshot(
            serverDir = dir,
            serverDirExists = false,
            serverJarCandidates = emptyList(),
            selectedServerJar = null,
            pluginsDir = pluginsDir,
            pluginsDirExists = false,
            pluginJars = emptyList(),
            pluginJarCount = 0,
            worldDirectories = worlds,
            latestLog = null,
            agentJar = AgentJarInfo(
                path = pluginsDir.resolve(agentJarName),
                exists = false,
                sizeBytes = null,
                sha256 = null
            ),
            configFiles = configFiles,
            port = config.port.takeIf { it in 1..65535 },
            rcon = RconSnapshot(
                host = config.rcon.host.trim().ifEmpty { "127.0.0.1" },
                port = config.rcon.port.takeIf { it in 1..65535 } ?: 25575,
                enabledInServerProperties = null,
                passwordConfigured = false,
                passwordRef = config.rcon.passwordRef,
                broadcastToOps = null
            ),
            warnings = mutableWarnings
        )
    }

    /** 收集根目录下符合服务端 JAR 命名规则的 JAR 以及 Profile 显式指定的 jarFile。 */
    private fun collectServerJarCandidates(
        dir: Path,
        config: MinecraftConfig,
        warnings: MutableList<String>
    ): List<MinecraftJarInfo> {
        val byPath = LinkedHashMap<Path, MinecraftJarInfo>()

        fun addCandidate(path: Path) {
            val normalized = path.toAbsolutePath().normalize()
            if (!Files.isRegularFile(normalized)) return
            byPath.putIfAbsent(
                normalized,
                MinecraftJarInfo(
                    name = normalized.fileName.toString(),
                    path = normalized,
                    sizeBytes = safeSize(normalized, warnings)
                )
            )
        }

        val configured = config.jarFile.trim()
        if (configured.isNotEmpty()) {
            try {
                val configuredPath = Path.of(configured)
                val resolved = if (configuredPath.isAbsolute) configuredPath.normalize() else dir.resolve(configuredPath).normalize()
                if (Files.isRegularFile(resolved)) addCandidate(resolved)
            } catch (ex: InvalidPathException) {
                warnings.add("minecraft.jarFile 路径非法：$configured")
            }
        }

        val rootJars = listJars(dir, "服务端目录", warnings)
        for (jar in rootJars) {
            val name = jar.fileName.toString().lowercase()
            if (SERVER_JAR_KEYWORDS.any { name.contains(it) }) {
                addCandidate(jar)
            }
        }

        return byPath.values.sortedBy { it.name.lowercase() }
    }

    /** 按「Profile 指定 jarFile 优先 -> paper/purpur/folia/spigot 等常见核心 -> 首个候选」挑选服务端 JAR。 */
    private fun selectServerJar(
        dir: Path,
        config: MinecraftConfig,
        candidates: List<MinecraftJarInfo>
    ): MinecraftJarInfo? {
        val configured = config.jarFile.trim()
        if (configured.isNotEmpty()) {
            try {
                val configuredPath = Path.of(configured)
                val resolved = if (configuredPath.isAbsolute) configuredPath.normalize() else dir.resolve(configuredPath).normalize()
                candidates.firstOrNull { it.path == resolved }?.let { return it }
            } catch (_: InvalidPathException) {
                // 路径非法已在候选收集阶段记录 warning，这里直接走自动挑选。
            }
        }
        val preferredKeywords = listOf("paper", "purpur", "folia", "spigot", "server")
        for (keyword in preferredKeywords) {
            candidates.firstOrNull { it.name.lowercase().contains(keyword) }?.let { return it }
        }
        return candidates.firstOrNull()
    }

    /** 列出目录下直接子项中的普通 JAR 文件并按文件名排序；读取失败时记录 warning 并返回空列表。 */
    private fun listJars(dir: Path, label: String, warnings: MutableList<String>): List<Path> {
        return try {
            val files = Files.list(dir).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) }
                    .filter { it.fileName.toString().endsWith(".jar", ignoreCase = true) }
                    .toList()
            }
            files.sortedBy { it.fileName.toString().lowercase() }
        } catch (ex: Exception) {
            warnings.add("无法列出${label}中的 JAR：$dir（${ex.message ?: ex::class.simpleName}）")
            emptyList()
        }
    }

    /** 检查 Agent 插件 JAR 是否存在、大小与 SHA-256。 */
    private fun inspectAgentJar(path: Path, warnings: MutableList<String>): AgentJarInfo {
        if (!Files.isRegularFile(path)) {
            return AgentJarInfo(path = path, exists = false, sizeBytes = null, sha256 = null)
        }
        val size = safeSize(path, warnings)
        val hash = try {
            computeSha256(path)
        } catch (ex: Exception) {
            warnings.add("计算 Agent JAR SHA-256 失败：$path（${ex.message ?: ex::class.simpleName}）")
            null
        }
        return AgentJarInfo(path = path, exists = true, sizeBytes = size, sha256 = hash)
    }

    /** 读取配置的日志路径；不存在时回退到 logs 目录下最近修改的 .log 文件。 */
    private fun inspectLatestLog(
        dir: Path,
        config: MinecraftConfig,
        warnings: MutableList<String>
    ): LatestLogInfo? {
        val configured = resolveConfigPath(dir, config.logPath, "logs/latest.log", "minecraft.logPath", warnings)
        val logPath = if (Files.isRegularFile(configured)) {
            configured
        } else {
            findNewestLogFile(dir, warnings)
        } ?: return null

        return try {
            readLogTail(logPath)
        } catch (ex: Exception) {
            warnings.add("读取日志尾部失败：$logPath（${ex.message ?: ex::class.simpleName}）")
            null
        }
    }

    /** 在 `<serverDir>/logs` 中按最后修改时间查找最新的 `.log` 文件。 */
    private fun findNewestLogFile(dir: Path, warnings: MutableList<String>): Path? {
        val logsDir = dir.resolve("logs")
        if (!Files.isDirectory(logsDir)) return null
        return try {
            val files = Files.list(logsDir).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) }
                    .filter { it.fileName.toString().endsWith(".log", ignoreCase = true) }
                    .toList()
            }
            files.sortedWith(
                compareByDescending<Path> { path ->
                    runCatching { Files.getLastModifiedTime(path) }.getOrDefault(FileTime.fromMillis(0))
                }.thenByDescending { it.fileName.toString() }
            ).firstOrNull()
        } catch (ex: Exception) {
            warnings.add("无法扫描日志目录：$logsDir（${ex.message ?: ex::class.simpleName}）")
            null
        }
    }

    /**
     * 读取日志尾部。
     *
     * WHY：通过 FileChannel 直接定位到文件末尾 maxLogTailBytes 处，避免把大日志完整读入内存；
     * 如果起点落在某一行中间，丢弃第一个不完整行；再按 maxLogTailLines 截取最后若干行。
     */
    private fun readLogTail(path: Path): LatestLogInfo {
        val size = Files.size(path)
        val readLength = minOf(size, maxLogTailBytes.toLong()).toInt()
        val bytes = ByteArray(readLength)
        if (readLength > 0) {
            FileChannel.open(path, StandardOpenOption.READ).use { channel ->
                channel.position(size - readLength)
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    val read = channel.read(buffer)
                    if (read < 0) break
                }
            }
        }

        var truncated = size > readLength
        var text = String(bytes, 0, readLength, StandardCharsets.UTF_8)
        if (truncated) {
            // 字节窗口从行中间开始时，首行内容不完整，丢弃到第一个换行符之后。
            val firstNewline = text.indexOf('\n')
            if (firstNewline >= 0) {
                text = text.substring(firstNewline + 1)
            }
        }

        var lines = text.split('\n').map { it.trimEnd('\r') }
        // 日志以换行结尾时 split 会产生末尾空串，去掉它避免多显示一行空行。
        if (lines.isNotEmpty() && lines.last().isEmpty()) {
            lines = lines.dropLast(1)
        }
        if (lines.size > maxLogTailLines) {
            lines = lines.takeLast(maxLogTailLines)
            truncated = true
        }
        return LatestLogInfo(path = path, sizeBytes = size, tailLines = lines, truncated = truncated)
    }

    /** 使用 UTF-8 读取 server.properties；文件不存在返回 null，解析失败记录 warning。 */
    private fun readServerProperties(dir: Path, warnings: MutableList<String>): Properties? {
        val path = dir.resolve("server.properties")
        if (!Files.isRegularFile(path)) return null
        return try {
            val properties = Properties()
            Files.newBufferedReader(path, StandardCharsets.UTF_8).use { reader ->
                properties.load(reader)
            }
            properties
        } catch (ex: Exception) {
            warnings.add("读取 server.properties 失败：${ex.message ?: ex::class.simpleName}")
            null
        }
    }

    /** 解析布尔值（忽略大小写）；无法识别返回 null。 */
    private fun parseBoolean(raw: String): Boolean? = when (raw.trim().lowercase()) {
        "true", "yes", "on", "1" -> true
        "false", "no", "off", "0" -> false
        else -> null
    }

    /** 把配置中的相对路径解析到服务端目录下；非法路径记录 warning 并回退默认值。 */
    private fun resolveConfigPath(
        baseDir: Path,
        rawPath: String,
        fallback: String,
        fieldName: String,
        warnings: MutableList<String>
    ): Path {
        val trimmed = rawPath.trim().ifEmpty { fallback }
        val fallbackPath = baseDir.resolve(fallback).normalize()
        if (trimmed.isEmpty()) return fallbackPath
        return try {
            val parsed = Path.of(trimmed)
            if (parsed.isAbsolute) parsed.normalize() else baseDir.resolve(parsed).normalize()
        } catch (ex: InvalidPathException) {
            warnings.add("$fieldName 路径非法：$rawPath，已回退为 $fallback")
            fallbackPath
        }
    }

    /** 获取文件大小；失败返回 0 并记录 warning。 */
    private fun safeSize(path: Path, warnings: MutableList<String>): Long {
        return try {
            Files.size(path)
        } catch (ex: Exception) {
            warnings.add("无法获取文件大小：$path（${ex.message ?: ex::class.simpleName}）")
            0L
        }
    }

    /** 流式计算文件 SHA-256 并输出小写十六进制字符串。 */
    private fun computeSha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }
}
