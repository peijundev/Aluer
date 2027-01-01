package com.aluer.acp.testing

import com.aluer.protocol.acp.AcpCapability
import com.aluer.protocol.acp.AcpEmptyResponse
import com.aluer.protocol.acp.AcpEnvVariable
import com.aluer.protocol.acp.AcpImplementation
import com.aluer.protocol.acp.AcpJson
import com.aluer.protocol.acp.AcpMethods
import com.aluer.protocol.acp.AcpSessionUpdateTypes
import com.aluer.protocol.acp.AcpToolCallInfo
import com.aluer.protocol.acp.AgentCapabilities
import com.aluer.protocol.acp.AuthenticateParams
import com.aluer.protocol.acp.AuthenticateResponse
import com.aluer.protocol.acp.AvailableCommand
import com.aluer.protocol.acp.AvailableCommandInput
import com.aluer.protocol.acp.ContentBlock
import com.aluer.protocol.acp.InitializeParams
import com.aluer.protocol.acp.InitializeResponse
import com.aluer.protocol.acp.JsonRpcCodec
import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcId
import com.aluer.protocol.acp.JsonRpcMessage
import com.aluer.protocol.acp.JsonRpcNotification
import com.aluer.protocol.acp.JsonRpcRequest
import com.aluer.protocol.acp.JsonRpcResponse
import com.aluer.protocol.acp.McpCapabilities
import com.aluer.protocol.acp.PermissionOption
import com.aluer.protocol.acp.PermissionOptionKind
import com.aluer.protocol.acp.PlanEntry
import com.aluer.protocol.acp.PlanEntryPriority
import com.aluer.protocol.acp.PlanEntryStatus
import com.aluer.protocol.acp.PromptCapabilities
import com.aluer.protocol.acp.ReadTextFileParams
import com.aluer.protocol.acp.RequestPermissionOutcome
import com.aluer.protocol.acp.SessionCancelParams
import com.aluer.protocol.acp.SessionCapabilities
import com.aluer.protocol.acp.SessionLoadParams
import com.aluer.protocol.acp.SessionLoadResponse
import com.aluer.protocol.acp.SessionNewParams
import com.aluer.protocol.acp.SessionNewResponse
import com.aluer.protocol.acp.SessionPromptParams
import com.aluer.protocol.acp.SessionPromptResponse
import com.aluer.protocol.acp.SessionRequestPermissionParams
import com.aluer.protocol.acp.SessionRequestPermissionResponse
import com.aluer.protocol.acp.SessionUpdate
import com.aluer.protocol.acp.SessionUpdateParams
import com.aluer.protocol.acp.StopReason
import com.aluer.protocol.acp.TerminalCreateParams
import com.aluer.protocol.acp.TerminalCreateResponse
import com.aluer.protocol.acp.TerminalKillParams
import com.aluer.protocol.acp.TerminalOutputParams
import com.aluer.protocol.acp.TerminalOutputResponse
import com.aluer.protocol.acp.TerminalReleaseParams
import com.aluer.protocol.acp.TerminalWaitForExitParams
import com.aluer.protocol.acp.TerminalWaitForExitResponse
import com.aluer.protocol.acp.ToolCallLocation
import com.aluer.protocol.acp.ToolCallStatus
import com.aluer.protocol.acp.ToolKind
import com.aluer.protocol.acp.WriteTextFileParams
import com.aluer.protocol.acp.WriteTextFileResponse
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 测试用 ACP Agent 子进程。
 *
 * 由测试通过 ProcessBuilder 启动：`java -cp <test classpath> com.aluer.acp.testing.MockAcpAgent`，
 * 通过 stdin/stdout 按行收发 JSON-RPC 2.0，真实模拟本地 ACP Agent 的行为：
 * - 实现 initialize、authenticate、session/new、session/load、session/prompt、session/cancel；
 * - session/prompt 中按提示词指令触发完整流式场景（agent_message_chunk、agent_thought_chunk、
 *   tool_call、tool_call_update、plan 等），并主动向客户端发起 session/request_permission、
 *   fs/read_text_file、fs/write_text_file 与 terminal 系列回调；
 * - 额外提供 mock/echo、mock/slow、mock/error 方法，用于验证传输层 id 关联、超时与错误处理。
 *
 * 并发设计：独立读线程持续读取 stdin，session/prompt 在 worker 线程执行，因此 Agent 向客户端
 * 发起请求并等待响应期间，仍能接收 session/cancel 通知与其他响应，避免死锁。
 *
 * 支持的命令行参数：
 * - `--protocol-version=<n>`：initialize 响应中返回的 protocolVersion（默认 1，用于测试版本校验失败）
 */
