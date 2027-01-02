package com.aluer.deploy

import com.aluer.config.ServerGuardConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * AgentDeployService 单元测试（协议 v2 部署模型）。
 *
 * 覆盖：从外部 serverguard-agent.jar 复制部署、SHA-256 校验边车、plugin.yml 版本/主类解析、
 * 已是最新时跳过覆盖、源 JAR 缺失/目录缺失/文件名为空等失败场景，以及 needsDeploy 判断。
 */
class AgentDeployServiceTest {

    private fun createAgentJar(target: Path, version: String = "7.1.0", marker: String = "v2") {
        Files.createDirectories(target.parent)
        val pluginYml = """
            name: AluerServerGuardAgent
            version: $version
            main: com.aluer.agent.plugin.AluerPlugin
            api-version: '1.12'
        """.trimIndent()
        JarOutputStream(Files.newOutputStream(target)).use { jos ->
            jos.putNextEntry(JarEntry("plugin.yml"))
            jos.write(pluginYml.toByteArray(Charsets.UTF_8))
            jos.closeEntry()
            jos.putNextEntry(JarEntry("marker.txt"))
            jos.write(marker.toByteArray(Charsets.UTF_8))
            jos.closeEntry()
        }
    }

    private fun serviceWithSource(sourceJar: Path): AgentDeployService {
        val config = ServerGuardConfig()
        config.minecraft.agentJarPath = sourceJar.toString()
        return AgentDeployService(config)
    }

    @Test
    fun `deployTo copies jar and writes checksum sidecar with plugin metadata`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source, version = "7.1.0")
        val service = serviceWithSource(source)
        val workingDir = tempDir.resolve("minecraft").also { Files.createDirectories(it) }

        val result = service.deployTo(workingDir, "serverguard-agent.jar")

        assertTrue(result.isSuccess, result.message)
        val target = workingDir.resolve("plugins/serverguard-agent.jar")
        assertTrue(Files.isRegularFile(target))
        assertEquals("7.1.0", result.version)
        assertEquals("com.aluer.agent.plugin.AluerPlugin", result.mainClass)
        assertNotNull(result.sha256)
        assertEquals(64, result.sha256!!.length)
        assertTrue(result.targetPath!!.endsWith("plugins/serverguard-agent.jar"))

        val sidecar = workingDir.resolve("plugins/serverguard-agent.jar.sha256")
        assertTrue(Files.isRegularFile(sidecar))
        assertTrue(Files.readString(sidecar).startsWith(result.sha256!!))
        // 部署内容与源 JAR 字节完全一致
        assertTrue(Files.readAllBytes(source).contentEquals(Files.readAllBytes(target)))
    }

    @Test
    fun `deployTo skips copy when deployed jar already matches source`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source)
        val service = serviceWithSource(source)
        val workingDir = tempDir.resolve("minecraft").also { Files.createDirectories(it) }

        val first = service.deployTo(workingDir, "serverguard-agent.jar")
        val target = workingDir.resolve("plugins/serverguard-agent.jar")
        val firstModified = Files.getLastModifiedTime(target)
        val second = service.deployTo(workingDir, "serverguard-agent.jar")

        assertTrue(first.isSuccess && second.isSuccess)
        assertEquals(first.sha256, second.sha256)
        assertEquals(firstModified, Files.getLastModifiedTime(target))
        assertTrue(second.message.contains("已是最新"))
    }

    @Test
    fun `deployTo overwrites when source jar changes`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source, version = "7.1.0", marker = "old")
        val service = serviceWithSource(source)
        val workingDir = tempDir.resolve("minecraft").also { Files.createDirectories(it) }

        val first = service.deployTo(workingDir, "serverguard-agent.jar")
        createAgentJar(source, version = "5.3.0", marker = "new")
        val second = service.deployTo(workingDir, "serverguard-agent.jar")

        assertTrue(first.isSuccess && second.isSuccess)
        assertNotEquals(first.sha256, second.sha256)
        assertEquals("5.3.0", second.version)
        assertTrue(
            Files.readAllBytes(source).contentEquals(
                Files.readAllBytes(workingDir.resolve("plugins/serverguard-agent.jar"))
            )
        )
    }

    @Test
    fun `deployTo fails with clear message when configured source jar missing`(@TempDir tempDir: Path) {
        val config = ServerGuardConfig()
        config.minecraft.agentJarPath = tempDir.resolve("not-exists/serverguard-agent.jar").toString()
        val service = AgentDeployService(config)
        val workingDir = tempDir.resolve("mc").also { Files.createDirectories(it) }

        val result = service.deployTo(workingDir, "serverguard-agent.jar")

        assertFalse(result.isSuccess)
        assertTrue(result.message.contains("未找到 Agent 插件 JAR"))
        assertNull(result.targetPath)
        assertNull(service.resolveAgentJar())
    }

    @Test
    fun `deployTo fails when working dir missing`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source)
        val service = serviceWithSource(source)
        val result = service.deployTo(tempDir.resolve("not-exists"), "serverguard-agent.jar")
        assertFalse(result.isSuccess)
        assertNotNull(result.message)
    }

    @Test
    fun `deployTo fails when jar name blank`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source)
        val service = serviceWithSource(source)
        val result = service.deployTo(tempDir, "")
        assertFalse(result.isSuccess)
        assertTrue(result.message.contains("文件名为空"))
    }

    @Test
    fun `resolveAgentJar prefers configured path`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("configured/serverguard-agent.jar")
        createAgentJar(source)
        val service = serviceWithSource(source)
        assertEquals(source, service.resolveAgentJar())
    }

    @Test
    fun `isUpToDate reflects deployed content hash`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source)
        val service = serviceWithSource(source)
        val workingDir = tempDir.resolve("mc").also { Files.createDirectories(it) }

        assertFalse(service.isUpToDate(workingDir, "serverguard-agent.jar", source))
        service.deployTo(workingDir, "serverguard-agent.jar")
        assertTrue(service.isUpToDate(workingDir, "serverguard-agent.jar", source))
        assertFalse(service.isUpToDate(null, "serverguard-agent.jar", source))
        assertFalse(service.isUpToDate(workingDir, "", source))
    }

    @Test
    fun `needsDeploy only returns true when agent jar missing`(@TempDir tempDir: Path) {
        assertFalse(AgentDeployService.needsDeploy(null, "serverguard-agent.jar"))
        assertFalse(AgentDeployService.needsDeploy(tempDir, ""))
        assertTrue(AgentDeployService.needsDeploy(tempDir, "serverguard-agent.jar"))
        val plugins = tempDir.resolve("plugins")
        Files.createDirectories(plugins)
        Files.createFile(plugins.resolve("serverguard-agent.jar"))
        assertFalse(AgentDeployService.needsDeploy(tempDir, "serverguard-agent.jar"))
    }

    @Test
    fun `deploy uses directory resolver and config jar name`(@TempDir tempDir: Path) {
        val source = tempDir.resolve("dist/serverguard-agent.jar")
        createAgentJar(source, version = "7.1.0")
        val mcDir = tempDir.resolve("mc").also { Files.createDirectories(it) }
        val config = ServerGuardConfig()
        config.minecraft.workingDir = mcDir.toString()
        config.minecraft.agentJarPath = source.toString()
        config.minecraft.agentJarName = "custom-agent.jar"
        val service = AgentDeployService(config)

        val result = service.deploy()

        assertTrue(result.isSuccess, result.message)
        assertTrue(Files.isRegularFile(mcDir.resolve("plugins/custom-agent.jar")))
        assertEquals("7.1.0", result.version)
    }
}
