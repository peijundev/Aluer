package com.aluer.selfhost

import com.aluer.protocol.log.LogLevels
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class ServerStartResult(
    val started: Boolean,
    val adopted: Boolean,
    val pid: Long?,
    val message: String,
)

data class ServerStopResult(
    val stopped: Boolean,
    val forced: Boolean,
    val message: String,
)

/**
 * 受管 Paper 服务端进程管理器。
 *
 * - 使用 `ProcessBuilder(java, -Xms, -Xmx, -jar, jarName, nogui)` 在 serverDir 启动；
 * - 合并 stdout/stderr 逐行读取并按级别发布到 [SelfHostLogSink]（引擎侧接入 EngineLogHub）；
 * - 启动等待 Paper 输出 `Done (…)! For help, type "help"`，超时则停止并返回失败；
 * - 检测到同目录已运行的服务端进程时直接接管，不重复启动；
 * - 停止时优先发送 `stop` 命令，等待超时后 destroy/destroyForcibly；
 * - 注册 JVM shutdown hook，并提供显式 shutdown 清理。
 */
open class MinecraftServerProcessManager(
    private val logSink: SelfHostLogSink = Slf4jSelfHostLogSink,
    private val defaultStartupTimeoutSeconds: Long = 600L,
    private val donePattern: Regex = DEFAULT_DONE_PATTERN,
) {
    private val lifecycleLock = Any()

    @Volatile
    private var activeDonePattern: Regex = donePattern

    private var process: Process? = null
    private var adoptedHandle: ProcessHandle? = null
    private var managedDir: Path? = null
    private var stdin: BufferedWriter? = null
    private var shutdownHook: Thread? = null

    /** 标记当前进程退出是否由 stop() 触发；下一次 start 重置。 */
    private var stopping = false

    @Volatile
    private var running = false

    /** 进程退出回调：(exitCode, expectedStop)。在进程退出线程中调用，不能抛异常。 */
    @Volatile
    var onProcessExit: ((exitCode: Int, expected: Boolean) -> Unit)? = null

    /**
     * 启动（或接管）受管服务端并等待启动完成。
     *
     * @throws SetupException 参数/目录/JAR/Java 无效或已有不同目录的受管进程运行
     */
    open fun start(
        serverDir: Path,
        javaPath: String,
        memoryMb: Int,
        jarName: String,
        timeoutSeconds: Long = defaultStartupTimeoutSeconds,
        jobId: String? = null,
        jvmFlags: List<String> = emptyList(),
        platform: String = "PAPER",
        loaderVersion: String = "",
        gameVersion: String = "",
    ): ServerStartResult {
        val safeDir = ServerPropertiesStore.validateServerDirPath(serverDir)
        val safePlatform = com.aluer.protocol.server.ServerPlatform.fromIdOrDefault(platform)
        val safeJarName = jarName.trim()
        if (safeJarName.isEmpty() || safeJarName.contains('/') || safeJarName.contains('\\')) {
            throw SetupException("服务端 JAR 文件名无效: $jarName", 400)
        }
        val jarPath = safeDir.resolve(safeJarName)
        if (safePlatform != com.aluer.protocol.server.ServerPlatform.FORGE &&
            safePlatform != com.aluer.protocol.server.ServerPlatform.NEOFORGE &&
            !Files.isRegularFile(jarPath)
        ) {
            throw SetupException("服务端 JAR 不存在: $jarPath", 400)
        }
        val java = javaPath.trim()
        if (java.isEmpty()) {
            throw SetupException("javaPath 不能为空", 400)
        }
        val javaFile = runCatching { Path.of(java) }.getOrNull()
            ?: throw SetupException("javaPath 无效: $java", 400)
        if (!Files.exists(javaFile)) {
            throw SetupException("Java 可执行文件不存在: $java", 400)
        }
        if (!Files.isExecutable(javaFile)) {
            throw SetupException("Java 可执行文件没有执行权限: $java", 400)
        }
        if (memoryMb < MIN_MEMORY_MB || memoryMb > MAX_MEMORY_MB) {
            throw SetupException("内存设置超出范围（$MIN_MEMORY_MB-$MAX_MEMORY_MB MB）: $memoryMb", 400)
        }
        val timeout = if (timeoutSeconds > 0) timeoutSeconds else defaultStartupTimeoutSeconds
        val safeFlags = validateJvmFlags(jvmFlags)

        val doneLatch = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        val recentLines = Collections.synchronizedList(ArrayList<String>())

        val startedProcess: Process
        synchronized(lifecycleLock) {
            val currentProcess = process
            val currentHandle = adoptedHandle
            if (currentProcess != null && !currentProcess.isAlive) {
                process = null
                stdin = null
                running = false
            }
            if (currentHandle != null && !currentHandle.isAlive) {
                adoptedHandle = null
                running = false
            }

            process?.takeIf { it.isAlive }?.let { alive ->
                val aliveDir = managedDir?.toAbsolutePath()?.normalize()
                if (aliveDir == safeDir) {
                    return ServerStartResult(true, false, alive.pid(), "服务端已在运行 (pid=${alive.pid()})")
                }
                throw SetupException("已有受管服务端进程在运行: ${managedDir ?: aliveDir}", 409)
            }
            adoptedHandle?.takeIf { it.isAlive }?.let { handle ->
                val aliveDir = managedDir?.toAbsolutePath()?.normalize()
                if (aliveDir == safeDir) {
                    return ServerStartResult(true, true, handle.pid(), "已接管运行中的服务端进程 (pid=${handle.pid()})")
                }
                throw SetupException("已有受管服务端进程在运行: ${managedDir ?: aliveDir}", 409)
            }

            // 同目录已有服务端进程（非本管理器启动）：接管而不重复启动
            val existing = findExistingProcess(safeDir, safeJarName)
            if (existing != null) {
                adoptedHandle = existing
                managedDir = safeDir
                process = null
                stdin = null
                stopping = false
                running = true
                publishMinecraftLog(
                    logSink,
                    LogLevels.INFO,
                    "[Aluer] 检测到已有服务端进程 (pid=${existing.pid()})，直接接管，不重复启动",
                    jobId,
                )
                return ServerStartResult(true, true, existing.pid(), "已接管运行中的服务端进程 (pid=${existing.pid()})")
            }

            val command = buildPlatformLaunchCommand(
                platform = safePlatform,
                java = java,
                memoryMb = memoryMb,
                jarName = safeJarName,
                jvmFlags = safeFlags,
                serverDir = safeDir,
                loaderVersion = loaderVersion,
                gameVersion = gameVersion,
            )
            activeDonePattern = if (safePlatform == com.aluer.protocol.server.ServerPlatform.VELOCITY) {
                VELOCITY_DONE_PATTERN
            } else {
                donePattern
            }
            val builder = ProcessBuilder(command)
                .directory(safeDir.toFile())
                .redirectErrorStream(true)
            val launched = try {
                builder.start()
            } catch (e: Exception) {
                throw SetupException("启动服务端失败: ${e.message ?: e.javaClass.simpleName}", 500, e)
            }
            startedProcess = launched
            process = launched
            adoptedHandle = null
            managedDir = safeDir
            stopping = false
            running = true
            stdin = runCatching {
                BufferedWriter(OutputStreamWriter(launched.outputStream, StandardCharsets.UTF_8))
            }.getOrNull()

            registerShutdownHookLocked()
            publishMinecraftLog(
                logSink,
                LogLevels.INFO,
                "[Aluer] 启动 ${safePlatform.displayName} 服务端: ${command.joinToString(" ")} (dir=$safeDir)",
                jobId,
            )

            Thread(
                { readOutput(launched, doneLatch, jobId, recentLines) },
                "selfhost-mc-output",
            ).apply {
                isDaemon = true
                start()
            }
            Thread(
                {
                    val code = runCatching { launched.waitFor() }.getOrDefault(-1)
                    val wasExpected: Boolean
                    synchronized(lifecycleLock) {
                        wasExpected = stopping
                        if (process === launched) {
                            process = null
                            stdin = null
                            adoptedHandle = null
                            running = false
                        }
                    }
                    failure.compareAndSet(null, "服务端进程已退出 (exit=$code)")
                    doneLatch.countDown()
                    publishMinecraftLog(
                        logSink,
                        if (code == 0) LogLevels.INFO else LogLevels.ERROR,
                        "[Aluer] 服务端进程退出 (exit=$code)",
                        jobId,
                    )
                    val callback = onProcessExit
                    if (callback != null) {
                        runCatching { callback.invoke(code, wasExpected) }
                    }
                },
                "selfhost-mc-waiter",
            ).apply {
                isDaemon = true
                start()
            }
        }

        val completed = try {
            doneLatch.await(timeout, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { stop(5) }
            return ServerStartResult(false, false, startedProcess.pid(), "等待服务端启动被中断")
        }

        if (!completed) {
            val tail = synchronized(recentLines) {
                recentLines.takeLast(5).joinToString(" | ")
            }
            val message = "等待服务端启动超时（${timeout}s），未检测到服务端启动完成日志" +
                if (tail.isNotBlank()) "：$tail" else ""
            runCatching { stop(5) }
            publishMinecraftLog(logSink, LogLevels.ERROR, "[Aluer] $message", jobId)
            return ServerStartResult(false, false, startedProcess.pid(), message)
        }

        if (startedProcess.isAlive && failure.get() == null) {
            return ServerStartResult(true, false, startedProcess.pid(), "服务端已启动")
        }
        val reason = failure.get() ?: "服务端进程已退出"
        return ServerStartResult(false, false, startedProcess.pid(), reason)
    }

    /** 向受管进程 stdin 写入一条命令（保留交互式控制台能力）。 */
    open fun sendCommand(command: String): Boolean {
        synchronized(lifecycleLock) {
            val writer = stdin ?: return false
            val alive = process?.isAlive == true
            if (!alive) return false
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

    /**
     * 停止受管服务端：优先发送 stop 指令并等待，超时后 destroy，最终 destroyForcibly。
     */
    open fun stop(timeoutSeconds: Long = 30L): ServerStopResult {
        val proc: Process?
        val handle: ProcessHandle?
        synchronized(lifecycleLock) {
            proc = process
            handle = adoptedHandle
            if ((proc == null || !proc.isAlive) && (handle == null || !handle.isAlive)) {
                process = null
                adoptedHandle = null
                stdin = null
                running = false
                return ServerStopResult(false, false, "服务端未运行")
            }
            stopping = true
        }

        var forced = false
        if (proc != null && proc.isAlive) {
            val sent = sendCommand("stop")
            if (sent) {
                publishMinecraftLog(logSink, LogLevels.INFO, "[Aluer] 已发送 stop 命令，等待服务端关闭")
            }
            val exited = runCatching { proc.waitFor(timeoutSeconds.coerceAtLeast(1), TimeUnit.SECONDS) }.getOrDefault(false)
            if (!exited) {
                runCatching { proc.destroy() }
                val afterTerm = runCatching { proc.waitFor(5, TimeUnit.SECONDS) }.getOrDefault(false)
                if (!afterTerm && proc.isAlive) {
                    runCatching { proc.destroyForcibly() }
                    runCatching { proc.waitFor(5, TimeUnit.SECONDS) }
                    forced = true
                    publishMinecraftLog(logSink, LogLevels.WARN, "[Aluer] 服务端未在超时内退出，已强制终止")
                } else if (!afterTerm) {
                    forced = true
                }
            }
        } else if (handle != null && handle.isAlive) {
            // 接管的外部进程没有 stdin：先发送 SIGTERM，等待后再强制
            runCatching { handle.destroy() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds.coerceAtLeast(1))
            while (handle.isAlive && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(100)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            if (handle.isAlive) {
                runCatching { handle.destroyForcibly() }
                forced = true
                publishMinecraftLog(logSink, LogLevels.WARN, "[Aluer] 接管的外部服务端进程未退出，已强制终止")
            }
        }

        synchronized(lifecycleLock) {
            if (proc != null && process === proc) {
                process = null
                stdin = null
            }
            if (handle != null && adoptedHandle != null && adoptedHandle?.pid() == handle.pid()) {
                adoptedHandle = null
            }
            running = false
        }
        return ServerStopResult(true, forced, if (forced) "服务端已强制停止" else "服务端已停止")
    }

    open fun isRunning(): Boolean = synchronized(lifecycleLock) {
        running || process?.isAlive == true || adoptedHandle?.isAlive == true
    }

    open fun currentPid(): Long? = synchronized(lifecycleLock) {
        process?.takeIf { it.isAlive }?.pid() ?: adoptedHandle?.takeIf { it.isAlive }?.pid()
    }

    open fun managedDirectory(): Path? = synchronized(lifecycleLock) { managedDir }

    /** 清理受管进程并移除 JVM shutdown hook（幂等）。 */
    open fun shutdown() {
        runCatching { stop(5) }
        synchronized(lifecycleLock) {
            val hook = shutdownHook
            shutdownHook = null
            if (hook != null) {
                runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
            }
            process = null
            adoptedHandle = null
            stdin = null
            managedDir = null
            running = false
        }
    }

    open fun close() = shutdown()

    private fun registerShutdownHookLocked() {
        if (shutdownHook != null) return
        val hook = Thread({
            runCatching { stop(5) }
        }, "selfhost-mc-shutdown-hook")
        runCatching { Runtime.getRuntime().addShutdownHook(hook) }
        shutdownHook = hook
    }

    private fun readOutput(
        proc: Process,
        doneLatch: CountDownLatch,
        jobId: String?,
        recentLines: MutableList<String>,
    ) {
        try {
            BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = try {
                        reader.readLine()
                    } catch (_: Exception) {
                        null
                    } ?: break
                    synchronized(recentLines) {
                        recentLines.add(line)
                        while (recentLines.size > MAX_RECENT_LINES) {
                            recentLines.removeAt(0)
                        }
                    }
                    val level = parseLogLevel(line)
                    publishMinecraftLog(logSink, level, line, jobId)
                    if (activeDonePattern.containsMatchIn(stripFormatting(line))) {
                        doneLatch.countDown()
                    }
                }
            }
        } catch (_: Exception) {
            // 进程退出/关闭流时忽略
        }
    }

    private fun findExistingProcess(serverDir: Path, jarName: String): ProcessHandle? {
        val targetDir = runCatching { serverDir.toRealPath() }.getOrElse { serverDir.toAbsolutePath().normalize() }
        val iterator = ProcessHandle.allProcesses().iterator()
        while (iterator.hasNext()) {
            val candidate = iterator.next()
            if (candidate.pid() == ProcessHandle.current().pid()) continue
            if (!candidate.isAlive) continue
            val info = runCatching { candidate.info() }.getOrNull() ?: continue
            val args = runCatching { info.arguments().orElse(emptyArray()) }.getOrDefault(emptyArray())
            val commandLine = runCatching { info.commandLine().orElse("") }.getOrDefault("")
            val matchesJar = args.any { it == jarName || it.endsWith("/$jarName") || it.endsWith("\\$jarName") } ||
                (args.isEmpty() && commandLine.contains(jarName))
            if (!matchesJar) continue
            val cwd = processWorkingDir(candidate.pid()) ?: continue
            if (cwd == targetDir) {
                return candidate
            }
        }
        return null
    }

    private fun processWorkingDir(pid: Long): Path? {
        return runCatching {
            Path.of("/proc/$pid/cwd").toRealPath()
        }.getOrNull()
    }

    companion object {
        const val MIN_MEMORY_MB = 128
        const val MAX_MEMORY_MB = 1_048_576
        private const val MAX_RECENT_LINES = 20

        val DEFAULT_DONE_PATTERN: Regex = Regex("Done \\([^)]*\\)!\\s*For help, type \"help\"")
        val VELOCITY_DONE_PATTERN: Regex = Regex("(?i)(Listening on|Done\\s*\\()")

        private val COLOR_CODE_REGEX = Regex("\\u00A7.")
        private val ANSI_ESCAPE_REGEX = Regex("\\u001B\\[[0-9;]*[A-Za-z]")
        private val LEVEL_REGEX = Regex("""(?:^|[/\s\[])(FATAL|ERROR|SEVERE|WARN|WARNING|DEBUG|TRACE|INFO)(?=[\]:\s])""")

        private val JVM_FLAG_REGEX = Regex("^-(?:X[A-Za-z0-9:+._=-]*|XX:[A-Za-z0-9+=_,.\\-]+|D[A-Za-z0-9_.-]+=[^\r\n]*)$")

        /** 校验并规范化额外 JVM 参数（只允许 -X* / -XX:* / -D*，拒绝换行与 shell 元字符）。 */
        fun validateJvmFlags(flags: List<String>): List<String> {
            if (flags.isEmpty()) return emptyList()
            if (flags.size > 64) throw SetupException("JVM 参数过多（最多 64 项）", 400)
            val result = LinkedHashSet<String>()
            for (raw in flags) {
                val flag = raw.trim()
                if (flag.isEmpty()) continue
                if (flag.length > 256 || flag.contains('\n') || flag.contains('\r') || flag.contains('\u0000')) {
                    throw SetupException("JVM 参数非法: ${flag.take(80)}", 400)
                }
                if (!JVM_FLAG_REGEX.matches(flag)) {
                    throw SetupException("不支持的 JVM 参数: ${flag.take(80)}（仅允许 -X* / -XX:* / -D*）", 400)
                }
                result.add(flag)
            }
            return result.toList()
        }

        /** 构造 Paper 启动命令参数列表（不经过 shell）。 */
        fun buildLaunchCommand(java: String, memoryMb: Int, jarName: String, jvmFlags: List<String> = emptyList()): List<String> {
            val command = ArrayList<String>()
            command.add(java)
            command.add("-Xms${memoryMb}M")
            command.add("-Xmx${memoryMb}M")
            command.addAll(jvmFlags)
            command.add("-jar")
            command.add(jarName)
            command.add("nogui")
            return command
        }

        /** 解析 Forge/NeoForge 安装器生成的启动 argfile。 */
        fun resolvePlatformArgFile(
            platform: com.aluer.protocol.server.ServerPlatform,
            serverDir: Path,
            gameVersion: String,
            loaderVersion: String,
        ): Path? {
            val preferred = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "win_args.txt" else "unix_args.txt"
            val candidates = when (platform) {
                com.aluer.protocol.server.ServerPlatform.FORGE -> listOf(
                    serverDir.resolve("libraries/net/minecraftforge/forge/${gameVersion.trim()}-${loaderVersion.trim()}").resolve(preferred),
                    serverDir.resolve("libraries/net/minecraftforge/forge/${gameVersion.trim()}-${loaderVersion.trim()}").resolve("unix_args.txt"),
                    serverDir.resolve("libraries/net/minecraftforge/forge/${gameVersion.trim()}-${loaderVersion.trim()}").resolve("win_args.txt"),
                )
                com.aluer.protocol.server.ServerPlatform.NEOFORGE -> listOf(
                    serverDir.resolve("libraries/net/neoforged/neoforge/${loaderVersion.trim()}").resolve(preferred),
                    serverDir.resolve("libraries/net/neoforged/neoforge/${loaderVersion.trim()}").resolve("unix_args.txt"),
                    serverDir.resolve("libraries/net/neoforged/neoforge/${loaderVersion.trim()}").resolve("win_args.txt"),
                )
                else -> emptyList()
            }
            return candidates.firstOrNull { Files.isRegularFile(it) }
        }

        /** 按平台构造服务端启动命令（禁止经过 shell）。 */
        fun buildPlatformLaunchCommand(
            platform: com.aluer.protocol.server.ServerPlatform,
            java: String,
            memoryMb: Int,
            jarName: String,
            jvmFlags: List<String> = emptyList(),
            serverDir: Path? = null,
            loaderVersion: String = "",
            gameVersion: String = "",
        ): List<String> {
            if (platform == com.aluer.protocol.server.ServerPlatform.FORGE ||
                platform == com.aluer.protocol.server.ServerPlatform.NEOFORGE
            ) {
                val dir = serverDir ?: throw SetupException("${platform.displayName} 启动需要服务端目录", 400)
                val argFile = resolvePlatformArgFile(platform, dir, gameVersion, loaderVersion)
                    ?: throw SetupException(
                        "${platform.displayName} 启动参数文件不存在，请重新运行安装器（libraries/.../${loaderVersion}/unix_args.txt）",
                        500,
                    )
                val command = ArrayList<String>()
                command.add(java)
                command.add("-Xms${memoryMb}M")
                command.add("-Xmx${memoryMb}M")
                command.addAll(jvmFlags)
                val userArgs = dir.resolve("user_jvm_args.txt")
                if (Files.isRegularFile(userArgs)) command.add("@user_jvm_args.txt")
                command.add("@${dir.relativize(argFile).toString().replace('\\', '/')}")
                command.add("nogui")
                return command
            }
            return buildLaunchCommand(java, memoryMb, jarName, jvmFlags)
        }

        fun stripFormatting(line: String): String {
            var result = COLOR_CODE_REGEX.replace(line, "")
            result = ANSI_ESCAPE_REGEX.replace(result, "")
            return result
        }

        fun parseLogLevel(line: String): String {
            val prefix = stripFormatting(line).take(160)
            val match = LEVEL_REGEX.find(prefix) ?: return LogLevels.INFO
            return LogLevels.normalize(match.groupValues[1])
        }
    }
}
