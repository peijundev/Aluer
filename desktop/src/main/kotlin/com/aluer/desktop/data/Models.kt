package com.aluer.desktop.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 桌面端数据模型与引擎 JSON 解析器。
 *
 * WHY：后端各模块返回的是 Spring 的 `Map<String,Object>`，字段随插件演进；
 * 在桌面端入口处一次性归一化为不可变 data class，可以让 Compose 页面只关心展示，
 * 同时把“字段缺失/类型漂移”的兼容逻辑集中在一处，并便于单元测试。
 */

/** 服务端指标：TPS、CPU、内存百分比、在线人数、连接数与 tick 耗时。 */
data class ServerMetrics(
    val tps: Double = 0.0,
    val cpuUsage: Double = 0.0,
    val memoryUsage: Double = 0.0,
    val onlinePlayers: Int = 0,
    val connections: Int = 0,
    val tickTime: Double = 0.0,
)

/** 受监控 Minecraft 服务端摘要。 */
data class ServerOverview(
    val serviceName: String = "",
    val workingDir: String = "",
    val processRunning: Boolean = false,
    val rconConnected: Boolean = false,
    val metrics: ServerMetrics = ServerMetrics(),
)

/** 网络威胁融合态势。 */
data class NetworkPosture(
    val postureScore: Int = 0,
    val threatLevel: String = "unknown",
    val highRiskIPs: Int = 0,
    val criticalRiskIPs: Int = 0,
    val quarantinedIPs: Int = 0,
    val signals: Map<String, Int> = emptyMap(),
    val topRiskIPs: List<NetworkOffender> = emptyList(),
    val recommendations: List<String> = emptyList(),
)

/** Mirage Shield 当前状态。 */
data class ShieldStatus(
    val enabled: Boolean = true,
    val currentMode: String = "OBSERVE",
    val recommendedMode: String = "OBSERVE",
    val riskScore: Int = 0,
    val kernelHeat: Int = 0,
    val kernelResonance: Int = 0,
    val primaryOffenderIp: String = "",
    val deterrenceMessage: String = "",
    val topOffenders: List<NetworkOffender> = emptyList(),
    val lastTransition: ShieldTransition? = null,
    val raw: JsonObject = JsonObject(emptyMap()),
)

/** 护盾模式切换记录。 */
data class ShieldTransition(
    val mode: String = "",
    val reason: String = "",
    val riskScore: Int = 0,
    val kernelHeat: Int = 0,
    val timestamp: Long = 0L,
    val actions: List<String> = emptyList(),
)

/** 防御子系统聚合。 */
data class DefenseOverview(
    val network: NetworkPosture = NetworkPosture(),
    val ddos: JsonObject = JsonObject(emptyMap()),
    val sovereign: JsonObject = JsonObject(emptyMap()),
    val shield: ShieldStatus = ShieldStatus(),
    val hardening: JsonObject = JsonObject(emptyMap()),
    val cloudEdge: JsonObject = JsonObject(emptyMap()),
    val hostEnforcement: JsonObject = JsonObject(emptyMap()),
    val distributedMitigation: JsonObject = JsonObject(emptyMap()),
    val loadBalancer: JsonObject = JsonObject(emptyMap()),
    val commandGuard: JsonObject = JsonObject(emptyMap()),
)

/** 内核与自愈状态聚合。 */
data class KernelOverview(
    val engine: JsonObject = JsonObject(emptyMap()),
    val taskBus: JsonObject = JsonObject(emptyMap()),
    val selfHealing: JsonObject = JsonObject(emptyMap()),
)

/** 模块目录项，供总览与模块页共用。 */
data class ModuleInfo(
    val id: String = "",
    val name: String = "",
    val status: String = "",
    val summary: String = "",
    val signal: Int = 0,
)

/** 审计事件（SecurityAuditService.AuditEvent）。 */
data class AuditEventInfo(
    val category: String = "",
    val player: String = "",
    val action: String = "",
    val details: String = "",
    val timestamp: String = "",
)

/** 活跃安全告警。 */
data class ActiveAlertInfo(
    val type: String = "",
    val player: String = "",
    val details: String = "",
    val timestamp: String = "",
    val resolved: Boolean = false,
)

