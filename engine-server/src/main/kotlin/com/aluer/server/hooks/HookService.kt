package com.aluer.server.hooks

import com.aluer.audit.SecurityAuditService
import com.aluer.hooks.HookAnalysis
import com.aluer.hooks.HookAiPort
import com.aluer.hooks.HookAutonomyDirective
import com.aluer.hooks.HookContext
import com.aluer.hooks.HookDefinition
import com.aluer.hooks.HookDefinitionStore
import com.aluer.hooks.HookMode
import com.aluer.hooks.HookPoint
import com.aluer.hooks.HookPolicy
import com.aluer.hooks.HookPromptRenderer
import com.aluer.hooks.HookResultParser
import com.aluer.hooks.HookRunHistory
import com.aluer.hooks.HookRunRecord
import com.aluer.model.AlertEvent
import com.aluer.server.acp.AcpEngineService
import com.aluer.server.acp.AcpPromptOutcome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hook 执行服务：把原内置模型调用场景统一迁移到 ACP Hooks。
 *
 * <p>WHY：M3 阶段移除内置大模型 后，告警分析、健康评估、自治决策与自定义问答不再是
 * 引擎内的 HTTP 模型调用，而是由可配置的 Hook 定义驱动 ACP Agent（Claude Code / Codex 等）
 * 完成。本服务负责：
 * 1. 管理 Hook 定义的 CRUD（委托 [HookDefinitionStore]）与运行历史；
 * 2. 按触发点选择已启用的 Hook、渲染提示模板、以策略允许的超时调用 ACP Agent；
 * 3. 把 ACP 回复解析为结构化分析/自治决策，并执行冷却与并发限制；
 * 4. 在未配置 Hook 或 Agent 不可用时返回 null（调用方走确定性规则降级），不抛致命异常。</p>
 */
