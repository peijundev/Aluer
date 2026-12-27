package com.aluer.desktop.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * JSON 访问辅助函数。
 *
 * WHY：引擎接口存在两类形态——稳定字段（overview/server/metrics）与大量可插拔模块返回的
 * 松散 Map。桌面端如果为每个嵌套 Map 都写强类型 DTO，会在引擎新增字段时崩溃；
 * 这里统一提供“缺失即回退默认值”的读取方式，让 UI 对字段增删保持前向兼容。
 */

/** 将任意元素安全视为 JsonObject；非对象返回空对象，避免调用方到处判空。 */
fun JsonElement?.asObj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())

/** 将任意元素安全视为 JsonArray；非数组返回空数组。 */
fun JsonElement?.asArr(): JsonArray = this as? JsonArray ?: JsonArray(emptyList())

/** 读取嵌套对象；缺失或类型不符返回 null。 */
fun JsonObject.objOrNull(key: String): JsonObject? = this[key] as? JsonObject

/** 读取嵌套对象；缺失或类型不符返回空对象。 */
fun JsonObject.obj(key: String): JsonObject = this[key].asObj()

/** 读取嵌套数组；缺失或类型不符返回空数组。 */
fun JsonObject.arr(key: String): JsonArray = this[key].asArr()

/** 读取字符串字段；缺失、null 或空白时返回 default。 */
fun JsonObject.str(key: String): String = text(key) ?: ""

/** 读取可空字符串字段；JsonNull 视为 null。 */
fun JsonObject.text(key: String): String? = when (val value = this[key]) {
    null, is JsonNull -> null
    is JsonPrimitive -> value.content
    else -> value.toString()
}

/** 读取字符串字段，为空时使用默认值。 */
fun JsonObject.strOr(key: String, default: String): String = text(key)?.takeIf { it.isNotBlank() } ?: default

/** 读取布尔字段；兼容后端把布尔值写成字符串的情况。 */
fun JsonObject.boolOr(key: String, default: Boolean = false): Boolean = when (val value = this[key]) {
    null, is JsonNull -> default
    is JsonPrimitive -> value.booleanOrNull ?: when (value.content.trim().lowercase()) {
        "true", "1", "yes" -> true
        "false", "0", "no" -> false
        else -> default
    }
    else -> default
}

/** 读取整数字段；兼容数字与数字字符串。 */
fun JsonObject.intOr(key: String, default: Int = 0): Int = when (val value = this[key]) {
    null, is JsonNull -> default
    is JsonPrimitive -> value.intOrNull ?: value.doubleOrNull?.toInt() ?: value.content.trim().toIntOrNull() ?: default
    else -> default
}

/** 读取长整数字段；时间戳字段在后端为 epoch 毫秒。 */
fun JsonObject.longOr(key: String, default: Long = 0L): Long = when (val value = this[key]) {
    null, is JsonNull -> default
    is JsonPrimitive -> value.longOrNull ?: value.doubleOrNull?.toLong() ?: value.content.trim().toLongOrNull() ?: default
    else -> default
}

/** 读取浮点字段；后端 TPS/CPU 等指标为 JSON 数字。 */
fun JsonObject.doubleOr(key: String, default: Double = 0.0): Double = when (val value = this[key]) {
    null, is JsonNull -> default
    is JsonPrimitive -> value.doubleOrNull ?: value.content.trim().toDoubleOrNull() ?: default
    else -> default
}

/** 读取可空双精度字段，用于区分“未上报”与真实 0。 */
fun JsonObject.doubleOrNull(key: String): Double? = when (val value = this[key]) {
    null, is JsonNull -> null
    is JsonPrimitive -> value.doubleOrNull ?: value.content.trim().toDoubleOrNull()
    else -> null
}

/** 读取可空整数字段。 */
fun JsonObject.intOrNull(key: String): Int? = when (val value = this[key]) {
    null, is JsonNull -> null
    is JsonPrimitive -> value.intOrNull ?: value.doubleOrNull?.toInt() ?: value.content.trim().toIntOrNull()
    else -> null
}

/** 读取可空长整数字段。 */
fun JsonObject.longOrNull(key: String): Long? = when (val value = this[key]) {
    null, is JsonNull -> null
    is JsonPrimitive -> value.longOrNull ?: value.doubleOrNull?.toLong() ?: value.content.trim().toLongOrNull()
    else -> null
}

/** 读取字符串数组；忽略非字符串元素并转换为文本。 */
fun JsonObject.strList(key: String): List<String> = arr(key).mapNotNull { element ->
    when (element) {
        is JsonNull -> null
        is JsonPrimitive -> element.content
        else -> element.toString()
    }
}

/** 将任意元素转为适合表格展示的简短文本；对象/数组以紧凑 JSON 输出。 */
fun JsonElement.compactText(maxLength: Int = 240): String {
    val raw = when (this) {
        is JsonNull -> ""
        is JsonPrimitive -> content
        else -> toString()
    }
    return if (raw.length <= maxLength) raw else raw.take(maxLength - 1) + "…"
}

/**
 * 从 http 错误响应体中提取可读消息。
 *
 * 引擎统一返回 `{"status":"error","message":"..."}` 或 Spring 默认 `{"error":"..."}`；
 * 两者都读不到时回退原始文本截断，保证 UI 至少给出可诊断信息且不会把整页 HTML 塞进弹窗。
 */
fun extractErrorMessage(body: String?, fallback: String): String {
    if (body.isNullOrBlank()) return fallback
    val parsed = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) }.getOrNull()
    val obj = parsed as? JsonObject
    if (obj != null) {
        return obj.text("message")?.takeIf { it.isNotBlank() }
            ?: obj.text("error")?.takeIf { it.isNotBlank() }
            ?: obj.text("detail")?.takeIf { it.isNotBlank() }
            ?: fallback
    }
    // 非 JSON 对象响应（纯文本错误或非法 token 解析结果）按原文截断返回，保留排障线索。
    return body.trim().take(280).ifBlank { fallback }
}
