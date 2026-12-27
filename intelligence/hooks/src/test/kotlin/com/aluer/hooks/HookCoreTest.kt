package com.aluer.hooks

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlinx.serialization.json.JsonObject

/**
 * Hooks 核心模型、提示模板渲染、结构化结果解析与注册表单元测试。
 */
class HookCoreTest {

    @Test
    fun `hook points resolve by id`() {
        assertEquals(HookPoint.ALERT_ANALYZE, HookPoint.fromId("alert.analyze"))
        assertEquals(HookPoint.AUTONOMY_PLAN, HookPoint.fromId("autonomy.plan"))
        assertNull(HookPoint.fromId("unknown.point"))
    }

    @Test
    fun `default prompt renders context and removes unknown placeholders`() {
        val definition = HookDefinition(
            id = "alert-default",
            name = "告警分析",
            point = HookPoint.ALERT_ANALYZE
        )
        val context = HookContext(
            point = HookPoint.ALERT_ANALYZE,
            fields = mapOf("alertType" to "TPS_LOW"),
            contextJson = """{"alertType":"TPS_LOW","tps":12.5}"""
        )
        val prompt = HookPromptRenderer.render(definition, context)

        assertTrue(prompt.contains("TPS_LOW"))
        assertTrue(prompt.contains("""{"alertType":"TPS_LOW","tps":12.5}"""))
        assertTrue(prompt.contains("autoAction"))
        assertFalse(prompt.contains("{{"))
    }

    @Test
    fun `custom template replaces named fields`() {
        val definition = HookDefinition(
            id = "custom-ask",
            name = "自定义问答",
            point = HookPoint.CUSTOM_ASK,
            promptTemplate = "点:{{point}} 标题:{{pointTitle}} 问题:{{question}} 上下文:{{contextJson}} 未知:{{missing}}"
        )
        val prompt = HookPromptRenderer.render(
            definition,
            HookContext(HookPoint.CUSTOM_ASK, mapOf("question" to "TPS 为什么低？"), """{"tps":10}""")
        )
        assertEquals("点:custom.ask 标题:自定义问答 问题:TPS 为什么低？ 上下文:{\"tps\":10} 未知:", prompt)
    }

    @Test
    fun `analysis parser accepts fenced json and returns structured fields`() {
        val reply = """
            分析完成：
            ```json
            {
              "severity": "HIGH",
              "rootCause": "实体过多",
              "description": "主世界实体堆积导致 TPS 下降",
              "autoAction": "clear_lag",
              "recommendedActions": ["清理掉落物", "限制刷怪"],
              "confidence": 0.92
            }
            ```
        """.trimIndent()

        val analysis = HookResultParser.parseAnalysis(reply)

        assertEquals("high", analysis.severity)
        assertEquals("实体过多", analysis.rootCause)
        assertEquals("clear_lag", analysis.autoAction)
        assertTrue(analysis.hasAction)
        assertEquals(listOf("清理掉落物", "限制刷怪"), analysis.recommendedActions)
        assertEquals(0.92, analysis.confidence)
    }

    @Test
    fun `analysis parser falls back safely on non json text`() {
        val analysis = HookResultParser.parseAnalysis("服务器看起来有些卡顿，建议检查实体数量")
        assertEquals("info", analysis.severity)
        assertEquals("none", analysis.autoAction)
        assertFalse(analysis.hasAction)
        assertEquals(0.0, analysis.confidence)
        assertTrue(analysis.description.contains("卡顿"))
    }

    @Test
    fun `json extractor handles braces inside strings`() {
        val text = """前缀 {"reason":"包含 } 和 { 的说明","riskScore":88} 后缀"""
        val obj = HookJsonExtractor.extractJsonObject(text)
        assertNotNull(obj)
        assertEquals("包含 } 和 { 的说明", (obj as JsonObject)["reason"].toString().trim('"'))
        assertEquals("88", obj["riskScore"].toString())
    }

