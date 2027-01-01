package com.aluer.server.setup

import com.aluer.config.AluerConfigService
import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.protocol.setup.DownloadRequestDto
import com.aluer.protocol.setup.PaperBuildDto
import com.aluer.protocol.setup.PaperVersionDto
import com.aluer.protocol.setup.SetupJobDto
import com.aluer.protocol.setup.SetupPhases
import com.aluer.protocol.server.ServerPlatform
import com.aluer.protocol.setup.SetupStatusDto
import com.aluer.selfhost.EulaService
import com.aluer.selfhost.MinecraftServerProcessManager
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.SelfHostedSetupService
import com.aluer.selfhost.ServerInstanceStore
import com.aluer.selfhost.platform.PlatformCatalogService
import com.aluer.selfhost.platform.PlatformVersionRules
import com.aluer.protocol.server.ServerPlatformLoaderDto
import com.aluer.protocol.server.ServerPlatformVersionDto
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 无 GUI 环境（无 X11/Wayland 显示或设置 `GUI=0`）下的 CLI 初始化向导。
 *
 * <p>与桌面端部署向导 `SetupWizard` 等价：自托管启用 → 选择服务端品牌（Paper/Purpur/Folia/Leaves/Leaf/Velocity/Fabric/Forge/NeoForge）
 * → 选择版本与构建/加载器 → 下载/安装并显示进度 → 需要 Mojang EULA 的平台展示正文并要求明确 agree/decline
 * → 同意后自动初始化、注入 Agent、启动服务端并接管 RCON 或进入控制台模式 → 写入 `onboarding.json` 完成标记。
 * 同时提供 `selfhost install` 的非交互流程。</p>
 *
 * <p>所有业务操作复用 [SelfHostedSetupService] 状态机；本类只负责终端交互与等待任务完成。
 * 首次启动时由 [CliSetupWizardAutoRunner] 在 cli Profile 下自动触发。</p>
 */
