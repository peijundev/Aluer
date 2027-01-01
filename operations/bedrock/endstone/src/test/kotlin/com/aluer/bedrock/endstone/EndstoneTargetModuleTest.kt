package com.aluer.bedrock.endstone

import com.aluer.bedrock.common.HostPlatform
import com.aluer.bedrock.common.ProvisionContext
import com.aluer.bedrock.common.RuntimeCandidate
import com.aluer.bedrock.common.RuntimeProvisioner
import com.aluer.protocol.deployment.CompatibilityStatuses
import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

class EndstoneTargetModuleTest {
    private fun fakePython(usable: Boolean): RuntimeProvisioner = object : RuntimeProvisioner {
        override val kind: String = RuntimeKinds.PYTHON
        override fun listSystem(): List<RuntimeCandidate> = listOf(
            RuntimeCandidate(
                kind = RuntimeKinds.PYTHON,
                version = if (usable) "3.12.4" else "3.10.1",
                path = "/fake/python3",
                source = RuntimeSources.SYSTEM,
                managed = false,
                usable = usable,
                summary = "fake python",
            ),
        )
        override fun listManaged(): List<RuntimeCandidate> = emptyList()
        override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate = listSystem().first()
        override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("unsupported")
    }

    @Test
    fun `Endstone 能力保守且与 BDS Python 运行时声明一致`() {
        val module = EndstoneTargetModule(pythonProvisioner = fakePython(true))
        assertTrue(module.capabilities.plugins)
        assertTrue(module.capabilities.networkProtection)
        assertFalse(module.capabilities.rcon)
        assertFalse(module.capabilities.agent)
        assertFalse(module.capabilities.mods)
        assertFalse(module.capabilities.geyser)
        assertEquals("bedrock_server/plugins", module.capabilities.pluginDirectory)
        assertTrue(module.capabilities.pluginExtensions.containsAll(listOf("whl", "so", "dll")))
        assertEquals(RuntimeKinds.PYTHON, module.runtimeRequirement.kind)
        assertEquals("3.11", module.runtimeRequirement.minVersion)
        assertTrue(module.runtimeRequirement.sources.containsAll(listOf(RuntimeSources.SYSTEM, RuntimeSources.MANAGED, RuntimeSources.SOURCE_BUILD)))
    }

    @Test
    fun `Endstone 兼容性根据 Python 与平台判断`() {
        val available = EndstoneTargetModule(pythonProvisioner = fakePython(true)).checkCompatibility(HostPlatform("linux", "x86_64"))
        assertEquals(CompatibilityStatuses.AVAILABLE, available.status)
        val needs = EndstoneTargetModule(pythonProvisioner = fakePython(false)).checkCompatibility(HostPlatform("linux", "x86_64"))
        assertEquals(CompatibilityStatuses.NEEDS_RUNTIME, needs.status)
        val mac = EndstoneTargetModule(pythonProvisioner = fakePython(true)).checkCompatibility(HostPlatform("macos", "x86_64"))
        assertEquals(CompatibilityStatuses.INCOMPATIBLE, mac.status)
        val arm = EndstoneTargetModule(pythonProvisioner = fakePython(true)).checkCompatibility(HostPlatform("linux", "aarch64"))
        assertEquals(CompatibilityStatuses.INCOMPATIBLE, arm.status)
    }

    @Test
    fun `PythonRuntimeProvisioner 校验系统 Python 版本与 ABI 探测`(@TempDir dir: Path) {
        assumeFalse(System.getProperty("os.name").orEmpty().lowercase().contains("win"))
        val script = dir.resolve("python3")
        Files.writeString(script, "#!/bin/sh\necho '{\"v\":\"3.12.4\",\"bits\":64,\"machine\":\"x86_64\",\"exec\":\"/usr/bin/python3\",\"impl\":\"CPython\"}'\n")
        Files.setPosixFilePermissions(
            script,
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
        )
        val old = dir.resolve("python3-old")
        Files.writeString(old, "#!/bin/sh\necho '{\"v\":\"3.10.11\",\"bits\":64,\"machine\":\"x86_64\",\"exec\":\"$old\",\"impl\":\"CPython\"}'\n")
        Files.setPosixFilePermissions(
            old,
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
        )
        val provisioner = PythonRuntimeProvisioner(
            runtimeStoreRoot = dir.resolve("runtimes"),
            cacheDir = dir.resolve("cache"),
            systemCandidatesProvider = { listOf(script.toString(), old.toString()) },
        )
        val candidates = provisioner.listSystem()
        assertEquals(2, candidates.size)
        val modern = candidates.first { it.path == script.toAbsolutePath().normalize().toString() }
        assertTrue(modern.usable, modern.issues.joinToString())
        val legacy = candidates.first { it.path == old.toAbsolutePath().normalize().toString() }
        assertFalse(legacy.usable)
        assertTrue(legacy.issues.any { it.contains("3.11") })
    }
}
