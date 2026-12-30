package com.aluer.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Duration

/** API 错误分类，UI 与测试用它区分可重试网络故障和业务拒绝。 */
enum class ApiErrorKind {
    /** 连接被拒绝、DNS 失败、连接中断等网络层问题。 */
    NETWORK,
    /** 请求超时。 */
    TIMEOUT,
    /** 服务端返回非 2xx 状态码。 */
    HTTP,
    /** 服务端返回了无法解析的响应体。 */
    PARSE,
    /** 本地取消或线程中断。 */
    CANCELLED,
    /** 其他未分类异常。 */
    UNKNOWN,
}

/**
 * 归一化后的引擎 API 异常。
 *
 * WHY：调用方不应直接面对 `IOException`、`HttpTimeoutException` 和 HTTP 状态码分支；
 * 统一异常携带稳定分类、HTTP 状态与可读中文消息，让页面只需展示 [userMessage] 并决定是否重试。
 * 异常消息绝不包含请求头或令牌。
 */
class EngineApiException(
    val kind: ApiErrorKind,
    val statusCode: Int? = null,
    val userMessage: String,
    val detail: String? = null,
    cause: Throwable? = null,
) : Exception(userMessage, cause) {
    override fun toString(): String = "EngineApiException(kind=$kind, statusCode=$statusCode, message=$userMessage)"
}

/**
 * 引擎 REST API 客户端。
 *
 * WHY：桌面端所有页面共享同一套 HTTP 语义——超时、错误归一化、可选 Bearer 令牌、JSON 编解码。
 * 使用 JDK 21 自带的 `java.net.http.HttpClient`，避免额外引入 OkHttp/Ktor 依赖；
 * 接口统一返回 [JsonElement]，把字段解析交给 [ModelsJson] 做前向兼容。
 *
 * @param baseUrl 引擎基地址（如 `http://127.0.0.1:8080`），构造时规范化去掉末尾斜杠
 * @param tokenProvider 动态令牌提供者；返回空串/null 时不携带 Authorization 头
 * @param timeout 单次请求超时时间
 * @param httpClient 可注入的底层客户端（测试可复用/定制）
 */
