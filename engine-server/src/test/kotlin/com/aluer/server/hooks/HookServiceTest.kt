package com.aluer.server.hooks

import com.aluer.hooks.HookDefinition
import com.aluer.hooks.HookMode
import com.aluer.hooks.HookPoint
import com.aluer.hooks.HookPolicy
import com.aluer.model.AlertEvent
import com.aluer.model.AlertType
import com.aluer.server.acp.AcpEngineService
import com.aluer.server.acp.AcpPromptOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * HookService 单元测试：验证 Hook 定义管理、ACP 调用编排、结构化解析、冷却与失败记录。
 *
 * AcpEngineService 通过 Mockito 模拟，避免测试依赖真实 ACP Agent 子进程。
 */
class HookServiceTest {

    private fun mockAcp(response: String): AcpEngineService {
        val acp = mock(AcpEngineService::class.java)
        `when`(acp.runPrompt(anyString(), anyString(), anyLong())).thenAnswer { invocation ->
            AcpPromptOutcome(
                agentId = invocation.getArgument(0),
                sessionId = "session-test",
                text = response,
                stopReason = "end_turn",
                eventCount = 2,
                toolCallCount = 0
            )
        }
        return acp
    }

    private fun definition(
        id: String = "alert-default",
        point: HookPoint = HookPoint.ALERT_ANALYZE,
        agentId: String = "claude",
        policy: HookPolicy = HookPolicy(cooldownSeconds = 0)
    ) = HookDefinition(
        id = id,
        name = id,
        point = point,
        enabled = true,
        agentId = agentId,
        policy = policy
    )

    @Test
    fun `analyzeAlertBlocking parses structured hook output`() {
        val json = """```json
            {"severity":"high","rootCause":"实体过多","description":"TPS 下降","autoAction":"clear_lag","recommendedActions":["清理掉落物"],"confidence":0.91}
            ```"""
        val service = HookService(mockAcp(json))
        service.saveDefinition(definition())

        val alert = AlertEvent(AlertType.TPS_LOW, "TPS low")
        alert.setSource("Steve")
        alert.setConfidence(0.9)
        val analysis = service.analyzeAlertBlocking(alert)

        assertNotNull(analysis)
        assertEquals("high", analysis!!.severity)
        assertEquals("实体过多", analysis.rootCause)
        assertEquals("clear_lag", analysis.autoAction)
        assertEquals(0.91, analysis.confidence)
        assertEquals(listOf("清理掉落物"), analysis.recommendedActions)
        assertEquals(1, service.recentRuns(10).size)
        assertTrue(service.recentRuns(10).first().success)
    }

    @Test
    fun `analyzeAlert returns null future when no hook configured`() {
        val service = HookService(mockAcp("{}"))
        val alert = AlertEvent(AlertType.TPS_LOW, "TPS low")
        assertFalse(service.hasEnabledHook(HookPoint.ALERT_ANALYZE))
        val result = service.analyzeAlert(alert).get()
        assertNull(result)
    }

    @Test
    fun `planAutonomy parses directive and requires autonomy hook`() {
        val json = """{"workflow":"CONTAIN","defenseLevel":"HIGH","riskScore":85,"confidence":0.8,"targetIp":"203.0.113.5","shouldQuarantine":true,"shouldEnableWhitelist":false,"summary":"隔离","reason":"扫描"}"""
        val service = HookService(mockAcp(json))
        service.saveDefinition(definition(id = "autonomy", point = HookPoint.AUTONOMY_PLAN))

        val directive = service.planAutonomy(mapOf("postureScore" to 30, "topRiskIps" to listOf("203.0.113.5")))

        assertNotNull(directive)
        assertEquals("CONTAIN", directive!!.workflow)
        assertTrue(directive.shouldQuarantine)
        assertEquals("203.0.113.5", directive.targetIp)
        assertEquals("", service.ask("问题") ?: "")
    }

    @Test
    fun `cooldown skips repeated hook execution`() {
        val service = HookService(mockAcp("""{"severity":"low","rootCause":"x","description":"y","autoAction":"none","confidence":0.2}"""))
        service.saveDefinition(definition(id = "cooldown-hook", policy = HookPolicy(cooldownSeconds = 60)))
        val alert = AlertEvent(AlertType.TPS_LOW, "TPS low")

        assertNotNull(service.analyzeAlertBlocking(alert))
        assertNull(service.analyzeAlertBlocking(alert))
        assertEquals(1, service.recentRuns(10).size)
    }

    @Test
    fun `unbound hook is skipped and ask returns null`() {
        val service = HookService(mockAcp("answer"))
        service.saveDefinition(definition(id = "unbound", agentId = ""))
        assertFalse(service.hasEnabledHook(HookPoint.ALERT_ANALYZE))
        assertNull(service.ask("hello"))
    }

    @Test
    fun `acp failure records failed run and returns null`() {
        val acp = mock(AcpEngineService::class.java)
        `when`(acp.runPrompt(anyString(), anyString(), anyLong())).thenThrow(RuntimeException("agent not running"))
        val service = HookService(acp)
        service.saveDefinition(definition(id = "failing"))

        val analysis = service.analyzeAlertBlocking(AlertEvent(AlertType.TPS_LOW, "low"))

        assertNull(analysis)
        val run = service.recentRuns(10).first()
        assertFalse(run.success)
        assertTrue(run.error!!.contains("agent not running"))
    }

    @Test
    fun `custom ask and diagnostics test work end to end`() {
        val service = HookService(mockAcp("""{"status":"ok","message":"verified"}"""))
        service.saveDefinition(definition(id = "ask", point = HookPoint.CUSTOM_ASK))
        service.saveDefinition(definition(id = "diag", point = HookPoint.DIAGNOSTICS_TEST))

        assertNotNull(service.ask("服务器状态如何？"))
        val record = service.testHook("diag")
        assertTrue(record.success)
        assertEquals("diag", record.hookId)
        assertEquals(HookPoint.DIAGNOSTICS_TEST, record.point)
    }

    @Test
    fun `definition crud validates and persists in memory`() {
        val service = HookService(mockAcp("{}"))
        val saved = service.saveDefinition(definition(id = "h1", policy = HookPolicy(mode = HookMode.AUTO_APPLY)))
        assertEquals("h1", saved.id)
        assertTrue(service.listDefinitions().any { it.id == "h1" })
        assertTrue(service.deleteDefinition("h1"))
        assertFalse(service.deleteDefinition("h1"))
        assertEquals(0, service.statusSummary()["definitionCount"])
        service.saveDefinition(definition(id = "h2"))
        val status = service.statusSummary()
        assertEquals(1, status["definitionCount"])
        assertEquals(1, status["enabledCount"])
    }
}
