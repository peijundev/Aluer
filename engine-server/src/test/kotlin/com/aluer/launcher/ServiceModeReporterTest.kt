package com.aluer.launcher

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServiceModeReporterTest {
    @Test
    fun `监听通配地址时输出局域网地址 令牌和远程操作步骤`() {
        val materials = ServiceModeReporter.buildMaterials(
            port = 18080,
            bindAddress = "0.0.0.0",
            token = "service-token-abc",
            tokenSource = ServiceModeBootstrap.SOURCE_GENERATED,
            lanHosts = listOf("192.168.1.10", "10.0.0.5"),
        )
        assertEquals("http://192.168.1.10:18080", materials.engineUrl)
        assertEquals("http://127.0.0.1:18080", materials.localUrl)
        assertEquals("service-token-abc", materials.token)
        assertTrue(materials.warnings.isEmpty())

        val text = ServiceModeReporter.formatMaterials(materials)
        assertTrue(text.contains("SVC=1"))
        assertTrue(text.contains("http://192.168.1.10:18080"))
        assertTrue(text.contains("http://127.0.0.1:18080"))
        assertTrue(text.contains("service-token-abc"))
        assertTrue(text.contains("连接已有引擎"))
        assertTrue(text.contains("TCP 18080"))
    }

    @Test
    fun `仅绑定回环地址时给出无法远程访问警告`() {
        val materials = ServiceModeReporter.buildMaterials(
            port = 8080,
            bindAddress = "127.0.0.1",
            token = "token",
            tokenSource = ServiceModeBootstrap.SOURCE_ENVIRONMENT,
            lanHosts = listOf("192.168.1.10"),
        )
        assertEquals("http://127.0.0.1:8080", materials.engineUrl)
        assertTrue(materials.warnings.any { it.contains("仅监听回环地址") })
        assertTrue(ServiceModeReporter.formatMaterials(materials).contains("server.address=0.0.0.0"))
    }

    @Test
    fun `通配绑定但没有局域网地址时回退回环并提示`() {
        val materials = ServiceModeReporter.buildMaterials(
            port = 8080,
            bindAddress = "",
            token = "token",
            tokenSource = ServiceModeBootstrap.SOURCE_PERSISTED,
            lanHosts = emptyList(),
        )
        assertEquals("http://127.0.0.1:8080", materials.engineUrl)
        assertTrue(materials.warnings.any { it.contains("未检测到可用局域网") })
    }

    @Test
    fun `指定监听地址时直接输出该地址且空令牌产生警告`() {
        val materials = ServiceModeReporter.buildMaterials(
            port = 9090,
            bindAddress = "192.168.50.8",
            token = "",
            tokenSource = "",
            lanHosts = listOf("10.0.0.5"),
        )
        assertEquals("http://192.168.50.8:9090", materials.engineUrl)
        assertEquals("http://127.0.0.1:9090", materials.localUrl)
        assertTrue(materials.warnings.any { it.contains("未解析到 API 访问令牌") })
        assertEquals("未提供", materials.tokenSource)
        assertFalse(ServiceModeReporter.formatMaterials(materials).contains("server.address=0.0.0.0"))
    }
}
