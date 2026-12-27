package com.aluer.acp

import com.aluer.protocol.acp.AcpEmptyResponse
import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.TerminalCreateParams
import com.aluer.protocol.acp.TerminalCreateResponse
import com.aluer.protocol.acp.TerminalExitStatus
import com.aluer.protocol.acp.TerminalKillParams
import com.aluer.protocol.acp.TerminalOutputParams
import com.aluer.protocol.acp.TerminalOutputResponse
import com.aluer.protocol.acp.TerminalReleaseParams
import com.aluer.protocol.acp.TerminalWaitForExitParams
import com.aluer.protocol.acp.TerminalWaitForExitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStreamReader
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * ACP 终端回调处理器（Agent -> Client 的 terminal/create|output|wait_for_exit|kill|release）。
 *
 * 安全与资源约束：
 * - cwd 必须位于 [sandbox] 工作区内，避免 Agent 让客户端在任意目录执行命令；
 * - 命令按参数数组直接交给 ProcessBuilder，不经过 shell 拼接；
 * - 每个 terminalId 绑定创建时的 sessionId，跨会话访问一律视为不存在；
 * - stdout/stderr 合并采集并受输出字节上限约束，超出部分截断并标记 truncated；
 * - 提供 kill/release 与 [close] 全量回收，防止子进程泄漏。
 *
 * @property sandbox 工作区路径沙箱，用于校验 cwd
 * @property maxOutputBytes 单终端允许保留的最大输出字节数（同时作为 Agent 请求上限的硬上限）
 * @property defaultExitTimeout wait_for_exit 的默认等待超时
 */
