package com.aluer.env

import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EngineConfig
import com.aluer.protocol.env.EnvConfig
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.MinecraftConfig
import com.aluer.protocol.env.RconConfig
import com.aluer.protocol.env.WorkspaceConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * EnvironmentVariableResolver 单元测试：优先级合并、多个 dotenv 文件顺序、相对路径解析、
 * 缺失文件安全处理、敏感键识别与脱敏视图/toString 防泄露。
 */
class EnvironmentVariableResolverTest {

    private val resolver = EnvironmentVariableResolver()
    private val mask = SecretRedactor.DEFAULT_MASK

    @Test
    fun `priority is process environment then dotenv files in order then inline vars`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve(".env"),
            """
                FROM_PROCESS=dotenv1
                ONLY_DOTENV1=one
                SHARED=dotenv1
                DOTENV_ORDER=first
                INLINE_OVERRIDE=from-dotenv
            """.trimIndent()
        )
        Files.writeString(
            tempDir.resolve(".env.local"),
            """
                SHARED=dotenv2
                DOTENV_ORDER=second
                ONLY_DOTENV2=two
                # 引用前序文件的值
                COMBINED=${'$'}{ONLY_DOTENV1}-${'$'}{ONLY_DOTENV2}
            """.trimIndent()
        )

        val profile = EnvironmentProfile(
            id = "priority",
            workspaces = WorkspaceConfig(cwd = tempDir.toString()),
            env = EnvConfig(
                dotenvFiles = listOf(".env", ".env.local"),
                vars = mapOf(
                    "INLINE_OVERRIDE" to "inline",
                    "INLINE_ONLY" to "inline-value",
                    "FROM_PROCESS" to "inline-override"
                )
            )
        )

        val resolved = resolver.resolve(
            profile,
            processEnvironment = mapOf(
                "FROM_PROCESS" to "process",
                "PROCESS_ONLY" to "process-only",
                "TEMPLATE_REF" to "from-process"
            ),
            baseDir = tempDir
        )

        assertEquals("inline-override", resolved.variables["FROM_PROCESS"])
        // 多个 dotenv 文件按声明顺序覆盖：.env.local 覆盖 .env
        assertEquals("dotenv2", resolved.variables["SHARED"])
        assertEquals("second", resolved.variables["DOTENV_ORDER"])
        // 内联 vars 优先级最高，覆盖 dotenv 文件
        assertEquals("inline", resolved.variables["INLINE_OVERRIDE"])
        assertEquals("one", resolved.variables["ONLY_DOTENV1"])
        assertEquals("two", resolved.variables["ONLY_DOTENV2"])
        assertEquals("one-two", resolved.variables["COMBINED"])
        assertEquals("inline-value", resolved.variables["INLINE_ONLY"])
        assertEquals("process-only", resolved.variables["PROCESS_ONLY"])
        assertEquals(listOf(tempDir.resolve(".env"), tempDir.resolve(".env.local")), resolved.loadedDotenvFiles)
        assertTrue(resolved.missingDotenvFiles.isEmpty())
        assertTrue(resolved.warnings.isEmpty(), "不应有警告：${resolved.warnings}")
        assertEquals(resolved.variables, resolved.toInjectionMap())
    }

    @Test
    fun `dotenv variable expansion falls back to process environment`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve(".env"),
            "CONNECTION=\${PROTOCOL}://\${HOST}:8080\nMISSING=\${NOPE}\n"
        )
        val profile = EnvironmentProfile(
            id = "expand",
            workspaces = WorkspaceConfig(cwd = tempDir.toString()),
            env = EnvConfig(dotenvFiles = listOf(".env"))
        )

        val resolved = resolver.resolve(
            profile,
            processEnvironment = mapOf("PROTOCOL" to "http", "HOST" to "localhost"),
            baseDir = tempDir
        )

        assertEquals("http://localhost:8080", resolved.variables["CONNECTION"])
        assertEquals("", resolved.variables["MISSING"])
        assertTrue(resolved.warnings.any { it.contains("NOPE") })
    }

    @Test
    fun `missing dotenv files are recorded and do not abort resolution`(@TempDir tempDir: Path) {
        Files.writeString(tempDir.resolve(".env.ok"), "OK=1\n")
        val profile = EnvironmentProfile(
            id = "missing-file",
            env = EnvConfig(
                dotenvFiles = listOf("missing.env", ".env.ok", "  "),
                vars = mapOf("INLINE" to "yes")
            )
        )

        val resolved = resolver.resolve(profile, processEnvironment = mapOf("BASE" to "b"), baseDir = tempDir)

        assertEquals("1", resolved.variables["OK"])
        assertEquals("yes", resolved.variables["INLINE"])
        assertEquals("b", resolved.variables["BASE"])
        assertEquals(listOf(tempDir.resolve(".env.ok")), resolved.loadedDotenvFiles)
        assertEquals(listOf(tempDir.resolve("missing.env")), resolved.missingDotenvFiles)
        assertTrue(resolved.warnings.any { it.contains("missing.env") })
        assertTrue(resolved.warnings.any { it.contains("空白路径") })
    }

    @Test
    fun `relative dotenv path resolves against workspace cwd when baseDir absent`(@TempDir tempDir: Path) {
        val workspace = Files.createDirectories(tempDir.resolve("workspace"))
        Files.writeString(workspace.resolve("custom.env"), "FROM_CWD=yes\n")
        val profile = EnvironmentProfile(
            id = "cwd-base",
            workspaces = WorkspaceConfig(cwd = workspace.toString()),
            env = EnvConfig(dotenvFiles = listOf("custom.env"))
        )

        val resolved = resolver.resolve(profile, processEnvironment = emptyMap())

        assertEquals("yes", resolved.variables["FROM_CWD"])
        assertEquals(listOf(workspace.resolve("custom.env")), resolved.loadedDotenvFiles)
    }

    @Test
    fun `absolute dotenv path is used directly`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("abs.env")
        Files.writeString(file, "ABS=1\n", StandardCharsets.UTF_8)
        val profile = EnvironmentProfile(
            id = "abs",
            env = EnvConfig(dotenvFiles = listOf(file.toString()))
        )

        val resolved = resolver.resolve(profile, processEnvironment = emptyMap(), baseDir = tempDir.resolve("elsewhere"))

        assertEquals("1", resolved.variables["ABS"])
    }

    @Test
    fun `secret keys are detected from refs token ref password ref and heuristics`(@TempDir tempDir: Path) {
        val envFile = tempDir.resolve(".env")
        Files.writeString(
            envFile,
            listOf(
                "ALUER_ENGINE_TOKEN=tok-engine",
                "RCON_PASSWORD=rcon-secret",
                "CUSTOM_DECLARED=custom-secret",
                "OPENAI_API_KEY=sk-test",
                "NORMAL_VALUE=visible",
                "CONNECTION_URL=postgres://user:tok-engine@db/aluer"
            ).joinToString("\n")
        )
        val profile = EnvironmentProfile(
            id = "secrets",
            engine = EngineConfig(authMode = EngineAuthMode.BEARER, tokenRef = "ALUER_ENGINE_TOKEN"),
            env = EnvConfig(dotenvFiles = listOf(envFile.toString()), secretRefs = listOf("CUSTOM_DECLARED")),
            minecraft = MinecraftConfig(rcon = RconConfig(passwordRef = "RCON_PASSWORD"))
        )

        val resolved = resolver.resolve(profile, processEnvironment = emptyMap(), baseDir = tempDir)

        assertTrue(resolved.secretKeys.containsAll(setOf("ALUER_ENGINE_TOKEN", "RCON_PASSWORD", "CUSTOM_DECLARED", "OPENAI_API_KEY")))
        assertFalse(resolved.secretKeys.contains("NORMAL_VALUE"))
        assertEquals("tok-engine", resolved.variables["ALUER_ENGINE_TOKEN"])

        // 脱敏视图：敏感键被替换，混入普通值中的密钥明文也被清除
        assertEquals(mask, resolved.redactedVariables["ALUER_ENGINE_TOKEN"])
        assertEquals(mask, resolved.redactedVariables["RCON_PASSWORD"])
        assertEquals(mask, resolved.redactedVariables["CUSTOM_DECLARED"])
        assertEquals(mask, resolved.redactedVariables["OPENAI_API_KEY"])
        assertEquals("visible", resolved.redactedVariables["NORMAL_VALUE"])
        assertEquals("postgres://user:$mask@db/aluer", resolved.redactedVariables["CONNECTION_URL"])

        // toString 不得泄露任何明文密钥
        val text = resolved.toString()
        listOf("tok-engine", "rcon-secret", "custom-secret", "sk-test").forEach {
            assertFalse(text.contains(it), "ResolvedEnvironment.toString 不应包含明文：$it")
        }
    }

    @Test
    fun `invalid dotenv path is skipped with warning`(@TempDir tempDir: Path) {
        val profile = EnvironmentProfile(
            id = "invalid-path",
            env = EnvConfig(dotenvFiles = listOf("bad\u0000path.env", "missing.env"))
        )

        // 不抛异常；非法路径记录 warning，缺失的 missing.env 记录 missing。
        val resolved = resolver.resolve(profile, processEnvironment = emptyMap(), baseDir = tempDir)

        assertTrue(resolved.warnings.any { it.contains("非法") }, "警告：${resolved.warnings}")
        assertEquals(listOf(tempDir.resolve("missing.env")), resolved.missingDotenvFiles)
    }
}
