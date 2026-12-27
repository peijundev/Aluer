package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.MinecraftConfig
import com.aluer.protocol.env.RconConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest

/**
 * MinecraftEnvironmentLoader 单元测试：用 @TempDir 构造真实目录结构，验证服务端 JAR 候选、
 * 插件列表、世界目录、日志尾部、Agent JAR 哈希、配置文件、端口/RCON 解析以及「只读扫描不修改文件」。
 */
class MinecraftEnvironmentLoaderTest {

    private val loader = MinecraftEnvironmentLoader()

    /** 在临时目录中搭建一个贴近真实 Paper 服务端的目录结构。 */
    private fun createServerDir(
        tempDir: Path,
        agentContent: String = "agent-content-v1"
    ): Path {
        val serverDir = Files.createDirectories(tempDir.resolve("minecraft"))
        Files.writeString(serverDir.resolve("server.jar"), "server-jar-bytes", StandardCharsets.UTF_8)
        Files.writeString(serverDir.resolve("paper-1.21.1-123.jar"), "paper-jar-bytes", StandardCharsets.UTF_8)
        // 普通库文件不应被当作服务端 JAR 候选
        Files.writeString(serverDir.resolve("utility-lib.jar"), "not-a-server", StandardCharsets.UTF_8)
        Files.writeString(serverDir.resolve("notes.txt"), "hello")

        val pluginsDir = Files.createDirectories(serverDir.resolve("plugins"))
        Files.writeString(pluginsDir.resolve("serverguard-agent.jar"), agentContent, StandardCharsets.UTF_8)
        Files.writeString(pluginsDir.resolve("EssentialsX-2.20.jar"), "essentials", StandardCharsets.UTF_8)
        Files.writeString(pluginsDir.resolve("plugin.yml"), "name: ignored")
        Files.createDirectories(pluginsDir.resolve("some-plugin"))

        val world = Files.createDirectories(serverDir.resolve("world"))
        Files.writeString(world.resolve("level.dat"), "level-data")
        val nether = Files.createDirectories(serverDir.resolve("world_nether"))
        Files.writeString(nether.resolve("level.dat"), "nether-level")

        val logsDir = Files.createDirectories(serverDir.resolve("logs"))
        Files.writeString(
            logsDir.resolve("latest.log"),
            listOf(
                "[12:00:00 INFO]: Starting minecraft server version 1.21.1",
                "[12:00:01 INFO]: Loading properties",
                "[12:00:02 INFO]: Done (1.234s)! For help, type \"help\""
            ).joinToString("\n") + "\n"
        )

        Files.writeString(
            serverDir.resolve("server.properties"),
            listOf(
                "#Minecraft server properties",
                "server-port=25566",
                "enable-rcon=true",
                "rcon.port=25580",
                "rcon.password=super-secret-rcon",
                "broadcast-rcon-to-ops=false",
                "motd=Aluer Test Server"
            ).joinToString("\n") + "\n"
        )
        Files.writeString(serverDir.resolve("bukkit.yml"), "settings:\n  allow-end: false\n")
        Files.writeString(serverDir.resolve("eula.txt"), "eula=true\n")
        return serverDir
    }

