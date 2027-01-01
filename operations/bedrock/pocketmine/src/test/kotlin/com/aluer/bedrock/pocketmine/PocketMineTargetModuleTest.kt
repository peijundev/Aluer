package com.aluer.bedrock.pocketmine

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

class PocketMineTargetModuleTest {
    private fun fakePhp(usable: Boolean): RuntimeProvisioner = object : RuntimeProvisioner {
        override val kind: String = RuntimeKinds.PHP
        override fun listSystem(): List<RuntimeCandidate> = listOf(
            RuntimeCandidate(
                kind = RuntimeKinds.PHP,
                version = "8.2.30",
                path = "/fake/php",
                source = RuntimeSources.SYSTEM,
                managed = false,
                usable = usable,
                summary = "fake php",
            ),
        )
        override fun listManaged(): List<RuntimeCandidate> = emptyList()
        override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate = listSystem().first()
        override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("unsupported")
    }

    @Test
    fun `PocketMine 明确标记 EOL 且只声明插件与网络保护`() {
        val module = PocketMineTargetModule(phpProvisioner = fakePhp(true))
        assertEquals("EOL", module.maintenanceStatus)
        assertTrue(module.capabilities.plugins)
        assertTrue(module.capabilities.networkProtection)
        assertFalse(module.capabilities.rcon)
        assertFalse(module.capabilities.agent)
        assertFalse(module.capabilities.eulaFile)
        assertEquals("plugins", module.capabilities.pluginDirectory)
        assertEquals(listOf("phar"), module.capabilities.pluginExtensions)
        assertEquals("8.1", module.runtimeRequirement.minVersion)
    }

    @Test
    fun `PocketMine 兼容性提示 EOL 并按 PHP 依赖判断`() {
        val available = PocketMineTargetModule(phpProvisioner = fakePhp(true))
            .checkCompatibility(com.aluer.bedrock.common.HostPlatform("linux", "x86_64"))
        assertEquals(CompatibilityStatuses.AVAILABLE, available.status)
        assertTrue(available.issues.any { it.code == "eol" })
        val needs = PocketMineTargetModule(phpProvisioner = fakePhp(false))
            .checkCompatibility(com.aluer.bedrock.common.HostPlatform("linux", "x86_64"))
        assertEquals(CompatibilityStatuses.NEEDS_RUNTIME, needs.status)
        val mac = PocketMineTargetModule(phpProvisioner = fakePhp(true))
            .checkCompatibility(com.aluer.bedrock.common.HostPlatform("macos", "x86_64"))
        assertEquals(CompatibilityStatuses.INCOMPATIBLE, mac.status)
    }

    @Test
    fun `PhpRuntimeProvisioner 要求 64 位与 PMMP 专用扩展`(@TempDir dir: Path) {
        assumeFalse(System.getProperty("os.name").orEmpty().lowercase().contains("win"))
        val extensions = PhpRuntimeProvisioner.REQUIRED_EXTENSIONS.joinToString(",") { "\"$it\"" }
        val good = dir.resolve("php-good")
        Files.writeString(good, "#!/bin/sh\necho '{\"v\":\"8.2.30\",\"bits\":64,\"ext\":[$extensions],\"m\":\"x86_64\"}'\n")
        val bad = dir.resolve("php-bad")
        Files.writeString(bad, "#!/bin/sh\necho '{\"v\":\"8.2.30\",\"bits\":64,\"ext\":[\"openssl\",\"curl\"],\"m\":\"x86_64\"}'\n")
        listOf(good, bad).forEach {
            Files.setPosixFilePermissions(
                it,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
            )
        }
        val provisioner = PhpRuntimeProvisioner(
            runtimeStoreRoot = dir.resolve("runtimes"),
            cacheDir = dir.resolve("cache"),
            systemCandidatesProvider = { listOf(good.toString(), bad.toString()) },
        )
        val candidates = provisioner.listSystem()
        val goodCandidate = candidates.first { it.path == good.toAbsolutePath().normalize().toString() }
        assertTrue(goodCandidate.usable, goodCandidate.issues.joinToString())
        val badCandidate = candidates.first { it.path == bad.toAbsolutePath().normalize().toString() }
        assertFalse(badCandidate.usable)
        assertTrue(badCandidate.issues.any { it.contains("pmmpthread") })
        assertTrue(badCandidate.issues.any { it.contains("yaml") })
    }

    @Test
    fun `PHP 源码构建配方固定脚本摘要并仅在 Linux x64 可用`() {
        val recipe = PocketMinePhpSourceBuildRecipe(
            downloader = com.aluer.bedrock.common.BedrockDownloader(),
            cacheDir = Path.of(System.getProperty("java.io.tmpdir")),
        )
        val probeLinux = recipe.probe(com.aluer.bedrock.common.HostPlatform("linux", "x86_64"))
        assertTrue(probeLinux.supported)
        assertTrue(recipe.probe(com.aluer.bedrock.common.HostPlatform("windows", "x86_64")).supported.not())
        assertTrue(recipe.probe(com.aluer.bedrock.common.HostPlatform("linux", "aarch64")).supported.not())
        assertEquals(64, PocketMinePhpSourceBuildRecipe.COMPILE_SCRIPT_SHA256.length)
    }
}
