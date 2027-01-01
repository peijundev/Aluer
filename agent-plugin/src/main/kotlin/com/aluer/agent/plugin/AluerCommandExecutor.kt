package com.aluer.agent.plugin

import com.aluer.agent.plugin.client.AgentClient
import com.aluer.platform.BukkitCompat
import org.bukkit.Bukkit
import org.bukkit.ChatColor
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.command.TabCompleter
import org.bukkit.entity.Player
import java.util.Locale

/**
 * Aluer Agent 插件管理命令执行器（Kotlin 重写，功能与旧版 AluerCommandExecutor 等价）。
 *
 * 覆盖的命令：
 * - `/aluer status|scan <玩家>|info`
 * - `/aluerstatus`、`/aluerplayers`
 * - `/aluerblock <player|ip> <目标> [理由]`、`/aluerunblock <player|ip> <目标>`
 * - `/aluerscan <玩家>`、`/aluerwhitelist <on|off|status>`
 *
 * 封禁/解封/白名单操作统一委托 [BukkitCommandBridge]，保证与引擎下发命令走同一套
 * 主线程调度、参数校验与日志审计逻辑；连接状态读取 [AgentClient] 的认证状态。
 *
 * @param plugin 所属插件实例
 * @param client 协议 v2 Agent 客户端，用于展示连接/认证状态
 * @param bridge Bukkit 命令执行桥
 */
