package com.aluer.desktop.embedded

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TerminalLauncherTest {
    @Test
    fun `Linux 候选终端命令包含常用模拟器并保持 java 参数`() {
        val command = listOf("java", "-jar", "/opt/aluer/serverguard.jar", "--server.port=18080")
        val candidates = SystemTerminalLauncher.buildCandidates(command, "Aluer Engine", "Linux", emptyMap())
        assertTrue(candidates.any { it.first() == "konsole" })
        assertTrue(candidates.any { it.first() == "x-terminal-emulator" })
        assertTrue(candidates.all { it.takeLast(command.size) == command })
        assertTrue(candidates.any { it.first() == "gnome-terminal" && it.contains("--wait") })
    }

    @Test
    fun `TERMINAL 环境变量优先并识别 kitty`() {
        val command = listOf("java", "-jar", "serverguard.jar")
        val candidates = SystemTerminalLauncher.buildCandidates(
            command,
            "Aluer Engine",
            "Linux",
            mapOf("TERMINAL" to "/usr/bin/kitty"),
        )
        assertEquals(
            listOf("/usr/bin/kitty", "--title", "Aluer Engine", "--") + command,
            candidates.first(),
        )
    }

    @Test
    fun `Windows 与 macOS 分支返回平台命令`() {
        val win = SystemTerminalLauncher.buildCandidates(listOf("java", "-jar", "x.jar"), "T", "Windows 11", emptyMap())
        assertTrue(win.isNotEmpty())
        assertTrue(win.first().first().startsWith("wt"))
        assertTrue(SystemTerminalLauncher.isMac("Mac OS X"))
        assertFalse(SystemTerminalLauncher.isWindows("Linux"))
    }

    @Test
    fun `macOS 启动脚本写入 PID 文件并 exec 引擎命令`(@TempDir tempDir: Path) {
        val pidFile = tempDir.resolve("engine.pid")
        val script = SystemTerminalLauncher.buildMacLaunchScript(
            command = listOf("java", "-jar", "/opt/My App/aluer.jar"),
            workingDir = tempDir,
            pidFile = pidFile,
        )
        assertTrue(script.contains("echo \$\$ > '${pidFile}'"))
        assertTrue(script.contains("exec 'java' '-jar' '/opt/My App/aluer.jar'"))
        assertTrue(script.contains("cd '${tempDir}'"))
    }

    @Test
    fun `TTY 强制环境变量与 shellQuote`() {
        assertTrue(TerminalSupport.isTtyAttached(console = null, env = mapOf("ALUER_FORCE_TTY" to "1")))
        assertFalse(TerminalSupport.isTtyAttached(console = null, env = mapOf("ALUER_FORCE_PIPE" to "1", "TERM" to "xterm")))
        assertEquals("'a b'", SystemTerminalLauncher.shellQuote("a b"))
        assertEquals("'it'\\''s'", SystemTerminalLauncher.shellQuote("it's"))
    }

    @Test
    fun `locateAgentJar 按显式路径、工作目录与构建目录查找`(@TempDir tempDir: Path) {
        assertNull(EmbeddedEngineManager.locateAgentJar(baseDir = tempDir))
        val direct = tempDir.resolve("serverguard-agent.jar").also { Files.writeString(it, "agent") }
        assertEquals(direct.toAbsolutePath(), EmbeddedEngineManager.locateAgentJar(baseDir = tempDir))

        val other = Files.createDirectories(tempDir.resolve("agent-plugin/build/libs"))
        val built = Files.writeString(other.resolve("serverguard-agent.jar"), "built")
        assertNotNull(EmbeddedEngineManager.locateAgentJar(explicitPath = built.toString(), baseDir = tempDir))
        val fallback = EmbeddedEngineManager.locateAgentJar(baseDir = Files.createDirectory(tempDir.resolve("empty")))
        assertNotNull(fallback)
        assertEquals(built.toAbsolutePath(), fallback!!.toAbsolutePath())
    }
}
