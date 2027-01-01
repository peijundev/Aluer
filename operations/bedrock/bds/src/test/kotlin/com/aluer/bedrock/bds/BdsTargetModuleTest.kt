package com.aluer.bedrock.bds

import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.TargetVersion
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.CompatibilityStatuses
import com.aluer.protocol.deployment.RuntimeKinds
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BdsTargetModuleTest {
    private fun createZip(path: Path, entries: Map<String, String>) {
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            entries.forEach { (name, content) ->
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
    }

    @Test
    fun `BDS 能力清单只声明基础托管与网络保护`() {
        val module = BdsTargetModule(versionCatalogProvider = { listOf(TargetVersion("1.26.72", recommended = true)) })
        val caps = module.capabilities
        assertTrue(caps.lifecycle)
        assertTrue(caps.stdinConsole)
        assertTrue(caps.logs)
        assertTrue(caps.configEditing)
        assertTrue(caps.networkProtection)
        assertFalse(caps.rcon)
        assertFalse(caps.agent)
        assertFalse(caps.plugins)
        assertFalse(caps.mods)
        assertFalse(caps.geyser)
        assertFalse(caps.gameplaySecurity)
        assertFalse(caps.eulaFile)
        assertEquals(RuntimeKinds.NONE, module.runtimeRequirement.kind)
        assertFalse(module.runtimeRequirement.required)
    }

    @Test
    fun `BDS 兼容性按 OS 与架构区分`() {
        val module = BdsTargetModule(versionCatalogProvider = { emptyList() })
        assertTrue(module.checkCompatibility(HostPlatform("linux", "x86_64")).status == CompatibilityStatuses.AVAILABLE)
        assertTrue(module.checkCompatibility(HostPlatform("windows", "x86_64")).status == CompatibilityStatuses.AVAILABLE)
        assertEquals(CompatibilityStatuses.INCOMPATIBLE, module.checkCompatibility(HostPlatform("macos", "x86_64")).status)
        assertEquals(CompatibilityStatuses.INCOMPATIBLE, module.checkCompatibility(HostPlatform("linux", "aarch64")).status)
    }

    @Test
    fun `BDS 从官方链接结构下载并安全解压启动`(@TempDir dir: Path) {
        val zip = dir.resolve("bedrock-server-1.26.72.zip")
        createZip(
            zip,
            mapOf(
                "bedrock_server" to "#!/bin/sh\necho Server started.\n",
                "server.properties" to "server-name=Mojang\nserver-port=19132\nenable-lan-visibility=true\n",
                "definitions/biomes.json" to "{}",
            ),
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/links") { exchange ->
            val url = "http://127.0.0.1:${server.address.port}/bedrock-server-1.26.72.zip"
            val body = """{"result":{"links":[{"downloadType":"serverBedrockLinux","downloadUrl":"$url"}]}}"""
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/bedrock-server-1.26.72.zip") { exchange ->
            val bytes = Files.readAllBytes(zip)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val module = BdsTargetModule(
                linksUrl = "http://127.0.0.1:${server.address.port}/links",
                cacheDir = dir.resolve("cache"),
                versionCatalogProvider = { listOf(TargetVersion("1.26.72", recommended = true)) },
            )
            val instanceDir = dir.resolve("instance")
            val request = BedrockDeployRequest(
                name = "测试 BDS",
                target = "BDS",
                version = "1.26.72",
                serverPort = 19232,
                acceptLicense = true,
            )
            val logs = ArrayList<String>()
            val installed = module.install(
                InstallContext(
                    instanceDir = instanceDir,
                    version = "1.26.72",
                    host = HostPlatform("linux", "x86_64"),
                    runtime = null,
                    runtimeProvisioner = module.runtimeProvisioner(),
                    request = request,
                    log = { logs += it },
                    progress = { _, _ -> },
                    cancel = AtomicBoolean(false),
                ),
            )
            assertEquals("1.26.72", installed.version)
            assertTrue(Files.isRegularFile(instanceDir.resolve("bedrock_server")))
            assertTrue(Files.isRegularFile(instanceDir.resolve("definitions/biomes.json")))
            assertTrue(logs.any { it.contains("已下载") })
            val props = Files.readString(instanceDir.resolve("server.properties"))
            assertTrue(props.contains("server-port=19232"))
            assertTrue(props.contains("enable-lan-visibility=false"))
            val launch = module.launchSpec(
                com.aluer.bedrock.common.LaunchContext(
                    instanceDir = instanceDir,
                    version = "1.26.72",
                    host = HostPlatform("linux", "x86_64"),
                    runtime = null,
                    request = com.aluer.bedrock.common.LaunchRequest(serverPort = 19232),
                ),
            )
            assertEquals(instanceDir.resolve("bedrock_server").toAbsolutePath().normalize().toString(), launch.command.single())
            assertEquals(instanceDir.toAbsolutePath().normalize().toString(), launch.environment["LD_LIBRARY_PATH"])
            assertEquals("Server started", launch.readyPattern)
            assertEquals("stop", launch.stopCommand)
        } finally {
            server.stop(0)
        }
    }
}
