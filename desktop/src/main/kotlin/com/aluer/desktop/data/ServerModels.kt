package com.aluer.desktop.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 单个受管 Paper 实例摘要（与 /api/server/instances 对齐）。 */
data class ServerInstanceInfo(
    val id: String = "",
    val name: String = "",
    val phase: String = "NOT_CONFIGURED",
    val paperVersion: String = "",
    val paperBuild: Int? = null,
    val serverDir: String = "",
    val serverRunning: Boolean = false,
    val rconConnected: Boolean = false,
    val agentConnected: Boolean = false,
    val agentId: String = "",
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
    val memoryMb: Int = 2048,
    val autoStart: Boolean = true,
    val lastError: String? = null,
    val activeJob: SetupJob? = null,
    val eulaAcceptedAt: Long? = null,
    val javaPath: String = "",
    val managedJava: Boolean = false,
    val jvmFlags: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val default: Boolean = false,
    val enabled: Boolean = false,
) {
    val isReady: Boolean get() = phase.equals("READY", ignoreCase = true)
    val isStopped: Boolean get() = phase.equals("STOPPED", ignoreCase = true)
    val isFailed: Boolean get() = phase.equals("FAILED", ignoreCase = true)
    val isBusy: Boolean get() = activeJob?.status.equals("RUNNING", ignoreCase = true)
    val isRunning: Boolean get() = serverRunning
    val isInitialized: Boolean get() = eulaAcceptedAt != null && phase !in setOf("NOT_CONFIGURED", "DOWNLOADING", "EULA_PENDING")
}

data class ServerInstancesPayload(
    val items: List<ServerInstanceInfo> = emptyList(),
    val defaultInstanceId: String = "",
    val enabled: Boolean = false,
    val javaRuntimes: List<JavaRuntime> = emptyList(),
)

data class ServerCommandResult(
    val command: String = "",
    val output: String = "",
    val transport: String = "",
    val ok: Boolean = true,
)

data class ServerPlayersInfo(
    val players: List<String> = emptyList(),
    val count: Int = 0,
    val max: Int = 0,
    val raw: String = "",
    val available: Boolean = false,
)

data class ServerOperationInfo(
    val status: String = "",
    val message: String = "",
    val jobId: String? = null,
)

data class ServerConfigEntryInfo(
    val key: String = "",
    val value: String = "",
    val type: String = "string",
    val label: String = "",
    val description: String = "",
    val group: String = "custom",
    val groupTitle: String = "",
    val options: List<String> = emptyList(),
    val minValue: Int? = null,
    val maxValue: Int? = null,
    val restartRequired: Boolean = true,
)

data class ServerIconInfo(
    val present: Boolean = false,
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val sha256: String = "",
    val dataUrl: String = "",
)

data class ServerConfigInfo(
    val instanceId: String = "",
    val serverDir: String = "",
    val running: Boolean = false,
    val serverPort: Int = 25565,
    val rconPort: Int = 25575,
    val properties: Map<String, String> = emptyMap(),
    val entries: List<ServerConfigEntryInfo> = emptyList(),
    val icon: ServerIconInfo = ServerIconInfo(),
)

data class ServerConfigSaveResult(
    val status: String = "",
    val restartRequired: Boolean = false,
    val restarting: Boolean = false,
    val changedKeys: List<String> = emptyList(),
    val config: ServerConfigInfo = ServerConfigInfo(),
)

/** 解析服务器管理相关 JSON。 */
object ServerModels {
    fun parseInstance(obj: JsonObject): ServerInstanceInfo {
        val state = obj.objOrNull("state") ?: obj
        return ServerInstanceInfo(
            id = obj.str("id").ifBlank { state.str("id") },
            name = obj.str("name").ifBlank { obj.str("id") },
            phase = obj.str("phase").ifBlank { state.str("phase") }.ifBlank { "NOT_CONFIGURED" },
            paperVersion = obj.str("paperVersion").ifBlank { state.str("paperVersion") },
            paperBuild = obj.intOrNull("paperBuild") ?: state.intOrNull("paperBuild"),
            serverDir = obj.str("serverDir").ifBlank { state.str("serverDir") },
            serverRunning = obj.boolOr("serverRunning", state.boolOr("serverRunning", false)),
            rconConnected = obj.boolOr("rconConnected", state.boolOr("rconConnected", false)),
            agentConnected = obj.boolOr("agentConnected", state.boolOr("agentConnected", false)),
            agentId = obj.str("agentId").ifBlank { state.str("agentId") },
            serverPort = obj.intOr("serverPort", state.intOr("serverPort", 25565)),
            rconPort = obj.intOr("rconPort", state.intOr("rconPort", 25575)),
            memoryMb = obj.intOr("memoryMb", state.intOr("memoryMb", 2048)),
            autoStart = obj.boolOr("autoStart", state.boolOr("autoStart", true)),
            lastError = obj.text("lastError") ?: state.text("lastError"),
            activeJob = SetupModels.parseJob(obj["activeJob"] ?: obj["job"] ?: state["activeJob"] ?: state["job"]),
            eulaAcceptedAt = obj.longOrNull("eulaAcceptedAt") ?: state.longOrNull("eulaAcceptedAt"),
            javaPath = obj.str("javaPath").ifBlank { state.str("javaPath") },
            managedJava = obj.boolOr("managedJava", false),
            jvmFlags = obj.strList("jvmFlags").ifEmpty { state.strList("jvmFlags") },
            createdAt = obj.longOr("createdAt", state.longOr("createdAt", 0L)),
            updatedAt = obj.longOr("updatedAt", state.longOr("updatedAt", 0L)),
            default = obj.boolOr("default", false),
            enabled = obj.boolOr("enabled", true),
        )
    }

