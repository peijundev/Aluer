package com.aluer.acp

import com.aluer.protocol.acp.ACP_PROTOCOL_VERSION
import com.aluer.protocol.acp.AcpJson
import com.aluer.protocol.acp.ContentBlock
import com.aluer.protocol.acp.JsonRpcErrorCodes
import com.aluer.protocol.acp.JsonRpcException
import com.aluer.protocol.acp.SessionLoadParams
import com.aluer.protocol.acp.SessionNewParams
import com.aluer.protocol.acp.SessionUpdate
import com.aluer.protocol.acp.StopReason
import com.aluer.protocol.acp.ToolCallStatus
import com.aluer.protocol.acp.ToolKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

/**
 * AcpClient 端到端集成测试：通过真实 MockAcpAgent 子进程验证协议握手、会话、流式事件、
 * 权限自动/人工审批、取消流程、沙箱 fs 回调、终端回调与不支持方法的错误响应。
 */
class AcpClientIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var workspace: Path

    @BeforeEach
    fun setUp() {
        workspace = Files.createDirectory(tempDir.resolve("workspace"))
        Files.writeString(workspace.resolve("probe.txt"), "probe-content-123")
    }

    private suspend fun cleanup(client: AcpClient, manager: AcpProcessManager) {
        try {
            client.closeGracefully()
        } catch (_: Throwable) {
            // 忽略清理异常，避免掩盖测试失败原因
        }
        try {
            manager.stop()
        } catch (_: Throwable) {
            // 忽略清理异常
        }
    }

    private fun extractTexts(updates: List<SessionUpdate>): List<String> = updates.mapNotNull { update ->
        (update as? SessionUpdate.AgentMessageChunk)?.let { chunk ->
            (chunk.content as? ContentBlock.Text)?.text
        }
    }

    @Test
    fun `initialize handshake parses agent capabilities and authenticate works`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val (client, manager) = createMockClient(
            workspace,
            permissionHandler = DefaultPermissionHandler(PermissionMode.AUTO_ALLOW),
            config = AcpClientConfig(log = { logs.add(it) })
        )
        try {
            val result = client.initialize()
            assertEquals(ACP_PROTOCOL_VERSION, result.protocolVersion)
            assertEquals(ACP_PROTOCOL_VERSION, client.protocolVersion)
            assertEquals("mock-acp-agent", result.agentInfo?.name)
            assertEquals("Mock ACP Agent", result.agentInfo?.title)
            assertEquals("1.0.0", result.agentInfo?.version)
            assertEquals("mock-acp-agent", client.agentInfo?.name)
            val caps = client.agentCapabilities
            assertNotNull(caps)
            assertTrue(caps!!.loadSession)
            assertTrue(caps.promptCapabilities!!.image)
            assertTrue(caps.promptCapabilities!!.embeddedContext)
            assertFalse(caps.promptCapabilities!!.audio)
            assertTrue(caps.mcpCapabilities!!.http)
            assertFalse(caps.mcpCapabilities!!.sse)
            assertEquals(true, caps.sessionCapabilities!!.close!!.supported)
            assertEquals(true, caps.sessionCapabilities!!.list!!.supported)
            assertEquals(false, caps.sessionCapabilities!!.resume!!.supported)
            assertEquals(1, client.authMethods.size)
            assertEquals("mock-auth", client.authMethods[0].id)
            // 重复 initialize 应幂等返回缓存结果，不再重新握手
            assertEquals(result, client.initialize())

            val auth = client.authenticate("mock-auth")
            assertNotNull(auth)
            val authError = runCatching { client.authenticate("bad-method") }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, authError)
            assertEquals(JsonRpcErrorCodes.SERVER_ERROR, (authError as JsonRpcException).code)
            assertTrue(logs.any { it.contains("initialize 成功") })
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `initialize rejects incompatible protocol version`() = runBlocking {
        val (client, manager) = createMockClient(workspace, extraArgs = listOf("--protocol-version=2"))
        try {
            val error = runCatching { client.initialize() }.exceptionOrNull()
            assertInstanceOf(AcpProtocolException::class.java, error)
            assertTrue(error!!.message!!.contains("2"), "错误信息应包含 Agent 返回的版本号: ${error.message}")
            assertEquals(0, client.protocolVersion)
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `protocol methods require initialize first and session cwd must be absolute`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            val beforeInit = runCatching { client.newSession(workspace) }.exceptionOrNull()
            assertInstanceOf(AcpProtocolException::class.java, beforeInit)
            assertTrue(beforeInit!!.message!!.contains("initialize"))
            client.initialize()
            val relativeError = runCatching {
                client.newSession(SessionNewParams(cwd = "relative/path", mcpServers = emptyList()))
            }.exceptionOrNull()
            assertInstanceOf(AcpProtocolException::class.java, relativeError)
            assertTrue(relativeError!!.message!!.contains("绝对路径"))
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `prompt streams updates via callback and session flow then returns end turn`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            assertTrue(sessionId.startsWith("mock-session-"))
            assertEquals(1, client.knownSessionCount())

            val subscribed = CompletableDeferred<Unit>()
            val flowDeferred = async(Dispatchers.Default) {
                client.sessionEvents(sessionId)
                    .onSubscription { subscribed.complete(Unit) }
                    .take(7)
                    .toList()
            }
            withTimeout(5_000) { subscribed.await() }

            val callbackUpdates = CopyOnWriteArrayList<SessionUpdate>()
            val stopReason = withTimeout(10_000) {
                client.prompt(
                    sessionId = sessionId,
                    prompt = listOf(ContentBlock.Text("hello mock")),
                    onUpdate = { update -> callbackUpdates.add(update) }
                )
            }
            val flowEvents = withTimeout(5_000) { flowDeferred.await() }

            assertEquals(StopReason.END_TURN, stopReason)
            assertEquals(7, callbackUpdates.size, "回调应收到 7 条 session/update")
            assertEquals(7, flowEvents.size, "Flow 应收到 7 条映射后事件")
            assertTrue(flowEvents.all { it.sessionId == sessionId })

            assertTrue(callbackUpdates[0] is SessionUpdate.AgentThoughtChunk)
            assertEquals(
                "thinking about: hello mock",
                (callbackUpdates[0] as SessionUpdate.AgentThoughtChunk).content.let { (it as ContentBlock.Text).text }
            )
            assertTrue(callbackUpdates[1] is SessionUpdate.AgentMessageChunk)
            assertEquals("hello from mock agent: hello mock", (callbackUpdates[1] as SessionUpdate.AgentMessageChunk).content.let { (it as ContentBlock.Text).text })

            val toolCall = callbackUpdates[2] as SessionUpdate.ToolCall
            assertEquals("tool-1", toolCall.toolCallId)
            assertEquals("Run echo command", toolCall.title)
            assertEquals(ToolKind.EXECUTE, toolCall.kind)
            assertEquals(ToolCallStatus.IN_PROGRESS, toolCall.status)
            assertEquals("echo hi", toolCall.rawInput!!.jsonObject["command"]!!.jsonPrimitive.content)
            assertEquals(1L, toolCall.locations.single().line)

            assertEquals("permission:allowed:allow-once", (callbackUpdates[3] as SessionUpdate.AgentMessageChunk).content.let { (it as ContentBlock.Text).text })
            assertEquals("file:probe-content-123", (callbackUpdates[4] as SessionUpdate.AgentMessageChunk).content.let { (it as ContentBlock.Text).text })

            val toolUpdate = callbackUpdates[5] as SessionUpdate.ToolCallUpdate
            assertEquals("tool-1", toolUpdate.toolCallId)
            assertEquals(ToolCallStatus.COMPLETED, toolUpdate.status)
            assertEquals("工具执行完成", (toolUpdate.content!!.single() as ContentBlock.Text).text)
            assertEquals(0, toolUpdate.rawOutput!!.jsonObject["exitCode"]!!.jsonPrimitive.content.toInt())

            val plan = callbackUpdates[6] as SessionUpdate.Plan
            assertEquals(2, plan.entries.size)
            assertEquals("分析请求", plan.entries[0].content)
            assertEquals("completed", plan.entries[0].status.value)
            assertEquals("in_progress", plan.entries[1].status.value)

            // 映射后的内部事件类型与协议更新一一对应
            assertTrue(flowEvents[0] is AcpEvent.ThoughtChunk)
            val started = flowEvents[2] as AcpEvent.ToolCallStarted
            assertEquals(ToolKind.EXECUTE, started.kind)
            assertEquals(ToolCallStatus.IN_PROGRESS, started.status)
            val updated = flowEvents[5] as AcpEvent.ToolCallUpdated
            assertEquals(ToolCallStatus.COMPLETED, updated.status)
            val planEvent = flowEvents[6] as AcpEvent.PlanUpdated
            assertEquals(2, planEvent.entries.size)
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `external approval resolves pending permission and prompt finishes`() = runBlocking {
        val handler = DefaultPermissionHandler(PermissionMode.ASK)
        val (client, manager) = createMockClient(workspace, permissionHandler = handler)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val updates = CopyOnWriteArrayList<SessionUpdate>()
            val promptDeferred = async(Dispatchers.Default) {
                client.prompt(
                    sessionId = sessionId,
                    prompt = listOf(ContentBlock.Text("needs approval")),
                    onUpdate = { update -> updates.add(update) }
                )
            }
            val pendingList = withTimeout(5_000) {
                client.pendingPermissions.filter { it.isNotEmpty() }.first()
            }
            assertEquals(1, pendingList.size)
            val pending = pendingList.single()
            assertEquals(sessionId, pending.sessionId)
            assertEquals("tool-1", pending.toolCall?.toolCallId)
            assertEquals(ToolKind.EXECUTE, pending.toolCall?.kind)
            assertEquals(
                listOf("allow-once", "allow-always", "reject-once", "reject-always"),
                pending.options.map { it.optionId }
            )
            // 非法 optionId 不应完成挂起请求
            assertFalse(client.resolvePermission(pending.requestId, "not-a-real-option"))
            assertEquals(1, client.pendingPermissions.value.size)
            // 合法选项触发 Agent 继续执行
            assertTrue(client.resolvePermission(pending.requestId, "allow-once"))
            assertTrue(withTimeout(5_000) { client.pendingPermissions.filter { it.isEmpty() }.first() }.isEmpty())
            assertEquals(StopReason.END_TURN, withTimeout(10_000) { promptDeferred.await() })
            assertTrue(extractTexts(updates).contains("permission:allowed:allow-once"))
            assertTrue(extractTexts(updates).contains("file:probe-content-123"))
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `cancel session cancels pending permission and returns cancelled stop reason`() = runBlocking {
        val handler = DefaultPermissionHandler(PermissionMode.ASK)
        val (client, manager) = createMockClient(workspace, permissionHandler = handler)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val updates = CopyOnWriteArrayList<SessionUpdate>()
            val promptDeferred = async(Dispatchers.Default) {
                client.prompt(
                    sessionId = sessionId,
                    prompt = listOf(ContentBlock.Text("cancel-wait")),
                    onUpdate = { update -> updates.add(update) }
                )
            }
            val pending = withTimeout(5_000) {
                client.pendingPermissions.filter { it.isNotEmpty() }.first()
            }.single()
            assertEquals("cancel-tool", pending.toolCall?.toolCallId)

            client.cancelSession(sessionId)
            val stopReason = withTimeout(10_000) { promptDeferred.await() }
            assertEquals(StopReason.CANCELLED, stopReason)
            assertTrue(client.pendingPermissions.value.isEmpty())
            val texts = extractTexts(updates)
            assertTrue(texts.contains("waiting for permission"), "更新: $texts")
            assertTrue(texts.contains("permission:cancelled"), "挂起的权限请求应返回 cancelled，实际: $texts")
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `session cancel notification alone stops prompt with cancelled`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val updates = CopyOnWriteArrayList<SessionUpdate>()
            val promptDeferred = async(Dispatchers.Default) {
                client.prompt(
                    sessionId = sessionId,
                    prompt = listOf(ContentBlock.Text("cancel-plain")),
                    onUpdate = { update -> updates.add(update) }
                )
            }
            // 等待 Agent 已进入等待状态（收到首条 waiting 更新）后再取消
            val waiting = CompletableDeferred<Unit>()
            val watcher = async(Dispatchers.Default) {
                while (true) {
                    if (extractTexts(updates.toList()).contains("waiting for cancel")) {
                        waiting.complete(Unit)
                        break
                    }
                    kotlinx.coroutines.delay(10)
                }
            }
            withTimeout(5_000) { waiting.await() }
            watcher.cancel()
            client.cancelSession(sessionId)
            assertEquals(StopReason.CANCELLED, withTimeout(10_000) { promptDeferred.await() })
            assertTrue(extractTexts(updates.toList()).contains("received-session-cancel"))
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `load session restores session and can continue prompting`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val loaded = client.loadSession(
                SessionLoadParams(sessionId = "existing-session", cwd = workspace.toString(), mcpServers = emptyList())
            )
            assertEquals("existing-session", loaded.sessionId)
            assertEquals(1, client.knownSessionCount())
            val result = withTimeout(10_000) {
                client.promptWithResult("existing-session", listOf(ContentBlock.Text("write-file")))
            }
            assertEquals(StopReason.END_TURN, result.stopReason)
            assertEquals("written-by-agent-你好", Files.readString(workspace.resolve("out.txt")))
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `prompt error response surfaces JsonRpcException`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val error = runCatching {
                client.prompt(sessionId, listOf(ContentBlock.Text("trigger-error")))
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcException::class.java, error)
            assertEquals(JsonRpcErrorCodes.SERVER_ERROR, (error as JsonRpcException).code)
            assertEquals("mock prompt failure", error.message)
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `fs write callback writes inside workspace and reports success`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val result = withTimeout(10_000) {
                client.promptWithResult(sessionId, listOf(ContentBlock.Text("write-file")))
            }
            assertEquals(StopReason.END_TURN, result.stopReason)
            val target = workspace.resolve("out.txt")
            assertTrue(Files.exists(target), "fs/write_text_file 应在工作区写入文件")
            assertEquals("written-by-agent-你好", Files.readString(target))
            val texts = result.events.filterIsInstance<AcpEvent.MessageChunk>()
                .mapNotNull { (it.content as? ContentBlock.Text)?.text }
            assertTrue(texts.contains("write-ok"), "事件: $texts")
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `fs read callback rejects path traversal outside workspace`() = runBlocking {
        Files.writeString(tempDir.resolve("outside.txt"), "TOP_SECRET_OUTSIDE")
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val result = withTimeout(10_000) {
                client.promptWithResult(sessionId, listOf(ContentBlock.Text("read-outside")))
            }
            assertEquals(StopReason.END_TURN, result.stopReason)
            val texts = result.events.filterIsInstance<AcpEvent.MessageChunk>()
                .mapNotNull { (it.content as? ContentBlock.Text)?.text }
            assertTrue(
                texts.contains("outside-error:${JsonRpcErrorCodes.FS_ACCESS_DENIED}"),
                "应返回 FS_ACCESS_DENIED 沙箱拒绝，实际: $texts"
            )
            assertTrue(texts.none { it.contains("TOP_SECRET_OUTSIDE") }, "绝不能泄露工作区外内容")
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `terminal callbacks create wait output and release end to end`() = runBlocking {
        val (client, manager) = createMockClient(workspace)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val result = withTimeout(15_000) {
                client.promptWithResult(sessionId, listOf(ContentBlock.Text("terminal-check")))
            }
            assertEquals(StopReason.END_TURN, result.stopReason)
            val texts = result.events.filterIsInstance<AcpEvent.MessageChunk>()
                .mapNotNull { (it.content as? ContentBlock.Text)?.text }
            assertTrue(texts.contains("terminal-out:terminal-ok:exit=0:released=true"), "终端事件: $texts")
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `elicitation create returns unsupported error and logs attempt`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val (client, manager) = createMockClient(
            workspace,
            config = AcpClientConfig(log = { logs.add(it) })
        )
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val result = withTimeout(10_000) {
                client.promptWithResult(sessionId, listOf(ContentBlock.Text("elicitation")))
            }
            assertEquals(StopReason.END_TURN, result.stopReason)
            val texts = result.events.filterIsInstance<AcpEvent.MessageChunk>()
                .mapNotNull { (it.content as? ContentBlock.Text)?.text }
            assertTrue(
                texts.contains("elicitation-error:${JsonRpcErrorCodes.UNSUPPORTED}"),
                "应返回 UNSUPPORTED 错误，实际: $texts"
            )
            assertTrue(logs.any { it.contains("elicitation/create") }, "应记录 elicitation 拒绝日志: $logs")
        } finally {
            cleanup(client, manager)
        }
    }

    @Test
    fun `prompt timeout cancels pending permission and throws JsonRpcTimeoutException`() = runBlocking {
        val handler = DefaultPermissionHandler(PermissionMode.ASK)
        val config = AcpClientConfig(promptTimeout = 250.milliseconds, log = {})
        val (client, manager) = createMockClient(workspace, permissionHandler = handler, config = config)
        try {
            client.initialize()
            val sessionId = client.newSession(workspace)
            val error = runCatching {
                client.prompt(sessionId, listOf(ContentBlock.Text("cancel-wait")))
            }.exceptionOrNull()
            assertInstanceOf(JsonRpcTimeoutException::class.java, error)
            assertEquals("session/prompt", (error as JsonRpcTimeoutException).method)
            // 超时后应自动取消挂起权限请求并通知 Agent
            assertTrue(client.pendingPermissions.value.isEmpty())
        } finally {
            cleanup(client, manager)
        }
    }
}
