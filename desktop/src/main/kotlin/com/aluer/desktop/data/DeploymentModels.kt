package com.aluer.desktop.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class DeploymentCapabilities(
    val lifecycle: Boolean = true,
    val stdinConsole: Boolean = true,
    val logs: Boolean = true,
    val configEditing: Boolean = true,
    val networkProtection: Boolean = false,
    val rcon: Boolean = false,
    val agent: Boolean = false,
    val plugins: Boolean = false,
    val mods: Boolean = false,
    val versionSwitch: Boolean = false,
    val backup: Boolean = false,
    val gameplaySecurity: Boolean = false,
    val proxyBackends: Boolean = false,
    val geyser: Boolean = false,
    val eulaFile: Boolean = false,
    val pluginDirectory: String = "",
    val pluginExtensions: List<String> = emptyList(),
) {
    val addonsSupported: Boolean get() = plugins || mods

    fun summaryLabels(): List<String> = buildList {
        if (lifecycle) add("生命周期")
        if (stdinConsole) add("控制台")
        if (logs) add("日志")
        if (configEditing) add("配置")
        if (networkProtection) add("网络保护")
        if (rcon) add("RCON")
        if (agent) add("Agent")
        if (plugins) add("插件")
        if (mods) add("Mods")
        if (versionSwitch) add("版本切换")
        if (backup) add("备份")
        if (gameplaySecurity) add("游戏内防护")
        if (proxyBackends) add("代理后端")
        if (geyser) add("Geyser")
    }
}

data class DeploymentCompatibilityIssue(
    val severity: String = "",
    val code: String = "",
    val message: String = "",
)

data class DeploymentCompatibility(
    val status: String = "AVAILABLE",
    val summary: String = "",
    val os: String = "",
    val arch: String = "",
    val runtimeKind: String = "NONE",
    val runtimeMinVersion: String = "",
    val runtimeRequired: Boolean = false,
    val runtimeSources: List<String> = emptyList(),
    val issues: List<DeploymentCompatibilityIssue> = emptyList(),
) {
    val isIncompatible: Boolean get() = status.equals("INCOMPATIBLE", true)
    val needsRuntime: Boolean get() = status.equals("NEEDS_RUNTIME", true)
    val experimental: Boolean get() = status.equals("EXPERIMENTAL", true)
    val available: Boolean get() = status.equals("AVAILABLE", true)

    fun statusLabel(): String = when {
        isIncompatible -> "不兼容"
        needsRuntime -> "需准备运行时"
        experimental -> "实验性"
        else -> "可用"
    }

    fun severityKey(): String = when {
        isIncompatible -> "critical"
        needsRuntime -> "warning"
        experimental -> "warning"
        else -> "success"
    }
}

data class DeploymentTargetVersion(
    val version: String = "",
    val label: String = "",
    val note: String = "",
    val prerelease: Boolean = false,
    val recommended: Boolean = false,
)

data class DeploymentTarget(
    val id: String = "",
    val edition: String = "BEDROCK",
    val displayName: String = "",
    val description: String = "",
    val role: String = "SERVER",
    val maintenanceStatus: String = "ACTIVE",
    val compatibility: DeploymentCompatibility = DeploymentCompatibility(),
    val capabilities: DeploymentCapabilities = DeploymentCapabilities(),
    val versions: List<DeploymentTargetVersion> = emptyList(),
    val recommendedVersion: String = "",
    val requiresLicenseAcceptance: Boolean = false,
    val licenseTitle: String = "",
    val licenseSummary: String = "",
    val installHint: String = "",
    val notes: List<String> = emptyList(),
    val securityNotice: String = "",
) {
    val isEol: Boolean get() = maintenanceStatus.equals("EOL", true)
    val isProxy: Boolean get() = role.equals("PROXY", true)
}

data class DeploymentTargetsPayload(
    val edition: String = "BEDROCK",
    val os: String = "",
    val arch: String = "",
    val targets: List<DeploymentTarget> = emptyList(),
)

data class RuntimeCandidateInfo(
    val kind: String = "",
    val version: String = "",
    val path: String = "",
    val source: String = "SYSTEM",
    val managed: Boolean = false,
    val usable: Boolean = false,
    val summary: String = "",
    val issues: List<String> = emptyList(),
)

data class BuildDependencyInfo(
    val name: String = "",
    val required: Boolean = true,
    val found: Boolean = false,
    val hint: String = "",
    val version: String = "",
)

