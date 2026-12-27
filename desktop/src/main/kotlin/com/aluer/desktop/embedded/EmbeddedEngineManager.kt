package com.aluer.desktop.embedded

import com.aluer.desktop.data.EngineApiClient
import com.aluer.desktop.data.ModelsJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.TimeUnit

/** 内嵌引擎启动参数。 */
data class EmbeddedEngineConfig(
    /** 用户显式指定的 serverguard.jar 路径；为空则按默认候选位置查找。 */
    val jarPath: String = "",
    /** 引擎工作目录；为空则使用当前进程工作目录。 */
    val workingDir: String = "",
    /** 首选监听端口；0 表示自动探测，端口被占用时自动回退到空闲端口。 */
    val preferredPort: Int = 8080,
    /** 健康检查用 Bearer 令牌，仅内存使用，不写入命令行参数与日志。 */
    val token: String = "",
)

/** 内嵌引擎生命周期状态。 */
sealed interface EmbeddedState {
    /** 未启动或已主动停止。 */
    data object Stopped : EmbeddedState

    /** 正在启动或等待健康检查。 */
    data class Starting(val message: String) : EmbeddedState

    /** 已通过健康检查，子进程可服务请求。 */
    data class Running(
        val pid: Long,
        val port: Int,
        val baseUrl: String,
        val jarPath: String,
    ) : EmbeddedState

    /** 正在优雅停止并等待子进程退出。 */
    data class Stopping(val pid: Long) : EmbeddedState

    /** 启动失败（JAR 缺失、端口/目录不合法、健康检查超时等）。 */
    data class Failed(val message: String) : EmbeddedState

    /** 进程在运行期间意外退出。 */
    data class Exited(val exitCode: Int, val message: String) : EmbeddedState
}

/**
 * 本地内嵌引擎管理器。
 *
 * WHY：桌面端需要支持“零部署”体验：用户只打开客户端，就能在后台拉起同仓库打出的
 * `serverguard.jar`，等待 `/api/health` 就绪后自动连接；关闭窗口或点击停止时回收子进程，
 * 避免留下孤儿 Java 进程占用端口。命令行只传端口与地址参数，令牌通过内存传给健康检查与
 * HTTP 客户端，不会出现在进程列表或日志中。
 *
 * @param commandBuilder 可注入的命令构造器；默认执行 `java -jar <jar> --server.port=<port> ...`，
 *                       单元测试可用普通 shell 子进程替代真实 serverguard.jar
 * @param healthChecker 可注入的健康检查；默认访问 `<baseUrl>/api/health`
 * @param healthTimeoutMillis 等待健康检查的总超时
 * @param healthPollIntervalMillis 健康检查轮询间隔
 */