@Component
class CliSetupWizard(
    private val config: ServerGuardConfig,
    private val setupService: SelfHostedSetupService,
    private val paperApiClient: PaperApiClient,
    private val eulaService: EulaService,
    private val configService: AluerConfigService,
    private val store: ServerInstanceStore,
    private val platformCatalog: PlatformCatalogService,
    @Value("\${aluer.cli.wizard:auto}") private val mode: String = "auto",
) {
    private val logger = LoggerFactory.getLogger(CliSetupWizard::class.java)
    private val stateJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Serializable
    data class CliOnboardingState(
        val completed: Boolean = false,
        val mode: String = "",
        val completedAt: Long = 0L,
        val wizardVersion: Int = 1,
    )

    /** 自动模式（cli Profile 启动、Spring Shell 交互前）入口。 */
    fun runAutoIfNeeded() {
        val normalized = mode.trim().lowercase(Locale.ROOT)
        if (normalized in setOf("never", "off", "false", "0")) return
        val forced = normalized in setOf("always", "force", "true", "1")
        if (!forced && isInitialized()) return
        if (!forced && !isInteractiveInput()) {
            println("[Aluer] 检测到首次启动（无 GUI / CLI 模式），但当前不是交互式终端，跳过 CLI 初始化向导。")
            println("        请在交互式终端中运行 `wizard`，或运行 `selfhost install --version <版本> --accept-eula` 完成初始化。")
            return
        }
        try {
            runInteractive()
        } catch (e: Exception) {
            logger.error("CLI 初始化向导失败: {}", e.message ?: e.javaClass.simpleName)
            println("[Aluer] 初始化向导失败: ${e.message ?: e.javaClass.simpleName}")
            println("        可修复问题后运行 `wizard` 重新开始，或使用 `selfhost` 命令分步操作。")
        }
    }

    /**
     * 是否存在可用的交互输入：有系统控制台，或用户显式设置 GUI=0（例如 IDE 运行控制台
     * 中 `System.console()` 可能为 null，但 stdin 仍可读取；若 stdin 为 EOF 向导会立即取消返回）。
     */
    private fun isInteractiveInput(): Boolean {
        if (System.console() != null) return true
        val gui = System.getenv("GUI")?.trim()?.lowercase(Locale.ROOT)
        val aluerGui = System.getenv("ALUER_GUI")?.trim()?.lowercase(Locale.ROOT)
        val disabled = setOf("0", "false", "no", "off")
        return gui in disabled || aluerGui in disabled
    }

    /** 是否已完成首次初始化（onboarding 标记或任一实例已有安装/初始化进度）。 */
    fun isInitialized(): Boolean {
        if (loadOnboarding().completed) return true
        return store.list().any { instance ->
            val state = instance.state
            state.phase != SetupPhases.NOT_CONFIGURED ||
                state.jarName.isNotBlank() ||
                state.eulaAcceptedAt != null
        }
    }

    /** 运行交互式初始化向导；返回最终结果文本。 */
    fun runInteractive(
        input: BufferedReader = BufferedReader(InputStreamReader(System.`in`)),
        out: PrintStream = System.out,
    ): String {
        out.println()
        out.println("============================================================")
        out.println("  Aluer ServerUtility 终端初始化向导")
        out.println("  （未检测到图形界面或已设置 GUI=0，由 CLI 负责初始化）")
        out.println("============================================================")
        out.println("数据目录: ${AluerPaths.dataDirPath()}")
        out.println("服务端目录: ${AluerPaths.serverRoot()}")
        out.println("正在准备服务端品牌与版本目录…")

        val defaults = setupService.buildDefaults()
        try {
            enableSelfHost(out)
        } catch (e: Exception) {
            val message = "启用自托管失败: ${e.message ?: e.javaClass.simpleName}"
            out.println(message)
            return message
        }

        val platform = selectPlatform(input, out) ?: return cancel(out)
        val version = runCatching { selectPlatformVersion(input, out, platform) }.getOrElse { error ->
            val message = "获取 ${platform.displayName} 版本目录失败: ${error.message ?: error.javaClass.simpleName}"
            out.println(message)
            return message
        } ?: return cancel(out)

        val loader = runCatching { selectPlatformLoader(input, out, platform, version) }.getOrElse { error ->
            val message = "获取 ${platform.displayName} $version 构建/加载器列表失败: ${error.message ?: error.javaClass.simpleName}"
            out.println(message)
            return message
        } ?: return cancel(out)
        val loaderVersion = loader.id.ifBlank { loader.version }
        val buildId = loaderVersion.toIntOrNull()

        val memoryMb = askIntInRange(
            input, out,
            prompt = "内存（MB，${MinecraftServerProcessManager.MIN_MEMORY_MB}-${MinecraftServerProcessManager.MAX_MEMORY_MB}）",
            default = defaults.memoryMb.takeIf { it in MinecraftServerProcessManager.MIN_MEMORY_MB..MinecraftServerProcessManager.MAX_MEMORY_MB } ?: 2048,
            min = MinecraftServerProcessManager.MIN_MEMORY_MB,
            max = MinecraftServerProcessManager.MAX_MEMORY_MB,
        ) ?: return cancel(out)
        val serverPort = askIntInRange(input, out, if (platform.proxy) "代理端口" else "服务端端口", defaults.serverPort, 1, 65535)
            ?: return cancel(out)
        val rconPort = if (platform.supportsRcon) {
            askIntInRange(input, out, "RCON 端口", defaults.rconPort.takeIf { it != serverPort } ?: 25575, 1, 65535)
                ?: return cancel(out)
        } else {
            defaults.rconPort.takeIf { it != serverPort } ?: 25575
        }
        if (platform.supportsRcon && serverPort == rconPort) {
            out.println("服务端端口与 RCON 端口不能相同（$serverPort），请重新运行向导。")
            return "端口冲突，已取消初始化向导"
        }
        val serverDirAnswer = ask(input, out, "服务端目录（直接回车使用 ${defaults.serverDir}）: ")
            ?: return cancel(out)
        val serverDir = serverDirAnswer.ifBlank { defaults.serverDir }

        val javaRuntimes = runCatching { setupService.detectJavaRuntimes(refresh = true) }.getOrDefault(emptyList())
        out.println("正在检测系统 Java 运行时…")
        if (javaRuntimes.isNotEmpty()) {
            out.println("检测到 ${javaRuntimes.size} 个 Java 运行时：")
            out.println("  0) 自动选择（按服务端版本匹配，必要时下载托管 Temurin）")
            javaRuntimes.forEachIndexed { index, runtime ->
                val details = buildString {
                    append("Java ${runtime.majorVersion.takeIf { it > 0 } ?: runtime.version}")
                    if (runtime.version.isNotBlank() && runtime.majorVersion > 0) append(" · ${runtime.version}")
                    if (runtime.vendor.isNotBlank()) append(" · ${runtime.vendor}")
                    if (runtime.managed) append(" · Aluer 托管")
                    append(" · ${runtime.path}")
                }
                out.println("  ${index + 1}) $details")
            }
        } else {
            out.println("未检测到本地 Java 运行时；初始化时将自动下载 Temurin JRE 托管到 ${AluerPaths.managedJavaRoot()}。")
        }
        var javaPath: String? = null
        while (true) {
            val javaAnswer = ask(input, out, "选择 Java 编号（0 自动选择），或直接输入 Java 路径: ")
                ?: return cancel(out)
            if (javaAnswer.isBlank() || javaAnswer.trim() == "0") {
                javaPath = null
                break
            }
            val index = javaAnswer.trim().toIntOrNull()
            if (index != null) {
                if (index in 1..javaRuntimes.size) {
                    javaPath = javaRuntimes[index - 1].path
                    break
                }
                out.println("无效编号：请输入 0-${javaRuntimes.size}，或直接输入 Java 可执行文件路径。")
                continue
            }
            javaPath = javaAnswer.trim()
            break
        }

        var installGeyser = false
        var installFloodgate = false
        var geyserBedrockPort = 19132
        if (platform.supportsGeyser) {
            out.println()
            out.println("基岩版互通（Geyser）可选配置：")
            val enable = ask(input, out, "是否安装 Geyser 并自动配置? [y/N]: ")
            installGeyser = enable?.lowercase(Locale.ROOT) in setOf("y", "yes", "true", "1")
            if (installGeyser) {
                val floodgate = ask(input, out, "是否同时安装 Floodgate（正版服允许基岩玩家加入）? [y/N]: ")
                installFloodgate = floodgate?.lowercase(Locale.ROOT) in setOf("y", "yes", "true", "1")
                while (true) {
                    val port = askIntInRange(input, out, "Geyser Bedrock 端口", 19132, 1, 65535) ?: return cancel(out)
                    geyserBedrockPort = port
                    val conflictsServer = port == serverPort
                    val conflictsRcon = platform.supportsRcon && port == rconPort
                    if (!conflictsServer && !conflictsRcon) break
                    out.println("Geyser Bedrock 端口不能与服务器/RCON 端口相同，请重新输入。")
                }
            }
        } else {
            out.println()
            out.println("提示：${platform.displayName} 上游没有 Geyser/Floodgate 产物，跳过基岩版互通安装。")
        }

        out.println()
        out.println("即将部署：")
        out.println("  服务端品牌: ${platform.displayName}")
        out.println("  游戏版本: $version")
        out.println("  构建 / 加载器: $loaderVersion")
        out.println("  内存: $memoryMb MB")
        out.println("  端口: server=$serverPort" + if (platform.supportsRcon) ", rcon=$rconPort" else "（代理控制台模式）")
        out.println("  目录: $serverDir")
        out.println("  Java: ${javaPath ?: "自动选择 / 托管下载"}")
        out.println(
            "  Geyser: " + if (installGeyser) {
                "安装" + (if (installFloodgate) "（同时安装 Floodgate）" else "") + "，Bedrock 端口 $geyserBedrockPort"
            } else {
                "不安装"
            },
        )
        val confirm = ask(input, out, "开始下载并初始化? [Y/n]: ")
        if (confirm == null || confirm.lowercase(Locale.ROOT) in setOf("n", "no")) {
            out.println("已取消初始化向导")
            return "已取消初始化向导"
        }

        val start = try {
            setupService.startDownload(
                DownloadRequestDto(
                    version = version,
                    buildId = if (platform == ServerPlatform.PAPER) buildId else null,
                    serverDir = serverDir,
                    memoryMb = memoryMb,
                    serverPort = serverPort,
                    rconPort = rconPort,
                    javaPath = javaPath,
                    platform = platform.id,
                    loaderVersion = loaderVersion,
                    installGeyser = installGeyser,
                    installFloodgate = installFloodgate,
                    geyserBedrockPort = if (installGeyser) geyserBedrockPort else null,
                ),
            )
        } catch (e: Exception) {
            val message = "启动下载失败: ${e.message ?: e.javaClass.simpleName}"
            out.println(message)
            return message
        }
        out.println(start.message ?: "已开始部署 ${platform.displayName} $version")
        if (!awaitDownload(out)) {
            val message = "部署失败: ${setupService.status().lastError ?: "未知错误"}"
            out.println(message)
            out.println("修复后可在终端运行 `selfhost install --platform ${platform.id} --version $version` 或 `wizard` 重试。")
            return message
        }

        if (platform.requiresEula) {
            val agreement = synchronizeEula(input, out) ?: return cancel(out)
            if (!agreement) {
                runCatching { setupService.declineEula() }
                val message = "您已拒绝 Minecraft EULA，未写入 eula.txt，服务端未初始化。"
                out.println(message)
                out.println("之后可运行 `wizard` 或 `selfhost agree` 重新同意。")
                return message
            }
        } else {
            out.println("${platform.displayName} 无需 Minecraft EULA，继续初始化并启动（控制台模式）。")
        }

        val agreeResult = runCatching { setupService.agreeEula() }.getOrElse { error ->
            val message = "开始初始化失败: ${error.message ?: error.javaClass.simpleName}"
            out.println(message)
            return message
        }
        out.println(agreeResult.message ?: "开始初始化服务端并注入 Agent")

        val finalStatus = awaitInitialization(out)
        if (finalStatus.phase == SetupPhases.READY) {
            markOnboardingCompleted("selfhosted")
            val summary = readySummary(finalStatus)
            out.println(summary)
            return summary
        }
        val message = "初始化失败: ${finalStatus.lastError ?: "状态 ${finalStatus.phase}"}"
        out.println(message)
        out.println("可运行 `selfhost init` 重试初始化，或运行 `wizard` 重新开始。")
        return message
    }

    /**
     * 非交互安装（spring shell `selfhost install` 使用）。
     *
     * EULA 必须通过 `acceptEula=true`（命令行显式 `--accept-eula`）明确同意；
     * 未指定时下载完成后停在 EULA_PENDING，由 `selfhost eula` / `selfhost agree` 继续。
     */
    fun installNonInteractive(
        version: String,
        buildId: Int? = null,
        memoryMb: Int? = null,
        serverPort: Int? = null,
        rconPort: Int? = null,
        serverDir: String? = null,
        javaPath: String? = null,
        acceptEula: Boolean = false,
        platform: String = "PAPER",
        loaderVersion: String = "",
        installGeyser: Boolean = false,
        installFloodgate: Boolean = false,
        geyserBedrockPort: Int? = null,
        out: PrintStream = System.out,
    ): String {
        if (version.isBlank()) return "缺少 --version 参数（例如 selfhost install --version 1.21.1 --accept-eula）"
        val defaults = setupService.buildDefaults()
        try {
            enableSelfHost(out)
            val start = setupService.startDownload(
                DownloadRequestDto(
                    version = version.trim(),
                    buildId = buildId,
                    serverDir = serverDir?.trim().orEmpty().ifEmpty { defaults.serverDir },
                    memoryMb = memoryMb ?: defaults.memoryMb,
                    serverPort = serverPort ?: defaults.serverPort,
                    rconPort = rconPort ?: defaults.rconPort,
                    javaPath = javaPath?.trim()?.takeIf { it.isNotEmpty() },
                    platform = platform,
                    loaderVersion = loaderVersion,
                    installGeyser = installGeyser,
                    installFloodgate = installFloodgate,
                    geyserBedrockPort = geyserBedrockPort,
                ),
            )
            out.println(start.message ?: "已开始下载 $platform ${version.trim()}")
        } catch (e: Exception) {
            return "开始安装失败: ${e.message ?: e.javaClass.simpleName}"
        }
        if (!awaitDownload(out)) {
            return "下载失败: ${setupService.status().lastError ?: "未知错误"}"
        }
        val resolvedPlatform = ServerPlatform.fromIdOrDefault(platform)
        val eula = if (resolvedPlatform.requiresEula) runCatching { eulaService.getEula() }.getOrNull() else null
        if (eula != null) {
            out.println("Minecraft EULA 来源: ${eula.sourceUrl}")
            if (acceptEula) {
                out.println("---------------- Minecraft EULA 正文 ----------------")
                out.println(eula.text)
                out.println("-----------------------------------------------------")
            } else {
                out.println("（正文可通过 `selfhost eula` 查看）")
            }
        }
        if (resolvedPlatform.requiresEula && !acceptEula) {
            return "下载完成，当前等待 EULA 同意。请运行 `selfhost eula` 查看正文后执行 `selfhost agree`，" +
                "或使用 `selfhost install --version $version --accept-eula` 表示明确同意。"
        }
        if (resolvedPlatform.requiresEula) {
            val agree = try {
                setupService.agreeEula()
            } catch (e: Exception) {
                return "同意 EULA 失败: ${e.message ?: e.javaClass.simpleName}"
            }
            out.println(agree.message ?: "已同意 Minecraft EULA，开始初始化服务端")
        } else {
            val init = try {
                setupService.initialize()
            } catch (e: Exception) {
                return "启动初始化失败: ${e.message ?: e.javaClass.simpleName}"
            }
            out.println(init.message ?: "开始初始化 ${resolvedPlatform.displayName}")
        }
        val status = awaitInitialization(out)
        if (status.phase == SetupPhases.READY) {
            markOnboardingCompleted("selfhosted")
            return readySummary(status)
        }
        return "初始化失败: ${status.lastError ?: "状态 ${status.phase}"}"
    }

    /** 下载阶段等待，直到 EULA_PENDING（成功）或 FAILED（失败）。 */
    fun awaitDownload(out: PrintStream = System.out): Boolean {
        var lastPercent = -1
        var lastMessage = ""
        var lastPhase = ""
        while (true) {
            val status = setupService.status()
            val job = status.activeJob ?: status.job
            when (status.phase) {
                SetupPhases.EULA_PENDING -> {
                    out.println()
                    out.println("  服务端下载/安装完成并已通过校验，等待 EULA 同意")
                    return true
                }
                SetupPhases.FAILED -> {
                    out.println()
                    out.println("  下载/安装失败: ${status.lastError ?: job?.error ?: "未知错误"}")
                    return false
                }
                SetupPhases.DOWNLOADING, SetupPhases.INSTALLING -> {
                    val percent = job?.progressPercent ?: -1
                    val message = job?.message.orEmpty()
                    if (percent >= 0 && (lastPercent < 0 || percent == 100 || percent - lastPercent >= 5)) {
                        out.println("  [下载] ${percent}%  ${message.trim()}".trimEnd())
                        lastPercent = percent
                        lastMessage = message
                    } else if (message.isNotBlank() && message != lastMessage) {
                        out.println("  [下载] $message")
                        lastMessage = message
                    } else if (lastPhase.isNotEmpty() && lastPhase != status.phase) {
                        out.println("  [阶段] ${status.phase}")
                    }
                }
                else -> {
                    if (status.phase != lastPhase) {
                        out.println("  [阶段] ${status.phase} ${status.lastError.orEmpty()}".trimEnd())
                    }
                    // 尚未进入下载流程（例如状态被外部重置）
                    if (status.phase == SetupPhases.NOT_CONFIGURED || status.phase == SetupPhases.STOPPED ||
                        status.phase == SetupPhases.READY
                    ) {
                        return false
                    }
                }
            }
            lastPhase = status.phase
            try {
                Thread.sleep(300L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                out.println("等待下载被中断")
                return false
            }
        }
    }

    /** 初始化阶段等待，直到 READY 或 FAILED/STOPPED。 */
    fun awaitInitialization(out: PrintStream = System.out): SetupStatusDto {
        var lastPhase = ""
        var lastMessage = ""
        while (true) {
            val status = setupService.status()
            val job = status.activeJob ?: status.job
            if (status.phase != lastPhase) {
                out.println("  [${status.phase}] ${job?.message.orEmpty()}".trimEnd())
                lastPhase = status.phase
                lastMessage = job?.message.orEmpty()
            } else {
                val message = job?.message.orEmpty()
                if (message.isNotBlank() && message != lastMessage) {
                    out.println("  $message")
                    lastMessage = message
                }
            }
            if (status.phase == SetupPhases.READY ||
                status.phase == SetupPhases.FAILED ||
                status.phase == SetupPhases.STOPPED
            ) {
                return status
            }
            try {
                Thread.sleep(400L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                out.println("等待初始化被中断")
                return setupService.status()
            }
        }
    }

    /** 读取并写入首次启动向导完成标记（与桌面端 OnboardingStore 格式一致）。 */
    fun markOnboardingCompleted(mode: String = "selfhosted") {
        val file = AluerPaths.onboardingFile()
        val parent = file.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val state = CliOnboardingState(
            completed = true,
            mode = mode,
            completedAt = System.currentTimeMillis(),
            wizardVersion = 1,
        )
        val tmp = file.resolveSibling("${file.fileName}.tmp-${ProcessHandle.current().pid()}")
        Files.writeString(tmp, stateJson.encodeToString(CliOnboardingState.serializer(), state) + "\n")
        restrictFile(tmp)
        try {
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
            }
            restrictFile(file)
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    fun loadOnboarding(): CliOnboardingState {
        val file = AluerPaths.onboardingFile()
        if (!Files.isRegularFile(file)) return CliOnboardingState()
        return runCatching {
            stateJson.decodeFromString(CliOnboardingState.serializer(), Files.readString(file))
        }.getOrDefault(CliOnboardingState())
    }

    // ─── 交互辅助 ─────────────────────────────────────

    private fun selectPlatform(input: BufferedReader, out: PrintStream): ServerPlatform? {
        val platforms = ServerPlatform.entries
        out.println()
        out.println("请选择服务端品牌：")
        platforms.forEachIndexed { index, platform ->
            val tags = buildList {
                if (platform.proxy) add("跨服代理")
                if (platform.supportsRcon) add("RCON")
                if (platform.supportsAgent) add("Agent:${platform.agentKind ?: "-"}")
                if (!platform.requiresEula) add("无 EULA")
                add("${platform.addonDirectory}/")
            }.joinToString(", ")
            out.println("  [${index + 1}] ${platform.displayName}  ($tags) — ${platform.description}")
        }
        out.println("提示：直接回车选择 Paper；输入序号、平台 ID 或 q 取消")
        while (true) {
            val answer = ask(input, out, "请选择服务端品牌: ") ?: return null
            when (answer.lowercase(Locale.ROOT)) {
                "" -> return ServerPlatform.PAPER
                "q", "quit", "exit" -> return null
                else -> {
                    val byIndex = answer.toIntOrNull()?.takeIf { it in 1..platforms.size }?.let { platforms[it - 1] }
                    val byId = ServerPlatform.fromId(answer)
                    val chosen = byIndex ?: byId
                    if (chosen != null) return chosen
                    out.println("无效的平台：$answer")
                }
            }
        }
    }

    private fun selectPlatformVersion(input: BufferedReader, out: PrintStream, platform: ServerPlatform): String? {
        var includePrerelease = false
        var catalog = platformCatalog.listVersions(platform, includePrerelease)
        while (true) {
            val versions: List<ServerPlatformVersionDto> = catalog.versions
            if (versions.isEmpty()) {
                out.println("未获取到可用 ${platform.displayName} 版本，请检查网络连接。")
                return null
            }
            out.println()
            out.println(
                "可用 ${platform.displayName} 版本（当前${if (includePrerelease) "包含" else "不包含"}预发布版本，共 ${versions.size} 个）：",
            )
            versions.take(30).forEachIndexed { index, version ->
                val tags = ArrayList<String>()
                if (version.recommended) tags.add("推荐")
                if (version.prerelease) tags.add("预发布")
                version.javaMinimum?.let { tags.add("Java ${it}+") }
                val suffix = if (tags.isEmpty()) "" else "  (${tags.joinToString(", ")})"
                out.println("  [${index + 1}] ${version.version}$suffix")
            }
            if (versions.size > 30) out.println("  ... 其余 ${versions.size - 30} 个版本可输入版本号直接选择")
            val recommended = catalog.recommendedVersion ?: versions.first().version
            out.println("提示：直接回车使用推荐版本 $recommended；输入 p 切换预发布显示；输入 q 取消")
            val answer = ask(input, out, "请选择版本序号或版本号: ") ?: return null
            when (answer.lowercase(Locale.ROOT)) {
                "" -> return recommended
                "q", "quit", "exit" -> return null
                "p", "pre", "prerelease" -> {
                    includePrerelease = !includePrerelease
                    catalog = platformCatalog.listVersions(platform, includePrerelease)
                    continue
                }
                else -> {
                    val byIndex = answer.toIntOrNull()?.takeIf { it in versions.indices }?.let { versions[it].version }
                    val candidate = byIndex ?: answer
                    if (!PlatformVersionRules.isValidGameVersion(platform, candidate)) {
                        out.println("${platform.displayName} 不支持版本：$candidate")
                        continue
                    }
                    if (versions.none { it.version == candidate } && !includePrerelease) {
                        out.println("版本不在当前目录列表中：$candidate（可输入 p 查看预发布版本）")
                        continue
                    }
                    return candidate
                }
            }
        }
    }

    private fun selectPlatformLoader(
        input: BufferedReader,
        out: PrintStream,
        platform: ServerPlatform,
        gameVersion: String,
    ): ServerPlatformLoaderDto? {
        val response = platformCatalog.listLoaders(platform, gameVersion, false).let { catalog ->
            if (catalog.loaders.isNotEmpty()) catalog
            else platformCatalog.listLoaders(platform, gameVersion, true)
        }
        val loaders = response.loaders
        if (loaders.isEmpty()) {
            out.println("${platform.displayName} $gameVersion 没有可用构建/加载器")
            return null
        }
        val recommendedId = response.recommendedLoaderVersion
            ?: loaders.firstOrNull { it.recommended }?.id
            ?: loaders.first().id
        val recommended = loaders.firstOrNull { it.id == recommendedId } ?: loaders.first()
        val label = if (platform.id in setOf("PAPER", "PURPUR", "FOLIA", "VELOCITY")) "构建" else "加载器/构建"
        out.println()
        out.println("${platform.displayName} $gameVersion 可用${label}（显示最近 ${minOf(loaders.size, 20)} 个）：")
        loaders.take(20).forEach { loader ->
            val mark = if (loader.id == recommended.id) " [推荐]" else ""
            out.println("  ${loader.id}  ${loader.channel}  ${loader.name.take(80)}$mark")
        }
        out.println("提示：直接回车使用推荐 ${recommended.id}；输入 q 取消")
        while (true) {
            val answer = ask(input, out, "请选择 ${label} ID/版本: ") ?: return null
            when (answer.lowercase(Locale.ROOT)) {
                "" -> return recommended
                "q", "quit", "exit" -> return null
                else -> {
                    val match = loaders.firstOrNull { it.id == answer || it.version == answer }
                    if (match != null) return match
                    out.println("无效的 ${label}：$answer")
                }
            }
        }
    }

    private fun selectVersion(input: BufferedReader, out: PrintStream): String? {
        var includePrerelease = false
        var catalog = paperApiClient.getCatalog(false)
        while (true) {
            val versions: List<PaperVersionDto> = catalog.versions
            if (versions.isEmpty()) {
                out.println("未获取到可用 Paper 版本，请检查网络连接。")
                return null
            }
            out.println()
            out.println("可用 Paper 版本（仅支持 1.17+；当前${if (includePrerelease) "包含" else "不包含"}预发布版本）：")
            versions.forEachIndexed { index, version ->
                val tags = ArrayList<String>()
                if (version.recommended) tags.add("推荐")
                if (version.prerelease) tags.add("预发布")
                version.javaMinimum?.let { tags.add("Java ${it}+") }
                if (!version.compatibleWithSelectedJava) tags.add("需自动下载 Java")
                val suffix = if (tags.isEmpty()) "" else "  (${tags.joinToString(", ")})"
                out.println("  [${index + 1}] ${version.version}$suffix")
            }
            val recommended = catalog.recommendedVersion ?: versions.first().version
            out.println("提示：直接回车使用推荐版本 $recommended；输入 p 切换预发布显示；输入 q 取消")
            val answer = ask(input, out, "请选择版本序号或版本号: ") ?: return null
            when (answer.lowercase(Locale.ROOT)) {
                "" -> return recommended
                "q", "quit", "exit" -> return null
                "p", "pre", "prerelease" -> {
                    includePrerelease = !includePrerelease
                    catalog = paperApiClient.getCatalog(includePrerelease)
                    continue
                }
                else -> {
                    val byIndex = answer.toIntOrNull()?.takeIf { it in 1..versions.size }?.let { versions[it - 1].version }
                    if (byIndex != null) return byIndex
                    if (!PaperApiClient.isModernPaperVersion(answer)) {
                        out.println("仅支持 Paper 1.17 及以上版本：$answer")
                        continue
                    }
                    val info = runCatching { paperApiClient.getVersionInfo(answer) }.getOrElse { error ->
                        out.println("版本无效: ${error.message ?: error.javaClass.simpleName}")
                        continue
                    }
                    return info.version
                }
            }
        }
    }

    private fun selectBuild(input: BufferedReader, out: PrintStream, version: String): Int? {
        val builds: List<PaperBuildDto> = paperApiClient.listBuilds(version, false).ifEmpty {
            paperApiClient.listBuilds(version, true)
        }
        if (builds.isEmpty()) {
            out.println("Paper $version 没有可用构建")
            return null
        }
        val recommended = builds.firstOrNull { !PaperApiClient.isPrereleaseChannel(it.channel) }?.id ?: builds.first().id
        out.println()
        out.println("Paper $version 可用构建（最近 ${minOf(builds.size, 10)} 个）：")
        builds.take(10).forEach { build ->
            val mark = if (build.id == recommended) " [推荐]" else ""
            out.println("  build ${build.id}  ${build.channel}  ${build.time.orEmpty()}$mark")
        }
        out.println("提示：直接回车使用推荐 build $recommended；输入 q 取消")
        while (true) {
            val answer = ask(input, out, "请选择 build ID: ") ?: return null
            when (answer.lowercase(Locale.ROOT)) {
                "" -> return recommended
                "q", "quit", "exit" -> return null
                else -> {
                    val id = answer.toIntOrNull()
                    if (id != null && builds.any { it.id == id }) return id
                    out.println("无效的 build ID：$answer")
                }
            }
        }
    }

    private fun synchronizeEula(input: BufferedReader, out: PrintStream): Boolean? {
        val document = runCatching { eulaService.getEula() }.getOrElse { error ->
            out.println("无法获取 Minecraft EULA 正文: ${error.message ?: error.javaClass.simpleName}")
            out.println("请检查网络后重试（可运行 `selfhost eula` 检查）。当前不会写入 eula.txt。")
            return null
        }
        out.println()
        out.println("================ Minecraft EULA ================")
        out.println("来源: ${document.sourceUrl}")
        out.println("获取时间: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date(document.fetchedAt))}")
        out.println("------------------------------------------------")
        out.println(document.text)
        out.println("================================================")
        while (true) {
            val answer = ask(input, out, "输入 agree 同意并继续，输入 decline 拒绝并退出: ") ?: return null
            when (answer.lowercase(Locale.ROOT)) {
                "agree", "yes", "y" -> return true
                "decline", "no", "n" -> return false
                else -> out.println("请输入 agree 或 decline")
            }
        }
    }

    private fun askIntInRange(
        input: BufferedReader,
        out: PrintStream,
        prompt: String,
        default: Int,
        min: Int,
        max: Int,
    ): Int? {
        while (true) {
            val answer = ask(input, out, "$prompt（默认 $default）: ") ?: return null
            if (answer.isBlank()) return default
            val parsed = answer.toIntOrNull()
            if (parsed != null && parsed in min..max) return parsed
            out.println("请输入 $min-$max 之间的整数")
        }
    }

    private fun cancel(out: PrintStream): String {
        out.println("已取消初始化向导")
        return "已取消初始化向导"
    }

    private fun ask(input: BufferedReader, out: PrintStream, prompt: String): String? {
        out.print(prompt)
        out.flush()
        return try {
            input.readLine()?.trim()
        } catch (_: Exception) {
            null
        }
    }

    private fun enableSelfHost(out: PrintStream) {
        if (config.selfhost.isEnabled()) return
        out.println("自托管功能当前未启用，正在启用（serverguard.selfhost.enabled=true）…")
        val persisted = runCatching {
            configService.update(
                buildJsonObject {
                    put(
                        "changes",
                        buildJsonObject {
                            put("serverguard.selfhost.enabled", JsonPrimitive(true))
                        },
                    )
                },
            )
        }
        if (persisted.isFailure) {
            logger.warn("持久化自托管启用配置失败，仅本次运行生效: {}", persisted.exceptionOrNull()?.message)
            config.selfhost.setEnabled(true)
        }
        if (!config.selfhost.isEnabled()) {
            config.selfhost.setEnabled(true)
        }
    }

    private fun readySummary(status: SetupStatusDto): String = buildString {
        appendLine()
        appendLine("============================================================")
        val platform = ServerPlatform.fromIdOrDefault(status.platform)
        appendLine("  Aluer 自托管服务端部署完成")
        appendLine("  平台: ${platform.displayName} ${status.gameVersion.ifBlank { status.paperVersion }.ifBlank { "-" }}" +
            status.loaderVersion.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty())
        appendLine("  目录: ${status.serverDir}")
        appendLine("  端口: server=${status.serverPort}, rcon=${status.rconPort ?: "-"}")
        appendLine("  服务端运行: ${status.serverRunning}   " + if (platform.supportsRcon) "RCON 已接管: ${status.rconConnected}" else "控制台模式就绪")
        appendLine("  Agent 在线: ${status.agentConnected}" + if (platform.supportsAgent) "（Agent 首次连接可能稍后完成）" else "（该平台不启用 Agent）")
        appendLine("------------------------------------------------------------")
        appendLine("  已可进入 Spring Shell 管理：")
        appendLine("    server list / server console default list / server broadcast default <消息>")
        appendLine("    server players default / server action default <玩家> <动作>")
        appendLine("    selfhost status / selfhost stop / selfhost start")
        appendLine("    acp integrations / acp connect <CLAUDE_CODE|CODEX>")
        appendLine("    config list / help")
        appendLine("============================================================")
    }.trimEnd()

    private fun restrictFile(path: Path) {
        runCatching {
            Files.setPosixFilePermissions(
                path,
                setOf(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                ),
            )
        }
    }
}

/**
 * cli Profile 首次启动自动初始化 Runner。
 *
 * <p>在自托管启动恢复（order HIGHEST_PRECEDENCE+1000）之后、Spring Shell 交互提示符（order 0）
 * 之前运行。仅当未设置 desktop Profile 且环境不是图形桌面时由 [AluerStartupProfiles] 映射为 cli。</p>
 */
@Component
@Profile("cli & !desktop")
@Order(Ordered.HIGHEST_PRECEDENCE + 2000)
class CliSetupWizardAutoRunner(
    private val wizard: CliSetupWizard,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        wizard.runAutoIfNeeded()
    }
}
