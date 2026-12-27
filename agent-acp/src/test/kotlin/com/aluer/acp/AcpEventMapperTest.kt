package com.aluer.acp

import com.aluer.protocol.acp.AvailableCommand
import com.aluer.protocol.acp.AvailableCommandInput
import com.aluer.protocol.acp.ConfigOption
import com.aluer.protocol.acp.ContentBlock
import com.aluer.protocol.acp.PlanEntry
import com.aluer.protocol.acp.PlanEntryPriority
import com.aluer.protocol.acp.PlanEntryStatus
import com.aluer.protocol.acp.SessionUpdate
import com.aluer.protocol.acp.SessionUpdateParams
import com.aluer.protocol.acp.ToolCallLocation
import com.aluer.protocol.acp.ToolCallStatus
import com.aluer.protocol.acp.ToolKind
import com.aluer.protocol.acp.UsageCost
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * AcpEventMapper 单元测试：验证 session/update 每个协议变体都映射为对应的内部事件，
 * 字段完整保留，未知变体透传为 UnknownUpdate。
 */
class AcpEventMapperTest {

    private val mapper = AcpEventMapper()

    @Test
    fun `maps chunk variants to message thought and user events`() {
        val message = mapper.map("s1", SessionUpdate.AgentMessageChunk(ContentBlock.Text("hi")))
        assertEquals(1, message.size)
        assertEquals("s1", message[0].sessionId)
        assertEquals("hi", ((message[0] as AcpEvent.MessageChunk).content as ContentBlock.Text).text)

        val thought = mapper.map("s1", SessionUpdate.AgentThoughtChunk(ContentBlock.Text("hmm")))
        assertInstanceOf(AcpEvent.ThoughtChunk::class.java, thought.single())

        val user = mapper.map("s1", SessionUpdate.UserMessageChunk(ContentBlock.Text("u")))
        assertInstanceOf(AcpEvent.UserMessageChunk::class.java, user.single())
    }

    @Test
    fun `maps tool call and tool call update preserving fields`() {
        val rawInput = buildJsonObject { put("command", "ls") }
        val started = mapper.map(
            "s1",
            SessionUpdate.ToolCall(
                toolCallId = "t1",
                title = "List files",
                kind = ToolKind.EXECUTE,
                status = ToolCallStatus.IN_PROGRESS,
                content = listOf(ContentBlock.Text("running")),
                locations = listOf(ToolCallLocation("a.txt", 3)),
                rawInput = rawInput,
                rawOutput = null
            )
        ).single() as AcpEvent.ToolCallStarted
        assertEquals("s1", started.sessionId)
        assertEquals("t1", started.toolCallId)
        assertEquals("List files", started.title)
        assertEquals(ToolKind.EXECUTE, started.kind)
        assertEquals(ToolCallStatus.IN_PROGRESS, started.status)
        assertEquals(1, started.content.size)
        assertEquals(3L, started.locations.single().line)
        assertEquals(rawInput, started.rawInput)
        assertNull(started.rawOutput)

        val updated = mapper.map(
            "s1",
            SessionUpdate.ToolCallUpdate(
                toolCallId = "t1",
                status = ToolCallStatus.COMPLETED,
                content = null,
                locations = null
            )
        ).single() as AcpEvent.ToolCallUpdated
        assertEquals("t1", updated.toolCallId)
        assertEquals(ToolCallStatus.COMPLETED, updated.status)
        assertNull(updated.content)
        assertNull(updated.locations)
        assertNull(updated.title)
    }

    @Test
    fun `maps plan commands mode config usage and unknown updates`() {
        val plan = mapper.map(
            "s1",
            SessionUpdate.Plan(listOf(PlanEntry("step", PlanEntryPriority.HIGH, PlanEntryStatus.IN_PROGRESS)))
        ).single() as AcpEvent.PlanUpdated
        assertEquals("step", plan.entries.single().content)
        assertEquals(PlanEntryPriority.HIGH, plan.entries.single().priority)

        val commands = mapper.map(
            "s1",
            SessionUpdate.AvailableCommandsUpdate(
                listOf(AvailableCommand("help", "Show help", AvailableCommandInput("topic")))
            )
        ).single() as AcpEvent.AvailableCommandsUpdated
        assertEquals("help", commands.commands.single().name)
        assertEquals("topic", commands.commands.single().input?.hint)

        val mode = mapper.map("s1", SessionUpdate.CurrentModeUpdate("plan")).single() as AcpEvent.ModeUpdated
        assertEquals("plan", mode.modeId)

        val config = mapper.map(
            "s1",
            SessionUpdate.ConfigOptionUpdate(listOf(ConfigOption(id = "model", currentValue = JsonPrimitive("fast"))))
        ).single() as AcpEvent.ConfigOptionsUpdated
        assertEquals("model", config.configOptions.single().id)

        val usage = mapper.map(
            "s1",
            SessionUpdate.UsageUpdate(used = 10, size = 100, cost = UsageCost(0.5, "USD"))
        ).single() as AcpEvent.UsageUpdated
        assertEquals(10, usage.used)
        assertEquals(100, usage.size)
        assertEquals("USD", usage.cost?.currency)

        val unknownUpdate = SessionUpdate.Unknown("new_variant", buildJsonObject { put("k", "v") })
        val unknown = mapper.map("s2", unknownUpdate).single() as AcpEvent.UnknownUpdate
        assertEquals("s2", unknown.sessionId)
        assertEquals("new_variant", unknown.sessionUpdate)
        assertEquals("v", unknown.raw["k"]!!.toString().trim('"'))
    }

    @Test
    fun `map params and mapAll preserve session and ordering`() {
        val updates = listOf(
            SessionUpdate.AgentMessageChunk(ContentBlock.Text("1")),
            SessionUpdate.AgentThoughtChunk(ContentBlock.Text("2")),
            SessionUpdate.UsageUpdate(1, 2)
        )
        val events = mapper.mapAll("s9", updates)
        assertEquals(3, events.size)
        assertTrue(events.all { it.sessionId == "s9" })
        assertInstanceOf(AcpEvent.MessageChunk::class.java, events[0])
        assertInstanceOf(AcpEvent.ThoughtChunk::class.java, events[1])
        assertInstanceOf(AcpEvent.UsageUpdated::class.java, events[2])

        val single = mapper.map(SessionUpdateParams("s8", SessionUpdate.CurrentModeUpdate("default")))
        assertEquals("s8", single.single().sessionId)
        assertInstanceOf(AcpEvent.ModeUpdated::class.java, single.single())
    }
}