/** 审计摘要（overview.audit / GET /api/console/audit）。 */
data class AuditFeed(
    val events: List<AuditEventInfo> = emptyList(),
    val networkIncidents: List<NetworkIncident> = emptyList(),
    val shieldTransitions: List<ShieldTransition> = emptyList(),
    val activeAlerts: List<ActiveAlertInfo> = emptyList(),
)

/** 总览接口完整视图。 */
data class OverviewData(
    val title: String = "Aluer Nebula Console",
    val subtitle: String = "",
    val timestamp: Long = 0L,
    val refreshIntervalSeconds: Int = 5,
    val server: ServerOverview = ServerOverview(),
    val defense: DefenseOverview = DefenseOverview(),
    val ai: JsonObject = JsonObject(emptyMap()),
    val kernel: KernelOverview = KernelOverview(),
    val backupsCount: Int = 0,
    val ssh: JsonObject = JsonObject(emptyMap()),
    val modules: List<ModuleInfo> = emptyList(),
    val audit: AuditFeed = AuditFeed(),
    val raw: JsonObject = JsonObject(emptyMap()),
)

/** 健康检查中的单个组件状态。 */
data class HealthComponent(
    val id: String = "",
    val status: String = "",
    val details: String = "",
)

/** 引擎健康报告（GET /api/health）。 */
data class HealthReport(
    val status: String = "UNKNOWN",
    val timestamp: Long = 0L,
    val uptimeSeconds: Long = 0L,
    val version: String = "",
    val components: List<HealthComponent> = emptyList(),
    val javaVersion: String = "",
    val availableProcessors: Int = 0,
    val systemCpuLoad: Double = 0.0,
    val processCpuLoad: Double = 0.0,
    val heapUsedMB: Long = 0L,
    val heapMaxMB: Long = 0L,
    val memoryUsagePercent: Double = 0.0,
    val memoryUsedMB: Long = 0L,
    val memoryMaxMB: Long = 0L,
)

/** 统一 Agent 摘要（Minecraft 插件 Agent / ACP Agent）。 */
data class AgentInfo(
    val id: String = "",
    val type: String = "",
    val status: String = "",
    val displayName: String = "",
    val version: String = "",
    val minecraftVersion: String = "",
    val serverBrand: String = "",
    val capabilities: List<String> = emptyList(),
    val remoteAddress: String = "",
    val connectedAt: Long? = null,
    val lastHeartbeatAt: Long? = null,
    val disconnectedAt: Long? = null,
    val tps: Double? = null,
    val onlinePlayers: Int? = null,
    val uptimeSeconds: Long? = null,
    val metricsSource: String? = null,
    val lastError: String? = null,
    val eventCount: Int = 0,
)

/** Agent 事件轨迹项。 */
data class AgentEvent(
    val type: String = "",
    val summary: String = "",
    val timestamp: Long = 0L,
)

/** Agent 详情（含事件与实时连接态）。 */
data class AgentDetail(
    val agent: AgentInfo,
    val connected: Boolean = false,
    val events: List<AgentEvent> = emptyList(),
)

/** 脱敏后的 Environment Profile 摘要；raw 保留完整对象供环境页 JSON 编辑。 */
data class ProfileInfo(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val version: String = "1.0",
    val baseUrl: String = "",
    val authMode: String = "",
    val cwd: String = "",
    val acpAgentIds: List<String> = emptyList(),
    val raw: JsonObject = JsonObject(emptyMap()),
)

/** ACP Agent 运行状态（GET /api/acp/agents）。 */
data class AcpAgentInfo(
    val agentId: String = "",
    val name: String = "",
    val profileId: String = "",
    val adapterPreset: String = "",
    val permissionMode: String = "",
    val running: Boolean = false,
    val sessionId: String? = null,
    val lastError: String? = null,
    val startedAt: Long? = null,
)

