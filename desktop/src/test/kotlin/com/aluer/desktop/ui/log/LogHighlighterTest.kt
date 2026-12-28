package com.aluer.desktop.ui.log

import com.aluer.protocol.log.LogEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LogHighlighterTest {
    @Test
    fun `stripAnsi 去除 Paper 与 Spring 控制台颜色序列`() {
        assertEquals("Done (1.23s)!", LogHighlighter.stripAnsi("\u001B[32mDone (1.23s)!\u001B[0m"))
        assertEquals("plain", LogHighlighter.stripAnsi("plain"))
    }

    @Test
    fun `高亮错误与成功关键词`() {
        val errorSegments = LogHighlighter.highlight("Failed to start server: Exception in thread main")
        assertTrue(errorSegments.any { it.role == LogRole.ERROR && it.text.contains("Failed") })
        assertTrue(errorSegments.any { it.role == LogRole.ERROR && it.text.contains("Exception") })

        val successSegments = LogHighlighter.highlight("[12:00:00] Done (1.234s)! For help, type \"help\"")
        assertTrue(successSegments.any { it.role == LogRole.SUCCESS })
        val brand = LogHighlighter.highlight("[Aluer] RCON 已接管服务器")
        assertTrue(brand.any { it.role == LogRole.BRAND })
        assertTrue(brand.any { it.role == LogRole.SUCCESS })
    }

    @Test
    fun `搜索匹配优先高亮且保留完整文本`() {
        val segments = LogHighlighter.highlight("Downloading paper-1.21.1.jar checksum", search = "paper")
        val joined = segments.joinToString("") { it.text }
        assertEquals("Downloading paper-1.21.1.jar checksum", joined)
        assertTrue(segments.any { it.role == LogRole.MATCH && it.text == "paper" })
    }

    @Test
    fun `链接与 IP 显示为链接色`() {
        val segments = LogHighlighter.highlight("connect 127.0.0.1:25575 https://fill.papermc.io/v3")
        assertTrue(segments.count { it.role == LogRole.LINK } >= 2)
    }

    @Test
    fun `异常栈行与消息行拆分`() {
        val entry = LogEntry(
            message = "启动失败",
            throwable = "java.lang.IllegalStateException: boom\n\tat com.aluer.Main.main(Main.kt:1)",
        )
        val lines = LogHighlighter.messageLines(entry)
        assertEquals(3, lines.size)
        val stack = LogHighlighter.highlight(lines[2])
        assertEquals(LogRole.STACK, stack.single().role)
    }
}
