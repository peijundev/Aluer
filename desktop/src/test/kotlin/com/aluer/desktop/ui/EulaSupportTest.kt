package com.aluer.desktop.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EulaSupportTest {
    @Test
    fun `EULA 未测量或未滚动到底部时不允许认为已读`() {
        assertFalse(isEulaScrolledToBottom(scrollValue = 0, maxValue = Int.MAX_VALUE))
        assertFalse(isEulaScrolledToBottom(scrollValue = 0, maxValue = 500))
        assertFalse(isEulaScrolledToBottom(scrollValue = 495, maxValue = 500))
        assertTrue(isEulaScrolledToBottom(scrollValue = 496, maxValue = 500))
        assertTrue(isEulaScrolledToBottom(scrollValue = 500, maxValue = 500))
        assertTrue(isEulaScrolledToBottom(scrollValue = 0, maxValue = 0))
    }

    @Test
    fun `EULA 同意需要非空文本且已读到底部`() {
        assertFalse(canAcceptEula("", reachedBottom = true))
        assertFalse(canAcceptEula("   ", reachedBottom = true))
        assertFalse(canAcceptEula("EULA text", reachedBottom = false))
        assertTrue(canAcceptEula("EULA text", reachedBottom = true))
    }
}
