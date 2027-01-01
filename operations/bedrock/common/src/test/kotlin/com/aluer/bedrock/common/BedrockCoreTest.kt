package com.aluer.bedrock.common

import com.aluer.protocol.deployment.RuntimeKinds
import com.aluer.protocol.deployment.RuntimeSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BedrockCoreTest {
    @Test
    fun `ConfigFiles 保留注释与已有值并只更新指定键`(@TempDir dir: Path) {
        val file = dir.resolve("server.properties")
        Files.writeString(
            file,
            """
            # comment
            server-name=Old
            server-port=19132
            enable-lan-visibility=true
            """.trimIndent() + "\n",
        )
        ConfigFiles.update(
            path = file,
            defaults = linkedMapOf("server-name" to "Default", "online-mode" to "true"),
            overrides = linkedMapOf("server-name" to "New", "server-port" to "19232"),
        )
        val content = Files.readString(file)
        assertTrue(content.contains("# comment"))
        assertTrue(content.contains("server-name=New"))
        assertTrue(content.contains("server-port=19232"))
        assertTrue(content.contains("enable-lan-visibility=true"))
        assertTrue(content.contains("online-mode=true"))
        assertFalse(content.contains("server-name=Old"))
    }

    @Test
    fun `SafeArchives 拒绝路径穿越条目`(@TempDir dir: Path) {
        val zip = dir.resolve("evil.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use { out ->
            out.putNextEntry(ZipEntry("safe.txt"))
            out.write("ok".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("../escape.txt"))
            out.write("bad".toByteArray())
            out.closeEntry()
        }
        val target = dir.resolve("out")
        SafeArchives.extractZip(zip, target)
        assertEquals("ok", Files.readString(target.resolve("safe.txt")))
        assertFalse(Files.exists(dir.resolve("escape.txt")))
        assertFalse(Files.exists(target.parent.resolve("escape.txt")))
    }

    @Test
    fun `SafeArchives 解压 tar gz 文件与符号链接`(@TempDir dir: Path) {
        val tar = ByteArrayOutputStream()
        fun writeEntry(name: String, content: ByteArray, type: Char = '0', link: String = "") {
            val header = ByteArray(512)
            fun put(text: String, offset: Int, length: Int) {
                val bytes = text.toByteArray(Charsets.US_ASCII)
                System.arraycopy(bytes, 0, header, offset, minOf(bytes.size, length))
            }
            put(name, 0, 100)
            put("0000755\u0000", 100, 8)
            put("0000000\u0000", 108, 8)
            put("0000000\u0000", 116, 8)
            put(content.size.toString(8).padStart(11, '0') + "\u0000", 124, 12)
            put("00000000000\u0000", 136, 12)
            put("        ", 148, 8)
            header[156] = type.code.toByte()
            if (link.isNotEmpty()) put(link, 157, 100)
            put("ustar\u0000", 257, 6)
            put("00", 263, 2)
            var sum = 0
            header.forEach { sum += it.toInt() and 0xff }
            put(sum.toString(8).padStart(6, '0') + "\u0000 ", 148, 8)
            tar.write(header)
            if (content.isNotEmpty()) {
                tar.write(content)
                val pad = (512 - content.size % 512) % 512
                tar.write(ByteArray(pad))
            }
        }
        writeEntry("python/bin/python3", "echo hi\n".toByteArray())
        writeEntry("python/bin/python3.12", "echo hi\n".toByteArray())
        writeEntry("python/bin/python", ByteArray(0), type = '2', link = "python3")
        tar.write(ByteArray(1024))
        val archive = dir.resolve("sample.tar.gz")
        GZIPOutputStream(Files.newOutputStream(archive)).use { it.write(tar.toByteArray()) }
        val target = dir.resolve("out")
        SafeArchives.extractTarGz(archive, target)
        assertEquals("echo hi\n", Files.readString(target.resolve("python/bin/python3")))
        assertTrue(Files.isSymbolicLink(target.resolve("python/bin/python")))
        assertEquals("python3", Files.readSymbolicLink(target.resolve("python/bin/python")).toString())
        assertTrue(Files.isExecutable(target.resolve("python/bin/python3.12")))
    }

    @Test
    fun `RuntimeProvisioner 默认解析拒绝不可用的系统运行时`() {
        val provisioner = object : RuntimeProvisioner {
            override val kind: String = RuntimeKinds.PYTHON
            override fun listSystem(): List<RuntimeCandidate> = listOf(
                RuntimeCandidate(RuntimeKinds.PYTHON, "3.10.0", "/usr/bin/python3", RuntimeSources.SYSTEM, false, false, "too old", listOf("需要 3.11+")),
            )
            override fun listManaged(): List<RuntimeCandidate> = emptyList()
            override fun provisionManaged(version: String, context: ProvisionContext): RuntimeCandidate =
                error("not used")
            override fun buildFromSource(context: ProvisionContext): RuntimeCandidate = error("not used")
        }
        val error = runCatching { provisioner.resolve(RuntimeSources.SYSTEM, "", "/usr/bin/python3") }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message!!.contains("3.11"))
    }

    @Test
    fun `BedrockProcessManager 就绪后可通过 stdin 发送命令并优雅停止`(@TempDir dir: Path) {
        val script = dir.resolve("fake-server.sh")
        Files.writeString(
            script,
            """
            echo "Server started."
            while IFS= read -r line; do
              echo "got:${'$'}line"
              if [ "${'$'}line" = "stop" ]; then exit 0; fi
            done
            """.trimIndent() + "\n",
        )
        val logs = java.util.Collections.synchronizedList(ArrayList<String>())
        val manager = BedrockProcessManager(logSink = { _, line -> logs.add(line) })
        try {
            val result = manager.start(
                LaunchSpec(
                    command = listOf("sh", script.toString()),
                    workingDir = dir,
                    readyPattern = "Server started",
                    stopCommand = "stop",
                    stopTimeoutSeconds = 5L,
                ),
                timeoutSeconds = 10L,
            )
            assertTrue(result.started, result.message)
            assertTrue(manager.isRunning())
            assertTrue(manager.sendCommand("say hi"))
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline && logs.none { it == "got:say hi" }) {
                Thread.sleep(30)
            }
            assertTrue(logs.contains("got:say hi"), "日志应包含命令响应: $logs")
            val stop = manager.stop(5L)
            assertTrue(stop.stopped)
            assertFalse(manager.isRunning())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `BedrockDownloader 使用 Firefox 浏览器 UA 下载`() {
        val seenUserAgent = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/file.bin") { exchange ->
            seenUserAgent.set(exchange.requestHeaders.getFirst("User-Agent"))
            val bytes = "ok".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val body = BedrockDownloader().fetchText("http://127.0.0.1:${server.address.port}/file.bin")
            assertEquals("ok", body)
            val ua = seenUserAgent.get().orEmpty()
            assertTrue(ua.startsWith("Mozilla/5.0"), "UA 应为 Firefox 浏览器格式: $ua")
            assertTrue(ua.contains("Firefox/"), "UA 应包含 Firefox 版本: $ua")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `HostPlatform 与能力映射到 DTO`() {
        val dto = BedrockCapabilities(networkProtection = true, plugins = true, pluginDirectory = "plugins").toDto()
        assertTrue(dto.networkProtection)
        assertTrue(dto.plugins)
        assertFalse(dto.rcon)
        assertEquals("plugins", dto.pluginDirectory)
    }
}
