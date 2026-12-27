package com.aluer.hooks

/**
 * 引擎业务模块访问 ACP Hooks 能力的端口接口。
 *
 * <p>WHY：AI 自治引擎、命令行与测试服务位于 operations 各子模块，不能反向依赖 engine-server；
 * 通过本接口由 engine-server 的 HookService 实现并注入，使各业务模块在移除内置模型客户端后
 * 仍能以统一方式触发 Hook 能力，同时保持模块依赖方向为 DAG。</p>
 */
interface HookAiPort {

    /** 指定触发点是否存在已启用且已绑定 ACP Agent 的 Hook。 */
    fun hasEnabledHook(point: HookPoint): Boolean

    /** 触发 health.report Hook 并解析结构化健康报告；未配置时返回 null。 */
    fun healthReport(context: Map<String, Any?>): HookAnalysis?

    /** 触发 autonomy.plan Hook 并解析自治决策指令；未配置时返回 null。 */
    fun planAutonomy(context: Map<String, Any?>): HookAutonomyDirective?

    /** 触发 custom.ask Hook 获取回答文本；未配置或执行失败返回 null。 */
    fun ask(question: String): String?

    /** Hook 系统摘要状态（定义数量、运行中 Agent、最近运行数等）。 */
    fun statusSummary(): Map<String, Any?>
}
