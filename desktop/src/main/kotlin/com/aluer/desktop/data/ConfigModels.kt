package com.aluer.desktop.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** 单个配置字段（设置中心动态表单）。 */
data class ConfigFieldInfo(
    val path: String = "",
    val yamlPath: String = "",
    val label: String = "",
    val group: String = "",
    val subgroup: String = "",
    val type: String = "string",
    val value: JsonElement? = null,
    val configured: Boolean = false,
    val secret: Boolean = false,
    val restartRequired: Boolean = false,
    val options: List<String> = emptyList(),
    val description: String = "",
    val envAliases: List<String> = emptyList(),
)

data class ConfigGroupInfo(
    val key: String = "",
    val title: String = "",
    val description: String = "",
    val fields: List<ConfigFieldInfo> = emptyList(),
)

data class ConfigSnapshot(
    val dataDir: String = "",
    val configFile: String = "",
    val groups: List<ConfigGroupInfo> = emptyList(),
    val restartRequiredKeys: List<String> = emptyList(),
)

data class ConfigUpdateResult(
    val status: String = "",
    val applied: List<String> = emptyList(),
    val restartRequired: List<String> = emptyList(),
    val snapshot: ConfigSnapshot = ConfigSnapshot(),
)

object ConfigModels {
    fun parseField(obj: JsonObject): ConfigFieldInfo {
        val rawValue = obj["value"]
        val value = if (rawValue == null || rawValue is JsonNull) null else rawValue
        return ConfigFieldInfo(
            path = obj.str("path"),
            yamlPath = obj.str("yamlPath").ifBlank { obj.str("path") },
            label = obj.strOr("label", obj.str("path")),
            group = obj.str("group"),
            subgroup = obj.str("subgroup"),
            type = obj.strOr("type", "string"),
            value = value,
            configured = obj.boolOr("configured", false),
            secret = obj.boolOr("secret", false),
            restartRequired = obj.boolOr("restartRequired", false),
            options = obj.strList("options"),
            description = obj.str("description"),
            envAliases = obj.strList("envAliases"),
        )
    }

    fun parseSnapshot(element: JsonElement): ConfigSnapshot {
        val root = element as? JsonObject ?: return ConfigSnapshot()
        val groups = root.arr("groups").mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            ConfigGroupInfo(
                key = obj.str("key"),
                title = obj.strOr("title", obj.str("key")),
                description = obj.str("description"),
                fields = obj.arr("fields").mapNotNull { (it as? JsonObject)?.let(::parseField) },
            )
        }
        return ConfigSnapshot(
            dataDir = root.str("dataDir"),
            configFile = root.str("configFile"),
            groups = groups,
            restartRequiredKeys = root.strList("restartRequiredKeys"),
        )
    }

    fun parseUpdateResult(element: JsonElement): ConfigUpdateResult {
        val root = element as? JsonObject ?: return ConfigUpdateResult()
        return ConfigUpdateResult(
            status = root.str("status"),
            applied = root.strList("applied"),
            restartRequired = root.strList("restartRequired"),
            snapshot = root.objOrNull("snapshot")?.let { parseSnapshot(it) } ?: ConfigSnapshot(),
        )
    }
}
