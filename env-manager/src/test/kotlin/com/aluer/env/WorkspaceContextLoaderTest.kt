package com.aluer.env

import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.McpTransport
import com.aluer.protocol.env.WorkspaceConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * WorkspaceContextLoader 单元测试：cwd 与附加目录校验、规则文件存在性/内容/截断、MCP 过滤与
 * ACP 会话上下文生成。
 */
class WorkspaceContextLoaderTest {

    private val loader = WorkspaceContextLoader()

    @Test
    fun `valid workspace collects rule files and builds session context`(@TempDir tempDir: Path) {
        val cwd = Files.createDirectories(tempDir.resolve("workspace"))
        val extra = Files.createDirectories(tempDir.resolve("extra"))
        val readOnly = Files.createDirectories(tempDir.resolve("readonly"))
        Files.writeString(cwd.resolve("CLAUDE.md"), "# 项目规则\n使用中文注释。\n", StandardCharsets.UTF_8)
        // 故意不创建 AGENTS.md，验证缺失文件被记录而非报错
        val config = WorkspaceConfig(
            cwd = cwd.toString(),
            additionalDirectories = listOf(extra.toString(), extra.toString()),
            ruleFiles = listOf("CLAUDE.md", "AGENTS.md"),
            readOnlyPaths = listOf(readOnly.toString())
        )
        val mcpServers = listOf(
            McpServerConfig(name = "enabled-mcp", transport = McpTransport.STDIO, command = "node", enabled = true),
            McpServerConfig(name = "disabled-mcp", transport = McpTransport.HTTP, url = "http://localhost:1", enabled = false)
        )

        val context = loader.load(config, mcpServers)

        assertTrue(context.isValid, "不应有错误：${context.errors}")
        assertEquals(cwd.toAbsolutePath().normalize(), context.cwd)
        // 重复附加目录去重
        assertEquals(listOf(extra.toAbsolutePath().normalize()), context.additionalDirectories)
        assertEquals(listOf(readOnly.toAbsolutePath().normalize()), context.readOnlyPaths)
        assertEquals(2, context.ruleFiles.size)

        val claude = context.ruleFiles.first { it.name == "CLAUDE.md" }
        assertTrue(claude.exists)
        assertFalse(claude.truncated)
        assertEquals("# 项目规则\n使用中文注释。\n", claude.content)
        assertTrue(claude.sizeBytes > 0)

        val agents = context.ruleFiles.first { it.name == "AGENTS.md" }
        assertFalse(agents.exists)
        assertEquals("", agents.content)
        assertEquals(0, agents.sizeBytes)
        assertTrue(context.warnings.any { it.contains("AGENTS.md") })

        // 禁用的 MCP 不应进入会话上下文
        assertEquals(listOf("enabled-mcp"), context.mcpServers.map { it.name })

        val session = context.toSessionContext()
        assertNotNull(session)
        assertEquals(cwd.toAbsolutePath().normalize().toString(), session!!.cwd)
        assertEquals(listOf(extra.toAbsolutePath().normalize().toString()), session.additionalDirectories)
        assertEquals(2, session.ruleFiles.size)
        assertEquals(listOf("enabled-mcp"), session.mcpServers.map { it.name })
        assertEquals(listOf(readOnly.toAbsolutePath().normalize().toString()), session.readOnlyPaths)
    }

    @Test
    fun `relative cwd is rejected`(@TempDir tempDir: Path) {
        val context = loader.load(WorkspaceConfig(cwd = "relative/workspace"))

        assertFalse(context.isValid)
        assertNull(context.cwd)
        assertTrue(context.errors.any { it.contains("绝对路径") })
        assertNull(context.toSessionContext())
    }

    @Test
    fun `missing cwd and file cwd are rejected`(@TempDir tempDir: Path) {
        val missing = loader.load(WorkspaceConfig(cwd = tempDir.resolve("not-exists").toString()))
        assertFalse(missing.isValid)
        assertTrue(missing.errors.any { it.contains("不存在") })
        assertNull(missing.toSessionContext())

        val file = Files.writeString(tempDir.resolve("file.txt"), "not a dir")
        val fileContext = loader.load(WorkspaceConfig(cwd = file.toString()))
        assertFalse(fileContext.isValid)
        assertTrue(fileContext.errors.any { it.contains("不是目录") })

        val blank = loader.load(WorkspaceConfig(cwd = "   "))
        assertFalse(blank.isValid)
        assertTrue(blank.errors.any { it.contains("未配置") })
    }

