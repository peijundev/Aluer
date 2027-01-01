package com.aluer.launcher

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AluerStartupProfilesTest {
    @Test
    fun `显式 Spring Profile 始终优先`() {
        val fromArg = AluerStartupProfiles.resolve(
            args = arrayOf("--spring.profiles.active=dev,desktop", "--gui"),
            env = emptyMap(),
            systemProperty = null,
            displayAvailable = false,
            ttyAttached = false,
        )
        assertEquals(emptyList<String>(), fromArg.profiles)
        assertEquals(listOf("--spring.profiles.active=dev,desktop"), fromArg.args)
        assertEquals("--gui", fromArg.uiFlag)

        val fromEnv = AluerStartupProfiles.resolve(
            args = arrayOf("--headless"),
            env = mapOf("SPRING_PROFILES_ACTIVE" to "dev,cli"),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = true,
        )
        assertEquals(emptyList<String>(), fromEnv.profiles)
        assertEquals(emptyList<String>(), fromEnv.args)

        val fromProperty = AluerStartupProfiles.resolve(
            args = emptyArray(),
            env = emptyMap(),
            systemProperty = "dev",
            displayAvailable = true,
            ttyAttached = true,
        )
        assertEquals(emptyList<String>(), fromProperty.profiles)
    }

    @Test
    fun `识别显式 server Profile 以触发令牌准备`() {
        assertTrue(AluerStartupProfiles.requestsServerProfile(arrayOf("--spring.profiles.active=server"), emptyMap(), null))
        assertTrue(AluerStartupProfiles.requestsServerProfile(arrayOf("--spring.profiles.active=dev,server"), emptyMap(), null))
        assertTrue(AluerStartupProfiles.requestsServerProfile(arrayOf("--spring.profiles.active", "server"), emptyMap(), null))
        assertTrue(AluerStartupProfiles.requestsServerProfile(emptyArray(), mapOf("SPRING_PROFILES_ACTIVE" to "server"), null))
        assertTrue(AluerStartupProfiles.requestsServerProfile(emptyArray(), emptyMap(), "server"))
        assertFalse(AluerStartupProfiles.requestsServerProfile(arrayOf("--spring.profiles.active=desktop"), emptyMap(), null))
        assertFalse(AluerStartupProfiles.requestsServerProfile(emptyArray(), emptyMap(), null))
    }

    @Test
    fun `旧 UI 开关映射为 desktop cli server 并剥离参数`() {
        val gui = AluerStartupProfiles.resolve(
            args = arrayOf("--gui", "--server.port=18080"),
            env = emptyMap(),
            systemProperty = null,
            displayAvailable = false,
            ttyAttached = false,
        )
        assertEquals(listOf("desktop"), gui.profiles)
        assertEquals(listOf("--server.port=18080"), gui.args)
        assertEquals("--gui", gui.uiFlag)

        val cli = AluerStartupProfiles.resolve(
            args = arrayOf("--cli"),
            env = emptyMap(),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = false,
        )
        assertEquals(listOf("cli"), cli.profiles)

        val headlessTty = AluerStartupProfiles.resolve(
            args = arrayOf("--headless"),
            env = emptyMap(),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = true,
        )
        assertEquals(listOf("cli"), headlessTty.profiles)

        val headlessNoTty = AluerStartupProfiles.resolve(
            args = arrayOf("--no-gui"),
            env = emptyMap(),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = false,
        )
        assertEquals(listOf("server"), headlessNoTty.profiles)
    }

    @Test
    fun `无开关时按图形环境与 TTY 自动选择 Profile`() {
        val desktop = AluerStartupProfiles.resolve(emptyArray(), emptyMap(), null, true, true)
        assertEquals(listOf("desktop"), desktop.profiles)
        assertNull(desktop.uiFlag)

        val cli = AluerStartupProfiles.resolve(emptyArray(), emptyMap(), null, false, true)
        assertEquals(listOf("cli"), cli.profiles)

        val server = AluerStartupProfiles.resolve(emptyArray(), emptyMap(), null, false, false)
        assertEquals(listOf("server"), server.profiles)
    }

    @Test
    fun `SVC=1 强制进入无头服务模式并优先于图形环境与显式 Profile`() {
        val resolved = AluerStartupProfiles.resolve(
            args = arrayOf("--gui", "--spring.profiles.active=desktop", "--server.port=18080", "--spring.profiles.active", "cli"),
            env = mapOf("SVC" to "1"),
            systemProperty = "desktop",
            displayAvailable = true,
            ttyAttached = true,
        )
        assertTrue(resolved.serviceMode)
        assertEquals(listOf("server"), resolved.profiles)
        assertEquals(listOf("--server.port=18080"), resolved.args)
        assertEquals("--gui", resolved.uiFlag)

        val normal = AluerStartupProfiles.resolve(emptyArray(), emptyMap(), null, true, true)
        assertTrue(!normal.serviceMode)
        assertEquals(listOf("desktop"), normal.profiles)
    }

    @Test
    fun `强制无头环境变量覆盖图形显示探测`() {
        val forced = AluerStartupProfiles.resolve(
            args = emptyArray(),
            env = mapOf("ALUER_HEADLESS" to "true"),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = false,
        )
        assertEquals(listOf("server"), forced.profiles)
        assertTrue(forced.args.isEmpty())
    }

    @Test
    fun `GUI=0 强制进入 CLI 负责初始化`() {
        // 即使存在可用图形显示与 TTY，GUI=0 也必须走 CLI
        val disabled = AluerStartupProfiles.resolve(
            args = emptyArray(),
            env = mapOf("GUI" to "0"),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = true,
        )
        assertEquals(listOf("cli"), disabled.profiles)

        // 无 TTY 时 GUI=0 仍交给 CLI 进行初始化引导
        val disabledNoTty = AluerStartupProfiles.resolve(
            args = emptyArray(),
            env = mapOf("GUI" to "0"),
            systemProperty = null,
            displayAvailable = true,
            ttyAttached = false,
        )
        assertEquals(listOf("cli"), disabledNoTty.profiles)

        // GUI=false / ALUER_GUI=0 同样禁用 GUI
        assertEquals(
            listOf("cli"),
            AluerStartupProfiles.resolve(emptyArray(), mapOf("GUI" to "false"), null, true, true).profiles,
        )
        assertEquals(
            listOf("cli"),
            AluerStartupProfiles.resolve(emptyArray(), mapOf("ALUER_GUI" to "0"), null, true, true).profiles,
        )

        // GUI=0 优先于 --gui，但仍不覆盖显式 Spring Profile
        assertEquals(
            listOf("cli"),
            AluerStartupProfiles.resolve(arrayOf("--gui"), mapOf("GUI" to "0"), null, true, true).profiles,
        )
        assertEquals(
            emptyList<String>(),
            AluerStartupProfiles.resolve(
                arrayOf("--spring.profiles.active=dev,desktop"),
                mapOf("GUI" to "0"),
                null,
                true,
                true,
            ).profiles,
        )
    }
}
