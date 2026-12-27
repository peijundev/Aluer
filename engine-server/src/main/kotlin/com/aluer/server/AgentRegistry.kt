package com.aluer.server

import com.aluer.protocol.agent.AgentHandshakePayload
import com.aluer.protocol.agent.AgentHeartbeatPayload
import com.aluer.protocol.agent.AgentMetricsPayload
import org.springframework.stereotype.Component
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一 Agent 注册表。
 *
 * <p>WHY：旧实现只在 WebSocket 会话 Map 里保存连接，管理界面无法查看 Agent 版本、能力、
 * 最近心跳与事件轨迹，也无法为后续 ACP Agent 提供统一模型。本注册表同时承载
 * MINECRAFT（Bukkit 插件 Agent）与 ACP（本机 ACP Agent）两类 Agent 的元数据、状态与近期事件，
 * 供 REST API 与管理界面统一展示。</p>
 *
 * <p>所有写操作在同一把锁内完成，避免心跳线程与 WebSocket 回调并发修改记录与事件环形缓冲；
 * 读操作返回不可变快照（Map/List），调用方无法篡改内部状态。</p>
 */
@Component
class AgentRegistry {

    /** Agent 类型：Minecraft 服务端插件 Agent 或本机 ACP Agent。 */
    enum class AgentType { MINECRAFT, ACP }

    /** Agent 在线状态。 */
    enum class AgentStatus { ONLINE, OFFLINE, ERROR }

    /** 单条近期事件记录（用于管理界面展示 Agent 行为轨迹）。 */
    data class AgentEventEntry(
        val type: String,
        val summary: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    /** Agent 内部可变记录；仅在锁保护下读写。 */
    private class AgentRecord(
        val id: String,
        val type: AgentType,
        var status: AgentStatus = AgentStatus.OFFLINE,
        var version: String = "",
        var minecraftVersion: String = "",
        var serverBrand: String = "",
        var capabilities: List<String> = emptyList(),
        var remoteAddress: String = "",
        var connectedAt: Long? = null,
        var lastHeartbeatAt: Long? = null,
        var disconnectedAt: Long? = null,
        var tps: Double? = null,
        var onlinePlayers: Int? = null,
        var uptimeSeconds: Long? = null,
        var metricsSource: String? = null,
        var lastError: String? = null,
        var displayName: String = ""
    ) {
        val events: ArrayDeque<AgentEventEntry> = ArrayDeque()
    }

    private val lock = Any()
    private val agents = ConcurrentHashMap<String, AgentRecord>()

    /** 单个 Agent 保留的最大近期事件数，避免长期运行导致内存无限增长。 */
    private val maxEventsPerAgent = 100

    /**
     * 注册或更新一个 Minecraft 插件 Agent（握手成功后调用）。
     *
     * @param agentId 连接查询参数中的 Agent 标识
     * @param handshake 已校验的握手载荷
     * @param remoteAddress 对端地址（仅用于展示）
     * @param now 事件时间戳（epoch 毫秒），便于测试注入
     */
    fun registerMinecraft(
        agentId: String,
        handshake: AgentHandshakePayload,
        remoteAddress: String,
        now: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val record = agents.getOrPut(agentId) { AgentRecord(agentId, AgentType.MINECRAFT) }
            record.status = AgentStatus.ONLINE
            record.version = handshake.agentVersion
            record.minecraftVersion = handshake.minecraftVersion
            record.serverBrand = handshake.serverBrand
            record.capabilities = handshake.capabilities.toList()
            record.remoteAddress = remoteAddress
            record.connectedAt = now
            record.lastHeartbeatAt = now
            record.disconnectedAt = null
            record.lastError = null
            appendEventLocked(record, "HANDSHAKE", "connected from $remoteAddress, version=${handshake.agentVersion}")
        }
    }