/** 系统 ACP Agent（Claude Code / Codex）检测与一键连接信息。 */
data class AcpIntegrationInfo(
    val kind: String = "",
    val displayName: String = "",
    val cliName: String = "",
    val cliInstalled: Boolean = false,
    val cliPath: String? = null,
    val cliVersion: String? = null,
    val adapterInstalled: Boolean = false,
    val adapterPath: String? = null,
    val adapterVersion: String? = null,
    val npxInstalled: Boolean = false,
    val npxPath: String? = null,
    val launchMode: String = "UNAVAILABLE",
    val command: String = "",
    val args: List<String> = emptyList(),
    val packageName: String = "",
    val ready: Boolean = false,
    val hint: String = "",
    val permissionModes: List<String> = listOf("READ_ONLY", "WORKSPACE_WRITE", "FULL_ACCESS"),
)

/** Prompt 执行结果（POST /api/acp/agents/{id}/prompt）。 */
data class PromptResult(
    val status: String = "",
    val agentId: String = "",
    val sessionId: String = "",
    val text: String = "",
    val stopReason: String = "",
    val eventCount: Int = 0,
    val toolCallCount: Int = 0,
)

/** Hook 触发点。 */
data class HookPointInfo(
    val id: String = "",
    val title: String = "",
)

/** Hook 策略。 */
data class HookPolicyInfo(
    val mode: String = "SUGGEST_ONLY",
    val minConfidenceForAutoApply: Double = 0.88,
    val minSeverityForAutoApply: String = "high",
    val timeoutSeconds: Long = 45,
    val cooldownSeconds: Long = 30,
    val maxConcurrentRuns: Int = 2,
)

/** Hook 定义。 */
data class HookDefinitionInfo(
    val id: String = "",
    val name: String = "",
    val point: String = "",
    val enabled: Boolean = true,
    val agentId: String = "",
    val promptTemplate: String = "",
    val description: String = "",
    val policy: HookPolicyInfo = HookPolicyInfo(),
    val updatedAt: Long = 0L,
)

/** Hook 列表引导数据。 */
data class HookBootstrap(
    val points: List<HookPointInfo> = emptyList(),
    val modes: List<String> = listOf("SUGGEST_ONLY", "AUTO_APPLY"),
    val status: JsonObject = JsonObject(emptyMap()),
    val items: List<HookDefinitionInfo> = emptyList(),
)

/** Hook 运行历史记录。 */
data class HookHistoryItem(
    val id: String = "",
    val hookId: String = "",
    val point: String = "",
    val agentId: String = "",
    val sessionId: String = "",
    val success: Boolean = false,
    val rawResponse: String = "",
    val error: String = "",
    val skippedReason: String = "",
    val startedAt: Long = 0L,
    val durationMs: Long = 0L,
    val stopReason: String = "",
)

/** 网络风险 IP 评估结果（offenders/ip 查询/隔离/释放共用）。 */
data class NetworkOffender(
    val ip: String = "",
    val riskScore: Int = 0,
    val riskLevel: String = "low",
    val blocked: Boolean = false,
    val quarantined: Boolean = false,
    val reasons: List<String> = emptyList(),
    val metadata: JsonObject = JsonObject(emptyMap()),
) {
    /** 风险等级对应的语义键，用于 SeverityBadge。 */
    fun severityKey(): String = when {
        quarantined || riskScore >= 80 -> "critical"
        blocked || riskScore >= 55 || riskLevel.equals("high", true) || riskLevel.equals("critical", true) -> "warning"
        riskScore >= 25 || riskLevel.equals("medium", true) -> "warning"
        riskScore > 0 -> "info"
        else -> "success"
    }
}

/** 网络事件（NetworkThreatFusionService.FusionIncident）。 */
data class NetworkIncident(
    val source: String = "",
    val ip: String = "",
    val type: String = "",
    val details: String = "",
    val timestamp: Long = 0L,
    val riskScore: Int = 0,
)

/** Hook 触发点枚举名与 id 的兼容映射。 */
object HookPoints {
    private val enumToId = mapOf(
        "ALERT_ANALYZE" to "alert.analyze",
        "HEALTH_REPORT" to "health.report",
        "AUTONOMY_PLAN" to "autonomy.plan",
        "ALERT_AUTO_ACTION" to "alert.autoAction",
        "CUSTOM_ASK" to "custom.ask",
        "DIAGNOSTICS_TEST" to "diagnostics.test",
    )

