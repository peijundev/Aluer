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

/** 创建 [AgentClient] 的 Java 友好工厂。 */
object AgentClients {
    @JvmStatic
    fun create(
        config: AgentConfig,
        handler: AgentCommandHandler,
        runtimeInfo: AgentRuntimeInfoSupplier,
        heartbeat: AgentHeartbeatSupplier,
    ): AgentClient = AgentClient(
        config = config,
        commandHandler = { command, requestId -> handler.handle(command, requestId) },
        runtimeInfoProvider = { runtimeInfo.get() },
        heartbeatMetricsProvider = { heartbeat.get() },
    )
}
