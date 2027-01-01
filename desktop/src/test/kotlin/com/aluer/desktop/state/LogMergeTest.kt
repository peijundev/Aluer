package com.aluer.desktop.state

import com.aluer.protocol.log.LogEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class LogMergeTest {

    private fun entry(seq: Long, timestamp: Long) =
        LogEntry(seq = seq, timestamp = timestamp, source = "engine", message = "m$seq")

    @Test
    fun `ordered batches are appended without full re-sort`() {
        val existing = listOf(entry(1, 100), entry(2, 200))

        val merged = mergeLogEntries(existing, listOf(entry(3, 300), entry(4, 400)))

        assertEquals(listOf(1L, 2L, 3L, 4L), merged.map { it.seq })
    }

    @Test
    fun `out of order batches are sorted then trimmed to max entries`() {
        val existing = listOf(entry(1, 100), entry(3, 300))

        val merged = mergeLogEntries(existing, listOf(entry(2, 200), entry(4, 400)), maxEntries = 3)

        assertEquals(listOf(2L, 3L, 4L), merged.map { it.seq })
    }

    @Test
    fun `same timestamp orders by seq and empty incoming returns existing list`() {
        val existing = listOf(entry(2, 100))

        assertEquals(listOf(1L, 2L), mergeLogEntries(existing, listOf(entry(1, 100))).map { it.seq })
        assertSame(existing, mergeLogEntries(existing, emptyList()))
    }
}
