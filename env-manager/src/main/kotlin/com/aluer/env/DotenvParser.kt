package com.aluer.env

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * `.env` 文本解析结果。
 *
 * @property values 解析并展开后的变量表（保持首次出现的键顺序，重复键由后定义覆盖）
 * @property warnings 非致命问题（缺失变量、循环引用、格式错误等）；解析永不因单行问题抛出异常
 */
data class DotenvParseResult(
    val values: Map<String, String>,
    val warnings: List<String> = emptyList()
)

/**
 * `.env` 文件解析器。
 *
 * WHY：Minecraft 服务端与外部 Agent 的部署现场大量使用 `.env` 保存 RCON 密码、引擎 Token
 * 等配置。这里实现一套与常见 dotenv 约定兼容的解析器，但比第三方库更强调「安全降级」：
 * 任何单行格式问题、未定义变量或循环引用都只产生 warning 并降级为空值，绝不抛异常或陷入死循环，
 * 从而不会阻塞整个环境载入流程。
 *
 * 支持的语法：
 * - 空行与 `#` 开头的整行注释；
 * - 可选的 `export ` 前缀（`KEY=VALUE` 与 `export KEY=VALUE` 等价）；
 * - 单引号值：完全字面量，不处理转义、不展开 `${VAR}`、不剥离内联注释；
 * - 双引号值：支持 `\n` `\r` `\t` `\\` `\"` `\'` 转义，支持 `${VAR}` 展开，
 *   `\$` 表示字面量 `$`（不触发展开）；
 * - 无引号值：去除尾部空白；当 `#` 位于行首或前面是空白时视为内联注释，否则保留（如 URL 片段）；
 * - `${VAR}` 展开：优先引用同文件内的定义，其次回退到调用方传入的进程环境。
 *
 * 变量引用顺序与循环处理：
 * - 同名键重复定义时，后定义覆盖前定义；后定义中的 `${KEY}` 引用前一次定义的值
 *   （例如 `PATH=/a` 后接 `PATH=${PATH}:/b` 得到 `/a:/b`）；
 * - 支持前向引用（引用同文件中靠后定义的变量），同文件定义优先于进程环境，
 *   以保证「文件覆盖进程环境」的整体优先级约定；
 * - 解析通过记忆化 + 「正在解析集合」检测循环：`A=${B}` 与 `B=${A}` 这类循环会被打断为空串
 *   并记录 warning，不会递归溢出。
 */
class DotenvParser {

    /**
     * 单条原始变量定义。
     *
     * WHY：先保留模板文本而不是立即展开，是因为展开需要查询同文件其他变量（含后向/前向引用），
     * 需要在收集完整文件条目之后统一做依赖解析。
     *
     * @property key 变量名
     * @property template 已完成引号剥离/转义/内联注释处理的模板文本
     * @property expandable 是否需要做 `${VAR}` 展开（单引号值为 false）
     * @property lineNumber 定义所在行号（从 1 开始），用于生成可定位的 warning
     */
    private data class RawEntry(
        val key: String,
        val template: String,
        val expandable: Boolean,
        val lineNumber: Int
    )

    /** 变量名合法性：与主流 shell 变量名保持一致，避免解析出无法注入子进程的键。 */
    private val keyPattern = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /**
     * 解析 `.env` 文本。
     *
     * @param content `.env` 文件内容（支持 UTF-8 BOM 与 CRLF/LF/CR 换行）
     * @param baseEnvironment 进程环境等外部变量；同文件未定义的 `${VAR}` 会从这里回退查询
     */
    fun parse(content: String, baseEnvironment: Map<String, String> = emptyMap()): DotenvParseResult {
        val warnings = LinkedHashSet<String>()
        val entries = mutableListOf<RawEntry>()

        // 去掉 UTF-8 BOM，否则第一行的 `#` 或变量名会带上不可见字符导致匹配失败。
        val normalized = if (content.startsWith('\uFEFF')) content.substring(1) else content

        var lineNumber = 0
        for (rawLine in normalized.lineSequence()) {
            lineNumber++
            val line = rawLine.trimStart()
            // 空行与整行注释直接跳过；行尾注释在 parseValue 中按引号状态处理。
            if (line.isEmpty() || line.startsWith("#")) continue

            // 仅当 export 后紧跟空白时才剥离前缀，避免把名为 exportFoo 的变量误判为 export 语句。
            val withoutExport =
                if (line.startsWith("export") && line.length > 6 && line[6].isWhitespace()) {
                    line.substring(6).trimStart()
                } else {
                    line
                }

            val equalsIndex = withoutExport.indexOf('=')
            if (equalsIndex < 0) {
                warnings.add("第 $lineNumber 行缺少 '='，已忽略：${rawLine.trim()}")
                continue
            }

            val key = withoutExport.substring(0, equalsIndex).trim()
            if (!keyPattern.matches(key)) {
                warnings.add("第 $lineNumber 行变量名不合法（$key），已忽略")
                continue
            }

            // 等号后的前导空白不属于值；尾部空白在 parseValue 中按引号类型处理。
            val rawValue = withoutExport.substring(equalsIndex + 1).trimStart()
            val parsedValue = parseValue(rawValue, key, lineNumber, warnings)
            entries.add(RawEntry(key, parsedValue.text, parsedValue.expandable, lineNumber))
        }

        val values = ResolutionContext(entries, baseEnvironment, warnings).resolveAll()
        return DotenvParseResult(values = values, warnings = warnings.toList())
    }

