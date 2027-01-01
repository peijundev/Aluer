package com.aluer.desktop.config

import com.aluer.desktop.cli.LaunchArgs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

/** 设置模型、命令行覆盖与持久化读写测试。 */
class DesktopSettingsTest {
    @Test
    fun `默认设置使用浅色主题与本机 8080 引擎`() {
        val defaults = DesktopSettings()
        assertEquals("http://127.0.0.1:8080", defaults.engineUrl)
        assertEquals("", defaults.token)
        assertFalse(defaults.darkTheme)
        assertTrue(defaults.autoRefresh)
        assertEquals(5, defaults.refreshIntervalSeconds)
        assertFalse(defaults.embedded)
        assertEquals(8080, defaults.embeddedPort)
    }

    @Test
    fun `命令行覆盖仅影响显式提供的字段`() {
        val saved = DesktopSettings(
            engineUrl = "http://10.0.0.2:8080",
            token = "old-token",
            refreshIntervalSeconds = 10,
            darkTheme = false,
            embedded = false,
            engineJarPath = "/old/serverguard.jar",
            workingDir = "/srv/mc",
            embeddedPort = 8080,
        )
        val merged = saved.mergedWith(
            LaunchArgs(engineUrl = "http://127.0.0.1:9090/", embedded = true, port = 0),
        )
        assertEquals("http://127.0.0.1:9090", merged.engineUrl)
        assertEquals("old-token", merged.token)
        assertEquals(10, merged.refreshIntervalSeconds)
        assertFalse(merged.darkTheme)
        assertTrue(merged.embedded)
        assertEquals("/old/serverguard.jar", merged.engineJarPath)
        assertEquals("/srv/mc", merged.workingDir)
        assertEquals(0, merged.embeddedPort)
    }

    @Test
    fun `命令行可清空 token 与覆盖 jar 路径`() {
        val saved = DesktopSettings(token = "old", engineJarPath = "/old.jar")
        val merged = saved.mergedWith(
            LaunchArgs(token = "", engineJar = "/new/serverguard.jar", port = 18080),
        )
        assertEquals("", merged.token)
        assertEquals("/new/serverguard.jar", merged.engineJarPath)
        assertEquals(18080, merged.embeddedPort)
    }

    @Test
    fun `normalized 修正越界间隔与端口`() {
        val normalized = DesktopSettings(
            engineUrl = " http://localhost:8080/// ",
            refreshIntervalSeconds = 9999,
            embeddedPort = 70000,
            engineJarPath = "  /x.jar ",
            workingDir = " /tmp ",
        ).normalized()
        assertEquals("http://localhost:8080", normalized.engineUrl)
        assertEquals(300, normalized.refreshIntervalSeconds)
        assertEquals(65535, normalized.embeddedPort)
        assertEquals("/x.jar", normalized.engineJarPath)
        assertEquals("/tmp", normalized.workingDir)
        assertEquals(1, DesktopSettings(refreshIntervalSeconds = -3).normalized().refreshIntervalSeconds)
    }

    @Test
    fun `toString 不泄露令牌`() {
        val text = DesktopSettings(token = "very-secret-token").toString()
        assertFalse(text.contains("very-secret-token"))
        assertTrue(text.contains("<redacted>"))
        assertFalse(DesktopSettings(token = "").toString().contains("<redacted>"))
    }

    @Test
    fun `Engine URL 与刷新间隔校验`() {
        assertNull(DesktopSettings.validateEngineUrl("http://127.0.0.1:8080"))
        assertNull(DesktopSettings.validateEngineUrl("https://guard.example.com/base"))
        assertTrue(DesktopSettings.validateEngineUrl("")!!.contains("不能为空"))
        assertTrue(DesktopSettings.validateEngineUrl("ftp://x")!!.contains("http"))
        assertTrue(DesktopSettings.validateEngineUrl("http://")!!.contains("主机名"))
        assertNull(DesktopSettings.validateRefreshInterval(1))
        assertNull(DesktopSettings.validateRefreshInterval(300))
        assertTrue(DesktopSettings.validateRefreshInterval(0)!!.contains("1–300"))
        assertTrue(DesktopSettings.validateRefreshInterval(301)!!.contains("1–300"))
    }

