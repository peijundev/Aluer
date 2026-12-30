package com.aluer.deploy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class EmbeddedAgentExtractorTest {

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifest(entries: List<EmbeddedAgentEntry>): String = buildString {
        appendLine("agents.count=${entries.size}")
        entries.forEachIndexed { index, entry ->
            appendLine("agent.$index.platform=${entry.platform}")
            appendLine("agent.$index.gameVersion=${entry.gameVersion}")
            appendLine("agent.$index.fileName=${entry.fileName}")
            appendLine("agent.$index.sha256=${entry.sha256}")
            appendLine("agent.$index.size=${entry.sizeBytes}")
        }
    }

    private fun loader(manifest: String, files: Map<String, ByteArray>): (String) -> InputStream? = { path ->
        when {
            path == "aluer/tools/agents.properties" -> ByteArrayInputStream(manifest.toByteArray())
            else -> files[path]?.let { ByteArrayInputStream(it) }
        }
    }

    @Test
    fun `extracts embedded agents to tools verifies sha and skips unchanged files`(@TempDir tempDir: Path) {
        val bukkitBytes = "bukkit-agent-jar".toByteArray()
        val fabricBytes = "fabric-agent-jar".toByteArray()
        val entries = listOf(
            EmbeddedAgentEntry("bukkit", "1.21.1", "aluer-serverutility-agent-bukkit.jar", sha256(bukkitBytes), bukkitBytes.size.toLong()),
            EmbeddedAgentEntry("fabric", "1.21.1", "aluer-serverutility-agent-fabric-1.21.1.jar", sha256(fabricBytes), fabricBytes.size.toLong()),
        )
        val manifest = manifest(entries)
        val files = mapOf(
            "aluer/tools/aluer-serverutility-agent-bukkit.jar" to bukkitBytes,
            "aluer/tools/aluer-serverutility-agent-fabric-1.21.1.jar" to fabricBytes,
        )
        val toolsDir = tempDir.resolve("tools")
        val first = EmbeddedAgentExtractor.extractAll(toolsDir, loader(manifest, files))
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(2, first.extracted.size)
        assertTrue(first.skipped.isEmpty())
        assertTrue(Files.readAllBytes(toolsDir.resolve("aluer-serverutility-agent-bukkit.jar")).contentEquals(bukkitBytes))
        assertTrue(Files.readAllBytes(toolsDir.resolve("aluer-serverutility-agent-fabric-1.21.1.jar")).contentEquals(fabricBytes))
        assertEquals(sha256(bukkitBytes), Files.readString(toolsDir.resolve("aluer-serverutility-agent-bukkit.jar.sha256")).substringBefore(' '))

        val second = EmbeddedAgentExtractor.extractAll(toolsDir, loader(manifest, files))
        assertTrue(second.errors.isEmpty())
        assertTrue(second.extracted.isEmpty())
        assertEquals(2, second.skipped.size)
    }

    @Test
    fun `reports checksum mismatch and rejects unsafe file names`(@TempDir tempDir: Path) {
        val badBytes = "tampered".toByteArray()
        val unsafeBytes = "unsafe".toByteArray()
        val entries = listOf(
            EmbeddedAgentEntry("fabric", "1.21.1", "aluer-serverutility-agent-fabric-1.21.1.jar", "0".repeat(64), badBytes.size.toLong()),
            EmbeddedAgentEntry("forge", "1.21.1", "../evil.jar", sha256(unsafeBytes), unsafeBytes.size.toLong()),
        )
        val files = mapOf(
            "aluer/tools/aluer-serverutility-agent-fabric-1.21.1.jar" to badBytes,
            "aluer/tools/../evil.jar" to unsafeBytes,
        )
        val result = EmbeddedAgentExtractor.extractAll(tempDir.resolve("tools"), loader(manifest(entries), files))
        assertEquals(2, result.errors.size)
        assertTrue(result.extracted.isEmpty())
        assertFalse(Files.exists(tempDir.resolve("evil.jar")))
        assertFalse(Files.exists(tempDir.resolve("tools/aluer-serverutility-agent-fabric-1.21.1.jar")))
    }

    @Test
    fun `missing manifest returns empty report without creating directories`(@TempDir tempDir: Path) {
        val toolsDir = tempDir.resolve("tools")
        val result = EmbeddedAgentExtractor.extractAll(toolsDir) { null }
        assertTrue(result.extracted.isEmpty())
        assertTrue(result.errors.isEmpty())
        assertFalse(Files.exists(toolsDir))
    }
}