class EngineApiClient(
    baseUrl: String,
    private val tokenProvider: () -> String? = { null },
    private val timeout: Duration = Duration.ofSeconds(15),
    private val httpClient: HttpClient = defaultHttpClient(timeout),
) {
    /** 规范化后的基地址，末尾不带 `/`。 */
    val baseUrl: String = normalizeBaseUrl(baseUrl)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        require(timeout.isPositive && !timeout.isZero) { "timeout 必须大于 0" }
    }

    /** 通过 GET 获取 JSON。 */
    suspend fun get(path: String, query: Map<String, String> = emptyMap()): JsonElement =
        request("GET", path, query, null)

    /** 通过 POST 发送可选 JSON 请求体。 */
    suspend fun post(
        path: String,
        body: JsonElement? = null,
        query: Map<String, String> = emptyMap(),
    ): JsonElement = request("POST", path, query, body)

    /** 通过 PUT 发送 JSON 请求体。 */
    suspend fun put(
        path: String,
        body: JsonElement? = null,
        query: Map<String, String> = emptyMap(),
    ): JsonElement = request("PUT", path, query, body)

    /** 通过 DELETE 删除资源，可带查询参数。 */
    suspend fun delete(path: String, query: Map<String, String> = emptyMap()): JsonElement =
        request("DELETE", path, query, null)

    /** 以 application/octet-stream 原始字节上传（插件/模组 JAR 上传等）。 */
    suspend fun postBytes(
        path: String,
        bytes: ByteArray,
        query: Map<String, String> = emptyMap(),
    ): JsonElement = withContext(Dispatchers.IO) {
        val uri = buildUri(baseUrl, path, query)
        val builder = HttpRequest.newBuilder(uri)
            .timeout(maxOf(timeout, Duration.ofSeconds(120)))
            .header("Accept", "application/json")
            .header("Content-Type", "application/octet-stream")
            .header("User-Agent", USER_AGENT)
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
        bearerHeader(tokenProvider())?.let { builder.header("Authorization", it) }
        val response: HttpResponse<String> = try {
            httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: IOException) {
            throw EngineApiException(
                kind = ApiErrorKind.NETWORK,
                userMessage = "无法连接引擎：${e.message ?: "网络错误"}",
                detail = e.message,
                cause = e,
            )
        }
        val text = response.body()
        if (response.statusCode() !in 200..299) throw httpError(response.statusCode(), text, "POST $path")
        if (text.isNullOrBlank()) return@withContext JsonNull
        runCatching { json.parseToJsonElement(text) }.getOrElse {
            throw EngineApiException(
                kind = ApiErrorKind.PARSE,
                statusCode = response.statusCode(),
                userMessage = "引擎响应不是合法 JSON：POST $path",
                detail = text.take(200),
                cause = it,
            )
        }
    }

    /**
     * 执行一次真实 HTTP 请求。
     *
     * 使用 `Dispatchers.IO` + 阻塞 `send`，避免引入额外协程适配库；
     * 调用方协程取消后线程任务很快因超时结束，且结果不会再写回已取消的 StateFlow。
     */
    private suspend fun request(
        method: String,
        path: String,
        query: Map<String, String>,
        body: JsonElement?,
    ): JsonElement = withContext(Dispatchers.IO) {
        val uri = buildUri(baseUrl, path, query)
        val builder = HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
        bearerHeader(tokenProvider())?.let { builder.header("Authorization", it) }
        val publisher = if (body != null && method != "GET" && method != "DELETE") {
            builder.header("Content-Type", "application/json; charset=utf-8")
            val payload = json.encodeToString(JsonElement.serializer(), body)
            HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8)
        } else {
            HttpRequest.BodyPublishers.noBody()
        }
        builder.method(method, publisher)

        val response: HttpResponse<String> = try {
            httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: HttpTimeoutException) {
            throw EngineApiException(
                kind = ApiErrorKind.TIMEOUT,
                userMessage = "请求超时（${timeout.seconds} 秒）：$method $path",
                detail = e.message,
                cause = e,
            )
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw EngineApiException(
                kind = ApiErrorKind.CANCELLED,
                userMessage = "请求已取消：$method $path",
                cause = e,
            )
        } catch (e: IOException) {
            throw EngineApiException(
                kind = ApiErrorKind.NETWORK,
                userMessage = "无法连接引擎：${e.message ?: "网络错误"}",
                detail = e.message,
                cause = e,
            )
        } catch (e: IllegalArgumentException) {
            throw EngineApiException(
                kind = ApiErrorKind.UNKNOWN,
                userMessage = "请求构造失败：${e.message ?: "参数不合法"}",
                detail = e.message,
                cause = e,
            )
        }

        val status = response.statusCode()
        val text = response.body()
        if (status !in 200..299) {
            throw httpError(status, text, "$method $path")
        }
        if (text.isNullOrBlank()) return@withContext JsonNull
        try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw EngineApiException(
                kind = ApiErrorKind.PARSE,
                statusCode = status,
                userMessage = "引擎响应不是合法 JSON：$method $path",
                detail = text.take(200),
                cause = e,
            )
        }
    }

    companion object {
        const val USER_AGENT = "Aluer-Desktop/6.0.0"

        /** 默认 HTTP 客户端：固定连接超时，不自动重定向（避免把令牌带到未知地址）。 */
        fun defaultHttpClient(timeout: Duration): HttpClient =
            HttpClient.newBuilder()
                .connectTimeout(minOf(timeout, Duration.ofSeconds(5)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()

        /** 规范化基地址，避免拼出 `//api/...`。 */
        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                "引擎地址必须以 http:// 或 https:// 开头"
            }
            val uri = URI(trimmed)
            require(!uri.host.isNullOrBlank()) { "引擎地址缺少主机名" }
            return trimmed
        }

        /** 构造 Authorization 头；令牌为空或含换行符时不发送，防止请求头注入。 */
        fun bearerHeader(token: String?): String? {
            val value = token?.trim().orEmpty()
            if (value.isEmpty() || value.contains('\n') || value.contains('\r')) return null
            return "Bearer $value"
        }

        /** 将查询参数按 UTF-8 编码拼接；空格编码为 `%20` 而非 `+`，方便后端与日志阅读。 */
        fun buildQuery(query: Map<String, String>): String {
            if (query.isEmpty()) return ""
            return query.entries.joinToString("&") { (key, value) ->
                "${encodeQueryComponent(key)}=${encodeQueryComponent(value)}"
            }
        }

        /** 构造完整请求 URI；路径若缺少前导 `/` 自动补全。 */
        fun buildUri(baseUrl: String, path: String, query: Map<String, String> = emptyMap()): URI {
            val base = normalizeBaseUrl(baseUrl)
            val normalizedPath = if (path.startsWith("/")) path else "/$path"
            val queryPart = buildQuery(query).let { if (it.isEmpty()) "" else "?$it" }
            return URI.create(base + normalizedPath + queryPart)
        }

        /** 对 URL 查询参数/路径片段做 UTF-8 百分号编码。 */
        fun encodeQueryComponent(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

        /** 对动态路径片段编码，防止 id 中的特殊字符改变请求路径。 */
        fun encodePathSegment(value: String): String = encodeQueryComponent(value)

        /**
         * 把 HTTP 错误归一化为可读消息。
         *
         * WHY：引擎业务错误体是 `{"status":"error","message":"..."}`，Spring 默认错误体是
         * `{"error":"..."}`；优先采用服务端中文 message，并附带状态码便于排障。
         * 401/403 给出安全提示但不回显任何凭据。
         */
        fun httpError(status: Int, body: String?, target: String): EngineApiException {
            val serverMessage = extractErrorMessage(body, "")
            val fallback = when (status) {
                401 -> "认证失败（401）：请检查访问令牌"
                403 -> "无权限访问（403）"
                404 -> "接口或资源不存在（404）：$target"
                400 -> "请求被拒绝（400）"
                409 -> "资源状态冲突（409）"
                502, 503, 504 -> "引擎暂时不可用（$status）"
                in 500..599 -> "引擎内部错误（$status）"
                else -> "请求失败（$status）"
            }
            val message = when {
                serverMessage.isNotBlank() && status == 404 -> serverMessage
                serverMessage.isNotBlank() -> "$fallback：$serverMessage"
                else -> fallback
            }
            return EngineApiException(
                kind = ApiErrorKind.HTTP,
                statusCode = status,
                userMessage = message,
                detail = body?.take(500),
            )
        }
    }
}

/**
 * 测试/设置页使用的最小连接探测结果。
 */
sealed interface ConnectionProbe {
    data class Success(val message: String, val health: HealthReport) : ConnectionProbe
    data class Failure(val message: String) : ConnectionProbe
}