    @Test
    fun `设置文件读写往返并保留全部字段`(@TempDir tempDir: Path) {
        val store = SettingsStore(tempDir.resolve("nested").resolve("desktop-settings.json"))
        val settings = DesktopSettings(
            engineUrl = "http://127.0.0.1:18080",
            token = "persisted-token",
            autoRefresh = false,
            refreshIntervalSeconds = 12,
            darkTheme = false,
            embedded = true,
            engineJarPath = "/opt/aluer/serverguard.jar",
            workingDir = "/srv/minecraft",
            embeddedPort = 0,
        )
        store.save(settings)
        assertTrue(Files.isRegularFile(store.filePath()))
        val raw = Files.readString(store.filePath())
        assertTrue(raw.contains("\"engineUrl\": \"http://127.0.0.1:18080\""))
        assertTrue(raw.contains("\"token\": \"persisted-token\""))
        assertEquals(settings.normalized(), store.load())
    }

    @Test
    fun `POSIX 平台上设置文件权限收紧为仅所有者读写`(@TempDir tempDir: Path) {
        val path = tempDir.resolve("desktop-settings.json")
        val store = SettingsStore(path)
        store.save(DesktopSettings(token = "x"))
        val supportsPosix = runCatching { Files.getFileStore(path).supportsFileAttributeView("posix") }.getOrDefault(false)
        if (supportsPosix) {
            val perms = Files.getPosixFilePermissions(path)
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), perms)
        }
    }

    @Test
    fun `远程目标只在 REMOTE 且非回环时成立`() {
        assertTrue(
            DesktopSettings.isRemoteTarget(
                DesktopSettings(engineUrl = "http://192.168.1.10:8080", launchMode = DesktopSettings.MODE_REMOTE)
            )
        )
        assertFalse(
            DesktopSettings.isRemoteTarget(
                DesktopSettings(engineUrl = "http://127.0.0.1:8080", launchMode = DesktopSettings.MODE_REMOTE)
            )
        )
        assertFalse(
            DesktopSettings.isRemoteTarget(
                DesktopSettings(engineUrl = "http://192.168.1.10:8080", launchMode = DesktopSettings.MODE_LOCAL)
            )
        )
    }

    @Test
    fun `launchModeForUrl 按地址推断本地或远程`() {
        assertEquals(DesktopSettings.MODE_LOCAL, DesktopSettings.launchModeForUrl("http://127.0.0.1:8080"))
        assertEquals(DesktopSettings.MODE_LOCAL, DesktopSettings.launchModeForUrl("http://localhost:8080"))
        assertEquals(DesktopSettings.MODE_REMOTE, DesktopSettings.launchModeForUrl("http://10.0.0.5:8080"))
    }

    @Test
    fun `关闭时远程连接不停止远程服务端`() {
        assertFalse(
            DesktopSettings.shouldStopServersOnShutdown(
                DesktopSettings(engineUrl = "http://10.0.0.5:8080", launchMode = DesktopSettings.MODE_REMOTE)
            )
        )
        assertTrue(
            DesktopSettings.shouldStopServersOnShutdown(
                DesktopSettings(engineUrl = "http://127.0.0.1:8080", launchMode = DesktopSettings.MODE_LOCAL)
            )
        )
    }

    @Test
    fun `文件不存在与内容损坏时回退默认设置`(@TempDir tempDir: Path) {
        val missing = SettingsStore(tempDir.resolve("missing.json"))
        assertEquals(DesktopSettings(), missing.load())

        val broken = tempDir.resolve("broken.json")
        Files.writeString(broken, "{ not valid json")
        assertEquals(DesktopSettings(), SettingsStore(broken).load())
    }

    @Test
    fun `未知字段被忽略且旧文件可向前兼容`(@TempDir tempDir: Path) {
        val path = tempDir.resolve("desktop-settings.json")
        Files.writeString(
            path,
            """{"engineUrl":"http://127.0.0.1:9999","refreshIntervalSeconds":999,"unknownFutureField":true}""",
        )
        val loaded = SettingsStore(path).load()
        assertEquals("http://127.0.0.1:9999", loaded.engineUrl)
        assertEquals(300, loaded.refreshIntervalSeconds)
        assertFalse(loaded.darkTheme)
    }

    @Test
    fun `保存时不会遗留临时文件`(@TempDir tempDir: Path) {
        val store = SettingsStore(tempDir.resolve("settings.json"))
        store.save(DesktopSettings(token = "a"))
        store.save(DesktopSettings(token = "b"))
        val leftovers = Files.list(tempDir).use { stream ->
            stream.filter { it.fileName.toString().contains(".tmp-") }.count()
        }
        assertEquals(0L, leftovers)
        assertEquals("b", store.load().token)
    }
}
