package com.aluer.acp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * ACP Agent 子进程启动配置。
 *
 * @property command 可执行文件：可以是绝对/相对路径，也可以是 PATH 中的命令名
 * @property args 启动参数列表（不经过 shell 解析，避免注入）
 * @property cwd 子进程工作目录，null 时继承当前进程目录
 * @property env 追加/覆盖的环境变量
 * @property inheritEnvironment 是否继承当前进程环境变量；为 false 时仅使用 [env]
 */
data class AcpProcessConfig(
    val command: String,
    val args: List<String> = emptyList(),
    val cwd: Path? = null,
    val env: Map<String, String> = emptyMap(),
    val inheritEnvironment: Boolean = true
)

/**
 * ACP Agent 子进程生命周期管理器。
 *
 * 职责：
 * 1. 启动前检测可执行文件是否存在且具备执行权限，给出包含命令、参数、cwd 的清晰错误；
 * 2. 使用 ProcessBuilder 启动子进程（stdout/stdin 用于 ACP 协议，stderr 单独采集）；
 * 3. 支持停止（先关 stdin 尝试优雅退出，再 destroy，最后 destroyForcibly）与重启。
 *
 * 线程安全：所有生命周期操作通过内部锁串行化，避免并发 start/stop 产生孤儿进程。
 */
class AcpProcessManager(val config: AcpProcessConfig) {

    private val lock = Any()

    @Volatile
    private var process: Process? = null

    /** 当前受管子进程；未启动或已停止时为 null。 */
    val currentProcess: Process? get() = process

    /** 子进程是否仍在运行。 */
    val isRunning: Boolean
        get() = process?.isAlive == true

    /** 当前子进程 pid；未启动时为 null。 */
    fun pid(): Long? = process?.takeIf { it.isAlive }?.pid()

    /**
     * 启动子进程；若已有存活进程则直接返回该进程（幂等）。
     *
     * 启动前先解析并校验可执行文件，确保错误在创建进程之前以 [AcpProcessStartException] 暴露，
     * 而不是让调用方拿到一个难以理解的空流或 EOF。
     */
    fun start(): Process {
        synchronized(lock) {
            val existing = process
            if (existing != null && existing.isAlive) return existing
            val executable = resolveExecutable(config.command)
            val cwd = config.cwd?.toAbsolutePath()?.normalize()
            if (cwd != null) {
                if (!Files.exists(cwd)) {
                    throw AcpProcessStartException("ACP Agent 工作目录不存在: $cwd")
                }
                if (!Files.isDirectory(cwd)) {
                    throw AcpProcessStartException("ACP Agent 工作目录不是目录: $cwd")
                }
            }
            val commandLine = listOf(executable.toString()) + config.args
            val builder = ProcessBuilder(commandLine)
            if (cwd != null) builder.directory(cwd.toFile())
            val environment = builder.environment()
            if (!config.inheritEnvironment) environment.clear()
            environment.putAll(config.env)
            try {
                val started = builder.start()
                process = started
                return started
            } catch (e: IOException) {
                throw AcpProcessStartException(
                    "启动 ACP Agent 进程失败: command=$executable, args=${config.args}, cwd=${cwd ?: File(".").absolutePath}, 原因=${e.message}",
                    e
                )
            } catch (e: SecurityException) {
                throw AcpProcessStartException(
                    "没有权限启动 ACP Agent 进程: command=$executable, 原因=${e.message}",
                    e
                )
            } catch (e: IllegalArgumentException) {
                throw AcpProcessStartException(
                    "ACP Agent 启动参数非法: command=$executable, args=${config.args}, 原因=${e.message}",
                    e
                )
            }
        }
    }

    /**
     * 停止子进程并回收资源。
     *
     * 关闭策略：
     * 1. 关闭子进程 stdin，给 ACP Agent 机会感知 EOF 后自行退出；
     * 2. 等待至多 [gracefulTimeout]，超时则 destroy，再超时则 destroyForcibly；
     * 3. 关闭全部流并清空引用，保证后续 [start] / [restart] 可以干净地重新拉起。
     */
    suspend fun stop(gracefulTimeout: Duration = 5.seconds) = withContext(Dispatchers.IO) {
        val target = synchronized(lock) {
            val current = process
            process = null
            current
        } ?: return@withContext
        runCatching { target.outputStream.close() }
        if (target.isAlive) {
            val deadline = System.nanoTime() + gracefulTimeout.inWholeNanoseconds
            val waitFirst = minOf(gracefulTimeout.inWholeMilliseconds.coerceAtLeast(0), 500L)
            if (waitFirst > 0) target.waitFor(waitFirst, TimeUnit.MILLISECONDS)
            if (target.isAlive) target.destroy()
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(0)
            if (remainingMs > 0) target.waitFor(remainingMs, TimeUnit.MILLISECONDS)
            if (target.isAlive) {
                target.destroyForcibly()
                target.waitFor(2, TimeUnit.SECONDS)
            }
        }
        runCatching { target.inputStream.close() }
        runCatching { target.errorStream.close() }
        runCatching { target.outputStream.close() }
    }

    /** 立即终止子进程（供传输关闭回调等同步路径使用），不等待优雅退出。 */
    fun terminateNow() {
        val target = synchronized(lock) {
            val current = process
            process = null
            current
        } ?: return
        runCatching { target.destroy() }
        runCatching { target.outputStream.close() }
    }

    /** 重启子进程：先停止当前进程，再按同一配置重新启动。 */
    suspend fun restart(gracefulTimeout: Duration = 5.seconds): Process {
        stop(gracefulTimeout)
        return start()
    }

    /**
     * 解析可执行文件路径。
     *
     * - 含路径分隔符或为绝对路径时，直接校验文件存在、非目录且有执行权限；
     * - 否则按 PATH（优先使用配置覆盖的 PATH）逐目录查找可执行普通文件。
     * 任何一步失败都会抛出包含完整诊断信息的 [AcpProcessStartException]。
     */
    private fun resolveExecutable(command: String): Path {
        if (command.isBlank()) {
            throw AcpProcessStartException("ACP Agent 启动命令不能为空")
        }
        val looksLikePath = command.contains('/') || command.contains('\\') ||
            runCatching { Path.of(command).isAbsolute }.getOrDefault(false)
        if (looksLikePath) {
            val candidate = try {
                Path.of(command).toAbsolutePath().normalize()
            } catch (e: Exception) {
                throw AcpProcessStartException("ACP Agent 可执行文件路径非法: '$command' (${e.message})", e)
            }
            if (!Files.exists(candidate)) {
                throw AcpProcessStartException("找不到 ACP Agent 可执行文件: $candidate")
            }
            if (Files.isDirectory(candidate)) {
                throw AcpProcessStartException("ACP Agent 可执行路径是目录而非文件: $candidate")
            }
            if (!Files.isExecutable(candidate)) {
                throw AcpProcessStartException("ACP Agent 可执行文件没有执行权限: $candidate")
            }
            return candidate
        }
        val pathValue = config.env["PATH"] ?: if (config.inheritEnvironment) System.getenv("PATH") else null
        val pathDirs = pathValue?.split(File.pathSeparator)?.filter { it.isNotBlank() } ?: emptyList()
        for (dir in pathDirs) {
            val candidate = Path.of(dir).resolve(command).toAbsolutePath().normalize()
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate
            }
        }
        throw AcpProcessStartException(
            "在 PATH 中找不到 ACP Agent 可执行文件 '$command'（PATH=${pathDirs.joinToString(File.pathSeparator)}）"
        )
    }
}