    private val fallbackTitles = mapOf(
        "alert.analyze" to "告警分析",
        "health.report" to "健康报告",
        "autonomy.plan" to "自治决策",
        "alert.autoAction" to "自动处置建议",
        "custom.ask" to "自定义问答",
        "diagnostics.test" to "诊断测试",
    )

    /**
     * 把后端可能输出的枚举名（ALERT_ANALYZE）或点号 id（alert.analyze）统一为 id。
     *
     * WHY：HookDefinition 中 point 是 Kotlin enum，Jackson 默认按枚举名序列化；
     * 而保存接口只接受 HookPoint.id。若不归一化，编辑已有 Hook 会因 “未知 Hook 触发点” 被拒绝。
     */
    fun normalize(value: String): String {
        val raw = value.trim()
        if (raw.isEmpty()) return ""
        return enumToId[raw.uppercase()] ?: raw
    }

    /** 当服务端尚未返回 points 或编辑旧数据时，提供标准触发点兜底。 */
    fun defaultPoints(): List<HookPointInfo> =
        fallbackTitles.map { (id, title) -> HookPointInfo(id, title) }
}

/** 解析器集合：所有入口均容错处理缺失字段，绝不因单个字段异常导致整个页面失败。 */
object ModelsJson {
    private val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 解析任意 JSON 文本；空文本返回 JsonNull，供“无响应体”场景使用。 */
    fun parseOrNull(text: String?): JsonElement? {
        if (text.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(text) }.getOrNull()
    }

    fun parseOverview(obj: JsonObject): OverviewData {
        val serverObj = obj.obj("server")
        val metricsObj = serverObj.obj("metrics")
        val defenseObj = obj.obj("defense")
        val shieldObj = defenseObj.obj("shield")
        val kernelObj = obj.obj("kernel")
        val backupsObj = obj.obj("backups")
        return OverviewData(
            title = obj.strOr("title", "Aluer Nebula Console"),
            subtitle = obj.text("subtitle") ?: "",
            timestamp = obj.longOr("timestamp"),
            refreshIntervalSeconds = obj.intOr("refreshIntervalSeconds", 5),
            server = ServerOverview(
                serviceName = serverObj.str("serviceName"),
                workingDir = serverObj.str("workingDir"),
                processRunning = serverObj.boolOr("processRunning"),
                rconConnected = serverObj.boolOr("rconConnected"),
                metrics = ServerMetrics(
                    tps = metricsObj.doubleOr("tps"),
                    cpuUsage = metricsObj.doubleOr("cpuUsage"),
                    memoryUsage = metricsObj.doubleOr("memoryUsage"),
                    onlinePlayers = metricsObj.intOr("onlinePlayers"),
                    connections = metricsObj.intOr("connections"),
                    tickTime = metricsObj.doubleOr("tickTime"),
                ),
            ),
            defense = DefenseOverview(
                network = parseNetworkPosture(defenseObj.obj("network")),
                ddos = defenseObj.obj("ddos"),
                sovereign = defenseObj.obj("sovereign"),
                shield = parseShield(shieldObj),
                hardening = defenseObj.obj("hardening"),
                cloudEdge = defenseObj.obj("cloudEdge"),
                hostEnforcement = defenseObj.obj("hostEnforcement"),
                distributedMitigation = defenseObj.obj("distributedMitigation"),
                loadBalancer = defenseObj.obj("loadBalancer"),
                commandGuard = defenseObj.obj("commandGuard"),
            ),
            ai = obj.obj("ai"),
            kernel = KernelOverview(
                engine = kernelObj.obj("engine"),
                taskBus = kernelObj.obj("taskBus"),
                selfHealing = kernelObj.obj("selfHealing"),
            ),
            backupsCount = backupsObj.intOr("count"),
            ssh = obj.obj("ssh"),
            modules = obj.arr("modules").mapNotNull { (it as? JsonObject)?.let(::parseModule) },
            audit = parseAuditFeed(obj.obj("audit")),
            raw = obj,
        )
    }

