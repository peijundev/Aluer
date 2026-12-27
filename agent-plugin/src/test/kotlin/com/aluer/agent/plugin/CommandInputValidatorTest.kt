package com.aluer.agent.plugin

import com.aluer.protocol.agent.AgentCommandPayload
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 命令参数校验纯逻辑测试：覆盖 EXECUTE 非法输入拒绝、目标校验、速率解析与广播文本提取。
 */
class CommandInputValidatorTest {

    @Test
    fun `valid execute commands are trimmed and keep single leading slash removed`() {
        val plain = CommandInputValidator.validateExecuteCommand("say hello")
        assertInstanceOf(CommandInputValidator.ExecuteValidation.Valid::class.java, plain)
        assertEquals("say hello", (plain as CommandInputValidator.ExecuteValidation.Valid).command)

        val withSlash = CommandInputValidator.validateExecuteCommand("  /tp @p 1 2 3  ")
        assertInstanceOf(CommandInputValidator.ExecuteValidation.Valid::class.java, withSlash)
        assertEquals("tp @p 1 2 3", (withSlash as CommandInputValidator.ExecuteValidation.Valid).command)
    }

    @Test
    fun `blank execute commands are rejected`() {
        for (raw in listOf("", "   ", "/", " / ")) {
            val result = CommandInputValidator.validateExecuteCommand(raw)
            assertTrue(
                result is CommandInputValidator.ExecuteValidation.Invalid,
                "raw='$raw' result=$result"
            )
        }
    }

    @Test
    fun `execute commands containing control characters or newlines are rejected`() {
        val badInputs = listOf(
            "say hi\nop admin",
            "\nsay hi",
            "say hi\r\n",
            "say\thi",
            "say\u0000hi",
            "say\u2028hi",
            "say\u2029hi"
        )
        for (raw in badInputs) {
            val result = CommandInputValidator.validateExecuteCommand(raw)
            assertInstanceOf(
                CommandInputValidator.ExecuteValidation.Invalid::class.java,
                result,
                "raw=$raw"
            )
            val reason = (result as CommandInputValidator.ExecuteValidation.Invalid).reason
            assertTrue(reason.contains("control", ignoreCase = true), "reason=$reason")
        }
    }

    @Test
    fun `execute command length limit is enforced after normalization`() {
        val exact = "a".repeat(CommandInputValidator.MAX_EXECUTE_COMMAND_LENGTH)
        val ok = CommandInputValidator.validateExecuteCommand(exact)
        assertInstanceOf(CommandInputValidator.ExecuteValidation.Valid::class.java, ok)

        val tooLong = "a".repeat(CommandInputValidator.MAX_EXECUTE_COMMAND_LENGTH + 1)
        val bad = CommandInputValidator.validateExecuteCommand(tooLong)
        assertInstanceOf(CommandInputValidator.ExecuteValidation.Invalid::class.java, bad)
        assertTrue(
            (bad as CommandInputValidator.ExecuteValidation.Invalid).reason.contains("maximum length")
        )
    }

    @Test
    fun `extractExecuteCommand uses target first and falls back to parameters command`() {
        val fromTarget = CommandInputValidator.extractExecuteCommand(
            AgentCommandPayload(command = "EXECUTE", target = "say from-target")
        )
        assertInstanceOf(CommandInputValidator.ExecuteValidation.Valid::class.java, fromTarget)
        assertEquals(
            "say from-target",
            (fromTarget as CommandInputValidator.ExecuteValidation.Valid).command
        )

        val fromParams = CommandInputValidator.extractExecuteCommand(
            AgentCommandPayload(
                command = "EXECUTE",
                target = "   ",
                parameters = buildJsonObject { put("command", "say from-params") }
            )
        )
        assertInstanceOf(CommandInputValidator.ExecuteValidation.Valid::class.java, fromParams)
        assertEquals(
            "say from-params",
            (fromParams as CommandInputValidator.ExecuteValidation.Valid).command
        )
    }

