package com.aluer.launcher

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

class ServiceModeBootstrapTest {
    @Test
    fun `SVC 服务模式只接受真值`() {
        assertTrue(ServiceModeBootstrap.isEnabled(mapOf("SVC" to "1")))
        assertTrue(ServiceModeBootstrap.isEnabled(mapOf("SVC" to "true")))
        assertTrue(ServiceModeBootstrap.isEnabled(mapOf("SVC" to " on ")))
        assertFalse(ServiceModeBootstrap.isEnabled(emptyMap()))
        assertFalse(ServiceModeBootstrap.isEnabled(mapOf("SVC" to "0")))
        assertFalse(ServiceModeBootstrap.isEnabled(mapOf("SVC" to "false")))
    }

    @Test
    fun `显式令牌优先级依次为命令行 系统属性 环境变量 配置文件`(@TempDir dataDir: Path) {
        val configFile = dataDir.resolve("config/aluer.yml")
        Files.createDirectories(configFile.parent)
        Files.writeString(configFile, "serverguard:\n  dashboard:\n    api-token: from-config\n")

        val cli = ServiceModeBootstrap.resolve(
            args = listOf("--serverguard.dashboard.api-token=from-cli"),
            env = mapOf("SERVERGUARD_API_TOKEN" to "from-env"),
            systemProperty = "from-sys",
            dataDir = dataDir,
        )
        assertEquals("from-cli", cli.token)
        assertEquals(ServiceModeBootstrap.SOURCE_COMMAND_LINE, cli.source)
        assertFalse(cli.applyToSystemProperty)

        val sys = ServiceModeBootstrap.resolve(
            args = emptyList(),
            env = mapOf("SERVERGUARD_API_TOKEN" to "from-env"),
            systemProperty = "from-sys",
            dataDir = dataDir,
        )
        assertEquals("from-sys", sys.token)
        assertEquals(ServiceModeBootstrap.SOURCE_SYSTEM_PROPERTY, sys.source)

        val env = ServiceModeBootstrap.resolve(
            args = emptyList(),
            env = mapOf("SERVERGUARD_API_TOKEN" to "from-env"),
            systemProperty = null,
            dataDir = dataDir,
        )
        assertEquals("from-env", env.token)
        assertEquals(ServiceModeBootstrap.SOURCE_ENVIRONMENT, env.source)

        val config = ServiceModeBootstrap.resolve(
            args = emptyList(),
            env = emptyMap(),
            systemProperty = null,
            dataDir = dataDir,
        )
        assertEquals("from-config", config.token)
        assertEquals(ServiceModeBootstrap.SOURCE_CONFIG_FILE, config.source)
        assertFalse(config.applyToSystemProperty)
    }

    @Test
    fun `无显式配置时生成持久化令牌并复用且权限为 0600`(@TempDir dataDir: Path) {
        val first = ServiceModeBootstrap.resolve(
            args = emptyList(),
            env = emptyMap(),
            systemProperty = null,
            dataDir = dataDir,
            generate = { "generated-token-value-123" },
        )
        assertEquals("generated-token-value-123", first.token)
        assertEquals(ServiceModeBootstrap.SOURCE_GENERATED, first.source)
        assertTrue(first.applyToSystemProperty)
        val tokenFile = dataDir.resolve("state/service-token")
        assertTrue(Files.isRegularFile(tokenFile))
        assertEquals("generated-token-value-123", Files.readString(tokenFile).trim())

        val supportsPosix = runCatching { Files.getFileStore(tokenFile).supportsFileAttributeView("posix") }.getOrDefault(false)
        if (supportsPosix) {
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(tokenFile),
            )
        }

        val second = ServiceModeBootstrap.resolve(
            args = emptyList(),
            env = emptyMap(),
            systemProperty = null,
            dataDir = dataDir,
            generate = { throw AssertionError("已有持久化令牌时不应重新生成") },
        )
        assertEquals("generated-token-value-123", second.token)
        assertEquals(ServiceModeBootstrap.SOURCE_PERSISTED, second.source)
        assertTrue(second.applyToSystemProperty)
    }

    @Test
    fun `server Profile 未设置 SVC 时也准备 API 令牌`(@TempDir dataDir: Path) {
        val oldDataDir = System.getProperty("aluer.data.dir")
        val oldToken = System.getProperty(ServiceModeBootstrap.API_TOKEN_PROPERTY)
        val oldSource = System.getProperty(ServiceModeBootstrap.TOKEN_SOURCE_PROPERTY)
        System.setProperty("aluer.data.dir", dataDir.toString())
        System.clearProperty(ServiceModeBootstrap.API_TOKEN_PROPERTY)
        System.clearProperty(ServiceModeBootstrap.TOKEN_SOURCE_PROPERTY)
        try {
            ServiceModeBootstrap.prepareForServer(emptyArray())

            val token = System.getProperty(ServiceModeBootstrap.API_TOKEN_PROPERTY)
            assertTrue(!token.isNullOrBlank(), "显式 server Profile 也必须生成/解析 API 令牌")
            assertTrue(!System.getProperty(ServiceModeBootstrap.TOKEN_SOURCE_PROPERTY).isNullOrBlank())
            if (System.getenv("SERVERGUARD_API_TOKEN").isNullOrBlank()) {
                assertTrue(Files.isRegularFile(dataDir.resolve("state/service-token")))
            }
        } finally {
            if (oldDataDir == null) System.clearProperty("aluer.data.dir") else System.setProperty("aluer.data.dir", oldDataDir)
            if (oldToken == null) System.clearProperty(ServiceModeBootstrap.API_TOKEN_PROPERTY) else System.setProperty(ServiceModeBootstrap.API_TOKEN_PROPERTY, oldToken)
            if (oldSource == null) System.clearProperty(ServiceModeBootstrap.TOKEN_SOURCE_PROPERTY) else System.setProperty(ServiceModeBootstrap.TOKEN_SOURCE_PROPERTY, oldSource)
        }
    }

    @Test
    fun `配置文件支持 camelCase 令牌键并忽略脱敏占位值`(@TempDir dataDir: Path) {
        val configFile = dataDir.resolve("config/aluer.yml")
        Files.createDirectories(configFile.parent)
        Files.writeString(configFile, "serverguard:\n  dashboard:\n    apiToken: camel-token\n")
        val camel = ServiceModeBootstrap.resolve(emptyList(), emptyMap(), null, dataDir)
        assertEquals("camel-token", camel.token)

        Files.writeString(configFile, "serverguard:\n  dashboard:\n    api-token: '***CONFIGURED***'\n")
        val masked = ServiceModeBootstrap.resolve(
            args = emptyList(),
            env = emptyMap(),
            systemProperty = null,
            dataDir = dataDir,
            generate = { "fallback-generated" },
        )
        assertEquals("fallback-generated", masked.token)
    }
}
