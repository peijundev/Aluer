package com.aluer.selfhost

import com.aluer.deploy.AgentDeployService
import com.aluer.protocol.server.ServerPlatform
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

data class ProvisionResult(
    val configPath: Path,
    val agentJarPath: Path,
    val message: String,
)

/**
 * 向受管 Paper 服务端注入 Aluer Agent 插件与配置文件。
 *
 * - 复用 [AgentDeployService.deployTo] 将 `serverguard-agent.jar` 复制到 `plugins/`；
 * - 写入 `plugins/AluerServerGuard/config.yml`（plugin.yml name = AluerServerGuard），
 *   保留已有未知键与注释，更新 server-url/token/agent-id，并为缺失项补 AgentConfig 默认值；
 * - 文件包含 token，权限限制为 0600；日志与返回值绝不包含 token 明文。
 */
open class AgentPluginProvisioner(
    private val deployService: AgentDeployService,
) {
    /**
     * 部署 Agent 插件并写入/合并 config.yml。
     *
     * @throws SetupException 服务端目录无效或 Agent JAR 部署失败
     */
    open fun provision(
        serverDir: Path,
        agentId: String,
        agentToken: String,
        serverUrl: String,
        agentJarName: String = DEFAULT_AGENT_JAR_NAME,
    ): ProvisionResult {
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        Files.createDirectories(safeDir)
        val jarName = agentJarName.trim().ifEmpty { DEFAULT_AGENT_JAR_NAME }
        val deployResult = deployService.deployTo(safeDir, jarName)
        if (!deployResult.isSuccess) {
            throw SetupException("注入 Agent 插件失败: ${deployResult.message}", 500)
        }

        val pluginDir = safeDir.resolve("plugins").resolve(PLUGIN_NAME)
        Files.createDirectories(pluginDir)
        val configPath = pluginDir.resolve("config.yml")
        val existing = if (Files.isRegularFile(configPath)) Files.readString(configPath) else ""

        val required = linkedMapOf(
            KEY_SERVER_URL to serverUrl,
            KEY_TOKEN to agentToken,
            KEY_AGENT_ID to agentId,
        )
        // 与 agent-plugin 模块 AgentConfig 的默认值保持一致
        val defaults = linkedMapOf(
            KEY_LOG_OUTBOUND to Defaults.LOG_OUTBOUND,
            KEY_HEARTBEAT_SECONDS to Defaults.HEARTBEAT_SECONDS.toString(),
            KEY_RECONNECT_MIN_SECONDS to Defaults.RECONNECT_MIN_SECONDS.toString(),
            KEY_RECONNECT_MAX_SECONDS to Defaults.RECONNECT_MAX_SECONDS.toString(),
            KEY_QUEUE_CAPACITY to Defaults.QUEUE_CAPACITY.toString(),
        )
        val header = buildString {
            appendLine("# Aluer ServerUtility Agent 插件配置（由自托管安装向导写入）")
            appendLine("# 引擎地址与 agent-id 由 Aluer 管理；其余键可在服务端首次启动前自行调整。")
        }
        val merged = mergeFlatYaml(existing, required, defaults, header)
        atomicWrite(configPath, merged, restrictPermissions = true)

        val jarPath = safeDir.resolve("plugins").resolve(jarName)
        return ProvisionResult(
            configPath = configPath,
            agentJarPath = jarPath,
            message = "Agent 插件已部署到 $jarPath，配置已写入 $configPath",
        )
    }

    /**
     * 向 Fabric/Forge/NeoForge 实例注入原生 Agent Mod 与 JSON 配置。
     *
     * 产物查找由 [AgentDeployService.resolvePlatformAgentJar] 按平台与游戏版本完成；
     * 找不到匹配产物时返回 null（由调用方记录降级告警并继续通过 RCON/控制台托管）。
     * 配置写入 `config/aluer-serverutility-agent.json`，权限 0600，日志不输出令牌明文。
     */
    open fun provisionPlatform(
        serverDir: Path,
        platform: ServerPlatform,
        gameVersion: String,
        loaderVersion: String,
        agentId: String,
        agentToken: String,
        serverUrl: String,
    ): ProvisionResult? {
        if (!platform.supportsAgent || platform.agentKind == "BUKKIT") return null
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        Files.createDirectories(safeDir)
        val sourceJar = deployService.resolvePlatformAgentJar(platform.id, gameVersion) ?: return null
        val deployResult = deployService.deployPlatformTo(safeDir, platform.id, gameVersion, sourceJar)
        if (!deployResult.isSuccess) {
            throw SetupException("注入 ${platform.displayName} Agent Mod 失败: ${deployResult.message}", 500)
        }
        val configPath = safeDir.resolve("config").resolve(PLATFORM_CONFIG_FILE)
        Files.createDirectories(configPath.parent)
        val existing = readJsonObject(configPath)
        val merged = buildJsonObject {
            existing.forEach { (key, value) -> if (key !in platformRequiredKeys()) put(key, value) }
            put(KEY_SERVER_URL, serverUrl)
            put(KEY_TOKEN, agentToken)
            put(KEY_AGENT_ID, agentId)
            put(KEY_LOG_OUTBOUND, Defaults.LOG_OUTBOUND.toBoolean())
            put(KEY_HEARTBEAT_SECONDS, Defaults.HEARTBEAT_SECONDS)
            put(KEY_RECONNECT_MIN_SECONDS, Defaults.RECONNECT_MIN_SECONDS)
            put(KEY_RECONNECT_MAX_SECONDS, Defaults.RECONNECT_MAX_SECONDS)
            put(KEY_QUEUE_CAPACITY, Defaults.QUEUE_CAPACITY)
            put("platform", platform.id)
            put("game-version", gameVersion)
            if (loaderVersion.isNotBlank()) put("loader-version", loaderVersion)
        }
        val json = Json { prettyPrint = true }
        atomicWrite(configPath, json.encodeToString(JsonObject.serializer(), merged) + "\n", restrictPermissions = true)
        val jarPath = Path.of(deployResult.targetPath ?: safeDir.resolve("mods").toString())
        return ProvisionResult(
            configPath = configPath,
            agentJarPath = jarPath,
            message = "${platform.displayName} Agent Mod 已部署到 $jarPath，配置已写入 $configPath",
        )
    }

    private fun platformRequiredKeys(): Set<String> = setOf(
        KEY_SERVER_URL, KEY_TOKEN, KEY_AGENT_ID, KEY_LOG_OUTBOUND, KEY_HEARTBEAT_SECONDS,
        KEY_RECONNECT_MIN_SECONDS, KEY_RECONNECT_MAX_SECONDS, KEY_QUEUE_CAPACITY,
        "platform", "game-version", "loader-version",
    )

    private fun readJsonObject(path: Path): JsonObject {
        if (!Files.isRegularFile(path)) return JsonObject(emptyMap())
        return runCatching {
            val element = Json.parseToJsonElement(Files.readString(path))
            element as? JsonObject ?: JsonObject(emptyMap())
        }.getOrDefault(JsonObject(emptyMap()))
    }

    /**
     * 仅同步已有 config.yml 中的 server-url（例如引擎端口变化时）。
     * 配置文件不存在时返回 false，不主动创建。
     */
    open fun syncServerUrl(serverDir: Path, serverUrl: String): Boolean {
        val safeDir = runCatching { ServerPropertiesStore.validateServerDirPath(serverDir) }.getOrNull()
            ?: return false
        val configPath = safeDir.resolve("plugins").resolve(PLUGIN_NAME).resolve("config.yml")
        val platformConfigPath = safeDir.resolve("config").resolve(PLATFORM_CONFIG_FILE)
        var changed = false
        if (Files.isRegularFile(configPath)) {
            runCatching {
                val existing = Files.readString(configPath)
                val merged = mergeFlatYaml(existing, linkedMapOf(KEY_SERVER_URL to serverUrl), emptyMap(), "")
                if (merged != existing) {
                    atomicWrite(configPath, merged, restrictPermissions = true)
                    changed = true
                }
            }
        }
        if (Files.isRegularFile(platformConfigPath)) {
            runCatching {
                val existing = readJsonObject(platformConfigPath)
                val merged = buildJsonObject {
                    existing.forEach { (key, value) -> if (key != KEY_SERVER_URL) put(key, value) }
                    put(KEY_SERVER_URL, serverUrl)
                }
                val content = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), merged) + "\n"
                if (content != Files.readString(platformConfigPath)) {
                    atomicWrite(platformConfigPath, content, restrictPermissions = true)
                    changed = true
                }
            }
        }
        return changed
    }

    internal fun mergeFlatYaml(
        existing: String,
        required: Map<String, String>,
        defaults: Map<String, String>,
        header: String,
    ): String {
        val newline = if (existing.contains("\r\n")) "\r\n" else "\n"
        val lines = if (existing.isBlank()) emptyList() else existing.split(Regex("\\r?\\n"))
        val output = ArrayList<String>()
        val requiredWritten = HashSet<String>()
        val defaultsWritten = HashSet<String>()

        if (lines.isEmpty() && header.isNotBlank()) {
            for (line in header.trimEnd().split('\n')) {
                output.add(line)
            }
        }

        val keyRegex = Regex("""^(\s*)([A-Za-z0-9_.-]+)\s*:(.*)$""")
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                output.add(line)
                continue
            }
            val match = keyRegex.matchEntire(line)
            if (match == null) {
                output.add(line)
                continue
            }
            val indent = match.groupValues[1]
            val key = match.groupValues[2]
            val rawValue = match.groupValues[3].trim()
            when {
                required.containsKey(key) -> {
                    if (requiredWritten.add(key)) {
                        output.add("$indent$key: ${formatScalar(key, required.getValue(key))}")
                    }
                }
                defaults.containsKey(key) -> {
                    defaultsWritten.add(key)
                    if (rawValue.isEmpty() || rawValue == "~" || rawValue.equals("null", ignoreCase = true)) {
                        output.add("$indent$key: ${formatScalar(key, defaults.getValue(key))}")
                    } else {
                        output.add(line)
                    }
                }
                else -> output.add(line)
            }
        }

        for ((key, value) in required) {
            if (!requiredWritten.contains(key)) {
                output.add("$key: ${formatScalar(key, value)}")
            }
        }
        for ((key, value) in defaults) {
            if (!defaultsWritten.contains(key)) {
                output.add("$key: ${formatScalar(key, value)}")
            }
        }
        val base = output.joinToString(newline)
        return if (base.endsWith(newline)) base else "$base$newline"
    }

    private fun formatScalar(key: String, value: String): String {
        val needsQuote = key == KEY_TOKEN || key == KEY_AGENT_ID ||
            value.isEmpty() || value.any { it == ':' || it == '#' || it == '"' || it == '\'' || it.isWhitespace() }
        if (!needsQuote) return value
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }

    private fun atomicWrite(path: Path, content: String, restrictPermissions: Boolean) {
        val parent = path.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val tmp = path.resolveSibling("${path.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, content)
            if (restrictPermissions) {
                runCatching {
                    Files.setPosixFilePermissions(tmp, SelfHostedStateStore.parsePermissions("rw-------")!!)
                }
            }
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
            }
            if (restrictPermissions) {
                runCatching {
                    Files.setPosixFilePermissions(path, SelfHostedStateStore.parsePermissions("rw-------")!!)
                }
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    /** 与 agent-plugin AgentConfig 默认值一致的常量。 */
    object Defaults {
        const val LOG_OUTBOUND: String = "true"
        const val HEARTBEAT_SECONDS: Int = 15
        const val RECONNECT_MIN_SECONDS: Int = 5
        const val RECONNECT_MAX_SECONDS: Int = 60
        const val QUEUE_CAPACITY: Int = 500
    }

    companion object {
        const val PLUGIN_NAME = "AluerServerGuard"
        const val DEFAULT_AGENT_JAR_NAME = "aluer-serverutility-agent-bukkit.jar"
        const val PLATFORM_CONFIG_FILE = "aluer-serverutility-agent.json"
        const val KEY_SERVER_URL = "server-url"
        const val KEY_TOKEN = "token"
        const val KEY_AGENT_ID = "agent-id"
        const val KEY_LOG_OUTBOUND = "log-outbound"
        const val KEY_HEARTBEAT_SECONDS = "heartbeat-seconds"
        const val KEY_RECONNECT_MIN_SECONDS = "reconnect-min-seconds"
        const val KEY_RECONNECT_MAX_SECONDS = "reconnect-max-seconds"
        const val KEY_QUEUE_CAPACITY = "queue-capacity"
    }
}
