package com.aluer.selfhost

import com.aluer.protocol.log.LogEntry
import com.aluer.protocol.log.LogLevels
import com.aluer.protocol.log.LogSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList

class MinecraftServerProcessManagerTest {

    private fun writeScript(path: Path, content: String) {
        Files.writeString(path, content)
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
    }

    private fun fakeJavaScript(tempDir: Path): Path {
        val script = tempDir.resolve("fake-java.sh")
        writeScript(
            script,
            """
            #!/bin/sh
            echo "[12:00:00 INFO]: Starting Paper server"
            echo "[12:00:00 WARN]: Sample warning line"
            echo "[12:00:00 INFO]: Done (0.123s)! For help, type \"help\""
            while IFS= read -r line; do
              echo "[12:00:00 INFO]: got: ${'$'}line"
              if [ "${'$'}line" = "stop" ]; then
                exit 0
              fi
            done
            """.trimIndent() + "\n",
        )
        return script
    }

    @Test
    fun `start publishes merged output lines waits for Done sends command and stops via stdin`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        Files.writeString(serverDir.resolve("paper.jar"), "fake-jar")
        val script = fakeJavaScript(tempDir)
        val logs = CopyOnWriteArrayList<LogEntry>()
        val manager = MinecraftServerProcessManager(
            logSink = { entry -> logs.add(entry) },
            defaultStartupTimeoutSeconds = 10,
        )
        try {
            val result = manager.start(serverDir, script.toString(), 512, "paper.jar", 10, "job-1")
            assertTrue(result.started, result.message)
            assertFalse(result.adopted)
            assertNotNull(result.pid)
            assertTrue(manager.isRunning())

            assertTrue(logs.any {
                it.source == LogSources.MINECRAFT &&
                    it.logger == "minecraft" &&
                    it.fields["jobId"] == "job-1" &&
                    it.message.contains("Done (0.123s)!")
            })
            val warn = logs.firstOrNull { it.message.contains("Sample warning line") }
            assertNotNull(warn)
            assertEquals(LogLevels.WARN, warn!!.level)

            assertTrue(manager.sendCommand("hello"))
            val pollDeadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < pollDeadline &&
                logs.none { it.message.contains("got: hello") }
            ) {
                Thread.sleep(50)
            }
            assertTrue(logs.any { it.message.contains("got: hello") })

            val stop = manager.stop(5)
            assertTrue(stop.stopped)
            assertFalse(manager.isRunning())
            Thread.sleep(200)
            assertTrue(logs.any { it.message.contains("got: stop") })
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `start rejects missing jar or invalid java`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        val manager = MinecraftServerProcessManager(logSink = {})
        try {
            val missingJar = assertThrows(SetupException::class.java) {
                manager.start(serverDir, "/usr/bin/java", 512, "paper.jar", 5)
            }
            assertTrue(missingJar.message!!.contains("JAR 不存在"))

            Files.writeString(serverDir.resolve("paper.jar"), "fake")
            val missingJava = assertThrows(SetupException::class.java) {
                manager.start(serverDir, tempDir.resolve("no-such-java").toString(), 512, "paper.jar", 5)
            }
            assertTrue(missingJava.message!!.contains("Java 可执行文件不存在"))
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `existing process in same directory is adopted instead of launching duplicate`(@TempDir tempDir: Path) {
        val serverDir = tempDir.resolve("server")
        Files.createDirectories(serverDir)
        Files.writeString(serverDir.resolve("paper.jar"), "fake")
        val script = tempDir.resolve("external.sh")
        writeScript(script, "#!/bin/sh\nwhile true; do sleep 1; done\n")
        val external = ProcessBuilder(script.toString(), "-Xms512M", "-Xmx512M", "-jar", "paper.jar", "nogui")
            .directory(serverDir.toFile())
            .start()
        val manager = MinecraftServerProcessManager(logSink = {}, defaultStartupTimeoutSeconds = 5)
        try {
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline && !ProcessHandle.of(external.pid()).map { it.isAlive }.orElse(false)) {
                Thread.sleep(50)
            }
            val result = manager.start(serverDir, script.toString(), 512, "paper.jar", 5)
            assertTrue(result.started, result.message)
            assertTrue(result.adopted, result.message)
            assertEquals(external.pid(), result.pid)
            assertEquals(1L, ProcessHandle.allProcesses().filter {
                it.pid() == external.pid() && it.isAlive
            }.count())
            val stop = manager.stop(2)
            assertTrue(stop.stopped)
            assertFalse(manager.isRunning())
        } finally {
            manager.shutdown()
            external.destroyForcibly()
        }
    }

    @Test
    fun `log level parsing handles paper and bukkit formats`() {
        assertEquals(LogLevels.INFO, MinecraftServerProcessManager.parseLogLevel("[12:34:56 INFO]: [Server] hello"))
        assertEquals(LogLevels.WARN, MinecraftServerProcessManager.parseLogLevel("[12:34:56 WARN]: warning"))
        assertEquals(LogLevels.ERROR, MinecraftServerProcessManager.parseLogLevel("[12:34:56 ERROR]: failure"))
        assertEquals(LogLevels.ERROR, MinecraftServerProcessManager.parseLogLevel("[12:34:56] [Server thread/ERROR]: boom"))
        assertEquals(LogLevels.WARN, MinecraftServerProcessManager.parseLogLevel("[12:34:56] [Server thread/WARN]: warn"))
        assertEquals(LogLevels.INFO, MinecraftServerProcessManager.parseLogLevel("plain message"))
    }
}
