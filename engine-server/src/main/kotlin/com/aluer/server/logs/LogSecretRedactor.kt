package com.aluer.server.logs

import java.util.concurrent.CopyOnWriteArraySet

/**
 * 日志脱敏器。
 *
 * 1. 注册的已知密钥（API token、Agent token、RCON 密码等）按原文替换为 `***`；
 * 2. 常见敏感键值/头部/查询参数模式统一脱敏，避免 token 出现在日志、SSE 与导出结果中。
 */
object LogSecretRedactor {
    private val secrets = CopyOnWriteArraySet<String>()

    private val patterns = listOf(
        Regex("""(?i)(Bearer\s+)[A-Za-z0-9._~+/=-]+"""),
        Regex("""(?i)((?:access_token|api[_-]?token|agent[_-]?token|token|password|passwd|rcon\.password|secret|api[_-]?key)\s*[=:]\s*)([^\s&,;"'}]+)"""),
        Regex("""(?i)("(?:token|password|passwd|secret|apiKey|agentToken|rconPassword)"\s*:\s*")([^"]+)(")"""),
        Regex("""(?i)([?&](?:token|api_token)=)([^&\s#]+)"""),
    )

    /** 注册需要从日志中屏蔽的密钥原文；空白或过短值忽略，避免误伤普通日志。 */
    fun registerSecret(secret: String?) {
        val value = secret?.trim().orEmpty()
        if (value.length >= 4) {
            secrets.add(value)
        }
    }

    /** 清除已注册密钥（测试用）。 */
    fun clearSecrets() {
        secrets.clear()
    }

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var result = raw
        for (secret in secrets) {
            if (result.contains(secret)) {
                result = result.replace(secret, "***")
            }
        }
        for (pattern in patterns) {
            result = when (pattern.pattern) {
                // JSON 形式保留前后引号
                """(?i)("(?:token|password|passwd|secret|apiKey|agentToken|rconPassword)"\s*:\s*")([^"]+)(")""" ->
                    pattern.replace(result) { match ->
                        "${match.groupValues[1]}***${match.groupValues[3]}"
                    }
                // "key=value" 形式保留键与分隔符
                """(?i)((?:access_token|api[_-]?token|agent[_-]?token|token|password|passwd|rcon\.password|secret|api[_-]?key)\s*[=:]\s*)([^\s&,;"'}]+)""" ->
                    pattern.replace(result) { match ->
                        "${match.groupValues[1]}***"
                    }
                """(?i)([?&](?:token|api_token)=)([^&\s#]+)""" ->
                    pattern.replace(result) { match ->
                        "${match.groupValues[1]}***"
                    }
                else ->
                    pattern.replace(result) { match ->
                        "${match.groupValues[1]}***"
                    }
            }
        }
        return result
    }
}
