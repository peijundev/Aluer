package com.aluer.acp

import com.aluer.protocol.acp.AcpToolCallInfo
import com.aluer.protocol.acp.PermissionOption
import com.aluer.protocol.acp.PermissionOptionKind
import com.aluer.protocol.acp.RequestPermissionOutcome
import com.aluer.protocol.acp.SessionRequestPermissionParams
import com.aluer.protocol.acp.ToolCallStatus
import com.aluer.protocol.acp.ToolKind
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * DefaultPermissionHandler 测试：覆盖 AUTO_ALLOW/AUTO_DENY 自动选择、allow/deny 规则优先级、
 * ASK 模式下挂起与外部 resolve / resolveCancelled / cancelAll，以及 onPending 回调重入安全。
 */
class PermissionHandlerTest {

    private val allowOnce = PermissionOption("allow-once", "Allow once", PermissionOptionKind.ALLOW_ONCE)
    private val allowAlways = PermissionOption("allow-always", "Allow always", PermissionOptionKind.ALLOW_ALWAYS)
    private val rejectOnce = PermissionOption("reject-once", "Reject once", PermissionOptionKind.REJECT_ONCE)
    private val rejectAlways = PermissionOption("reject-always", "Reject always", PermissionOptionKind.REJECT_ALWAYS)

    private fun params(
        sessionId: String = "s1",
        toolCallId: String = "t1",
        kind: ToolKind = ToolKind.EXECUTE,
        title: String = "Run command",
        options: List<PermissionOption> = listOf(allowOnce, allowAlways, rejectOnce, rejectAlways)
    ) = SessionRequestPermissionParams(
        sessionId = sessionId,
        toolCall = AcpToolCallInfo(
            toolCallId = toolCallId,
            title = title,
            kind = kind,
            status = ToolCallStatus.IN_PROGRESS
        ),
        options = options
    )

    @Test
    fun `auto allow prefers allow once and falls back to allow always`() = runBlocking {
        val allowAll = DefaultPermissionHandler(PermissionMode.AUTO_ALLOW)
        assertEquals(
            RequestPermissionOutcome.Selected("allow-once"),
            allowAll.requestPermission(params()).outcome
        )
        val fallback = DefaultPermissionHandler(PermissionMode.AUTO_ALLOW)
        assertEquals(
            RequestPermissionOutcome.Selected("allow-always"),
            fallback.requestPermission(params(options = listOf(allowAlways, rejectOnce))).outcome
        )
        // 没有任何允许选项时不能误选拒绝项，返回 cancelled
        assertEquals(
            RequestPermissionOutcome.Cancelled,
            fallback.requestPermission(params(options = listOf(rejectOnce))).outcome
        )
        assertTrue(allowAll.pending.value.isEmpty())
    }

    @Test
    fun `auto deny prefers reject once and falls back to reject always`() = runBlocking {
        val denyAll = DefaultPermissionHandler(PermissionMode.AUTO_DENY)
        assertEquals(
            RequestPermissionOutcome.Selected("reject-once"),
            denyAll.requestPermission(params()).outcome
        )
        assertEquals(
            RequestPermissionOutcome.Selected("reject-always"),
            denyAll.requestPermission(params(options = listOf(allowOnce, rejectAlways))).outcome
        )
        assertEquals(
            RequestPermissionOutcome.Cancelled,
            denyAll.requestPermission(params(options = listOf(allowOnce))).outcome
        )
    }

    @Test
    fun `deny rules override allow rules and auto allow mode`() = runBlocking {
        val handler = DefaultPermissionHandler(
            mode = PermissionMode.AUTO_ALLOW,
            allowRules = listOf(PermissionRule(toolKinds = setOf(ToolKind.EXECUTE))),
            denyRules = listOf(PermissionRule(titleContains = "danger"))
        )
        // 标题命中 deny 规则：即使模式为 AUTO_ALLOW 也拒绝
        assertEquals(
            RequestPermissionOutcome.Selected("reject-once"),
            handler.requestPermission(params(title = "Dangerous rm -rf")).outcome
        )
        // 未命中 deny 但命中 allow 规则（也命中 AUTO_ALLOW）
        assertEquals(
            RequestPermissionOutcome.Selected("allow-once"),
            handler.requestPermission(params(title = "Safe echo")).outcome
        )
    }

