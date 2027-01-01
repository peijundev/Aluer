package com.aluer.launcher

import com.aluer.paths.AluerPaths
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64

/** 服务模式访问令牌解析结果。 */
data class ServiceTokenResolution(
    val token: String,
    val source: String,
    /** 令牌来自服务端持久化文件或本次新生成，需要写入系统属性供 Spring 绑定。 */
    val applyToSystemProperty: Boolean,
)

/**
 * `SVC=1` 服务模式启动引导。
 *
 * <p>WHY：移除 Web UI 后，无头服务器需要通过另一台机器上的 Aluer 桌面客户端远程管理。
 * 服务模式默认监听 0.0.0.0 并启用自托管，必须确保 API 有访问令牌保护，同时启动日志要能给出
 * 远程连接材料。令牌优先使用显式配置；未配置时在 `<AluerDir>/data/state/service-token`
 * 持久化一个随机令牌，重启复用，避免远程客户端每次都要重新配对。</p>
 */
object ServiceModeBootstrap {
    const val ENV = "SVC"
    const val API_TOKEN_PROPERTY = "serverguard.dashboard.api-token"
    const val TOKEN_SOURCE_PROPERTY = "aluer.service.token-source"

    const val SOURCE_COMMAND_LINE = "命令行参数"
    const val SOURCE_SYSTEM_PROPERTY = "系统属性"
    const val SOURCE_ENVIRONMENT = "环境变量 SERVERGUARD_API_TOKEN"
    const val SOURCE_CONFIG_FILE = "配置文件 aluer.yml"
    const val SOURCE_PERSISTED = "持久化服务令牌 data/state/service-token"
    const val SOURCE_GENERATED = "首次启动自动生成并持久化"

    private const val MASK = "***CONFIGURED***"

    @JvmStatic
    fun isEnabled(env: Map<String, String> = System.getenv()): Boolean {
        val value = env[ENV]?.trim()?.lowercase() ?: return false
        return value in setOf("1", "true", "yes", "on")
    }

    /** 在 Spring 上下文创建前准备服务模式令牌，并记录令牌来源供启动报告展示（仅 SVC=1）。 */
    @JvmStatic
    fun prepare(args: Array<String> = emptyArray()) {
        if (!isEnabled()) return
        prepareForServer(args)
    }

    /**
     * 为任何进入 `server` Profile 的启动准备 API 令牌（无论是否设置 SVC=1）。
     *
     * WHY：显式 `--spring.profiles.active=server` 不经过 SVC 分支；server Profile 默认监听 0.0.0.0，
     * 若不生成/解析令牌，`ApiTokenFilter` 在令牌为空时会放行全部 `/api` 请求，远程管理将完全裸奔。
     */
    @JvmStatic
    fun prepareForServer(args: Array<String> = emptyArray()) {
        val resolution = resolve(
            args = args.toList(),
            env = System.getenv(),
            systemProperty = System.getProperty(API_TOKEN_PROPERTY),
            dataDir = AluerPaths.dataDirPath(),
        )
        if (resolution.applyToSystemProperty) {
            System.setProperty(API_TOKEN_PROPERTY, resolution.token)
        }
        System.setProperty(TOKEN_SOURCE_PROPERTY, resolution.source)
    }

    /** 纯函数入口，便于测试显式令牌优先级、配置文件读取、令牌复用与生成。 */
    @JvmStatic
    fun resolve(
        args: List<String>,
        env: Map<String, String>,
        systemProperty: String?,
        dataDir: Path,
        generate: () -> String = ::generateToken,
    ): ServiceTokenResolution {
        cliToken(args)?.let { return ServiceTokenResolution(it, SOURCE_COMMAND_LINE, false) }
        systemProperty?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return ServiceTokenResolution(it, SOURCE_SYSTEM_PROPERTY, false)
        }
        env["SERVERGUARD_API_TOKEN"]?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return ServiceTokenResolution(it, SOURCE_ENVIRONMENT, false)
        }
        val configToken = readConfigToken(AluerPaths.configFile(dataDir = dataDir))
        if (configToken != null) {
            return ServiceTokenResolution(configToken, SOURCE_CONFIG_FILE, false)
        }

        val tokenFile = AluerPaths.serviceTokenFile(dataDir)
        val persisted = readTokenFile(tokenFile)
        if (persisted != null) {
            return ServiceTokenResolution(persisted, SOURCE_PERSISTED, true)
        }
        val token = generate().trim()
        require(token.isNotEmpty()) { "服务模式令牌生成结果为空" }
        writeTokenFile(tokenFile, token)
        return ServiceTokenResolution(token, SOURCE_GENERATED, true)
    }

    private fun cliToken(args: List<String>): String? {
        val names = setOf(
            "--$API_TOKEN_PROPERTY",
            "--serverguard.dashboard.apiToken",
        )
        var index = 0
        while (index < args.size) {
            val current = args[index]
            for (name in names) {
                if (current.startsWith("$name=")) {
                    current.substringAfter('=').trim().takeIf { it.isNotEmpty() }?.let { return it }
                }
                if (current == name && index + 1 < args.size) {
                    args[index + 1].trim().takeIf { it.isNotEmpty() }?.let { return it }
                }
            }
            index++
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun readConfigToken(configFile: Path): String? {
        if (!Files.isRegularFile(configFile)) return null
        return runCatching {
            val options = LoaderOptions().apply { isAllowDuplicateKeys = true }
            val root = Yaml(SafeConstructor(options)).load<Any?>(Files.readString(configFile))
            if (root !is Map<*, *>) return@runCatching null
            flatLookup(root as Map<String, Any?>)?.let { return@runCatching it }
            val serverguard = root["serverguard"] as? Map<*, *> ?: return@runCatching null
            val dashboard = serverguard["dashboard"] as? Map<*, *> ?: return@runCatching null
            listOf("api-token", "apiToken", "api_token")
                .mapNotNull { key -> dashboard[key]?.toString()?.trim() }
                .firstOrNull { it.isNotEmpty() && it != MASK }
        }.getOrNull()
    }

    private fun flatLookup(root: Map<String, Any?>): String? {
        val keys = listOf(
            "serverguard.dashboard.api-token",
            "serverguard.dashboard.apiToken",
            "serverguard.dashboard.api_token",
        )
        return keys.mapNotNull { key -> root[key]?.toString()?.trim() }
            .firstOrNull { it.isNotEmpty() && it != MASK }
    }

    private fun readTokenFile(tokenFile: Path): String? {
        if (!Files.isRegularFile(tokenFile)) return null
        return runCatching { Files.readString(tokenFile).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun writeTokenFile(tokenFile: Path, token: String) {
        val parent = tokenFile.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val tmp = tokenFile.resolveSibling("${tokenFile.fileName}.tmp-${ProcessHandle.current().pid()}")
        try {
            Files.writeString(tmp, "$token\n")
            runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
            try {
                Files.move(tmp, tokenFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, tokenFile, StandardCopyOption.REPLACE_EXISTING)
            }
            runCatching { Files.setPosixFilePermissions(tokenFile, PosixFilePermissions.fromString("rw-------")) }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    @JvmStatic
    fun generateToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
