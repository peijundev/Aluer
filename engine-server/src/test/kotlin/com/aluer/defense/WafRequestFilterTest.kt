package com.aluer.defense

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest

/**
 * WAF 客户端 IP 解析回归测试：默认不信任可伪造的 X-Forwarded-For，仅显式开启可信代理时采用。
 */
class WafRequestFilterTest {

    @Test
    fun `默认忽略 X-Forwarded-For 直接使用 socket 对端地址`() {
        val filter = WafRequestFilter(null, null, false)
        val request = MockHttpServletRequest("GET", "/api/server/instances").apply {
            remoteAddr = "203.0.113.9"
            addHeader("X-Forwarded-For", "198.51.100.1, 10.0.0.1")
        }

        assertEquals("203.0.113.9", filter.resolveClientIp(request))
    }

    @Test
    fun `显式信任代理时才采用 X-Forwarded-For 首段`() {
        val filter = WafRequestFilter(null, null, true)
        val request = MockHttpServletRequest("GET", "/api/server/instances").apply {
            remoteAddr = "127.0.0.1"
            addHeader("X-Forwarded-For", "198.51.100.1, 10.0.0.1")
        }

        assertEquals("198.51.100.1", filter.resolveClientIp(request))
    }
}