    fun parseNetworkPosture(obj: JsonObject): NetworkPosture {
        val signals = obj.obj("signals").mapValues { (_, value) ->
            value.compactText().toIntOrNull() ?: 0
        }
        return NetworkPosture(
            postureScore = obj.intOr("postureScore"),
            threatLevel = obj.strOr("threatLevel", "unknown"),
            highRiskIPs = obj.intOr("highRiskIPs"),
            criticalRiskIPs = obj.intOr("criticalRiskIPs"),
            quarantinedIPs = obj.intOr("quarantinedIPs"),
            signals = signals,
            topRiskIPs = obj.arr("topRiskIPs").mapNotNull { (it as? JsonObject)?.let(::parseOffender) },
            recommendations = obj.strList("recommendations"),
        )
    }

    fun parseOffender(obj: JsonObject): NetworkOffender = NetworkOffender(
        ip = obj.str("ip"),
        riskScore = obj.intOr("riskScore"),
        riskLevel = obj.strOr("riskLevel", "low"),
        blocked = obj.boolOr("blocked"),
        quarantined = obj.boolOr("quarantined"),
        reasons = obj.strList("reasons"),
        metadata = obj.obj("metadata"),
    )

    fun parseShield(obj: JsonObject): ShieldStatus {
        val lastTransition = obj.objOrNull("lastTransition")?.let(::parseTransition)
        return ShieldStatus(
            enabled = obj.boolOr("enabled", true),
            currentMode = obj.strOr("currentMode", "OBSERVE").uppercase(),
            recommendedMode = obj.strOr("recommendedMode", "OBSERVE").uppercase(),
            riskScore = obj.intOr("riskScore"),
            kernelHeat = obj.intOr("kernelHeat"),
            kernelResonance = obj.intOr("kernelResonance"),
            primaryOffenderIp = obj.str("primaryOffenderIp"),
            deterrenceMessage = obj.str("deterrenceMessage"),
            topOffenders = obj.arr("topOffenders").mapNotNull { (it as? JsonObject)?.let(::parseOffender) },
            lastTransition = lastTransition,
            raw = obj,
        )
    }

    fun parseTransition(obj: JsonObject): ShieldTransition = ShieldTransition(
        mode = obj.str("mode").uppercase(),
        reason = obj.str("reason"),
        riskScore = obj.intOr("riskScore"),
        kernelHeat = obj.intOr("kernelHeat"),
        timestamp = obj.longOr("timestamp"),
        actions = obj.arr("actions").map { it.compactText(160) },
    )

    fun parseModule(obj: JsonObject): ModuleInfo = ModuleInfo(
        id = obj.str("id"),
        name = obj.str("name"),
        status = obj.str("status"),
        summary = obj.str("summary"),
        signal = obj.intOr("signal"),
    )

    fun parseAuditFeed(obj: JsonObject): AuditFeed = AuditFeed(
        events = obj.arr("events").mapNotNull { (it as? JsonObject)?.let(::parseAuditEvent) },
        networkIncidents = obj.arr("networkIncidents").mapNotNull { (it as? JsonObject)?.let(::parseIncident) },
        shieldTransitions = obj.arr("shieldTransitions").mapNotNull { (it as? JsonObject)?.let(::parseTransition) },
        activeAlerts = obj.arr("activeAlerts").mapNotNull { (it as? JsonObject)?.let(::parseAlert) },
    )

    fun parseAuditEvent(obj: JsonObject): AuditEventInfo = AuditEventInfo(
        category = obj.str("category"),
        player = obj.str("player"),
        action = obj.str("action"),
        details = obj.str("details"),
        timestamp = obj.text("timestamp") ?: "",
    )

    fun parseAlert(obj: JsonObject): ActiveAlertInfo = ActiveAlertInfo(
        type = obj.str("type"),
        player = obj.str("player"),
        details = obj.str("details"),
        timestamp = obj.text("timestamp") ?: "",
        resolved = obj.boolOr("resolved"),
    )

