package com.aluer.bedrock.nukkit

import com.aluer.bedrock.common.BedrockDownloader
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchRequest
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class NukkitTargetModuleTest {
    private fun fakeJavaProvisioner(): RuntimeProvisioner = object : RuntimeProvisioner {
        override val kind: String = RuntimeKinds.JAVA
        override fun listSystem(): List<RuntimeCandidate> = listOf(
            RuntimeCandidate(RuntimeKinds.JAVA, "21.0.2", "/fake/bin/java", RuntimeSources.SYSTEM, false, true, "Java 21"),
        )
        override fun listManaged(): List<RuntimeCandidate> = emptyList()
        override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate = listSystem().first()
        override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("unsupported")
    }

    @Test
    fun `声明 PowerNukkitX 插件能力且不虚报 RCON`() {
        val module = NukkitTargetModule(javaProvisioner = fakeJavaProvisioner())
        assertTrue(module.capabilities.plugins)
        assertFalse(module.capabilities.rcon)
        assertTrue(module.capabilities.networkProtection)
        assertFalse(module.capabilities.agent)
        assertFalse(module.capabilities.mods)
        assertFalse(module.capabilities.eulaFile)
        assertEquals("21", module.runtimeRequirement.minVersion)
    }

    @Test
    fun `安装 PowerNukkitX 写入配置并生成带跳过向导参数的 Java 启动命令`(@TempDir dir: Path) {
        val jarBytes = "fake-powernukkitx-jar".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(jarBytes).joinToString("") { "%02x".format(it) }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/powernukkitx.jar") { exchange ->
            exchange.sendResponseHeaders(200, jarBytes.size.toLong())
            exchange.responseBody.use { it.write(jarBytes) }
        }
        server.start()
        try {
            val provisioner = fakeJavaProvisioner()
            val module = NukkitTargetModule(
                cacheDir = dir.resolve("cache"),
                downloader = BedrockDownloader(),
                javaProvisioner = provisioner,
                assetUrlOverride = "http://127.0.0.1:${server.address.port}/powernukkitx.jar",
                assetSha256Override = sha,
            )
            val instanceDir = dir.resolve("instance")
            val request = BedrockDeployRequest(
                name = "测试 Nukkit",
                target = "NUKKIT",
                version = "3.0.8",
                runtimeSource = RuntimeSources.SYSTEM,
                serverPort = 19332,
            )
            val installed = module.install(
                InstallContext(
                    instanceDir = instanceDir,
                    version = "3.0.8",
                    host = HostPlatform("linux", "x86_64"),
                    runtime = provisioner.listSystem().first(),
                    runtimeProvisioner = provisioner,
                    request = request,
                    log = {},
                    progress = { _, _ -> },
                    cancel = AtomicBoolean(false),
                ),
            )
            assertTrue(Files.isRegularFile(instanceDir.resolve("powernukkitx.jar")))
            assertTrue(Files.isDirectory(instanceDir.resolve("plugins")))
            val props = Files.readString(instanceDir.resolve("server.properties"))
            assertTrue(props.contains("server-port=19332"))
            assertFalse(props.contains("enable-rcon=true"))
            val launch = module.launchSpec(
                LaunchContext(
                    instanceDir = instanceDir,
                    version = "3.0.8",
                    host = HostPlatform("linux", "x86_64"),
                    runtime = provisioner.listSystem().first(),
                    request = LaunchRequest(serverPort = 19332),
                ),
            )
            assertEquals("/fake/bin/java", launch.command.first())
            assertTrue(launch.command.contains("-jar"))
            assertTrue(launch.command.contains("--skip-setup"))
            assertTrue(launch.command.contains("--accept-license"))
            assertTrue(launch.command.contains("--port"))
            assertTrue(launch.command.contains("19332"))
            assertEquals("stop", launch.stopCommand)
            assertTrue(Regex("""Done \([^)]*\)!""").containsMatchIn("Done (1.234s)! For help"))
        } finally {
            server.stop(0)
        }
    }
}
