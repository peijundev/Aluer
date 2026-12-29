package com.aluer.selfhost

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class ManagedJavaRuntimeManagerTest {
    private lateinit var server: HttpServer
    @Volatile
    private var archiveBytes: ByteArray = ByteArray(0)
    @Volatile
    private var archiveName: String = "OpenJDK21U-jre.tar.gz"
    @Volatile
    private var checksum: String = ""
    @Volatile
    private var expectedSize: Long = 0

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun setArchive(bytes: ByteArray, checksumOverride: String? = null) {
        archiveBytes = bytes
        checksum = checksumOverride ?: sha256(bytes)
        expectedSize = bytes.size.toLong()
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        when {
            path.contains("/assets/latest/") -> {
                val json = """
                    [{"binary":{"package":{
                      "name":"$archiveName",
                      "link":"http://127.0.0.1:${server.address.port}/files/$archiveName",
                      "checksum":"$checksum",
                      "size":$expectedSize
                    }},"version":{"semver":"21.0.2+1"}}]
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
            }
            path.startsWith("/files/") -> {
                exchange.sendResponseHeaders(200, archiveBytes.size.toLong())
                exchange.responseBody.use { it.write(archiveBytes) }
            }
            else -> {
                exchange.sendResponseHeaders(404, 0)
                exchange.close()
            }
        }
    }

    private fun manager(temp: Path, autoProvision: Boolean = true): ManagedJavaRuntimeManager = ManagedJavaRuntimeManager(
        javaRoot = temp.resolve("java"),
        cacheDir = temp.resolve("cache/java"),
        autoProvision = autoProvision,
        metadataBaseUrl = "http://127.0.0.1:${server.address.port}/v3",
        osKey = "linux",
        archKey = "x64",
    )

    @Test
    fun `provisions temurin archive with checksum verification and extraction`(@TempDir temp: Path) {
        setArchive(tarGz("jdk-21.0.2+1" to mapOf(
            "bin/java" to "#!/bin/sh\necho java\n",
            "release" to "JAVA_VERSION=\"21.0.2\"\nIMPLEMENTOR=\"Eclipse Adoptium\"\n",
        )))
        val manager = manager(temp)
        val logs = ArrayList<String>()
        val runtime = manager.provision(21, log = { logs.add(it) })
        assertTrue(runtime.managed)
        assertEquals(21, runtime.majorVersion)
        assertTrue(Files.isRegularFile(Path.of(runtime.path)))
        assertTrue(logs.any { it.contains("托管 Java 21 已安装") })
        val detected = manager.detectManagedRuntimes()
        assertEquals(1, detected.size)
        assertEquals(21, detected.first().majorVersion)
        // 再次调用直接复用已安装运行时，不重新下载
        val reused = manager.ensureRuntime(21)
        assertEquals(runtime.path, reused.path)
    }

    @Test
    fun `rejects archive when checksum mismatches`(@TempDir temp: Path) {
        setArchive(tarGz("jdk-21" to mapOf("bin/java" to "x", "release" to "JAVA_VERSION=\"21\"\n")), "0".repeat(64))
        val manager = manager(temp)
        val error = assertThrows(SetupException::class.java) { manager.provision(21) }
        assertTrue(error.message.orEmpty().contains("SHA-256"))
        assertTrue(manager.detectManagedRuntimes().isEmpty())
    }

    @Test
    fun `blocks path traversal entries in archives`(@TempDir temp: Path) {
        setArchive(tarGz("jdk-21" to mapOf(
            "bin/java" to "x",
            "release" to "JAVA_VERSION=\"21\"\n",
            "../../../evil.txt" to "evil",
        )))
        val manager = manager(temp)
        manager.provision(21)
        assertFalse(Files.exists(temp.resolve("evil.txt")))
        assertFalse(Files.exists(temp.parent.resolve("evil.txt")))
        assertNotNull(manager.detectManagedRuntimes().firstOrNull())
    }

    @Test
    fun `ensureRuntime falls back to local runtime when auto provision disabled`(@TempDir temp: Path) {
        val manager = manager(temp, autoProvision = false)
        val local = listOf(com.aluer.protocol.setup.JavaRuntimeDto(path = "/jdk21/bin/java", version = "21.0.2", majorVersion = 21))
        val chosen = manager.ensureRuntime(17, localRuntimes = local)
        assertEquals("/jdk21/bin/java", chosen.path)
        assertThrows(SetupException::class.java) { manager.ensureRuntime(25, localRuntimes = local) }
    }

    private fun tarGz(root: Pair<String, Map<String, String>>): ByteArray {
        val (rootName, files) = root
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip ->
            for ((relative, content) in files) {
                val bytes = content.toByteArray(StandardCharsets.UTF_8)
                val header = ByteArray(512)
                val name = "$rootName/$relative"
                val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
                System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, 100))
                writeField(header, 100, 8, "0000755")
                writeField(header, 108, 8, "0000000")
                writeField(header, 116, 8, "0000000")
                writeField(header, 124, 12, java.lang.Long.toOctalString(bytes.size.toLong()).padStart(11, '0'))
                writeField(header, 136, 12, "00000000000")
                for (i in 148 until 156) header[i] = ' '.code.toByte()
                header[156] = '0'.code.toByte()
                val magic = "ustar".toByteArray(StandardCharsets.US_ASCII)
                System.arraycopy(magic, 0, header, 257, magic.size)
                header[263] = '0'.code.toByte()
                header[264] = '0'.code.toByte()
                var sum = 0
                for (byte in header) sum += byte.toInt() and 0xFF
                writeField(header, 148, 8, java.lang.Integer.toOctalString(sum).padStart(6, '0'))
                gzip.write(header)
                gzip.write(bytes)
                val padding = (512 - (bytes.size % 512)) % 512
                if (padding > 0) gzip.write(ByteArray(padding))
            }
            gzip.write(ByteArray(1024))
        }
        return out.toByteArray()
    }

    private fun writeField(buffer: ByteArray, offset: Int, length: Int, text: String) {
        val bytes = text.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(bytes, 0, buffer, offset, minOf(bytes.size, length))
        if (bytes.size < length) buffer[offset + bytes.size] = 0
    }
}
