package com.aluer.desktop.embedded

import java.io.Console
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/** 引擎子进程 I/O 模式。 */
enum class EngineIoMode {
    /** 优先继承当前 TTY 或打开系统终端窗口，使 Spring Shell 可交互。 */
    TERMINAL,

    /** 管道捕获 stdout/stderr 到桌面端（无终端兜底 / 旧测试兼容）。 */
    PIPE,
}

/** 系统终端启动器抽象，便于单元测试注入与跨平台命令构造。 */
interface TerminalLauncher {
    /**
     * 在可见终端中启动命令；返回终端/包装进程，无法启动任何终端时返回 null。
     * 传入的环境变量应包含 SERVERGUARD_* 配置，但不得出现在命令行参数中。
     */
    fun launch(
        command: List<String>,
        workingDir: Path,
        env: Map<String, String>,
        title: String = DEFAULT_TITLE,
    ): Process?

    companion object {
        const val DEFAULT_TITLE = "Aluer ServerUtility Engine"
    }
}

/** 系统终端探测与 TTY 判断。 */
object TerminalSupport {
    /**
     * 当前进程是否处于可交互终端。
     *
     * - `ALUER_FORCE_PIPE=1` / `ALUER_FORCE_TTY=1` 用于测试或强制指定；
     * - `System.console()` 非空说明标准输入输出连接终端；
     * - Linux/Unix 下若存在可读写的 `/dev/tty` 且 `TERM` 已设置，也视为可交互（IDE/Gradle 控制台常见情况）。
     */
    fun isTtyAttached(
        console: Console? = System.console(),
        env: Map<String, String> = System.getenv(),
    ): Boolean {
        if (env["ALUER_FORCE_PIPE"] == "1") return false
        if (env["ALUER_FORCE_TTY"] == "1") return true
        if (console != null) return true
        val term = env["TERM"]?.trim().orEmpty()
        if (term.isEmpty()) return false
        return runCatching {
            val tty = Paths.get("/dev/tty")
            Files.exists(tty) && Files.isReadable(tty) && Files.isWritable(tty)
        }.getOrDefault(false)
    }
}

/**
 * 基于系统终端模拟器的启动器。
 *
 * 仅在无 TTY 场景（双击桌面图标）使用：打开独立终端运行 Spring Boot 引擎，
 * GUI 仍通过健康检查连接。找不到任何终端模拟器时返回 null，由调用方回退 Pipe 模式。
 */
class SystemTerminalLauncher(
    private val osName: String = System.getProperty("os.name").orEmpty(),
    private val env: Map<String, String> = System.getenv(),
    private val processStarter: (List<String>, Path, Map<String, String>) -> Process = { cmd, dir, extraEnv ->
        val builder = ProcessBuilder(cmd).directory(dir.toFile())
        builder.environment().putAll(extraEnv)
        builder.start()
    },
) : TerminalLauncher {
    override fun launch(
        command: List<String>,
        workingDir: Path,
        env: Map<String, String>,
        title: String,
    ): Process? {
        if (WorkingDirSupport.isMac(osName)) {
            val pidFile = runCatching {
                Files.createTempFile("aluer-engine-", ".pid").also { Files.deleteIfExists(it) }
            }.getOrNull() ?: return null
            val script = buildMacScript(command, workingDir, pidFile)
            val temp = runCatching {
                Files.createTempFile("aluer-engine-", ".command").also {
                    Files.writeString(it, script)
                    it.toFile().setExecutable(true)
                }
            }.getOrNull()
            if (temp == null) {
                runCatching { Files.deleteIfExists(pidFile) }
                return null
            }
            return try {
                val opened = processStarter(listOf("open", "-a", "Terminal", temp.toString()), workingDir, env)
                PidTrackingProcess(opened, pidFile, temp)
            } catch (_: IOException) {
                runCatching { Files.deleteIfExists(temp) }
                runCatching { Files.deleteIfExists(pidFile) }
                null
            }
        }
        val candidates = buildCandidates(command, title, osName, env)
        for (candidate in candidates) {
            try {
                return processStarter(candidate, workingDir, env)
            } catch (_: IOException) {
                // 尝试下一个终端模拟器
            } catch (_: SecurityException) {
                return null
            }
        }
        return null
    }

    private fun buildMacScript(command: List<String>, workingDir: Path, pidFile: Path): String =
        buildMacLaunchScript(command, workingDir, pidFile)

    companion object {
        /**
         * macOS Terminal.app 启动脚本：写入 shell PID（随后 exec 替换为引擎进程，PID 不变），
         * 供 [PidTrackingProcess] 在停止应用时回收终端内的引擎进程。
         */
        fun buildMacLaunchScript(command: List<String>, workingDir: Path, pidFile: Path): String {
            val commandLine = command.joinToString(" ") { shellQuote(it) }
            return buildString {
                appendLine("#!/bin/sh")
                appendLine("cd ${shellQuote(workingDir.toString())} || exit 1")
                appendLine("echo \$\$ > ${shellQuote(pidFile.toString())}")
                appendLine("exec $commandLine")
            }
        }

        fun isWindows(osName: String): Boolean = osName.lowercase().contains("win")

        fun isMac(osName: String): Boolean = osName.lowercase().contains("mac") || osName.lowercase().contains("darwin")

        /** 构造候选终端命令列表；拆分为纯函数便于测试跨平台分支。 */
        fun buildCandidates(
            command: List<String>,
            title: String,
            osName: String = System.getProperty("os.name").orEmpty(),
            env: Map<String, String> = System.getenv(),
        ): List<List<String>> {
            if (isWindows(osName)) {
                return buildWindowsCandidates(command, title)
            }
            val result = mutableListOf<List<String>>()
            val preferred = env["TERMINAL"]?.trim().orEmpty()
            if (preferred.isNotEmpty()) {
                val parts = preferred.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (parts.isNotEmpty()) {
                    result.add(wrapTerminal(parts, command, title))
                }
            }
            result.add(listOf("konsole", "--hold", "-e") + command)
            result.add(listOf("kitty", "--title", title, "--") + command)
            result.add(listOf("alacritty", "--title", title, "-e") + command)
            result.add(listOf("wezterm", "start", "--title", title, "--") + command)
            result.add(listOf("gnome-terminal", "--wait", "--title=$title", "--") + command)
            result.add(listOf("xfce4-terminal", "--hold", "--title=$title", "-x") + command)
            result.add(listOf("x-terminal-emulator", "-e") + command)
            result.add(listOf("xterm", "-T", title, "-e") + command)
            return result
        }

        private fun wrapTerminal(terminal: List<String>, command: List<String>, title: String): List<String> {
            val base = terminal.last().lowercase()
            return when {
                base.contains("kitty") -> terminal + listOf("--title", title, "--") + command
                base.contains("alacritty") -> terminal + listOf("--title", title, "-e") + command
                base.contains("konsole") -> terminal + listOf("--hold", "-e") + command
                base.contains("gnome-terminal") -> terminal + listOf("--wait", "--title=$title", "--") + command
                base.contains("xfce4-terminal") -> terminal + listOf("--hold", "--title=$title", "-x") + command
                base.contains("wezterm") -> terminal + listOf("start", "--title", title, "--") + command
                base.contains("foot") -> terminal + command
                else -> terminal + listOf("-e") + command
            }
        }

        private fun buildWindowsCandidates(command: List<String>, title: String): List<List<String>> {
            val wt = listOf("wt.exe", "--title", title, "cmd", "/k") + command
            val cmd = listOf("cmd.exe", "/c", "start", title, "/wait", "cmd", "/k") + command
            return listOf(wt, cmd)
        }

        fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    }
}

