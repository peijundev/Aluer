package com.aluer.hooks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * 告警分析 Hook 的结构化输出（与原 旧分析结果模型 字段语义对齐）。
 */
data class HookAnalysis(
    val severity: String = "info",
    val rootCause: String = "",
    val description: String = "",
    val autoAction: String = "none",
    val recommendedActions: List<String> = emptyList(),
    val confidence: Double = 0.0
) {
    /** 是否存在可执行的自动处置动作（none/空/无 均视为无动作）。 */
    val hasAction: Boolean
        get() {
            val normalized = autoAction.trim().lowercase()
            return normalized.isNotEmpty() && normalized != "none" && normalized != "无"
        }
}

/**
 * 自治决策 Hook 的结构化输出（与原 旧自治决策模型 字段语义对齐）。
 */
data class HookAutonomyDirective(
    val workflow: String = "MONITOR_ONLY",
    val defenseLevel: String = "LOW",
    val riskScore: Int = 0,
    val confidence: Double = 0.0,
    val targetIp: String = "",
    val shouldQuarantine: Boolean = false,
    val shouldEnableWhitelist: Boolean = false,
    val summary: String = "",
    val reason: String = ""
)

/** 告警自动动作建议输出。 */
data class HookActionSuggestion(
    val autoAction: String,
    val confidence: Double,
    val reason: String
)

/**
 * Hook 执行记录（用于管理界面与审计展示）。
 */
data class HookRunRecord(
    val id: String,
    val hookId: String,
    val point: HookPoint,
    val agentId: String,
    val sessionId: String? = null,
    val success: Boolean,
    val rawResponse: String = "",
    val structured: JsonObject? = null,
    val error: String? = null,
    val skippedReason: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val durationMs: Long = 0,
    val stopReason: String? = null
)

/**
 * 从 ACP Agent 回复文本中提取 JSON 对象。
 *
 * <p>WHY：不同 ACP Agent 适配器（Claude Code / Codex 等）通常会在 Markdown 代码块中输出 JSON，
 * 也可能夹杂说明文字。解析器依次尝试 ```json 代码块、``` 代码块，再回退到扫描第一个完整
 * 的顶层花括号对象（正确处理字符串内的括号与转义），确保结构化结果解析对常见输出格式稳健。</p>
 */
object HookJsonExtractor {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 提取并解析文本中的第一个 JSON 对象；找不到合法对象时返回 null。 */
    fun extractJsonObject(text: String): JsonObject? {
        if (text.isBlank()) return null

        // 1. Markdown 代码块（优先 json 标注）
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
            .findAll(text)
            .mapNotNull { it.groupValues[1].trim().takeIf { candidate -> candidate.startsWith("{") } }
            .firstOrNull()
        if (fenced != null) {
            parseObjectOrNull(fenced)?.let { return it }
        }

        // 2. 直接从头解析（整体就是 JSON）
        parseObjectOrNull(text.trim())?.let { return it }

        // 3. 扫描第一个完整顶层对象
        val start = text.indexOf('{')
        if (start < 0) return null
        val end = findMatchingBrace(text, start)
        if (end > start) {
            parseObjectOrNull(text.substring(start, end + 1))?.let { return it }
        }
        return null
    }

    private fun parseObjectOrNull(candidate: String): JsonObject? {
        return try {
            json.parseToJsonElement(candidate) as? JsonObject
        } catch (e: Exception) {
            null
        }
    }

    /** 从 start 位置的 `{` 开始扫描匹配的 `}`，跳过字符串字面量与转义字符。 */
    private fun findMatchingBrace(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val ch = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return -1
    }
}

/**
 * Hook 结构化结果解析器：将 ACP Agent 文本回复转为引擎可直接消费的 DTO。
 *
 * 解析失败时回退为安全默认值（不抛异常），并把原始文本保留在描述字段中供调试。
 */
object HookResultParser {

    /** 解析告警分析结果；非法 JSON 时返回默认 info 级别并保留原始文本摘要。 */
    fun parseAnalysis(text: String): HookAnalysis {
        val obj = HookJsonExtractor.extractJsonObject(text)
            ?: return HookAnalysis(
                severity = "info",
                rootCause = "",
                description = text.trim().take(2000),
                autoAction = "none",
                recommendedActions = emptyList(),
                confidence = 0.0
            )
        val severity = obj.string("severity")?.lowercase()?.takeIf { it in HookPolicy.SEVERITY_ORDER } ?: "info"
        val actions = obj.stringList("recommendedActions")
        return HookAnalysis(
            severity = severity,
            rootCause = obj.string("rootCause").orEmpty(),
            description = obj.string("description").orEmpty(),
            autoAction = obj.string("autoAction") ?: "none",
            recommendedActions = actions,
            confidence = (obj.double("confidence") ?: 0.0).coerceIn(0.0, 1.0)
        )
    }

    /** 解析自治防御决策；非法 JSON 时返回 MONITOR_ONLY 安全默认决策。 */
    fun parseAutonomyDirective(text: String): HookAutonomyDirective {
        val obj = HookJsonExtractor.extractJsonObject(text) ?: return HookAutonomyDirective(
            reason = text.trim().take(1000)
        )
        return HookAutonomyDirective(
            workflow = obj.string("workflow")?.uppercase() ?: "MONITOR_ONLY",
            defenseLevel = obj.string("defenseLevel")?.uppercase() ?: "LOW",
            riskScore = (obj.int("riskScore") ?: 0).coerceIn(0, 100),
            confidence = (obj.double("confidence") ?: 0.0).coerceIn(0.0, 1.0),
            targetIp = obj.string("targetIp").orEmpty(),
            shouldQuarantine = obj.bool("shouldQuarantine") ?: false,
            shouldEnableWhitelist = obj.bool("shouldEnableWhitelist") ?: false,
            summary = obj.string("summary").orEmpty(),
            reason = obj.string("reason").orEmpty()
        )
    }

    /** 解析告警自动动作建议；缺少 JSON 或 autoAction 时返回 null。 */
    fun parseActionSuggestion(text: String): HookActionSuggestion? {
        val obj = HookJsonExtractor.extractJsonObject(text) ?: return null
        val action = obj.string("autoAction")?.trim().orEmpty()
        if (action.isEmpty() || action.equals("none", ignoreCase = true)) return null
        return HookActionSuggestion(
            autoAction = action,
            confidence = (obj.double("confidence") ?: 0.0).coerceIn(0.0, 1.0),
            reason = obj.string("reason").orEmpty()
        )
    }

    /** 判断策略是否允许自动执行该分析结果。 */
    fun shouldAutoApply(analysis: HookAnalysis, policy: HookPolicy): Boolean {
        if (policy.mode != HookMode.AUTO_APPLY) return false
        if (!analysis.hasAction) return false
        if (analysis.confidence < policy.minConfidenceForAutoApply) return false
        return HookPolicy.severityAtLeast(analysis.severity, policy.minSeverityForAutoApply)
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }

    private fun JsonObject.stringList(key: String): List<String> {
        val element = this[key] ?: return emptyList()
        return when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
            is JsonPrimitive -> element.contentOrNull?.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }
    }
}