    fun parseHealth(obj: JsonObject): HealthReport {
        val systemObj = obj.obj("system")
        val memoryObj = systemObj.obj("memory")
        val components = obj.obj("components").map { (key, value) ->
            val detail = value.asObj()
            val extras = detail.entries
                .filter { it.key != "status" }
                .joinToString(" · ") { "${it.key}=${it.value.compactText(60)}" }
            HealthComponent(
                id = key,
                status = detail.strOr("status", "UNKNOWN"),
                details = extras,
            )
        }
        return HealthReport(
            status = obj.strOr("status", "UNKNOWN"),
            timestamp = obj.longOr("timestamp"),
            uptimeSeconds = obj.longOr("uptimeSeconds"),
            version = obj.str("version"),
            components = components,
            javaVersion = systemObj.str("javaVersion"),
            availableProcessors = systemObj.intOr("availableProcessors"),
            systemCpuLoad = systemObj.doubleOr("systemCpuLoad"),
            processCpuLoad = systemObj.doubleOr("processCpuLoad"),
            heapUsedMB = systemObj.longOr("heapUsedMB"),
            heapMaxMB = systemObj.longOr("heapMaxMB"),
            memoryUsagePercent = memoryObj.doubleOr("usagePercent"),
            memoryUsedMB = memoryObj.longOr("usedMB"),
            memoryMaxMB = memoryObj.longOr("maxMB"),
        )
    }

    fun parseAgent(obj: JsonObject): AgentInfo = AgentInfo(
        id = obj.str("id"),
        type = obj.str("type"),
        status = obj.strOr("status", "UNKNOWN"),
        displayName = obj.strOr("displayName", obj.str("id")),
        version = obj.str("version"),
        minecraftVersion = obj.str("minecraftVersion"),
        serverBrand = obj.str("serverBrand"),
        capabilities = obj.strList("capabilities"),
        remoteAddress = obj.str("remoteAddress"),
        connectedAt = obj.longOrNull("connectedAt"),
        lastHeartbeatAt = obj.longOrNull("lastHeartbeatAt"),
        disconnectedAt = obj.longOrNull("disconnectedAt"),
        tps = obj.doubleOrNull("tps"),
        onlinePlayers = obj.intOrNull("onlinePlayers"),
        uptimeSeconds = obj.longOrNull("uptimeSeconds"),
        metricsSource = obj.text("metricsSource"),
        lastError = obj.text("lastError"),
        eventCount = obj.intOr("eventCount"),
    )

    fun parseAgentEvent(obj: JsonObject): AgentEvent = AgentEvent(
        type = obj.str("type"),
        summary = obj.str("summary"),
        timestamp = obj.longOr("timestamp"),
    )

    fun parseAgentDetail(obj: JsonObject): AgentDetail {
        val agent = parseAgent(obj)
        return AgentDetail(
            agent = agent,
            connected = obj.boolOr("connected"),
            events = obj.arr("events").mapNotNull { (it as? JsonObject)?.let(::parseAgentEvent) },
        )
    }

    fun parseProfile(obj: JsonObject): ProfileInfo {
        val acpAgents = obj.arr("acpAgents").mapNotNull { (it as? JsonObject)?.str("id") }
        return ProfileInfo(
            id = obj.str("id"),
            name = obj.str("name"),
            description = obj.str("description"),
            version = obj.strOr("version", "1.0"),
            baseUrl = obj.obj("engine").str("baseUrl"),
            authMode = obj.obj("engine").str("authMode"),
            cwd = obj.obj("workspaces").str("cwd"),
            acpAgentIds = acpAgents,
            raw = obj,
        )
    }

    fun parseAcpAgent(obj: JsonObject): AcpAgentInfo = AcpAgentInfo(
        agentId = obj.str("agentId"),
        name = obj.strOr("name", obj.str("agentId")),
        profileId = obj.str("profileId"),
        adapterPreset = obj.str("adapterPreset"),
        permissionMode = obj.str("permissionMode"),
        running = obj.boolOr("running"),
        sessionId = obj.text("sessionId"),
        lastError = obj.text("lastError"),
        startedAt = obj.longOrNull("startedAt"),
    )

