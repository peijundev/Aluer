package com.aluer.monitor

import com.aluer.config.ServerGuardConfig
import com.aluer.service.RconClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ResourceMonitorRconTest {

    private fun config(): ServerGuardConfig {
        val config = ServerGuardConfig()
        config.minecraft.rcon.setEnabled(true)
        return config
    }

    @Test
    fun `parses paper tps tick and player list outputs`() {
        assertEquals(19.85, ResourceMonitor.parseTps("§6TPS from last 1m, 5m, 15m: §a19.85, §a*20.0, §a20.0")!!, 0.001)
        assertEquals(20.0, ResourceMonitor.parseTps("TPS: 20.0, 20.0, 20.0")!!, 0.001)
        assertEquals(0.42, ResourceMonitor.parseTickTime("Average time per tick: 0.42 ms")!!, 0.001)
        assertEquals(1.5, ResourceMonitor.parseTickTime("tick avg: 1.5 ms")!!, 0.001)
        assertEquals(3, ResourceMonitor.parseOnlinePlayers("There are 3 of a max of 20 players online: Alice, Bob, Carol"))
        assertEquals(0, ResourceMonitor.parseOnlinePlayers("There are 0 of a max of 20 players online:"))
    }

    @Test
    fun `connection monitor prefers injected rcon client for ban and unban`() {
        val config = config()
        val commands = ArrayList<String>()
        val client = object : RconClient(config) {
            override fun executeCommand(command: String): String {
                commands.add(command)
                return when {
                    command.startsWith("ban-ip") -> "IP 1.2.3.4 has been banned"
                    command.startsWith("pardon-ip") -> "IP 1.2.3.4 has been pardoned"
                    else -> "ok"
                }
            }
        }
        val monitor = ConnectionMonitor(config, client)
        assertTrue(monitor.banIp("1.2.3.4", "test"))
        assertTrue(monitor.getBannedIps().contains("1.2.3.4"))
        assertTrue(monitor.unbanIp("1.2.3.4"))
        assertFalse(monitor.getBannedIps().contains("1.2.3.4"))
        assertEquals(listOf("ban-ip 1.2.3.4", "pardon-ip 1.2.3.4"), commands)
    }

    @Test
    fun `connection monitor reports rcon failure without adding ip`() {
        val config = config()
        val client = object : RconClient(config) {
            override fun executeCommand(command: String): String = "Could not ban 9.9.9.9"
        }
        val monitor = ConnectionMonitor(config, client)
        assertFalse(monitor.banIp("9.9.9.9", "test"))
        assertFalse(monitor.getBannedIps().contains("9.9.9.9"))
    }
}
