package com.aluer.selfhost.geyser

import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.DownloadException
import com.aluer.selfhost.SetupException
import com.aluer.selfhost.SetupValidationException
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GeyserProvisionerTest {
    private val servers = mutableListOf<HttpServer>()

    @AfterEach
    fun tearDown() {
        servers.forEach { runCatching { it.stop(0) } }
        servers.clear()
    }

    private class FakeCatalog(
        var geyser: ResolvedGeyserArtifact? = null,
        var floodgate: ResolvedGeyserArtifact? = null,
        var fabricApi: ResolvedGeyserArtifact? = null,
    ) : GeyserCatalogClient() {
        override fun resolveGeyser(platform: ServerPlatform, gameVersion: String): ResolvedGeyserArtifact =
            geyser ?: throw SetupException("Geyser 暂无适配版本", 502)

        override fun resolveFloodgate(platform: ServerPlatform, gameVersion: String): ResolvedGeyserArtifact =
            floodgate ?: throw SetupException("Floodgate 暂无适配版本", 502)

        override fun resolveFabricApi(gameVersion: String): ResolvedGeyserArtifact =
            fabricApi ?: throw SetupException("Fabric API 暂无适配版本", 502)
    }

    @Test
    fun `paper installs geyser and floodgate merges legacy remote config and cleans old jars`(@TempDir tempDir: Path) {
        val geyserBytes = jar("plugin.yml" to "name: Geyser\nversion: 2.13.0-b1360\nmain: org.geysermc.geyser.GeyserMain\n")
        val floodgateBytes = jar("plugin.yml" to "name: Floodgate\nversion: 2.2.5\nmain: org.geysermc.floodgate.Plugin\n")
        val server = serve("geyser.jar" to geyserBytes, "floodgate.jar" to floodgateBytes)
        val geyserArtifact = artifact(server, "geyser.jar", geyserBytes, "geyser", "2.13.0-b1360", "Geyser-Spigot.jar", 1360)
        val floodgateArtifact = artifact(server, "floodgate.jar", floodgateBytes, "floodgate", "2.2.5", "floodgate-spigot.jar", 143)
        val catalog = FakeCatalog(geyser = geyserArtifact, floodgate = floodgateArtifact)
        val provisioner = GeyserProvisioner(catalog = catalog, cacheDirProvider = { tempDir.resolve("cache") })
        val serverDir = tempDir.resolve("server")
        val plugins = serverDir.resolve("plugins")
        Files.createDirectories(plugins.resolve("Geyser-Spigot"))
        Files.writeString(serverDir.resolve("server.properties"), "online-mode=false\nserver-port=25566\n")
        Files.writeString(
            plugins.resolve("Geyser-Spigot/config.yml"),
            """
            bedrock:
              port: 20000
              motd1: Custom MOTD
            remote:
              address: auto
              port: 25565
              auth-type: online
            custom:
              foo: bar
            """.trimIndent(),
        )
        Files.write(plugins.resolve("Geyser-Spigot-2.12.0.jar"), jar("plugin.yml" to "name: Geyser\nversion: 2.12.0\n"))
        Files.write(plugins.resolve("floodgate-spigot-old.jar"), jar("plugin.yml" to "name: Floodgate\nversion: 2.2.4\n"))

        val report = provisioner.install(
            serverDir = serverDir,
            platform = ServerPlatform.PAPER,
            gameVersion = "1.21.1",
            serverPort = 25566,
            options = GeyserInstallOptions(floodgate = true, bedrockPort = 19133),
            rconPort = 25576,
            log = { _, _ -> },
            progress = { _, _ -> },
        )
        assertEquals("floodgate", report.authType)
        assertEquals(19133, report.bedrockPort)
        assertTrue(Files.isRegularFile(plugins.resolve("Geyser-Spigot.jar")))
        assertTrue(Files.isRegularFile(plugins.resolve("floodgate-spigot.jar")))
        assertFalse(Files.exists(plugins.resolve("Geyser-Spigot-2.12.0.jar")))
        assertFalse(Files.exists(plugins.resolve("floodgate-spigot-old.jar")))

        val root = loadYaml(Files.readString(report.configPath))
        val bedrock = root["bedrock"] as Map<*, *>
        assertEquals(19133, bedrock["port"])
        assertEquals("Custom MOTD", bedrock["motd1"])
        val remote = root["remote"] as Map<*, *>
        assertEquals("floodgate", remote["auth-type"])
        assertEquals("127.0.0.1", remote["address"])
        assertEquals(25566, remote["port"])
        assertEquals("bar", (root["custom"] as Map<*, *>)["foo"])

        val status = provisioner.status(
            serverDir = serverDir,
            platform = ServerPlatform.PAPER,
            gameVersion = "1.21.1",
            serverPort = 25566,
            resolveAvailability = false,
        )
        assertTrue(status.geyserInstalled)
        assertEquals("2.13.0-b1360", status.geyserVersion)
        assertTrue(status.floodgateInstalled)
        assertEquals("2.2.5", status.floodgateVersion)
        assertEquals("floodgate", status.authType)
        assertEquals(19133, status.bedrockPort)
        assertEquals(25566, status.javaPort)
        assertTrue(status.warnings.isNotEmpty(), "未启动 Floodgate 时应提示 key.pem 将首次生成")

        assertEquals(2, provisioner.uninstall(serverDir, ServerPlatform.PAPER, removeConfig = true))
        assertFalse(Files.exists(plugins.resolve("Geyser-Spigot.jar")))
        assertFalse(Files.exists(plugins.resolve("floodgate-spigot.jar")))
        assertFalse(Files.exists(plugins.resolve("Geyser-Spigot")))
        assertFalse(Files.exists(plugins.resolve("floodgate")))
    }

    @Test
    fun `fabric auto installs fabric api uses new java config and update removes floodgate`(@TempDir tempDir: Path) {
        val geyserBytes = jar("fabric.mod.json" to """{"id":"geyser","name":"Geyser","version":"2.13.4-b705"}""")
        val floodgateBytes = jar("fabric.mod.json" to """{"id":"floodgate","name":"Floodgate","version":"2.2.4-b38"}""")
        val apiBytes = jar("fabric.mod.json" to """{"id":"fabricloader","name":"Fabric API","version":"0.100.0+1.21.1"}""")
        val server = serve(
            "geyser.jar" to geyserBytes,
            "floodgate.jar" to floodgateBytes,
            "fabric-api.jar" to apiBytes,
        )
        val geyserArtifact = artifact(server, "geyser.jar", geyserBytes, "geyser", "2.13.4-b705", "Geyser-Fabric.jar", 705)
        val floodgateArtifact = artifact(server, "floodgate.jar", floodgateBytes, "floodgate", "2.2.4-b38", "Floodgate-Fabric.jar", 38)
        val apiArtifact = artifact(server, "fabric-api.jar", apiBytes, "fabric-api", "0.100.0+1.21.1", "fabric-api-0.100.0+1.21.1.jar")
        val catalog = FakeCatalog(geyser = geyserArtifact, floodgate = floodgateArtifact, fabricApi = apiArtifact)
        val provisioner = GeyserProvisioner(catalog = catalog, cacheDirProvider = { tempDir.resolve("cache") })
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)

        val report = provisioner.install(
            serverDir = serverDir,
            platform = ServerPlatform.FABRIC,
            gameVersion = "1.21.1",
            serverPort = 25565,
            options = GeyserInstallOptions(floodgate = true, bedrockPort = 19132),
            log = { _, _ -> },
        )
        val mods = serverDir.resolve("mods")
        assertTrue(Files.isRegularFile(mods.resolve("Geyser-Fabric.jar")))
        assertTrue(Files.isRegularFile(mods.resolve("Floodgate-Fabric.jar")))
        assertTrue(Files.isRegularFile(mods.resolve("fabric-api-0.100.0+1.21.1.jar")))
        assertNotNull(report.fabricApi)

        val root = loadYaml(Files.readString(serverDir.resolve("config/Geyser-Fabric/config.yml")))
        val java = root["java"] as Map<*, *>
        assertEquals("floodgate", java["auth-type"])
        assertEquals("127.0.0.1", java["address"])
        assertEquals(25565, java["port"])
        assertEquals(19132, (root["bedrock"] as Map<*, *>)["port"])

        val installed = provisioner.status(
            serverDir = serverDir,
            platform = ServerPlatform.FABRIC,
            gameVersion = "1.21.1",
            serverPort = 25565,
            resolveAvailability = false,
        )
        assertTrue(installed.fabricApiInstalled)
        assertTrue(installed.floodgateInstalled)

        catalog.floodgate = null
        provisioner.install(
            serverDir = serverDir,
            platform = ServerPlatform.FABRIC,
            gameVersion = "1.21.1",
            serverPort = 25565,
            options = GeyserInstallOptions(floodgate = false, bedrockPort = 19132),
            log = { _, _ -> },
        )
        assertFalse(Files.exists(mods.resolve("Floodgate-Fabric.jar")))
        assertTrue(Files.isRegularFile(mods.resolve("Geyser-Fabric.jar")))
        assertTrue(Files.isRegularFile(mods.resolve("fabric-api-0.100.0+1.21.1.jar")), "更新 Geyser 不应删除已有 Fabric API")
        val updated = loadYaml(Files.readString(serverDir.resolve("config/Geyser-Fabric/config.yml")))
        assertEquals("online", (updated["java"] as Map<*, *>)["auth-type"])
    }

    @Test
    fun `velocity uses offline auth without java endpoint and forge is unsupported`(@TempDir tempDir: Path) {
        val geyserBytes = jar("plugin.yml" to "name: Geyser\nversion: 2.13.0-b1360\n")
        val server = serve("geyser.jar" to geyserBytes)
        val catalog = FakeCatalog(
            geyser = artifact(server, "geyser.jar", geyserBytes, "geyser", "2.13.0-b1360", "Geyser-Velocity.jar", 1360),
        )
        val provisioner = GeyserProvisioner(catalog = catalog, cacheDirProvider = { tempDir.resolve("cache") })
        val serverDir = tempDir.resolve("velocity")
        Files.createDirectories(serverDir)
        Files.writeString(serverDir.resolve("velocity.toml"), "bind = \"0.0.0.0:25565\"\nonline-mode = false\n")

        provisioner.install(
            serverDir = serverDir,
            platform = ServerPlatform.VELOCITY,
            gameVersion = "1.21.1",
            serverPort = 25565,
            options = GeyserInstallOptions(floodgate = false, bedrockPort = 19132),
            log = { _, _ -> },
        )
        assertTrue(Files.isRegularFile(serverDir.resolve("plugins/Geyser-Velocity.jar")))
        val root = loadYaml(Files.readString(serverDir.resolve("plugins/Geyser-Velocity/config.yml")))
        val java = root["java"] as Map<*, *>
        assertEquals("offline", java["auth-type"])
        assertFalse(java.containsKey("address"))
        assertFalse(java.containsKey("port"))
        val status = provisioner.status(
            serverDir = serverDir,
            platform = ServerPlatform.VELOCITY,
            gameVersion = "1.21.1",
            serverPort = 25565,
            resolveAvailability = false,
        )
        assertEquals(0, status.javaPort)
        assertEquals("offline", status.authType)

        val forgeStatus = provisioner.status(
            serverDir = serverDir,
            platform = ServerPlatform.FORGE,
            gameVersion = "1.21.1",
            serverPort = 25565,
        )
        assertFalse(forgeStatus.supported)
        assertNotNull(forgeStatus.unsupportedReason)
        assertThrows(SetupValidationException::class.java) {
            provisioner.install(
                serverDir = serverDir,
                platform = ServerPlatform.FORGE,
                gameVersion = "1.21.1",
                serverPort = 25565,
                log = { _, _ -> },
            )
        }
    }

    @Test
    fun `validation rejects port conflicts and checksum failure leaves no partial install`(@TempDir tempDir: Path) {
        val geyserBytes = jar("plugin.yml" to "name: Geyser\nversion: 2.13.0\n")
        val server = serve("geyser.jar" to geyserBytes)
        val good = artifact(server, "geyser.jar", geyserBytes, "geyser", "2.13.0", "Geyser-Spigot.jar")
        val bad = good.copy(sha512 = "0".repeat(128))
        val catalog = FakeCatalog(geyser = bad)
        val provisioner = GeyserProvisioner(catalog = catalog, cacheDirProvider = { tempDir.resolve("cache") })
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)

        assertThrows(SetupValidationException::class.java) {
            provisioner.install(
                serverDir = serverDir,
                platform = ServerPlatform.PAPER,
                gameVersion = "1.21.1",
                serverPort = 25565,
                options = GeyserInstallOptions(bedrockPort = 25565),
                log = { _, _ -> },
            )
        }
        assertThrows(SetupValidationException::class.java) {
            provisioner.install(
                serverDir = serverDir,
                platform = ServerPlatform.PAPER,
                gameVersion = "1.21.1",
                serverPort = 25565,
                rconPort = 19132,
                options = GeyserInstallOptions(floodgate = false, bedrockPort = 19132),
                log = { _, _ -> },
            )
        }
        assertThrows(DownloadException::class.java) {
            provisioner.install(
                serverDir = serverDir,
                platform = ServerPlatform.PAPER,
                gameVersion = "1.21.1",
                serverPort = 25565,
                options = GeyserInstallOptions(floodgate = false, bedrockPort = 19133),
                log = { _, _ -> },
            )
        }
        assertFalse(Files.exists(serverDir.resolve("plugins/Geyser-Spigot.jar")))
        assertFalse(Files.exists(serverDir.resolve("plugins/Geyser-Spigot/config.yml")))
        val cache = tempDir.resolve("cache")
        if (Files.isDirectory(cache)) {
            Files.walk(cache).use { stream ->
                assertTrue(stream.noneMatch { it.fileName.toString().endsWith(".part") }, "校验失败应清理 .part 临时文件")
            }
        }
    }

    @Test
    fun `fabric floodgate refusal when catalog has no compatible version`(@TempDir tempDir: Path) {
        val geyserBytes = jar("plugin.yml" to "name: Geyser\nversion: 2.13.0\n")
        val server = serve("geyser.jar" to geyserBytes)
        val catalog = FakeCatalog(
            geyser = artifact(server, "geyser.jar", geyserBytes, "geyser", "2.13.0", "Geyser-Fabric.jar"),
            floodgate = null,
        )
        val provisioner = GeyserProvisioner(catalog = catalog, cacheDirProvider = { tempDir.resolve("cache") })
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        val error = assertThrows(Exception::class.java) {
            provisioner.install(
                serverDir = serverDir,
                platform = ServerPlatform.FABRIC,
                gameVersion = "1.21.1",
                serverPort = 25565,
                options = GeyserInstallOptions(floodgate = true, bedrockPort = 19132),
                log = { _, _ -> },
            )
        }
        assertTrue(error.message.orEmpty().contains("Floodgate"))
        assertFalse(Files.exists(serverDir.resolve("mods/Geyser-Fabric.jar")), "Floodgate 解析失败时不应先安装 Geyser")
    }

    private fun serve(vararg routes: Pair<String, ByteArray>): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        for ((path, bytes) in routes) {
            server.createContext("/$path") { exchange ->
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        servers += server
        return server
    }

    private fun artifact(
        server: HttpServer,
        route: String,
        bytes: ByteArray,
        project: String,
        version: String,
        fileName: String,
        buildId: Int? = null,
        sha512: String = sha512(bytes),
    ): ResolvedGeyserArtifact = ResolvedGeyserArtifact(
        project = project,
        version = version,
        buildId = buildId,
        fileName = fileName,
        url = "http://127.0.0.1:${server.address.port}/$route",
        sha512 = sha512,
        sizeBytes = bytes.size.toLong(),
        source = "Test",
    )

    private fun sha512(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun jar(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadYaml(content: String): Map<String, Any?> {
        val options = LoaderOptions().apply { isAllowDuplicateKeys = true }
        return Yaml(SafeConstructor(options)).load<Any?>(content) as Map<String, Any?>
    }
}
