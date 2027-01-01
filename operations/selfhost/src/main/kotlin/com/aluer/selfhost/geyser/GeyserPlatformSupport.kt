package com.aluer.selfhost.geyser

import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.SetupValidationException

/**
 * Geyser/Floodgate 在各 Aluer 平台上的产物、目录与配置约定。
 *
 * <p>上游没有 Forge 的 Geyser/Floodgate 构建；Paper 系平台使用 Spigot 插件，
 * Velocity 使用代理插件，Fabric/NeoForge 使用模组并读取 config/ 配置目录。</p>
 */
data class GeyserPlatformSpec(
    val platform: ServerPlatform,
    val addonDirectory: String,
    val geyserLoader: String,
    val geyserDownloadKey: String,
    val geyserFileName: String,
    val geyserFilePrefix: String,
    val geyserConfigDir: String,
    val floodgateModrinthLoader: String?,
    val floodgateDownloadKey: String?,
    val floodgateFileName: String,
    val floodgateFilePrefix: String,
    val floodgateConfigDir: String,
    val requiresFabricApi: Boolean,
)

object GeyserPlatformSupport {
    private val paperSpec = GeyserPlatformSpec(
        platform = ServerPlatform.PAPER,
        addonDirectory = "plugins",
        geyserLoader = "paper",
        geyserDownloadKey = "spigot",
        geyserFileName = "Geyser-Spigot.jar",
        geyserFilePrefix = "geyser-spigot",
        geyserConfigDir = "plugins/Geyser-Spigot",
        floodgateModrinthLoader = null,
        floodgateDownloadKey = "spigot",
        floodgateFileName = "floodgate-spigot.jar",
        floodgateFilePrefix = "floodgate-spigot",
        floodgateConfigDir = "plugins/floodgate",
        requiresFabricApi = false,
    )

    fun forPlatform(platform: ServerPlatform): GeyserPlatformSpec? = when (platform) {
        ServerPlatform.PAPER,
        ServerPlatform.PURPUR,
        ServerPlatform.FOLIA,
        ServerPlatform.LEAVES,
        ServerPlatform.LEAF,
        -> paperSpec.copy(platform = platform)

        ServerPlatform.VELOCITY -> GeyserPlatformSpec(
            platform = platform,
            addonDirectory = "plugins",
            geyserLoader = "velocity",
            geyserDownloadKey = "velocity",
            geyserFileName = "Geyser-Velocity.jar",
            geyserFilePrefix = "geyser-velocity",
            geyserConfigDir = "plugins/Geyser-Velocity",
            floodgateModrinthLoader = null,
            floodgateDownloadKey = "velocity",
            floodgateFileName = "floodgate-velocity.jar",
            floodgateFilePrefix = "floodgate-velocity",
            floodgateConfigDir = "plugins/floodgate",
            requiresFabricApi = false,
        )

        ServerPlatform.FABRIC -> GeyserPlatformSpec(
            platform = platform,
            addonDirectory = "mods",
            geyserLoader = "fabric",
            geyserDownloadKey = "fabric",
            geyserFileName = "Geyser-Fabric.jar",
            geyserFilePrefix = "geyser-fabric",
            geyserConfigDir = "config/Geyser-Fabric",
            floodgateModrinthLoader = "fabric",
            floodgateDownloadKey = null,
            floodgateFileName = "Floodgate-Fabric.jar",
            floodgateFilePrefix = "floodgate-fabric",
            floodgateConfigDir = "config/floodgate",
            requiresFabricApi = true,
        )

        ServerPlatform.NEOFORGE -> GeyserPlatformSpec(
            platform = platform,
            addonDirectory = "mods",
            geyserLoader = "neoforge",
            geyserDownloadKey = "neoforge",
            geyserFileName = "Geyser-NeoForge.jar",
            geyserFilePrefix = "geyser-neoforge",
            geyserConfigDir = "config/Geyser-NeoForge",
            floodgateModrinthLoader = "neoforge",
            floodgateDownloadKey = null,
            floodgateFileName = "Floodgate-NeoForge.jar",
            floodgateFilePrefix = "floodgate-neoforge",
            floodgateConfigDir = "config/floodgate",
            requiresFabricApi = false,
        )

        ServerPlatform.FORGE -> null
    }

    fun require(platform: ServerPlatform): GeyserPlatformSpec =
        forPlatform(platform) ?: throw SetupValidationException(
            "Forge 上游没有 Geyser/Floodgate 产物，无法安装基岩版互通；请使用 Paper/Fabric/NeoForge/Velocity 等平台",
        )

    fun supportsFloodgate(platform: ServerPlatform): Boolean = forPlatform(platform) != null
}