class EmbeddedEngineManager(
    private val commandBuilder: (EmbeddedEngineConfig, Path, Int) -> List<String> = ::defaultCommand,
    private val healthChecker: suspend (String, String) -> Boolean = ::defaultHealthCheck,
    private val healthTimeoutMillis: Long = 30_000L,
    private val healthPollIntervalMillis: Long = 500L,
    private val baseDirProvider: () -> Path = { Paths.get(System.getProperty("user.dir") ?: ".").toAbsolutePath() },
) {
    private val lifecycleMutex = Mutex()
    private val _state = MutableStateFlow<EmbeddedState>(EmbeddedState.Stopped)

    /** 对内嵌引擎状态的只读流，设置页与顶栏共同观察。 */
    val state: StateFlow<EmbeddedState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())

    /** 最近的内嵌引擎输出（最多 300 行），供设置页诊断启动失败。 */
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var activeToken: String = ""

    /** 当前子进程 PID；未运行时返回 null。 */
    fun currentPid(): Long? = process?.takeIf { it.isAlive }?.pid()

    /**
     * 查找 serverguard.jar。
     *
     * 查找顺序：用户显式路径 → 工作目录/serverguard.jar → 当前目录/serverguard.jar →
     * 从当前目录向上逐级查找 `engine-server/build/libs/serverguard.jar` 与 `build/libs/serverguard.jar` →
     * `~/.aluer/serverguard.jar`。这样从源码仓库 `./gradlew :desktop:run` 启动时无需手工填写路径。
     */
    fun locateJar(config: EmbeddedEngineConfig): Path {
        val cwd = baseDirProvider()
        val workDir = resolveWorkingDir(config.workingDir, cwd)
        val explicit = config.jarPath.trim()
        if (explicit.isNotEmpty()) {
            val candidate = resolvePath(explicit, workDir)
            if (Files.isDirectory(candidate)) {
                val nested = candidate.resolve("serverguard.jar")
                if (Files.isRegularFile(nested)) return nested
                throw IllegalArgumentException("目录中未找到 serverguard.jar: $candidate")
            }
            if (Files.isRegularFile(candidate)) return candidate
            throw IllegalArgumentException("找不到 serverguard.jar: $candidate")
        }
        val candidates = buildList {
            add(workDir.resolve("serverguard.jar"))
            add(cwd.resolve("serverguard.jar"))
            var cursor: Path? = cwd
            repeat(6) {
                val dir = cursor ?: return@repeat
                add(dir.resolve("engine-server").resolve("build").resolve("libs").resolve("serverguard.jar"))
                add(dir.resolve("build").resolve("libs").resolve("serverguard.jar"))
                cursor = dir.parent
            }
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
            if (home != null) add(Paths.get(home, ".aluer", "serverguard.jar"))
        }
        return candidates.firstOrNull { Files.isRegularFile(it) }
            ?: throw IllegalArgumentException(
                "找不到 serverguard.jar，请通过 --engine-jar 或在设置页指定路径；已查找: " +
                    candidates.distinct().joinToString(", ")
            )
    }

    /**
     * 启动内嵌引擎并等待健康检查通过。
     *
     * 启动前会定位 JAR、解析工作目录、探测可用端口；进程输出由守护线程持续读取到 [logs]，
     * 防止子进程因 stdout 缓冲区写满而阻塞。健康检查失败/超时/进程提前退出时均会回收子进程，
     * 并将 [state] 置为 [EmbeddedState.Failed]，避免留下半启动进程。
     */
    suspend fun start(config: EmbeddedEngineConfig): EmbeddedState = lifecycleMutex.withLock {
        val existing = process
        if (existing != null && existing.isAlive) {
            return@withLock _state.value
        }
        try {
            val cwd = baseDirProvider()
            val workDir = resolveWorkingDir(config.workingDir, cwd)
            val jar = locateJar(config)
            val port = chooseAvailablePort(config.preferredPort)
            val baseUrl = "http://127.0.0.1:$port"
            val command = commandBuilder(config, jar, port)
            require(command.isNotEmpty()) { "内嵌引擎启动命令为空" }
            activeToken = config.token
            _state.value = EmbeddedState.Starting("启动内嵌引擎：端口 $port")
            appendLog("[desktop] 启动内嵌引擎，端口 $port，JAR=${jar.fileName}")
            val started = ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start()
            process = started
            startLogPump(started)
            _state.value = EmbeddedState.Starting("等待健康检查 $baseUrl/api/health")

            val deadline = System.currentTimeMillis() + healthTimeoutMillis
            var lastFailure = "尚未就绪"
            while (System.currentTimeMillis() < deadline) {
                if (!started.isAlive) {
                    val code = started.exitValue()
                    process = null
                    _state.value = EmbeddedState.Exited(code, "内嵌引擎进程提前退出（退出码 $code）")
                    return@withLock _state.value
                }
                val healthy = runCatching { healthChecker(baseUrl, config.token) }
                    .onFailure { lastFailure = it.message ?: "健康检查异常" }
                    .getOrElse { false }
                if (healthy) {
                    val running = EmbeddedState.Running(started.pid(), port, baseUrl, jar.toString())
                    _state.value = running
                    appendLog("[desktop] 内嵌引擎已就绪：$baseUrl")
                    return@withLock running
                }
                delay(healthPollIntervalMillis)
            }
            appendLog("[desktop] 内嵌引擎健康检查超时：$lastFailure")
            reapProcess(started)
            process = null
            _state.value = EmbeddedState.Failed("等待内嵌引擎就绪超时（${healthTimeoutMillis / 1000} 秒）：$lastFailure")
            _state.value
        } catch (c: CancellationException) {
            process?.let { reapProcess(it) }
            process = null
            _state.value = EmbeddedState.Stopped
            throw c
        } catch (e: Exception) {
            appendLog("[desktop] 内嵌引擎启动失败：${e.message ?: e.javaClass.simpleName}")
            process?.let { reapProcess(it) }
            process = null
            _state.value = EmbeddedState.Failed(e.message ?: "内嵌引擎启动失败")
            _state.value
        }
    }

    /**
     * 停止内嵌引擎：先发送 destroy（SIGTERM），等待 5 秒仍未退出则强制 destroyForcibly。
     * 重复调用安全，未运行时直接置为 Stopped。
     */
    suspend fun stop() = lifecycleMutex.withLock {
        val proc = process
        if (proc == null) {
            if (_state.value !is EmbeddedState.Stopped) _state.value = EmbeddedState.Stopped
            return@withLock
        }
        _state.value = EmbeddedState.Stopping(proc.pid())
        appendLog("[desktop] 正在停止内嵌引擎（PID ${proc.pid()}）")
        withContext(Dispatchers.IO) { reapProcess(proc) }
        process = null
        activeToken = ""
        _state.value = EmbeddedState.Stopped
    }

    /**
     * JVM 关闭钩子使用的同步回收方法。
     *
     * WHY：窗口关闭可能发生在启动/停止协程之外（例如 SIGTERM），这里必须不依赖挂起函数，
     * 直接向子进程发终止信号并短暂等待，避免遗留孤儿进程。
     */
    fun shutdownBlocking() {
        val proc = process ?: return
        process = null
        runCatching {
            proc.destroy()
            if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                proc.waitFor(1, TimeUnit.SECONDS)
            }
        }
        activeToken = ""
        _state.value = EmbeddedState.Stopped
    }

    /** 读取子进程合并后的 stdout/stderr，持续追加日志；并检测运行期意外退出。 */
    private fun startLogPump(proc: Process) {
        val thread = Thread({
            try {
                proc.inputStream.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                    lines.forEach { line -> appendLog(line) }
                }
            } catch (_: Exception) {
                // 进程停止时流关闭属于正常现象，无需告警。
            }
            // 输出流结束后进程通常已退出；若当前状态仍是 Running，说明是意外退出而非主动 stop()。
            val current = _state.value
            if (process === proc && current is EmbeddedState.Running) {
                val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (process === proc) {
                    process = null
                    _state.value = EmbeddedState.Exited(code, "内嵌引擎进程已退出（退出码 $code）")
                }
            }
        }, "aluer-embedded-log-pump")
        thread.isDaemon = true
        thread.start()
    }

    private fun appendLog(raw: String) {
        val token = activeToken
        val line = if (token.isNotBlank()) raw.replace(token, "***") else raw
        val clipped = if (line.length > 600) line.take(599) + "…" else line
        val next = (_logs.value + clipped).takeLast(300)
        _logs.value = next
    }

    private suspend fun reapProcess(proc: Process) {
        runCatching {
            proc.destroy()
            if (proc.isAlive) {
                withContext(Dispatchers.IO) { proc.waitFor(5, TimeUnit.SECONDS) }
            }
            if (proc.isAlive) {
                proc.destroyForcibly()
                withContext(Dispatchers.IO) { proc.waitFor(2, TimeUnit.SECONDS) }
            }
        }
    }

    private fun resolveWorkingDir(raw: String, base: Path): Path {
        val trimmed = raw.trim()
        val dir = if (trimmed.isEmpty()) base else resolvePath(trimmed, base)
        if (!Files.exists(dir)) throw IllegalArgumentException("内嵌引擎工作目录不存在: $dir")
        if (!Files.isDirectory(dir)) throw IllegalArgumentException("内嵌引擎工作目录不是目录: $dir")
        return dir
    }

    private fun resolvePath(raw: String, base: Path): Path {
        val path = Paths.get(raw)
        return (if (path.isAbsolute) path else base.resolve(path)).normalize().toAbsolutePath()
    }

    companion object {
        /** 首选端口空闲则使用；为 0 或被占用时自动探测一个空闲端口。 */
        fun chooseAvailablePort(preferred: Int): Int {
            if (preferred in 1..65535 && isPortAvailable(preferred)) return preferred
            return findFreePort()
        }

        /** 探测本机回环地址上的空闲 TCP 端口。 */
        fun findFreePort(): Int {
            ServerSocket().use { socket ->
                socket.reuseAddress = false
                socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
                return socket.localPort
            }
        }

        /** 判断 127.0.0.1 指定端口当前是否可绑定。 */
        fun isPortAvailable(port: Int): Boolean {
            if (port !in 1..65535) return false
            return runCatching {
                ServerSocket().use { socket ->
                    socket.reuseAddress = false
                    socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                }
                true
            }.getOrDefault(false)
        }

        /** 默认启动命令：`java -jar serverguard.jar --server.port=<port> --server.address=127.0.0.1`。 */
        fun defaultCommand(config: EmbeddedEngineConfig, jar: Path, port: Int): List<String> {
            val javaBin = Paths.get(System.getProperty("java.home") ?: "", "bin", javaExecutableName())
            val executable = if (Files.isExecutable(javaBin)) javaBin.toString() else "java"
            return buildList {
                add(executable)
                add("-jar")
                add(jar.toString())
                add("--server.port=$port")
                add("--server.address=127.0.0.1")
                val workDir = config.workingDir.trim()
                if (workDir.isNotEmpty()) add("--serverguard.minecraft.working-dir=$workDir")
            }
        }

        private fun javaExecutableName(): String =
            if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "java.exe" else "java"

        /** 默认健康检查：调用 `GET /api/health`，2xx 且响应为 JSON 即视为就绪。 */
        suspend fun defaultHealthCheck(baseUrl: String, token: String): Boolean {
            return runCatching {
                val client = EngineApiClient(
                    baseUrl = baseUrl,
                    tokenProvider = { token },
                    timeout = Duration.ofSeconds(3),
                )
                val element = client.get("/api/health")
                val obj = element as? kotlinx.serialization.json.JsonObject ?: return@runCatching false
                ModelsJson.parseHealth(obj).status.isNotBlank()
            }.getOrDefault(false)
        }

        /** 供 UI 生成相对工作目录的进程工作目录提示文本。 */
        fun displayCommand(args: List<String>): String =
            args.joinToString(" ") { arg -> if (arg.contains(' ')) "\"$arg\"" else arg }
    }
}
