package com.aluer.agent.plugin.common

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.client.AgentHeartbeatMetrics
import com.aluer.agent.plugin.client.AgentRuntimeInfo
import com.aluer.agent.plugin.config.AgentConfig
import com.aluer.protocol.agent.AgentCommandPayload
import com.aluer.protocol.agent.AgentCommandResultPayload

/** Java 友好的命令处理器接口（供 Fabric/Forge/NeoForge 原生 Agent Mod 使用）。 */
fun interface AgentCommandHandler {
    fun handle(command: AgentCommandPayload, requestId: String): AgentCommandResultPayload
}

/** Java 友好的运行时信息提供器。 */
fun interface AgentRuntimeInfoSupplier {
    fun get(): AgentRuntimeInfo
}

/** Java 友好的心跳指标提供器。 */
fun interface AgentHeartbeatSupplier {
    fun get(): AgentHeartbeatMetrics
}

/** Java 友好的配置更新持久化回调（供 CONFIG_SYNC / 本地 reload 使用）。 */
fun interface AgentConfigUpdateListener {
    fun onConfigUpdated(config: AgentConfig)
}

/** 创建 [AgentClient] 的 Java 友好工厂。 */
object AgentClients {
    @JvmStatic
    fun create(
        config: AgentConfig,
        handler: AgentCommandHandler,
        runtimeInfo: AgentRuntimeInfoSupplier,
        heartbeat: AgentHeartbeatSupplier,
    ): AgentClient = create(config, handler, runtimeInfo, heartbeat, AgentConfigUpdateListener { })

    @JvmStatic
    fun create(
        config: AgentConfig,
        handler: AgentCommandHandler,
        runtimeInfo: AgentRuntimeInfoSupplier,
        heartbeat: AgentHeartbeatSupplier,
        configListener: AgentConfigUpdateListener,
    ): AgentClient = AgentClient(
        config = config,
        commandHandler = { command, requestId -> handler.handle(command, requestId) },
        runtimeInfoProvider = { runtimeInfo.get() },
        heartbeatMetricsProvider = { heartbeat.get() },
        onConfigUpdated = { updated -> configListener.onConfigUpdated(updated) },
    )
}