    /**
     * 注册或更新一个 ACP Agent（供 M3 阶段 ACP 会话管理接入使用）。
     */
    fun registerAcp(
        agentId: String,
        displayName: String,
        version: String = "",
        capabilities: List<String> = emptyList(),
        now: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val record = agents.getOrPut(agentId) { AgentRecord(agentId, AgentType.ACP) }
            record.status = AgentStatus.ONLINE
            record.displayName = displayName
            record.version = version
            record.capabilities = capabilities.toList()
            record.connectedAt = now
            record.lastHeartbeatAt = now
            record.disconnectedAt = null
            record.lastError = null
            appendEventLocked(record, "ACP_STARTED", "agent $displayName started")
        }
    }

    /** 更新心跳并刷新摘要指标（TPS/在线人数/运行时长）。 */
    fun updateHeartbeat(
        agentId: String,
        heartbeat: AgentHeartbeatPayload,
        now: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val record = agents[agentId] ?: return
            record.lastHeartbeatAt = now
            heartbeat.tps?.let { record.tps = it }
            record.onlinePlayers = heartbeat.onlinePlayers
            record.uptimeSeconds = heartbeat.uptimeSeconds
        }
    }

    /** 更新 Agent 上报的指标数据，同时刷新最近活跃时间。 */
    fun updateMetrics(
        agentId: String,
        metrics: AgentMetricsPayload,
        now: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val record = agents[agentId] ?: return
            record.lastHeartbeatAt = now
            record.tps = metrics.tps
            record.onlinePlayers = metrics.onlinePlayers
            record.metricsSource = metrics.source
            if (metrics.uptimeSeconds > 0) {
                record.uptimeSeconds = metrics.uptimeSeconds
            }
        }
    }

    /** 标记 Agent 离线（连接关闭或异常断开时调用）。 */
    fun markOffline(agentId: String, reason: String = "", now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val record = agents[agentId] ?: return
            record.status = AgentStatus.OFFLINE
            record.disconnectedAt = now
            if (reason.isNotBlank()) {
                record.lastError = reason
            }
            appendEventLocked(record, "DISCONNECTED", reason.ifBlank { "connection closed" })
        }
    }

    /** 标记 Agent 处于错误状态（认证失败、协议不支持等）。 */
    fun markError(agentId: String, error: String, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val record = agents.getOrPut(agentId) { AgentRecord(agentId, AgentType.MINECRAFT) }
            record.status = AgentStatus.ERROR
            record.lastError = error
            record.disconnectedAt = now
            appendEventLocked(record, "ERROR", error)
        }
    }

    /** 记录一条 Agent 事件（事件/告警/命令结果等），超出上限时淘汰最旧记录。 */
    fun recordEvent(agentId: String, type: String, summary: String, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val record = agents[agentId] ?: return
            record.lastHeartbeatAt = maxOf(record.lastHeartbeatAt ?: 0L, now)
            appendEventLocked(record, type, summary)
        }
    }

    /** 记录最近一次错误信息但不改变在线状态。 */
    fun recordError(agentId: String, error: String) {
        synchronized(lock) {
            agents[agentId]?.lastError = error
        }
    }

    /** 返回指定 Agent 的摘要信息；不存在时返回 null。 */
    fun getAgent(agentId: String): Map<String, Any?>? {
        synchronized(lock) {
            val record = agents[agentId] ?: return null
            return toMapLocked(record)
        }
    }

    /** 返回全部 Agent 摘要列表（按 id 排序，保证接口输出稳定）。 */
    fun listAgents(): List<Map<String, Any?>> {
        synchronized(lock) {
            return agents.values.sortedBy { it.id }.map { toMapLocked(it) }
        }
    }

    /** 返回指定 Agent 的近期事件（最新的在前，最多 limit 条）。 */
    fun getAgentEvents(agentId: String, limit: Int = 50): List<Map<String, Any?>> {
        synchronized(lock) {
            val record = agents[agentId] ?: return emptyList()
            val safeLimit = limit.coerceIn(1, maxEventsPerAgent)
            return record.events.asSequence()
                .toList()
                .asReversed()
                .take(safeLimit)
                .map { mapOf("type" to it.type, "summary" to it.summary, "timestamp" to it.timestamp) }
        }
    }

    /** 当前在线 Agent 数量（可按类型过滤）。 */
    fun countOnline(type: AgentType? = null): Int {
        synchronized(lock) {
            return agents.values.count {
                it.status == AgentStatus.ONLINE && (type == null || it.type == type)
            }
        }
    }

    /** 移除指定 Agent 的全部记录（测试与重置场景使用）。 */
    fun clear() {
        synchronized(lock) {
            agents.clear()
        }
    }

    private fun appendEventLocked(record: AgentRecord, type: String, summary: String) {
        val entry = AgentEventEntry(type, truncate(summary))
        record.events.addLast(entry)
        while (record.events.size > maxEventsPerAgent) {
            record.events.removeFirst()
        }
    }

    private fun truncate(text: String): String =
        if (text.length <= 256) text else text.substring(0, 253) + "..."

    private fun toMapLocked(record: AgentRecord): Map<String, Any?> = linkedMapOf(
        "id" to record.id,
        "type" to record.type.name,
        "status" to record.status.name,
        "displayName" to record.displayName.ifBlank { record.id },
        "version" to record.version,
        "minecraftVersion" to record.minecraftVersion,
        "serverBrand" to record.serverBrand,
        "capabilities" to record.capabilities,
        "remoteAddress" to record.remoteAddress,
        "connectedAt" to record.connectedAt,
        "lastHeartbeatAt" to record.lastHeartbeatAt,
        "disconnectedAt" to record.disconnectedAt,
        "tps" to record.tps,
        "onlinePlayers" to record.onlinePlayers,
        "uptimeSeconds" to record.uptimeSeconds,
        "metricsSource" to record.metricsSource,
        "lastError" to record.lastError,
        "eventCount" to record.events.size
    )
}
