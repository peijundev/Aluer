package com.aluer.hooks

/**
 * Hook 触发点常量。
 *
 * <p>WHY：M3 阶段移除内置大模型 后，原先由 旧内置模型客户端 直接承担的分析/决策能力改为
 * 通过 ACP Hooks 触发：每个触发点对应原内置大模型 的一个调用场景，提示模板与输出结构由
 * 引擎侧 HookService 统一调度，未配置 ACP Agent 时自动降级为确定性规则路径。</p>
 */
enum class HookPoint(val id: String, val title: String) {
    /** 告警深度分析：对应旧内置告警分析调用。 */
    ALERT_ANALYZE("alert.analyze", "告警分析"),
    /** 服务器健康报告：对应旧内置健康报告调用。 */
    HEALTH_REPORT("health.report", "健康报告"),
    /** 自治防御决策：对应旧内置自治决策调用。 */
    AUTONOMY_PLAN("autonomy.plan", "自治决策"),
    /** 告警自动动作建议：对应 AgentCommandDispatcher/AutoExecutor 的动作解析。 */
    ALERT_AUTO_ACTION("alert.autoAction", "自动处置建议"),
    /** 自定义提问：对应 AdminCommands/AITerminal 的自由问答。 */
    CUSTOM_ASK("custom.ask", "自定义问答"),
    /** 诊断测试：对应 原内置模型连通性测试 的连通性验证。 */
    DIAGNOSTICS_TEST("diagnostics.test", "诊断测试");

    companion object {
        /** 按配置/接口中的字符串 id 查找触发点，未知返回 null。 */
        fun fromId(id: String): HookPoint? = entries.firstOrNull { it.id == id }
    }
}

/** Hook 执行策略模式。 */
enum class HookMode {
    /** 仅生成建议与决策记录，不自动执行处置动作。 */
    SUGGEST_ONLY,
    /** 满足置信度与严重级别门槛时允许自动执行处置动作。 */
    AUTO_APPLY
}

/**
 * Hook 策略配置。
 *
 * @property mode 建议模式或自动执行模式（默认仅建议，避免误操作）
 * @property minConfidenceForAutoApply 自动执行所需的最低置信度（0.0–1.0）
 * @property minSeverityForAutoApply 自动执行所需的最低严重级别（info/low/medium/high/critical）
 * @property timeoutSeconds 单次 Hook 调用超时时间（秒）
 * @property cooldownSeconds 同一 Hook 两次触发之间的最小间隔（秒）
 * @property maxConcurrentRuns 同一 Hook 允许的最大并发执行数
 */
data class HookPolicy(
    val mode: HookMode = HookMode.SUGGEST_ONLY,
    val minConfidenceForAutoApply: Double = 0.88,
    val minSeverityForAutoApply: String = "high",
    val timeoutSeconds: Long = 45,
    val cooldownSeconds: Long = 30,
    val maxConcurrentRuns: Int = 2
) {
    /** 配置校验：返回错误列表，空列表表示合法。 */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (minConfidenceForAutoApply !in 0.0..1.0) errors.add("minConfidenceForAutoApply 必须在 0.0–1.0 之间")
        if (minSeverityForAutoApply.lowercase() !in SEVERITY_ORDER) errors.add("minSeverityForAutoApply 非法: $minSeverityForAutoApply")
        if (timeoutSeconds !in 5..600) errors.add("timeoutSeconds 必须在 5–600 秒之间")
        if (cooldownSeconds !in 0..3600) errors.add("cooldownSeconds 必须在 0–3600 秒之间")
        if (maxConcurrentRuns !in 1..16) errors.add("maxConcurrentRuns 必须在 1–16 之间")
        return errors
    }

    companion object {
        /** 严重级别从低到高的顺序，用于比较门槛。 */
        val SEVERITY_ORDER: List<String> = listOf("info", "low", "medium", "high", "critical")

        /** 判断给定严重级别是否达到门槛；未知级别按最低处理。 */
        fun severityAtLeast(severity: String, threshold: String): Boolean {
            val actual = SEVERITY_ORDER.indexOf(severity.lowercase()).let { if (it < 0) 0 else it }
            val required = SEVERITY_ORDER.indexOf(threshold.lowercase()).let { if (it < 0) SEVERITY_ORDER.lastIndex else it }
            return actual >= required
        }
    }
}

/**
 * Hook 定义。
 *
 * @property id 唯一标识（slug 风格，如 `alert-analysis-default`）
 * @property name 展示名称
 * @property point 触发点
 * @property enabled 是否启用
 * @property agentId 绑定的 ACP Agent 标识；为空表示未绑定（运行时会跳过并说明原因）
 * @property promptTemplate 提示模板，支持 `{{point}}`、`{{contextJson}}` 与上下文字段 `{{key}}` 占位符
 * @property policy 执行策略
 * @property description 说明
 * @property updatedAt 最后修改时间（epoch 毫秒）
 */
