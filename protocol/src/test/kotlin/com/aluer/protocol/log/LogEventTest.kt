package com.aluer.protocol.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LogEventTest {
    @Test
    fun `LogEntry JSON 往返保留字段与默认值`() {
        val entry = LogEntry(
            seq = 42,
            timestamp = 1000,
            level = "warn",
            source = LogSources.MINECRAFT,
            logger = "minecraft",
            thread = "Server thread",
            message = "Done (1.23s)!",
            fields = mapOf("jobId" to "j1"),
            throwable = "stack",
        )
        val decoded = LogProtocolJson.decode(LogProtocolJson.encode(entry))
        assertEquals(entry, decoded)
        val minimal = LogProtocolJson.decode("""{"message":"hello"}""")
        assertEquals("hello", minimal.message)
        assertEquals(LogSources.ENGINE, minimal.source)
        assertEquals(LogLevels.INFO, minimal.level)
    }

    @Test
    fun `级别归一化与最低级别比较`() {
        assertEquals(LogLevels.WARN, LogLevels.normalize("warning"))
        assertEquals(LogLevels.ERROR, LogLevels.normalize("FATAL"))
        assertEquals(LogLevels.DEBUG, LogLevels.normalize("fine"))
        assertEquals(LogLevels.INFO, LogLevels.normalize("unknown"))
        assertTrue(LogLevels.atLeast("ERROR", "WARN"))
        assertFalse(LogLevels.atLeast("DEBUG", "INFO"))
        assertTrue(LogLevels.atLeast("TRACE", null))
        assertTrue(LogLevels.rank("TRACE") < LogLevels.rank("ERROR"))
    }
}