    fun parseInstances(element: JsonElement): ServerInstancesPayload {
        val root = element as? JsonObject ?: return ServerInstancesPayload()
        val list = when (element) {
            is JsonArray -> element
            else -> root.arr("items")
        }
        return ServerInstancesPayload(
            items = list.mapNotNull { (it as? JsonObject)?.let(::parseInstance) }.filter { it.id.isNotBlank() },
            defaultInstanceId = root.str("defaultInstanceId"),
            enabled = root.boolOr("enabled", false),
            javaRuntimes = SetupModels.parseRuntimes(root["javaRuntimes"]),
        )
    }

    fun parseCommandResult(element: JsonElement): ServerCommandResult {
        val obj = element as? JsonObject ?: return ServerCommandResult()
        return ServerCommandResult(
            command = obj.str("command"),
            output = obj.str("output"),
            transport = obj.str("transport"),
            ok = obj.boolOr("ok", true),
        )
    }

    fun parsePlayers(element: JsonElement): ServerPlayersInfo {
        val obj = element as? JsonObject ?: return ServerPlayersInfo()
        return ServerPlayersInfo(
            players = obj.strList("players"),
            count = obj.intOr("count", 0),
            max = obj.intOr("max", 0),
            raw = obj.str("raw"),
            available = obj.boolOr("available", false),
        )
    }

    fun parseOperation(element: JsonElement): ServerOperationInfo {
        val obj = element as? JsonObject ?: return ServerOperationInfo()
        return ServerOperationInfo(
            status = obj.str("status"),
            message = obj.str("message"),
            jobId = obj.text("jobId"),
        )
    }

    fun parseServerConfig(element: JsonElement): ServerConfigInfo {
        val obj = element as? JsonObject ?: return ServerConfigInfo()
        val propertiesObj = obj["properties"] as? JsonObject
        val properties = propertiesObj?.entries?.associate { (key, value) ->
            key to ((value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: value.toString())
        } ?: emptyMap()
        val entries = obj.arr("entries").mapNotNull { item ->
            val entry = item as? JsonObject ?: return@mapNotNull null
            ServerConfigEntryInfo(
                key = entry.str("key"),
                value = entry.str("value"),
                type = entry.str("type").ifBlank { "string" },
                label = entry.str("label").ifBlank { entry.str("key") },
                description = entry.str("description"),
                group = entry.str("group").ifBlank { "custom" },
                groupTitle = entry.str("groupTitle"),
                options = entry.strList("options"),
                minValue = entry.intOrNull("minValue"),
                maxValue = entry.intOrNull("maxValue"),
                restartRequired = entry.boolOr("restartRequired", true),
            )
        }
        val iconObj = obj.objOrNull("icon")
        val icon = ServerIconInfo(
            present = iconObj?.boolOr("present", false) ?: false,
            sizeBytes = iconObj?.longOr("sizeBytes", 0L) ?: 0L,
            width = iconObj?.intOr("width", 0) ?: 0,
            height = iconObj?.intOr("height", 0) ?: 0,
            sha256 = iconObj?.str("sha256").orEmpty(),
            dataUrl = iconObj?.str("dataUrl").orEmpty(),
        )
        return ServerConfigInfo(
            instanceId = obj.str("instanceId"),
            serverDir = obj.str("serverDir"),
            running = obj.boolOr("running", false),
            serverPort = obj.intOr("serverPort", 25565),
            rconPort = obj.intOr("rconPort", 25575),
            properties = properties,
            entries = entries,
            icon = icon,
        )
    }

    fun parseConfigUpdate(element: JsonElement): ServerConfigSaveResult {
        val obj = element as? JsonObject ?: return ServerConfigSaveResult()
        return ServerConfigSaveResult(
            status = obj.str("status"),
            restartRequired = obj.boolOr("restartRequired", false),
            restarting = obj.boolOr("restarting", false),
            changedKeys = obj.strList("changedKeys"),
            config = parseServerConfig(obj["config"] ?: JsonObject(emptyMap())),
        )
    }

    fun parseJavaRuntimes(element: JsonElement): List<JavaRuntime> {
        val root = element as? JsonObject
        val array = when (element) {
            is JsonArray -> element
            else -> (root?.arr("runtimes") ?: root?.arr("items") ?: JsonArray(emptyList()))
        }
        return array.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            JavaRuntime(
                path = item.str("path"),
                version = item.text("version") ?: item.str("major"),
                majorVersion = item.intOr("majorVersion", 0),
                vendor = item.str("vendor"),
                managed = item.boolOr("managed", false),
            )
        }
    }
}
