package com.aluer.server.acp

import com.aluer.paths.AluerPaths
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** 一项系统 ACP Agent 的检测结果。 */
data class SystemAcpIntegration(
    val kind: String,
    val displayName: String,
    val cliName: String,
    val cliInstalled: Boolean,
    val cliPath: String?,
    val cliVersion: String?,
    val adapterInstalled: Boolean,
    val adapterPath: String?,
    val adapterVersion: String?,
    val npxInstalled: Boolean,
    val npxPath: String?,
    val launchMode: String,
    val command: String,
    val args: List<String>,
    val packageName: String,
    val ready: Boolean,
    val hint: String,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "kind" to kind,
        "displayName" to displayName,
        "cliName" to cliName,
        "cliInstalled" to cliInstalled,
        "cliPath" to cliPath,
        "cliVersion" to cliVersion,
        "adapterInstalled" to adapterInstalled,
        "adapterPath" to adapterPath,
        "adapterVersion" to adapterVersion,
        "npxInstalled" to npxInstalled,
        "npxPath" to npxPath,
        "launchMode" to launchMode,
        "command" to command,
        "args" to args,
        "packageName" to packageName,
        "ready" to ready,
        "hint" to hint,
        "permissionModes" to listOf("READ_ONLY", "WORKSPACE_WRITE", "FULL_ACCESS"),
    )
}

/**
 * 系统 Claude Code / Codex ACP 适配器探测。
 *
 * <p>只做只读探测：在 PATH 与常见安装目录查找可执行文件，并执行短超时的 `--version`；
 * 不读取任何用户凭据文件，不修改系统全局环境。</p>
 *
 * <p>适配器包已确认：
 * - Claude Code：`@zed-industries/claude-code-acp`（可执行名 `claude-code-acp`）
 * - Codex：`@zed-industries/codex-acp`（可执行名 `codex-acp`）
 * 缺失适配器时可通过 npx 临时拉取并运行，npm 缓存由调用方指向 Aluer 数据目录。</p>
 */
