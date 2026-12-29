package com.aluer.server.setup

import com.aluer.config.AluerConfigService
import com.aluer.protocol.config.ConfigFieldDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption

/**
 * 与桌面端/Web 设置页面等价的“全量配置中心” Spring Shell 命令。
 *
 * <p>直接调用 [AluerConfigService]：修改会持久化到 `<数据目录>/config/aluer.yml`（0600）
 * 并尽可能实时应用；需要重启的配置项在返回中标记。密钥字段只显示是否已配置，不回显明文。</p>
 */
@ShellComponent
class ConfigShellCommands(
    private val configService: AluerConfigService,
) {
    private val json = Json { ignoreUnknownKeys = true }

    @ShellMethod(key = ["config list"], value = "列出全部配置项及当前值（可按分组与关键字过滤）")
    fun list(
        @ShellOption(defaultValue = "", help = "分组 key 过滤（留空显示全部）") group: String = "",
        @ShellOption(defaultValue = "", help = "路径/名称/说明关键字过滤") search: String = "",
    ): String = runCatching {
        val snapshot = configService.snapshot()
        val needle = search.trim().lowercase()
        val filteredGroups = snapshot.groups.mapNotNull { g ->
            if (group.isNotBlank() && !g.key.contains(group.trim(), ignoreCase = true)) return@mapNotNull null
            val fields = g.fields.filter { field ->
                needle.isEmpty() ||
                    field.path.lowercase().contains(needle) ||
                    field.label.lowercase().contains(needle) ||
                    field.description.lowercase().contains(needle)
            }
            if (fields.isEmpty() && needle.isNotEmpty()) null else g.copy(fields = fields)
        }
        buildString {
            appendLine("数据目录: ${snapshot.dataDir}")
            appendLine("配置文件: ${snapshot.configFile}")
            filteredGroups.forEach { g ->
                appendLine()
                appendLine("## ${g.key} · ${g.title}${if (g.description.isNotBlank()) " — ${g.description}" else ""}")
                g.fields.forEach { field ->
                    val value = if (field.secret) {
                        if (field.configured) "******（已配置）" else "（未配置）"
                    } else {
                        displayValue(field.value)
                    }
                    val flags = buildList {
                        if (field.restartRequired) add("需重启")
                        if (field.type != "string") add(field.type)
                    }
                    appendLine("  ${field.path} = $value${if (flags.isEmpty()) "" else "  [" + flags.joinToString(", ") + "]"}")
                }
            }
        }.trimEnd()
    }.getOrElse { "读取配置失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["config get"], value = "查看单个配置项详情")
    fun get(@ShellOption(help = "配置路径，如 serverguard.monitor.cpuThreshold") path: String): String = runCatching {
        val snapshot = configService.snapshot()
        val field = snapshot.groups.flatMap { it.fields }.firstOrNull { it.path == path || it.yamlPath == path }
            ?: return@runCatching "未知配置项: $path（可运行 `config list` 查看全部路径）"
        buildString {
            appendLine("路径: ${field.path}")
            appendLine("YAML: ${field.yamlPath}")
            appendLine("名称: ${field.label}")
            appendLine("类型: ${field.type}${if (field.restartRequired) "（需重启）" else ""}")
            if (field.description.isNotBlank()) appendLine("说明: ${field.description}")
            if (field.options.isNotEmpty()) appendLine("可选值: ${field.options.joinToString(" / ")}")
            if (field.secret) {
                appendLine("当前值: ${if (field.configured) "******（已配置）" else "（未配置）"}")
            } else {
                appendLine("当前值: ${displayValue(field.value)}")
            }
            if (field.envAliases.isNotEmpty()) appendLine("环境变量别名: ${field.envAliases.joinToString(", ")}")
        }.trimEnd()
    }.getOrElse { "读取配置项失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["config set"], value = "修改并保存单个配置项（例如 config set serverguard.monitor.cpuThreshold 90）")
    fun set(
        @ShellOption(help = "配置路径") path: String,
        @ShellOption(help = "新值（列表/对象请使用 JSON 数组/对象）") value: String,
    ): String = runCatching {
        val snapshot = configService.snapshot()
        val field = snapshot.groups.flatMap { it.fields }.firstOrNull { it.path == path || it.yamlPath == path }
            ?: return@runCatching "未知配置项: $path（可运行 `config list` 查看全部路径）"
        val element = toElement(field, value)
        val response = configService.update(
            buildJsonObject {
                put(
                    "changes",
                    buildJsonObject {
                        put(field.path, element)
                    },
                )
            },
        )
        buildString {
            appendLine("已保存 ${field.path} → ${if (field.secret) "******" else displayValue(element)}")
            if (response.applied.isNotEmpty()) appendLine("已实时生效: ${response.applied.joinToString(", ")}")
            if (response.restartRequired.isNotEmpty()) {
                appendLine("需要重启后生效: ${response.restartRequired.joinToString(", ")}")
            }
        }.trimEnd()
    }.getOrElse { "保存配置失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["config apply"], value = "批量应用配置 JSON（扁平路径或嵌套配置树，如 {\"serverguard.monitor.cpuThreshold\": 90}）")
    fun apply(@ShellOption(help = "JSON 配置对象") rawJson: String): String = runCatching {
        val body = json.parseToJsonElement(rawJson)
        if (body !is kotlinx.serialization.json.JsonObject) {
            return@runCatching "参数必须为 JSON 对象"
        }
        val response = configService.update(body)
        buildString {
            appendLine("配置已保存")
            if (response.applied.isNotEmpty()) appendLine("已实时生效: ${response.applied.joinToString(", ")}")
            if (response.restartRequired.isNotEmpty()) {
                appendLine("需要重启后生效: ${response.restartRequired.joinToString(", ")}")
            }
        }.trimEnd()
    }.getOrElse { "保存配置失败：${it.message ?: it.javaClass.simpleName}" }

    private fun toElement(field: ConfigFieldDto, raw: String): JsonElement = when (field.type) {
        "list", "map", "json" -> runCatching { json.parseToJsonElement(raw) }.getOrElse { JsonPrimitive(raw) }
        else -> JsonPrimitive(raw)
    }

    private fun displayValue(element: JsonElement?): String {
        if (element == null) return "null"
        return runCatching { element.jsonPrimitive.content }.getOrElse { element.toString() }
    }
}
