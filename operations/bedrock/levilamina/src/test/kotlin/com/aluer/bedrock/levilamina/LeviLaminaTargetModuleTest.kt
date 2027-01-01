package com.aluer.bedrock.levilamina

import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.InstallContext
import com.aluer.bedrock.common.LaunchContext
import com.aluer.bedrock.common.LaunchRequest
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.protocol.deployment.BedrockDeployRequest
import com.aluer.protocol.deployment.CompatibilityStatuses
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

class LeviLaminaTargetModuleTest {
    private fun fakeLip(): RuntimeProvisioner = object : RuntimeProvisioner {
        override val kind: String = RuntimeKinds.LIP
        override fun listSystem(): List<RuntimeCandidate> = listOf(
            RuntimeCandidate(RuntimeKinds.LIP, "0.50.0", "/fake/lip", RuntimeSources.SYSTEM, false, true, "lip 0.50.0"),
        )
        override fun listManaged(): List<RuntimeCandidate> = emptyList()
        override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate = listSystem().first()
        override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("unsupported")
    }

    @Test
    fun `LeviLamina 声明 Mods 能力且 Linux 标记实验性`() {
        val lip = fakeLip()
        val module = LeviLaminaTargetModule(lipProvisioner = lip, wineProbe = { "/usr/bin/wine" })
        assertTrue(module.capabilities.mods)
        assertFalse(module.capabilities.plugins)
        assertFalse(module.capabilities.rcon)
        assertEquals(CompatibilityStatuses.AVAILABLE, module.checkCompatibility(HostPlatform("windows", "x86_64")).status)
        val linux = module.checkCompatibility(HostPlatform("linux", "x86_64"))
        assertEquals(CompatibilityStatuses.EXPERIMENTAL, linux.status)
        assertTrue(linux.summary.contains("Wine"))
        val linuxNoWine = LeviLaminaTargetModule(lipProvisioner = lip, wineProbe = { null })
            .checkCompatibility(HostPlatform("linux", "x86_64"))
        assertEquals(CompatibilityStatuses.EXPERIMENTAL, linuxNoWine.status)
        assertTrue(linuxNoWine.issues.any { it.code == "wine-missing" })
    }

    @Test
    fun `Windows 通过 lip setup 安装并写入 mods 与配置`(@TempDir dir: Path) {
        val lip = fakeLip()
        val commands = ArrayList<List<String>>()
        val module = LeviLaminaTargetModule(
            lipProvisioner = lip,
            wineProbe = { null },
            setupCommandOverride = { command, workingDir ->
                commands += command
                Files.writeString(workingDir.resolve("bedrock_server_mod.exe"), "fake")
                0
            },
        )
        val instanceDir = dir.resolve("instance")
        val request = BedrockDeployRequest(
            name = "测试 LL",
            target = "LEVILAMINA",
            version = "26.60.14",
            serverPort = 19532,
            acceptLicense = true,
        )
        val installed = module.install(
            InstallContext(
                instanceDir = instanceDir,
                version = "26.60.14",
                host = HostPlatform("windows", "x86_64"),
                runtime = lip.listSystem().first(),
                runtimeProvisioner = lip,
                request = request,
                log = {},
                progress = { _, _ -> },
                cancel = AtomicBoolean(false),
            ),
        )
        assertEquals("1.26.60", installed.metadata["bdsVersion"])
        assertTrue(Files.isDirectory(instanceDir.resolve("mods")))
        assertTrue(Files.readString(instanceDir.resolve("server.properties")).contains("server-port=19532"))
        val setup = commands.single()
        assertTrue(setup.contains("setup"))
        assertTrue(setup.contains("1.26.60"))
        assertTrue(setup.contains("levilamina@26.60.14"))
        assertTrue(setup.contains("--accept-eula"))
        val launch = module.launchSpec(
            LaunchContext(
                instanceDir = instanceDir,
                version = "26.60.14",
                host = HostPlatform("windows", "x86_64"),
                runtime = lip.listSystem().first(),
                request = LaunchRequest(serverPort = 19532),
            ),
        )
        assertTrue(launch.command.single().endsWith("bedrock_server_mod.exe"))
        assertEquals("stop", launch.stopCommand)
    }
}
