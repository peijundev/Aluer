package com.aluer.agent.plugin.common

import com.aluer.agent.plugin.config.AgentConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/**
 * Fabric/Forge/NeoForge 原生 Agent Mod 的 JSON 配置读取/初始化。
 *
 * 与引擎 `AgentPluginProvisioner.provisionPlatform` 写入的 `config/aluer-serverutility-agent.json`
 * 使用同一键名（server-url / token / agent-id / log-outbound / heartbeat-seconds 等）；
 * 平台/版本等附加字段由引擎写入，Agent 侧忽略未知键。
 */
object AgentJsonConfig {
    const val FILE_NAME: String = "aluer-serverutility-agent.json"

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun parse(raw: String, generateAgentId: () -> String = { java.util.UUID.randomUUID().toString() }): AgentConfig {
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return AgentConfig.parse(emptyMap(), generateAgentId)
        val values = HashMap<String, Any?>()
        for ((key, value) in root) {
            values[key] = toNative(value)
        }
        return AgentConfig.parse(values, generateAgentId)
    }

    @JvmOverloads
    fun read(
        path: Path,
        generateAgentId: () -> String = { java.util.UUID.randomUUID().toString() },
    ): AgentConfig {
        if (!Files.isRegularFile(path)) return AgentConfig.parse(emptyMap(), generateAgentId)
        val raw = runCatching { Files.readString(path) }.getOrElse { "" }
        return parse(raw, generateAgentId)
    }

    /**
     * 读取配置；文件不存在或缺少 agent-id 时生成并写回（权限 0600，原子替换）。
     */
    @JvmOverloads
    fun loadOrCreate(
        path: Path,
        generateAgentId: () -> String = { java.util.UUID.randomUUID().toString() },
    ): AgentConfig {
        val exists = Files.isRegularFile(path)
        val raw = if (exists) runCatching { Files.readString(path) }.getOrElse { "" } else ""
        val config = parse(raw, generateAgentId)
        val rawAgentId = runCatching {
            (json.parseToJsonElement(raw) as? JsonObject)?.get(AgentConfig.KEY_AGENT_ID)?.let(::toNative)?.toString()?.trim()
        }.getOrNull()
        if (!exists || rawAgentId.isNullOrEmpty()) {
            write(path, config)
        }
        return config
    }

    fun write(path: Path, config: AgentConfig) {
        val parent = path.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        // 保留引擎 provisioner 或其他版本写入的未知字段（platform / game-version / loader 等），
        // 只覆盖 Agent 自己管理的 8 个已知键。
        val known = buildJsonObject {
            put(AgentConfig.KEY_SERVER_URL, config.serverUrl)
            put(AgentConfig.KEY_TOKEN, config.token)
            put(AgentConfig.KEY_AGENT_ID, config.agentId)
            put(AgentConfig.KEY_LOG_OUTBOUND, config.logOutbound)
            put(AgentConfig.KEY_HEARTBEAT_SECONDS, config.heartbeatSeconds)
            put(AgentConfig.KEY_RECONNECT_MIN_SECONDS, config.reconnectMinSeconds)
            put(AgentConfig.KEY_RECONNECT_MAX_SECONDS, config.reconnectMaxSeconds)
            put(AgentConfig.KEY_QUEUE_CAPACITY, config.queueCapacity)
        }
        val existing = if (Files.isRegularFile(path)) {
            runCatching { json.parseToJsonElement(Files.readString(path)) as? JsonObject }.getOrNull()
        } else null
        val merged = LinkedHashMap<String, JsonElement>()
        existing?.forEach { (key, value) -> merged[key] = value }
        known.forEach { (key, value) -> merged[key] = value }
        val content = json.encodeToString(JsonObject.serializer(), JsonObject(merged)) + "\n"
        val tmp = path.resolveSibling("${path.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, content)
            restrict(tmp)
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
            }
            restrict(path)
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private fun restrict(path: Path) {
        runCatching {
            Files.setPosixFilePermissions(
                path,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    private fun toNative(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            else -> element.booleanOrNull ?: element.intOrNull ?: element.longOrNull ?: element.doubleOrNull ?: element.contentOrNull
        }
        else -> element.toString()
    }
}