    private fun sha256Hex(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    @Test
    fun `scan builds complete snapshot from real directory`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        val config = MinecraftConfig(
            serverDir = serverDir.toString(),
            jarFile = "server.jar",
            rcon = RconConfig(host = "10.0.0.5", port = 25575, passwordRef = "RCON_PASSWORD")
        )

        val snapshot = loader.scan(serverDir, config)

        assertTrue(snapshot.serverDirExists)
        assertEquals(serverDir.toAbsolutePath().normalize(), snapshot.serverDir)

        // 服务端 JAR 候选：server.jar 与 paper-1.21.1-123.jar，utility-lib.jar 不入选
        assertEquals(listOf("paper-1.21.1-123.jar", "server.jar"), snapshot.serverJarCandidates.map { it.name })
        assertEquals("server.jar", snapshot.selectedServerJar?.name)
        assertEquals("server-jar-bytes".toByteArray().size.toLong(), snapshot.selectedServerJar?.sizeBytes)

        // 插件与 Agent
        assertTrue(snapshot.pluginsDirExists)
        assertEquals(listOf("EssentialsX-2.20.jar", "serverguard-agent.jar"), snapshot.pluginJars.map { it.name })
        assertEquals(2, snapshot.pluginJarCount)
        assertTrue(snapshot.agentJar.exists)
        assertEquals(serverDir.resolve("plugins/serverguard-agent.jar"), snapshot.agentJar.path)
        assertEquals(sha256Hex("agent-content-v1"), snapshot.agentJar.sha256)
        assertEquals(16L, snapshot.agentJar.sizeBytes)

        // 世界目录
        assertEquals(3, snapshot.worldDirectories.size)
        assertTrue(snapshot.worldDirectories.first { it.name == "world" }.exists)
        assertTrue(snapshot.worldDirectories.first { it.name == "world" }.hasLevelDat)
        assertTrue(snapshot.worldDirectories.first { it.name == "world_nether" }.hasLevelDat)
        assertFalse(snapshot.worldDirectories.first { it.name == "world_the_end" }.exists)
        assertFalse(snapshot.worldDirectories.first { it.name == "world_the_end" }.hasLevelDat)
        assertTrue(snapshot.hasGeneratedWorld())

        // 日志
        val log = snapshot.latestLog
        assertNotNull(log)
        assertEquals(serverDir.resolve("logs/latest.log"), log!!.path)
        assertEquals(3, log.tailLines.size)
        assertTrue(log.tailLines.last().contains("Done (1.234s)"))
        assertFalse(log.truncated)
        assertTrue(log.tailSummary.contains("Starting minecraft server"))

        // 配置文件
        val configMap = snapshot.configFiles.associateBy { it.name }
        assertTrue(configMap.getValue("server.properties").exists)
        assertTrue(configMap.getValue("bukkit.yml").exists)
        assertTrue(configMap.getValue("eula.txt").exists)
        assertFalse(configMap.getValue("spigot.yml").exists)
        assertNull(configMap.getValue("spigot.yml").sizeBytes)
        assertNotNull(configMap.getValue("server.properties").sizeBytes)

        // 端口与 RCON
        assertEquals(25566, snapshot.port)
        val rcon = snapshot.rcon
        assertEquals("10.0.0.5", rcon.host)
        assertEquals(25580, rcon.port)
        assertEquals(true, rcon.enabledInServerProperties)
        assertTrue(rcon.passwordConfigured)
        assertEquals("RCON_PASSWORD", rcon.passwordRef)
        assertEquals(false, rcon.broadcastToOps)

        // 快照任何字段都不应包含明文 RCON 密码
        assertFalse(snapshot.toString().contains("super-secret-rcon"))
        assertFalse(rcon.toString().contains("super-secret-rcon"))
        assertFalse(snapshot.warnings.any { it.contains("super-secret-rcon") })
    }

    @Test
    fun `selects paper jar when configured jar file is missing`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        Files.delete(serverDir.resolve("server.jar"))
        val config = MinecraftConfig(serverDir = serverDir.toString(), jarFile = "server.jar")

        val snapshot = loader.scan(serverDir, config)

