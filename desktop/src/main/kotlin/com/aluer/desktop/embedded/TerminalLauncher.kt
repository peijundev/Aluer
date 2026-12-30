package com.aluer.desktop.embedded

import java.io.Console
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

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
            val script = buildMacScript(command, workingDir)
            val temp = runCatching {
                Files.createTempFile("aluer-engine-", ".command").also {
                    Files.writeString(it, script)
                    it.toFile().setExecutable(true)
                }
            }.getOrNull() ?: return null
            // TODO(aluer-setup): macOS 通过 Terminal.app 启动时回收终端内引擎进程（通过 PID 文件或退出接口）。
            return try {
                processStarter(listOf("open", "-a", "Terminal", temp.toString()), workingDir, env)
            } catch (_: IOException) {
                runCatching { Files.deleteIfExists(temp) }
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

    private fun buildMacScript(command: List<String>, workingDir: Path): String {
        val commandLine = command.joinToString(" ") { shellQuote(it) }
        return "#!/bin/sh\ncd ${shellQuote(workingDir.toString())} || exit 1\nexec $commandLine\n"
    }

    companion object {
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

/** 工作目录/平台辅助，避免依赖 kotlin.io.path 的平台差异。 */
internal object WorkingDirSupport {
    fun isMac(osName: String): Boolean = SystemTerminalLauncher.isMac(osName)
    fun defaultWorkingDir(): Path = Paths.get(System.getProperty("user.dir") ?: ".").toAbsolutePath()
}
