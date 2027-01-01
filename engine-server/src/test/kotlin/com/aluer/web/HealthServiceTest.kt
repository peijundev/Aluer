package com.aluer.web

import com.aluer.config.ServerGuardConfig
import com.aluer.hooks.HookDefinition
import com.aluer.hooks.HookPoint
import com.aluer.server.acp.AcpEngineService
import com.aluer.server.hooks.HookService
import com.aluer.server.hooks.HookStateRepository
import com.aluer.service.RconClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import java.nio.file.Path

/**
 * 健康与 AI 状态接口回归测试：版本号不再硬编码 1.0.0，/api/ai/status 反映真实 Hook 配置。
 */
class HealthServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private fun newHooks(): HookService =
        HookService(mock(AcpEngineService::class.java), HookStateRepository(tempDir.resolve("state").resolve("hooks.json")))

    private fun newHealth(config: ServerGuardConfig, hooks: HookService): HealthService =
        HealthService(config, mock(RconClient::class.java), hooks)

    @Test
    fun `health report version is not the hardcoded legacy value`() {
        val report = newHealth(ServerGuardConfig(), newHooks()).getHealthReport()

        val version = report["version"] as String
        assertTrue(version.isNotBlank())
        assertNotEquals("1.0.0", version)
    }

    @Test
    fun `ai status reflects enabled hook definitions and global switch`() {
        val config = ServerGuardConfig()
        val hooks = newHooks()
        val health = newHealth(config, hooks)

        // 没有任何 Hook 定义时不应报告 enabled=true
        val initial = health.getAiStatus()
        assertEquals(false, initial["enabled"])
        assertEquals(0, initial["definitionCount"])
        assertEquals(0, initial["enabledDefinitions"])

        hooks.saveDefinition(
            HookDefinition(id = "alert-default", name = "告警分析", point = HookPoint.ALERT_ANALYZE, agentId = "claude")
        )
        val enabled = health.getAiStatus()
        assertEquals(true, enabled["enabled"])
        assertEquals(1, enabled["definitionCount"])
        assertEquals(1, enabled["enabledDefinitions"])
        assertEquals(listOf(HookPoint.ALERT_ANALYZE.id), enabled["configuredPoints"])

        config.ai.hooks.setEnabled(false)
        assertFalse(health.getAiStatus()["enabled"] as Boolean)
    }
}
