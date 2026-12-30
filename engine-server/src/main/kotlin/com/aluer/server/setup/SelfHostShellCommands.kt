package com.aluer.server.setup

import com.aluer.protocol.server.ServerPlayerActionRequest
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.ServerInstanceManager
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption

/**
 * 自托管 Paper 服务端与多实例管理相关的 Spring Shell 命令。
 *
 * <p>命令以标准 {@code @ShellComponent} Bean 注册，内部调用
 * [SelfHostedSetupService] / [ServerInstanceManager] 的业务方法，不重复实现状态机逻辑。</p>
 */
@ShellComponent
class SelfHostShellCommands(
    private val setupService: SelfHostedSetupService,
    private val manager: ServerInstanceManager,
) {
    @ShellMethod(key = ["selfhost status"], value = "显示默认自托管 Paper 服务端状态")
    fun status(): String {
        val status = setupService.status()
        return buildString {
            appendLine("Aluer 自托管服务端状态（默认实例）")
            appendLine("  启用: ${status.enabled}")
            appendLine("  阶段: ${status.phase}")
            appendLine("  平台/版本: ${status.platform.ifBlank { "PAPER" }} ${status.gameVersion.ifBlank { status.paperVersion }.ifBlank { "-" }}" +
                status.loaderVersion.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty())
            appendLine("  安装目录: ${status.serverDir.ifBlank { "-" }}")
            appendLine("  服务端运行: ${status.serverRunning}")
            appendLine("  RCON 已接管: ${status.rconConnected}")
            appendLine("  Agent 在线: ${status.agentConnected}")
            status.lastError?.takeIf { it.isNotBlank() }?.let { appendLine("  最近错误: $it") }
        }.trimEnd()
    }

    @ShellMethod(key = ["selfhost start"], value = "启动默认受管的 Paper 服务端")
    fun start(): String = runCatching { setupService.startServer() }
        .fold(
            onSuccess = { result ->
                "自托管服务端启动请求已提交（phase=${result.status.phase}）" +
                    (result.message?.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "")
            },
            onFailure = { error -> "启动受管服务端失败：${error.message ?: error.javaClass.simpleName}" },
        )

    @ShellMethod(key = ["selfhost stop"], value = "停止默认受管的 Paper 服务端")
    fun stop(): String = runCatching { setupService.stopServer() }
        .fold(
            onSuccess = { status -> "受管服务端已停止（phase=${status.phase}，serverRunning=${status.serverRunning}）" },
            onFailure = { error -> "停止受管服务端失败：${error.message ?: error.javaClass.simpleName}" },
        )

    // ─── 多实例服务器管理 ─────────────────────────────

    @ShellMethod(key = ["server list"], value = "列出所有受管 Paper 实例")
    fun listInstances(): String {
        val items = manager.listDtos()
        if (items.isEmpty()) return "暂无 Paper 实例"
        return buildString {
            appendLine("Paper 实例列表（${items.size} 个）")
            items.forEach { item ->
                appendLine(
                    "  ${if (item.default) "*" else " "} ${item.id} (${item.name}) · Paper ${item.paperVersion.ifBlank { "-" }}" +
                        " · ${item.phase} · running=${item.serverRunning} · rcon=${item.rconConnected}" +
                        " · port=${item.serverPort}/${item.rconPort} · dir=${item.serverDir}",
                )
            }
        }.trimEnd()
    }

    @ShellMethod(key = ["server start"], value = "启动指定实例")
    fun startInstance(@ShellOption(help = "实例 ID") id: String): String =
        runCatching { manager.startServer(id) }
            .fold(onSuccess = { it.message.ifBlank { "已提交启动任务" } }, onFailure = { "启动失败：${it.message}" })

    @ShellMethod(key = ["server stop"], value = "停止指定实例")
    fun stopInstance(@ShellOption(help = "实例 ID") id: String): String =
        runCatching { manager.stopServer(id) }
            .fold(onSuccess = { it.message.ifBlank { "服务端已停止" } }, onFailure = { "停止失败：${it.message}" })

    @ShellMethod(key = ["server restart"], value = "重启指定实例（先优雅停止再重新启动并接管 RCON）")
    fun restartInstance(@ShellOption(help = "实例 ID") id: String): String =
        runCatching { manager.restartServer(id) }
            .fold(onSuccess = { it.message.ifBlank { "已提交重启任务" } }, onFailure = { "重启失败：${it.message}" })

    @ShellMethod(key = ["server console"], value = "向指定实例控制台发送命令")
    fun console(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "要执行的 Minecraft 命令") command: String,
    ): String = runCatching { manager.executeConsoleCommand(id, command) }
        .fold(
            onSuccess = { result ->
                val output = result.output.ifBlank { "（无输出）" }
                "[${result.transport}] > ${result.command}\n$output"
            },
            onFailure = { "执行失败：${it.message}" },
        )

    @ShellMethod(key = ["server broadcast"], value = "以服务器身份向指定实例全体玩家广播")
    fun broadcast(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "广播内容") message: String,
    ): String = runCatching { manager.broadcast(id, message) }
        .fold(onSuccess = { "已广播：${it.command}" }, onFailure = { "广播失败：${it.message}" })

    @ShellMethod(key = ["server players"], value = "查看指定实例在线玩家")
    fun players(@ShellOption(help = "实例 ID") id: String): String =
        runCatching { manager.listPlayers(id) }
            .fold(
                onSuccess = { result ->
                    if (!result.available) "无法解析 list 输出：${result.raw.ifBlank { "（无响应）" }}"
                    else "在线 ${result.count}/${result.max}：${result.players.joinToString(", ").ifBlank { "无" }}"
                },
                onFailure = { "查询玩家失败：${it.message}" },
            )

    @ShellMethod(key = ["server ban"], value = "封禁指定实例的玩家")
    fun banPlayer(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "玩家名") player: String,
        @ShellOption(defaultValue = "", help = "封禁原因") reason: String,
    ): String = runCatching {
        manager.playerAction(id, player, ServerPlayerActionRequest(action = "ban", reason = reason))
    }.fold(onSuccess = { "已封禁 $player" }, onFailure = { "封禁失败：${it.message}" })

    @ShellMethod(key = ["server kick"], value = "踢出指定实例的玩家")
    fun kickPlayer(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "玩家名") player: String,
        @ShellOption(defaultValue = "", help = "踢出原因") reason: String,
    ): String = runCatching {
        manager.playerAction(id, player, ServerPlayerActionRequest(action = "kick", reason = reason))
    }.fold(onSuccess = { "已踢出 $player" }, onFailure = { "踢出失败：${it.message}" })
}