    @Test
    fun `additional directories are validated individually`(@TempDir tempDir: Path) {
        val cwd = Files.createDirectories(tempDir.resolve("workspace"))
        val good = Files.createDirectories(tempDir.resolve("good"))
        val aFile = Files.writeString(tempDir.resolve("a-file"), "x")
        val config = WorkspaceConfig(
            cwd = cwd.toString(),
            additionalDirectories = listOf(
                good.toString(),
                "relative/dir",
                tempDir.resolve("missing-dir").toString(),
                aFile.toString(),
                "  "
            )
        )

        val context = loader.load(config)

        assertFalse(context.isValid)
        assertEquals(listOf(good.toAbsolutePath().normalize()), context.additionalDirectories)
        assertEquals(4, context.errors.size, "错误列表：${context.errors}")
        assertTrue(context.errors.any { it.contains("绝对路径") })
        assertTrue(context.errors.any { it.contains("不存在") })
        assertTrue(context.errors.any { it.contains("不是目录") })
        assertTrue(context.errors.any { it.contains("空白路径") })
        assertNull(context.toSessionContext())
    }

    @Test
    fun `rule files larger than limit are truncated`(@TempDir tempDir: Path) {
        val cwd = Files.createDirectories(tempDir.resolve("workspace"))
        val big = "0123456789".repeat(20)
        Files.writeString(cwd.resolve("BIG.md"), big, StandardCharsets.UTF_8)
        val limitedLoader = WorkspaceContextLoader(maxRuleFileBytes = 25)

        val context = limitedLoader.load(
            WorkspaceConfig(cwd = cwd.toString(), ruleFiles = listOf("BIG.md")),
            emptyList()
        )

        assertTrue(context.isValid)
        val entry = context.ruleFiles.single()
        assertTrue(entry.exists)
        assertTrue(entry.truncated)
        assertEquals(25, entry.content.toByteArray(StandardCharsets.UTF_8).size)
        assertEquals("0123456789".repeat(2) + "01234", entry.content)
        assertEquals(200L, entry.sizeBytes)
        assertTrue(context.warnings.any { it.contains("截断") })
        // 截断不影响会话上下文生成
        assertNotNull(context.toSessionContext())
    }

    @Test
    fun `rule file exactly at limit is not truncated`(@TempDir tempDir: Path) {
        val cwd = Files.createDirectories(tempDir.resolve("workspace"))
        Files.writeString(cwd.resolve("EXACT.md"), "12345", StandardCharsets.UTF_8)
        val limitedLoader = WorkspaceContextLoader(maxRuleFileBytes = 5)

        val context = limitedLoader.load(WorkspaceConfig(cwd = cwd.toString(), ruleFiles = listOf("EXACT.md")))

        val entry = context.ruleFiles.single()
        assertFalse(entry.truncated)
        assertEquals("12345", entry.content)
        assertTrue(context.warnings.none { it.contains("截断") })
    }

    @Test
    fun `readOnly paths relative or missing only produce warnings`(@TempDir tempDir: Path) {
        val cwd = Files.createDirectories(tempDir.resolve("workspace"))
        val missing = tempDir.resolve("missing-readonly").toString()
        val context = loader.load(
            WorkspaceConfig(
                cwd = cwd.toString(),
                ruleFiles = emptyList(),
                readOnlyPaths = listOf("relative/ro", missing)
            )
        )

        assertTrue(context.isValid, "只读路径问题不应阻塞工作区：${context.errors}")
        assertTrue(context.warnings.any { it.contains("绝对路径") })
        assertTrue(context.warnings.any { it.contains("不存在") })
        // 绝对但不存在的只读路径仍保留，供下游提示
        assertEquals(listOf(Path.of(missing)), context.readOnlyPaths)
    }

    @Test
    fun `invalid cwd skips rule file collection with warning`(@TempDir tempDir: Path) {
        val context = loader.load(
            WorkspaceConfig(
                cwd = tempDir.resolve("missing").toString(),
                ruleFiles = listOf("CLAUDE.md")
            )
        )

        assertFalse(context.isValid)
        assertTrue(context.ruleFiles.isEmpty())
        assertTrue(context.warnings.any { it.contains("跳过规则文件收集") })
    }
}
