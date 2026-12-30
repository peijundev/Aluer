package com.aluer.selfhost

import com.aluer.protocol.server.ServerAddonMetadataDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.zip.ZipFile

/**
 * 从插件/模组 JAR 中只读解析元数据（plugin.yml / velocity-plugin.json / fabric.mod.json / mods.toml）。
 * 限制 ZIP 条目数量、元数据大小与总解压大小，不加载任何类、不写磁盘。
 */
object AddonMetadataReader {
    private const val MAX_ENTRIES = 20_000
    private const val MAX_METADATA_BYTES = 512L * 1024L
    private const val MAX_TOTAL_UNCOMPRESSED = 1024L * 1024L * 1024L

    private val json = Json { ignoreUnknownKeys = true }

    fun validateZip(path: java.nio.file.Path) {
        try {
            ZipFile(path.toFile()).use { zip ->
                val entries = zip.entries()
                var count = 0
                var total = 0L
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    count++
                    if (count > MAX_ENTRIES) throw SetupValidationException("JAR 内文件数量过多（最多 $MAX_ENTRIES 个）")
                    if (!entry.isDirectory) {
                        val size = entry.size.coerceAtLeast(0L)
                        total += size
                        if (total > MAX_TOTAL_UNCOMPRESSED) throw SetupValidationException("JAR 解压后体积过大，已拒绝")
                    }
                }
                if (count == 0) throw SetupValidationException("JAR 文件为空")
            }
        } catch (e: SetupValidationException) {
            throw e
        } catch (e: Exception) {
            throw SetupValidationException("不是有效的 JAR/ZIP 文件: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun read(path: java.nio.file.Path): ServerAddonMetadataDto {
        return try {
            ZipFile(path.toFile()).use { zip ->
                readEntry(zip, "plugin.yml")?.let { parseBukkitYaml(it) }?.let { return it }
                readEntry(zip, "paper-plugin.yml")?.let { parseBukkitYaml(it) }?.let { return it }
                readEntry(zip, "velocity-plugin.json")?.let { parseVelocityJson(it) }?.let { return it }
                readEntry(zip, "fabric.mod.json")?.let { parseFabricJson(it) }?.let { return it }
                readEntry(zip, "META-INF/neoforge.mods.toml")?.let { parseModsToml(it, "neoforge") }?.let { return it }
                readEntry(zip, "META-INF/mods.toml")?.let { parseModsToml(it, "forge") }?.let { return it }
                ServerAddonMetadataDto()
            }
        } catch (_: Exception) {
            ServerAddonMetadataDto()
        }
    }

    private fun readEntry(zip: ZipFile, name: String): String? {
        val entry = zip.getEntry(name) ?: return null
        if (entry.isDirectory || entry.size > MAX_METADATA_BYTES) return null
        return zip.getInputStream(entry).use { input ->
            val bytes = input.readNBytes(MAX_METADATA_BYTES.toInt() + 1)
            if (bytes.size > MAX_METADATA_BYTES) null else bytes.toString(Charsets.UTF_8)
        }
    }

    // ─── Bukkit plugin.yml（简单顶层键解析，避免额外 YAML 依赖） ───

    private fun parseBukkitYaml(text: String): ServerAddonMetadataDto? {
        val values = HashMap<String, String>()
        val authors = ArrayList<String>()
        var inAuthors = false
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            if (inAuthors && line.startsWith(" ") && line.trimStart().startsWith("-")) {
                authors.add(line.trimStart().removePrefix("-").trim().trim('"', '\''))
                continue
            }
            inAuthors = false
            if (line.startsWith(" ") || line.startsWith("\t")) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim().trim('"', '\'')
            if (key == "authors" && value.isEmpty()) {
                inAuthors = true
                continue
            }
            values[key] = value
            if (key == "author" && value.isNotEmpty()) {
                authors.addAll(value.split(',').map { it.trim() }.filter { it.isNotEmpty() })
            }
        }
        val name = values["name"] ?: return null
        return ServerAddonMetadataDto(
            name = name,
            version = values["version"].orEmpty(),
            description = values["description"].orEmpty(),
            authors = authors.distinct(),
            loader = "bukkit",
            main = values["main"].orEmpty(),
        )
    }

    private fun parseVelocityJson(text: String): ServerAddonMetadataDto? {
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val id = obj.str("id") ?: return null
        val authors = when (val a = obj["authors"]) {
            is JsonArray -> a.mapNotNull { it.str() }
            else -> obj.str("author")?.let { listOf(it) }.orEmpty()
        }
        return ServerAddonMetadataDto(
            name = obj.str("name") ?: id,
            version = obj.str("version").orEmpty(),
            description = obj.str("description").orEmpty(),
            authors = authors,
            loader = "velocity",
            main = obj.str("main").orEmpty(),
        )
    }

    private fun parseFabricJson(text: String): ServerAddonMetadataDto? {
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val id = obj.str("id") ?: return null
        val authors = when (val a = obj["authors"]) {
            is JsonArray -> a.mapNotNull { item ->
                when (item) {
                    is JsonObject -> item.str("name")
                    else -> item.str()
                }
            }
            else -> emptyList()
        }
        val entrypoints = ArrayList<String>()
        (obj["entrypoints"] as? JsonObject)?.forEach { (_, value) ->
            (value as? JsonArray)?.forEach { ep ->
                when (ep) {
                    is JsonPrimitive -> ep.contentOrNull?.let(entrypoints::add)
                    is JsonObject -> ep.str("value")?.let(entrypoints::add)
                    else -> Unit
                }
            }
        }
        return ServerAddonMetadataDto(
            name = obj.str("name") ?: id,
            version = obj.str("version").orEmpty(),
            description = obj.str("description").orEmpty(),
            authors = authors,
            loader = "fabric",
            main = entrypoints.firstOrNull().orEmpty(),
            entrypoints = entrypoints,
        )
    }

    private fun parseModsToml(text: String, loader: String): ServerAddonMetadataDto? {
        var inModsBlock = false
        val values = HashMap<String, String>()
        val authors = ArrayList<String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("[[mods]]")) {
                inModsBlock = true
                continue
            }
            if (line.startsWith("[") && !line.startsWith("[[")) {
                if (inModsBlock && values.isNotEmpty()) break
                inModsBlock = false
                continue
            }
            if (!inModsBlock) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim().trim('"', '\'')
            if (key == "authors") {
                authors.addAll(value.split(',').map { it.trim() }.filter { it.isNotEmpty() })
            } else if (key !in values) {
                values[key] = value
            }
        }
        val modId = values["modId"] ?: return null
        return ServerAddonMetadataDto(
            name = values["displayName"] ?: modId,
            version = values["version"].orEmpty(),
            description = values["description"].orEmpty(),
            authors = authors,
            loader = loader,
            main = values["mainClass"].orEmpty(),
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
}