data class HookDefinition(
    val id: String,
    val name: String,
    val point: HookPoint,
    val enabled: Boolean = true,
    val agentId: String = "",
    val promptTemplate: String = "",
    val policy: HookPolicy = HookPolicy(),
    val description: String = "",
    val updatedAt: Long = System.currentTimeMillis()
) {
    /** 校验定义合法性；返回错误列表，空列表表示合法。 */
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (!ID_PATTERN.matches(id)) errors.add("id 必须为 1–64 位字母、数字、下划线或连字符")
        if (name.isBlank()) errors.add("name 不能为空")
        if (agentId.isNotBlank() && !AGENT_ID_PATTERN.matches(agentId)) errors.add("agentId 非法: $agentId")
        if (promptTemplate.length > MAX_PROMPT_LENGTH) errors.add("promptTemplate 长度不得超过 $MAX_PROMPT_LENGTH")
        errors.addAll(policy.validate())
        return errors
    }

    companion object {
        private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
        private val AGENT_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$")
        const val MAX_PROMPT_LENGTH = 32_000
    }
}

/**
 * Hook 运行时上下文字段集合。
 *
 * @property fields 用于模板替换的键值字段（字符串化后的告警/态势/指标摘要）
 * @property contextJson 注入模板 `{{contextJson}}` 的完整 JSON 文本
 */
data class HookContext(
    val point: HookPoint,
    val fields: Map<String, String> = emptyMap(),
    val contextJson: String = "{}"
)

/** 提示模板渲染器：把上下文注入模板，未提供模板时使用触发点默认模板。 */
object HookPromptRenderer {

    /**
     * 渲染最终发送给 ACP Agent 的提示文本。
     *
     * 占位符支持顺序：`{{point}}`、`{{pointTitle}}`、`{{contextJson}}`、`{{key}}`
     * （key 为 [HookContext.fields] 中的键，缺失字段替换为空字符串）。
     */
    fun render(definition: HookDefinition, context: HookContext): String {
        val template = definition.promptTemplate.ifBlank { defaultTemplate(definition.point) }
        var result = template
            .replace("{{point}}", context.point.id)
            .replace("{{pointTitle}}", context.point.title)
            .replace("{{contextJson}}", context.contextJson)
        for ((key, value) in context.fields) {
            result = result.replace("{{$key}}", value)
        }
        // 清理仍残留的未知占位符，避免把模板语法直接暴露给 Agent
        return UNKNOWN_PLACEHOLDER.replace(result, "")
    }

    private val UNKNOWN_PLACEHOLDER = Regex("\\{\\{[A-Za-z0-9_.-]+}}")

    /** 各触发点的默认提示模板：要求 Agent 返回严格 JSON，便于引擎解析为结构化决策。 */
    fun defaultTemplate(point: HookPoint): String = when (point) {
        HookPoint.ALERT_ANALYZE -> """
            你是 Minecraft 服务器安全分析助手。请根据以下告警上下文分析威胁原因并给出处置建议。
            告警上下文：
            {{contextJson}}

            仅返回一个 JSON 对象（不要输出其他文字），字段如下：
            {
              "severity": "info|low|medium|high|critical",
              "rootCause": "根本原因",
              "description": "简要说明",
              "autoAction": "none|ban_ip|ban_player|kick|clear_lag|set_spawn_rate|enable_whitelist|disable_whitelist|restart|world_border",
              "recommendedActions": ["建议动作1", "建议动作2"],
              "confidence": 0.0
            }
        """.trimIndent()

        HookPoint.HEALTH_REPORT -> """
            你是 Minecraft 服务器运维健康顾问。请根据以下服务器运行上下文评估健康状态。
            运行上下文：
            {{contextJson}}

            仅返回一个 JSON 对象，字段如下：
            {
              "severity": "info|low|medium|high|critical",
              "rootCause": "主要风险原因",
              "description": "健康总结",
              "autoAction": "none",
              "recommendedActions": ["优化建议1"],
              "confidence": 0.0
            }
        """.trimIndent()

        HookPoint.AUTONOMY_PLAN -> """
            你是 Aluer ServerUtility 的自治防御决策器。请根据当前威胁态势决定防御工作流。
            态势上下文：
            {{contextJson}}

            仅返回一个 JSON 对象，字段如下：
            {
              "workflow": "MONITOR_ONLY|ALERT|CONTAIN|LOCKDOWN",
              "defenseLevel": "LOW|MEDIUM|HIGH|CRITICAL",
              "riskScore": 0,
              "confidence": 0.0,
              "targetIp": "",
              "shouldQuarantine": false,
              "shouldEnableWhitelist": false,
              "summary": "决策摘要",
              "reason": "决策理由"
            }
        """.trimIndent()

        HookPoint.ALERT_AUTO_ACTION -> """
            请根据告警上下文给出可执行动作建议。告警上下文：{{contextJson}}
            仅返回 JSON：{"autoAction":"...","confidence":0.0,"reason":"..."}
        """.trimIndent()

        HookPoint.CUSTOM_ASK -> """
            你是 Minecraft 服务器安全与运维助手。用户问题：{{question}}
            补充上下文：{{contextJson}}
            请给出清晰、可执行的回答。
        """.trimIndent()

        HookPoint.DIAGNOSTICS_TEST -> """
            这是一次 ACP Hook 连通性测试。请仅回复一个 JSON 对象：
            {"status":"ok","message":"hook connectivity verified"}
        """.trimIndent()
    }
}