    /**
     * 从文件读取并解析 `.env`。
     *
     * WHY：统一使用 UTF-8 读取，与 `.env` 的主流约定一致；文件读取错误交给调用方处理
     * （例如 EnvironmentVariableResolver 会记录缺失文件 warning 后继续加载其他文件）。
     */
    fun parseFile(path: Path, baseEnvironment: Map<String, String> = emptyMap()): DotenvParseResult {
        val content = Files.readString(path, StandardCharsets.UTF_8)
        return parse(content, baseEnvironment)
    }

    /** 引号解析结果：模板文本 + 是否允许 `${VAR}` 展开。 */
    private data class ParsedValue(val text: String, val expandable: Boolean)

    /**
     * 解析等号右侧的值。
     *
     * WHY：引号类型直接决定转义、注释和变量展开语义，因此在词法阶段就一次性剥离引号并标记
     * 是否可展开，而不是在展开阶段反复判断原始文本。
     */
    private fun parseValue(
        raw: String,
        key: String,
        lineNumber: Int,
        warnings: MutableSet<String>
    ): ParsedValue {
        if (raw.isEmpty()) return ParsedValue("", expandable = true)

        when (raw.first()) {
            '\'' -> {
                // 单引号：字面量，不处理反斜杠转义也不展开变量（POSIX shell 习惯）。
                val end = raw.indexOf('\'', 1)
                if (end < 0) {
                    warnings.add("第 $lineNumber 行变量 $key 的单引号未闭合，已按剩余内容解析")
                    return ParsedValue(raw.substring(1), expandable = false)
                }
                return ParsedValue(raw.substring(1, end), expandable = false)
            }

            '"' -> {
                val sb = StringBuilder()
                var index = 1
                var closed = false
                while (index < raw.length) {
                    val ch = raw[index]
                    if (ch == '\\' && index + 1 < raw.length) {
                        when (val next = raw[index + 1]) {
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            '\\' -> sb.append('\\')
                            '"' -> sb.append('"')
                            '\'' -> sb.append('\'')
                            // `\$` 转义为字面量 $，用私有哨兵字符占位，避免后续被 ${VAR} 正则命中。
                            '$' -> sb.append(DOLLAR_SENTINEL)
                            // 未识别的转义保留反斜杠与原字符，避免静默丢失数据。
                            else -> {
                                sb.append('\\')
                                sb.append(next)
                            }
                        }
                        index += 2
                    } else if (ch == '"') {
                        closed = true
                        index++
                        break
                    } else {
                        sb.append(ch)
                        index++
                    }
                }
                if (!closed) {
                    warnings.add("第 $lineNumber 行变量 $key 的双引号未闭合，已按剩余内容解析")
                }
                // 闭合引号之后的内容（空白/内联注释）按 dotenv 惯例忽略。
                return ParsedValue(sb.toString(), expandable = true)
            }

            else -> {
                var value = raw.trimEnd()
                // 无引号值中的内联注释：仅当 # 位于行首或前一个字符是空白时才截断，
                // 从而保留 `URL=http://host/path#fragment` 这类合法值。
                val commentIndex = findInlineCommentStart(value)
                if (commentIndex >= 0) value = value.substring(0, commentIndex).trimEnd()
                return ParsedValue(value, expandable = true)
            }
        }
    }

    /** 查找无引号值的内联注释起始位置；未找到返回 -1。 */
    private fun findInlineCommentStart(value: String): Int {
        for (index in value.indices) {
            if (value[index] == '#' && (index == 0 || value[index - 1].isWhitespace())) {
                return index
            }
        }
        return -1
    }