data class RuntimeRecipeInfo(
    val supported: Boolean = false,
    val label: String = "",
    val description: String = "",
    val version: String = "",
    val ready: Boolean = false,
    val unavailableReason: String = "",
    val dependencies: List<BuildDependencyInfo> = emptyList(),
)

data class DeploymentRuntimesPayload(
    val target: String = "",
    val runtimeKind: String = "",
    val runtimeStorePath: String = "",
    val defaultVersion: String = "",
    val system: List<RuntimeCandidateInfo> = emptyList(),
    val managed: List<RuntimeCandidateInfo> = emptyList(),
    val recipe: RuntimeRecipeInfo = RuntimeRecipeInfo(),
)

data class DeploymentTaskInfo(
    val id: String = "",
    val kind: String = "INSTALL",
    val target: String = "",
    val instanceId: String = "",
    val phase: String = "",
    val status: String = "RUNNING",
    val progressPercent: Int = 0,
    val message: String = "",
    val logs: List<String> = emptyList(),
    val error: String = "",
    val runtimePath: String = "",
    val runtimeVersion: String = "",
    val runtimeSource: String = "",
    val startedAt: Long = 0L,
    val finishedAt: Long? = null,
) {
    val running: Boolean get() = status.equals("RUNNING", true)
    val succeeded: Boolean get() = status.equals("SUCCEEDED", true)
    val failed: Boolean get() = status.equals("FAILED", true)
    val cancelled: Boolean get() = status.equals("CANCELLED", true)
    val terminal: Boolean get() = !running
}

data class BedrockDeployRequestInfo(
    val name: String = "",
    val id: String = "",
    val target: String = "",
    val version: String = "",
    val runtimeSource: String = "MANAGED",
    val runtimePath: String = "",
    val runtimeVersion: String = "",
    val serverPort: Int? = null,
    val extraPort: Int? = null,
    val rconPort: Int? = null,
    val memoryMb: Int? = null,
    val autoStart: Boolean = true,
    val acceptLicense: Boolean = false,
    val properties: Map<String, String> = emptyMap(),
)

object DeploymentModels {
    fun parseCapabilities(element: JsonElement?): DeploymentCapabilities {
        val obj = element as? JsonObject ?: return DeploymentCapabilities()
        return DeploymentCapabilities(
            lifecycle = obj.boolOr("lifecycle", true),
            stdinConsole = obj.boolOr("stdinConsole", true),
            logs = obj.boolOr("logs", true),
            configEditing = obj.boolOr("configEditing", true),
            networkProtection = obj.boolOr("networkProtection", false),
            rcon = obj.boolOr("rcon", false),
            agent = obj.boolOr("agent", false),
            plugins = obj.boolOr("plugins", false),
            mods = obj.boolOr("mods", false),
            versionSwitch = obj.boolOr("versionSwitch", false),
            backup = obj.boolOr("backup", false),
            gameplaySecurity = obj.boolOr("gameplaySecurity", false),
            proxyBackends = obj.boolOr("proxyBackends", false),
            geyser = obj.boolOr("geyser", false),
            eulaFile = obj.boolOr("eulaFile", false),
            pluginDirectory = obj.str("pluginDirectory"),
            pluginExtensions = obj.strList("pluginExtensions"),
        )
    }

    fun parseCompatibility(element: JsonElement?): DeploymentCompatibility {
        val obj = element as? JsonObject ?: return DeploymentCompatibility()
        val issues = obj.arr("issues").mapNotNull { (it as? JsonObject)?.let(::parseIssue) }
        return DeploymentCompatibility(
            status = obj.str("status").ifBlank { "AVAILABLE" },
            summary = obj.str("summary"),
            os = obj.str("os"),
            arch = obj.str("arch"),
            runtimeKind = obj.str("runtimeKind").ifBlank { "NONE" },
            runtimeMinVersion = obj.str("runtimeMinVersion"),
            runtimeRequired = obj.boolOr("runtimeRequired", false),
            runtimeSources = obj.strList("runtimeSources"),
            issues = issues,
        )
    }

    private fun parseIssue(obj: JsonObject): DeploymentCompatibilityIssue = DeploymentCompatibilityIssue(
        severity = obj.str("severity"),
        code = obj.str("code"),
        message = obj.str("message"),
    )

    fun parseTargets(element: JsonElement): DeploymentTargetsPayload {
        val root = element as? JsonObject ?: return DeploymentTargetsPayload()
        val items = root.arr("targets").mapNotNull { (it as? JsonObject)?.let(::parseTarget) }
        return DeploymentTargetsPayload(
            edition = root.str("edition").ifBlank { "BEDROCK" },
            os = root.str("os"),
            arch = root.str("arch"),
            targets = items,
        )
    }

