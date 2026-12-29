package com.aluer.server.setup

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.protocol.server.ServerCreateInstanceRequest
import com.aluer.protocol.server.ServerDownloadRequest
import com.aluer.protocol.server.ServerPlayerActionRequest
import com.aluer.protocol.server.ServerUpdateInstanceRequest
import com.aluer.selfhost.ServerIconStore
import com.aluer.selfhost.ServerInstanceManager
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.server.logs.LogHub
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption
import java.nio.file.Files
import java.nio.file.Path
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date

/**
 * 与桌面端“服务器”页面等价的 Spring Shell 命令：
 * 实例 CRUD、默认实例、下载/版本切换/取消、EULA、初始化、控制台历史、白名单与原生玩家操作。
 */
@ShellComponent
class ServerManagementShellCommands(
    private val config: ServerGuardConfig,
    private val manager: ServerInstanceManager,
    private val store: ServerInstanceStore,
    private val logHub: LogHub,
) {
    // ─── 实例管理 ─────────────────────────────────────

    @ShellMethod(key = ["server create"], value = "创建新的 Paper 实例")
    fun createInstance(
        @ShellOption(help = "实例 ID（小写字母/数字/_/-）") id: String,
        @ShellOption(defaultValue = "", help = "显示名称") name: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 使用默认值）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 自动分配）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 自动分配）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "Paper 版本（可留空，稍后下载时指定）") paperVersion: String = "",
        @ShellOption(defaultValue = "true", help = "是否自动启动") autoStart: Boolean = true,
    ): String = runCatching {
        requireEnabled()
        val created = manager.createDocumented(
            ServerCreateInstanceRequest(
                id = id.trim(),
                name = name.trim(),
                memoryMb = if (memoryMb > 0) memoryMb else config.selfhost.defaultMemoryMb.coerceAtLeast(256),
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                autoStart = autoStart,
                paperVersion = paperVersion.trim(),
            ),
        )
        "已创建实例 ${created.id}（${created.name}）：端口 ${created.serverPort}/${created.rconPort}，目录 ${created.serverDir}"
    }.getOrElse { "创建实例失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server delete"], value = "删除指定实例（可选同时删除实例目录）")
    fun deleteInstance(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(value = ["--delete-files"], defaultValue = "false", help = "同时删除实例目录") deleteFiles: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        if (!manager.deleteInstance(id, deleteFiles)) "未找到实例: $id"
        else "已删除实例 $id${if (deleteFiles) "（含实例目录）" else "（保留实例目录）"}"
    }.getOrElse { "删除实例失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server edit"], value = "编辑实例配置（名称/内存/端口/自动启动/JVM 参数）")
    fun editInstance(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(defaultValue = "", help = "新名称（留空不变）") name: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 不变）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 不变）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 不变）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "autoStart: true/false（留空不变）") autoStart: String = "",
        @ShellOption(defaultValue = "", help = "JVM 参数，逗号分隔（留空不变；输入 clean 清空）") jvmFlags: String = "",
    ): String = runCatching {
        requireEnabled()
        val autoStartValue = when (autoStart.trim().lowercase()) {
            "" -> null
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> throw IllegalArgumentException("autoStart 必须为 true/false")
        }
        val flags = when {
            jvmFlags.isBlank() -> null
            jvmFlags.trim().equals("clean", ignoreCase = true) -> emptyList()
            else -> jvmFlags.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val updated = manager.updateInstance(
            id,
            ServerUpdateInstanceRequest(
                name = name.trim().ifEmpty { null },
                memoryMb = memoryMb.takeIf { it > 0 },
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                autoStart = autoStartValue,
                jvmFlags = flags,
            ),
        )
        "已更新实例 ${updated.id}（${updated.name}）：内存 ${updated.state.memoryMb} MB，端口 ${updated.state.serverPort}/${updated.state.rconPort}，autoStart=${updated.state.autoStart}，jvmFlags=${updated.state.jvmFlags}"
    }.getOrElse { "编辑实例失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server default"], value = "将指定实例设为默认主实例（同步全局监控配置）")
    fun setDefault(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        requireEnabled()
        if (manager.setDefaultInstance(id)) "已将 $id 设为默认实例"
        else "未找到实例: $id"
    }.getOrElse { "设置默认实例失败：${it.message ?: it.javaClass.simpleName}" }

    // ─── 下载 / 版本 / EULA / 初始化 ───────────────────

    @ShellMethod(key = ["server download"], value = "为指定实例下载安装 Paper（首次安装）")
    fun download(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "Paper 版本（如 1.21.1）") version: String,
        @ShellOption(defaultValue = "", help = "指定 build ID（留空使用最新构建）") buildId: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 保持实例当前值）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 保持当前值）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 保持当前值）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "Java 路径（留空自动选择/托管下载）") javaPath: String = "",
    ): String = runCatching {
        requireEnabled()
        manager.startDownload(
            id,
            ServerDownloadRequest(
                version = version.trim(),
                buildId = parseOptionalInt(buildId, "buildId"),
                memoryMb = memoryMb.takeIf { it > 0 },
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                javaPath = javaPath.trim().takeIf { it.isNotEmpty() },
            ),
        ).message.ifBlank { "已开始下载 Paper $version" }
    }.getOrElse { "下载失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server version"], value = "切换指定实例的 Paper 版本（保留世界与配置，失败自动回滚）")
    fun switchVersion(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "目标 Paper 版本") version: String,
        @ShellOption(defaultValue = "", help = "指定 build ID（留空使用最新构建）") buildId: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 保持当前值）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 保持当前值）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 保持当前值）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "Java 路径（留空自动选择/托管下载）") javaPath: String = "",
    ): String = runCatching {
        requireEnabled()
        manager.switchVersion(
            id,
            ServerDownloadRequest(
                version = version.trim(),
                buildId = parseOptionalInt(buildId, "buildId"),
                memoryMb = memoryMb.takeIf { it > 0 },
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                javaPath = javaPath.trim().takeIf { it.isNotEmpty() },
            ),
        ).message.ifBlank { "已开始切换 Paper 版本到 $version" }
    }.getOrElse { "切换版本失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server cancel"], value = "取消指定实例正在进行的下载任务")
    fun cancelDownload(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        requireEnabled()
        manager.cancelDownload(id).message
    }.getOrElse { "取消下载失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server eula"], value = "同意或拒绝指定实例的 Minecraft EULA（agree / decline）")
    fun eula(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "agree 或 decline") action: String,
    ): String = runCatching {
        requireEnabled()
        when (action.trim().lowercase()) {
            "agree" -> manager.agreeEula(id).message.ifBlank { "已同意 EULA，开始初始化" }
            "decline" -> {
                manager.declineEula(id)
                "已拒绝 EULA，实例回到 NOT_CONFIGURED，未写入 eula.txt"
            }
            else -> "不支持的操作: $action（仅支持 agree / decline）"
        }
    }.getOrElse { "EULA 操作失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server init"], value = "初始化指定实例（注入插件/启动服务端/RCON 接管）")
    fun initialize(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        requireEnabled()
        manager.initialize(id).message.ifBlank { "已开始初始化服务端" }
    }.getOrElse { "初始化失败：${it.message ?: it.javaClass.simpleName}" }

    // ─── 控制台历史 / 白名单 / 玩家动作 ───────────────

    @ShellMethod(key = ["server history"], value = "查看指定实例的控制台日志历史")
    fun consoleHistory(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(defaultValue = "50", help = "返回条数") limit: Int = 50,
    ): String = runCatching {
        if (store.get(id) == null) return@runCatching "未找到实例: $id"
        val page = logHub.history(limit = limit.coerceIn(1, 500), instanceId = id)
        if (page.items.isEmpty()) return@runCatching "实例 $id 暂无控制台日志"
        val format = SimpleDateFormat("HH:mm:ss")
        page.items.joinToString("\n") { entry ->
            val time = format.format(Date(entry.timestamp))
            "$time [${entry.level}] ${entry.logger.ifBlank { entry.source }} - ${entry.message}"
        }
    }.getOrElse { "读取控制台历史失败：${it.message ?: it.javaClass.simpleName}" }

    // ─── 服务器配置（server.properties）与图标 ───────

    @ShellMethod(key = ["server config"], value = "查看实例 server.properties 可编辑配置与服务器图标状态")
    fun showConfig(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        val dto = manager.getServerConfig(id)
        buildString {
            appendLine("实例 ${dto.instanceId} 服务器配置（${dto.serverDir}）")
            appendLine("运行中: ${dto.running} · 端口 server=${dto.serverPort}, rcon=${dto.rconPort}")
            appendLine(
                "服务器图标: " + if (dto.icon.present) {
                    "${dto.icon.width}x${dto.icon.height} PNG，${dto.icon.sizeBytes} 字节（SHA-256 ${dto.icon.sha256.take(12)}…）"
                } else {
                    "未设置（上传 64x64 PNG：server icon <实例ID> <png路径>）"
                },
            )
            val grouped = dto.entries.groupBy { it.group }
            for ((group, entries) in grouped) {
                appendLine()
                appendLine("## ${entries.first().groupTitle.ifBlank { group }}")
                entries.forEach { entry ->
                    val display = if (entry.key == "motd") entry.value.replace("\n", "\\n") else entry.value
                    val range = if (entry.minValue != null || entry.maxValue != null) {
                        "  [${entry.minValue ?: "-"}..${entry.maxValue ?: "-"}]"
                    } else ""
                    val options = if (entry.options.isNotEmpty()) "  (${entry.options.joinToString(" / ")})" else ""
                    appendLine("  ${entry.key} = $display$range$options")
                }
            }
        }.trimEnd()
    }.getOrElse { "读取服务器配置失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server config-set"], value = "修改单个服务器配置项（如 motd / online-mode / difficulty / white-list / max-players；可加 --restart 自动重启生效）")
    fun setConfig(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "配置键，如 motd / online-mode") key: String,
        @ShellOption(help = "新值（含空格请加引号；motd 可包含换行）") value: String,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "保存后若实例运行中则自动重启生效") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val response = manager.updateServerConfig(
            id,
            ServerConfigUpdateRequest(properties = mapOf(key.trim() to value), restart = restart),
        )
        buildString {
            if (response.changedKeys.isEmpty()) {
                appendLine("配置未变化：$key")
            } else {
                appendLine("已保存服务器配置：${response.changedKeys.joinToString(", ")}")
            }
            when {
                response.restarting -> appendLine("已提交实例重启任务，重启后生效")
                response.restartRequired -> appendLine("实例正在运行，需要重启服务器后生效（可运行 `server restart $id`）")
            }
        }.trimEnd()
    }.getOrElse { "修改服务器配置失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server icon"], value = "上传/替换服务器图标 server-icon.png（必须为 64x64 PNG）")
    fun uploadIcon(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "本地 PNG 文件路径") pngPath: String,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "保存后若实例运行中则自动重启生效") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val path = Path.of(pngPath.trim())
        if (!Files.isRegularFile(path)) return@runCatching "文件不存在：$pngPath"
        val bytes = Files.readAllBytes(path)
        if (bytes.size > ServerIconStore.MAX_ICON_BYTES) {
            return@runCatching "图标文件过大（${bytes.size} 字节，最多 ${ServerIconStore.MAX_ICON_BYTES} 字节）"
        }
        val response = manager.updateServerIcon(id, Base64.getEncoder().encodeToString(bytes), restart)
        buildString {
            if (response.changedKeys.isEmpty()) appendLine("图标未变化")
            else appendLine("已更新服务器图标（${response.config.icon.width}x${response.config.icon.height} PNG，${response.config.icon.sizeBytes} 字节）")
            when {
                response.restarting -> appendLine("已提交实例重启任务，重启后生效")
                response.restartRequired -> appendLine("实例正在运行，需要重启服务器后生效（可运行 `server restart $id`）")
            }
        }.trimEnd()
    }.getOrElse { "上传服务器图标失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server icon-delete"], value = "删除服务器图标 server-icon.png")
    fun deleteIcon(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "删除后若实例运行中则自动重启生效") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val response = manager.deleteServerIcon(id, restart)
        buildString {
            if (response.changedKeys.isEmpty()) appendLine("服务器图标不存在或未变化")
            else appendLine("已删除服务器图标")
            when {
                response.restarting -> appendLine("已提交实例重启任务，重启后生效")
                response.restartRequired -> appendLine("实例正在运行，需要重启服务器后生效（可运行 `server restart $id`）")
            }
        }.trimEnd()
    }.getOrElse { "删除服务器图标失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server whitelist"], value = "实例白名单操作（on / off / list）")
    fun whitelist(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "on / off / list") action: String,
    ): String = runCatching {
        val result = manager.whitelist(id, action)
        val output = result.output.ifBlank { "（无输出）" }
        "[${result.transport}] > ${result.command}\n$output"
    }.getOrElse { "白名单操作失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(
        key = ["server action"],
        value = "对指定实例的玩家执行原生操作（kick/ban/ban-ip/pardon/pardon-ip/op/deop/whitelist-add/whitelist-remove/kill/gamemode/teleport）",
    )
    fun playerAction(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "玩家名或 IP（ban-ip/pardon-ip）") player: String,
        @ShellOption(help = "动作名称，如 ban / kick / op / whitelist-add / gamemode") action: String,
        @ShellOption(defaultValue = "", help = "原因（kick/ban 等）") reason: String = "",
        @ShellOption(defaultValue = "", help = "附加参数（gamemode 模式 / teleport 目标）") value: String = "",
    ): String = runCatching {
        val result = manager.playerAction(
            id,
            player,
            ServerPlayerActionRequest(action = action, reason = reason, value = value),
        )
        val output = result.output.ifBlank { "（无输出）" }
        "已执行：${result.command}\n$output"
    }.getOrElse { "玩家操作失败：${it.message ?: it.javaClass.simpleName}" }

    private fun parseOptionalInt(raw: String, name: String): Int? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return text.toIntOrNull() ?: throw IllegalArgumentException("$name 必须为整数")
    }

    private fun requireEnabled() {
        if (!config.selfhost.isEnabled()) {
            throw IllegalStateException("自托管功能未启用：请执行 `config set serverguard.selfhost.enabled true` 或运行 `wizard`")
        }
    }
}
