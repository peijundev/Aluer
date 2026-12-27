package com.aluer.acp

import com.aluer.protocol.acp.AcpToolCallInfo
import com.aluer.protocol.acp.PermissionOption
import com.aluer.protocol.acp.PermissionOptionKind
import com.aluer.protocol.acp.RequestPermissionOutcome
import com.aluer.protocol.acp.SessionRequestPermissionParams
import com.aluer.protocol.acp.SessionRequestPermissionResponse
import com.aluer.protocol.acp.ToolKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * 默认权限审批模式。
 *
 * - [AUTO_ALLOW]：没有显式拒绝规则命中时自动选择允许选项；
 * - [AUTO_DENY]：没有显式允许规则命中时自动选择拒绝选项；
 * - [ASK]：仅由 allow/deny 规则自动决定，规则无法匹配时挂起等待外部审批回调。
 *
 * 规则优先级在所有模式下一致：**denyRules 优先于 allowRules，再优先于模式默认行为**，
 * 保证显式拒绝规则不会被 AUTO_ALLOW 绕过。
 */
enum class PermissionMode {
    AUTO_ALLOW,
    AUTO_DENY,
    ASK
}

/**
 * 权限匹配规则。
 *
 * 多个条件之间是 AND 关系（全部满足才命中）；所有条件都为空时表示匹配任何请求。
 * 规则设计为纯数据类，便于从 Profile/配置文件反序列化加载。
 *
 * @property toolKinds 允许的工具类型集合；为空表示不限制类型
 * @property titleContains 工具标题包含的子串（忽略大小写）；null 表示不限制标题
 * @property toolCallId 精确匹配的工具调用 id；null 表示不限制
 */
data class PermissionRule(
    val toolKinds: Set<ToolKind> = emptySet(),
    val titleContains: String? = null,
    val toolCallId: String? = null
) {
    /** 判断该规则是否命中给定工具调用快照。 */
    fun matches(toolCall: AcpToolCallInfo?): Boolean {
        if (toolKinds.isEmpty() && titleContains == null && toolCallId == null) return true
        if (toolKinds.isNotEmpty()) {
            val kind = toolCall?.kind ?: return false
            if (kind !in toolKinds) return false
        }
        if (titleContains != null) {
            val title = toolCall?.title ?: return false
            if (!title.contains(titleContains, ignoreCase = true)) return false
        }
        if (toolCallId != null) {
            if (toolCall?.toolCallId != toolCallId) return false
        }
        return true
    }
}

/**
 * 挂起中的权限请求快照，供外部审批界面展示并调用 resolve/resolveCancelled。
 *
 * @property requestId 客户端生成的权限请求唯一标识，供外部审批回填结果
 * @property sessionId 所属会话
 * @property toolCall 触发审批的工具调用信息
 * @property options Agent 提供的选项列表
 * @property createdAt 创建时间（epoch 毫秒），便于 UI 排序/超时展示
 */
