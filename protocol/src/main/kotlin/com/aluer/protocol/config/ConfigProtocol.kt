package com.aluer.protocol.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** 单个配置字段的元数据与当前值（密钥字段不返回明文）。 */
@Serializable
data class ConfigFieldDto(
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

@Serializable
data class ConfigGroupDto(
    val key: String = "",
    val title: String = "",
    val description: String = "",
    val fields: List<ConfigFieldDto> = emptyList(),
)

@Serializable
data class ConfigSnapshotDto(
    val dataDir: String = "",
    val configFile: String = "",
    val groups: List<ConfigGroupDto> = emptyList(),
    val restartRequiredKeys: List<String> = emptyList(),
)

@Serializable
data class ConfigUpdateResponseDto(
    val status: String = "saved",
    val applied: List<String> = emptyList(),
    val restartRequired: List<String> = emptyList(),
    val snapshot: ConfigSnapshotDto = ConfigSnapshotDto(),
)