class TerminalHandler(
    private val sandbox: PathSandbox,
    private val maxOutputBytes: Long = DEFAULT_MAX_OUTPUT_BYTES,
    private val defaultExitTimeout: Duration = 60.seconds
) : AutoCloseable {

    init {
        require(maxOutputBytes > 0) { "maxOutputBytes 必须大于 0" }
    }

    /** 内部协程作用域，用于持续读取子进程输出并等待退出。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val terminals = ConcurrentHashMap<String, ManagedTerminal>()
    private val terminalCounter = AtomicLong(0)

    /** 单个受管终端：子进程、输出缓冲与退出状态。 */
    private class ManagedTerminal(
        val id: String,
        val sessionId: String,
        val process: Process,
        val outputLimitBytes: Long
    ) {
        val outputLock = Any()
        val output = StringBuilder()
        var retainedBytes: Long = 0
        var truncated: Boolean = false

        /** 进程退出码；输出协程在进程退出后写入，供 output 查询。 */
        @Volatile
        var exitCode: Int? = null

        /** 进程退出信号，wait_for_exit 挂起等待它完成。 */
        val exitSignal = CompletableDeferred<Int>()

        /** 输出读取与退出等待协程。 */
        @Volatile
        var drainJob: Job? = null

        /** 追加输出直到达到上限；按 UTF-8 字节精确计算，避免截断在多字节字符中间。 */
        fun appendOutput(chunk: String) {
            if (chunk.isEmpty()) return
            synchronized(outputLock) {
                val remaining = outputLimitBytes - retainedBytes
                if (remaining <= 0) {
                    truncated = true
                    return
                }
                val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
                if (chunkBytes <= remaining) {
                    output.append(chunk)
                    retainedBytes += chunkBytes
                    return
                }
                // 只追加能放入剩余额度的完整字符
                val builder = StringBuilder()
                var used = 0L
                for (ch in chunk) {
                    val charBytes = ch.toString().toByteArray(Charsets.UTF_8).size.toLong()
                    if (used + charBytes > remaining) break
                    builder.append(ch)
                    used += charBytes
                }
                output.append(builder)
                retainedBytes += used
                truncated = true
            }
        }

        /** 读取当前输出快照。 */
        fun snapshotOutput(): Pair<String, Boolean> = synchronized(outputLock) {
            output.toString() to truncated
        }
    }

    /**
     * 处理 terminal/create：在沙箱内启动子进程并登记 terminalId。
     *
     * 输出立即开始由后台协程异步采集，创建请求本身不等待进程结束。
     */
    suspend fun create(params: TerminalCreateParams): TerminalCreateResponse = withContext(Dispatchers.IO) {
        if (params.command.isBlank()) {
            throw JsonRpcException(JsonRpcErrorCodes.INVALID_PARAMS, "terminal/create 的 command 不能为空")
        }
        val requestedCwd = params.cwd
        val cwd = if (requestedCwd != null) {
            try {
                sandbox.resolve(requestedCwd)
            } catch (e: PathSandboxException) {
                throw JsonRpcException(JsonRpcErrorCodes.FS_ACCESS_DENIED, "终端工作目录被沙箱拒绝: ${e.message}")
            }
        } else {
            sandbox.root
        }
        if (!Files.exists(cwd) || !Files.isDirectory(cwd)) {
            throw JsonRpcException(JsonRpcErrorCodes.INVALID_PARAMS, "终端工作目录不存在或不是目录: $cwd")
        }
        val requestedLimit = params.outputByteLimit?.takeIf { it > 0 } ?: maxOutputBytes
        // Agent 请求的上限不能超过客户端配置硬上限，防止恶意 Agent 申请超大缓冲
        val limit = minOf(requestedLimit, maxOutputBytes)

        val commandLine = listOf(params.command) + params.args
        val builder = ProcessBuilder(commandLine)
        builder.directory(cwd.toFile())
        builder.redirectErrorStream(true)
        val env = builder.environment()
        params.env.forEach { env[it.name] = it.value }

        val started = try {
            builder.start()
        } catch (e: IOException) {
            throw JsonRpcException(
                JsonRpcErrorCodes.SERVER_ERROR,
                "无法启动终端进程 command=${params.command}, args=${params.args}, cwd=$cwd: ${e.message}"
            )
        } catch (e: IllegalArgumentException) {
            throw JsonRpcException(JsonRpcErrorCodes.INVALID_PARAMS, "终端启动参数非法: ${e.message}")
        }
        val id = "term-${terminalCounter.incrementAndGet()}"
        val terminal = ManagedTerminal(id = id, sessionId = params.sessionId, process = started, outputLimitBytes = limit)
        terminals[id] = terminal
        terminal.drainJob = scope.launch { drainOutput(terminal) }
        TerminalCreateResponse(terminalId = id)
    }

    /** 后台协程：持续读取合并后的输出直到 EOF，然后等待进程退出并完成 exitSignal。 */
    private suspend fun drainOutput(terminal: ManagedTerminal) {
        var code: Int? = null
        try {
            InputStreamReader(terminal.process.inputStream, Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    terminal.appendOutput(String(buffer, 0, read))
                }
            }
            code = terminal.process.waitFor()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            code = runCatching {
                if (terminal.process.isAlive) terminal.process.destroyForcibly()
                terminal.process.waitFor()
            }.getOrNull()
        } finally {
            val finalCode = code ?: terminal.process.takeIf { !it.isAlive }?.exitValue() ?: -1
            terminal.exitCode = finalCode
            terminal.exitSignal.complete(finalCode)
        }
    }

    /** 处理 terminal/output：返回当前累计输出与退出状态（若已退出）。 */
    suspend fun output(params: TerminalOutputParams): TerminalOutputResponse = withContext(Dispatchers.IO) {
        val terminal = requireTerminal(params.sessionId, params.terminalId)
        val (text, truncated) = terminal.snapshotOutput()
        val exitCode = terminal.exitCode
        TerminalOutputResponse(
            output = text,
            truncated = truncated,
            exitStatus = exitCode?.let { TerminalExitStatus(exitCode = it) }
        )
    }

    /**
     * 处理 terminal/wait_for_exit：挂起等待进程退出。
     *
     * 超时抛出 JSON-RPC 错误而不是无限挂起；响应同时填充嵌套 exitStatus 与平铺 exitCode，
     * 兼容不同版本 Agent 的字段读取方式（待 TCK 收敛）。
     */
    suspend fun waitForExit(
        params: TerminalWaitForExitParams,
        timeout: Duration = defaultExitTimeout
    ): TerminalWaitForExitResponse {
        val terminal = requireTerminal(params.sessionId, params.terminalId)
        val exitCode = try {
            withTimeout(timeout) { terminal.exitSignal.await() }
        } catch (e: TimeoutCancellationException) {
            throw JsonRpcException(
                JsonRpcErrorCodes.SERVER_ERROR,
                "等待终端 ${params.terminalId} 退出超时（${timeout}）"
            )
        }
        return TerminalWaitForExitResponse(
            exitStatus = TerminalExitStatus(exitCode = exitCode),
            exitCode = exitCode
        )
    }

    /**
     * 处理 terminal/kill：终止终端进程但保留 terminalId 记录，以便继续查询输出与退出状态。
     *
     * 先 destroy 发送正常终止信号，短暂等待后仍未退出则 destroyForcibly，保证 kill 语义可靠。
     */
    suspend fun kill(params: TerminalKillParams): AcpEmptyResponse = withContext(Dispatchers.IO) {
        val terminal = requireTerminal(params.sessionId, params.terminalId)
        val process = terminal.process
        if (process.isAlive) {
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
            }
        }
        AcpEmptyResponse()
    }

    /** 处理 terminal/release：终止并彻底移除终端记录、释放流与协程资源。 */
    suspend fun release(params: TerminalReleaseParams): AcpEmptyResponse = withContext(Dispatchers.IO) {
        val terminal = terminals.remove(params.terminalId)
            ?: throw JsonRpcException(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, "未知或已释放的 terminalId: ${params.terminalId}")
        if (terminal.sessionId != params.sessionId) {
            // 会话不匹配时不暴露终端存在性
            terminals[params.terminalId] = terminal
            throw JsonRpcException(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, "未知或已释放的 terminalId: ${params.terminalId}")
        }
        cleanupTerminal(terminal)
        AcpEmptyResponse()
    }

    /** 终止进程并关闭流/取消输出协程；供 release 与 close 复用。 */
    private fun cleanupTerminal(terminal: ManagedTerminal) {
        runCatching { if (terminal.process.isAlive) terminal.process.destroyForcibly() }
        runCatching { terminal.drainJob?.cancel() }
        runCatching { terminal.process.inputStream.close() }
        runCatching { terminal.process.errorStream.close() }
        runCatching { terminal.process.outputStream.close() }
        if (!terminal.exitSignal.isCompleted) {
            val code = runCatching { terminal.process.exitValue() }.getOrNull()
            if (code != null) {
                terminal.exitCode = code
                terminal.exitSignal.complete(code)
            } else {
                terminal.exitSignal.cancel()
            }
        }
    }

    /** 查找终端并校验会话归属与参数。 */
    private fun requireTerminal(sessionId: String, terminalId: String): ManagedTerminal {
        val terminal = terminals[terminalId]
            ?: throw JsonRpcException(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, "未知的 terminalId: $terminalId")
        if (terminal.sessionId != sessionId) {
            throw JsonRpcException(JsonRpcErrorCodes.TERMINAL_NOT_FOUND, "未知的 terminalId: $terminalId")
        }
        return terminal
    }

    /** 当前活跃终端数量，供监控/测试断言资源是否释放。 */
    fun activeTerminalCount(): Int = terminals.size

    /** 关闭所有终端并取消后台协程，用于 AcpClient 关闭时清理。 */
    override fun close() {
        val snapshot = terminals.values.toList()
        terminals.clear()
        snapshot.forEach { cleanupTerminal(it) }
        scope.cancel()
    }

    companion object {
        /** 默认单终端输出上限：1 MiB。 */
        const val DEFAULT_MAX_OUTPUT_BYTES: Long = 1L * 1024L * 1024L
    }
}
