package com.aluer.server.setup

import com.aluer.config.ServerGuardConfig
import com.aluer.paths.AluerPaths
import com.aluer.selfhost.EulaService
import com.aluer.selfhost.ManagedJavaRuntimeManager
import com.aluer.selfhost.PaperApiClient
import com.aluer.selfhost.SelfHostedSetupService
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption
import java.nio.file.Path

/**
 * 首次初始化向导、自托管安装步骤与托管 Java 的 Spring Shell 命令。
 *
 * <p>与桌面端首次启动向导和“服务器”页面中的版本/Java/EULA 操作对应；EULA 必须由用户
 * 在交互向导中输入 agree，或在非交互安装中通过 `--accept-eula` 明确同意。</p>
 */
@ShellComponent
class WizardShellCommands(
    private val config: ServerGuardConfig,
    private val cliWizard: CliSetupWizard,
    private val setupService: SelfHostedSetupService,
    private val paperApiClient: PaperApiClient,
    private val eulaService: EulaService,
    private val javaRuntimeManager: ManagedJavaRuntimeManager,
) {
    @ShellMethod(key = ["wizard"], value = "运行终端部署向导（选择服务端品牌/版本/构建或加载器，下载安装并初始化接管）")
    fun wizard(): String = cliWizard.runInteractive()

    @ShellMethod(key = ["selfhost versions"], value = "列出支持的 Paper 1.17+ 版本")
    fun paperVersions(
        @ShellOption(value = ["--prerelease"], defaultValue = "false", help = "包含预发布版本") prerelease: Boolean = false,
    ): String = runCatching {
        val catalog = paperApiClient.getCatalog(prerelease)
        if (catalog.versions.isEmpty()) return@runCatching "未获取到 Paper 版本目录"
        buildString {
            appendLine("Paper 版本（${catalog.versions.size} 个，${if (prerelease) "包含" else "不含"}预发布；推荐：${catalog.recommendedVersion ?: "-"}）")
            catalog.versions.forEach { version ->
                val tags = ArrayList<String>()
                if (version.recommended) tags.add("推荐")
                if (version.prerelease) tags.add("预发布")
                version.javaMinimum?.let { tags.add("Java ${it}+") }
                if (!version.compatibleWithSelectedJava) tags.add("需自动下载 Java")
                appendLine("  ${version.version}${if (tags.isEmpty()) "" else "  (" + tags.joinToString(", ") + ")"}")
            }
        }.trimEnd()
    }.getOrElse { "获取 Paper 版本失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost builds"], value = "列出指定 Paper 版本的构建列表")
    fun paperBuilds(
        @ShellOption(help = "Paper 版本，如 1.21.1") version: String,
        @ShellOption(value = ["--prerelease"], defaultValue = "false", help = "包含预发布通道构建") prerelease: Boolean = false,
    ): String = runCatching {
        val info = paperApiClient.getVersionInfo(version)
        val builds = paperApiClient.listBuilds(version, prerelease)
        if (builds.isEmpty()) return@runCatching "Paper $version 没有可用构建"
        val recommended = builds.firstOrNull { !PaperApiClient.isPrereleaseChannel(it.channel) }?.id ?: builds.first().id
        buildString {
            appendLine("Paper $version 构建（Java 最低 ${info.javaMinimum ?: "-"}；推荐 build $recommended）")
            if (info.recommendedJvmFlags.isNotEmpty()) {
                appendLine("推荐 JVM 参数: ${info.recommendedJvmFlags.joinToString(" ")}")
            }
            builds.take(30).forEach { build ->
                appendLine("  build ${build.id}  ${build.channel}  ${build.time.orEmpty()}${if (build.id == recommended) "  [推荐]" else ""}")
            }
        }.trimEnd()
    }.getOrElse { "获取构建列表失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(
        key = ["selfhost install"],
        value = "非交互安装自托管 Paper（下载→EULA→初始化→启动→RCON 接管；需 --accept-eula 或稍后 selfhost agree）",
    )
    fun install(
        @ShellOption(help = "Paper 版本，如 1.21.1") version: String,
        @ShellOption(defaultValue = "", help = "指定 build ID（留空使用最新构建）") buildId: String = "",
        @ShellOption(defaultValue = "0", help = "内存 MB（0 使用默认）") memoryMb: Int = 0,
        @ShellOption(defaultValue = "0", help = "服务端端口（0 使用默认 25565）") serverPort: Int = 0,
        @ShellOption(defaultValue = "0", help = "RCON 端口（0 使用默认 25575）") rconPort: Int = 0,
        @ShellOption(defaultValue = "", help = "服务端目录（留空使用默认目录）") serverDir: String = "",
        @ShellOption(defaultValue = "", help = "Java 路径（留空自动选择/托管下载）") javaPath: String = "",
        @ShellOption(value = ["--accept-eula"], defaultValue = "false", help = "明确同意 Minecraft EULA 并继续初始化") acceptEula: Boolean = false,
        @ShellOption(defaultValue = "PAPER", help = "平台：PAPER/PURPUR/FOLIA/VELOCITY/FABRIC/FORGE/NEOFORGE") platform: String = "PAPER",
        @ShellOption(defaultValue = "", help = "loader/build 版本（Fabric loader / Forge / NeoForge；留空用推荐）") loaderVersion: String = "",
        @ShellOption(value = ["--install-geyser"], defaultValue = "false", help = "同时安装 Geyser 基岩版互通并自动配置") installGeyser: Boolean = false,
        @ShellOption(value = ["--install-floodgate"], defaultValue = "false", help = "同时安装 Floodgate（需 --install-geyser）") installFloodgate: Boolean = false,
        @ShellOption(defaultValue = "0", help = "Geyser Bedrock 端口（0 使用默认 19132）") geyserBedrockPort: Int = 0,
    ): String = runCatching {
        val parsedBuild = buildId.trim().takeIf { it.isNotEmpty() }?.let { text ->
            text.toIntOrNull() ?: throw IllegalArgumentException("buildId 必须为整数")
        }
        cliWizard.installNonInteractive(
            version = version,
            buildId = parsedBuild,
            memoryMb = memoryMb.takeIf { it > 0 },
            serverPort = serverPort.takeIf { it > 0 },
            rconPort = rconPort.takeIf { it > 0 },
            serverDir = serverDir.takeIf { it.isNotBlank() },
            javaPath = javaPath.takeIf { it.isNotBlank() },
            acceptEula = acceptEula,
            platform = platform.trim().uppercase().ifEmpty { "PAPER" },
            loaderVersion = loaderVersion.trim(),
            installGeyser = installGeyser,
            installFloodgate = installFloodgate,
            geyserBedrockPort = geyserBedrockPort.takeIf { it > 0 },
        )
    }.getOrElse { "安装失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost eula"], value = "显示 Minecraft EULA 全文与来源")
    fun eula(): String = runCatching {
        val document = eulaService.getEula()
        buildString {
            appendLine("Minecraft EULA")
            appendLine("来源: ${document.sourceUrl}")
            appendLine("缓存: ${document.cached}")
            appendLine("----------------------------------------")
            append(document.text)
        }
    }.getOrElse { "获取 EULA 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost agree"], value = "同意 Minecraft EULA 并开始初始化默认实例")
    fun agree(): String = runCatching {
        requireEnabled()
        setupService.agreeEula().message.orEmpty().ifBlank { "已同意 EULA，开始初始化服务端" }
    }.getOrElse { "同意 EULA 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost decline"], value = "拒绝 Minecraft EULA（不写入 eula.txt，回到未配置状态）")
    fun decline(): String = runCatching {
        requireEnabled()
        val status = setupService.declineEula()
        "已拒绝 EULA（phase=${status.phase}）"
    }.getOrElse { "拒绝 EULA 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost init"], value = "初始化/重试初始化默认实例")
    fun initialize(): String = runCatching {
        requireEnabled()
        setupService.initialize().message.orEmpty().ifBlank { "已开始初始化服务端" }
    }.getOrElse { "初始化失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost cancel"], value = "取消默认实例正在进行的下载")
    fun cancel(): String = runCatching {
        requireEnabled()
        if (setupService.cancelActiveTask()) "已请求中断当前任务" else "当前没有可中断的任务"
    }.getOrElse { "取消下载失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost java-list"], value = "列出本地与 Aluer 托管的 Java 运行时")
    fun javaList(): String = runCatching {
        val runtimes = javaRuntimeManager.allRuntimes()
        if (runtimes.isEmpty()) return@runCatching "未检测到 Java 运行时（托管目录：${AluerPaths.managedJavaRoot()}）"
        buildString {
            appendLine("Java 运行时（${runtimes.size} 个；托管目录：${AluerPaths.managedJavaRoot()}）")
            runtimes.forEach { runtime ->
                appendLine("  Java ${runtime.majorVersion}  ${runtime.path}${if (runtime.managed) "  [Aluer 托管]" else ""}")
            }
        }.trimEnd()
    }.getOrElse { "列出 Java 运行时失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost java-ensure"], value = "下载并安装指定主版本的 Temurin Java 到 Aluer 数据目录")
    fun javaEnsure(@ShellOption(help = "Java 主版本，如 21") majorVersion: Int): String = runCatching {
        if (majorVersion !in 8..64) return@runCatching "majorVersion 无效: $majorVersion"
        println("开始准备 Temurin Java $majorVersion …")
        val runtime = javaRuntimeManager.provision(majorVersion, log = { message -> println("  $message") })
        "Java ${runtime.majorVersion} 已就绪：${runtime.path}${if (runtime.managed) "（Aluer 托管）" else ""}"
    }.getOrElse { "准备 Java 失败：${it.message ?: it.javaClass.simpleName}" }

    @ShellMethod(key = ["selfhost java-delete"], value = "删除 Aluer 托管的 Java 运行时")
    fun javaDelete(@ShellOption(help = "运行时路径（selfhost java-list 中的 path）") path: String): String = runCatching {
        val deleted = javaRuntimeManager.deleteManagedRuntime(Path.of(path))
        if (deleted) "已删除托管 Java 运行时：$path" else "未删除（路径不存在或不是 Aluer 托管运行时）：$path"
    }.getOrElse { "删除 Java 失败：${it.message ?: it.javaClass.simpleName}" }

    private fun requireEnabled() {
        if (!config.selfhost.isEnabled()) {
            throw IllegalStateException("自托管功能未启用：请执行 `config set serverguard.selfhost.enabled true` 或运行 `wizard`")
        }
    }
}
