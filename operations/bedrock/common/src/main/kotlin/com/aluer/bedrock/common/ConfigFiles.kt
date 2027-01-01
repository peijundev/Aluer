package com.aluer.bedrock.common

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** properties 配置文件读写工具：保留原注释与用户已有值，只更新指定键。 */
object ConfigFiles {
    fun read(path: Path): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        if (!Files.isRegularFile(path)) return result
        Files.readAllLines(path, StandardCharsets.UTF_8).forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";") || line.startsWith("//")) return@forEach
            val index = line.indexOfFirst { it == '=' || it == ':' }
            if (index <= 0) return@forEach
            val key = line.substring(0, index).trim()
            val value = line.substring(index + 1).trim()
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    /**
     * 更新 properties 文件：`overrides` 中的键强制写入（新值），`defaults` 中的键仅在缺失时追加。
     * 已有注释与顺序保持不变。
     */
    fun update(
        path: Path,
        defaults: Map<String, String> = emptyMap(),
        overrides: Map<String, String> = emptyMap(),
    ) {
        path.parent?.let { Files.createDirectories(it) }
        val existingLines = if (Files.isRegularFile(path)) {
            Files.readAllLines(path, StandardCharsets.UTF_8).toMutableList()
        } else {
            mutableListOf()
        }
        val present = linkedSetOf<String>()
        val merged = LinkedHashMap<String, String>()
        for (i in existingLines.indices) {
            val raw = existingLines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";") || trimmed.startsWith("//")) continue
            val sep = trimmed.indexOfFirst { it == '=' || it == ':' }
            if (sep <= 0) continue
            val key = trimmed.substring(0, sep).trim()
            present += key
            if (overrides.containsKey(key)) {
                val newLine = "$key=${escape(overrides.getValue(key))}"
                if (raw != newLine) existingLines[i] = newLine
                merged[key] = overrides.getValue(key)
            } else {
                merged[key] = trimmed.substring(sep + 1).trim()
            }
        }
        val toAppend = LinkedHashMap<String, String>()
        for ((key, value) in defaults) {
            if (!present.contains(key)) {
                merged[key] = value
                toAppend[key] = value
            }
        }
        for ((key, value) in overrides) {
            if (!present.contains(key)) {
                merged[key] = value
                toAppend[key] = value
            }
        }
        val output = StringBuilder()
        existingLines.forEach { output.append(it).append('\n') }
        toAppend.forEach { (key, value) -> output.append("$key=${escape(value)}\n") }
        Files.writeString(path, output.toString(), StandardCharsets.UTF_8)
    }

    fun write(path: Path, values: Map<String, String>) {
        path.parent?.let { Files.createDirectories(it) }
        val content = values.entries.joinToString("\n", postfix = "\n") { "${it.key}=${escape(it.value)}" }
        Files.writeString(path, content, StandardCharsets.UTF_8)
    }

    private fun escape(value: String): String = value.replace("\r", "").replace("\n", " ")
}
