package com.aluer.bedrock.endlink

import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchRequest
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.protocol.deployment.BedrockDeployRequest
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
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class EndlinkTargetModuleTest {
    private fun fakeJava(): RuntimeProvisioner = object : RuntimeProvisioner {
        override val kind: String = RuntimeKinds.JAVA
        override fun listSystem(): List<RuntimeCandidate> = listOf(
            RuntimeCandidate(RuntimeKinds.JAVA, "17.0.9", "/fake/java17", RuntimeKinds.JAVA, false, true, "Java 17"),
        )
        override fun listManaged(): List<RuntimeCandidate> = emptyList()
        override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate = listSystem().first()
        override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("unsupported")
    }

    @Test
    fun `Endlink 声明代理能力而不冒称服务端插件或 RCON`() {
        val module = EndlinkTargetModule(javaProvisioner = fakeJava())
        assertEquals("PROXY", module.role)
        assertTrue(module.capabilities.proxyBackends)
        assertFalse(module.capabilities.plugins)
        assertFalse(module.capabilities.rcon)
        assertFalse(module.capabilities.agent)
        assertFalse(module.capabilities.geyser)
        assertTrue(module.securityNotice.contains("online-mode=false"))
        assertTrue(module.notes.any { it.contains("NetherNet") })
    }

    @Test
    fun `安装 Endlink 写入代理与后端配置并生成启动命令`(@TempDir dir: Path) {
        val jarBytes = "fake-endlink-jar".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(jarBytes).joinToString("") { "%02x".format(it) }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/Endlink.jar") { exchange ->
            exchange.sendResponseHeaders(200, jarBytes.size.toLong())
            exchange.responseBody.use { it.write(jarBytes) }
        }
        server.start()
        try {
            val provisioner = fakeJava()
            val module = EndlinkTargetModule(
                cacheDir = dir.resolve("cache"),
                javaProvisioner = provisioner,
                assetUrlOverride = "http://127.0.0.1:${server.address.port}/Endlink.jar",
                assetSha256Override = sha,
            )
            val instanceDir = dir.resolve("instance")
            val request = BedrockDeployRequest(
                name = "测试代理",
                target = "ENDLINK",
                version = "0.9.0",
                serverPort = 19432,
                extraPort = 19433,
                properties = mapOf("backend.host" to "127.0.0.1"),
            )
            module.install(
                InstallContext(
                    instanceDir = instanceDir,
                    version = "0.9.0",
                    host = HostPlatform("linux", "x86_64"),
                    runtime = provisioner.listSystem().first(),
                    runtimeProvisioner = provisioner,
                    request = request,
                    log = {},
                    progress = { _, _ -> },
                    cancel = AtomicBoolean(false),
                ),
            )
            assertTrue(Files.isRegularFile(instanceDir.resolve("Endlink.jar")))
            val config = Files.readString(instanceDir.resolve("config.properties"))
            assertTrue(config.contains("listener.port=19432"))
            assertTrue(config.contains("backend.host=127.0.0.1"))
            assertTrue(config.contains("backend.port=19433"))
            assertTrue(config.contains("nethernet.enabled=true"))
            val launch = module.launchSpec(
                LaunchContext(
                    instanceDir = instanceDir,
                    version = "0.9.0",
                    host = HostPlatform("linux", "x86_64"),
                    runtime = provisioner.listSystem().first(),
                    request = LaunchRequest(serverPort = 19432, extraPort = 19433),
                ),
            )
            assertEquals("/fake/java17", launch.command.first())
            assertTrue(launch.command.contains("config.properties"))
            assertEquals("Endlink .* listening on", launch.readyPattern)
            assertTrue(Regex(launch.readyPattern).containsMatchIn("Endlink 0.9.0 listening on 0.0.0.0:19132 as 'server' for Bedrock 1.26.70"))
            assertFalse(Regex(launch.readyPattern).containsMatchIn("Backend verification endpoint listening on 127.0.0.1:19135."))
            assertEquals("stop", launch.stopCommand)
        } finally {
            server.stop(0)
        }
    }
}
