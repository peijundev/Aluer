package com.aluer.selfhost

import com.aluer.protocol.server.ServerPlatform
import com.aluer.selfhost.platform.PlatformVersionRules
import com.aluer.selfhost.platform.PlatformCatalogService
import com.aluer.selfhost.platform.PlatformArtifactDownloader
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipOutputStream

class PlatformSupportTest {

    @Test
    fun `platform capability matrix matches product scope`() {
        assertTrue(ServerPlatform.PAPER.supportsRcon && ServerPlatform.PAPER.supportsAgent)
        assertTrue(ServerPlatform.PURPUR.supportsAgent && ServerPlatform.FOLIA.supportsAgent)
        assertTrue(ServerPlatform.LEAVES.supportsRcon && ServerPlatform.LEAVES.supportsAgent)
        assertTrue(ServerPlatform.LEAF.supportsRcon && ServerPlatform.LEAF.supportsAgent)
        assertEquals("BUKKIT", ServerPlatform.LEAVES.agentKind)
        assertEquals("BUKKIT", ServerPlatform.LEAF.agentKind)
        assertEquals("plugins", ServerPlatform.LEAVES.addonDirectory)
        assertEquals("plugins", ServerPlatform.LEAF.addonDirectory)
        assertTrue(ServerPlatform.LEAVES.requiresEula && ServerPlatform.LEAF.requiresEula)
        assertEquals(ServerPlatform.LEAVES, ServerPlatform.fromId("leaves"))
        assertEquals(ServerPlatform.LEAF, ServerPlatform.fromId("leaf"))
        assertTrue(ServerPlatform.FABRIC.supportsAgent && ServerPlatform.FABRIC.supportsRcon)
        assertTrue(ServerPlatform.FORGE.supportsAgent && ServerPlatform.NEOFORGE.supportsAgent)
        assertFalse(ServerPlatform.VELOCITY.supportsRcon)
        assertFalse(ServerPlatform.VELOCITY.supportsAgent)
        assertFalse(ServerPlatform.VELOCITY.requiresEula)
        assertTrue(ServerPlatform.VELOCITY.proxy)
        assertTrue(ServerPlatform.PAPER.supportsGeyser && ServerPlatform.PAPER.supportsFloodgate)
        assertTrue(ServerPlatform.VELOCITY.supportsGeyser && ServerPlatform.FABRIC.supportsGeyser && ServerPlatform.NEOFORGE.supportsGeyser)
        assertFalse(ServerPlatform.FORGE.supportsGeyser)
        assertFalse(ServerPlatform.FORGE.supportsFloodgate)
        assertFalse(ServerPlatform.FORGE.toDto().supportsGeyser)
        assertTrue(ServerPlatform.PAPER.toDto().supportsGeyser)
        assertEquals("plugins", ServerPlatform.VELOCITY.addonDirectory)
        assertEquals("mods", ServerPlatform.FABRIC.addonDirectory)
        assertEquals("mods", ServerPlatform.FORGE.addonDirectory)
        assertEquals("toml", ServerPlatform.VELOCITY.configFormat)
        assertEquals("PAPER", ServerPlatform.fromIdOrDefault("").id)
        assertEquals(ServerPlatform.NEOFORGE, ServerPlatform.fromId("neoforge"))
        assertTrue(ServerPlatform.isModernGameVersion("1.17"))
        assertTrue(ServerPlatform.isModernGameVersion("1.21.1"))
        assertFalse(ServerPlatform.isModernGameVersion("1.16.5"))
        assertFalse(ServerPlatform.isModernGameVersion("bogus"))
        assertEquals(17, PlatformVersionRules.javaMinimumFor(ServerPlatform.PAPER, "1.20.4"))
        assertEquals(21, PlatformVersionRules.javaMinimumFor(ServerPlatform.PAPER, "1.20.5"))
        assertEquals(21, PlatformVersionRules.javaMinimumFor(ServerPlatform.PAPER, "1.21.1"))
        assertEquals(25, PlatformVersionRules.javaMinimumFor(ServerPlatform.PAPER, "26.1"))
    }