/**
 * 跟踪 macOS Terminal.app 内引擎 PID 的 Process 包装。
 *
 * `open -a Terminal` 会立即退出，真正引擎进程在终端内运行；本包装通过脚本写出的 PID 文件
 * 判断存活、等待退出并在 destroy 时终止引擎，避免关闭桌面后留下孤儿进程。
 */
private class PidTrackingProcess(
    private val fallback: Process,
    private val pidFile: Path,
    private val scriptFile: Path,
) : Process() {
    @Volatile
    private var cachedPid: Long? = null

    private fun pidOrNull(awaitMillis: Long = 0L): Long? {
        cachedPid?.let { return it }
        val deadline = System.currentTimeMillis() + awaitMillis
        while (true) {
            val parsed = runCatching { Files.readString(pidFile).trim().toLongOrNull() }.getOrNull()
            if (parsed != null && parsed > 0L) {
                cachedPid = parsed
                return parsed
            }
            if (System.currentTimeMillis() >= deadline) return null
            runCatching { Thread.sleep(25L) }
        }
    }

    override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

    override fun getInputStream(): InputStream = InputStream.nullInputStream()

    override fun getErrorStream(): InputStream = InputStream.nullInputStream()

    override fun waitFor(): Int {
        while (isAlive()) runCatching { Thread.sleep(50L) }
        cleanup()
        return 0
    }

    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
        val deadline = System.nanoTime() + unit.toNanos(timeout)
        while (isAlive()) {
            if (System.nanoTime() >= deadline) return false
            runCatching { Thread.sleep(50L) }
        }
        cleanup()
        return true
    }

    override fun exitValue(): Int {
        if (isAlive()) throw IllegalThreadStateException("内嵌引擎仍在运行")
        return 0
    }

    override fun destroy() {
        val pid = pidOrNull(1_500L)
        if (pid != null) {
            ProcessHandle.of(pid).ifPresent { handle -> runCatching { handle.destroy() } }
        } else {
            fallback.destroy()
        }
    }

    override fun destroyForcibly(): Process {
        val pid = pidOrNull(1_500L)
        if (pid != null) {
            ProcessHandle.of(pid).ifPresent { handle -> runCatching { handle.destroyForcibly() } }
        } else {
            fallback.destroyForcibly()
        }
        return this
    }

    override fun isAlive(): Boolean {
        val pid = pidOrNull()
        if (pid != null) return ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
        return fallback.isAlive
    }

    override fun pid(): Long = pidOrNull(2_000L) ?: fallback.pid()

    private fun cleanup() {
        runCatching { Files.deleteIfExists(pidFile) }
        runCatching { Files.deleteIfExists(scriptFile) }
    }
}

/** 工作目录/平台辅助，避免依赖 kotlin.io.path 的平台差异。 */
internal object WorkingDirSupport {
    fun isMac(osName: String): Boolean = SystemTerminalLauncher.isMac(osName)
    fun defaultWorkingDir(): Path = Paths.get(System.getProperty("user.dir") ?: ".").toAbsolutePath()
}
