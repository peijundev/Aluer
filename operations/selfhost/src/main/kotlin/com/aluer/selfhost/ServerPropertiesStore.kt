package com.aluer.selfhost

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Minecraft `server.properties` 保留式合并写入。
 *
 * 保留注释、空行、键顺序与未知键，仅更新指定键；文件不存在时创建。
 * 同时提供 serverDir 路径安全校验，拒绝根目录与系统目录。
 */
class ServerPropertiesStore {

    /** 合并键值到已有内容（保留注释/顺序/未知键）。 */
    fun merge(existing: String, values: Map<String, String>): String {
        if (values.isEmpty()) return existing
        val newline = if (existing.contains("\r\n")) "\r\n" else "\n"
        val trailingNewline = existing.endsWith("\n")
        val rawLines = existing.split(Regex("\\r?\\n"))
        val lines = if (trailingNewline && rawLines.isNotEmpty() && rawLines.last().isEmpty()) {
            rawLines.dropLast(1)
        } else {
            rawLines
        }
        val output = ArrayList<String>()
        val emitted = HashSet<String>()

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                output.add(line)
                continue
            }
            val separatorIndex = findSeparatorIndex(line)
            if (separatorIndex < 0) {
                output.add(line)
                continue
            }
            val key = line.substring(0, separatorIndex).trim()
            val value = values[key]
            if (value != null) {
                if (emitted.add(key)) {
                    output.add("$key=${formatValue(value)}")
                }
                // 重复的受管键只保留首次出现位置
                continue
            }
            output.add(line)
        }

        for ((key, value) in values) {
            if (!emitted.contains(key)) {
                output.add("$key=${formatValue(value)}")
            }
        }
        val result = output.joinToString(newline)
        return if (trailingNewline || existing.isEmpty()) "$result$newline" else result
    }

    /** 读取 serverDir/server.properties 为键值映射（处理注释与 `\n`、`\uXXXX` 等转义）；文件不存在返回空映射。 */
    fun read(serverDir: Path): LinkedHashMap<String, String> {
        val safeDir = validateServerDirPath(serverDir)
        val target = safeDir.resolve("server.properties")
        if (!Files.isRegularFile(target)) return LinkedHashMap()
        return parse(Files.readString(target))
    }

    /** 解析 server.properties 文本（保留出现顺序；重复键以首次出现为准，与 Minecraft Properties 行为一致）。 */
    fun parse(content: String): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        for (rawLine in content.split(Regex("\\r?\\n"))) {
            val line = rawLine.trimStart()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val separatorIndex = findSeparatorIndex(line)
            val key: String
            val rawValue: String
            if (separatorIndex < 0) {
                key = line.trim()
                rawValue = ""
            } else {
                key = line.substring(0, separatorIndex).trim()
                rawValue = line.substring(separatorIndex + 1).trimStart()
            }
            if (key.isEmpty()) continue
            val unescapedKey = unescape(key)
            if (!result.containsKey(unescapedKey)) {
                result[unescapedKey] = unescape(rawValue)
            }
        }
        return result
    }

    private fun unescape(raw: String): String {
        if (!raw.contains('\\')) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch != '\\' || i + 1 >= raw.length) {
                sb.append(ch)
                i++
                continue
            }
            val next = raw[i + 1]
            when (next) {
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                'u' -> {
                    if (i + 6 <= raw.length) {
                        val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                        if (code != null) {
                            sb.append(code.toChar())
                            i += 6
                            continue
                        }
                    }
                    sb.append(next)
                    i += 2
                }
                else -> { sb.append(next); i += 2 }
            }
        }
        return sb.toString()
    }

    /** 读取 serverDir/server.properties 并合并写入；文件不存在时创建。 */
    fun write(serverDir: Path, values: Map<String, String>): Path {
        val safeDir = validateServerDirPath(serverDir)
        Files.createDirectories(safeDir)
        val target = safeDir.resolve("server.properties")
        val existing = if (Files.isRegularFile(target)) Files.readString(target) else ""
        val merged = merge(existing, values)
        val tmp = safeDir.resolve("server.properties.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, merged)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
        return target
    }

    private fun findSeparatorIndex(line: String): Int {
        var escaped = false
        for (i in line.indices) {
            val ch = line[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch == '=' || ch == ':') {
                return i
            }
        }
        return -1
    }

    private fun formatValue(value: String): String =
        value.replace("\\", "\\\\")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")

    companion object {
        private val protectedRoots: Set<Path> = listOf(
            "/etc", "/usr", "/bin", "/sbin", "/lib", "/lib64", "/boot",
            "/dev", "/proc", "/sys", "/run", "/var", "/root", "/System",
        ).map { Path.of(it).toAbsolutePath().normalize() }.toSet()

        private val exactForbidden: Set<Path> = listOf(
            "/", "/home", "/tmp", "/opt", "/mnt", "/media", "/private", "/Users",
        ).map { Path.of(it).toAbsolutePath().normalize() }.toSet() +
            listOfNotNull(System.getProperty("user.home")?.takeIf { it.isNotBlank() }?.let { Path.of(it).toAbsolutePath().normalize() })

        /** 校验并归一化请求中的 serverDir 字符串。 */
        fun validateServerDir(raw: String): Path {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw SetupValidationException("serverDir 不能为空")
            }
            var expanded = trimmed
            if (expanded == "~") {
                expanded = System.getProperty("user.home").orEmpty()
            } else if (expanded.startsWith("~/")) {
                expanded = Path.of(System.getProperty("user.home").orEmpty()).resolve(expanded.substring(2)).toString()
            }
            val path = try {
                Path.of(expanded)
            } catch (e: Exception) {
                throw SetupValidationException("serverDir 路径无效: $raw", e)
            }
            return validateServerDirPath(path)
        }

        fun validateServerDirPath(path: Path): Path {
            val normalized = path.toAbsolutePath().normalize()
            if (normalized.parent == null) {
                throw SetupValidationException("serverDir 不能是文件系统根目录: $normalized")
            }
            if (normalized in exactForbidden) {
                throw SetupValidationException("serverDir 不能是系统或用户根目录: $normalized")
            }
            for (root in protectedRoots) {
                if (normalized == root || normalized.startsWith(root)) {
                    throw SetupValidationException("serverDir 不能位于受保护的系统目录内: $normalized")
                }
            }
            return normalized
        }
    }
}
