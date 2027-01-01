package com.aluer.protocol.server

/**
 * 受管 Minecraft 服务端/代理平台类型。
 *
 * <p>平台能力决定配置格式、RCON/Agent 支持、是否需要 Mojang EULA、插件/模组目录与可用玩家命令。
 * 内部持久化使用 [id] 字符串，兼容旧实例默认 [PAPER]。</p>
 */
enum class ServerPlatform(
    val id: String,
    val displayName: String,
    val description: String,
    val supportsRcon: Boolean,
    val supportsAgent: Boolean,
    val agentKind: String?,
    val requiresEula: Boolean,
    val addonKind: String,
    val addonDirectory: String,
    val configFormat: String,
    val proxy: Boolean,
    val playerActions: List<String>,
) {
    PAPER(
        id = "PAPER",
        displayName = "Paper",
        description = "高性能 Bukkit/Paper 服务端，支持 Bukkit/Paper 插件与 Aluer Bukkit Agent",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "BUKKIT",
        requiresEula = true,
        addonKind = "plugin",
        addonDirectory = "plugins",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    PURPUR(
        id = "PURPUR",
        displayName = "Purpur",
        description = "Paper 分支服务端，兼容 Bukkit/Paper 插件与 Aluer Bukkit Agent",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "BUKKIT",
        requiresEula = true,
        addonKind = "plugin",
        addonDirectory = "plugins",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    FOLIA(
        id = "FOLIA",
        displayName = "Folia",
        description = "Paper 区域线程分支服务端，支持 Bukkit/Paper 插件与适配后的 Aluer Agent",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "BUKKIT",
        requiresEula = true,
        addonKind = "plugin",
        addonDirectory = "plugins",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    LEAVES(
        id = "LEAVES",
        displayName = "Leaves",
        description = "LeavesMC 维护的 Paper 分支服务端，提供实验特性与性能优化，兼容 Bukkit/Paper 插件与 Aluer Bukkit Agent",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "BUKKIT",
        requiresEula = true,
        addonKind = "plugin",
        addonDirectory = "plugins",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    LEAF(
        id = "LEAF",
        displayName = "Leaf",
        description = "Winds-Studio 维护的 Paper 分支服务端，专注性能与稳定性优化，兼容 Bukkit/Paper 插件与 Aluer Bukkit Agent",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "BUKKIT",
        requiresEula = true,
        addonKind = "plugin",
        addonDirectory = "plugins",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    VELOCITY(
        id = "VELOCITY",
        displayName = "Velocity",
        description = "跨服代理入口（无 RCON、无需 Mojang EULA、不含 Aluer Agent，通过控制台与 plugins/ 管理）",
        supportsRcon = false,
        supportsAgent = false,
        agentKind = null,
        requiresEula = false,
        addonKind = "plugin",
        addonDirectory = "plugins",
        configFormat = "toml",
        proxy = true,
        playerActions = emptyList(),
    ),
    FABRIC(
        id = "FABRIC",
        displayName = "Fabric",
        description = "Fabric 模组服务端，使用 mods/ 模组目录与原生 Aluer Fabric Agent Mod",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "FABRIC",
        requiresEula = true,
        addonKind = "mod",
        addonDirectory = "mods",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    FORGE(
        id = "FORGE",
        displayName = "Forge",
        description = "Forge 模组服务端，使用 mods/ 模组目录与原生 Aluer Forge Agent Mod",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "FORGE",
        requiresEula = true,
        addonKind = "mod",
        addonDirectory = "mods",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    ),
    NEOFORGE(
        id = "NEOFORGE",
        displayName = "NeoForge",
        description = "NeoForge 模组服务端，使用 mods/ 模组目录与原生 Aluer NeoForge Agent Mod",
        supportsRcon = true,
        supportsAgent = true,
        agentKind = "NEOFORGE",
        requiresEula = true,
        addonKind = "mod",
        addonDirectory = "mods",
        configFormat = "properties",
        proxy = false,
        playerActions = defaultPlayerActions(),
    );

    /** 是否基于 Minecraft 服务端（非代理），需要 MC 1.17+ 版本限制。 */
    val isMinecraftServerPlatform: Boolean get() = !proxy

    /** 是否支持安装 Geyser 基岩版互通（Forge 无 Geyser/Floodgate 产物）。 */
    val supportsGeyser: Boolean get() = this != FORGE

    /** 是否支持安装 Floodgate（Forge 无产物，其他平台按游戏版本动态解析）。 */
    val supportsFloodgate: Boolean get() = this != FORGE

    fun toDto(): ServerPlatformDto = ServerPlatformDto(
        id = id,
        displayName = displayName,
        description = description,
        supportsRcon = supportsRcon,
        supportsAgent = supportsAgent,
        agentKind = agentKind,
        requiresEula = requiresEula,
        addonKind = addonKind,
        addonDirectory = addonDirectory,
        configFormat = configFormat,
        proxy = proxy,
        playerActions = playerActions,
        supportsGeyser = supportsGeyser,
        supportsFloodgate = supportsFloodgate,
    )

    companion object {
        val DEFAULT_PLAYER_ACTIONS: List<String> = defaultPlayerActions()

        fun fromId(raw: String?): ServerPlatform? {
            val id = raw?.trim()?.uppercase().orEmpty()
            if (id.isEmpty()) return null
            return entries.firstOrNull { it.id == id || it.name.equals(id, ignoreCase = true) }
        }

        fun fromIdOrDefault(raw: String?): ServerPlatform = fromId(raw) ?: PAPER

        /** 是否允许作为 Minecraft 服务端游戏版本（1.17+）。 */
        fun isModernGameVersion(version: String): Boolean {
            val trimmed = version.trim()
            if (!Regex("^\\d+\\.\\d+(\\.\\d+)?$").matches(trimmed)) return false
            val parts = trimmed.split('.')
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: return false
            return major > 1 || (major == 1 && minor >= 17)
        }
    }
}

private fun defaultPlayerActions(): List<String> = listOf(
    "kick", "ban", "ban-ip", "pardon", "pardon-ip", "op", "deop",
    "whitelist-add", "whitelist-remove", "kill", "gamemode", "teleport",
)
