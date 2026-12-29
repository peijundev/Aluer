package com.aluer.selfhost

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ServerPropertiesStoreTest {

    private val store = ServerPropertiesStore()

    @Test
    fun `merge preserves comments order and unknown keys`() {
        val existing = """
            #Minecraft server properties
            #Mon Jan 01 00:00:00 UTC 2026
            motd=A Minecraft Server
            server-port=25565
            allow-flight=false
            rcon.password=old
            # keep this comment
            unknown.custom-key=hello=world
            enable-rcon=false
        """.trimIndent() + "\n"

        val merged = store.merge(
            existing,
            linkedMapOf(
                "server-port" to "25570",
                "enable-rcon" to "true",
                "rcon.port" to "25580",
                "rcon.password" to "new-password",
            ),
        )

        assertTrue(merged.startsWith("#Minecraft server properties\n#Mon Jan 01 00:00:00 UTC 2026\n"))
        assertTrue(merged.contains("motd=A Minecraft Server\n"))
        assertTrue(merged.contains("allow-flight=false\n"))
        assertTrue(merged.contains("# keep this comment\n"))
        assertTrue(merged.contains("unknown.custom-key=hello=world\n"))
        assertTrue(merged.contains("server-port=25570\n"))
        assertTrue(merged.contains("enable-rcon=true\n"))
        assertTrue(merged.contains("rcon.password=new-password\n"))
        assertTrue(merged.contains("rcon.port=25580\n"))
        assertFalse(merged.contains("server-port=25565"))
        assertFalse(merged.contains("rcon.password=old"))
        // 顺序：原 server-port 位置被替换在 motd 之后、allow-flight 之前
        assertTrue(merged.indexOf("motd=") < merged.indexOf("server-port=25570"))
        assertTrue(merged.indexOf("server-port=25570") < merged.indexOf("allow-flight="))
        assertFalse(merged.endsWith("\n\n"))
        // 幂等
        assertEquals(merged, store.merge(merged, linkedMapOf(
            "server-port" to "25570",
            "enable-rcon" to "true",
            "rcon.port" to "25580",
            "rcon.password" to "new-password",
        )))
    }

    @Test
    fun `write creates missing file and directory`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        val file = store.write(
            serverDir,
            linkedMapOf("server-port" to "25565", "enable-rcon" to "true", "rcon.port" to "25575", "rcon.password" to "secret"),
        )
        assertTrue(Files.isRegularFile(file))
        val content = Files.readString(file)
        assertTrue(content.contains("server-port=25565"))
        assertTrue(content.contains("enable-rcon=true"))
        assertTrue(content.contains("rcon.port=25575"))
        assertTrue(content.contains("rcon.password=secret"))
    }

    @Test
    fun `read and parse handle comments escapes and multiline motd`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        store.write(
            serverDir,
            linkedMapOf(
                "motd" to "Line1\nLine2 §aGreen",
                "online-mode" to "true",
                "resource-pack-prompt" to "hello=world:test",
            ),
        )
        val parsed = store.read(serverDir)
        assertEquals("Line1\nLine2 §aGreen", parsed["motd"])
        assertEquals("true", parsed["online-mode"])
        assertEquals("hello=world:test", parsed["resource-pack-prompt"])

        val fromEscapes = store.parse(
            """
            # comment
            motd=Hello\u0020World\nSecond
            key\:with\=sep=value\:with\=chars
            """.trimIndent(),
        )
        assertEquals("Hello World\nSecond", fromEscapes["motd"])
        assertEquals("value:with=chars", fromEscapes["key:with=sep"])
        assertTrue(store.read(tempDir.resolve("missing")).isEmpty())
    }

    @Test
    fun `server dir validation rejects root and system directories`(@TempDir tempDir: Path) {
        assertThrows(SetupValidationException::class.java) { ServerPropertiesStore.validateServerDir("") }
        assertThrows(SetupValidationException::class.java) { ServerPropertiesStore.validateServerDir("   ") }
        assertThrows(SetupValidationException::class.java) { ServerPropertiesStore.validateServerDir("/") }
        assertThrows(SetupValidationException::class.java) { ServerPropertiesStore.validateServerDir("/etc/minecraft") }
        assertThrows(SetupValidationException::class.java) { ServerPropertiesStore.validateServerDir("/usr/local/mc") }
        assertThrows(SetupValidationException::class.java) { ServerPropertiesStore.validateServerDir("/tmp") }
        val allowed = ServerPropertiesStore.validateServerDir(tempDir.resolve("mc-server").toString())
        assertTrue(allowed.isAbsolute)
        assertEquals("mc-server", allowed.fileName.toString())
    }
}
