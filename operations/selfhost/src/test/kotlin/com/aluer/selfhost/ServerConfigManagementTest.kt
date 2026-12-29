package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.deploy.AgentDeployService
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.protocol.server.ServerCreateInstanceRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO

class ServerConfigManagementTest {

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color(30, 144, 255)
        g.fillRect(0, 0, width, height)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    private fun manager(temp: Path): ServerInstanceManager {
        val store = ServerInstanceStore(
            path = temp.resolve("data/state/instances.json"),
            serverRoot = temp.resolve("server"),
            legacyStateFile = temp.resolve("data/selfhost.json"),
        )
        val deployConfig = ServerGuardConfig()
        val instanceManager = ServerInstanceManager(
            store = store,
            config = ServerGuardConfig().also { it.selfhost.setEnabled(true) },
            paperApiClient = PaperApiClient(apiBaseUrl = "http://127.0.0.1:1/v3"),
            downloadService = PaperDownloadService(),
            eulaService = EulaService(cacheDir = temp.resolve("cache")),
            serverPropertiesStore = ServerPropertiesStore(),
            pluginProvisioner = AgentPluginProvisioner(AgentDeployService(deployConfig)),
            logPublisher = {},
        )
        instanceManager.createInstance(
            ServerCreateInstanceRequest(name = "Lobby", memoryMb = 1024, serverPort = 26001, rconPort = 26011),
        )
        return instanceManager
    }

    @Test
    fun `updates motd online-mode and other server properties with validation`(@TempDir temp: Path) {
        val manager = manager(temp)
        val initial = manager.getServerConfig("lobby")
        assertEquals("A Minecraft Server", initial.entries.first { it.key == "motd" }.value)
        assertEquals("true", initial.entries.first { it.key == "online-mode" }.value)

        val updated = manager.updateServerConfig(
            "lobby",
            ServerConfigUpdateRequest(
                properties = linkedMapOf(
                    "motd" to "欢迎来到 Aluer 生存服\n第二行介绍",
                    "online-mode" to "false",
                    "max-players" to "50",
                    "difficulty" to "hard",
                    "white-list" to "true",
                ),
            ),
        )
        assertEquals("saved", updated.status)
        assertFalse(updated.restartRequired)
        assertEquals(
            setOf("motd", "online-mode", "max-players", "difficulty", "white-list"),
            updated.changedKeys.toSet(),
        )
        val config = updated.config
        assertEquals("欢迎来到 Aluer 生存服\n第二行介绍", config.entries.first { it.key == "motd" }.value)
        assertEquals("false", config.entries.first { it.key == "online-mode" }.value)
        assertEquals("50", config.entries.first { it.key == "max-players" }.value)
        assertEquals("hard", config.entries.first { it.key == "difficulty" }.value)
        assertEquals("true", config.entries.first { it.key == "white-list" }.value)

        // 文件写入使用转义换行并保留其他键（含受保护的 RCON 配置）
        val propsFile = temp.resolve("server/lobby/server.properties")
        assertTrue(Files.isRegularFile(propsFile))
        val text = Files.readString(propsFile)
        assertTrue(text.contains("motd=欢迎来到 Aluer 生存服\\n第二行介绍"))
        assertTrue(text.contains("online-mode=false"))

        // 受保护键不允许修改
        val protectedError = assertThrows(SetupValidationException::class.java) {
            manager.updateServerConfig("lobby", ServerConfigUpdateRequest(properties = mapOf("rcon.password" to "hacked")))
        }
        assertTrue(protectedError.message.orEmpty().contains("rcon.password"))
        val portError = assertThrows(SetupValidationException::class.java) {
            manager.updateServerConfig("lobby", ServerConfigUpdateRequest(properties = mapOf("server-port" to "25570")))
        }
        assertTrue(portError.message.orEmpty().contains("server-port"))

        // 类型/范围/枚举校验
        assertThrows(SetupValidationException::class.java) {
            manager.updateServerConfig("lobby", ServerConfigUpdateRequest(properties = mapOf("online-mode" to "maybe")))
        }
        assertThrows(SetupValidationException::class.java) {
            manager.updateServerConfig("lobby", ServerConfigUpdateRequest(properties = mapOf("max-players" to "999999")))
        }
        assertThrows(SetupValidationException::class.java) {
            manager.updateServerConfig("lobby", ServerConfigUpdateRequest(properties = mapOf("difficulty" to "insane")))
        }

        // 重读文件后仍能正确还原多行 MOTD
        val reread = manager.getServerConfig("lobby")
        assertEquals("欢迎来到 Aluer 生存服\n第二行介绍", reread.entries.first { it.key == "motd" }.value)

        // 相同值再次提交视为未变化
        val unchanged = manager.updateServerConfig(
            "lobby",
            ServerConfigUpdateRequest(properties = mapOf("online-mode" to "false")),
        )
        assertEquals("unchanged", unchanged.status)
        assertTrue(unchanged.changedKeys.isEmpty())
    }

    @Test
    fun `uploads validates previews and deletes 64x64 png server icon`(@TempDir temp: Path) {
        val manager = manager(temp)
        val iconBytes = pngBytes(64, 64)
        val base64 = Base64.getEncoder().encodeToString(iconBytes)
        val saved = manager.updateServerIcon("lobby", "data:image/png;base64,$base64")
        assertEquals("saved", saved.status)
        assertTrue(saved.config.icon.present)
        assertEquals(64, saved.config.icon.width)
        assertEquals(64, saved.config.icon.height)
        assertTrue(saved.config.icon.dataUrl.startsWith("data:image/png;base64,"))
        assertTrue(Files.isRegularFile(temp.resolve("server/lobby/server-icon.png")))
        assertNotNull(manager.serverIconBytes("lobby"))

        // 尺寸不是 64x64 的 PNG 必须拒绝
        val wrongSize = Base64.getEncoder().encodeToString(pngBytes(32, 32))
        val sizeError = assertThrows(SetupValidationException::class.java) {
            manager.updateServerIcon("lobby", wrongSize)
        }
        assertTrue(sizeError.message.orEmpty().contains("64x64"))

        // 非 PNG 数据必须拒绝
        val notPng = Base64.getEncoder().encodeToString("not a png".toByteArray())
        assertThrows(SetupValidationException::class.java) { manager.updateServerIcon("lobby", notPng) }

        val deleted = manager.deleteServerIcon("lobby")
        assertEquals("saved", deleted.status)
        assertFalse(deleted.config.icon.present)
        assertFalse(Files.exists(temp.resolve("server/lobby/server-icon.png")))

        val deletedAgain = manager.deleteServerIcon("lobby")
        assertEquals("unchanged", deletedAgain.status)
    }
}
