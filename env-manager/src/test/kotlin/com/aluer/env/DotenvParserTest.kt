package com.aluer.env

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * DotenvParser 单元测试：注释、export、引号、转义、内联注释、变量展开、顺序与循环引用安全行为。
 */
class DotenvParserTest {

    private val parser = DotenvParser()

    @Test
    fun `parses comments blank lines and export prefix`() {
        val content = """
            # 这是注释
              # 缩进注释

            PLAIN=value
            export EXPORTED=exported-value
            export	TABBED=tab-value
            SPACED = spaced-value
            EMPTY=
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("value", result.values["PLAIN"])
        assertEquals("exported-value", result.values["EXPORTED"])
        assertEquals("tab-value", result.values["TABBED"])
        assertEquals("spaced-value", result.values["SPACED"])
        assertEquals("", result.values["EMPTY"])
        assertEquals(5, result.values.size)
        assertTrue(result.warnings.isEmpty(), "不应有警告：${result.warnings}")
    }

    @Test
    fun `single quoted value is literal`() {
        val content = """
            RAW='hello ${'$'}{WORLD} # not a comment'
            BACKSLASH='a\nb\\c'
        """.trimIndent()

        val result = parser.parse(content, baseEnvironment = mapOf("WORLD" to "world"))

        assertEquals("hello ${'$'}{WORLD} # not a comment", result.values["RAW"])
        assertEquals("a\\nb\\\\c", result.values["BACKSLASH"])
    }

    @Test
    fun `double quoted value processes escapes expands variables and drops trailing comment`() {
        val content = """
            GREETING="hello ${'$'}{NAME}\nline2\t\"quoted\"\\end" # trailing comment
            ESCAPED="literal ${'$'}{NAME} and money"
            LITERAL_DOLLAR="cost is \$5 and ${'$'}{NAME}"
        """.trimIndent()

        val result = parser.parse(content, baseEnvironment = mapOf("NAME" to "Aluer"))

        assertEquals("hello Aluer\nline2\t\"quoted\"\\end", result.values["GREETING"])
        assertEquals("literal Aluer and money", result.values["ESCAPED"])
        assertEquals("cost is \$5 and Aluer", result.values["LITERAL_DOLLAR"])
    }

    @Test
    fun `unquoted value strips inline comment only when hash follows whitespace`() {
        val content = """
            WITH_COMMENT=value # this is a comment
            URL=http://example.com/path#fragment
            HASH_START=# whole value is comment
            TRAILING=value   
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("value", result.values["WITH_COMMENT"])
        assertEquals("http://example.com/path#fragment", result.values["URL"])
        assertEquals("", result.values["HASH_START"])
        assertEquals("value", result.values["TRAILING"])
    }

    @Test
    fun `handles BOM CRLF and multiline sequence`() {
        val content = "\uFEFFA=1\r\nB=2\r\n# comment\r\nC=3"

        val result = parser.parse(content)

        assertEquals(mapOf("A" to "1", "B" to "2", "C" to "3"), result.values)
    }

    @Test
    fun `expands variables in definition order with base environment fallback`() {
        val content = """
            BASE=file-base
            FIRST=${'$'}{BASE}-and-${'$'}{PROCESS_VAR}
            SECOND=${'$'}{FIRST}/second
            FORWARD=${'$'}{LATER}
            LATER=later-value
        """.trimIndent()

        val result = parser.parse(content, baseEnvironment = mapOf("BASE" to "process-base", "PROCESS_VAR" to "proc"))

        assertEquals("file-base", result.values["BASE"])
        assertEquals("file-base-and-proc", result.values["FIRST"])
        assertEquals("file-base-and-proc/second", result.values["SECOND"])
        // 支持前向引用，且同文件定义优先于进程环境。
        assertEquals("later-value", result.values["FORWARD"])
        assertEquals("later-value", result.values["LATER"])
        assertTrue(result.warnings.isEmpty(), "不应有警告：${result.warnings}")
    }