object MockAcpAgent {
    @JvmStatic
    fun main(args: Array<String>) {
        val protocolVersion = args.firstOrNull { it.startsWith("--protocol-version=") }
            ?.substringAfter("=")
            ?.toIntOrNull()
            ?: 1
        MockAcpAgentRuntime(protocolVersion).run()
    }
}

/** Mock Agent 运行时状态与处理逻辑。 */
class MockAcpAgentRuntime(private val initializeProtocolVersion: Int = 1) {

    private val out = System.out
    private val writeLock = Any()
    private val workerPool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mock-acp-worker").apply { isDaemon = true }
    }

    private val pendingResponses = ConcurrentHashMap<JsonRpcId, CompletableFuture<JsonRpcMessage>>()
    private val cancelledSessions = ConcurrentHashMap.newKeySet<String>()
    private val cancelFutures = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    private val sessionCwds = ConcurrentHashMap<String, String>()
    private val sessionCounter = AtomicInteger(0)
    private val outboundCounter = AtomicLong(0)

    /** 标准权限选项集合，供各场景复用。 */
    private val standardPermissionOptions = listOf(
        PermissionOption("allow-once", "Allow once", PermissionOptionKind.ALLOW_ONCE),
        PermissionOption("allow-always", "Allow always", PermissionOptionKind.ALLOW_ALWAYS),
        PermissionOption("reject-once", "Reject once", PermissionOptionKind.REJECT_ONCE),
        PermissionOption("reject-always", "Reject always", PermissionOptionKind.REJECT_ALWAYS)
    )

    /** 主循环：逐行读取并分派消息，直到 stdin EOF。 */
    fun run() {
        System.err.println("[MockAcpAgent] started, protocolVersion=$initializeProtocolVersion")
        val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
        try {
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val message = try {
                    JsonRpcCodec.decode(line)
                } catch (e: Exception) {
                    sendJson(JsonRpcCodec.parseError(e.message ?: "parse error"))
                    continue
                }
                when (message) {
                    is JsonRpcResponse -> {
                        val id = message.id
                        val future = if (id != null) pendingResponses.remove(id) else null
                        if (future != null) future.complete(message)
                    }
                    is JsonRpcRequest -> {
                        if (message.method == AcpMethods.SESSION_PROMPT) {
                            // 异步执行，保证等待权限/回调期间主循环仍可处理取消通知与响应
                            workerPool.submit { runPromptSafely(message) }
                        } else {
                            handleRequestInline(message)
                        }
                    }
                    is JsonRpcNotification -> handleNotification(message)
                }
            }
        } finally {
            workerPool.shutdownNow()
        }
    }

    /** 写出单行 JSON；使用 UTF-8 字节流避免平台默认编码破坏中文。 */
    private fun sendRaw(line: String) {
        synchronized(writeLock) {
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun sendJson(message: JsonRpcMessage) = sendRaw(JsonRpcCodec.encode(message))

    private fun <T> respondSuccess(id: JsonRpcId, serializer: KSerializer<T>, value: T) {
        sendJson(JsonRpcResponse.success(id, AcpJson.encodeToElement(serializer, value)))
    }

    private fun respondEmpty(id: JsonRpcId) {
        sendJson(JsonRpcResponse.success(id, JsonObject(emptyMap())))
    }

    private fun respondError(id: JsonRpcId, code: Int, message: String) {
        sendJson(JsonRpcResponse.failure(id, code, message))
    }

    private fun sendUpdate(sessionId: String, update: SessionUpdate) {
        val params = SessionUpdateParams(sessionId = sessionId, update = update)
        sendJson(
            JsonRpcNotification(
                method = AcpMethods.SESSION_UPDATE,
                params = AcpJson.encodeToElement(SessionUpdateParams.serializer(), params)
            )
        )
    }

    /** 同步处理方法：initialize、authenticate、session/new、session/load、mock/echo 等。 */
    private fun handleRequestInline(request: JsonRpcRequest) {
        try {
            when (request.method) {
                AcpMethods.INITIALIZE -> {
                    val params = decodeRequestParams(request, InitializeParams.serializer())
                    System.err.println("[MockAcpAgent] initialize from ${params.clientInfo.name} v${params.clientInfo.version}")
                    val response = InitializeResponse(
                        protocolVersion = initializeProtocolVersion,
                        agentCapabilities = AgentCapabilities(
                            loadSession = true,
                            promptCapabilities = PromptCapabilities(image = true, audio = false, embeddedContext = true),
                            mcpCapabilities = McpCapabilities(http = true, sse = false),
                            sessionCapabilities = SessionCapabilities(
                                close = AcpCapability(),
                                list = AcpCapability(),
                                resume = AcpCapability(supported = false)
                            )
                        ),
                        agentInfo = AcpImplementation(name = "mock-acp-agent", title = "Mock ACP Agent", version = "1.0.0"),
                        authMethods = listOf(
                            com.aluer.protocol.acp.AcpAuthMethod(
                                id = "mock-auth",
                                name = "Mock Auth",
                                description = "测试用认证方式"
                            )
                        )
                    )
                    respondSuccess(request.id, InitializeResponse.serializer(), response)
                }
                AcpMethods.AUTHENTICATE -> {
                    val params = decodeRequestParams(request, AuthenticateParams.serializer())
                    if (params.methodId == "mock-auth") {
                        respondSuccess(request.id, AuthenticateResponse.serializer(), AuthenticateResponse())
                    } else {
                        respondError(request.id, JsonRpcErrorCodes.SERVER_ERROR, "未知认证方式: ${params.methodId}")
                    }
                }
                AcpMethods.SESSION_NEW -> {
                    val params = decodeRequestParams(request, SessionNewParams.serializer())
                    val sessionId = "mock-session-${sessionCounter.incrementAndGet()}"
                    sessionCwds[sessionId] = params.cwd
                    respondSuccess(request.id, SessionNewResponse.serializer(), SessionNewResponse(sessionId))
                }
                AcpMethods.SESSION_LOAD -> {
                    val params = decodeRequestParams(request, SessionLoadParams.serializer())
                    sessionCwds[params.sessionId] = params.cwd
                    respondSuccess(request.id, SessionLoadResponse.serializer(), SessionLoadResponse(params.sessionId))
                }
                "mock/echo" -> {
                    // 原样回显 params，供测试验证并发请求的 id 关联正确
                    sendJson(JsonRpcResponse.success(request.id, request.params))
                }
                "mock/slow" -> {
                    // 异步延迟响应，保证多个并发慢请求可乱序返回，用于验证 id 关联
                    val delayMs = (request.params as? JsonObject)?.get("delayMs")?.jsonPrimitive?.content?.toLongOrNull() ?: 500L
                    workerPool.submit {
                        Thread.sleep(delayMs)
                        sendJson(JsonRpcResponse.success(request.id, request.params))
                    }
                }
                "mock/garbage" -> {
                    // 先输出一行非法 JSON 触发客户端解析错误回调，再返回正确响应
                    sendRaw("{this is not valid json")
                    sendJson(JsonRpcResponse.success(request.id, buildJsonObject { put("ok", true) }))
                }
                "mock/error" -> {
                    respondError(request.id, JsonRpcErrorCodes.SERVER_ERROR, "mock 错误响应")
                }
                else -> respondError(request.id, JsonRpcErrorCodes.METHOD_NOT_FOUND, "未实现的方法: ${request.method}")
            }
        } catch (e: Exception) {
            System.err.println("[MockAcpAgent] 处理 ${request.method} 异常: ${e.message}")
            runCatching { respondError(request.id, JsonRpcErrorCodes.INVALID_PARAMS, e.message ?: "invalid params") }
        }
    }

    private fun handleNotification(notification: JsonRpcNotification) {
        when (notification.method) {
            AcpMethods.SESSION_CANCEL -> {
                val params = runCatching {
                    AcpJson.json.decodeFromJsonElement(
                        SessionCancelParams.serializer(),
                        notification.paramsObjectOrNull() ?: JsonObject(emptyMap())
                    )
                }.getOrNull()
                if (params != null) {
                    System.err.println("[MockAcpAgent] 收到 session/cancel: ${params.sessionId}")
                    cancelledSessions.add(params.sessionId)
                    cancelFutures[params.sessionId]?.complete(Unit)
                }
            }
            else -> {
                // 忽略未知通知
            }
        }
    }

    private fun <T> decodeRequestParams(request: JsonRpcRequest, serializer: KSerializer<T>): T {
        val obj = request.paramsObjectOrNull()
            ?: throw IllegalArgumentException("params 必须是 JSON 对象")
        return AcpJson.json.decodeFromJsonElement(serializer, obj)
    }

    /** 在 worker 线程执行 session/prompt，异常时返回 JSON-RPC 错误避免客户端永久等待。 */
    private fun runPromptSafely(request: JsonRpcRequest) {
        try {
            handlePrompt(request)
        } catch (e: Throwable) {
            System.err.println("[MockAcpAgent] prompt 执行异常: ${e.message}")
            runCatching { respondError(request.id, JsonRpcErrorCodes.INTERNAL_ERROR, e.message ?: "prompt failed") }
        }
    }

    /** 核心 prompt 场景实现，按提示词文本中的指令选择行为。 */
    private fun handlePrompt(request: JsonRpcRequest) {
        val params = decodeRequestParams(request, SessionPromptParams.serializer())
        val sessionId = params.sessionId
        val cwd = sessionCwds[sessionId] ?: "."
        val text = params.prompt.filterIsInstance<ContentBlock.Text>().joinToString("\n") { it.text }
        val cancelFuture = CompletableFuture<Unit>()
        cancelFutures[sessionId] = cancelFuture
        try {
            when {
                text.contains("trigger-error") -> {
                    respondError(request.id, JsonRpcErrorCodes.SERVER_ERROR, "mock prompt failure")
                    return
                }
                text.contains("write-file") -> {
                    handleWriteFileScenario(request.id, sessionId, cwd, cancelFuture)
                    return
                }
                text.contains("read-outside") -> {
                    handleReadOutsideScenario(request.id, sessionId, cwd, cancelFuture)
                    return
                }
                text.contains("terminal-check") -> {
                    handleTerminalScenario(request.id, sessionId, cwd, cancelFuture)
                    return
                }
                text.contains("cancel-wait") -> {
                    handleCancelWaitScenario(request.id, sessionId, cancelFuture)
                    return
                }
                text.contains("cancel-plain") -> {
                    handleCancelPlainScenario(request.id, sessionId, cancelFuture)
                    return
                }
                text.contains("elicitation") -> {
                    handleElicitationScenario(request.id, sessionId, cancelFuture)
                    return
                }
            }
            // 默认完整流式场景
            sendUpdate(sessionId, SessionUpdate.AgentThoughtChunk(ContentBlock.Text("thinking about: $text")))
            sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("hello from mock agent: $text")))
            sendUpdate(
                sessionId,
                SessionUpdate.ToolCall(
                    toolCallId = "tool-1",
                    title = "Run echo command",
                    kind = ToolKind.EXECUTE,
                    status = ToolCallStatus.IN_PROGRESS,
                    content = listOf(ContentBlock.Text("准备执行")),
                    locations = listOf(ToolCallLocation(path = Path.of(cwd, "file.txt").toString(), line = 1)),
                    rawInput = buildJsonObject { put("command", "echo hi") }
                )
            )
            val permissionReply = requestPermission(
                sessionId = sessionId,
                toolCallId = "tool-1",
                title = "Run echo command",
                kind = ToolKind.EXECUTE,
                status = ToolCallStatus.IN_PROGRESS,
                cancelFuture = cancelFuture
            )
            if (permissionReply == null) {
                // 等待期间收到 session/cancel
                respondSuccess(request.id, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
                return
            }
            if (permissionReply.error != null) {
                sendUpdate(
                    sessionId,
                    SessionUpdate.AgentMessageChunk(
                        ContentBlock.Text("permission:error:${permissionReply.error!!.code}:${permissionReply.error!!.message}")
                    )
                )
                respondSuccess(request.id, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
                return
            }
            val permissionResponse = AcpJson.json.decodeFromJsonElement(
                SessionRequestPermissionResponse.serializer(),
                permissionReply.result ?: JsonObject(emptyMap())
            )
            val selectedOptionId = when (val outcome = permissionResponse.outcome) {
                is RequestPermissionOutcome.Selected -> outcome.optionId
                RequestPermissionOutcome.Cancelled -> null
            }
            if (selectedOptionId == null) {
                sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("permission:cancelled")))
                respondSuccess(request.id, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
                return
            }
            sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("permission:allowed:$selectedOptionId")))
            if (cancelFuture.isDone || cancelledSessions.contains(sessionId)) {
                respondSuccess(request.id, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
                return
            }

            // 触发 fs/read_text_file 回调：读取工作区内 probe.txt
            val probePath = Path.of(cwd, "probe.txt").toString()
            val readReply = callClientCancelable(
                method = AcpMethods.FS_READ_TEXT_FILE,
                params = AcpJson.encodeToElement(
                    ReadTextFileParams.serializer(),
                    ReadTextFileParams(sessionId = sessionId, path = probePath)
                ),
                cancelFuture = cancelFuture
            )
            if (readReply == null) {
                respondSuccess(request.id, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
                return
            }
            if (readReply.error != null) {
                sendUpdate(
                    sessionId,
                    SessionUpdate.AgentMessageChunk(
                        ContentBlock.Text("file-error:${readReply.error!!.code}:${readReply.error!!.message}")
                    )
                )
            } else {
                val readResponse = AcpJson.json.decodeFromJsonElement(
                    com.aluer.protocol.acp.ReadTextFileResponse.serializer(),
                    readReply.result ?: JsonObject(emptyMap())
                )
                sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("file:${readResponse.content.trim()}")))
            }

            sendUpdate(
                sessionId,
                SessionUpdate.ToolCallUpdate(
                    toolCallId = "tool-1",
                    status = ToolCallStatus.COMPLETED,
                    content = listOf(ContentBlock.Text("工具执行完成")),
                    rawOutput = buildJsonObject { put("exitCode", 0) }
                )
            )
            sendUpdate(
                sessionId,
                SessionUpdate.Plan(
                    entries = listOf(
                        PlanEntry("分析请求", PlanEntryPriority.HIGH, PlanEntryStatus.COMPLETED),
                        PlanEntry("执行计划", PlanEntryPriority.MEDIUM, PlanEntryStatus.IN_PROGRESS)
                    )
                )
            )
            val finalReason = if (cancelFuture.isDone || cancelledSessions.contains(sessionId)) {
                StopReason.CANCELLED
            } else {
                StopReason.END_TURN
            }
            respondSuccess(request.id, SessionPromptResponse.serializer(), SessionPromptResponse(finalReason))
        } finally {
            cancelFutures.remove(sessionId, cancelFuture)
        }
    }

    /**
     * 发起 session/request_permission 请求并等待响应或取消信号。
     *
     * @return 客户端响应；若取消信号先完成或超时则返回 null
     */
    private fun requestPermission(
        sessionId: String,
        toolCallId: String,
        title: String,
        kind: ToolKind,
        status: ToolCallStatus,
        cancelFuture: CompletableFuture<Unit>
    ): JsonRpcResponse? {
        val params = SessionRequestPermissionParams(
            sessionId = sessionId,
            toolCall = AcpToolCallInfo(
                toolCallId = toolCallId,
                title = title,
                kind = kind,
                status = status
            ),
            options = standardPermissionOptions
        )
        return callClientCancelable(
            method = AcpMethods.SESSION_REQUEST_PERMISSION,
            params = AcpJson.encodeToElement(SessionRequestPermissionParams.serializer(), params),
            cancelFuture = cancelFuture
        )
    }

    /**
     * 向客户端发送请求并等待响应，同时监听取消信号。
     *
     * 读取线程收到匹配 id 的响应后完成 future；若 cancelFuture 先完成则放弃等待并移除挂起项。
     */
    private fun callClientCancelable(
        method: String,
        params: JsonElement,
        cancelFuture: CompletableFuture<Unit>,
        timeoutSeconds: Long = 30
    ): JsonRpcResponse? {
        val id = JsonRpcId.StringId("mock-rpc-${outboundCounter.incrementAndGet()}")
        val future = CompletableFuture<JsonRpcMessage>()
        pendingResponses[id] = future
        sendJson(JsonRpcRequest(id = id, method = method, params = params))
        try {
            CompletableFuture.anyOf(future, cancelFuture).get(timeoutSeconds, TimeUnit.SECONDS)
        } catch (e: Exception) {
            pendingResponses.remove(id)
            return null
        }
        if (!future.isDone) {
            pendingResponses.remove(id)
            return null
        }
        return future.getNow(null) as? JsonRpcResponse
    }

    /** 场景：write-file 指令，触发 fs/write_text_file 回调。 */
    private fun handleWriteFileScenario(
        requestId: JsonRpcId,
        sessionId: String,
        cwd: String,
        cancelFuture: CompletableFuture<Unit>
    ) {
        sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("writing file")))
        val target = Path.of(cwd, "out.txt").toString()
        val reply = callClientCancelable(
            method = AcpMethods.FS_WRITE_TEXT_FILE,
            params = AcpJson.encodeToElement(
                WriteTextFileParams.serializer(),
                WriteTextFileParams(sessionId = sessionId, path = target, content = "written-by-agent-你好")
            ),
            cancelFuture = cancelFuture
        )
        val stopReason = when {
            cancelFuture.isDone -> StopReason.CANCELLED
            reply == null -> {
                sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("write-timeout")))
                StopReason.CANCELLED
            }
            reply.error != null -> {
                sendUpdate(
                    sessionId,
                    SessionUpdate.AgentMessageChunk(
                        ContentBlock.Text("write-error:${reply.error!!.code}:${reply.error!!.message}")
                    )
                )
                StopReason.END_TURN
            }
            else -> {
                // 反序列化一次响应，确保客户端返回结构合法
                AcpJson.json.decodeFromJsonElement(
                    WriteTextFileResponse.serializer(),
                    reply.result ?: JsonObject(emptyMap())
                )
                sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("write-ok")))
                StopReason.END_TURN
            }
        }
        respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(stopReason))
    }

    /** 场景：read-outside 指令，触发越界 fs/read_text_file 回调以验证沙箱拒绝。 */
    private fun handleReadOutsideScenario(
        requestId: JsonRpcId,
        sessionId: String,
        cwd: String,
        cancelFuture: CompletableFuture<Unit>
    ) {
        val escaped = Path.of(cwd, "..", "outside.txt").normalize().toString()
        val reply = callClientCancelable(
            method = AcpMethods.FS_READ_TEXT_FILE,
            params = AcpJson.encodeToElement(
                ReadTextFileParams.serializer(),
                ReadTextFileParams(sessionId = sessionId, path = escaped)
            ),
            cancelFuture = cancelFuture
        )
        val message = when {
            cancelFuture.isDone -> "outside-cancelled"
            reply == null -> "outside-timeout"
            reply.error != null -> "outside-error:${reply.error!!.code}"
            else -> {
                val content = AcpJson.json.decodeFromJsonElement(
                    com.aluer.protocol.acp.ReadTextFileResponse.serializer(),
                    reply.result ?: JsonObject(emptyMap())
                ).content
                "outside-content:$content"
            }
        }
        sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text(message)))
        val reason = if (cancelFuture.isDone) StopReason.CANCELLED else StopReason.END_TURN
        respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(reason))
    }

    /** 场景：terminal-check 指令，依次触发 terminal/create、wait_for_exit、output、release 回调。 */
    private fun handleTerminalScenario(
        requestId: JsonRpcId,
        sessionId: String,
        cwd: String,
        cancelFuture: CompletableFuture<Unit>
    ) {
        val createReply = callClientCancelable(
            method = AcpMethods.TERMINAL_CREATE,
            params = AcpJson.encodeToElement(
                TerminalCreateParams.serializer(),
                TerminalCreateParams(
                    sessionId = sessionId,
                    command = "/bin/sh",
                    args = listOf("-c", "printf terminal-ok"),
                    cwd = cwd,
                    env = listOf(AcpEnvVariable("MOCK_ENV", "1"))
                )
            ),
            cancelFuture = cancelFuture
        )
        val outcome = buildString {
            val createResponse = createReply?.result?.let {
                runCatching {
                    AcpJson.json.decodeFromJsonElement(TerminalCreateResponse.serializer(), it)
                }.getOrNull()
            }
            if (createReply?.error != null) {
                append("terminal-error:create:${createReply.error!!.code}")
                return@buildString
            }
            if (createResponse == null) {
                append("terminal-error:create:null")
                return@buildString
            }
            val terminalId = createResponse.terminalId
            val waitReply = callClientCancelable(
                method = AcpMethods.TERMINAL_WAIT_FOR_EXIT,
                params = AcpJson.encodeToElement(
                    TerminalWaitForExitParams.serializer(),
                    TerminalWaitForExitParams(sessionId = sessionId, terminalId = terminalId)
                ),
                cancelFuture = cancelFuture
            )
            val waitResponse = waitReply?.result?.let {
                runCatching {
                    AcpJson.json.decodeFromJsonElement(TerminalWaitForExitResponse.serializer(), it)
                }.getOrNull()
            }
            val outputReply = callClientCancelable(
                method = AcpMethods.TERMINAL_OUTPUT,
                params = AcpJson.encodeToElement(
                    TerminalOutputParams.serializer(),
                    TerminalOutputParams(sessionId = sessionId, terminalId = terminalId)
                ),
                cancelFuture = cancelFuture
            )
            val outputResponse = outputReply?.result?.let {
                runCatching {
                    AcpJson.json.decodeFromJsonElement(TerminalOutputResponse.serializer(), it)
                }.getOrNull()
            }
            val releaseReply = callClientCancelable(
                method = AcpMethods.TERMINAL_RELEASE,
                params = AcpJson.encodeToElement(
                    TerminalReleaseParams.serializer(),
                    TerminalReleaseParams(sessionId = sessionId, terminalId = terminalId)
                ),
                cancelFuture = cancelFuture
            )
            append("terminal-out:")
            append(outputResponse?.output?.trim() ?: "")
            append(":exit=")
            append(waitResponse?.resolvedExitStatus()?.exitCode)
            append(":released=")
            append(releaseReply?.error == null)
        }
        sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text(outcome)))
        val reason = if (cancelFuture.isDone) StopReason.CANCELLED else StopReason.END_TURN
        respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(reason))
    }

    /** 场景：cancel-wait 指令，发送权限请求后等待外部审批或 session/cancel。 */
    private fun handleCancelWaitScenario(
        requestId: JsonRpcId,
        sessionId: String,
        cancelFuture: CompletableFuture<Unit>
    ) {
        sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("waiting for permission")))
        val reply = requestPermission(
            sessionId = sessionId,
            toolCallId = "cancel-tool",
            title = "Dangerous command",
            kind = ToolKind.EXECUTE,
            status = ToolCallStatus.IN_PROGRESS,
            cancelFuture = cancelFuture
        )
        if (reply == null) {
            // 收到取消信号，权限响应尚未回来
            respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
            return
        }
        if (reply.error != null) {
            sendUpdate(
                sessionId,
                SessionUpdate.AgentMessageChunk(
                    ContentBlock.Text("permission:error:${reply.error!!.code}:${reply.error!!.message}")
                )
            )
            respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
            return
        }
        val permissionResponse = AcpJson.json.decodeFromJsonElement(
            SessionRequestPermissionResponse.serializer(),
            reply.result ?: JsonObject(emptyMap())
        )
        val reason = when (val outcome = permissionResponse.outcome) {
            is RequestPermissionOutcome.Selected -> {
                sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("permission:allowed:${outcome.optionId}")))
                if (cancelFuture.isDone) StopReason.CANCELLED else StopReason.END_TURN
            }
            RequestPermissionOutcome.Cancelled -> {
                sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("permission:cancelled")))
                StopReason.CANCELLED
            }
        }
        respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(reason))
    }

    /** 场景：cancel-plain 指令，不发起权限请求，仅等待 session/cancel 通知后结束为 cancelled。 */
    private fun handleCancelPlainScenario(
        requestId: JsonRpcId,
        sessionId: String,
        cancelFuture: CompletableFuture<Unit>
    ) {
        sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("waiting for cancel")))
        val cancelled = try {
            cancelFuture.get(20, TimeUnit.SECONDS)
            true
        } catch (e: Exception) {
            false
        }
        if (cancelled) {
            sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text("received-session-cancel")))
            respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.CANCELLED))
        } else {
            respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(StopReason.END_TURN))
        }
    }

    /** 场景：elicitation 指令，触发客户端尚未支持的 elicitation/create 回调。 */
    private fun handleElicitationScenario(
        requestId: JsonRpcId,
        sessionId: String,
        cancelFuture: CompletableFuture<Unit>
    ) {
        val reply = callClientCancelable(
            method = AcpMethods.ELICITATION_CREATE,
            params = AcpJson.encodeToElement(
                com.aluer.protocol.acp.ElicitationCreateParams.serializer(),
                com.aluer.protocol.acp.ElicitationCreateParams(
                    sessionId = sessionId,
                    message = "Please provide input",
                    requestedSchema = buildJsonObject { put("type", "object") }
                )
            ),
            cancelFuture = cancelFuture
        )
        val message = when {
            cancelFuture.isDone -> "elicitation-cancelled"
            reply == null -> "elicitation-timeout"
            reply.error != null -> "elicitation-error:${reply.error!!.code}"
            else -> "elicitation-ok"
        }
        sendUpdate(sessionId, SessionUpdate.AgentMessageChunk(ContentBlock.Text(message)))
        val reason = if (cancelFuture.isDone) StopReason.CANCELLED else StopReason.END_TURN
        respondSuccess(requestId, SessionPromptResponse.serializer(), SessionPromptResponse(reason))
    }
}