    @Test
    fun `allow rules override auto deny mode and apply to empty rule`() = runBlocking {
        val handler = DefaultPermissionHandler(
            mode = PermissionMode.AUTO_DENY,
            allowRules = listOf(PermissionRule(toolKinds = setOf(ToolKind.READ)))
        )
        assertEquals(
            RequestPermissionOutcome.Selected("allow-once"),
            handler.requestPermission(params(kind = ToolKind.READ, title = "Read file")).outcome
        )
        assertEquals(
            RequestPermissionOutcome.Selected("reject-once"),
            handler.requestPermission(params(kind = ToolKind.EDIT, title = "Edit file")).outcome
        )
        val anyRule = DefaultPermissionHandler(mode = PermissionMode.ASK, allowRules = listOf(PermissionRule()))
        assertEquals(
            RequestPermissionOutcome.Selected("allow-once"),
            anyRule.requestPermission(params(kind = ToolKind.OTHER, title = "Anything")).outcome
        )
        val idRule = DefaultPermissionHandler(
            mode = PermissionMode.ASK,
            denyRules = listOf(PermissionRule(toolCallId = "danger-1"))
        )
        assertEquals(
            RequestPermissionOutcome.Selected("reject-once"),
            idRule.requestPermission(params(toolCallId = "danger-1")).outcome
        )
    }

    @Test
    fun `ask mode suspends until external resolve selects option`() = runBlocking {
        val handler = DefaultPermissionHandler(PermissionMode.ASK)
        val deferred = async { handler.requestPermission(params()) }
        val pending = withTimeout(2_000) {
            handler.pending.filter { it.isNotEmpty() }.first()
        }.single()
        assertEquals("s1", pending.sessionId)
        assertEquals("t1", pending.toolCall?.toolCallId)
        assertEquals(4, pending.options.size)
        assertTrue(pending.createdAt > 0)

        assertFalse(handler.resolve(pending.requestId, "not-an-option"))
        assertEquals(1, handler.pending.value.size)
        assertTrue(handler.resolve(pending.requestId, "allow-always"))
        val response = withTimeout(2_000) { deferred.await() }
        assertEquals(RequestPermissionOutcome.Selected("allow-always"), response.outcome)
        assertTrue(handler.pending.value.isEmpty())
        assertFalse(handler.resolve(pending.requestId, "allow-once"), "已完成请求不可重复 resolve")
        assertFalse(handler.resolveCancelled(pending.requestId))
    }

    @Test
    fun `external resolveCancelled returns cancelled outcome`() = runBlocking {
        val handler = DefaultPermissionHandler(PermissionMode.ASK)
        val deferred = async { handler.requestPermission(params()) }
        val pending = withTimeout(2_000) {
            handler.pending.filter { it.isNotEmpty() }.first()
        }.single()
        assertTrue(handler.resolveCancelled(pending.requestId))
        val response = withTimeout(2_000) { deferred.await() }
        assertEquals(RequestPermissionOutcome.Cancelled, response.outcome)
        assertTrue(handler.pending.value.isEmpty())
    }

    @Test
    fun `cancelAll filters by session and cancels matching requests`() = runBlocking {
        val handler = DefaultPermissionHandler(PermissionMode.ASK)
        val first = async { handler.requestPermission(params(sessionId = "s1", toolCallId = "t1")) }
        val second = async { handler.requestPermission(params(sessionId = "s1", toolCallId = "t2")) }
        val third = async { handler.requestPermission(params(sessionId = "s2", toolCallId = "t3")) }
        withTimeout(2_000) {
            handler.pending.filter { it.size == 3 }.first()
        }
        assertEquals(2, handler.cancelAll("s1"))
        assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(2_000) { first.await() }.outcome)
        assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(2_000) { second.await() }.outcome)
        val remaining = handler.pending.value.single()
        assertEquals("s2", remaining.sessionId)
        assertEquals(0, handler.cancelAll("s1"))
        assertEquals(1, handler.cancelAll())
        assertEquals(RequestPermissionOutcome.Cancelled, withTimeout(2_000) { third.await() }.outcome)
        assertTrue(handler.pending.value.isEmpty())
    }

    @Test
    fun `onPending callback can resolve synchronously without deadlock`() = runBlocking {
        lateinit var handler: DefaultPermissionHandler
        var callbackInvoked = false
        var resolveResult = false
        handler = DefaultPermissionHandler(
            mode = PermissionMode.ASK,
            onPending = { request ->
                callbackInvoked = true
                assertEquals(1, handler.pending.value.size)
                resolveResult = handler.resolve(request.requestId, "allow-once")
            }
        )
        val response = withTimeout(2_000) { handler.requestPermission(params()) }
        assertTrue(callbackInvoked)
        assertTrue(resolveResult)
        assertEquals(RequestPermissionOutcome.Selected("allow-once"), response.outcome)
        assertTrue(handler.pending.value.isEmpty())
    }

    @Test
    fun `onPending callback failure cleans up pending request and cancels`() = runBlocking {
        val handler = DefaultPermissionHandler(
            mode = PermissionMode.ASK,
            onPending = { throw IllegalStateException("UI 不可用") }
        )
        val response = withTimeout(2_000) { handler.requestPermission(params()) }
        assertEquals(RequestPermissionOutcome.Cancelled, response.outcome)
        assertTrue(handler.pending.value.isEmpty())
    }
}
