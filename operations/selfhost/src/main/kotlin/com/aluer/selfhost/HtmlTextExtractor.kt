package com.aluer.selfhost

/**
 * 轻量 HTML → 可读正文提取器（不引入 jsoup 依赖）。
 *
 * 处理范围：移除脚本/样式/注释、按块级标签与 `<br>` 切分段落、剥离标签、解码常见命名与数字
 * HTML 实体、折叠多余空白。用于从 Minecraft 官方 EULA 页面提取可读文本。
 */
object HtmlTextExtractor {

    private val scriptStyleRegex = Regex(
        """(?is)<(script|style|noscript|svg|head|template)[^>]*>.*?</\1\s*>""",
    )
    private val commentRegex = Regex("""(?s)<!--.*?-->""")
    private val brRegex = Regex("""(?i)<\s*br\s*/?\s*>""")
    private val blockCloseRegex = Regex(
        """(?i)<\s*/\s*(p|div|li|ul|ol|h[1-6]|tr|table|section|article|header|footer|blockquote|pre|dd|dt)\s*>""",
    )
    private val blockOpenRegex = Regex(
        """(?i)<\s*(p|div|li|ul|ol|h[1-6]|tr|table|section|article|header|footer|blockquote|pre|dt)\b[^>]*>""",
    )
    private val tagRegex = Regex("""<[^>]+>""")
    private val numericEntityRegex = Regex("""&#(x?[0-9a-fA-F]+);""")

    private val namedEntities = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "hellip" to "…",
        "mdash" to "—",
        "ndash" to "–",
        "rsquo" to "’",
        "lsquo" to "‘",
        "ldquo" to "“",
        "rdquo" to "”",
        "bull" to "•",
        "middot" to "·",
    )

    fun extract(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var text = html.replace("\r\n", "\n").replace('\r', '\n')
        text = commentRegex.replace(text, " ")
        text = scriptStyleRegex.replace(text, "\n")
        text = brRegex.replace(text, "\n")
        text = blockOpenRegex.replace(text, "\n")
        text = blockCloseRegex.replace(text, "\n")
        text = tagRegex.replace(text, " ")
        text = decodeEntities(text)

        val lines = text.split('\n').map { line ->
            line.replace('\u00A0', ' ')
                .replace(Regex("""[ \t\f\v]+"""), " ")
                .trim()
        }
        val result = StringBuilder()
        var blankPending = false
        for (line in lines) {
            if (line.isEmpty()) {
                if (result.isNotEmpty()) {
                    blankPending = true
                }
                continue
            }
            if (result.isNotEmpty()) {
                if (blankPending) {
                    result.append("\n\n")
                } else {
                    result.append('\n')
                }
            }
            result.append(line)
            blankPending = false
        }
        return result.toString().trim()
    }

    private fun decodeEntities(input: String): String {
        var result = numericEntityRegex.replace(input) { match ->
            val raw = match.groupValues[1]
            val codePoint = runCatching {
                if (raw.startsWith("x", ignoreCase = true)) raw.substring(1).toInt(16) else raw.toInt(10)
            }.getOrNull()
            if (codePoint != null && Character.isValidCodePoint(codePoint) && codePoint > 0) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
        result = Regex("""&([a-zA-Z][a-zA-Z0-9]+);""").replace(result) { match ->
            namedEntities[match.groupValues[1].lowercase()] ?: match.value
        }
        return result
    }
}
