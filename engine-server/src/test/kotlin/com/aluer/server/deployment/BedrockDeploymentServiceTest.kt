package com.aluer.server.deployment

import com.aluer.bedrock.common.BedrockCapabilities
import com.aluer.bedrock.common.BedrockTargetModule
import com.aluer.bedrock.common.CompatibilityReport
import com.aluer.bedrock.common.ConfigFiles
import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.InstalledTarget
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchSpec
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.bedrock.common.RuntimeRequirement
import com.aluer.bedrock.common.TargetVersion
import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.CompatibilityStatuses
import com.aluer.protocol.deployment.DeploymentTaskStatuses
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimePrepareRequest
import com.aluer.protocol.deployment.RuntimeSources
import com.aluer.protocol.server.ServerConfigUpdateRequest
import com.aluer.server.logs.LogHub
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

class BedrockDeploymentServiceTest {
    private class FakeModule(
        private val failInstall: Boolean = false,
        override val id: String = "BDS",
        private val runtimeRequired: Boolean = false,
    ) : BedrockTargetModule {
        override val displayName: String = "Fake Target"
        override val description: String = "fake"
        override val capabilities: BedrockCapabilities = BedrockCapabilities(networkProtection = true)
        override val runtimeRequirement: RuntimeRequirement = if (runtimeRequired) {
            RuntimeRequirement(RuntimeKinds.PYTHON, "3.11", true, listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED))
        } else {
            RuntimeRequirement(RuntimeKinds.NONE, required = false, sources = emptyList())
        }
        override fun supportedVersions(): List<TargetVersion> = listOf(TargetVersion("1.0.0", recommended = true))
        override fun checkCompatibility(host: HostPlatform): CompatibilityReport =
            CompatibilityReport.available("ok")
        override fun runtimeProvisioner(): RuntimeProvisioner = object : RuntimeProvisioner {
            override val kind: String = RuntimeKinds.PYTHON
            override val defaultVersion: String = "3.12"
            override fun listSystem(): List<RuntimeCandidate> = listOf(
                RuntimeCandidate(RuntimeKinds.PYTHON, "3.12.4", "/usr/bin/python3", RuntimeSources.SYSTEM, false, true, "Python 3.12"),
            )
            override fun listManaged(): List<RuntimeCandidate> = emptyList()
            override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate =
                RuntimeCandidate(RuntimeKinds.PYTHON, "3.12.4", "/managed/python3", RuntimeSources.MANAGED, true, true, "managed")
            override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("unsupported")
        }
        override fun prepareConfig(instanceDir: Path, version: String, request: BedrockDeployRequest, runtime: RuntimeCandidate?, host: HostPlatform) {}
        override fun install(context: InstallContext): InstalledTarget {
            if (failInstall) error("模拟安装失败")
            val dir = context.instanceDir
            Files.createDirectories(dir)
            ConfigFiles.write(dir.resolve("server.properties"), linkedMapOf("server-name" to "Fake", "server-port" to (context.request.serverPort ?: 19132).toString()))
            val script = dir.resolve("fake-server.sh")
            Files.writeString(
                script,
                "#!/bin/sh\necho \"Server started.\"\nwhile IFS= read -r line; do\n  if [ \"${'$'}line\" = \"stop\" ]; then exit 0; fi\ndone\n",
            )
            val launch = launchSpec(
                LaunchContext(
                    instanceDir = dir,
                    version = context.version,
                    host = context.host,
                    runtime = context.runtime,
                    request = com.aluer.bedrock.common.LaunchRequest(context.request.serverPort ?: 19132),
                ),
            )
            return InstalledTarget(context.version, context.runtime, launch, mapOf("marker" to "installed"))
        }
        override fun launchSpec(context: LaunchContext): LaunchSpec = LaunchSpec(
            command = listOf("sh", context.instanceDir.resolve("fake-server.sh").toString()),
            workingDir = context.instanceDir,
            readyPattern = "Server started",
            stopCommand = "stop",
            stopTimeoutSeconds = 5L,
        )
    }

    private fun waitTask(service: BedrockDeploymentService, id: String): com.aluer.protocol.deployment.DeploymentTaskDto {
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline) {
            val task = service.task(id)
            if (task.status != DeploymentTaskStatuses.RUNNING) return task
            Thread.sleep(40)
        }
        error("任务超时: ${service.task(id)}")
    }

    private fun service(
        dir: Path,
        modules: List<BedrockTargetModule>,
    ): BedrockDeploymentService {
        val config = ServerGuardConfig().apply { selfhost.isEnabled = true }
        return BedrockDeploymentService(
            config = config,
            modules = modules,
            store = BedrockInstanceStore(
                path = dir.resolve("state/bedrock-instances.json"),
                serverRoot = dir.resolve("server"),
            ),
            jeStore = null,
            logHub = LogHub(),
            runtimeStoreRoot = dir.resolve("runtimes"),
            cacheDir = dir.resolve("cache"),
        )
    }

    @Test
    fun `部署 BE 实例后可启动、执行控制台命令、保存配置、停止并删除`(@TempDir dir: Path) {
        assumeFalse(System.getProperty("os.name").orEmpty().lowercase().contains("win"))
        val service = service(dir, listOf(FakeModule()))
        try {
            val response = service.deploy(
                BedrockDeployRequest(
                    name = "集成测试 BDS",
                    target = "BDS",
                    version = "1.0.0",
                    serverPort = 19632,
                    autoStart = true,
                ),
            )
            val taskId = response.task?.id ?: error("缺少任务 ID")
            val finished = waitTask(service, taskId)
            assertEquals(DeploymentTaskStatuses.SUCCEEDED, finished.status, finished.error)
            val records = service.store.list()
            assertEquals(1, records.size)
            val record = records.single()
            assertTrue(Files.isRegularFile(Path.of(record.serverDir).resolve("fake-server.sh")))

            val dto = service.listDtos().single()
            assertEquals("BEDROCK", dto.edition)
            assertEquals("BDS", dto.bedrockTarget)
            assertTrue(dto.capabilities?.networkProtection == true)
            assertFalse(dto.capabilities?.rcon == true)
            assertFalse(dto.capabilities?.plugins == true)
            assertTrue(dto.serverRunning)
            assertEquals("READY", dto.phase)

            val config = service.getConfig(record.id)
            assertEquals("Fake", config.properties["server-name"])
            val saved = service.updateConfig(record.id, ServerConfigUpdateRequest(properties = mapOf("server-name" to "Updated")))
            assertEquals(listOf("server-name"), saved.changedKeys)
            assertEquals("Updated", service.getConfig(record.id).properties["server-name"])

            val command = service.sendCommand(record.id, "say hi")
            assertEquals("console", command.transport)
            assertTrue(command.ok)
            assertNotNull(service.listAddons(record.id))

            val stopped = service.stop(record.id)
            assertEquals("STOPPED", stopped.instance?.phase)
            assertFalse(service.listDtos().single().serverRunning)

            assertTrue(service.delete(record.id, deleteFiles = true))
            assertTrue(service.store.list().isEmpty())
            assertFalse(Files.exists(Path.of(record.serverDir)))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `部署时首选端口被本机占用会自动改选空闲端口`(@TempDir dir: Path) {
        assumeFalse(System.getProperty("os.name").orEmpty().lowercase().contains("win"))
        val tcp = ServerSocket(0)
        val udp = DatagramSocket(null)
        val occupiedPort = tcp.localPort
        udp.bind(InetSocketAddress(occupiedPort))
        val service = service(dir, listOf(FakeModule()))
        try {
            val response = service.deploy(
                BedrockDeployRequest(
                    name = "端口占用回退",
                    target = "BDS",
                    version = "1.0.0",
                    serverPort = occupiedPort,
                    autoStart = false,
                ),
            )
            val finished = waitTask(service, response.task!!.id)
            assertEquals(DeploymentTaskStatuses.SUCCEEDED, finished.status, finished.error)
            val record = service.store.list().single()
            assertNotEquals(occupiedPort, record.serverPort, "被占用端口应自动跳过")
            assertTrue(record.serverPort in 1024..65535)
            assertTrue(response.message.contains("自动改用"), "响应应说明端口已自动调整: ${response.message}")
            assertTrue(finished.logs.any { it.contains("自动改用") }, "任务日志应记录端口调整: ${finished.logs}")
        } finally {
            service.shutdown()
            udp.close()
            tcp.close()
        }
    }

    @Test
    fun `安装失败时回滚实例记录与目录`(@TempDir dir: Path) {
        assumeFalse(System.getProperty("os.name").orEmpty().lowercase().contains("win"))
        val service = service(dir, listOf(FakeModule(failInstall = true)))
        try {
            val response = service.deploy(
                BedrockDeployRequest(name = "失败实例", target = "BDS", version = "1.0.0", serverPort = 19642, autoStart = false),
            )
            val finished = waitTask(service, response.task!!.id)
            assertEquals(DeploymentTaskStatuses.FAILED, finished.status)
            assertTrue(finished.error.orEmpty().contains("模拟安装失败"))
            assertTrue(service.store.list().isEmpty())
            assertFalse(Files.exists(dir.resolve("server").resolve(response.task!!.instanceId)))
        } finally {
            service.shutdown()
        }
    }

    @Test
    fun `运行时准备任务支持受管来源并缓存结果`(@TempDir dir: Path) {
        val service = service(dir, listOf(FakeModule(id = "ENDSTONE", runtimeRequired = true)))
        try {
            val targets = service.targets("BEDROCK").targets
            assertEquals(1, targets.size)
            assertTrue(targets.single().compatibility.runtimeRequired)
            val runtimes = service.runtimes("ENDSTONE")
            assertEquals(RuntimeKinds.PYTHON, runtimes.runtimeKind)
            assertTrue(runtimes.system.any { it.usable })

            val task = service.prepareRuntime(RuntimePrepareRequest(target = "ENDSTONE", source = RuntimeSources.MANAGED))
            val finished = waitTask(service, task.id)
            assertEquals(DeploymentTaskStatuses.SUCCEEDED, finished.status, finished.error)
            assertEquals(RuntimeSources.MANAGED, finished.runtimeSource)
            assertEquals("/managed/python3", finished.runtimePath)
        } finally {
            service.shutdown()
        }
    }
}
