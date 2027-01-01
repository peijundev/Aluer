package com.aluer.bedrock.bds

import com.aluer.bedrock.common.BedrockCapabilities
import com.aluer.bedrock.common.BedrockDownloader
import com.aluer.bedrock.common.BedrockRuntimeException
import com.aluer.bedrock.common.BedrockTargetModule
import com.aluer.bedrock.common.CompatibilityIssue
import com.aluer.bedrock.common.CompatibilityReport
import com.aluer.bedrock.common.ConfigFiles
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.InstalledTarget
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchSpec
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.bedrock.common.RuntimeRequirement
import com.aluer.bedrock.common.SafeArchives
import com.aluer.bedrock.common.TargetVersion
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.BedrockTargets
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

/**
 * Bedrock Dedicated Server（官方原版）目标模块。
 *
 * <p>能力边界严格保守：仅基础托管（生命周期/控制台/日志/配置）与 Aluer 网络保护。
 * BDS 没有 RCON、插件/Mod 加载器、Agent API 或 Geyser，因此这些能力不会出现在能力清单中。</p>
 */
class BdsTargetModule(
    private val downloader: BedrockDownloader = BedrockDownloader(),
    private val linksUrl: String = DEFAULT_LINKS_URL,
    private val versionCatalogProvider: (() -> List<TargetVersion>)? = null,
    private val cacheDir: Path = com.aluer.paths.AluerPaths.cacheDir().resolve("bedrock").resolve("bds"),
    private val osReleaseReader: () -> String = { readOsRelease() },
) : BedrockTargetModule {
    override val id: String = BedrockTargets.BDS
    override val displayName: String = "Bedrock Dedicated Server"
    override val description: String = "Mojang 官方基岩版服务端。原生 x86_64 进程，无插件/Mod 接口、无 RCON；由 Aluer 托管生命周期、控制台、配置与网络保护。"
    override val role: String = "SERVER"
    override val capabilities: BedrockCapabilities = BedrockCapabilities(
        lifecycle = true,
        stdinConsole = true,
        logs = true,
        configEditing = true,
        networkProtection = true,
        rcon = false,
        agent = false,
        plugins = false,
        mods = false,
        versionSwitch = false,
        backup = false,
        gameplaySecurity = false,
        proxyBackends = false,
        geyser = false,
        eulaFile = false,
    )
    override val runtimeRequirement: RuntimeRequirement = RuntimeRequirement(
        kind = RuntimeKinds.NONE,
        required = false,
        sources = emptyList(),
    )
    override val requiresLicenseAcceptance: Boolean = true
    override val licenseTitle: String = "Minecraft 最终用户许可协议（BDS）"
    override val licenseSummary: String = "下载并运行官方 Bedrock Dedicated Server 即表示你同意 Mojang 的最终用户许可协议。BDS 不生成 eula.txt。"
    override val notes: List<String> = listOf(
        "仅支持官方发布的 x86_64 Linux / Windows 构建。",
        "BDS 不提供 RCON 与插件 API；控制台通过进程 stdin 交互。",
        "默认关闭 LAN 可见性，避免客户端广播占用端口；需要局域网发现时可在配置中开启。",
    )
    override val installHint: String = "从 Mojang 官方链接 API 下载对应平台的 BDS ZIP，安全解压并写入 server.properties。"

    private val fallbackVersions = listOf(
        TargetVersion("1.26.71.1", label = "1.26.71.1（稳定版）", recommended = true),
        TargetVersion("1.27.0.22", label = "1.27.0.22（预览版）", note = "Preview，仅用于测试", prerelease = true),
    )
    private val cachedVersions = AtomicReference<Pair<Long, List<TargetVersion>>?>(null)
    private val downloadCache = AtomicReference<Map<String, String>>(emptyMap())
    private val cacheTtlMs = 10 * 60 * 1000L

    override fun supportedVersions(): List<TargetVersion> {
        versionCatalogProvider?.let { return it() }
        val cached = cachedVersions.get()
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.first < cacheTtlMs) return cached.second
        val fetched = runCatching { fetchVersions() }.getOrElse { fallbackVersions }
        val versions = fetched.ifEmpty { fallbackVersions }
        cachedVersions.set(now to versions)
        return versions
    }

    override fun checkCompatibility(host: HostPlatform): CompatibilityReport {
        val issues = ArrayList<CompatibilityIssue>()
        if (!host.isLinux && !host.isWindows) {
            return CompatibilityReport.incompatible(
                "官方 BDS 仅提供 Linux 与 Windows 构建，当前主机 ${host.label} 不可运行。",
                listOf(CompatibilityIssue("BLOCKER", "unsupported-os", "当前主机 ${host.label} 不在官方支持范围")),
            )
        }
        if (!host.isX64) {
            return CompatibilityReport.incompatible(
                "官方 BDS 仅提供 x86_64 构建，当前架构 ${host.arch} 不可运行。",
                listOf(CompatibilityIssue("BLOCKER", "unsupported-arch", "BDS 需要 x86_64 架构")),
            )
        }
        if (host.isLinux) {
            val release = runCatching(osReleaseReader).getOrDefault("").lowercase()
            if (release.isNotBlank() && !release.contains("ubuntu") && !release.contains("debian")) {
                issues += CompatibilityIssue(
                    "WARNING",
                    "linux-distro",
                    "Mojang 官方仅支持 Ubuntu 18+；当前 Linux 发行版可能可运行但不受官方支持。",
                )
            }
        }
        val summary = "当前 ${host.label} 可直接运行原生 BDS，无需额外语言运行时。"
        return CompatibilityReport.available(summary, issues)
    }

    override fun runtimeProvisioner(): RuntimeProvisioner = NoRuntimeProvisioner

    override fun install(context: InstallContext): InstalledTarget {
        val version = context.version.ifBlank { recommendedVersion() }
        val links = runCatching { fetchLinks() }.getOrElse { fallbackLinks(version) }
        val url = selectDownloadUrl(links, context.host, version)
            ?: throw BedrockRuntimeException("未找到 BDS $version 对应的 ${context.host.osLabel()} x86_64 下载链接")
        context.progress(5, "准备下载 BDS $version")
        val fileName = url.substringAfterLast('/').substringBefore('?').ifBlank { "bedrock-server-$version.zip" }
        val knownSha = knownStableSha256(version, context.host)
        val archive = downloader.download(
            url = url,
            target = cacheDir.resolve(fileName),
            expectedSha256 = knownSha,
            onProgress = { done, total ->
                val pct = if (total > 0) (10 + (done * 50 / total)).coerceIn(10L, 60L).toInt() else 35
                context.progress(pct, "下载 BDS $version（${done / (1024 * 1024)} MB）")
            },
            cancel = context.cancel,
            log = context.log,
        )
        if (context.cancel.get()) throw BedrockRuntimeException("安装已取消")
        context.progress(65, "安全解压 BDS 服务端文件")
        SafeArchives.extractZip(archive, context.instanceDir, context.log)
        val executable = if (context.host.isWindows) "bedrock_server.exe" else "bedrock_server"
        val exePath = context.instanceDir.resolve(executable)
        if (!Files.isRegularFile(exePath)) {
            throw BedrockRuntimeException("BDS 压缩包中未找到 $executable")
        }
        SafeArchives.markExecutable(exePath)
        prepareConfig(context.instanceDir, version, context.request, null, context.host)
        context.progress(95, "BDS 配置完成")
        val launch = launchSpec(
            LaunchContext(
                instanceDir = context.instanceDir,
                version = version,
                host = context.host,
                runtime = null,
                request = com.aluer.bedrock.common.LaunchRequest(
                    serverPort = context.request.serverPort ?: 19132,
                    rconPort = 0,
                    extraPort = context.request.extraPort,
                    memoryMb = context.request.memoryMb ?: 2048,
                ),
            ),
        )
        return InstalledTarget(
            version = version,
            runtime = null,
            launch = launch,
            metadata = mapOf("downloadUrl" to url, "executable" to executable),
        )
    }

    override fun prepareConfig(
        instanceDir: Path,
        version: String,
        request: BedrockDeployRequest,
        runtime: RuntimeCandidate?,
        host: HostPlatform,
    ) {
        val overrides = LinkedHashMap<String, String>()
        overrides["server-name"] = request.properties["server-name"]?.takeIf { it.isNotBlank() }
            ?: request.name.takeIf { it.isNotBlank() } ?: "Aluer BDS"
        overrides["server-port"] = (request.serverPort ?: 19132).toString()
        overrides["enable-lan-visibility"] = request.properties["enable-lan-visibility"] ?: "false"
        if (!request.properties["online-mode"].isNullOrBlank()) {
            overrides["online-mode"] = request.properties.getValue("online-mode")
        }
        val defaults = linkedMapOf(
            "server-name" to "Aluer BDS",
            "server-port" to "19132",
            "enable-lan-visibility" to "false",
            "allow-list" to "false",
            "online-mode" to "true",
            "level-name" to "Bedrock level",
        )
        ConfigFiles.update(instanceDir.resolve("server.properties"), defaults = defaults, overrides = overrides)
        if (!Files.exists(instanceDir.resolve("allowlist.json"))) {
            Files.writeString(instanceDir.resolve("allowlist.json"), "[]\n")
        }
        if (!Files.exists(instanceDir.resolve("permissions.json"))) {
            Files.writeString(instanceDir.resolve("permissions.json"), "[]\n")
        }
    }

    override fun launchSpec(context: LaunchContext): LaunchSpec {
        val exe = if (context.host.isWindows) "bedrock_server.exe" else "bedrock_server"
        val exePath = context.instanceDir.resolve(exe).toAbsolutePath().normalize()
        if (!Files.isRegularFile(exePath)) throw BedrockRuntimeException("BDS 可执行文件不存在: $exePath")
        val env = LinkedHashMap<String, String>()
        if (!context.host.isWindows) {
            env["LD_LIBRARY_PATH"] = context.instanceDir.toAbsolutePath().normalize().toString()
        }
        return LaunchSpec(
            command = listOf(exePath.toString()),
            workingDir = context.instanceDir.toAbsolutePath().normalize(),
            environment = env,
            readyPattern = "Server started",
            stopCommand = "stop",
            stopTimeoutSeconds = 30L,
        )
    }

    private fun fetchLinks(): Map<String, String> {
        val root = downloader.fetchJson(linksUrl, timeoutSeconds = 8L) as? JsonObject
            ?: throw BedrockRuntimeException("BDS 官方链接 API 返回格式无效")
        val result = root["result"] as? JsonObject
        val links = result?.get("links") as? JsonArray
            ?: throw BedrockRuntimeException("BDS 官方链接 API 缺少 result.links")
        val map = LinkedHashMap<String, String>()
        for (item in links) {
            val obj = item as? JsonObject ?: continue
            val type = (obj["downloadType"] as? JsonPrimitive)?.content.orEmpty()
            val url = (obj["downloadUrl"] as? JsonPrimitive)?.content.orEmpty()
            if (type.isNotBlank() && url.isNotBlank()) map[type] = url
        }
        if (map.isNotEmpty()) downloadCache.set(map)
        return map
    }

    private fun fetchVersions(): List<TargetVersion> {
        val links = fetchLinks()
        val versions = ArrayList<TargetVersion>()
        val seen = LinkedHashSet<String>()
        listOf(
            "serverBedrockLinux" to false,
            "serverBedrockWindows" to false,
            "serverBedrockPreviewLinux" to true,
            "serverBedrockPreviewWindows" to true,
        ).forEach { (type, preview) ->
            val url = links[type] ?: return@forEach
            val version = versionFromUrl(url) ?: return@forEach
            val key = "$version-$preview"
            if (!seen.add(key)) return@forEach
            versions += TargetVersion(
                version = version,
                label = if (preview) "$version（预览版）" else "$version（稳定版）",
                note = if (preview) "Preview，仅用于测试" else "",
                prerelease = preview,
                recommended = !preview,
            )
        }
        val sorted = versions.sortedWith(
            compareBy<TargetVersion> { it.prerelease }.thenByDescending { versionSortKey(it.version) },
        )
        if (sorted.none { !it.prerelease }) {
            return sorted.map { it.copy(recommended = !it.prerelease) } + fallbackVersions
        }
        val stable = sorted.firstOrNull { !it.prerelease }?.version
        return sorted.map { it.copy(recommended = !it.prerelease && it.version == stable) }
    }

    /** 对能从 Endstone bedrock-server-data 元数据交叉确认的稳定版本校验官方 ZIP 摘要。 */
    private fun knownStableSha256(version: String, host: HostPlatform): String = when (version) {
        "1.26.71.1", "1.26.71" -> if (host.isWindows) {
            "eb4e3845b3d4bb31b4bbb520fa0c102e4106e2f94df3dd9b17dc57273d2d29ed"
        } else {
            "dfc2a3ff333d486442b774afac16ea1ef45bdb6f52bdd894add89573fbba2bb6"
        }
        else -> ""
    }

    private fun selectDownloadUrl(links: Map<String, String>, host: HostPlatform, version: String): String? {
        val stableType = if (host.isWindows) "serverBedrockWindows" else "serverBedrockLinux"
        val previewType = if (host.isWindows) "serverBedrockPreviewWindows" else "serverBedrockPreviewLinux"
        val wanted = version.trim().removePrefix("v")
        val ordered = listOf(stableType, previewType).mapNotNull { links[it] }
        if (wanted.isEmpty()) return ordered.firstOrNull()
        return ordered.firstOrNull { url ->
            val v = versionFromUrl(url)
            v == wanted || v?.startsWith("$wanted.") == true || url.contains("-$wanted.zip")
        }
    }

    private fun fallbackLinks(version: String): Map<String, String> {
        val stable = "1.26.71.1"
        val preview = "1.27.0.22"
        val usePreview = version != stable && version == preview
        val actual = if (usePreview) preview else version
        return if (usePreview) {
            mapOf(
                "serverBedrockPreviewLinux" to "https://www.minecraft.net/bedrockdedicatedserver/bin-linux-preview/bedrock-server-$actual.zip",
                "serverBedrockPreviewWindows" to "https://www.minecraft.net/bedrockdedicatedserver/bin-win-preview/bedrock-server-$actual.zip",
            )
        } else {
            mapOf(
                "serverBedrockLinux" to "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-$actual.zip",
                "serverBedrockWindows" to "https://www.minecraft.net/bedrockdedicatedserver/bin-win/bedrock-server-$actual.zip",
            )
        }
    }

    private fun versionFromUrl(url: String): String? =
        Regex("""bedrock-server-(\d+\.\d+\.\d+(?:\.\d+)?)\.zip""").find(url)?.groupValues?.getOrNull(1)

    private fun versionSortKey(version: String): Long {
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }.take(4)
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        val patch = parts.getOrElse(2) { 0 }
        val build = parts.getOrElse(3) { 0 }
        return major * 1_000_000_000L + minor * 1_000_000L + patch * 1_000L + build
    }

    companion object {
        const val DEFAULT_LINKS_URL = "https://net-secondary.web.minecraft-services.net/api/v1.0/download/links"
        fun readOsRelease(): String = runCatching { Files.readString(Path.of("/etc/os-release")) }.getOrDefault("")
    }

    private object NoRuntimeProvisioner : RuntimeProvisioner {
        override val kind: String = RuntimeKinds.NONE
        override fun listSystem(): List<RuntimeCandidate> = emptyList()
        override fun listManaged(): List<RuntimeCandidate> = emptyList()
        override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate =
            throw BedrockRuntimeException("BDS 直接运行原生二进制，不需要语言运行时")
        override fun buildFromSource(context: ProvisionContext): RuntimeCandidate =
            throw BedrockRuntimeException("BDS 不提供运行时源码构建")
    }
}