data class PendingPermissionRequest(
    val requestId: String,
    val sessionId: String,
    val toolCall: AcpToolCallInfo?,
    val options: List<PermissionOption>,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 权限代理抽象。
 *
 * AcpClient 收到 Agent 的 session/request_permission 后调用 [requestPermission]，
 * 由实现决定自动审批还是挂起等待外部（UI/网关）通过 [resolve] / [resolveCancelled] 回填。
 */
interface PermissionHandler {
    /** 当前挂起中的权限请求列表，变化时推送新快照。 */
    val pending: StateFlow<List<PendingPermissionRequest>>

    /**
     * 处理一次权限请求并返回最终 outcome。
     *
     * 自动策略能决定时立即返回；需要人工审批时挂起直到外部 resolve 或会话取消。
     */
    suspend fun requestPermission(params: SessionRequestPermissionParams): SessionRequestPermissionResponse

    /**
     * 外部审批回填：选择指定 optionId。
     *
     * @return true 表示已成功完成对应挂起请求；false 表示 requestId 不存在或 optionId 非法
     */
    fun resolve(requestId: String, optionId: String): Boolean

    /**
     * 外部审批回填：取消该权限请求（对应 outcome=cancelled）。
     *
     * @return true 表示已成功完成；false 表示 requestId 不存在
     */
    fun resolveCancelled(requestId: String): Boolean

    /**
     * 取消所有挂起权限请求（可按会话过滤），向 Agent 返回 cancelled。
     *
     * 用于 session/cancel、prompt 取消与客户端关闭；返回被取消的请求数量。
     */
    fun cancelAll(sessionId: String? = null): Int
}

/**
 * 默认权限代理实现。
 *
 * 决策流程：
 * 1. denyRules 中任一规则命中 -> 选择拒绝选项（优先 reject_once，其次 reject_always）；
 * 2. allowRules 中任一规则命中 -> 选择允许选项（优先 allow_once，其次 allow_always）；
 * 3. 按 [mode]：AUTO_ALLOW 选允许、AUTO_DENY 选拒绝；
 * 4. 仍无法决定（模式为 ASK）-> 注册挂起请求并通过 [onPending] 通知外部，挂起等待 resolve。
 *
 * 若决定允许/拒绝但 Agent 未提供对应类别选项，则返回 cancelled，避免违背策略选择相反结果。
 *
 * @property mode 默认审批模式
 * @property allowRules 允许规则列表
 * @property denyRules 拒绝规则列表
 * @property onPending 新挂起请求时的通知回调（在锁外调用，可安全地调用 resolve 等方法）
 */
class DefaultPermissionHandler(
    val mode: PermissionMode = PermissionMode.ASK,
    val allowRules: List<PermissionRule> = emptyList(),
    val denyRules: List<PermissionRule> = emptyList(),
    private val onPending: ((PendingPermissionRequest) -> Unit)? = null
) : PermissionHandler {

    private val lock = Any()
    private val requestCounter = AtomicLong(0)

    /** 挂起请求表；使用 LinkedHashMap 保持注册顺序，便于 UI 展示。 */
    private val pendingMap = LinkedHashMap<String, PendingEntry>()

    private val mutablePending = MutableStateFlow<List<PendingPermissionRequest>>(emptyList())
    override val pending: StateFlow<List<PendingPermissionRequest>> = mutablePending.asStateFlow()

    private class PendingEntry(
        val request: PendingPermissionRequest,
        val deferred: CompletableDeferred<SessionRequestPermissionResponse>
    )

    override suspend fun requestPermission(params: SessionRequestPermissionParams): SessionRequestPermissionResponse {
        decideAutomatically(params)?.let { return it }

        val request = PendingPermissionRequest(
            requestId = "perm-${requestCounter.incrementAndGet()}",
            sessionId = params.sessionId,
            toolCall = params.toolCall,
            options = params.options
        )
        val deferred = CompletableDeferred<SessionRequestPermissionResponse>()
        synchronized(lock) {
            pendingMap[request.requestId] = PendingEntry(request, deferred)
            publishPendingLocked()
        }
        // 回调在锁外执行，允许外部在回调中直接调用 resolve 或查询 pending
        try {
            onPending?.invoke(request)
        } catch (e: Throwable) {
            // 外部回调异常不应让权限请求永久悬挂：移除挂起项并按取消处理
            removePending(request.requestId)
            return SessionRequestPermissionResponse(RequestPermissionOutcome.Cancelled)
        }
        return try {
            deferred.await()
        } finally {
            removePending(request.requestId)
        }
    }

    override fun resolve(requestId: String, optionId: String): Boolean {
        val entry = synchronized(lock) {
            val existing = pendingMap[requestId] ?: return false
            if (existing.request.options.none { it.optionId == optionId }) return false
            pendingMap.remove(requestId)
            publishPendingLocked()
            existing
        }
        return entry.deferred.complete(
            SessionRequestPermissionResponse(RequestPermissionOutcome.Selected(optionId))
        )
    }

    override fun resolveCancelled(requestId: String): Boolean {
        val entry = synchronized(lock) {
            val existing = pendingMap[requestId] ?: return false
            pendingMap.remove(requestId)
            publishPendingLocked()
            existing
        }
        return entry.deferred.complete(
            SessionRequestPermissionResponse(RequestPermissionOutcome.Cancelled)
        )
    }

    override fun cancelAll(sessionId: String?): Int {
        val entries = synchronized(lock) {
            val matched = pendingMap.values.filter { sessionId == null || it.request.sessionId == sessionId }
            matched.forEach { pendingMap.remove(it.request.requestId) }
            if (matched.isNotEmpty()) publishPendingLocked()
            matched
        }
        var count = 0
        entries.forEach { entry ->
            if (entry.deferred.complete(SessionRequestPermissionResponse(RequestPermissionOutcome.Cancelled))) {
                count++
            }
        }
        return count
    }

    /** 仅移除仍存在的挂起项（resolve/cancelAll 可能已先移除），并刷新对外快照。 */
    private fun removePending(requestId: String) {
        synchronized(lock) {
            if (pendingMap.remove(requestId) != null) {
                publishPendingLocked()
            }
        }
    }

    /** 在持有 [lock] 时发布不可变列表快照，保证外部永远看到一致状态。 */
    private fun publishPendingLocked() {
        mutablePending.value = pendingMap.values.map { it.request }
    }

    /**
     * 应用显式规则与模式进行自动决策。
     *
     * @return 决策结果；null 表示需要挂起等待外部审批
     */
    private fun decideAutomatically(params: SessionRequestPermissionParams): SessionRequestPermissionResponse? {
        val toolCall = params.toolCall
        if (denyRules.any { it.matches(toolCall) }) {
            return rejectResponse(params.options)
        }
        if (allowRules.any { it.matches(toolCall) }) {
            return allowResponse(params.options)
        }
        return when (mode) {
            PermissionMode.AUTO_ALLOW -> allowResponse(params.options)
            PermissionMode.AUTO_DENY -> rejectResponse(params.options)
            PermissionMode.ASK -> null
        }
    }

    /** 选择允许类选项：优先一次性允许，避免策略被永久放大。 */
    private fun allowResponse(options: List<PermissionOption>): SessionRequestPermissionResponse {
        val option = options.firstOrNull { it.kind == PermissionOptionKind.ALLOW_ONCE }
            ?: options.firstOrNull { it.kind == PermissionOptionKind.ALLOW_ALWAYS }
            ?: options.firstOrNull { PermissionOptionKind.isAllow(it.kind) }
            ?: return SessionRequestPermissionResponse(RequestPermissionOutcome.Cancelled)
        return SessionRequestPermissionResponse(RequestPermissionOutcome.Selected(option.optionId))
    }

    /** 选择拒绝类选项：优先一次性拒绝。 */
    private fun rejectResponse(options: List<PermissionOption>): SessionRequestPermissionResponse {
        val option = options.firstOrNull { it.kind == PermissionOptionKind.REJECT_ONCE }
            ?: options.firstOrNull { it.kind == PermissionOptionKind.REJECT_ALWAYS }
            ?: options.firstOrNull { PermissionOptionKind.isReject(it.kind) }
            ?: return SessionRequestPermissionResponse(RequestPermissionOutcome.Cancelled)
        return SessionRequestPermissionResponse(RequestPermissionOutcome.Selected(option.optionId))
    }
}
