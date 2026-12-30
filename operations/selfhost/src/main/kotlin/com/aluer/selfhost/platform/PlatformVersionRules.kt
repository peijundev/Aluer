package com.aluer.selfhost.platform

import com.aluer.protocol.server.ServerPlatform

/** 平台与 Minecraft 版本到 Java 最低版本的映射规则。 */
object PlatformVersionRules {
    fun javaMinimumFor(platform: ServerPlatform, version: String, upstreamMinimum: Int? = null): Int {
        if (upstreamMinimum != null && upstreamMinimum > 0) return upstreamMinimum
        if (platform == ServerPlatform.VELOCITY) {
            val major = version.trim().substringBefore('.').toIntOrNull() ?: 3
            return if (major >= 4) 25 else 21
        }
        val parts = version.trim().split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 17
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        if (major > 1) return 25
        return when {
            minor < 17 -> 17
            minor <= 20 && !(minor == 20 && patch >= 5) -> 17
            minor <= 21 -> 21
            else -> 25
        }
    }

    fun isValidGameVersion(platform: ServerPlatform, version: String): Boolean {
        if (version.isBlank()) return false
        if (platform == ServerPlatform.VELOCITY) return Regex("^[0-9]+(\\.[0-9]+)+(-.*)?$").matches(version.trim())
        return ServerPlatform.isModernGameVersion(version)
    }
}
