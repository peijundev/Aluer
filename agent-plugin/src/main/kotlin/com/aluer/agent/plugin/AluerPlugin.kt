package com.aluer.agent.plugin

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.agent.plugin.client.AgentHeartbeatMetrics
import com.aluer.agent.plugin.client.AgentRuntimeInfo
import com.aluer.agent.plugin.config.AgentConfig
import com.aluer.agent.plugin.listener.BlockEventListener
import com.aluer.agent.plugin.listener.ChatEventListener
import com.aluer.agent.plugin.listener.CombatEventListener
import com.aluer.agent.plugin.listener.CommandEventListener
import com.aluer.agent.plugin.listener.EntityEventListener
import com.aluer.agent.plugin.listener.InventoryEventListener
import com.aluer.agent.plugin.listener.PaperChatEventListener
import com.aluer.agent.plugin.listener.PlayerEventListener
import com.aluer.agent.plugin.listener.WorldEventListener
import com.aluer.platform.BukkitPlatform
import com.aluer.platform.MinecraftVersion
import com.aluer.platform.PlatformDetector
import com.aluer.platform.PlatformType
import com.aluer.platform.ServerPlatform
import com.aluer.protocol.agent.AgentMetricsPayload
import org.bukkit.Bukkit
import org.bukkit.command.CommandExecutor
import org.bukkit.command.TabCompleter
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask

/**
 * Aluer ServerUtility Agent 插件入口（协议 v2）。
 *
 * 作为 Bukkit/Paper 插件运行在 Minecraft 服务端 JVM 内，承担：
 * 1. 读取 config.yml 并解析为 [AgentConfig]（首次缺少 agent-id 时生成 UUID 并写回文件）；
 * 2. 创建 [BukkitCommandBridge] 执行引擎下发的 BAN_IP/KICK/EXECUTE 等命令；
 * 3. 创建 [AgentClient]（纯 Kotlin，协议 v2）连接引擎并维持心跳/重连；
 * 4. 注册 8 类 Bukkit 事件监听器，把玩家/战斗/聊天/命令/方块/物品栏/实体/区块事件实时上报；
 * 5. 注册 /aluer 系列管理命令；
 * 6. 启动异步定时指标任务，每 15 秒采集 TPS 与在线人数并上报 METRICS。
 *
 * 旧版 PacketEventListener 没有 @EventHandler，只是未接入调度的死代码；其包速率/TPS 采集职责
 * 由本类的本地指标任务统一承担，因此 M2 不再保留该监听器。
 */
class AluerPlugin : JavaPlugin() {

    /** 协议 v2 Agent 客户端，负责 WebSocket 连接、握手、心跳与消息收发 */
    private var agentClient: AgentClient? = null

    /** Bukkit 命令执行桥，负责把引擎命令落到服务端 API */
    private var commandBridge: BukkitCommandBridge? = null

    /** 运行时探测到的服务端平台信息 */
    private var platform: ServerPlatform? = null

    /** 解析后的 Agent 配置 */
    private var agentConfig: AgentConfig? = null

    /** 异步指标定时任务句柄，onDisable 时需要取消 */
    private var metricsTask: BukkitTask? = null

    /** Folia AsyncScheduler 定时任务句柄（反射获取，避免对旧 Paper API 编译期依赖） */
    private var foliaMetricsTask: Any? = null

    /** 已注册的监听器列表，便于停用时清理引用 */
    private val registeredListeners = mutableListOf<Listener>()

    /** 插件启用时间戳，用于指标与心跳的 uptimeSeconds */
    private var enableTimeMillis: Long = 0L

    override fun onLoad() {
        instance = this
        logger.info("══════════════════════════════════════════════")
        logger.info("  Aluer ServerUtility Agent v${description.version}（协议 v2）")
        logger.info("  轻量数据采集前端 — 连接外部 ServerGuard 引擎")
        logger.info("══════════════════════════════════════════════")
    }