    @Test
    fun `autonomy parser maps directive fields and clamps ranges`() {
        val reply = """
            {"workflow":"contain","defenseLevel":"high","riskScore":150,"confidence":1.4,
             "targetIp":"203.0.113.9","shouldQuarantine":true,"shouldEnableWhitelist":false,
             "summary":"需要隔离","reason":"扫描源"}
        """.trimIndent()

        val directive = HookResultParser.parseAutonomyDirective(reply)

        assertEquals("CONTAIN", directive.workflow)
        assertEquals("HIGH", directive.defenseLevel)
        assertEquals(100, directive.riskScore)
        assertEquals(1.0, directive.confidence)
        assertEquals("203.0.113.9", directive.targetIp)
        assertTrue(directive.shouldQuarantine)
        assertFalse(directive.shouldEnableWhitelist)
        assertEquals("需要隔离", directive.summary)
    }

    @Test
    fun `action suggestion parser returns null when action is none`() {
        assertNull(HookResultParser.parseActionSuggestion("""{"autoAction":"none","confidence":0.9,"reason":"x"}"""))
        val suggestion = HookResultParser.parseActionSuggestion("""{"autoAction":"kick","confidence":0.77,"reason":"cheat"}""")
        assertNotNull(suggestion)
        assertEquals("kick", suggestion!!.autoAction)
    }

    @Test
    fun `policy evaluator requires auto apply mode confidence and severity`() {
        val analysis = HookAnalysis(severity = "high", autoAction = "kick", confidence = 0.9)
        assertTrue(HookResultParser.shouldAutoApply(analysis, HookPolicy(mode = HookMode.AUTO_APPLY)))

        assertFalse(HookResultParser.shouldAutoApply(analysis, HookPolicy(mode = HookMode.SUGGEST_ONLY)))
        assertFalse(HookResultParser.shouldAutoApply(analysis.copy(confidence = 0.5), HookPolicy(mode = HookMode.AUTO_APPLY)))
        assertFalse(HookResultParser.shouldAutoApply(analysis.copy(severity = "medium"), HookPolicy(mode = HookMode.AUTO_APPLY)))
        assertFalse(HookResultParser.shouldAutoApply(analysis.copy(autoAction = "none"), HookPolicy(mode = HookMode.AUTO_APPLY)))
    }

    @Test
    fun `definition validation rejects bad values`() {
        val invalid = HookDefinition(id = "bad id!", name = "", point = HookPoint.ALERT_ANALYZE, agentId = "bad id")
        val errors = invalid.validate()
        assertTrue(errors.any { it.contains("id") })
        assertTrue(errors.any { it.contains("name") })
        assertTrue(errors.any { it.contains("agentId") })

        val store = HookDefinitionStore()
        assertThrows<IllegalArgumentException> { store.save(invalid) }
    }

    @Test
    fun `definition store crud and enabled filtering`() {
        val store = HookDefinitionStore()
        val a = store.save(
            HookDefinition(id = "a", name = "A", point = HookPoint.ALERT_ANALYZE, enabled = true, agentId = "claude")
        )
        store.save(HookDefinition(id = "b", name = "B", point = HookPoint.ALERT_ANALYZE, enabled = false))
        store.save(HookDefinition(id = "c", name = "C", point = HookPoint.HEALTH_REPORT, enabled = true))

        assertEquals(3, store.list().size)
        assertEquals(listOf("a"), store.enabledFor(HookPoint.ALERT_ANALYZE).map { it.id })
        assertEquals(listOf("c"), store.enabledFor(HookPoint.HEALTH_REPORT).map { it.id })
        assertEquals(a.id, store.get("a")!!.id)
        assertTrue(store.delete("a"))
        assertFalse(store.delete("a"))
        assertNull(store.get("a"))
    }

    @Test
    fun `run history keeps newest records within capacity`() {
        val history = HookRunHistory(capacity = 3)
        repeat(5) { index ->
            history.add(
                HookRunRecord(
                    id = "run-$index",
                    hookId = if (index % 2 == 0) "hook-a" else "hook-b",
                    point = HookPoint.ALERT_ANALYZE,
                    agentId = "claude",
                    success = true
                )
            )
        }
        val recent = history.recent(10)
        assertEquals(3, recent.size)
        assertEquals("run-4", recent.first().id)
        assertEquals("run-2", recent.last().id)
        assertEquals(2, history.recentByHook("hook-a", 10).size)
    }
}
