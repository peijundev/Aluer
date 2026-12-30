package com.aluer.selfhost

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Velocity `velocity.toml` 最小配置读写（保留邻接未知键，用于代理服初始化与配置编辑）。 */
object VelocityConfigStore {
    fun file(serverDir: Path): Path =
        ServerPropertiesStore.validateServerDirPath(serverDir).resolve("velocity.toml")

    fun read(serverDir: Path): LinkedHashMap<String, String> {
        val path = file(serverDir)
        if (!Files.isRegularFile(path)) return LinkedHashMap()
        val result = LinkedHashMap<String, String>()
        var section = ""
        for (raw in Files.readAllLines(path)) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.removePrefix("[").removeSuffix("]").trim()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim().trim('"')
            result[if (section.isEmpty()) key else "$section.$key"] = value
        }
        return result
    }

    fun write(serverDir: Path, values: Map<String, String>): Path {
        if (values.isEmpty()) return file(serverDir)
        val path = file(serverDir)
        val parent = path.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val existing = if (Files.isRegularFile(path)) Files.readString(path) else ""
        val merged = merge(existing, values)
        val tmp = path.resolveSibling("${path.fileName}.tmp-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        try {
            Files.writeString(tmp, merged)
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
        return path
    }

    /** 初始化默认配置：绑定指定游戏端口，开启 RCON 不适用于 Velocity。 */
    fun ensureInitialized(serverDir: Path, serverPort: Int, motd: String = "A Velocity Server") {
        val path = file(serverDir)
        if (Files.isRegularFile(path)) return
        val content = buildString {
            appendLine("# Velocity 配置（由 Aluer ServerUtility 自托管初始化，可在服务器配置中继续编辑）")
            appendLine("bind = \"0.0.0.0:$serverPort\"")
            appendLine("motd = \"${escapeToml(motd)}\"")
            appendLine("show-max-players = 500")
            appendLine("online-mode = true")
            appendLine("player-info-forwarding-mode = \"none\"")
            appendLine("")
            appendLine("[servers]")
            appendLine("# 在此配置后端服务器，例如：")
            appendLine("# lobby = \"127.0.0.1:25566\"")
            appendLine("try = []")
            appendLine("")
            appendLine("[advanced]")
            appendLine("")
        }
        write(serverDir, mapOf("bind" to "0.0.0.0:$serverPort", "motd" to motd, "show-max-players" to "500", "online-mode" to "true"))
        if (!Files.isRegularFile(path)) Files.writeString(path, content)
    }

    internal fun merge(existing: String, values: Map<String, String>): String {
        val newline = if (existing.contains("\r\n")) "\r\n" else "\n"
        val lines = existing.lines().toMutableList()
        val remaining = LinkedHashMap(values)
        val output = ArrayList<String>()
        var section = ""
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.removePrefix("[").removeSuffix("]").trim()
                output.add(line)
                continue
            }
            val eq = trimmed.indexOf('=')
            if (eq <= 0 || trimmed.startsWith("#")) {
                output.add(line)
                continue
            }
            val key = trimmed.substring(0, eq).trim()
            val fullKey = if (section.isEmpty()) key else "$section.$key"
            if (remaining.containsKey(fullKey)) {
                val value = remaining.remove(fullKey)!!
                output.add("$key = ${formatToml(fullKey, value)}")
            } else {
                output.add(line)
            }
        }
        if (remaining.isNotEmpty()) {
            if (output.isNotEmpty() && output.last().isNotBlank()) output.add("")
            for ((key, value) in remaining) {
                if (key.contains('.')) {
                    val sec = key.substringBeforeLast('.')
                    val leaf = key.substringAfterLast('.')
                    output.add("[$sec]")
                    output.add("$leaf = ${formatToml(key, value)}")
                } else {
                    output.add("$key = ${formatToml(key, value)}")
                }
            }
        }
        return output.joinToString(newline).trimEnd() + newline
    }

    private fun formatToml(key: String, value: String): String {
        val trimmed = value.trim()
        if (trimmed == "true" || trimmed == "false" || trimmed.toIntOrNull() != null) return trimmed
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) return trimmed
        return "\"${escapeToml(trimmed)}\""
    }

    private fun escapeToml(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "")
}