    override fun onEnable() {
        val startMs = System.currentTimeMillis()
        enableTimeMillis = startMs

        // 1) 探测运行平台与版本（跨 Spigot/Paper/Purpur/Folia 及 1.12.2+ 全版本）；探测异常时兜底未知平台
        platform = runCatching { PlatformDetector.detect() }
            .getOrElse { error ->
                logger.warning("平台探测失败，使用未知平台兜底: ${error.message}")
                BukkitPlatform(PlatformType.UNKNOWN, null, "unknown")
            }
        val detectedPlatform = platform!!

        // 2) 读取并解析配置。saveDefaultConfig() 在 JAR 内缺失 config.yml 时会抛 IllegalArgumentException，
        //    这里容错处理：缺资源时保持默认配置，避免整个插件因配置缺失而启用失败。
        try {
            saveDefaultConfig()
        } catch (e: IllegalArgumentException) {
            logger.warning("插件 JAR 内未找到 config.yml，使用默认配置: ${e.message}")
        }
        val rawValues = config.getValues(false)
        val rawAgentId = rawValues[AgentConfig.KEY_AGENT_ID]?.toString()?.trim().orEmpty()
        val parsedConfig = AgentConfig.parse(rawValues)
        if (rawAgentId.isEmpty()) {
            // agent-id 为空白时解析阶段已生成 UUID；必须写回 config.yml，保证服务端重启后标识稳定
            config.set(AgentConfig.KEY_AGENT_ID, parsedConfig.agentId)
            saveConfig()
            logger.info("已生成新的 agent-id 并写回 config.yml: ${parsedConfig.agentId}")
        }
        agentConfig = parsedConfig

        // 3) 初始化命令执行桥与协议 v2 客户端
        val bridge = BukkitCommandBridge(this)
        commandBridge = bridge

        val runtimeInfoProvider: () -> AgentRuntimeInfo = {
            AgentRuntimeInfo(
                agentVersion = description.version,
                minecraftVersion = resolveMinecraftVersion(detectedPlatform),
                serverBrand = prettyBrand(detectedPlatform.type()),
                serverPort = runCatching { server.port }.getOrNull()
            )
        }
        val heartbeatMetricsProvider: () -> AgentHeartbeatMetrics = {
            val sample = sampleTps()
            AgentHeartbeatMetrics(
                tps = sample.tps,
                onlinePlayers = runCatching { server.onlinePlayers.size }.getOrDefault(0)
            )
        }

        val client = AgentClient(
            config = parsedConfig,
            commandHandler = { commandPayload, _ -> bridge.handle(commandPayload) },
            runtimeInfoProvider = runtimeInfoProvider,
            heartbeatMetricsProvider = heartbeatMetricsProvider,
            onConfigUpdated = { updated -> persistAgentConfig(updated) }
        )
        agentClient = client

        // 4) 注册 8 个事件监听器
        registerEventListeners(client)

        // 5) 注册 /aluer 系列命令
        registerCommands(client, bridge)

        // 6) 启动异步定时指标任务：每 15 秒采集一次 TPS 与在线人数并上报 METRICS
        startMetricsTask(client)

        // 7) 启动连接（异步，不阻塞服务端启动）
        client.connect()

        val elapsed = System.currentTimeMillis() - startMs
        logger.info("Agent 已在 ${elapsed}ms 内启用")
        logger.info("  平台: ${detectedPlatform.platformName()} (${detectedPlatform.rawVersion()})")
        logger.info(
            "  Minecraft: ${resolveMinecraftVersion(detectedPlatform)} " +
                "(supported=${detectedPlatform.isSupported()})"
        )
        logger.info("  Agent ID: ${parsedConfig.agentId}")
        logger.info("  引擎地址: ${parsedConfig.serverUrl}")
        logger.info("  事件监听器: ${registeredListeners.size} 个")
        logger.info("  命令: /aluer /aluerstatus /aluerplayers /aluerblock /aluerunblock /aluerscan /aluerwhitelist")
    }

