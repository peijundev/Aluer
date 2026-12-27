package com.aluer.desktop.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** 命令行参数解析测试，覆盖空格/等号两种写法、布尔开关、非法值与未知参数。 */
class LaunchArgsTest {
    @Test
    fun `空参数返回全默认值`() {
        val parsed = LaunchArgs.parse(emptyArray())
        assertNull(parsed.engineUrl)
        assertNull(parsed.token)
        assertFalse(parsed.embedded)
        assertNull(parsed.engineJar)
        assertNull(parsed.port)
    }

    @Test
    fun `解析全部空格分隔参数`() {
        val parsed = LaunchArgs.parse(
            arrayOf(
                "--engine-url", "http://127.0.0.1:9000/",
                "--token", "tok-abc",
                "--embedded",
                "--engine-jar", "/opt/aluer/serverguard.jar",
                "--port", "18080",
            ),
        )
        assertEquals("http://127.0.0.1:9000", parsed.engineUrl)
        assertEquals("tok-abc", parsed.token)
        assertTrue(parsed.embedded)
        assertEquals("/opt/aluer/serverguard.jar", parsed.engineJar)
        assertEquals(18080, parsed.port)
    }

    @Test
    fun `解析等号写法且 token 内含等号不被截断`() {
        val parsed = LaunchArgs.parse(
            arrayOf(
                "--engine-url=https://guard.example.com/base/",
                "--token=abc=def==",
                "--embedded=true",
                "--engine-jar=/srv/serverguard.jar",
                "--port=0",
            ),
        )
        assertEquals("https://guard.example.com/base", parsed.engineUrl)
        assertEquals("abc=def==", parsed.token)
        assertTrue(parsed.embedded)
        assertEquals("/srv/serverguard.jar", parsed.engineJar)
        assertEquals(0, parsed.port)
    }

    @Test
    fun `embedded 支持显式 false 且空 token 可显式清空`() {
        val parsed = LaunchArgs.parse(arrayOf("--embedded=false", "--token="))
        assertFalse(parsed.embedded)
        assertEquals("", parsed.token)
    }

    @Test
    fun `port 边界值合法`() {
        assertEquals(0, LaunchArgs.parse(arrayOf("--port", "0")).port)
        assertEquals(65535, LaunchArgs.parse(arrayOf("--port=65535")).port)
    }

    @Test
    fun `未知参数抛出带用法提示的异常`() {
        val error = assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--bogus", "1")) }
        assertTrue(error.message!!.contains("未知参数"))
        assertTrue(error.message!!.contains("--embedded"))
    }

    @Test
    fun `缺少参数值抛出异常`() {
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--engine-url")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--token")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--engine-jar")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--port")) }
    }

    @Test
    fun `非法端口与非法 URL 被拒绝`() {
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--port", "-1")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--port", "65536")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--port", "abc")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--engine-url", "ws://localhost:8080")) }
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--engine-url", "localhost:8080")) }
    }

    @Test
    fun `非法 embedded 值被拒绝`() {
        assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--embedded=maybe")) }
    }

    @Test
    fun `help 抛出用法文本`() {
        val error = assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("--help")) }
        assertTrue(error.message!!.contains("用法:"))
        val short = assertThrows<IllegalArgumentException> { LaunchArgs.parse(arrayOf("-h")) }
        assertTrue(short.message!!.contains("--engine-url"))
    }
}
