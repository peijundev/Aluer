package com.aluer.web

import com.aluer.config.ServerGuardConfig
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.security.MessageDigest

/**
 * API 接口 访问令牌过滤器。
 *
 * <p>WHY：管理界面与 REST API（包括 Agent 命令、Hooks、ACP Prompt、SSH 网关）需要对远程访问
 * 做最小可用的访问控制。配置 `serverguard.dashboard.api-token`（环境变量 SERVERGUARD_API_TOKEN）
 * 后，所有 API 接口 请求必须携带 Authorization: Bearer 令牌、X-Aluer-Token 头，或（供 EventSource/SSE）
 * 查询参数 ?token=；未配置令牌时保持本地开发放行，行为与旧版一致。</p>
 *
 * <p>令牌比较使用 [MessageDigest.isEqual] 避免时序侧信道；未授权响应不泄露期望令牌信息。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
class ApiTokenFilter(
    private val config: ServerGuardConfig
) : OncePerRequestFilter() {

    public override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val expected = config.dashboard.apiToken.trim()
        val path = request.requestURI
        if (!path.startsWith("/api/")) {
            return true
        }
        // 容器存活/就绪探针无法附带 Bearer 令牌；仅放行最小健康探针，/api/health 仍受保护。
        if (request.method.equals("GET", ignoreCase = true) &&
            (path == "/api/health/live" || path == "/api/health/ready")
        ) {
            return true
        }
        // 浏览器跨域预检请求不携带认证头，直接放行由 CORS 处理
        if (request.method.equals("OPTIONS", ignoreCase = true)) {
            return true
        }
        if (expected.isEmpty()) {
            // 未配置令牌时：仅本机回环客户端放行（桌面/CLI 本地访问）；
            // 非回环客户端一律进入鉴权并返回 401，避免误绑定外网时 /api 无认证暴露。
            return isLoopbackClient(request)
        }
        return false
    }

    private fun isLoopbackClient(request: HttpServletRequest): Boolean {
        val addr = request.remoteAddr?.trim().orEmpty()
        return addr == "127.0.0.1" ||
            addr == "0:0:0:0:0:0:0:1" ||
            addr == "::1" ||
            addr.equals("localhost", ignoreCase = true) ||
            addr.startsWith("127.")
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val expected = config.dashboard.apiToken.trim()
        val authorization = request.getHeader("Authorization")
        val bearer = authorization
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring("Bearer ".length)
            ?.trim()
        val provided = bearer
            ?: request.getHeader("X-Aluer-Token")?.trim()
            ?: request.getParameter("token")?.trim()

        if (provided != null && MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), provided.toByteArray(Charsets.UTF_8))) {
            filterChain.doFilter(request, response)
            return
        }

        response.status = HttpServletResponse.SC_UNAUTHORIZED
        response.characterEncoding = "UTF-8"
        response.contentType = "application/json"
        response.setHeader("WWW-Authenticate", "Bearer realm=\"aluer\"")
        val message = if (expected.isEmpty()) {
            "unauthorized: API token not configured; non-loopback access denied"
        } else {
            "unauthorized: missing or invalid API token"
        }
        response.writer.write("{\"status\":\"error\",\"message\":\"$message\"}")
    }
}