    /**
     * 重新读取 config.yml 并热更新 AgentClient（供 /aluer reload 使用）。
     */
    fun reloadAgentConfig(): AgentConfig {
        reloadConfig()
        val rawValues = config.getValues(false)
        val rawAgentId = rawValues[AgentConfig.KEY_AGENT_ID]?.toString()?.trim().orEmpty()
        val parsed = AgentConfig.parse(rawValues)
        if (rawAgentId.isEmpty()) {
            config.set(AgentConfig.KEY_AGENT_ID, parsed.agentId)
            saveConfig()
        }
        agentConfig = parsed
        val current = agentClient
        if (current != null) {
            current.reconfigure(parsed)
        } else {
            persistAgentConfig(parsed)
        }
        return parsed
    }

    private fun persistAgentConfig(updated: AgentConfig) {
        runCatching {
            config.set(AgentConfig.KEY_SERVER_URL, updated.serverUrl)
            config.set(AgentConfig.KEY_TOKEN, updated.token)
            config.set(AgentConfig.KEY_AGENT_ID, updated.agentId)
            config.set(AgentConfig.KEY_LOG_OUTBOUND, updated.logOutbound)
            config.set(AgentConfig.KEY_HEARTBEAT_SECONDS, updated.heartbeatSeconds)
            config.set(AgentConfig.KEY_RECONNECT_MIN_SECONDS, updated.reconnectMinSeconds)
            config.set(AgentConfig.KEY_RECONNECT_MAX_SECONDS, updated.reconnectMaxSeconds)
            config.set(AgentConfig.KEY_QUEUE_CAPACITY, updated.queueCapacity)
            saveConfig()
            agentConfig = updated
        }.onFailure { logger.warning("持久化 Agent 配置失败: ${it.message}") }
    }

    override fun onDisable() {
        logger.info("正在关闭 Aluer Agent...")

        // 先取消定时指标任务，防止卸载过程中继续向已断开客户端发送
        metricsTask?.cancel()
        metricsTask = null
        foliaMetricsTask?.let { task -> runCatching { task.javaClass.getMethod("cancel").invoke(task) } }
        foliaMetricsTask = null

        // 注销本插件注册的全部事件监听器
        HandlerList.unregisterAll(this)
        registeredListeners.clear()

        // 断开协议 v2 客户端（停止调度、关闭 WebSocket）
        agentClient?.disconnect()

        instance = null
        logger.info("Agent 已停用")
    }

    /**
     * 注册 8 类 Bukkit 事件监听器。
     *
     * 每类监听器只依赖 [AgentClient]，彼此状态独立；事件中的 Bukkit 操作（取消事件等）
     * 都发生在服务端主线程/聊天线程，监听器不做跨线程阻塞调用。
     */
    private fun registerEventListeners(client: AgentClient) {
        val manager = server.pluginManager
        val chatListener = ChatEventListener(client)
        val listeners = mutableListOf<Listener>(
            PlayerEventListener(client),
            CombatEventListener(client),
            chatListener,
            CommandEventListener(client),
            BlockEventListener(client),
            InventoryEventListener(client),
            EntityEventListener(client),
            WorldEventListener(client)
        )
        // 现代 Paper 同时提供 AsyncChatEvent；仅在该类存在时注册，保持旧 Spigot 兼容。
        if (runCatching { Class.forName("io.papermc.paper.event.player.AsyncChatEvent") }.isSuccess) {
            listeners.add(PaperChatEventListener(chatListener))
        }
        for (listener in listeners) {
            manager.registerEvents(listener, this)
            registeredListeners.add(listener)
        }
    }