    fun parseTarget(obj: JsonObject): DeploymentTarget = DeploymentTarget(
        id = obj.str("id"),
        edition = obj.str("edition").ifBlank { "BEDROCK" },
        displayName = obj.str("displayName").ifBlank { obj.str("id") },
        description = obj.str("description"),
        role = obj.str("role").ifBlank { "SERVER" },
        maintenanceStatus = obj.str("maintenanceStatus").ifBlank { "ACTIVE" },
        compatibility = parseCompatibility(obj["compatibility"]),
        capabilities = parseCapabilities(obj["capabilities"]),
        versions = obj.arr("versions").mapNotNull { (it as? JsonObject)?.let(::parseVersion) },
        recommendedVersion = obj.str("recommendedVersion"),
        requiresLicenseAcceptance = obj.boolOr("requiresLicenseAcceptance", false),
        licenseTitle = obj.str("licenseTitle"),
        licenseSummary = obj.str("licenseSummary"),
        installHint = obj.str("installHint"),
        notes = obj.strList("notes"),
        securityNotice = obj.str("securityNotice"),
    )

    private fun parseVersion(obj: JsonObject): DeploymentTargetVersion = DeploymentTargetVersion(
        version = obj.str("version"),
        label = obj.str("label").ifBlank { obj.str("version") },
        note = obj.str("note"),
        prerelease = obj.boolOr("prerelease", false),
        recommended = obj.boolOr("recommended", false),
    )

    fun parseRuntimes(element: JsonElement): DeploymentRuntimesPayload {
        val root = element as? JsonObject ?: return DeploymentRuntimesPayload()
        return DeploymentRuntimesPayload(
            target = root.str("target"),
            runtimeKind = root.str("runtimeKind"),
            runtimeStorePath = root.str("runtimeStorePath"),
            defaultVersion = root.str("defaultVersion"),
            system = root.arr("system").mapNotNull { (it as? JsonObject)?.let(::parseRuntime) },
            managed = root.arr("managed").mapNotNull { (it as? JsonObject)?.let(::parseRuntime) },
            recipe = parseRecipe(root["recipe"] as? JsonObject),
        )
    }

    fun parseRuntime(obj: JsonObject): RuntimeCandidateInfo = RuntimeCandidateInfo(
        kind = obj.str("kind"),
        version = obj.str("version"),
        path = obj.str("path"),
        source = obj.str("source").ifBlank { "SYSTEM" },
        managed = obj.boolOr("managed", false),
        usable = obj.boolOr("usable", false),
        summary = obj.str("summary"),
        issues = obj.strList("issues"),
    )

    private fun parseRecipe(obj: JsonObject?): RuntimeRecipeInfo {
        if (obj == null) return RuntimeRecipeInfo()
        return RuntimeRecipeInfo(
            supported = obj.boolOr("supported", false),
            label = obj.str("label"),
            description = obj.str("description"),
            version = obj.str("version"),
            ready = obj.boolOr("ready", false),
            unavailableReason = obj.str("unavailableReason"),
            dependencies = obj.arr("dependencies").mapNotNull { (it as? JsonObject)?.let(::parseDependency) },
        )
    }

    private fun parseDependency(obj: JsonObject): BuildDependencyInfo = BuildDependencyInfo(
        name = obj.str("name"),
        required = obj.boolOr("required", true),
        found = obj.boolOr("found", false),
        hint = obj.str("hint"),
        version = obj.str("version"),
    )

    fun parseTask(element: JsonElement?): DeploymentTaskInfo? {
        val obj = element as? JsonObject ?: return null
        return DeploymentTaskInfo(
            id = obj.str("id"),
            kind = obj.str("kind").ifBlank { "INSTALL" },
            target = obj.str("target"),
            instanceId = obj.str("instanceId"),
            phase = obj.str("phase"),
            status = obj.str("status").ifBlank { "RUNNING" },
            progressPercent = obj.intOr("progressPercent", 0),
            message = obj.str("message"),
            logs = obj.strList("logs"),
            error = obj.str("error"),
            runtimePath = obj.str("runtimePath"),
            runtimeVersion = obj.str("runtimeVersion"),
            runtimeSource = obj.str("runtimeSource"),
            startedAt = obj.longOr("startedAt", 0L),
            finishedAt = obj.longOrNull("finishedAt"),
        )
    }

    fun parseCapabilitiesList(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { it.compactText(80).takeIf { s -> s.isNotBlank() } }
    }
}