class SystemAgentDetector(
    private val pathEnv: String = System.getenv("PATH").orEmpty(),
    private val executableFinder: ((String) -> Path?)? = null,
    private val versionRunner: (List<String>) -> String? = { runVersion(it) },
    private val homeDir: Path? = AluerPaths.defaultUserHome(),
) {
    fun detect(kind: String): SystemAcpIntegration {
        val normalizedKind = normalizeKind(kind)
        val spec = when (normalizedKind) {
            "CLAUDE_CODE" -> IntegrationSpec(
                kind = "CLAUDE_CODE",
                displayName = "Claude Code",
                cliName = "claude",
                adapterName = "claude-code-acp",
                packageName = "@zed-industries/claude-code-acp",
                installHint = "请先安装 Claude Code CLI（claude）并完成登录；适配器将在首次连接时通过 npx 自动拉取。",
            )
            "CODEX" -> IntegrationSpec(
                kind = "CODEX",
                displayName = "Codex",
                cliName = "codex",
                adapterName = "codex-acp",
                packageName = "@zed-industries/codex-acp",
                installHint = "请先安装 Codex CLI（codex）并完成登录；适配器将在首次连接时通过 npx 自动拉取。",
            )
            else -> throw IllegalArgumentException("不支持的 ACP Agent 类型: $kind（支持 CLAUDE_CODE / CODEX）")
        }

        val cliPath = findExecutable(spec.cliName)
        val cliVersion = cliPath?.let { path -> versionRunner(listOf(path.toString(), "--version")) }
        val adapterPath = findExecutable(spec.adapterName)
        val adapterVersion = adapterPath?.let { path -> versionRunner(listOf(path.toString(), "--version")) }
        val npxPath = findExecutable(if (isWindows()) "npx.cmd" else "npx")

        val launchMode: String
        val command: String
        val args: List<String>
        val ready: Boolean
        val hint: String
        when {
            adapterPath != null && cliPath != null -> {
                launchMode = "DIRECT"
                command = adapterPath.toString()
                args = emptyList()
                ready = true
                hint = "已检测到 ${spec.displayName} CLI 与 ${spec.adapterName} 适配器"
            }
            adapterPath != null && cliPath == null -> {
                launchMode = "UNAVAILABLE"
                command = ""
                args = emptyList()
                ready = false
                hint = "${spec.installHint}（未检测到 ${spec.cliName}）"
            }
            npxPath != null && cliPath != null -> {
                launchMode = "NPX"
                command = npxPath.toString()
                args = listOf("-y", spec.packageName)
                ready = true
                hint = "未检测到全局 ${spec.adapterName}，将使用 npx 自动启动 ${spec.packageName}（缓存于 Aluer 数据目录）"
            }
            npxPath != null && cliPath == null -> {
                launchMode = "UNAVAILABLE"
                command = ""
                args = emptyList()
                ready = false
                hint = "${spec.installHint}（未检测到 ${spec.cliName}）"
            }
            else -> {
                launchMode = "UNAVAILABLE"
                command = ""
                args = emptyList()
                ready = false
                hint = if (cliPath == null) {
                    "${spec.installHint}（未检测到 ${spec.cliName} 与 npx）"
                } else {
                    "未检测到 ${spec.adapterName} 适配器或 npx，请安装 Node.js 或全局安装 ${spec.packageName}"
                }
            }
        }

        return SystemAcpIntegration(
            kind = spec.kind,
            displayName = spec.displayName,
            cliName = spec.cliName,
            cliInstalled = cliPath != null,
            cliPath = cliPath?.toString(),
            cliVersion = cliVersion,
            adapterInstalled = adapterPath != null,
            adapterPath = adapterPath?.toString(),
            adapterVersion = adapterVersion,
            npxInstalled = npxPath != null,
            npxPath = npxPath?.toString(),
            launchMode = launchMode,
            command = command,
            args = args,
            packageName = spec.packageName,
            ready = ready,
            hint = hint,
        )
    }

    fun listAll(): List<SystemAcpIntegration> = listOf(detect("CLAUDE_CODE"), detect("CODEX"))

    private fun normalizeKind(kind: String): String = when (kind.trim().uppercase()) {
        "CLAUDE", "CLAUDE_CODE", "CLAUDECODE", "CLAUDE-CODE" -> "CLAUDE_CODE"
        "CODEX", "OPENAI_CODEX" -> "CODEX"
        else -> kind.trim().uppercase()
    }

    private fun findExecutable(name: String): Path? {
        executableFinder?.let { return it(name) }
        val extCandidates = if (isWindows()) {
            val pathext = System.getenv("PATHEXT").orEmpty()
                .split(';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(".exe", ".cmd", ".bat") }
            listOf(name) + pathext.map { name + it.lowercase() } + pathext.map { name + it.uppercase() }
        } else {
            listOf(name)
        }
        val dirs = LinkedHashSet<Path>()
        for (raw in pathEnv.split(java.io.File.pathSeparator)) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) runCatching { dirs.add(Path.of(trimmed)) }
        }
        if (homeDir != null) {
            listOf(
                homeDir.resolve(".local/bin"),
                homeDir.resolve("bin"),
                homeDir.resolve(".nvm/versions/node"),
            ).forEach { dirs.add(it) }
        }
        listOf(
            Path.of("/usr/local/bin"),
            Path.of("/usr/bin"),
            Path.of("/opt/homebrew/bin"),
        ).forEach { dirs.add(it) }

        val candidates = ArrayList<Path>()
        for (dir in dirs) {
            // nvm 的版本目录不是直接的 bin；展开 <node>/bin/npx
            if (dir.fileName?.toString() == "node" && dir.toString().contains("nvm")) {
                runCatching {
                    Files.list(dir).use { stream ->
                        stream.forEach { nodeDir ->
                            for (candidateName in extCandidates) {
                                candidates.add(nodeDir.resolve("bin").resolve(candidateName))
                            }
                        }
                    }
                }
                continue
            }
            for (candidateName in extCandidates) {
                candidates.add(dir.resolve(candidateName))
            }
        }
        for (candidate in candidates) {
            if (Files.isRegularFile(candidate) && (isWindows() || Files.isExecutable(candidate))) {
                return candidate.toAbsolutePath().normalize()
            }
        }
        return null
    }

    private data class IntegrationSpec(
        val kind: String,
        val displayName: String,
        val cliName: String,
        val adapterName: String,
        val packageName: String,
        val installHint: String,
    )

    companion object {
        fun isWindows(): Boolean =
            System.getProperty("os.name").orEmpty().lowercase().contains("win")

        fun runVersion(command: List<String>): String? = runCatching {
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@runCatching null
            }
            val output = process.inputStream.bufferedReader().use { reader ->
                val builder = StringBuilder()
                var line = reader.readLine()
                while (line != null && builder.length < 1024) {
                    if (builder.isNotEmpty()) builder.append('\n')
                    builder.append(line)
                    line = reader.readLine()
                }
                builder.toString().trim()
            }
            output.lineSequence().firstOrNull { it.isNotBlank() }?.take(160)
        }.getOrNull()
    }
}