    /**
     * 注册插件命令执行器，并为全部命令挂载 Tab 补全器。
     */
    private fun registerCommands(client: AgentClient, bridge: BukkitCommandBridge) {
        val executor = AluerCommandExecutor(this, client, bridge)
        // 全部命令共享同一 CommandExecutor / TabCompleter，按命令名区分行为与候选词
        val commandExecutor: CommandExecutor = executor
        val tabCompleter: TabCompleter = executor
        val commandNames = listOf(
            "aluer",
            "aluerstatus",
            "aluerplayers",
            "aluerblock",
            "aluerunblock",
            "aluerscan",
            "aluerwhitelist"
        )
        for (name in commandNames) {
            val pluginCommand = getCommand(name) ?: continue
            pluginCommand.setExecutor(commandExecutor)
            pluginCommand.setTabCompleter(tabCompleter)
        }
    }

    /**
     * 启动异步定时指标任务。
     *
     * 每 15 秒（300 ticks）采集 TPS 与在线人数，构造 source="bukkit"（或 API 异常时 source="fallback"）
     * 的 [AgentMetricsPayload] 交给 AgentClient；客户端未认证时会自动进入有界队列。
     * 任务整体包 try/catch，任何一次采样异常都不允许取消后续周期执行。
     */
    private fun startMetricsTask(client: AgentClient) {
        val job = Runnable {
            try {
                val payload = collectMetrics()
                client.sendMetrics(payload)
            } catch (e: Throwable) {
                logger.warning("采集或发送指标失败: ${e.message}")
            }
        }
        metricsTask = try {
            server.scheduler.runTaskTimerAsynchronously(this, job, METRICS_INTERVAL_TICKS, METRICS_INTERVAL_TICKS)
        } catch (e: Throwable) {
            // Folia 不支持 BukkitScheduler 同步/传统调度：尝试反射 AsyncScheduler
            val scheduled = runCatching {
                val scheduler = server.javaClass.getMethod("getAsyncScheduler").invoke(server)
                val methods = scheduler.javaClass.methods.filter { it.name == "runAtFixedRate" && it.parameterCount == 4 }
                var task: Any? = null
                for (method in methods) {
                    val types = method.parameterTypes
                    val arg2 = when {
                        Runnable::class.java.isAssignableFrom(types[1]) -> job
                        java.util.function.Consumer::class.java.isAssignableFrom(types[1]) ->
                            java.util.function.Consumer<Any?> { job.run() }
                        else -> continue
                    }
                    task = method.invoke(scheduler, this, arg2, METRICS_INTERVAL_TICKS, METRICS_INTERVAL_TICKS)
                    break
                }
                task
            }.getOrNull()
            if (scheduled != null) {
                foliaMetricsTask = scheduled
                logger.info("检测到 Folia 调度器，已使用 AsyncScheduler 启动指标任务")
            } else {
                logger.warning("当前服务端不支持异步定时调度（Folia 兼容降级）: ${e.message}")
            }
            null
        }
    }

    /**
     * 采集当前服务器指标快照。
     *
     * TPS 直接调用 Bukkit/Paper 的 `Server#getTPS()`（Spigot/Paper 补丁 API）；
     * 在非 Paper 系服务端或 API 抛异常时回退为满速 20.0 且标记 source="fallback"，
     * 让引擎能够区分真实采样值与降级值。
     */
    private fun collectMetrics(): AgentMetricsPayload {
        val tpsSample = sampleTps()
        val online = runCatching { server.onlinePlayers.size }.getOrDefault(0)
        // 20 TPS 对应 50ms/tick；用 TPS 反推平均 tick 耗时，便于引擎展示负载
        val tickTime = if (tpsSample.tps > 0.0) 50.0 / tpsSample.tps else 50.0
        val uptimeSeconds = ((System.currentTimeMillis() - enableTimeMillis).coerceAtLeast(0L)) / 1000L
        return AgentMetricsPayload(
            tps = tpsSample.tps,
            onlinePlayers = online,
            connections = online,
            packetsPerSecond = null,
            tickTime = tickTime,
            source = tpsSample.source,
            uptimeSeconds = uptimeSeconds
        )
    }

