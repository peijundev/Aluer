package com.aluer.selfhost

import com.aluer.config.ServerGuardConfig
import com.aluer.protocol.log.LogEntry
import com.aluer.service.RconClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RconTakeoverServiceTest {

    /** 最小化 RCON 服务端模拟器，用于验证认证、配置变更重连、并发命令与接管重试。 */
    private class FakeRconServer(
        @Volatile var expectedPassword: String,
        @Volatile var rejectAttempts: Int = 0,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = serverSocket.localPort
        val connections = AtomicInteger(0)
        val listRequests = AtomicInteger(0)
        @Volatile
        var dropAfterEachList: Boolean = false
        private val closed = AtomicBoolean(false)
        private val pool = Executors.newCachedThreadPool { r -> Thread(r, "fake-rcon").apply { isDaemon = true } }

        init {
            pool.execute {
                while (!closed.get()) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    connections.incrementAndGet()
                    pool.execute { handleClient(socket) }
                }
            }
        }

        private fun handleClient(socket: Socket) {
            try {
                socket.use { s ->
                    val input = s.getInputStream()
                    val output = s.getOutputStream()
                    while (!closed.get()) {
                        val lengthBytes = readFully(input, 4) ?: break
                        val length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).int
                        val body = readFully(input, length) ?: break
                        val buffer = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                        val id = buffer.int
                        val type = buffer.int
                        val payloadBytes = ByteArray((length - 10).coerceAtLeast(0))
                        buffer.get(payloadBytes)
                        val payload = String(payloadBytes, StandardCharsets.UTF_8).trimEnd('\u0000')
                        when (type) {
                            3 -> {
                                if (rejectAttempts > 0) {
                                    rejectAttempts--
                                    sendPacket(output, -1, 2, "")
                                } else if (payload == expectedPassword) {
                                    sendPacket(output, id, 2, "")
                                } else {
                                    sendPacket(output, -1, 2, "")
                                }
                            }
                            2 -> {
                                val response = when {
                                    payload == "list" -> {
                                        listRequests.incrementAndGet()
                                        "There are 0 of a max of 20 players online:"
                                    }
                                    payload.startsWith("ban-ip") -> "IP ${payload.substringAfter("ban-ip ").trim()} has been banned"
                                    payload.startsWith("pardon-ip") -> "IP ${payload.substringAfter("pardon-ip ").trim()} has been pardoned"
                                    else -> "ok:$payload"
                                }
                                sendPacket(output, id, 0, response)
                                if (dropAfterEachList && payload == "list") {
                                    return
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // 客户端断开或服务端关闭
            }
        }

        private fun readFully(input: InputStream, count: Int): ByteArray? {
            val result = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val read = input.read(result, offset, count - offset)
                if (read < 0) return null
                offset += read
            }
            return result
        }

        private fun sendPacket(output: OutputStream, id: Int, type: Int, payload: String) {
            val payloadBytes = payload.toByteArray(StandardCharsets.UTF_8)
            val length = 4 + 4 + payloadBytes.size + 2
            val buffer = ByteBuffer.allocate(4 + length).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(length)
            buffer.putInt(id)
            buffer.putInt(type)
            buffer.put(payloadBytes)
            buffer.put(0)
            buffer.put(0)
            output.write(buffer.array())
            output.flush()
        }

        override fun close() {
            closed.set(true)
            runCatching { serverSocket.close() }
            pool.shutdownNow()
        }
    }

    private fun configWithRcon(port: Int, password: String): ServerGuardConfig {
        val config = ServerGuardConfig()
        config.minecraft.rcon.setEnabled(true)
        config.minecraft.rcon.host = "127.0.0.1"
        config.minecraft.rcon.port = port
        config.minecraft.rcon.password = password
        return config
    }

    @Test
    fun `rcon client authenticates executes commands and reconnects on config change`() {
        FakeRconServer("pw1").use { server ->
            val config = configWithRcon(server.port, "pw1")
            val client = RconClient(config)
            try {
                assertTrue(client.connect())
                assertTrue(client.isConnected())
                assertEquals(1, server.connections.get())
                assertTrue(client.executeCommand("list").contains("players online"))

                // 配置变化后自动关闭旧连接并按新密码重连
                server.expectedPassword = "pw2"
                config.minecraft.rcon.password = "pw2"
                assertTrue(client.executeCommand("list").contains("players online"))
                assertEquals(2, server.connections.get())

                // close() 重置后再次连接会新建连接
                client.close()
                assertFalse(client.isConnected())
                assertTrue(client.connect())
                assertEquals(3, server.connections.get())
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun `rcon client rejects wrong password and handles concurrent commands`() {
        FakeRconServer("pw1").use { server ->
            val badConfig = configWithRcon(server.port, "wrong")
            val badClient = RconClient(badConfig)
            assertFalse(badClient.connect())
            assertFalse(badClient.isConnected())
            badClient.close()

            val config = configWithRcon(server.port, "pw1")
            val client = RconClient(config)
            try {
                assertTrue(client.connect())
                val errors = CopyOnWriteArrayList<Throwable>()
                val threads = (1..4).map { index ->
                    Thread {
                        try {
                            repeat(5) {
                                val result = client.executeCommand("hello-$index")
                                if (result != "ok:hello-$index") {
                                    errors.add(AssertionError("unexpected result: $result"))
                                }
                            }
                        } catch (t: Throwable) {
                            errors.add(t)
                        }
                    }
                }
                threads.forEach { it.start() }
                threads.forEach { it.join(5000) }
                assertTrue(errors.isEmpty(), errors.joinToString { it.message ?: it.toString() })
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun `takeover retries authentication applies config verifies list and records audit without secrets`(@TempDir tempDir: Path) {
        FakeRconServer("pw1", rejectAttempts = 1).use { server ->
            val config = ServerGuardConfig()
            val client = RconClient(config)
            val logs = CopyOnWriteArrayList<LogEntry>()
            val registeredSecrets = CopyOnWriteArrayList<String>()
            val audits = CopyOnWriteArrayList<String>()
            val service = RconTakeoverService(
                config = config,
                rconClient = client,
                logSink = { logs.add(it) },
                secretRegistrar = { registeredSecrets.add(it) },
                auditHook = { _, _, action, details -> audits.add("$action:$details") },
                retryIntervalMs = 50,
                reconnectCheckIntervalSeconds = 60,
            )
            val state = SelfHostedState(
                phase = "FAILED",
                paperVersion = "1.21.1",
                jarName = "paper-1.21.1-133.jar",
                serverDir = tempDir.resolve("mc-server").toString(),
                rconHost = "127.0.0.1",
                rconPort = server.port,
                rconPassword = "pw1",
                agentToken = "agent-token-secret-xyz",
                agentId = "agent-1",
            )
            try {
                val result = service.takeover(state, timeoutSeconds = 3)
                assertTrue(result.success, result.message)
                assertTrue(result.attempts >= 2)
                assertTrue(result.listResponse.orEmpty().contains("players online"))
                assertTrue(service.isConnected())

                assertEquals(state.serverDir, config.minecraft.workingDir)
                assertEquals("127.0.0.1", config.minecraft.rcon.host)
                assertEquals(server.port, config.minecraft.rcon.port)
                assertEquals("pw1", config.minecraft.rcon.password)
                assertTrue(config.minecraft.rcon.isEnabled)
                assertTrue(config.minecraft.isAutoInject)
                assertEquals(state.agentToken, config.minecraft.agentToken)

                assertTrue(registeredSecrets.contains("pw1"))
                assertTrue(registeredSecrets.contains(state.agentToken))
                assertTrue(audits.any { it.startsWith("RCON_TAKEOVER:") })
                assertTrue(logs.isNotEmpty())
                val allText = logs.joinToString("\n") { it.message + it.fields.values.joinToString() } + audits.joinToString()
                assertFalse(allText.contains("pw1"))
                assertFalse(allText.contains(state.agentToken))
                // 创建日志包含受限 agentJarPath 逻辑不要求目录存在
            } finally {
                service.shutdown()
            }
            assertFalse(client.isConnected())
        }
    }

    @Test
    fun `takeover returns failure after timeout when rcon rejects password`(@TempDir tempDir: Path) {
        FakeRconServer("correct-password").use { server ->
            val config = ServerGuardConfig()
            val client = RconClient(config)
            val logs = CopyOnWriteArrayList<LogEntry>()
            val service = RconTakeoverService(
                config = config,
                rconClient = client,
                logSink = { logs.add(it) },
                retryIntervalMs = 100,
                reconnectCheckIntervalSeconds = 60,
            )
            val state = SelfHostedState(
                serverDir = tempDir.resolve("server").toString(),
                rconHost = "127.0.0.1",
                rconPort = server.port,
                rconPassword = "wrong-password",
                agentToken = "token",
            )
            try {
                val result = service.takeover(state, timeoutSeconds = 1)
                assertFalse(result.success)
                assertTrue(result.attempts >= 1)
                assertTrue(result.message.contains("RCON 接管失败"))
                assertFalse(service.isConnected())
                assertTrue(logs.joinToString { it.message }.contains("RCON 接管失败"))
            } finally {
                service.shutdown()
            }
        }
    }

    @Test
    fun `takeover reconnect monitor restores dropped connection`(@TempDir tempDir: Path) {
        FakeRconServer("pw1").use { server ->
            server.dropAfterEachList = true
            val config = ServerGuardConfig()
            val client = RconClient(config)
            val logs = CopyOnWriteArrayList<LogEntry>()
            val service = RconTakeoverService(
                config = config,
                rconClient = client,
                logSink = { logs.add(it) },
                retryIntervalMs = 20,
                reconnectCheckIntervalSeconds = 1,
            )
            val state = SelfHostedState(
                serverDir = tempDir.resolve("server").toString(),
                rconHost = "127.0.0.1",
                rconPort = server.port,
                rconPassword = "pw1",
                agentToken = "token",
            )
            try {
                val result = service.takeover(state, timeoutSeconds = 2)
                assertTrue(result.success, result.message)
                val connectionsAfterTakeover = server.connections.get()
                val deadline = System.currentTimeMillis() + 5000
                while (System.currentTimeMillis() < deadline && server.connections.get() <= connectionsAfterTakeover) {
                    Thread.sleep(50)
                }
                assertTrue(
                    server.connections.get() > connectionsAfterTakeover,
                    "断线后重连监控应建立新连接，当前连接数=${server.connections.get()}",
                )
                assertTrue(server.listRequests.get() >= 2)
                assertTrue(logs.any { it.message.contains("自动重连") })
            } finally {
                service.shutdown()
            }
        }
    }
}