    @Test
    fun `normalizeTarget accepts player names and ips but rejects whitespace and control characters`() {
        assertEquals("Steve", CommandInputValidator.normalizeTarget("  Steve  "))
        assertEquals("192.168.1.255", CommandInputValidator.normalizeTarget("192.168.1.255"))
        assertNull(CommandInputValidator.normalizeTarget(""))
        assertNull(CommandInputValidator.normalizeTarget("   "))
        assertNull(CommandInputValidator.normalizeTarget("Steve op"))
        assertNull(CommandInputValidator.normalizeTarget("Steve\nop"))
        assertNull(CommandInputValidator.normalizeTarget("Steve\top"))
        assertNull(
            CommandInputValidator.normalizeTarget("a".repeat(CommandInputValidator.MAX_TARGET_LENGTH + 1))
        )
    }

    @Test
    fun `sanitizeReason replaces control characters and truncates length`() {
        assertEquals(
            "spam reason",
            CommandInputValidator.sanitizeReason("  spam\nreason  ", "default")
        )
        assertEquals("default", CommandInputValidator.sanitizeReason("   ", "default"))
        val long = "x".repeat(CommandInputValidator.MAX_REASON_LENGTH + 50)
        val sanitized = CommandInputValidator.sanitizeReason(long, "default")
        assertEquals(CommandInputValidator.MAX_REASON_LENGTH, sanitized.length)
    }

    @Test
    fun `parseSpawnRate prioritizes parameters then target then default and clamps`() {
        val fromParams = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            target = "3",
            parameters = buildJsonObject { put("rate", 12) }
        )
        assertEquals(12, CommandInputValidator.parseSpawnRate(fromParams))

        val fromTarget = AgentCommandPayload(command = "SET_SPAWN_RATE", target = "7")
        assertEquals(7, CommandInputValidator.parseSpawnRate(fromTarget))

        val fallbackDefault = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            target = "not-a-number",
            parameters = buildJsonObject { put("rate", "bad") }
        )
        assertEquals(CommandInputValidator.DEFAULT_SPAWN_RATE, CommandInputValidator.parseSpawnRate(fallbackDefault))

        val negative = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            parameters = buildJsonObject { put("rate", -5) }
        )
        assertEquals(0, CommandInputValidator.parseSpawnRate(negative))

        val huge = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            parameters = buildJsonObject { put("rate", 999) }
        )
        assertEquals(100, CommandInputValidator.parseSpawnRate(huge))

        val decimalWhole = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            parameters = buildJsonObject { put("rate", "6.0") }
        )
        assertEquals(6, CommandInputValidator.parseSpawnRate(decimalWhole))

        val decimalFraction = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            target = "9",
            parameters = buildJsonObject { put("rate", "6.5") }
        )
        assertEquals(9, CommandInputValidator.parseSpawnRate(decimalFraction))

        val booleanParam = AgentCommandPayload(
            command = "SET_SPAWN_RATE",
            target = "8",
            parameters = buildJsonObject { put("rate", true) }
        )
        assertEquals(8, CommandInputValidator.parseSpawnRate(booleanParam))
    }

    @Test
    fun `extractBroadcastMessage prefers target then parameters and sanitizes`() {
        assertEquals(
            "hello world",
            CommandInputValidator.extractBroadcastMessage(
                "hello world",
                buildJsonObject { put("message", "ignored") }
            )
        )
        assertEquals(
            "from params",
            CommandInputValidator.extractBroadcastMessage(
                "   ",
                buildJsonObject { put("message", "from params") }
            )
        )
        assertNull(CommandInputValidator.extractBroadcastMessage("", buildJsonObject { }))
        assertNull(
            CommandInputValidator.extractBroadcastMessage(
                "  \n ",
                buildJsonObject { put("message", "  ") }
            )
        )
        assertEquals(
            "line1 line2",
            CommandInputValidator.extractBroadcastMessage("line1\nline2", buildJsonObject { })
        )
        val longMessage = "y".repeat(CommandInputValidator.MAX_BROADCAST_LENGTH + 100)
        val extracted = CommandInputValidator.extractBroadcastMessage(longMessage, buildJsonObject { })
        assertEquals(CommandInputValidator.MAX_BROADCAST_LENGTH, extracted?.length)
    }
}
