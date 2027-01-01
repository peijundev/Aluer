package com.aluer.web

import com.aluer.config.ServerGuardConfig
import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/**
 * ApiTokenFilter 单元测试：验证空白令牌放行、Bearer 头、X-Aluer-Token 头与查询参数令牌
 * 的鉴权行为，以及缺失/错误令牌返回 401。
 */
class ApiTokenFilterTest {

    private fun filterWithToken(token: String): ApiTokenFilter {
        val config = ServerGuardConfig()
        config.dashboard.apiToken = token
        return ApiTokenFilter(config)
    }

    private fun runFilter(filter: ApiTokenFilter, request: MockHttpServletRequest): Pair<MockHttpServletResponse, Boolean> {
        val response = MockHttpServletResponse()
        var chainCalled = false
        val chain = FilterChain { _, _ -> chainCalled = true }
        filter.doFilter(request, response, chain)
        return response to chainCalled
    }

    @Test
    fun `blank configured token allows all api requests`() {
        val filter = filterWithToken("  ")
        val request = MockHttpServletRequest("GET", "/api/agents")
        assertTrue(filter.shouldNotFilter(request))
        val (response, called) = runFilter(filter, request)
        assertEquals(200, response.status)
        assertTrue(called)
    }

    @Test
    fun `non api and options requests are skipped`() {
        val filter = filterWithToken("secret")
        assertTrue(filter.shouldNotFilter(MockHttpServletRequest("GET", "/index.html")))
        assertTrue(filter.shouldNotFilter(MockHttpServletRequest("OPTIONS", "/api/agents")))
        assertFalse(filter.shouldNotFilter(MockHttpServletRequest("GET", "/api/agents")))
    }

    @Test
    fun `health liveness and readiness probes bypass token while health remains protected`() {
        val filter = filterWithToken("secret")
        assertTrue(filter.shouldNotFilter(MockHttpServletRequest("GET", "/api/health/live")))
        assertTrue(filter.shouldNotFilter(MockHttpServletRequest("GET", "/api/health/ready")))
        assertFalse(filter.shouldNotFilter(MockHttpServletRequest("GET", "/api/health")))
        assertFalse(filter.shouldNotFilter(MockHttpServletRequest("POST", "/api/health/live")))
    }

    @Test
    fun `missing token returns unauthorized`() {
        val filter = filterWithToken("secret")
        val (response, called) = runFilter(filter, MockHttpServletRequest("GET", "/api/console/overview"))
        assertEquals(401, response.status)
        assertFalse(called)
        assertTrue(response.contentAsString.contains("unauthorized"))
    }

    @Test
    fun `bearer header and x-aler-token header are accepted`() {
        val filter = filterWithToken("secret")
        val bearerRequest = MockHttpServletRequest("GET", "/api/agents").apply {
            addHeader("Authorization", "Bearer secret")
        }
        val (bearerResponse, bearerCalled) = runFilter(filter, bearerRequest)
        assertEquals(200, bearerResponse.status)
        assertTrue(bearerCalled)

        val headerRequest = MockHttpServletRequest("GET", "/api/hooks").apply {
            addHeader("X-Aluer-Token", "secret")
        }
        val (headerResponse, headerCalled) = runFilter(filter, headerRequest)
        assertEquals(200, headerResponse.status)
        assertTrue(headerCalled)
    }

    @Test
    fun `query parameter token supports SSE and wrong token is rejected`() {
        val filter = filterWithToken("secret")
        val sseRequest = MockHttpServletRequest("GET", "/api/console/stream/overview").apply {
            addParameter("token", "secret")
        }
        val (sseResponse, sseCalled) = runFilter(filter, sseRequest)
        assertEquals(200, sseResponse.status)
        assertTrue(sseCalled)

        val wrongRequest = MockHttpServletRequest("GET", "/api/agents").apply {
            addHeader("Authorization", "Bearer wrong")
        }
        val (wrongResponse, wrongCalled) = runFilter(filter, wrongRequest)
        assertEquals(401, wrongResponse.status)
        assertFalse(wrongCalled)
    }

    @Test
    fun `blank token rejects non loopback api clients but keeps probes open`() {
        val filter = filterWithToken("")

        val remoteRequest = MockHttpServletRequest("GET", "/api/agents").apply {
            remoteAddr = "192.168.1.50"
        }
        assertFalse(filter.shouldNotFilter(remoteRequest))
        val (response, called) = runFilter(filter, remoteRequest)
        assertEquals(401, response.status)
        assertFalse(called)

        val remoteProbe = MockHttpServletRequest("GET", "/api/health/ready").apply {
            remoteAddr = "192.168.1.50"
        }
        assertTrue(filter.shouldNotFilter(remoteProbe))
    }
}