@Service
class HookService(
    private val acpEngineService: AcpEngineService,
    private val stateRepository: HookStateRepository,
) : HookAiPort {
    private val logger = LoggerFactory.getLogger(HookService::class.java)

    @field:Autowired(required = false)
    private var auditService: SecurityAuditService? = null

    private val store = HookDefinitionStore()
    private val history = HookRunHistory(capacity = 200)

    init {
        restoreState()
    }

    /** 异步 Hook 执行线程池（守护线程，避免阻塞告警处理链路）。 */
    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "aluer-hook-worker").apply { isDaemon = true }
    }

    private val lastRunAt = ConcurrentHashMap<String, Long>()
    private val runningCount = ConcurrentHashMap<String, AtomicInteger>()

    // ─── 定义管理 ──────────────────────────────────────

    fun listDefinitions(): List<HookDefinition> = store.list()

    fun getDefinition(id: String): HookDefinition? = store.get(id)

    fun saveDefinition(definition: HookDefinition): HookDefinition {
        val saved = store.save(definition)
        persistState()
        audit("HOOK_SAVED", "hook=${saved.id} point=${saved.point.id} agent=${saved.agentId.ifBlank { "unbound" }} enabled=${saved.enabled}")
        return saved
    }

    fun deleteDefinition(id: String): Boolean {
        val removed = store.delete(id)
        if (removed) {
            persistState()
            audit("HOOK_DELETED", "hook=$id")
        }
        return removed
    }

    fun recentRuns(limit: Int = 50): List<HookRunRecord> = history.recent(limit)

    override fun hasEnabledHook(point: HookPoint): Boolean = enabledDefinition(point) != null

    /** 返回某触发点下第一个可执行的 Hook 定义（必须已绑定 agentId）。 */
    fun enabledDefinition(point: HookPoint, agentOverride: String? = null): HookDefinition? {
        val candidates = store.enabledFor(point)
        if (agentOverride != null) {
            return candidates.firstOrNull { it.agentId.ifBlank { "" } == agentOverride }
        }
        return candidates.firstOrNull { it.agentId.isNotBlank() }
    }

    /** 当前 Hook 系统的摘要状态，供健康检查与管理界面展示。 */
    override fun statusSummary(): Map<String, Any?> {
        val definitions = store.list()
        return linkedMapOf(
            "enabled" to definitions.any { it.enabled },
            "definitionCount" to definitions.size,
            "enabledCount" to definitions.count { it.enabled },
            "runningAcpAgents" to acpEngineService.runningAgentCount(),
            "recentRuns" to history.recent(20).size,
            "configuredPoints" to definitions.filter { it.enabled }.map { it.point.id }.distinct()
        )
    }

    // ─── 原内置模型调用场景迁移入口 ──────────────────

    /**
     * 告警分析（异步）：对应旧内置告警分析异步调用。
     *
     * 未配置 alert.analyze Hook 时返回 null 完成的 Future，调用方静默走确定性路径。
     */
    fun analyzeAlert(alert: AlertEvent): CompletableFuture<HookAnalysis?> {
        val definition = enabledDefinition(HookPoint.ALERT_ANALYZE) ?: return CompletableFuture.completedFuture(null)
        val fields = linkedMapOf<String, Any?>(
            "alertType" to alert.type?.name,
            "message" to alert.message,
            "source" to alert.source,
            "confidence" to alert.confidence,
            "rootCause" to alert.rootCause,
            "suggestedAction" to alert.suggestedAction,
            "timestamp" to System.currentTimeMillis()
        )
        return CompletableFuture.supplyAsync({
            executeAndParse(definition, fields)
        }, executor)
    }

    /**
     * 告警分析（阻塞）：供需要同步结果的场景使用。
     */
    fun analyzeAlertBlocking(alert: AlertEvent): HookAnalysis? {
        val definition = enabledDefinition(HookPoint.ALERT_ANALYZE) ?: return null
        val fields = linkedMapOf<String, Any?>(
            "alertType" to alert.type?.name,
            "message" to alert.message,
            "source" to alert.source,
            "confidence" to alert.confidence,
            "rootCause" to alert.rootCause,
            "suggestedAction" to alert.suggestedAction
        )
        return executeAndParse(definition, fields)
    }

    /** 服务器健康报告（阻塞，供调度线程与健康接口调用）。 */
    override fun healthReport(context: Map<String, Any?>): HookAnalysis? {
        val definition = enabledDefinition(HookPoint.HEALTH_REPORT) ?: return null
        return executeAndParse(definition, context)
    }

    /** 自治防御决策（阻塞，超时受 Hook 策略控制）。 */
    override fun planAutonomy(context: Map<String, Any?>): HookAutonomyDirective? {
        val definition = enabledDefinition(HookPoint.AUTONOMY_PLAN) ?: return null
        val outcome = executeHook(definition, context) ?: return null
        return HookResultParser.parseAutonomyDirective(outcome.text)
    }

    /** 自定义问答（供 CLI 与管理界面使用）。 */
    override fun ask(question: String): String? {
        val definition = enabledDefinition(HookPoint.CUSTOM_ASK) ?: return null
        val fields = linkedMapOf<String, Any?>("question" to question)
        return executeHook(definition, fields)?.text
    }

    /** 诊断测试：对指定 Hook 执行一次测试触发并返回运行记录。 */
    fun testHook(hookId: String): HookRunRecord {
        val definition = store.get(hookId) ?: throw IllegalArgumentException("未找到 Hook: $hookId")
        val context = mapOf(
            "test" to true,
            "hookId" to definition.id,
            "point" to definition.point.id,
            "timestamp" to System.currentTimeMillis()
        )
        val started = System.currentTimeMillis()
        val outcome = executeHook(definition, context)
        return outcome?.let { lastRecord(definition) } ?: HookRunRecord(
            id = UUID.randomUUID().toString(),
            hookId = definition.id,
            point = definition.point,
            agentId = definition.agentId,
            success = false,
            skippedReason = "Hook 未启用、未绑定 Agent 或处于冷却/并发限制",
            startedAt = started
        )
    }

    /** 停止后台执行器（Spring 容器关闭时调用）。 */
    @jakarta.annotation.PreDestroy
    fun shutdown() {
        executor.shutdownNow()
    }

    // ─── 内部执行逻辑 ──────────────────────────────────

    private fun executeAndParse(definition: HookDefinition, fields: Map<String, Any?>): HookAnalysis? {
        val outcome = executeHook(definition, fields) ?: return null
        return HookResultParser.parseAnalysis(outcome.text)
    }

    /** 最近一次执行记录（供 testHook 返回）；线程安全读取。 */
    private fun lastRecord(definition: HookDefinition): HookRunRecord? =
        history.recent(20).firstOrNull { it.hookId == definition.id && it.point == definition.point }

    /**
     * 执行单个 Hook 定义：冷却/并发检查 → 渲染提示 → 调用 ACP Agent → 记录历史与审计。
     *
     * @return ACP 执行结果；被跳过或失败时返回 null
     */
    private fun executeHook(definition: HookDefinition, fields: Map<String, Any?>): AcpPromptOutcome? {
        if (!definition.enabled || definition.agentId.isBlank()) {
            logger.debug("Hook {} 跳过：未启用或未绑定 ACP Agent", definition.id)
            return null
        }
        val now = System.currentTimeMillis()
        val last = lastRunAt[definition.id]
        if (last != null && now - last < definition.policy.cooldownSeconds * 1000L) {
            logger.debug("Hook {} 跳过：处于冷却期", definition.id)
            return null
        }
        val counter = runningCount.computeIfAbsent(definition.id) { AtomicInteger(0) }
        if (counter.get() >= definition.policy.maxConcurrentRuns) {
            logger.debug("Hook {} 跳过：并发达到上限", definition.id)
            return null
        }
        counter.incrementAndGet()
        lastRunAt[definition.id] = now
        val started = System.currentTimeMillis()
        var outcome: AcpPromptOutcome? = null
        try {
            val contextJson = toJsonString(fields)
            val stringFields = fields.mapValues { (_, value) -> value?.toString().orEmpty() }
            val prompt = HookPromptRenderer.render(
                definition,
                HookContext(point = definition.point, fields = stringFields, contextJson = contextJson)
            )
            outcome = acpEngineService.runPrompt(
                agentId = definition.agentId,
                prompt = prompt,
                timeoutSeconds = definition.policy.timeoutSeconds
            )
            history.add(
                HookRunRecord(
                    id = UUID.randomUUID().toString(),
                    hookId = definition.id,
                    point = definition.point,
                    agentId = definition.agentId,
                    sessionId = outcome.sessionId,
                    success = true,
                    rawResponse = outcome.text,
                    startedAt = started,
                    durationMs = System.currentTimeMillis() - started,
                    stopReason = outcome.stopReason
                )
            )
            persistState()
            audit("HOOK_EXECUTED", "hook=${definition.id} agent=${definition.agentId} stop=${outcome.stopReason} durationMs=${System.currentTimeMillis() - started}")
            return outcome
        } catch (e: Exception) {
            logger.warn("Hook {} 执行失败: {}", definition.id, e.message)
            history.add(
                HookRunRecord(
                    id = UUID.randomUUID().toString(),
                    hookId = definition.id,
                    point = definition.point,
                    agentId = definition.agentId,
                    success = false,
                    error = e.message,
                    startedAt = started,
                    durationMs = System.currentTimeMillis() - started
                )
            )
            persistState()
            audit("HOOK_FAILED", "hook=${definition.id} agent=${definition.agentId} error=${e.message}")
            return null
        } finally {
            counter.decrementAndGet()
        }
    }

    /** 将任意字段 Map 转为 JSON 字符串，作为 Hook 模板的 {{contextJson}} 数据。 */
    private fun toJsonString(fields: Map<String, Any?>): String =
        buildJsonObject {
            for ((key, value) in fields) {
                put(key, toJsonElement(value))
            }
        }.toString()

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Map<*, *> -> buildJsonObject {
            for ((k, v) in value) {
                if (k != null) put(k.toString(), toJsonElement(v))
            }
        }
        is Collection<*> -> buildJsonArray { value.forEach { add(toJsonElement(it)) } }
        else -> JsonPrimitive(value.toString())
    }

    /** 启动时从 `<AluerDir>/data/state/hooks.json` 恢复定义与最近运行历史。 */
    private fun restoreState() {
        stateRepository.load()
            .onSuccess { snapshot ->
                if (snapshot.definitions.isNotEmpty()) store.restore(snapshot.definitions)
                if (snapshot.runs.isNotEmpty()) history.restore(snapshot.runs)
                if (snapshot.definitions.isNotEmpty() || snapshot.runs.isNotEmpty()) {
                    logger.info("已恢复 {} 个 Hook 定义与 {} 条运行记录", snapshot.definitions.size, snapshot.runs.size)
                }
            }
            .onFailure { e ->
                logger.warn("加载 Hook 持久化状态失败，将以空状态启动: {}", e.message)
            }
    }

    /** 将当前定义与运行历史原子落盘；失败只记录告警，不影响主流程。 */
    private fun persistState() {
        runCatching {
            // recent() 返回最新在前，落盘按从旧到新保存，恢复时顺序一致
            stateRepository.save(store.list(), history.recent(HISTORY_CAPACITY).reversed())
        }.onFailure { e ->
            logger.warn("保存 Hook 持久化状态失败: {}", e.message)
        }
    }

    private fun audit(action: String, details: String) {
        try {
            auditService?.logEvent("AI_HOOKS", "hooks", action, details)
        } catch (e: Exception) {
            logger.debug("写入 Hook 审计日志失败: {}", e.message)
        }
    }

    companion object {
        /** 与 [HookRunHistory] 默认容量保持一致，落盘时保留全部最近记录。 */
        private const val HISTORY_CAPACITY = 200
    }
}
