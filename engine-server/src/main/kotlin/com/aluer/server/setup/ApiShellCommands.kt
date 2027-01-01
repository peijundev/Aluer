package com.aluer.server.setup

import com.aluer.config.ServerGuardConfig
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.boot.web.context.WebServerApplicationContext
import org.springframework.context.ApplicationContext
import org.springframework.shell.standard.ShellComponent
import org.springframework.shell.standard.ShellMethod
import org.springframework.shell.standard.ShellOption
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * 通用本地 API 调用命令，作为 CLI 对管理界面全部能力的兜底入口。
 *
 * <p>桌面端与服务模式远程客户端的所有操作都通过引擎的 `/api` 接口完成；当某个页面操作
 * 尚无专用 Shell 命令时，可用 `api <METHOD> <PATH> [JSON]` 调用同一接口（自动附带本机端口与
 * API 令牌，仅允许访问 `/api/` 路径）。</p>
 */
@ShellComponent
class ApiShellCommands(
    private val applicationContext: ApplicationContext,
    private val config: ServerGuardConfig,
    private val objectMapper: ObjectMapper,
) {
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    @ShellMethod(
        key = ["api"],
        value = "调用本机引擎 /api 接口（如 api GET /api/console/overview、api POST /api/server/instances/default/start）",
    )
    fun call(
        @ShellOption(help = "HTTP 方法：GET / POST / PUT / DELETE / PATCH") method: String,
        @ShellOption(help = "以 /api/ 开头的路径（可含查询参数）") path: String,
        @ShellOption(defaultValue = "", help = "请求体 JSON（GET/DELETE 可留空）") body: String = "",
    ): String = runCatching {
        val httpMethod = method.trim().uppercase()
        if (httpMethod !in setOf("GET", "POST", "PUT", "DELETE", "PATCH")) {
            return@runCatching "不支持的 HTTP 方法: $method（支持 GET/POST/PUT/DELETE/PATCH）"
        }
        val normalizedPath = path.trim()
        if (!normalizedPath.startsWith("/api/")) {
            return@runCatching "仅允许调用 /api/ 路径，例如 /api/console/overview"
        }
        val uri = URI.create("http://127.0.0.1:${resolvePort()}$normalizedPath")
        val builder = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(180))
            .header("Accept", "application/json")
        val token = config.dashboard.apiToken.trim()
        if (token.isNotEmpty()) {
            builder.header("Authorization", "Bearer $token")
        }
        val payload = body.trim()
        if (payload.isNotEmpty()) {
            builder.header("Content-Type", "application/json; charset=UTF-8")
        }
        when (httpMethod) {
            "GET" -> builder.GET()
            "DELETE" -> if (payload.isEmpty()) builder.DELETE() else builder.method("DELETE", HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
            else -> builder.method(
                httpMethod,
                if (payload.isEmpty()) HttpRequest.BodyPublishers.noBody()
                else HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8),
            )
        }
        val response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        val raw = response.body().orEmpty()
        val pretty = if (raw.isBlank()) "" else runCatching {
            objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(objectMapper.readTree(raw))
        }.getOrDefault(raw)
        buildString {
            appendLine("HTTP ${response.statusCode()} $httpMethod $normalizedPath")
            append(pretty)
        }.trimEnd()
    }.getOrElse { "API 调用失败：${it.message ?: it.javaClass.simpleName}" }

    private fun resolvePort(): Int {
        val webPort = (applicationContext as? WebServerApplicationContext)?.webServer?.port
        if (webPort != null && webPort > 0) return webPort
        val environment = applicationContext.environment
        return environment.getProperty("local.server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: environment.getProperty("server.port")?.toIntOrNull()?.takeIf { it > 0 }
            ?: 8080
    }
}
