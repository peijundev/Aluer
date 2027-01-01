package com.aluer.config

import com.aluer.controller.TestController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment

/**
 * 访问面收口回归测试：测试端点默认关闭、CORS 默认不放开通配来源。
 */
class EngineAccessHardeningTest {

    @Test
    fun `测试端点默认关闭且仅 dev 或显式开关启用`() {
        assertFalse(TestController.TestEndpointsCondition.isEnabled(MockEnvironment()))

        val dev = MockEnvironment().apply { setActiveProfiles("dev") }
        assertTrue(TestController.TestEndpointsCondition.isEnabled(dev))

        val explicit = MockEnvironment().apply { setProperty("aluer.test.endpoints.enabled", "true") }
        assertTrue(TestController.TestEndpointsCondition.isEnabled(explicit))

        val server = MockEnvironment().apply {
            setActiveProfiles("server")
            setProperty("aluer.test.endpoints.enabled", "false")
        }
        assertFalse(TestController.TestEndpointsCondition.isEnabled(server))
    }

    @Test
    fun `CORS 默认只允许回环来源并可通过配置扩展`() {
        assertEquals(CorsConfig.LOOPBACK_ORIGIN_PATTERNS, CorsConfig.parseAllowedOrigins(""))
        assertEquals(CorsConfig.LOOPBACK_ORIGIN_PATTERNS, CorsConfig.parseAllowedOrigins("   "))
        assertEquals(
            listOf("https://admin.example.com"),
            CorsConfig.parseAllowedOrigins(" https://admin.example.com , ")
        )
        assertEquals(
            listOf("https://a.example.com", "https://b.example.com"),
            CorsConfig.parseAllowedOrigins("https://a.example.com,https://b.example.com")
        )
        assertFalse(CorsConfig.parseAllowedOrigins("").contains("*"))
    }
}
