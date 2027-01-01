package com.aluer.desktop.config

import com.aluer.desktop.cli.LaunchArgs
import com.aluer.paths.AluerPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/**
 * 桌面客户端持久化设置。
 *
 * WHY：用户每次打开窗口都不应重新输入引擎地址、令牌和内嵌 JAR 路径；
 * 设置统一写入 `<Aluer目录>/data/desktop-settings.json`，与引擎的 Environment Profile 分离，
 * 因为桌面端连接信息属于“这台机器上的客户端”，而不是可分享的服务器环境档案。
 *
 * 安全约定：token 只持久化到用户目录文件并设置 0600 权限，且 [toString] 主动脱敏，
 * 防止对象被意外拼进日志或异常信息时泄露凭据。
 */
@Serializable
data class DesktopSettings(
    /** 引擎 HTTP 基地址。 */
    val engineUrl: String = DEFAULT_ENGINE_URL,
    /** 可选 Bearer 令牌；为空表示不携带 Authorization 头。 */
    val token: String = "",
    /** 是否启用定时刷新；SSE 存活时无论此开关如何都以事件流为准。 */
    val autoRefresh: Boolean = true,
    /** 轮询与当前页面自动刷新间隔（秒）。 */
    val refreshIntervalSeconds: Int = 5,
    /** 是否使用深色 Material 3 主题；默认使用浅色主题。 */
    val darkTheme: Boolean = false,
    /** 是否在启动时以子进程方式拉起内嵌引擎。 */
    val embedded: Boolean = false,
    /** 内嵌引擎 serverguard.jar 路径；为空时按默认候选路径查找。 */
    val engineJarPath: String = "",
    /** 内嵌引擎工作目录；为空时使用当前工作目录。 */
    val workingDir: String = "",
    /** 内嵌引擎首选端口；0 表示自动探测空闲端口，端口被占用时也会自动回退到空闲端口。 */
    val embeddedPort: Int = DEFAULT_ENGINE_PORT,
    /** 启动模式：LOCAL（本地 Spring 终端 + GUI）或 REMOTE（仅连接远程引擎）；空值按地址推断。 */
    val launchMode: String = "",
    /** Agent 插件 JAR 路径覆盖值；为空时自动查找。 */
    val agentJarPath: String = "",
    /** 是否以 Verbose/Debug 日志级别启动本地引擎。 */
    val verbose: Boolean = false,
) {
    /**
     * 输出脱敏描述。
     *
     * WHY：Kotlin data class 默认 toString 会携带 token，一旦调用方把设置对象写入日志就会泄露；
     * 这里显式覆盖，保证任何日志里只出现“是否已配置令牌”。
     */
    override fun toString(): String =
        "DesktopSettings(engineUrl=$engineUrl, token=${if (token.isBlank()) "<empty>" else "<redacted>"}, " +
            "autoRefresh=$autoRefresh, refreshIntervalSeconds=$refreshIntervalSeconds, darkTheme=$darkTheme, " +
            "embedded=$embedded, engineJarPath=$engineJarPath, workingDir=$workingDir, embeddedPort=$embeddedPort, " +
            "launchMode=$launchMode, verbose=$verbose)"

    /** 归一化从磁盘或命令行合并得到的设置，避免异常值导致定时器或网络层崩溃。 */
    fun normalized(): DesktopSettings {
        val url = engineUrl.trim().trimEnd('/').ifBlank { DEFAULT_ENGINE_URL }
        val interval = refreshIntervalSeconds.coerceIn(MIN_REFRESH_SECONDS, MAX_REFRESH_SECONDS)
        val port = embeddedPort.coerceIn(0, 65535)
        return copy(
            engineUrl = url,
            refreshIntervalSeconds = interval,
            embeddedPort = port,
            engineJarPath = engineJarPath.trim(),
            workingDir = workingDir.trim(),
            launchMode = normalizeLaunchMode(launchMode, url),
            agentJarPath = agentJarPath.trim(),
        )
    }

    /**
     * 将命令行参数合并到已持久化设置上。
     *
     * 仅当命令行显式给出对应参数时才覆盖，未给出的字段保持用户上次保存值；
     * `--embedded` 为独立布尔开关，不覆盖其他连接字段，由启动流程在内嵌引擎就绪后更新引擎地址。
     */
    fun mergedWith(args: LaunchArgs): DesktopSettings {
        val merged = copy(
            engineUrl = args.engineUrl ?: engineUrl,
            token = args.token ?: token,
            embedded = if (args.embedded) true else embedded,
            engineJarPath = args.engineJar ?: engineJarPath,
            embeddedPort = args.port ?: embeddedPort,
            launchMode = args.launchMode
                ?: if (args.engineUrl != null) MODE_REMOTE
                else if (args.embedded) MODE_LOCAL
                else launchMode,
            agentJarPath = args.agentJar ?: agentJarPath,
            verbose = if (args.verbose) true else verbose,
        )
        return merged.normalized()
    }

    companion object {
        const val DEFAULT_ENGINE_URL = "http://127.0.0.1:8080"
        const val DEFAULT_ENGINE_PORT = 8080
        const val MODE_LOCAL = "LOCAL"
        const val MODE_REMOTE = "REMOTE"
        const val MIN_REFRESH_SECONDS = 1
        const val MAX_REFRESH_SECONDS = 300

        /** 判断地址是否指向本机回环地址。 */
        fun isLoopbackUrl(raw: String): Boolean {
            val host = runCatching { URI(raw.trim()).host }.getOrNull()?.lowercase()
            return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        }

        /**
         * 计算同进程 GUI 启动时的初始连接设置。
         *
         * WHY：桌面 GUI 与本地 Spring 引擎同进程启动，但用户可能已在“连接已有引擎”中
         * 保存了远程地址与令牌。只有未保存远程目标时才把 GUI 指向本地引擎，避免重启后
         * 远程管理连接被本地引擎覆盖。
         */
        fun resolveInitialSettings(stored: DesktopSettings, localEngineUrl: String, localEngineToken: String): DesktopSettings {
            if (stored.launchMode == MODE_REMOTE && !isLoopbackUrl(stored.engineUrl) && stored.engineUrl.isNotBlank()) {
                return stored.copy(embedded = false).normalized()
            }
            return stored.copy(
                engineUrl = localEngineUrl.trim().trimEnd('/'),
                token = localEngineToken,
                launchMode = MODE_LOCAL,
                embedded = false,
            ).normalized()
        }

        /** 当前设置是否指向非本机回环的远程引擎。 */
        fun isRemoteTarget(settings: DesktopSettings): Boolean =
            settings.launchMode == MODE_REMOTE && !isLoopbackUrl(settings.engineUrl)

        /** 根据引擎地址推断连接模式：回环地址视为本机，其余视为远程。 */
        fun launchModeForUrl(engineUrl: String): String =
            if (isLoopbackUrl(engineUrl)) MODE_LOCAL else MODE_REMOTE

        /** 关闭桌面端时是否需要停止服务端：远程连接只断开，不停止远程实例。 */
        fun shouldStopServersOnShutdown(settings: DesktopSettings): Boolean = !isRemoteTarget(settings)

        /** 归一化启动模式：非法/空值按引擎地址是否本机回环推断。 */
        fun normalizeLaunchMode(raw: String?, engineUrl: String): String {
            return when (raw?.trim()?.uppercase()) {
                MODE_LOCAL -> MODE_LOCAL
                MODE_REMOTE -> MODE_REMOTE
                else -> if (isLoopbackUrl(engineUrl)) MODE_LOCAL else MODE_REMOTE
            }
        }

        /** 校验用户输入的引擎地址，供设置页和连接测试使用。 */
        fun validateEngineUrl(raw: String): String? {
            val value = raw.trim()
            if (value.isEmpty()) return "引擎地址不能为空"
            val uri = runCatching { URI(value) }.getOrNull() ?: return "引擎地址格式不合法或缺少主机名"
            if (uri.scheme != "http" && uri.scheme != "https") return "引擎地址必须以 http:// 或 https:// 开头"
            if (uri.host.isNullOrBlank()) return "引擎地址缺少主机名"
            if (uri.port !in -1..65535) return "引擎端口不合法"
            return null
        }

        /** 校验刷新间隔输入；返回 null 表示合法。 */
        fun validateRefreshInterval(value: Int): String? =
            if (value in MIN_REFRESH_SECONDS..MAX_REFRESH_SECONDS) {
                null
            } else {
                "刷新间隔必须在 $MIN_REFRESH_SECONDS–$MAX_REFRESH_SECONDS 秒之间"
            }
    }
}