    @Test
    fun `platform launch commands cover jar and forge argfile strategies`(@TempDir tempDir: Path) {
        val dir = tempDir.resolve("server")
        Files.createDirectories(dir.resolve("libraries/net/minecraftforge/forge/1.21.1-52.1.22"))
        Files.writeString(dir.resolve("libraries/net/minecraftforge/forge/1.21.1-52.1.22/unix_args.txt"), "-Dfoo=bar\n")
        Files.writeString(dir.resolve("user_jvm_args.txt"), "-Xmx2G\n")
        val forge = MinecraftServerProcessManager.buildPlatformLaunchCommand(
            platform = ServerPlatform.FORGE,
            java = "/jdk/bin/java",
            memoryMb = 2048,
            jarName = "forge-installer.jar",
            jvmFlags = listOf("-XX:+UseG1GC"),
            serverDir = dir,
            loaderVersion = "52.1.22",
            gameVersion = "1.21.1",
        )
        assertEquals("/jdk/bin/java", forge[0])
        assertTrue(forge.contains("-Xmx2048M"))
        assertTrue(forge.contains("@user_jvm_args.txt"))
        assertTrue(forge.any { it.startsWith("@libraries/net/minecraftforge/forge/1.21.1-52.1.22/") })
        assertEquals("nogui", forge.last())

        val paper = MinecraftServerProcessManager.buildPlatformLaunchCommand(
            platform = ServerPlatform.PAPER,
            java = "/jdk/bin/java",
            memoryMb = 1024,
            jarName = "paper.jar",
            jvmFlags = listOf("-XX:+UseG1GC"),
            serverDir = dir,
        )
        assertEquals(listOf("/jdk/bin/java", "-Xms1024M", "-Xmx1024M", "-XX:+UseG1GC", "-jar", "paper.jar", "nogui"), paper)

        val missing = assertThrows(SetupException::class.java) {
            MinecraftServerProcessManager.buildPlatformLaunchCommand(
                platform = ServerPlatform.NEOFORGE,
                java = "/jdk/bin/java",
                memoryMb = 2048,
                jarName = "neoforge-installer.jar",
                serverDir = dir,
                loaderVersion = "21.1.100",
                gameVersion = "1.21.1",
            )
        }
        assertTrue(missing.message.orEmpty().contains("NeoForge"))
    }

    @Test
    fun `velocity config store preserves keys and validates defaults`(@TempDir tempDir: Path) {
        val dir = tempDir.resolve("velocity")
        VelocityConfigStore.ensureInitialized(dir, 25565)
        val file = VelocityConfigStore.file(dir)
        assertTrue(Files.isRegularFile(file))
        val initial = VelocityConfigStore.read(dir)
        assertEquals("0.0.0.0:25565", initial["bind"])
        assertEquals("true", initial["online-mode"])
        VelocityConfigStore.write(dir, mapOf("motd" to "Hello \"Velocity\"", "show-max-players" to "100"))
        val content = Files.readString(file)
        assertTrue(content.contains("show-max-players = 100"))
        assertTrue(content.contains("motd = \"Hello \\\"Velocity\\\"\""))
        assertTrue(content.contains("bind = \"0.0.0.0:25565\""))
        assertEquals("0.0.0.0:25565", VelocityConfigStore.read(dir)["bind"])
    }