    /**
     * 变量引用解析上下文。
     *
     * WHY：把「记忆化结果 + 正在解析栈 + 查询顺序」封装成独立对象，避免在递归展开时使用可变
     * 的局部闭包导致逻辑纠缠，也让循环检测边界清晰（按条目下标而不是按变量名，从而允许
     * 同名重复定义引用前一次定义而不被误判为循环）。
     */
    private class ResolutionContext(
        private val entries: List<RawEntry>,
        private val baseEnvironment: Map<String, String>,
        private val warnings: MutableSet<String>
    ) {
        /** 变量名 -> 该变量在文件中的全部条目下标（按出现顺序）。 */
        private val definitions: Map<String, List<Int>> =
            entries.withIndex().groupBy({ it.value.key }, { it.index })

        /** 条目下标 -> 已解析结果（记忆化，避免重复展开与重复 warning）。 */
        private val resolved = arrayOfNulls<String>(entries.size)

        /** 当前递归解析栈中的条目下标，用于检测循环引用。 */
        private val resolving = LinkedHashSet<Int>()

        /** 匹配 `${VALID_NAME}`；不匹配的 `${...}` 保留原样，避免误改 shell 参数展开等写法。 */
        private val variableRefPattern = Regex("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}")

        /** 依次解析每条定义，后出现的同名键覆盖前者，返回最终变量表。 */
        fun resolveAll(): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            for (index in entries.indices) {
                result[entries[index].key] = resolveEntry(index)
            }
            return result
        }

        /** 解析单个条目，带记忆化与循环保护。 */
        private fun resolveEntry(index: Int): String {
            resolved[index]?.let { return it }
            if (!resolving.add(index)) {
                val entry = entries[index]
                warnings.add("第 ${entry.lineNumber} 行变量 ${entry.key} 存在循环引用，已按空字符串处理")
                return ""
            }
            try {
                val entry = entries[index]
                val value = if (!entry.expandable || entry.template.isEmpty()) {
                    // 单引号字面量无需展开；恢复双引号里 \$ 生成的哨兵字符。
                    entry.template.replace(DOLLAR_SENTINEL, '$')
                } else {
                    expandTemplate(entry, index)
                }
                resolved[index] = value
                return value
            } finally {
                resolving.remove(index)
            }
        }

        /** 对模板中的 `${VAR}` 逐个展开，缺失变量降级为空串并记录 warning。 */
        private fun expandTemplate(entry: RawEntry, currentIndex: Int): String {
            val template = entry.template
            val sb = StringBuilder()
            var lastEnd = 0
            for (match in variableRefPattern.findAll(template)) {
                sb.append(template, lastEnd, match.range.first)
                val variableName = match.groupValues[1]
                val value = lookup(variableName, currentIndex)
                if (value == null) {
                    warnings.add(
                        "第 ${entry.lineNumber} 行变量 ${entry.key} 引用了未定义变量 \${$variableName}，已按空字符串处理"
                    )
                } else {
                    sb.append(value)
                }
                lastEnd = match.range.last + 1
            }
            sb.append(template, lastEnd, template.length)
            // 把转义字符 \$ 的哨兵恢复为字面量 $。
            return sb.toString().replace(DOLLAR_SENTINEL, '$')
        }

        /**
         * 按优先级查找变量名对应的值，未找到返回 null（调用方据此给出 missing warning）。
         *
         * 查询顺序 WHY：
         * 1. 同文件中位于当前条目之前的最近定义 —— 满足 `KEY=${KEY}:suffix` 的增量写法；
         * 2. 同文件中位于当前条目之后的最后一个定义 —— 支持前向引用，且重复键以后者为准；
         * 3. 调用方传入的进程环境 —— 作为兜底，但优先级低于文件定义。
         */
        private fun lookup(name: String, currentIndex: Int): String? {
            val defs = definitions[name].orEmpty()

            val previous = defs.lastOrNull { it < currentIndex }
            if (previous != null) {
                if (previous in resolving) {
                    reportCycle(currentIndex, previous)
                    return ""
                }
                return resolveEntry(previous)
            }

            val future = defs.lastOrNull { it > currentIndex }
            if (future != null) {
                if (future in resolving) {
                    reportCycle(currentIndex, future)
                    return ""
                }
                return resolveEntry(future)
            }

            if (baseEnvironment.containsKey(name)) {
                return baseEnvironment[name] ?: ""
            }
            return null
        }

        /** 记录循环引用 warning，指出引用方与被引用方所在行号便于排查配置。 */
        private fun reportCycle(fromIndex: Int, targetIndex: Int) {
            val from = entries[fromIndex]
            val target = entries[targetIndex]
            warnings.add(
                "第 ${from.lineNumber} 行变量 ${from.key} 与第 ${target.lineNumber} 行变量 " +
                    "${target.key} 形成循环引用，已按空字符串处理"
            )
        }
    }

    private companion object {
        /**
         * 私有区哨兵字符，用于暂存 `\$` 转义结果。
         * WHY：环境变量值中不会出现该字符，展开正则也无法把它识别为 `$`，从而可靠区分
         * 「转义的字面量 $」与「真正的变量引用前缀」。
         */
        const val DOLLAR_SENTINEL: Char = '\uE000'
    }
}
