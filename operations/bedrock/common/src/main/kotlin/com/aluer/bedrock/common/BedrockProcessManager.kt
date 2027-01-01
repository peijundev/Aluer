package com.aluer.bedrock.common

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class BedrockStartResult(
    val started: Boolean,
    val pid: Long?,
    val message: String,
)

data class BedrockStopResult(
    val stopped: Boolean,
    val forced: Boolean,
    val message: String,
)

/**
 * 基岩版目标进程管理（BDS / Endstone / Nukkit / PocketMine / LeviLamina / Endlink 共用启动通道）。
 *
 * <p>只负责通用进程生命周期、stdin 控制台、日志与就绪正则；具体命令、环境变量与就绪日志由各目标模块的
 * [LaunchSpec] 决定。禁止在这里写任何 `if (target == ...)` 业务分支。</p>
 */
class BedrockProcessManager(
    private val logSink: (level: String, line: String) -> Unit = { _, _ -> },
    private val onExit: ((exitCode: Int, expected: Boolean) -> Unit)? = null,
) {
    private val lock = Any()
    private var process: Process? = null
    private var stdin: BufferedWriter? = null
    private var stopping = false
    private var activeSpec: LaunchSpec? = null

    @Volatile
    private var running = false

    fun start(spec: LaunchSpec, timeoutSeconds: Long = 600L): BedrockStartResult {
        synchronized(lock) {
            if (process?.isAlive == true) {
                return BedrockStartResult(true, process?.pid(), "进程已在运行")
            }
            if (spec.command.isEmpty()) throw BedrockRuntimeException("启动命令不能为空")
            val builder = ProcessBuilder(spec.command)
                .directory(spec.workingDir.toFile())
                .redirectErrorStream(true)
            builder.environment().putAll(spec.environment)
            val launched = try {
                builder.start()
            } catch (e: Exception) {
                throw BedrockRuntimeException("启动进程失败（${spec.command.first()}）: ${e.message ?: e.javaClass.simpleName}", e)
            }
            process = launched
            stdin = runCatching {
                BufferedWriter(OutputStreamWriter(launched.outputStream, StandardCharsets.UTF_8))
            }.getOrNull()
            stopping = false
            running = true
            activeSpec = spec
            logSink("INFO", "[Aluer] 启动进程: ${spec.command.joinToString(" ")} (cwd=${spec.workingDir})")

            val ready = CountDownLatch(1)
            val failure = AtomicReference<String?>(null)
            val readyMatched = java.util.concurrent.atomic.AtomicBoolean(false)
            val pattern = runCatching { Regex(spec.readyPattern) }.getOrElse {
                logSink("WARN", "[Aluer] 就绪正则无效，使用宽松匹配: ${spec.readyPattern}")
                Regex(Regex.escape(spec.readyPattern))
            }
            val recent = ArrayList<String>()

            Thread({
                try {
                    BufferedReader(InputStreamReader(launched.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = try {
                                reader.readLine()
                            } catch (_: Exception) {
                                null
                            } ?: break
                            synchronized(recent) {
                                if (recent.size >= 30) recent.removeAt(0)
                                recent.add(line)
                            }
                            logSink(parseLevel(line), line)
                            if (pattern.containsMatchIn(stripFormatting(line))) {
                                readyMatched.set(true)
                                ready.countDown()
                            }
                        }
                    }
                } catch (_: Exception) {
                    // 进程退出/流关闭
                }
                failure.compareAndSet(null, "进程已退出，未检测到就绪日志")
                ready.countDown()
            }, "aluer-bedrock-output").apply { isDaemon = true; start() }

            Thread({
                val code = runCatching { launched.waitFor() }.getOrDefault(-1)
                val expected: Boolean
                synchronized(lock) {
                    expected = stopping
                    if (process === launched) {
                        process = null
                        stdin = null
                        activeSpec = null
                        running = false
                    }
                }
                failure.compareAndSet(null, "进程已退出 (exit=$code)")
                ready.countDown()
                logSink(if (code == 0) "INFO" else "ERROR", "[Aluer] 进程退出 (exit=$code)")
                runCatching { onExit?.invoke(code, expected) }
            }, "aluer-bedrock-waiter").apply { isDaemon = true; start() }

            val completed = try {
                ready.await(timeoutSeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            if (!completed || !readyMatched.get() || !launched.isAlive) {
                // 等待超时或提前退出：清理并返回失败
                val tail = synchronized(recent) { recent.takeLast(5).joinToString(" | ") }
                val message = when {
                    !completed -> "等待进程就绪超时（${timeoutSeconds}s）" + if (tail.isNotBlank()) "：$tail" else ""
                    else -> (failure.get() ?: "进程启动失败") + if (tail.isNotBlank()) "：$tail" else ""
                }
                runCatching { terminateLocked(launched, spec) }
                synchronized(lock) {
                    if (process === launched) {
                        process = null
                        stdin = null
                        activeSpec = null
                        running = false
                    }
                }
                return BedrockStartResult(false, launched.pid(), message)
            }
            failure.set(null)
            return BedrockStartResult(true, launched.pid(), "进程已启动")
        }
    }

    fun sendCommand(command: String): Boolean {
        synchronized(lock) {
            val writer = stdin ?: return false
            if (process?.isAlive != true) return false
            return try {
                writer.write(command)
                writer.newLine()
                writer.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun stop(timeoutSeconds: Long? = null): BedrockStopResult {
        val snapshot = synchronized(lock) {
            val proc = process
            val spec = activeSpec
            if (proc == null || !proc.isAlive) {
                process = null
                stdin = null
                activeSpec = null
                running = false
                null to null
            } else {
                stopping = true
                proc to spec
            }
        }
        val proc = snapshot.first ?: return BedrockStopResult(false, false, "进程未运行")
        val spec = snapshot.second
        return terminateAndReport(proc, spec, timeoutSeconds ?: spec?.stopTimeoutSeconds ?: 30L)
    }

    fun isRunning(): Boolean = synchronized(lock) { process?.isAlive == true }
    fun currentPid(): Long? = synchronized(lock) { process?.takeIf { it.isAlive }?.pid() }

    fun shutdown() {
        runCatching { stop(5L) }
        synchronized(lock) {
            process = null
            stdin = null
            activeSpec = null
            running = false
        }
    }

    private fun terminateAndReport(proc: Process, spec: LaunchSpec?, timeoutSeconds: Long): BedrockStopResult {
        val stop = spec?.stopCommand.orEmpty()
        var forced = false
        if (stop.isNotBlank()) {
            runCatching {
                synchronized(this) {
                    val writer = stdin
                    if (writer != null && proc.isAlive) {
                        writer.write(stop)
                        writer.newLine()
                        writer.flush()
                    }
                }
            }
            val exited = runCatching { proc.waitFor(timeoutSeconds.coerceAtLeast(1L), TimeUnit.SECONDS) }.getOrDefault(false)
            if (!exited) {
                forced = true
                terminateProcess(proc)
            }
        } else {
            forced = true
            terminateProcess(proc)
        }
        synchronized(lock) {
            if (process === proc) {
                process = null
                stdin = null
                activeSpec = null
                running = false
            }
        }
        return BedrockStopResult(true, forced, if (forced) "进程已强制停止" else "进程已停止")
    }

    private fun terminateLocked(proc: Process, spec: LaunchSpec) {
        synchronizeStopFlag {
            stopping = true
            terminateAndReport(proc, spec, 5L)
        }
    }

    private fun synchronizeStopFlag(block: () -> Unit) {
        synchronized(lock) { block() }
    }

    private fun terminateProcess(proc: Process) {
        runCatching { proc.toHandle().descendants().forEach { it.destroy() } }
        runCatching { proc.destroy() }
        if (!runCatching { proc.waitFor(5, TimeUnit.SECONDS) }.getOrDefault(false)) {
            runCatching { proc.toHandle().descendants().forEach { it.destroyForcibly() } }
            runCatching { proc.destroyForcibly() }
            runCatching { proc.waitFor(5, TimeUnit.SECONDS) }
        }
    }

    companion object {
        private val ANSI = Regex("\\u001B\\[[0-9;]*[A-Za-z]")
        private val COLOR = Regex("\\u00A7.")
        private val LEVEL = Regex("""(?:^|[/\s\[])(FATAL|ERROR|SEVERE|WARN|WARNING|DEBUG|TRACE|INFO)(?=[\]:\s])""")

        fun stripFormatting(line: String): String = ANSI.replace(COLOR.replace(line, ""), "")

        fun parseLevel(line: String): String {
            val plain = stripFormatting(line).take(160)
            val token = LEVEL.find(plain)?.groupValues?.getOrNull(1)?.uppercase() ?: return "INFO"
            return when (token) {
                "FATAL", "SEVERE", "ERROR" -> "ERROR"
                "WARN", "WARNING" -> "WARN"
                "DEBUG" -> "DEBUG"
                "TRACE" -> "TRACE"
                else -> "INFO"
            }
        }
    }
}