class AluerCommandExecutor(
    private val plugin: AluerPlugin,
    private val client: AgentClient,
    private val bridge: BukkitCommandBridge
) : CommandExecutor, TabCompleter {

    private val prefix: String =
        "${ChatColor.DARK_GRAY}[${ChatColor.GOLD}Aluer${ChatColor.DARK_GRAY}] ${ChatColor.RESET}"

    private val server
        get() = Bukkit.getServer()

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<String>): Boolean {
        return when (command.name.lowercase()) {
            "aluer" -> handleAluer(sender, args)
            "aluerstatus" -> handleStatus(sender)
            "aluerplayers" -> handlePlayers(sender)
            "aluerblock" -> handleBlock(sender, args)
            "aluerunblock" -> handleUnblock(sender, args)
            "aluerscan" -> handleScan(sender, args)
            "aluerwhitelist" -> handleWhitelist(sender, args)
            else -> false
        }
    }

    /** `/aluer` 主命令：按子命令分发，未知子命令显示帮助 */
    private fun handleAluer(sender: CommandSender, args: Array<String>): Boolean {
        if (args.isEmpty()) {
            sendHelp(sender)
            return true
        }
        return when (args[0].lowercase()) {
            "status" -> handleStatus(sender)
            "scan" -> handleScan(sender, args.copyOfRange(1, args.size))
            "info" -> handleInfo(sender)
            "reload" -> handleReload(sender)
            "defense" -> handleDefense(sender)
            else -> {
                sendHelp(sender)
                true
            }
        }
    }

    /** 查看 Agent 连接状态、TPS 与在线人数 */
    private fun handleStatus(sender: CommandSender): Boolean {
        sender.sendMessage("$prefix${ChatColor.YELLOW}═══ Aluer Agent v${plugin.getAgentVersion()} ═══")
        sender.sendMessage(
            "$prefix Server: ${
                if (plugin.isServerConnected()) "${ChatColor.GREEN}已连接" else "${ChatColor.RED}未连接"
            }"
        )
        sender.sendMessage("$prefix TPS: ${ChatColor.AQUA}${String.format(Locale.ROOT, "%.1f", getTps())}")
        sender.sendMessage("$prefix 在线: ${ChatColor.AQUA}${server.onlinePlayers.size}")
        return true
    }

    /** 列出在线玩家及 IP、延迟 */
    private fun handlePlayers(sender: CommandSender): Boolean {
        sender.sendMessage("$prefix${ChatColor.YELLOW}在线玩家: ${server.onlinePlayers.size}")
        for (player in server.onlinePlayers) {
            val ip = player.address?.address?.hostAddress ?: "?"
            sender.sendMessage(
                "$prefix  ${ChatColor.WHITE}${player.name}${ChatColor.GRAY} | IP: $ip | Ping: ${
                    BukkitCompat.getPing(player)
                }ms"
            )
        }
        return true
    }

    /** 手动封禁玩家或 IP：`/aluerblock <player|ip> <目标> [理由]` */
    private fun handleBlock(sender: CommandSender, args: Array<String>): Boolean {
        if (args.size < 2) {
            sender.sendMessage("$prefix${ChatColor.RED}用法: /aluerblock <player|ip> <目标> [理由]")
            return true
        }
        val type = args[0].lowercase()
        val target = args[1]
        val reason = if (args.size > 2) {
            args.copyOfRange(2, args.size).joinToString(" ")
        } else {
            "管理员手动封禁"
        }
        val ok = if (type == "ip") {
            bridge.banIP(target, reason)
        } else {
            bridge.banPlayer(target, reason)
        }
        sender.sendMessage(
            "$prefix${if (ok) "${ChatColor.GREEN}已封禁 " else "${ChatColor.RED}封禁失败 "}$type: $target"
        )
        return true
    }

    /** 手动解封玩家或 IP：`/aluerunblock <player|ip> <目标>` */
    private fun handleUnblock(sender: CommandSender, args: Array<String>): Boolean {
        if (args.size < 2) {
            sender.sendMessage("$prefix${ChatColor.RED}用法: /aluerunblock <player|ip> <目标>")
            return true
        }
        val type = args[0].lowercase()
        val target = args[1]
        val ok = if (type == "ip") {
            bridge.unbanIP(target)
        } else {
            bridge.unbanPlayer(target)
        }
        sender.sendMessage(
            "$prefix${if (ok) "${ChatColor.GREEN}已解封 " else "${ChatColor.RED}解封失败 "}$type: $target"
        )
        return true
    }

    /** 查看指定在线玩家的位置、IP、延迟、OP 与飞行状态 */
    private fun handleScan(sender: CommandSender, args: Array<String>): Boolean {
        if (args.isEmpty()) {
            sender.sendMessage("$prefix${ChatColor.RED}用法: /aluerscan <玩家名>")
            return true
        }
        val target: Player? = server.getPlayerExact(args[0]) ?: server.getPlayer(args[0])
        if (target == null) {
            sender.sendMessage("$prefix${ChatColor.RED}玩家不在线")
            return true
        }
        val location = target.location
        sender.sendMessage("$prefix${ChatColor.YELLOW}═══ 扫描: ${target.name} ═══")
        sender.sendMessage(
            "$prefix 位置: ${String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", location.x, location.y, location.z)}"
        )
        sender.sendMessage("$prefix IP: ${target.address?.address?.hostAddress ?: "?"}")
        sender.sendMessage(
            "$prefix Ping: ${BukkitCompat.getPing(target)}ms | OP: ${target.isOp}"
        )
        sender.sendMessage("$prefix 飞行: ${target.isFlying} | 滑翔: ${target.isGliding}")
        return true
    }

    /** 启用/禁用/查询白名单 */
    private fun handleWhitelist(sender: CommandSender, args: Array<String>): Boolean {
        if (args.isEmpty()) {
            sender.sendMessage("$prefix${ChatColor.RED}用法: /aluerwhitelist <on|off|status>")
            return true
        }
        when (args[0].lowercase()) {
            "on" -> {
                bridge.enableWhitelist()
                sender.sendMessage("$prefix${ChatColor.RED}白名单已启用")
            }
            "off" -> {
                bridge.disableWhitelist()
                sender.sendMessage("$prefix${ChatColor.GREEN}白名单已关闭")
            }
            "status" -> {
                val enabled = bridge.isWhitelistEnabled()
                sender.sendMessage(
                    "$prefix 白名单: ${
                        if (enabled) "${ChatColor.RED}启用" else "${ChatColor.GREEN}关闭"
                    }"
                )
            }
            else -> sender.sendMessage("$prefix${ChatColor.RED}用法: /aluerwhitelist <on|off|status>")
        }
        return true
    }

    /** 重新加载 config.yml 并热更新 Agent 连接配置 */
    private fun handleReload(sender: CommandSender): Boolean {
        return try {
            val updated = plugin.reloadAgentConfig()
            sender.sendMessage(
                "$prefix${ChatColor.GREEN}配置已重新加载${ChatColor.GRAY} · 引擎: ${updated.serverUrl} · Agent ID: ${updated.agentId}"
            )
            true
        } catch (e: Throwable) {
            sender.sendMessage("$prefix${ChatColor.RED}重新加载失败: ${e.message ?: e.javaClass.simpleName}")
            true
        }
    }

    /** 展示当前 Agent 侧的防护/拦截状态摘要 */
    private fun handleDefense(sender: CommandSender): Boolean {
        sender.sendMessage("$prefix${ChatColor.YELLOW}═══ 当前防御状态 ═══")
        sender.sendMessage("$prefix Agent: ${if (plugin.isServerConnected()) "${ChatColor.GREEN}已连接" else "${ChatColor.RED}未连接"}")
        sender.sendMessage("$prefix 在线玩家: ${ChatColor.AQUA}${server.onlinePlayers.size}")
        sender.sendMessage("$prefix TPS: ${ChatColor.AQUA}${String.format(Locale.ROOT, "%.1f", getTps())}")
        sender.sendMessage("$prefix 白名单: ${if (bridge.isWhitelistEnabled()) "${ChatColor.RED}启用" else "${ChatColor.GREEN}关闭"}")
        sender.sendMessage(
            "$prefix 已启用监听: ${ChatColor.WHITE}8 类事件 · 聊天/命令/告示牌/速度/攻击距离即时拦截 · CPS/摔落告警"
        )
        return true
    }

    /** 展示插件版本与连接状态 */
    private fun handleInfo(sender: CommandSender): Boolean {
        sender.sendMessage("$prefix${ChatColor.GOLD}Aluer ServerUtility Agent v${plugin.getAgentVersion()}")
        sender.sendMessage("$prefix${ChatColor.GRAY}轻量数据采集前端 — 连接外部 ServerGuard 引擎")
        sender.sendMessage(
            "$prefix Server: ${
                if (plugin.isServerConnected()) "${ChatColor.GREEN}已连接" else "${ChatColor.RED}未连接"
            }"
        )
        sender.sendMessage("$prefix Agent ID: ${client.agentId}")
        return true
    }

    /** 输出命令帮助 */
    private fun sendHelp(sender: CommandSender) {
        sender.sendMessage("$prefix${ChatColor.GOLD}═══ Aluer Agent 命令 ═══")
        sender.sendMessage("${ChatColor.YELLOW}/aluer status${ChatColor.GRAY} — 查看Agent状态")
        sender.sendMessage("${ChatColor.YELLOW}/aluer scan <玩家>${ChatColor.GRAY} — 玩家信息")
        sender.sendMessage("${ChatColor.YELLOW}/aluer info${ChatColor.GRAY} — 系统信息")
        sender.sendMessage("${ChatColor.YELLOW}/aluer defense${ChatColor.GRAY} — 当前防御状态")
        sender.sendMessage("${ChatColor.YELLOW}/aluer reload${ChatColor.GRAY} — 重新加载配置并热更新")
        sender.sendMessage("${ChatColor.YELLOW}/aluerplayers${ChatColor.GRAY} — 在线玩家列表")
        sender.sendMessage("${ChatColor.YELLOW}/aluerblock <player|ip> <目标>${ChatColor.GRAY} — 封禁")
        sender.sendMessage("${ChatColor.YELLOW}/aluerunblock <player|ip> <目标>${ChatColor.GRAY} — 解封")
        sender.sendMessage("${ChatColor.YELLOW}/aluerwhitelist <on|off|status>${ChatColor.GRAY} — 白名单")
    }

    /** 读取当前 TPS；服务端 TPS API 不可用时回退 20.0 */
    private fun getTps(): Double {
        return try {
            val tps = server.getTPS()
            if (tps.isNotEmpty()) tps[0] else 20.0
        } catch (e: Throwable) {
            20.0
        }
    }

    /**
     * Tab 补全：按命令名与参数位置给出候选，并过滤前缀（忽略大小写）。
     */
    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<String>
    ): List<String> {
        val cmd = command.name.lowercase()
        return when {
            cmd == "aluer" && args.size == 1 -> filter(listOf("status", "scan", "info"), args[0])
            cmd == "aluer" && args.size == 2 && args[0].equals("scan", ignoreCase = true) ->
                onlinePlayerNames(args[1])
            (cmd == "aluerblock" || cmd == "aluerunblock") && args.size == 1 ->
                filter(listOf("player", "ip"), args[0])
            cmd == "aluerwhitelist" && args.size == 1 ->
                filter(listOf("on", "off", "status"), args[0])
            cmd == "aluerscan" && args.size == 1 -> onlinePlayerNames(args[0])
            else -> emptyList()
        }
    }

    /** 过滤候选词：忽略大小写匹配前缀 */
    private fun filter(options: List<String>, prefixText: String): List<String> {
        return options.filter { it.startsWith(prefixText, ignoreCase = true) }
    }

    /** 在线玩家名候选列表，按输入前缀过滤 */
    private fun onlinePlayerNames(prefixText: String): List<String> {
        return server.onlinePlayers
            .map { it.name }
            .filter { it.startsWith(prefixText, ignoreCase = true) }
    }
}
