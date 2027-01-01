package com.aluer.desktop.config

import com.aluer.desktop.cli.LaunchArgs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StartupModeTest {
    @Test
    fun `默认设置推断为本地模式`() {
        val settings = DesktopSettings().normalized()
        assertEquals(DesktopSettings.MODE_LOCAL, settings.launchMode)
        assertFalse(settings.verbose)
    }

    @Test
    fun `远程地址推断为 REMOTE 且显式 local 覆盖`() {
        assertEquals(
            DesktopSettings.MODE_REMOTE,
            DesktopSettings.normalizeLaunchMode("", "https://guard.example.com"),
        )
        assertEquals(
            DesktopSettings.MODE_LOCAL,
            DesktopSettings.normalizeLaunchMode("local", "https://guard.example.com"),
        )
        val remote = DesktopSettings(engineUrl = "https://guard.example.com").mergedWith(LaunchArgs())
        assertEquals(DesktopSettings.MODE_REMOTE, remote.launchMode)
        val local = DesktopSettings(engineUrl = "https://guard.example.com").mergedWith(
            LaunchArgs(launchMode = DesktopSettings.MODE_LOCAL, embedded = true),
        )
        assertEquals(DesktopSettings.MODE_LOCAL, local.launchMode)
    }

    @Test
    fun `GUI 启动时保留已保存的远程目标否则使用本地引擎`() {
        val remoteStored = DesktopSettings(
            engineUrl = "http://192.168.1.50:8080",
            token = "remote-token",
            launchMode = DesktopSettings.MODE_REMOTE,
            darkTheme = false,
        )
        val remote = DesktopSettings.resolveInitialSettings(remoteStored, "http://127.0.0.1:18080", "local-token")
        assertEquals("http://192.168.1.50:8080", remote.engineUrl)
        assertEquals("remote-token", remote.token)
        assertEquals(DesktopSettings.MODE_REMOTE, remote.launchMode)
        assertFalse(remote.darkTheme)

        val localStored = DesktopSettings(engineUrl = "http://127.0.0.1:8080", token = "old", launchMode = DesktopSettings.MODE_REMOTE)
        val local = DesktopSettings.resolveInitialSettings(localStored, "http://127.0.0.1:18080", "local-token")
        assertEquals("http://127.0.0.1:18080", local.engineUrl)
        assertEquals("local-token", local.token)
        assertEquals(DesktopSettings.MODE_LOCAL, local.launchMode)
    }

    @Test
    fun `解析 local remote verbose 与 agent-jar 参数`() {
        val parsed = LaunchArgs.parse(
            arrayOf("--local", "--verbose", "--agent-jar", "/opt/aluer/serverguard-agent.jar"),
        )
        assertTrue(parsed.embedded)
        assertEquals("LOCAL", parsed.launchMode)
        assertTrue(parsed.verbose)
        assertEquals("/opt/aluer/serverguard-agent.jar", parsed.agentJar)

        val remote = LaunchArgs.parse(arrayOf("--remote", "--engine-url=https://remote.example"))
        assertEquals("REMOTE", remote.launchMode)
        val merged = DesktopSettings().mergedWith(remote)
        assertEquals(DesktopSettings.MODE_REMOTE, merged.launchMode)
        assertEquals("https://remote.example", merged.engineUrl)
    }
}
