package com.aluer.protocol.env

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Environment Profile 与通用 Map/List 结构之间的双向映射。
 *
 * WHY：YAML 解析器（env-manager 中的 SnakeYAML）产出的是 `Map<Any, Any>`，而 kotlinx.serialization
 * 只接受 [JsonElement]。把「任意 Map/List 标量 -> JsonElement」与反向转换放在 protocol 模块，
 * 可以让协议模块本身不依赖 SnakeYAML，同时为 YAML 编解码、配置迁移与测试提供统一入口。
 *
 * 关键约定：
 * 1. Map 的 key 一律通过 `toString()` 转成字符串——SnakeYAML 会把形如 `1:` 或 `true:` 的键
 *    解析成数字/布尔值，不转字符串会导致 JsonObject 构建失败；
 * 2. 值为 null 的 Map 条目与 List 元素会被丢弃——YAML 中 `description:` 这样的空值会被解析为
 *    null，而 Profile 字段均为非空类型，丢弃后回退到模型默认值，比让整个 Profile 解析失败更符合
 *    「配置可渐进填写」的预期；
 * 3. 已存在的 [JsonElement] 直接透传，避免重复包装。
 */
object EnvironmentProfileMapping {

    /**
     * 把任意 YAML/Map 风格的值递归转换为 [JsonElement]。
     *
     * WHY：处理 SnakeYAML 可能产出的各种 Kotlin/Java 类型（Map、Iterable、Array、Number、
     * Boolean、String、null，以及 Representer 产生的 JsonElement），保证转换结果可交给
     * kotlinx.serialization 解码。
     */
    fun mapToJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Map<*, *> -> {
            // LinkedHashMap 保留原始键顺序，方便导出的 YAML/JSON 与输入顺序一致；
            // 值为 null 的条目直接跳过，让模型默认值生效。
            val result = LinkedHashMap<String, JsonElement>()
            for ((key, entryValue) in value) {
                if (key == null || entryValue == null) continue
                result[key.toString()] = mapToJsonElement(entryValue)
            }
            JsonObject(result)
        }
        // Iterable 与 Array 统一转成 JsonArray；过滤 null 元素以避免非空 List 字段解码失败。
        is Iterable<*> -> JsonArray(value.filterNotNull().map { mapToJsonElement(it) })
        is Array<*> -> JsonArray(value.filterNotNull().map { mapToJsonElement(it) })
        is Boolean -> JsonPrimitive(value)
        is Number -> {
            // JSON 规范不允许 NaN/Infinity，遇到时降级为字符串，避免构造 JsonPrimitive 抛异常。
            val isFinite = when (value) {
                is Double -> value.isFinite()
                is Float -> value.isFinite()
                else -> true
            }
            if (isFinite) JsonPrimitive(value) else JsonPrimitive(value.toString())
        }
        is CharSequence -> JsonPrimitive(value.toString())
        is Char -> JsonPrimitive(value.toString())
        is Enum<*> -> JsonPrimitive(value.name)
        // 其他类型（如 SnakeYAML 解析出的日期对象）安全降级为字符串，保证不丢配置也不崩溃。
        else -> JsonPrimitive(value.toString())
    }

    /**
     * 把 [JsonElement] 递归转换为普通 Kotlin 结构（LinkedHashMap / ArrayList / 标量 / null）。
     *
     * WHY：SnakeYAML 的 Representer 只认识普通 Map/List/标量，不识别 kotlinx 的 JsonElement；
     * 导出 YAML 前必须做这一步转换。字符串原语优先按 `isString` 判断，避免把内容为 "123"
     * 的字符串错误输出成数字。
     */
    fun jsonElementToValue(element: JsonElement): Any? = when (element) {
        is JsonObject -> {
            val result = LinkedHashMap<String, Any?>()
            for ((key, value) in element) {
                val converted = jsonElementToValue(value)
                if (converted != null) result[key] = converted
            }
            result
        }
        is JsonArray -> element.mapNotNull { jsonElementToValue(it) }
        is JsonNull -> null
        is JsonPrimitive -> {
            // 先判断是否为字符串原语：字符串 "123"/"true" 不应被转成数字/布尔。
            if (element.isString) {
                element.content
            } else {
                val content = element.content
                when {
                    content.toBooleanStrictOrNull() != null -> content.toBooleanStrict()
                    content.toLongOrNull() != null -> content.toLong()
                    content.toDoubleOrNull() != null -> content.toDouble()
                    else -> content
                }
            }
        }
    }

    /** 从通用 Map 构造 Profile；Map key 会按字符串处理，空值字段回退默认值。 */
    fun decodeFromMap(map: Map<*, *>): EnvironmentProfile =
        EnvironmentProfileJson.decodeFromJsonElement(mapToJsonElement(map))

    /** 将 Profile 转为适合 YAML 序列化的普通 Map（键均为字符串，值为 Map/List/标量）。 */
    @Suppress("UNCHECKED_CAST")
    fun encodeToMap(profile: EnvironmentProfile): Map<String, Any?> {
        val element = EnvironmentProfileJson.encodeToJsonElement(profile)
        return jsonElementToValue(element) as Map<String, Any?>
    }
}