/**
 * `<Aluer目录>/data/desktop-settings.json` 读写器。
 *
 * WHY：集中处理目录创建、原子替换与权限收紧，避免设置写到一半进程退出后留下损坏 JSON；
 * 读取失败时回退默认设置而不是阻止客户端启动，保证用户仍能进入设置页修复连接。
 */
class SettingsStore(
    private val path: Path = defaultSettingsPath(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 当前设置文件路径（只读展示/测试使用）。 */
    fun filePath(): Path = path

    /** 读取设置；文件不存在、不可读或内容损坏时返回默认设置。 */
    fun load(): DesktopSettings {
        if (!Files.exists(path)) return DesktopSettings()
        return runCatching {
            val text = Files.readString(path, StandardCharsets.UTF_8)
            json.decodeFromString(DesktopSettings.serializer(), text).normalized()
        }.getOrDefault(DesktopSettings())
    }

    /**
     * 保存设置。
     *
     * 写入同目录临时文件后原子移动，并在 POSIX 文件系统上把权限收紧为 0600，
     * 避免同机其他用户读取令牌。任何异常都会向上抛出，由设置页提示保存失败。
     */
    fun save(settings: DesktopSettings) {
        val normalized = settings.normalized()
        val parent = path.toAbsolutePath().parent
        if (parent != null) {
            Files.createDirectories(parent)
            bestEffortPermissions(parent, "rwx------")
        }
        val tmp = path.resolveSibling("${path.fileName}.tmp-${ProcessHandle.current().pid()}")
        val content = json.encodeToString(DesktopSettings.serializer(), normalized) + "\n"
        Files.writeString(tmp, content, StandardCharsets.UTF_8)
        bestEffortPermissions(tmp, "rw-------")
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        }
        bestEffortPermissions(path, "rw-------")
    }

    /** 尝试收紧 POSIX 权限；Windows 等不支持 POSIX 的平台上静默跳过。 */
    private fun bestEffortPermissions(target: Path, mode: String) {
        val perms = mode.toPosixPermissions() ?: return
        runCatching { Files.setPosixFilePermissions(target, perms) }
    }

    private fun String.toPosixPermissions(): Set<PosixFilePermission>? {
        if (length != 9) return null
        val result = mutableSetOf<PosixFilePermission>()
        fun add(ch: Char, read: PosixFilePermission, write: PosixFilePermission, execute: PosixFilePermission) {
            when (ch) {
                'r' -> result.add(read)
                'w' -> result.add(write)
                'x' -> result.add(execute)
            }
        }
        add(this[0], PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        add(this[1], PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        add(this[2], PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
        add(this[3], PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
        add(this[4], PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
        add(this[5], PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE)
        add(this[6], PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
        add(this[7], PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
        add(this[8], PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE)
        return result
    }

    companion object {
        /**
         * 默认设置路径。
         *
         * 允许通过系统属性 `aluer.desktop.settings` 覆盖路径（自动化测试/便携部署使用），
         * 否则落到 Aluer 数据目录 `<Aluer目录>/data/desktop-settings.json`。
         */
        fun defaultSettingsPath(): Path {
            val override = System.getProperty("aluer.desktop.settings")?.trim()
            if (!override.isNullOrEmpty()) return Paths.get(override)
            return AluerPaths.desktopSettingsFile()
        }
    }
}