        assertEquals(listOf("paper-1.21.1-123.jar"), snapshot.serverJarCandidates.map { it.name })
        assertEquals("paper-1.21.1-123.jar", snapshot.selectedServerJar?.name)
    }

    @Test
    fun `configured custom jar file is included and selected even without known keyword`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        Files.writeString(serverDir.resolve("mylobby.jar"), "custom-jar")

        val snapshot = loader.scan(
            serverDir,
            MinecraftConfig(serverDir = serverDir.toString(), jarFile = "mylobby.jar")
        )

        assertEquals("mylobby.jar", snapshot.selectedServerJar?.name)
        assertTrue(snapshot.serverJarCandidates.any { it.name == "mylobby.jar" })
    }

    @Test
    fun `missing server directory yields non throwing snapshot with warnings`(@TempDir tempDir: Path) {
        val missing = tempDir.resolve("no-such-server")
        val config = MinecraftConfig(serverDir = missing.toString(), port = 25570)

        val snapshot = loader.scan(missing, config)

        assertFalse(snapshot.serverDirExists)
        assertNull(snapshot.selectedServerJar)
        assertTrue(snapshot.serverJarCandidates.isEmpty())
        assertFalse(snapshot.pluginsDirExists)
        assertFalse(snapshot.agentJar.exists)
        assertNull(snapshot.agentJar.sha256)
        assertNull(snapshot.latestLog)
        assertEquals(25570, snapshot.port)
        assertTrue(snapshot.warnings.any { it.contains("不存在") })
    }

    @Test
    fun `profile with blank server dir yields missing snapshot`() {
        val profile = EnvironmentProfile(id = "no-server")

        val snapshot = loader.load(profile)

        assertFalse(snapshot.serverDirExists)
        assertTrue(snapshot.warnings.any { it.contains("未配置") })
    }

    @Test
    fun `missing agent jar is reported`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        Files.delete(serverDir.resolve("plugins/serverguard-agent.jar"))

        val snapshot = loader.scan(serverDir)

        assertFalse(snapshot.agentJar.exists)
        assertNull(snapshot.agentJar.sha256)
        assertNull(snapshot.agentJar.sizeBytes)
        assertEquals(serverDir.resolve("plugins/serverguard-agent.jar"), snapshot.agentJar.path)
        // 其他插件仍在
        assertEquals(listOf("EssentialsX-2.20.jar"), snapshot.pluginJars.map { it.name })
    }

    @Test
    fun `log tail is limited by bytes and lines and drops partial first line`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        val lines = (1..100).map { i -> "line-$i " + "x".repeat(5) }
        Files.writeString(serverDir.resolve("logs/latest.log"), lines.joinToString("\n") + "\n")
        val smallLoader = MinecraftEnvironmentLoader(maxLogTailBytes = 120, maxLogTailLines = 3)

        val snapshot = smallLoader.scan(serverDir)
        val log = snapshot.latestLog
        assertNotNull(log)
        assertEquals(3, log!!.tailLines.size)
        assertTrue(log.truncated)
        assertEquals("line-100 xxxxx", log.tailLines.last())
        assertEquals("line-99 xxxxx", log.tailLines[1])
        assertEquals("line-98 xxxxx", log.tailLines[0])
        assertTrue(log.sizeBytes > 120)
    }

    @Test
    fun `latest log falls back to newest log file in logs directory`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        val logsDir = serverDir.resolve("logs")
        Files.delete(logsDir.resolve("latest.log"))
        val oldFile = Files.writeString(logsDir.resolve("server-old.log"), "old-line\n")
        val newFile = Files.writeString(logsDir.resolve("server-new.log"), "newest-line\n")
        val now = System.currentTimeMillis()
        Files.setLastModifiedTime(oldFile, FileTime.fromMillis(now - 60_000))
        Files.setLastModifiedTime(newFile, FileTime.fromMillis(now))

        val snapshot = loader.scan(serverDir)

        assertEquals(newFile.toAbsolutePath().normalize(), snapshot.latestLog?.path)
        assertEquals(listOf("newest-line"), snapshot.latestLog?.tailLines)
    }

    @Test
    fun `invalid server properties port falls back to profile port with warning`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        Files.writeString(
            serverDir.resolve("server.properties"),
            "server-port=not-a-port\nrcon.port=99999\n"
        )

        val snapshot = loader.scan(serverDir, MinecraftConfig(serverDir = serverDir.toString(), port = 25577))

        assertEquals(25577, snapshot.port)
        assertTrue(snapshot.warnings.any { it.contains("server-port 非法") })
        assertTrue(snapshot.warnings.any { it.contains("rcon.port 非法") })
        // server.properties 缺少 rcon 配置时的默认值
        assertEquals(25575, snapshot.rcon.port)
        assertNull(snapshot.rcon.enabledInServerProperties)
        assertFalse(snapshot.rcon.passwordConfigured)
    }

    @Test
    fun `scan does not modify any server file`(@TempDir tempDir: Path) {
        val serverDir = createServerDir(tempDir)
        val before = Files.walk(serverDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.toList().associate { path ->
                path to (Files.size(path) to Files.readAllBytes(path).toList())
            }
        }
        val beforeModified = before.keys.associateWith { Files.getLastModifiedTime(it) }

        loader.scan(serverDir)
        loader.load(EnvironmentProfile(id = "readonly").copy(minecraft = MinecraftConfig(serverDir = serverDir.toString())))

        val after = Files.walk(serverDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.toList().associate { path ->
                path to (Files.size(path) to Files.readAllBytes(path).toList())
            }
        }
        assertEquals(before, after, "扫描不应新增/删除/修改任何服务端文件")
        for ((path, mtime) in beforeModified) {
            assertEquals(mtime, Files.getLastModifiedTime(path), "扫描不应修改文件时间：$path")
        }
    }
}