    /**
     * 采样 TPS：成功调用服务端 API 且结果有效时 source="bukkit"，否则回退 20.0 且 source="fallback"。
     */
    private fun sampleTps(): TpsSample {
        return try {
            val values = server.getTPS()
            if (values != null && values.isNotEmpty() && values[0].isFinite()) {
                TpsSample(values[0].coerceAtLeast(0.0), "bukkit")
            } else {
                TpsSample(FALLBACK_TPS, "fallback")
            }
        } catch (e: Throwable) {
            // 原版 CraftBukkit/非 Spigot 系服务端没有 getTPS()，反射/直接调用会抛 NoSuchMethodError
            logger.fine("服务端 TPS API 不可用，回退 20.0: ${e.message}")
            TpsSample(FALLBACK_TPS, "fallback")
        }
    }

    /** 解析 Minecraft 版本字符串：优先取平台探测结果，其次从 Bukkit 版本串提取，最后兜底 unknown */
    private fun resolveMinecraftVersion(platformInfo: ServerPlatform): String {
        platformInfo.minecraftVersion()?.let { return it.toString() }
        val bukkitVersion = runCatching { Bukkit.getBukkitVersion() }.getOrNull()
        return MinecraftVersion.parse(bukkitVersion)?.toString() ?: "unknown"
    }

    /** 将平台枚举转换为握手协议中可读的服务端品牌名（Paper/Spigot/Purpur/Folia 等） */
    private fun prettyBrand(type: PlatformType): String = when (type) {
        PlatformType.PAPER -> "Paper"
        PlatformType.SPIGOT -> "Spigot"
        PlatformType.PURPUR -> "Purpur"
        PlatformType.FOLIA -> "Folia"
        PlatformType.VANILLA -> "CraftBukkit"
        PlatformType.GLOWSTONE -> "Glowstone"
        else -> type.name.lowercase().replaceFirstChar { ch -> ch.uppercase() }
    }

    // ─── 公开访问器 ──────────────────────────────────────────────

    /** 获取当前 Agent 客户端（未启用时为 null） */
    fun getAgentClient(): AgentClient? = agentClient

    /** 获取 Bukkit 命令执行桥 */
    fun getCommandBridge(): BukkitCommandBridge? = commandBridge

    /** 获取运行时探测到的服务端平台信息 */
    fun getPlatform(): ServerPlatform? = platform

    /** 获取解析后的插件配置 */
    fun getAgentConfig(): AgentConfig? = agentConfig

    /**
     * 判断 Agent 是否已连接引擎并完成握手认证。
     *
     * 旧版仅判断 WebSocket 是否连通；协议 v2 引入握手鉴权，只有认证成功后才算真正可用，
     * 因此这里以 isAuthenticated() 作为对外状态判断。
     */
    fun isServerConnected(): Boolean = agentClient?.isAuthenticated() == true

    /** 当前插件版本号，供管理命令展示 */
    fun getAgentVersion(): String = description.version

    /** 本地采样结果：tps 与来源标记（bukkit/fallback） */
    private data class TpsSample(val tps: Double, val source: String)

    companion object {
        /** 当前已加载的插件实例；onLoad 设置、onDisable 清空 */
        @Volatile
        private var instance: AluerPlugin? = null

        /** 指标任务周期：15 秒 = 300 ticks（20 ticks/s） */
        private const val METRICS_INTERVAL_TICKS: Long = 20L * 15L

        /** 服务端 TPS API 不可用时的回退值（满速） */
        private const val FALLBACK_TPS: Double = 20.0

        /** 获取当前插件实例；插件未加载或已停用时返回 null */
        @JvmStatic
        fun getInstance(): AluerPlugin? = instance
    }
}
