package com.aluer.console

import com.aluer.hooks.HookAiPort
import com.aluer.hooks.HookAnalysis
import com.aluer.hooks.HookAutonomyDirective
import com.aluer.hooks.HookPoint

/**
 * 测试用空 Hook 端口：模拟未配置任何 ACP Hook 时的行为。
 *
 * <p>WHY：AluerSovereignEngine 与 AIAutonomousService 通过 HookAiPort 获取 AI 能力，
 * 交接测试只验证引擎握手与本地护栏逻辑，因此提供不启用任何 Hook 的空实现。</p>
 */
class NoopHookAiPort : HookAiPort {
    override fun hasEnabledHook(point: HookPoint): Boolean = false
    override fun healthReport(context: Map<String, Any?>): HookAnalysis? = null
    override fun planAutonomy(context: Map<String, Any?>): HookAutonomyDirective? = null
    override fun ask(question: String): String? = null
    override fun statusSummary(): Map<String, Any?> = mapOf(
        "enabled" to false,
        "definitionCount" to 0,
        "enabledCount" to 0,
        "runningAcpAgents" to 0
    )
}