    @Test
    fun `duplicate key overrides previous and can reference previous value`() {
        val content = """
            PATH=/usr/local/bin
            PATH=${'$'}{PATH}:/usr/bin
            PATH=${'$'}{PATH}:/bin
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("/usr/local/bin:/usr/bin:/bin", result.values["PATH"])
        assertEquals(1, result.values.size)
    }

    @Test
    fun `missing variable expands to empty string with warning`() {
        val content = """
            A=prefix-${'$'}{MISSING}-suffix
            B=${'$'}{ALSO_MISSING}
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("prefix--suffix", result.values["A"])
        assertEquals("", result.values["B"])
        assertEquals(2, result.warnings.size)
        assertTrue(result.warnings.any { it.contains("MISSING") })
        assertTrue(result.warnings.any { it.contains("ALSO_MISSING") })
    }

    @Test
    fun `circular reference is broken safely with warning`() {
        val content = """
            A=${'$'}{B}
            B=${'$'}{A}
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("", result.values["A"])
        assertEquals("", result.values["B"])
        assertTrue(result.warnings.any { it.contains("循环引用") }, "应提示循环引用：${result.warnings}")
    }

    @Test
    fun `three node cycle is broken safely`() {
        val content = """
            A=${'$'}{B}
            B=${'$'}{C}
            C=${'$'}{A}
            OK=value
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("", result.values["A"])
        assertEquals("", result.values["B"])
        assertEquals("", result.values["C"])
        assertEquals("value", result.values["OK"])
        assertTrue(result.warnings.any { it.contains("循环引用") })
    }

    @Test
    fun `self reference uses base environment or previous definition`() {
        val contentWithBase = "TOKEN=\${TOKEN}-suffix"
        val fromBase = parser.parse(contentWithBase, baseEnvironment = mapOf("TOKEN" to "base"))
        assertEquals("base-suffix", fromBase.values["TOKEN"])

        val contentNoBase = "TOKEN=\${TOKEN}-suffix"
        val noBase = parser.parse(contentNoBase)
        assertEquals("-suffix", noBase.values["TOKEN"])
        assertTrue(noBase.warnings.any { it.contains("未定义变量") })
    }

    @Test
    fun `invalid lines are skipped with warnings`() {
        val content = """
            NO_EQUALS
            1INVALID=value
            GOOD=ok
            export =nokey
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals(mapOf("GOOD" to "ok"), result.values)
        assertEquals(3, result.warnings.size, "警告详情：${result.warnings}")
    }

    @Test
    fun `unterminated quotes are parsed with warning`() {
        val single = parser.parse("A='unterminated")
        assertEquals("unterminated", single.values["A"])
        assertTrue(single.warnings.any { it.contains("单引号未闭合") })

        val double = parser.parse("B=\"unterminated\nX=1")
        // lineSequence 会在换行处拆行，B 的值只到行尾；缺少闭合引号产生警告。
        assertTrue(double.warnings.any { it.contains("双引号未闭合") })
        assertEquals("unterminated", double.values["B"])
        assertEquals("1", double.values["X"])
    }

    @Test
    fun `parseFile reads utf8 content`(@TempDir tempDir: Path) {
        val file = tempDir.resolve(".env")
        Files.writeString(file, "MESSAGE=你好\nNAME=${'$'}{MESSAGE}-world\n", StandardCharsets.UTF_8)

        val result = parser.parseFile(file)

        assertEquals("你好", result.values["MESSAGE"])
        assertEquals("你好-world", result.values["NAME"])
    }

    @Test
    fun `expansion does not affect single quoted or malformed references`() {
        val content = """
            A=${'$'}NOT_BRACED
            B=${'$'}{not-valid}
            C='${'$'}{IGNORED}'
        """.trimIndent()

        val result = parser.parse(content)

        assertEquals("\$NOT_BRACED", result.values["A"])
        assertEquals("\${not-valid}", result.values["B"])
        assertEquals("\${IGNORED}", result.values["C"])
        assertFalse(result.warnings.any { it.contains("IGNORED") })
    }
}
