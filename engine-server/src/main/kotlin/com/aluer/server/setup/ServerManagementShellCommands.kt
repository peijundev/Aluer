package com.aluer.server.setup

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.server.GeyserInstallRequest
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.protocol.server.ServerCreateInstanceRequest
import com.aluer.protocol.server.ServerDownloadRequest
import com.aluer.protocol.server.ServerPlayerActionRequest
import com.aluer.protocol.server.ServerUpdateInstanceRequest
import com.aluer.selfhost.ServerIconStore
import com.aluer.selfhost.ServerInstanceManager
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.selfhost.platform.PlatformCatalogService
import com.aluer.protocol.server.ServerPlatform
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
    private val platformCatalog: PlatformCatalogService,
) {
    // ─── 实例管理 ─────────────────────────────────────

    @ShellMethod(key = ["server platforms"], value = "列出支持的服务器平台与能力（Paper/Purpur/Folia/Leaves/Leaf/Velocity/Fabric/Forge/NeoForge）")
    fun platforms(): String = buildString {
        appendLine("支持的服务器平台：")
        ServerPlatform.entries.forEach { platform ->
            appendLine(
                "  ${platform.id} (${platform.displayName}) · RCON=${platform.supportsRcon} · Agent=${platform.agentKind ?: "无"} · " +
                    "EULA=${platform.requiresEula} · 配置=${platform.configFormat} · ${platform.addonKind}目录=${platform.addonDirectory}",
            )
        }
    }.trimEnd()

    @ShellMethod(key = ["server versions"], value = "列出指定平台的可用版本")
    fun platformVersions(
        @ShellOption(help = "平台 ID：PAPER/PURPUR/FOLIA/VELOCITY/FABRIC/FORGE/NEOFORGE") platform: String,
        @ShellOption(value = ["--prerelease"], defaultValue = "false", help = "包含预发布版本") prerelease: Boolean = false,
    ): String = runCatching {
        val resolved = ServerPlatform.fromId(platform) ?: return@runCatching "不支持的平台: $platform（可选：${ServerPlatform.entries.joinToString("/") { it.id }}）"
        val response = platformCatalog.listVersions(resolved, prerelease)
        if (response.versions.isEmpty()) return@runCatching "${resolved.displayName} 暂无可用版本"
        buildString {
            appendLine("${resolved.displayName} 可用版本（推荐：${response.recommendedVersion ?: "-"}）")
            response.versions.forEach { v ->
                val tags = buildList { if (v.recommended) add("推荐"); if (v.prerelease) add("预发布"); v.javaMinimum?.let { add("Java ${it}+") } }
                appendLine("  ${v.version}${if (tags.isEmpty()) "" else "  (" + tags.joinToString(", ") + ")"}")
            }
        }.trimEnd()
    }.getOrElse { "获取平台版本失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server loaders"], value = "列出指定平台版本的构建/加载器（build/Fabric loader/Forge/NeoForge）")
    fun platformLoaders(
        @ShellOption(help = "平台 ID") platform: String,
        @ShellOption(help = "游戏/平台版本，如 1.21.1") version: String,
        @ShellOption(value = ["--prerelease"], defaultValue = "false", help = "包含预发布构建") prerelease: Boolean = false,
    ): String = runCatching {
        val resolved = ServerPlatform.fromId(platform) ?: return@runCatching "不支持的平台: $platform"
        val response = platformCatalog.listLoaders(resolved, version, prerelease)
        if (response.loaders.isEmpty()) return@runCatching "${resolved.displayName} $version 暂无可用构建/加载器"
        buildString {
            appendLine(
                "${resolved.displayName} $version 可用构建/加载器（推荐：${response.recommendedLoaderVersion ?: "-"}，Java 最低 ${response.javaMinimum ?: "-"}）",
            )
            response.loaders.take(30).forEach { loader ->
                appendLine("  ${loader.id}  ${loader.channel}  ${loader.time.orEmpty()}${if (loader.recommended) "  [推荐]" else ""}")
            }
        }.trimEnd()
    }.getOrElse { "获取平台构建失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server create"], value = "创建新的服务器实例（默认 Paper，可用 --platform 指定其他平台）")
    fun createInstance(
        @ShellOption(help = "实例 ID（小写字母/数字/_/-）") id: String,
        @ShellOption(defaultValue = "", help = "显示名称") name: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 使用默认值）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 自动分配）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 自动分配）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "游戏/平台版本（可留空，稍后下载时指定）") paperVersion: String = "",
        @ShellOption(defaultValue = "true", help = "是否自动启动") autoStart: Boolean = true,
        @ShellOption(defaultValue = "PAPER", help = "平台：PAPER/PURPUR/FOLIA/VELOCITY/FABRIC/FORGE/NEOFORGE") platform: String = "PAPER",
        @ShellOption(defaultValue = "", help = "游戏版本（同 --paper-version 别名）") gameVersion: String = "",
        @ShellOption(defaultValue = "", help = "加载器/构建版本（Fabric loader/Forge/NeoForge）") loaderVersion: String = "",
        @ShellOption(defaultValue = "", help = "实例默认 Java 可执行文件路径（留空自动选择/托管下载）") javaPath: String = "",
    ): String = runCatching {
        requireEnabled()
        val resolvedPlatform = ServerPlatform.fromId(platform) ?: throw IllegalArgumentException("不支持的平台: $platform")
        val created = manager.createInstance(
            ServerCreateInstanceRequest(
                id = id.trim(),
                name = name.trim(),
                memoryMb = if (memoryMb > 0) memoryMb else config.selfhost.defaultMemoryMb.coerceAtLeast(256),
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                autoStart = autoStart,
                paperVersion = paperVersion.trim(),
                platform = resolvedPlatform.id,
                gameVersion = gameVersion.trim().ifEmpty { paperVersion.trim() },
                loaderVersion = loaderVersion.trim(),
            ),
        )
        val requestedJava = javaPath.trim()
        val finalInstance = if (requestedJava.isNotEmpty()) {
            val executable = runCatching { Path.of(requestedJava).toAbsolutePath().normalize() }.getOrNull()
                ?: throw IllegalArgumentException("Java 路径无效: $requestedJava")
            if (!Files.isRegularFile(executable)) throw IllegalArgumentException("Java 路径不存在: $requestedJava")
            if (!Files.isExecutable(executable)) throw IllegalArgumentException("Java 文件不可执行: $requestedJava")
            store.update(created.copy(state = created.state.copy(javaPath = executable.toString())))
        } else {
            created
        }
        val dto = manager.instanceDto(finalInstance)
        "已创建实例 ${dto.id}（${dto.name}，${dto.platform}）：端口 ${dto.serverPort}/${dto.rconPort}，目录 ${dto.serverDir}" +
            if (dto.javaPath.isNotBlank()) "，Java ${dto.javaPath}" else ""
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
        @ShellOption(defaultValue = "", help = "游戏/平台版本（如 1.21.1）") version: String = "",
        @ShellOption(defaultValue = "", help = "指定 build ID/loader（留空使用推荐）") buildId: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 保持实例当前值）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 保持当前值）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 保持当前值）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "Java 路径（留空自动选择/托管下载）") javaPath: String = "",
        @ShellOption(defaultValue = "", help = "游戏版本（--game-version 别名）") gameVersion: String = "",
        @ShellOption(defaultValue = "", help = "loader/build 版本（如 Fabric loader / Forge 版本）") loaderVersion: String = "",
    ): String = runCatching {
        requireEnabled()
        val effectiveVersion = gameVersion.trim().ifEmpty { version.trim() }
        manager.startDownload(
            id,
            ServerDownloadRequest(
                version = effectiveVersion,
                buildId = parseOptionalInt(buildId, "buildId"),
                memoryMb = memoryMb.takeIf { it > 0 },
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                javaPath = javaPath.trim().takeIf { it.isNotEmpty() },
                gameVersion = effectiveVersion,
                loaderVersion = loaderVersion.trim().ifEmpty { buildId.trim() },
            ),
        ).message.ifBlank { "已开始下载 $effectiveVersion" }
    }.getOrElse { "下载失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server version"], value = "切换指定实例的 Paper 版本（保留世界与配置，失败自动回滚）")
    fun switchVersion(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(defaultValue = "", help = "目标游戏/平台版本") version: String = "",
        @ShellOption(defaultValue = "", help = "指定 build ID/loader（留空使用推荐）") buildId: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 保持当前值）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 保持当前值）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 保持当前值）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "Java 路径（留空自动选择/托管下载）") javaPath: String = "",
        @ShellOption(defaultValue = "", help = "目标游戏版本（同 --version）") gameVersion: String = "",
        @ShellOption(defaultValue = "", help = "loader/build 版本") loaderVersion: String = "",
    ): String = runCatching {
        requireEnabled()
        val effectiveVersion = gameVersion.trim().ifEmpty { version.trim() }
        manager.switchVersion(
            id,
            ServerDownloadRequest(
                version = effectiveVersion,
                buildId = parseOptionalInt(buildId, "buildId"),
                memoryMb = memoryMb.takeIf { it > 0 },
                serverPort = serverPort.takeIf { it > 0 },
                rconPort = rconPort.takeIf { it > 0 },
                javaPath = javaPath.trim().takeIf { it.isNotEmpty() },
                gameVersion = effectiveVersion,
                loaderVersion = loaderVersion.trim().ifEmpty { buildId.trim() },
            ),
        ).message.ifBlank { "已开始切换版本到 $effectiveVersion" }
    }.getOrElse { "切换版本失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server cancel"], value = "取消指定实例正在进行的下载任务")
    fun cancelDownload(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        requireEnabled()
        manager.cancelTask(id).message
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

    // ─── 插件 / 模组管理 ─────────────────────────────

    @ShellMethod(key = ["server addon list"], value = "列出实例的插件/模组（含元数据与启用状态）")
    fun listAddons(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        val response = manager.listAddons(id)
        buildString {
            appendLine("${response.platform} ${response.kind} 目录: ${response.directory}（禁用目录 ${response.disabledDirectory}，运行中=${response.running}）")
            if (response.items.isEmpty()) appendLine("  （暂无${response.kind}）")
            response.items.forEach { item ->
                appendLine(
                    "  ${if (item.enabled) "[启用]" else "[禁用]"} ${item.fileName} · ${item.name}${if (item.version.isNotBlank()) " v${item.version}" else ""}" +
                        " · ${item.sizeBytes / 1024} KB${if (item.protected) " · [Aluer 托管/受保护]" else ""}" +
                        (if (item.authors.isNotEmpty()) " · 作者 ${item.authors.joinToString(",")}" else ""),
                )
            }
        }.trimEnd()
    }.getOrElse { "列出插件/模组失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server addon upload"], value = "上传插件/模组 JAR 到实例（plugins/ 或 mods/）")
    fun uploadAddon(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "本地 .jar 文件路径") filePath: String,
        @ShellOption(value = ["--replace"], defaultValue = "false", help = "覆盖同名文件") replace: Boolean = false,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "上传后若运行中自动重启生效") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val path = Path.of(filePath.trim())
        if (!Files.isRegularFile(path)) return@runCatching "文件不存在：$filePath"
        val response = Files.newInputStream(path).use { input ->
            manager.uploadAddon(id, path.fileName.toString(), input, replace, restart)
        }
        buildString {
            appendLine(response.message)
            if (response.restarting) appendLine("已提交实例重启任务，重启后生效")
            else if (response.restartRequired) appendLine("实例正在运行，需要重启服务器后生效（可运行 `server restart $id`）")
        }.trimEnd()
    }.getOrElse { "上传插件/模组失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server addon toggle"], value = "启用/禁用插件的插件/模组（移动到 *-disabled 目录）")
    fun toggleAddon(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "文件名，如 MyPlugin.jar") fileName: String,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "变更后若运行中自动重启生效") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val response = manager.toggleAddon(id, fileName, restart)
        buildString {
            appendLine(response.message)
            if (response.restarting) appendLine("已提交实例重启任务，重启后生效")
            else if (response.restartRequired) appendLine("实例正在运行，需要重启服务器后生效（可运行 `server restart $id`）")
        }.trimEnd()
    }.getOrElse { "切换插件/模组状态失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server addon download"], value = "下载实例中的插件/模组 JAR 到本地文件")
    fun downloadAddon(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "插件/模组文件名，如 MyPlugin.jar") fileName: String,
        @ShellOption(defaultValue = "", help = "本地目标文件或目录（留空保存到当前目录同名文件）") destination: String = "",
    ): String = runCatching {
        val source = manager.addonFile(id, fileName.trim()).toAbsolutePath().normalize()
        if (!Files.isRegularFile(source)) return@runCatching "文件不存在：$fileName"
        val rawTarget = destination.trim()
        val target = if (rawTarget.isEmpty()) {
            Path.of("").toAbsolutePath().resolve(source.fileName)
        } else {
            val candidate = Path.of(rawTarget).toAbsolutePath().normalize()
            if (Files.isDirectory(candidate)) candidate.resolve(source.fileName) else candidate
        }
        if (target.toAbsolutePath().normalize() == source) {
            return@runCatching "源文件与目标文件相同：$source"
        }
        target.parent?.let { Files.createDirectories(it) }
        Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        "已下载 ${source.fileName} -> $target（${Files.size(target)} 字节）"
    }.getOrElse { "下载插件/模组失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server addon remove"], value = "删除实例的插件/模组文件")
    fun removeAddon(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(help = "文件名") fileName: String,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "删除后若运行中自动重启生效") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val response = manager.deleteAddon(id, fileName, restart)
        buildString {
            appendLine(response.message)
            if (response.restarting) appendLine("已提交实例重启任务，重启后生效")
            else if (response.restartRequired) appendLine("实例正在运行，需要重启服务器后生效（可运行 `server restart $id`）")
        }.trimEnd()
    }.getOrElse { "删除插件/模组失败：${it.message ?: it.javaClass.simpleName}" }

    // ─── Geyser / Floodgate ────────────────────────────

    @ShellMethod(key = ["server geyser status"], value = "查看实例 Geyser/Floodgate 安装状态、自动配置与上游可用性")
    fun geyserStatus(@ShellOption(help = "实例 ID") id: String): String = runCatching {
        requireEnabled()
        val status = manager.geyserStatus(id)
        buildString {
            appendLine("实例 ${status.instanceId}（${status.platform} ${status.gameVersion}）")
            if (!status.supported) {
                appendLine("  Geyser: 不支持 - ${status.unsupportedReason ?: "当前平台无上游产物"}")
                return@buildString
            }
            appendLine(
                "  Geyser: ${if (status.geyserInstalled) "已安装 ${status.geyserVersion.ifBlank { status.geyserFile }}" else if (status.geyserAvailable) "未安装（可安装）" else "不可安装"}",
            )
            if (!status.geyserAvailable && !status.geyserUnavailableReason.isNullOrBlank()) {
                appendLine("    原因: ${status.geyserUnavailableReason}")
            }
            appendLine(
                "  Floodgate: " + when {
                    !status.floodgateSupported -> "不支持"
                    status.floodgateInstalled -> "已安装 ${status.floodgateVersion.ifBlank { status.floodgateFile }}"
                    status.floodgateAvailable -> "未安装（可安装）"
                    else -> "不可安装 - ${status.floodgateUnavailableReason ?: "无兼容版本"}"
                },
            )
            appendLine("  Bedrock 端口: ${status.bedrockPort} · Java 端口: ${status.javaPort.takeIf { it > 0 } ?: "-"} · auth-type=${status.authType.ifBlank { "-" }}")
            appendLine("  配置: ${status.configPath}")
            if (status.fabricApiRequired) {
                appendLine("  Fabric API: ${if (status.fabricApiInstalled) "已安装" else "缺失（安装时自动下载）"}")
            }
            status.warnings.forEach { appendLine("  [警告] $it") }
            if (status.installing) {
                appendLine("  安装中 ${status.installProgressPercent}%: ${status.installMessage}")
            } else if (!status.installError.isNullOrBlank()) {
                appendLine("  最近安装失败: ${status.installError}")
            }
        }.trimEnd()
    }.getOrElse { "读取 Geyser 状态失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server geyser install"], value = "安装/更新 Geyser 并自动配置（可选 Floodgate、Bedrock 端口与运行中自动重启）")
    fun installGeyser(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(value = ["--floodgate"], defaultValue = "false", help = "同时安装 Floodgate 并设置 auth-type=floodgate") floodgate: Boolean = false,
        @ShellOption(defaultValue = "0", help = "Bedrock 端口（0 使用默认 19132）") bedrockPort: Int = 0,
        @ShellOption(value = ["--restart"], defaultValue = "false", help = "服务端运行中时先停止，安装完成后自动重启") restart: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        val response = manager.installGeyser(
            id,
            GeyserInstallRequest(
                floodgate = floodgate,
                bedrockPort = bedrockPort.takeIf { it > 0 },
                restart = restart,
            ),
            wait = true,
        )
        response.message
    }.getOrElse { "安装 Geyser 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server geyser remove"], value = "卸载实例的 Geyser/Floodgate JAR（默认保留配置目录）")
    fun removeGeyser(
        @ShellOption(help = "实例 ID") id: String,
        @ShellOption(value = ["--remove-config"], defaultValue = "false", help = "同时删除 Geyser/Floodgate 配置目录") removeConfig: Boolean = false,
    ): String = runCatching {
        requireEnabled()
        manager.uninstallGeyser(id, removeConfig).message
    }.getOrElse { "卸载 Geyser 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["server stop-all"], value = "停止所有运行中的服务器实例（多实例逐个优雅停止）")
    fun stopAll(): String = runCatching {
        requireEnabled()
        val targets = manager.listDtos().filter { it.serverRunning || it.rconConnected }
        if (targets.isEmpty()) return@runCatching "没有正在运行的服务器"
        val stopped = mutableListOf<String>()
        val failed = mutableListOf<String>()
        targets.forEach { instance ->
            runCatching { manager.stopServer(instance.id) }
                .onSuccess { response ->
                    if (response.message.contains("仍在停止中")) {
                        stopped.add("${instance.name}(${instance.id}): ${response.message}")
                    } else {
                        stopped.add("${instance.name}(${instance.id})")
                    }
                }
                .onFailure { error ->
                    failed.add("${instance.name}(${instance.id}): ${error.message ?: error.javaClass.simpleName}")
                }
        }
        buildString {
            appendLine("已处理 ${targets.size} 个运行中的服务器：成功 ${stopped.size}，失败 ${failed.size}")
            stopped.forEach { appendLine("  [已停止] $it") }
            failed.forEach { appendLine("  [失败] $it") }
        }.trimEnd()
    }.getOrElse { "关闭所有服务器失败：${it.message ?: it.javaClass.simpleName}" }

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