    @Test
    fun `平台产物下载使用 Firefox 浏览器 UA`(@TempDir tempDir: Path) {
        val seenUserAgent = AtomicReference<String>()
        val seenAccept = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/artifact.jar") { exchange ->
            seenUserAgent.set(exchange.requestHeaders.getFirst("User-Agent"))
            seenAccept.set(exchange.requestHeaders.getFirst("Accept"))
            val bytes = "jar-bytes".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val result = PlatformArtifactDownloader().download(
                url = "http://127.0.0.1:${server.address.port}/artifact.jar",
                fileName = "artifact.jar",
                serverDir = tempDir.resolve("server"),
            )
            assertEquals("jar-bytes".toByteArray().size.toLong(), result.size)
            assertTrue(PaperApiClient.DOWNLOAD_USER_AGENT.startsWith("Mozilla/5.0"))
            assertTrue(PaperApiClient.DOWNLOAD_USER_AGENT.contains("Firefox/"))
            val ua = seenUserAgent.get().orEmpty()
            assertTrue(ua.startsWith("Mozilla/5.0"), "下载 UA 应为 Firefox 格式: $ua")
            assertTrue(ua.contains("Firefox/"), "下载 UA 应包含 Firefox 版本: $ua")
            assertEquals("*/*", seenAccept.get())
        } finally {
            server.stop(0)
        }
    }

    private fun jarWith(entries: Map<String, String>): ByteArray {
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

    @Test
    fun `addon manager parses metadata manages enable toggle delete and protects agent files`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        val manager = ServerAddonManager(maxUploadBytes = 1024 * 1024)
        val bukkitJar = jarWith(
            mapOf(
                "plugin.yml" to "name: DemoPlugin\nversion: 1.2.3\nmain: demo.Main\nauthor: Alice\n",
                "demo/Main.class" to "fake",
            ),
        )
        val change = manager.upload(serverDir, ServerPlatform.PAPER, "DemoPlugin.jar", bukkitJar.inputStream(), replace = false)
        assertEquals(listOf("DemoPlugin.jar"), change.changedFiles)
        assertTrue(Files.isRegularFile(serverDir.resolve("plugins/DemoPlugin.jar")))
        val listed = manager.list(serverDir, ServerPlatform.PAPER, running = false)
        val item = listed.items.single()
        assertEquals("DemoPlugin", item.name)
        assertEquals("1.2.3", item.version)
        assertEquals(listOf("Alice"), item.authors)
        assertEquals("bukkit", item.metadata.loader)
        assertFalse(item.isMod)

        // 重名冲突 / replace
        assertThrows(SetupConflictException::class.java) {
            manager.upload(serverDir, ServerPlatform.PAPER, "DemoPlugin.jar", bukkitJar.inputStream(), replace = false)
        }
        manager.upload(serverDir, ServerPlatform.PAPER, "DemoPlugin.jar", bukkitJar.inputStream(), replace = true)

        // 启停移动
        val disabled = manager.toggle(serverDir, ServerPlatform.PAPER, "DemoPlugin.jar")
        assertEquals(false, disabled.enabled)
        assertTrue(Files.isRegularFile(serverDir.resolve("plugins-disabled/DemoPlugin.jar")))
        assertFalse(Files.exists(serverDir.resolve("plugins/DemoPlugin.jar")))
        assertEquals(1, manager.list(serverDir, ServerPlatform.PAPER, true).items.count { !it.enabled })
        val enabled = manager.toggle(serverDir, ServerPlatform.PAPER, "DemoPlugin.jar")
        assertEquals(true, enabled.enabled)

        // Fabric mod 元数据
        val fabricJar = jarWith(
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"demo-mod","name":"Demo Mod","version":"2.0.0","authors":["Bob"],"entrypoints":{"server":["demo.Mod"]}}""",
            ),
        )
        val fabricChange = manager.upload(serverDir, ServerPlatform.FABRIC, "demo-mod.jar", fabricJar.inputStream(), replace = false)
        assertEquals(listOf("demo-mod.jar"), fabricChange.changedFiles)
        val fabricList = manager.list(serverDir, ServerPlatform.FABRIC, running = false)
        assertEquals("mods", fabricList.directory)
        assertTrue(fabricList.items.single().isMod)
        assertEquals("Demo Mod", fabricList.items.single().name)

        // 受保护 Agent 文件：列表可见但禁止上传/启停/删除
        Files.createDirectories(serverDir.resolve("plugins"))
        Files.write(serverDir.resolve("plugins/aluer-serverutility-agent-bukkit.jar"), bukkitJar)
        val protectedList = manager.list(serverDir, ServerPlatform.PAPER, running = false)
        val protectedItem = protectedList.items.first { it.fileName == "aluer-serverutility-agent-bukkit.jar" }
        assertTrue(protectedItem.protected && protectedItem.managed)
        assertThrows(SetupValidationException::class.java) {
            manager.upload(serverDir, ServerPlatform.PAPER, "aluer-serverutility-agent-bukkit.jar", bukkitJar.inputStream(), replace = true)
        }
        assertThrows(SetupValidationException::class.java) {
            manager.toggle(serverDir, ServerPlatform.PAPER, "aluer-serverutility-agent-bukkit.jar")
        }
        assertThrows(SetupValidationException::class.java) {
            manager.delete(serverDir, ServerPlatform.PAPER, "aluer-serverutility-agent-bukkit.jar")
        }

        // 路径穿越/非法扩展名/无效 zip 拒绝
        assertThrows(SetupValidationException::class.java) {
            manager.upload(serverDir, ServerPlatform.PAPER, "../evil.jar", bukkitJar.inputStream(), replace = true)
        }
        assertThrows(SetupValidationException::class.java) {
            manager.upload(serverDir, ServerPlatform.PAPER, "notes.txt", bukkitJar.inputStream(), replace = true)
        }
        assertThrows(SetupValidationException::class.java) {
            manager.upload(serverDir, ServerPlatform.PAPER, "bad.jar", "not a zip".toByteArray().inputStream(), replace = true)
        }

        manager.delete(serverDir, ServerPlatform.PAPER, "DemoPlugin.jar")
        assertFalse(Files.exists(serverDir.resolve("plugins/DemoPlugin.jar")))
        assertTrue(manager.list(serverDir, ServerPlatform.PAPER, false).items.none { it.fileName == "DemoPlugin.jar" })
    }

    @Test
    fun `platform catalog resolves purpur fabric forge and neoforge from fixture http`(@TempDir tempDir: Path) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        fun route(path: String, body: String, contentType: String = "application/json") {
            server.createContext(path) { ex ->
                ex.responseHeaders.add("Content-Type", contentType)
                val bytes = body.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        route("/v2/purpur", """{"project":"purpur","versions":["1.16.5","1.20.1","1.21.1"]}""")
        route("/v2/purpur/1.21.1", """{"builds":{"latest":"2329","all":["2328","2329"]}}""")
        route("/fabric/versions/game", """[{"version":"26.1-rc-1","stable":false},{"version":"26.1","stable":true},{"version":"1.21.1","stable":true},{"version":"1.16.5","stable":true}]""")
        route("/fabric/versions/loader/1.21.1", """[{"loader":{"version":"0.20.1","stable":true}},{"loader":{"version":"0.19.0-beta.1","stable":false}}]""")
        route("/fabric/versions/installer", """[{"version":"1.1.0","stable":true}]""")
        route("/forge/promotions.json", """{"promos":{"1.21.1-recommended":"52.1.22","1.21.1-latest":"52.1.30"}}""")
        route(
            "/forge/maven-metadata.xml",
            "<metadata><versioning><versions><version>1.21.1-52.1.22</version><version>1.21.1-52.1.30</version><version>1.20.1-47.4.32</version></versions></versioning></metadata>",
            "application/xml",
        )
        route(
            "/neoforge/maven-metadata.xml",
            "<metadata><versioning><versions><version>21.1.100</version><version>21.1.99</version><version>20.4.10</version></versions></versioning></metadata>",
            "application/xml",
        )
        route("/leaves/projects/leaves", """{"versions":["1.16.5","1.19.4","1.21.1","1.21.2"]}""")
        route(
            "/leaves/projects/leaves/versions/1.21.1/builds",
            """{"builds":[
              {"build":49,"time":"2024-08-14T07:18:04.573Z","channel":"default","promoted":false,"downloads":{"application":{"name":"leaves-1.21.1.jar","sha256":"${"1".repeat(64)}"}}},
              {"build":50,"time":"2024-08-15T07:18:04.573Z","channel":"default","promoted":true,"downloads":{"application":{"name":"leaves-1.21.1.jar","sha256":"${"2".repeat(64)}"}}}
            ]}""",
        )
        route(
            "/leaf/releases",
            """[
              {"tag_name":"ver-1.21.11","published_at":"2026-10-01T00:00:00Z","assets":[{"name":"leaf-1.21.11-188.jar","browser_download_url":"http://127.0.0.1/leaf.jar","digest":"sha256:${"3".repeat(64)}","size":10}]},
              {"tag_name":"ver-1.21.8","published_at":"2026-09-01T00:00:00Z","assets":[{"name":"leaf-1.21.8-175.jar","browser_download_url":"http://127.0.0.1/leaf8.jar","digest":"sha256:${"4".repeat(64)}","size":10}]},
              {"tag_name":"ver-1.16.5","published_at":"2024-01-01T00:00:00Z","assets":[{"name":"leaf-1.16.5-1.jar","browser_download_url":"http://127.0.0.1/old.jar","digest":"sha256:${"5".repeat(64)}","size":10}]}
            ]""",
        )
        server.start()
        try {
            val catalog = PlatformCatalogService(
                purpurBaseUrl = "http://127.0.0.1:$port/v2/purpur",
                fabricMetaBaseUrl = "http://127.0.0.1:$port/fabric",
                forgePromotionsUrl = "http://127.0.0.1:$port/forge/promotions.json",
                forgeMavenBaseUrl = "http://127.0.0.1:$port/forge",
                neoForgeMavenBaseUrl = "http://127.0.0.1:$port/neoforge",
                leavesBaseUrl = "http://127.0.0.1:$port/leaves",
                leafReleasesUrl = "http://127.0.0.1:$port/leaf/releases",
            )
            val purpurVersions = catalog.listVersions(ServerPlatform.PURPUR)
            assertEquals(listOf("1.21.1", "1.20.1"), purpurVersions.versions.map { it.version })
            val purpurArtifact = catalog.resolveArtifact(ServerPlatform.PURPUR, "1.21.1")
            assertEquals("2329", purpurArtifact.loaderVersion)
            assertEquals("JAR", purpurArtifact.artifactType)
            assertTrue(purpurArtifact.url.endsWith("/1.21.1/2329/download"))

            val fabricVersions = catalog.listVersions(ServerPlatform.FABRIC)
            assertEquals("26.1", fabricVersions.recommendedVersion)
            val fabricLoaders = catalog.listLoaders(ServerPlatform.FABRIC, "1.21.1")
            assertEquals("0.20.1", fabricLoaders.recommendedLoaderVersion)
            val fabricArtifact = catalog.resolveArtifact(ServerPlatform.FABRIC, "1.21.1")
            assertTrue(fabricArtifact.url.contains("/versions/loader/1.21.1/0.20.1/1.1.0/server/jar"))

            val forgeLoaders = catalog.listLoaders(ServerPlatform.FORGE, "1.21.1")
            assertEquals("52.1.22", forgeLoaders.recommendedLoaderVersion)
            val forgeArtifact = catalog.resolveArtifact(ServerPlatform.FORGE, "1.21.1")
            assertEquals("INSTALLER", forgeArtifact.artifactType)
            assertEquals("forge-1.21.1-52.1.22-installer.jar", forgeArtifact.fileName)

            val neoLoaders = catalog.listLoaders(ServerPlatform.NEOFORGE, "1.21.1")
            assertEquals("21.1.100", neoLoaders.recommendedLoaderVersion)
            val neoArtifact = catalog.resolveArtifact(ServerPlatform.NEOFORGE, "1.21.1")
            assertEquals("INSTALLER", neoArtifact.artifactType)
            assertEquals("neoforge-21.1.100-installer.jar", neoArtifact.fileName)

            val leavesVersions = catalog.listVersions(ServerPlatform.LEAVES)
            assertEquals(listOf("1.21.2", "1.21.1", "1.19.4"), leavesVersions.versions.map { it.version })
            val leavesLoaders = catalog.listLoaders(ServerPlatform.LEAVES, "1.21.1")
            assertEquals("50", leavesLoaders.recommendedLoaderVersion)
            val leavesArtifact = catalog.resolveArtifact(ServerPlatform.LEAVES, "1.21.1")
            assertEquals("JAR", leavesArtifact.artifactType)
            assertEquals("50", leavesArtifact.loaderVersion)
            assertEquals("leaves-1.21.1.jar", leavesArtifact.fileName)
            assertTrue(leavesArtifact.url.endsWith("/projects/leaves/versions/1.21.1/builds/50/downloads/application"))
            assertEquals("2".repeat(64), leavesArtifact.sha256)

            val leafVersions = catalog.listVersions(ServerPlatform.LEAF)
            assertEquals(listOf("1.21.11", "1.21.8"), leafVersions.versions.map { it.version })
            val leafLoaders = catalog.listLoaders(ServerPlatform.LEAF, "1.21.11")
            assertEquals("188", leafLoaders.recommendedLoaderVersion)
            val leafArtifact = catalog.resolveArtifact(ServerPlatform.LEAF, "1.21.11")
            assertEquals("JAR", leafArtifact.artifactType)
            assertEquals("leaf-1.21.11-188.jar", leafArtifact.fileName)
            assertEquals("3".repeat(64), leafArtifact.sha256)
            assertTrue(leafArtifact.url.endsWith("/leaf.jar"))

            assertThrows(SetupValidationException::class.java) { catalog.listLoaders(ServerPlatform.PURPUR, "1.16.5") }
            assertThrows(SetupValidationException::class.java) { catalog.listLoaders(ServerPlatform.LEAVES, "1.16.5") }
            assertThrows(SetupValidationException::class.java) { catalog.listLoaders(ServerPlatform.LEAF, "1.16.5") }
        } finally {
            server.stop(0)
        }
    }
}