    fun parseAcpIntegration(obj: JsonObject): AcpIntegrationInfo = AcpIntegrationInfo(
        kind = obj.str("kind"),
        displayName = obj.strOr("displayName", obj.str("kind")),
        cliName = obj.str("cliName"),
        cliInstalled = obj.boolOr("cliInstalled"),
        cliPath = obj.text("cliPath"),
        cliVersion = obj.text("cliVersion"),
        adapterInstalled = obj.boolOr("adapterInstalled"),
        adapterPath = obj.text("adapterPath"),
        adapterVersion = obj.text("adapterVersion"),
        npxInstalled = obj.boolOr("npxInstalled"),
        npxPath = obj.text("npxPath"),
        launchMode = obj.strOr("launchMode", "UNAVAILABLE"),
        command = obj.str("command"),
        args = obj.strList("args"),
        packageName = obj.str("packageName"),
        ready = obj.boolOr("ready"),
        hint = obj.str("hint"),
        permissionModes = obj.strList("permissionModes").let {
            if (it.isEmpty()) listOf("READ_ONLY", "WORKSPACE_WRITE", "FULL_ACCESS") else it
        },
    )

    fun parsePromptResult(obj: JsonObject): PromptResult = PromptResult(
        status = obj.str("status"),
        agentId = obj.str("agentId"),
        sessionId = obj.str("sessionId"),
        text = obj.str("text"),
        stopReason = obj.str("stopReason"),
        eventCount = obj.intOr("eventCount"),
        toolCallCount = obj.intOr("toolCallCount"),
    )

    fun parseHookPolicy(obj: JsonObject): HookPolicyInfo = HookPolicyInfo(
        mode = obj.strOr("mode", "SUGGEST_ONLY"),
        minConfidenceForAutoApply = obj.doubleOr("minConfidenceForAutoApply", 0.88),
        minSeverityForAutoApply = obj.strOr("minSeverityForAutoApply", "high"),
        timeoutSeconds = obj.longOr("timeoutSeconds", 45L),
        cooldownSeconds = obj.longOr("cooldownSeconds", 30L),
        maxConcurrentRuns = obj.intOr("maxConcurrentRuns", 2),
    )

    fun parseHookDefinition(obj: JsonObject): HookDefinitionInfo = HookDefinitionInfo(
        id = obj.str("id"),
        name = obj.str("name"),
        point = HookPoints.normalize(obj.str("point")),
        enabled = obj.boolOr("enabled", true),
        agentId = obj.str("agentId"),
        promptTemplate = obj.str("promptTemplate"),
        description = obj.str("description"),
        policy = parseHookPolicy(obj.obj("policy")),
        updatedAt = obj.longOr("updatedAt"),
    )

    fun parseHookBootstrap(obj: JsonObject): HookBootstrap {
        val points = obj.arr("points").mapNotNull { item ->
            (item as? JsonObject)?.let { HookPointInfo(it.str("id"), it.str("title")) }
        }.let { if (it.isEmpty()) HookPoints.defaultPoints() else it }
        val modes = obj.strList("modes").let { if (it.isEmpty()) listOf("SUGGEST_ONLY", "AUTO_APPLY") else it }
        return HookBootstrap(
            points = points,
            modes = modes,
            status = obj.obj("status"),
            items = obj.arr("items").mapNotNull { (it as? JsonObject)?.let(::parseHookDefinition) },
        )
    }

    fun parseHookHistory(obj: JsonObject): HookHistoryItem = HookHistoryItem(
        id = obj.str("id"),
        hookId = obj.str("hookId"),
        point = HookPoints.normalize(obj.str("point")),
        agentId = obj.str("agentId"),
        sessionId = obj.str("sessionId"),
        success = obj.boolOr("success"),
        rawResponse = obj.str("rawResponse"),
        error = obj.str("error"),
        skippedReason = obj.str("skippedReason"),
        startedAt = obj.longOr("startedAt"),
        durationMs = obj.longOr("durationMs"),
        stopReason = obj.str("stopReason"),
    )

    fun parseIncident(obj: JsonObject): NetworkIncident = NetworkIncident(
        source = obj.str("source"),
        ip = obj.str("ip"),
        type = obj.str("type"),
        details = obj.str("details"),
        timestamp = obj.longOr("timestamp"),
        riskScore = obj.intOr("riskScore"),
    )

    /** 将 items 对象数组解析为 JsonObject 列表；同时兼容直接返回数组的接口。 */
    fun parseItems(element: JsonElement): List<JsonObject> {
        val array: JsonArray = when (element) {
            is JsonArray -> element
            is JsonObject -> element.arr("items")
            else -> JsonArray(emptyList())
        }
        return array.mapNotNull { it as? JsonObject }
    }
}
