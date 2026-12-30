package com.aluer.deploy

import com.aluer.config.ServerGuardConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** 验证内嵌 Agent 释放到 tools/ 后，AgentDeployService 能从 tools 目录优先解析。 */
class ExtractedAgentResolutionTest {

    @Test
    fun `resolves bukkit and platform agents from tools dir without explicit paths`(@TempDir tempDir: Path) {
        val toolsDir = tempDir.resolve("tools").also { Files.createDirectories(it) }
        val bukkit = toolsDir.resolve("aluer-serverutility-agent-bukkit.jar").also { Files.writeString(it, "bukkit") }
        val fabric = toolsDir.resolve("aluer-serverutility-agent-fabric-1.21.1.jar").also { Files.writeString(it, "fabric") }
        val forge = toolsDir.resolve("aluer-serverutility-agent-forge-1.21.1.jar").also { Files.writeString(it, "forge") }
        val neo = toolsDir.resolve("aluer-serverutility-agent-neoforge-1.21.1.jar").also { Files.writeString(it, "neoforge") }
        val previous = System.getProperty(com.aluer.paths.AluerPaths.TOOLS_DIR_PROPERTY)
        try {
            System.setProperty(com.aluer.paths.AluerPaths.TOOLS_DIR_PROPERTY, toolsDir.toString())
            val service = AgentDeployService(ServerGuardConfig())
            assertEquals(bukkit, service.resolveAgentJar())
            assertEquals(fabric, service.resolvePlatformAgentJar("fabric", "1.21.1"))
            assertEquals(forge, service.resolvePlatformAgentJar("forge", "1.21.1"))
            assertEquals(neo, service.resolvePlatformAgentJar("neoforge", "1.21.1"))
        } finally {
            if (previous == null) System.clearProperty(com.aluer.paths.AluerPaths.TOOLS_DIR_PROPERTY)
            else System.setProperty(com.aluer.paths.AluerPaths.TOOLS_DIR_PROPERTY, previous)
        }
    }
}
