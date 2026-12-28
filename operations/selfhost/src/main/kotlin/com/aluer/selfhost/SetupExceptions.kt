package com.aluer.selfhost

/**
 * 自托管安装领域异常；携带建议的 HTTP 状态码，供控制器统一转换为
 * `{status:"error", message}` 响应。
 */
open class SetupException(
    message: String,
    val httpStatus: Int = 400,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class SetupValidationException(message: String, cause: Throwable? = null) : SetupException(message, 400, cause)

class SetupConflictException(message: String, cause: Throwable? = null) : SetupException(message, 409, cause)

class SetupDisabledException(message: String = "自托管服务端安装未启用（serverguard.selfhost.enabled=false）") :
    SetupException(message, 403)

class PaperApiException(message: String, cause: Throwable? = null) : SetupException(message, 502, cause)

class DownloadException(message: String, cause: Throwable? = null) : SetupException(message, 502, cause)

class EulaUnavailableException(message: String, cause: Throwable? = null) : SetupException(message, 502, cause)
