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
    val platform: String = "PAPER",
    val gameVersion: String = "",
    val loaderVersion: String = "",
    val supportsRcon: Boolean = true,
    val supportsAgent: Boolean = true,
    val requiresEula: Boolean = true,
    val configFormat: String = "properties",
    val addonKind: String = "plugin",
    val addonDirectory: String = "plugins",
    val proxy: Boolean = false,
    val edition: String = "JAVA",
    val bedrockTarget: String = "",
    val capabilities: DeploymentCapabilities? = null,
    val runtimeKind: String = "",
    val runtimeSource: String = "",
    val runtimeVersion: String = "",
    val runtimePath: String = "",
    val maintenanceStatus: String = "ACTIVE",
    val extraPort: Int? = null,
) {
    val isReady: Boolean get() = phase.equals("READY", ignoreCase = true)
    val isStopped: Boolean get() = phase.equals("STOPPED", ignoreCase = true)
    val isFailed: Boolean get() = phase.equals("FAILED", ignoreCase = true)
    val isBusy: Boolean get() = activeJob?.status.equals("RUNNING", ignoreCase = true)
    val isRunning: Boolean get() = serverRunning
    val isBedrock: Boolean get() = edition.equals("BEDROCK", ignoreCase = true)
    val isInitialized: Boolean get() = if (isBedrock) {
        phase.isNotBlank() && phase !in setOf("NOT_CONFIGURED", "INSTALLING", "DOWNLOADING", "FAILED")
    } else {
        eulaAcceptedAt != null && phase !in setOf("NOT_CONFIGURED", "DOWNLOADING", "EULA_PENDING")
    }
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

data class ServerAddonInfo(
    val fileName: String = "",
    val name: String = "",
    val version: String = "",
    val description: String = "",
    val authors: List<String> = emptyList(),
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val enabled: Boolean = true,
    val managed: Boolean = false,
    val protected: Boolean = false,
    val isMod: Boolean = false,
    val modifiedAt: Long = 0L,
    val loader: String = "",
)

data class ServerAddonsInfo(
    val instanceId: String = "",
    val platform: String = "PAPER",
    val kind: String = "plugin",
    val directory: String = "plugins",
    val disabledDirectory: String = "plugins-disabled",
    val maxUploadBytes: Long = 104857600L,
    val running: Boolean = false,
    val items: List<ServerAddonInfo> = emptyList(),
)

data class ServerAddonSaveResult(
    val status: String = "",
    val message: String = "",
    val restartRequired: Boolean = false,
    val restarting: Boolean = false,
    val changedFiles: List<String> = emptyList(),
    val addons: ServerAddonsInfo = ServerAddonsInfo(),
)

data class ServerPlatformOption(
    val id: String = "",
    val displayName: String = "",
    val description: String = "",
    val supportsRcon: Boolean = true,
    val supportsAgent: Boolean = true,
    val agentKind: String? = null,
    val requiresEula: Boolean = true,
    val addonKind: String = "plugin",
    val addonDirectory: String = "plugins",
    val configFormat: String = "properties",
    val proxy: Boolean = false,
    val supportsGeyser: Boolean = true,
    val supportsFloodgate: Boolean = true,
)

/** 实例 Geyser/Floodgate 状态与自动配置摘要。 */
data class ServerGeyserInfo(
    val instanceId: String = "",
    val platform: String = "",
    val gameVersion: String = "",
    val supported: Boolean = false,
    val unsupportedReason: String? = null,
    val geyserAvailable: Boolean = false,
    val geyserUnavailableReason: String? = null,
    val geyserInstalled: Boolean = false,
    val geyserVersion: String = "",
    val geyserFile: String = "",
    val floodgateSupported: Boolean = false,
    val floodgateAvailable: Boolean = false,
    val floodgateUnavailableReason: String? = null,
    val floodgateInstalled: Boolean = false,
    val floodgateVersion: String = "",
    val floodgateFile: String = "",
    val fabricApiRequired: Boolean = false,
    val fabricApiInstalled: Boolean = false,
    val bedrockPort: Int = 19132,
    val javaPort: Int = 0,
    val authType: String = "",
    val configPath: String = "",
    val floodgateConfigPath: String = "",
    val serverRunning: Boolean = false,
    val restartRequired: Boolean = false,
    val warnings: List<String> = emptyList(),
    val installing: Boolean = false,
    val installProgressPercent: Int = 0,
    val installMessage: String = "",
    val installError: String? = null,
    val installLogs: List<String> = emptyList(),
)

data class ServerGeyserOperation(
    val status: String = "",
    val message: String = "",
    val geyser: ServerGeyserInfo? = null,
)

data class PlatformVersionOption(
    val version: String = "",
    val recommended: Boolean = false,
    val prerelease: Boolean = false,
    val javaMinimum: Int? = null,
    val supportStatus: String? = null,
)

data class PlatformVersionCatalog(
    val platform: String = "",
    val versions: List<PlatformVersionOption> = emptyList(),
    val recommendedVersion: String? = null,
)

data class PlatformLoaderOption(
    val id: String = "",
    val version: String = "",
    val channel: String = "STABLE",
    val time: String? = null,
    val name: String = "",
    val sha256: String = "",
    val recommended: Boolean = false,
)

data class PlatformLoaderCatalog(
    val platform: String = "",
    val gameVersion: String = "",
    val javaMinimum: Int? = null,
    val recommendedLoaderVersion: String? = null,
    val recommendedJvmFlags: List<String> = emptyList(),
    val loaders: List<PlatformLoaderOption> = emptyList(),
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
            platform = obj.str("platform").ifBlank { "PAPER" },
            gameVersion = obj.str("gameVersion").ifBlank { obj.str("paperVersion") },
            loaderVersion = obj.str("loaderVersion"),
            supportsRcon = obj.boolOr("supportsRcon", true),
            supportsAgent = obj.boolOr("supportsAgent", true),
            requiresEula = obj.boolOr("requiresEula", true),
            configFormat = obj.str("configFormat").ifBlank { "properties" },
            addonKind = obj.str("addonKind").ifBlank { "plugin" },
            addonDirectory = obj.str("addonDirectory").ifBlank { "plugins" },
            proxy = obj.boolOr("proxy", false),
            edition = obj.str("edition").ifBlank { state.str("edition") }.ifBlank { "JAVA" },
            bedrockTarget = obj.str("bedrockTarget").ifBlank { state.str("bedrockTarget") },
            capabilities = (obj["capabilities"] ?: state["capabilities"])?.let(DeploymentModels::parseCapabilities),
            runtimeKind = obj.str("runtimeKind").ifBlank { state.str("runtimeKind") },
            runtimeSource = obj.str("runtimeSource").ifBlank { state.str("runtimeSource") },
            runtimeVersion = obj.str("runtimeVersion").ifBlank { state.str("runtimeVersion") },
            runtimePath = obj.str("runtimePath").ifBlank { state.str("runtimePath") },
            maintenanceStatus = obj.str("maintenanceStatus").ifBlank { "ACTIVE" },
            extraPort = obj.intOrNull("extraPort") ?: state.intOrNull("extraPort"),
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

    fun parseAddons(element: JsonElement): ServerAddonsInfo {
        val obj = element as? JsonObject ?: return ServerAddonsInfo()
        val items = obj.arr("items").mapNotNull { item ->
            val a = item as? JsonObject ?: return@mapNotNull null
            val meta = a.objOrNull("metadata")
            ServerAddonInfo(
                fileName = a.str("fileName"),
                name = a.str("name").ifBlank { a.str("fileName").removeSuffix(".jar") },
                version = a.str("version"),
                description = a.str("description"),
                authors = a.strList("authors"),
                sizeBytes = a.longOr("sizeBytes", 0L),
                sha256 = a.str("sha256"),
                enabled = a.boolOr("enabled", true),
                managed = a.boolOr("managed", false),
                protected = a.boolOr("protected", false),
                isMod = a.boolOr("isMod", false),
                modifiedAt = a.longOr("modifiedAt", 0L),
                loader = meta?.str("loader").orEmpty(),
            )
        }
        return ServerAddonsInfo(
            instanceId = obj.str("instanceId"),
            platform = obj.str("platform").ifBlank { "PAPER" },
            kind = obj.str("kind").ifBlank { "plugin" },
            directory = obj.str("directory").ifBlank { "plugins" },
            disabledDirectory = obj.str("disabledDirectory").ifBlank { "plugins-disabled" },
            maxUploadBytes = obj.longOr("maxUploadBytes", 104857600L),
            running = obj.boolOr("running", false),
            items = items,
        )
    }

    fun parseAddonOperation(element: JsonElement): ServerAddonSaveResult {
        val obj = element as? JsonObject ?: return ServerAddonSaveResult()
        return ServerAddonSaveResult(
            status = obj.str("status"),
            message = obj.str("message"),
            restartRequired = obj.boolOr("restartRequired", false),
            restarting = obj.boolOr("restarting", false),
            changedFiles = obj.strList("changedFiles"),
            addons = parseAddons(obj["addons"] ?: JsonObject(emptyMap())),
        )
    }

    fun parsePlatforms(element: JsonElement): List<ServerPlatformOption> {
        val root = element as? JsonObject ?: return emptyList()
        return root.arr("items").mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            ServerPlatformOption(
                id = obj.str("id"),
                displayName = obj.str("displayName"),
                description = obj.str("description"),
                supportsRcon = obj.boolOr("supportsRcon", true),
                supportsAgent = obj.boolOr("supportsAgent", true),
                agentKind = obj.text("agentKind"),
                requiresEula = obj.boolOr("requiresEula", true),
                addonKind = obj.str("addonKind").ifBlank { "plugin" },
                addonDirectory = obj.str("addonDirectory").ifBlank { "plugins" },
                configFormat = obj.str("configFormat").ifBlank { "properties" },
                proxy = obj.boolOr("proxy", false),
                supportsGeyser = obj.boolOr("supportsGeyser", obj.str("id") != "FORGE"),
                supportsFloodgate = obj.boolOr("supportsFloodgate", obj.str("id") != "FORGE"),
            )
        }
    }

    fun parseGeyserStatus(element: JsonElement): ServerGeyserInfo {
        val obj = element as? JsonObject ?: return ServerGeyserInfo()
        return ServerGeyserInfo(
            instanceId = obj.str("instanceId"),
            platform = obj.str("platform"),
            gameVersion = obj.str("gameVersion"),
            supported = obj.boolOr("supported", false),
            unsupportedReason = obj.text("unsupportedReason"),
            geyserAvailable = obj.boolOr("geyserAvailable", false),
            geyserUnavailableReason = obj.text("geyserUnavailableReason"),
            geyserInstalled = obj.boolOr("geyserInstalled", false),
            geyserVersion = obj.str("geyserVersion"),
            geyserFile = obj.str("geyserFile"),
            floodgateSupported = obj.boolOr("floodgateSupported", false),
            floodgateAvailable = obj.boolOr("floodgateAvailable", false),
            floodgateUnavailableReason = obj.text("floodgateUnavailableReason"),
            floodgateInstalled = obj.boolOr("floodgateInstalled", false),
            floodgateVersion = obj.str("floodgateVersion"),
            floodgateFile = obj.str("floodgateFile"),
            fabricApiRequired = obj.boolOr("fabricApiRequired", false),
            fabricApiInstalled = obj.boolOr("fabricApiInstalled", false),
            bedrockPort = obj.intOr("bedrockPort", 19132),
            javaPort = obj.intOr("javaPort", 0),
            authType = obj.str("authType"),
            configPath = obj.str("configPath"),
            floodgateConfigPath = obj.str("floodgateConfigPath"),
            serverRunning = obj.boolOr("serverRunning", false),
            restartRequired = obj.boolOr("restartRequired", false),
            warnings = obj.strList("warnings"),
            installing = obj.boolOr("installing", false),
            installProgressPercent = obj.intOr("installProgressPercent", 0),
            installMessage = obj.str("installMessage"),
            installError = obj.text("installError"),
            installLogs = obj.strList("installLogs"),
        )
    }

    fun parseGeyserOperation(element: JsonElement): ServerGeyserOperation {
        val obj = element as? JsonObject ?: return ServerGeyserOperation()
        return ServerGeyserOperation(
            status = obj.str("status"),
            message = obj.str("message"),
            geyser = obj["geyser"]?.let { parseGeyserStatus(it) },
        )
    }

    fun parsePlatformVersions(element: JsonElement): PlatformVersionCatalog {
        val obj = element as? JsonObject ?: return PlatformVersionCatalog()
        return PlatformVersionCatalog(
            platform = obj.str("platform"),
            recommendedVersion = obj.text("recommendedVersion"),
            versions = obj.arr("versions").mapNotNull { item ->
                val v = item as? JsonObject ?: return@mapNotNull null
                PlatformVersionOption(
                    version = v.str("version"),
                    recommended = v.boolOr("recommended", false),
                    prerelease = v.boolOr("prerelease", false),
                    javaMinimum = v.intOrNull("javaMinimum"),
                    supportStatus = v.text("supportStatus"),
                )
            }.filter { it.version.isNotBlank() },
        )
    }

    fun parsePlatformLoaders(element: JsonElement): PlatformLoaderCatalog {
        val obj = element as? JsonObject ?: return PlatformLoaderCatalog()
        return PlatformLoaderCatalog(
            platform = obj.str("platform"),
            gameVersion = obj.str("gameVersion"),
            javaMinimum = obj.intOrNull("javaMinimum"),
            recommendedLoaderVersion = obj.text("recommendedLoaderVersion"),
            recommendedJvmFlags = obj.strList("recommendedJvmFlags"),
            loaders = obj.arr("loaders").mapNotNull { item ->
                val l = item as? JsonObject ?: return@mapNotNull null
                PlatformLoaderOption(
                    id = l.str("id"),
                    version = l.str("version"),
                    channel = l.str("channel").ifBlank { "STABLE" },
                    time = l.text("time"),
                    name = l.str("name"),
                    sha256 = l.str("sha256"),
                    recommended = l.boolOr("recommended", false),
                )
            }.filter { it.id.isNotBlank() },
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
