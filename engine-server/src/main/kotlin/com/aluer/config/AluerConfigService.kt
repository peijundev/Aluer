package com.aluer.config

import com.aluer.paths.AluerPaths
import com.aluer.protocol.config.ConfigFieldDto
import com.aluer.protocol.config.ConfigGroupDto
import com.aluer.protocol.config.ConfigSnapshotDto
import com.aluer.protocol.config.ConfigUpdateResponseDto
import com.aluer.server.logs.LogLevelService
import com.aluer.server.logs.LogSecretRedactor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.stereotype.Service
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.Yaml
import java.beans.Introspector
import java.beans.PropertyDescriptor
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 配置校验错误（映射为 HTTP 400）。 */
class ConfigValidationException(message: String) : RuntimeException(message)

/**
 * Aluer 设置中心配置服务。
 *
 * <p>负责：
 * 1. 从 `ServerGuardConfig` / `AluerProperties` / Environment 反射生成全量配置字段元数据与当前值
 *    （密钥字段永不返回明文）；
 * 2. 将设置界面的修改持久化到 `<dataDir>/config/aluer.yml`（0600 原子写），由 Spring
 *    `spring.config.import` 在下次启动时加载；
 * 3. 对可实时生效的字段直接更新运行期 Bean（必要时重新登记日志脱敏密钥），需重启字段仅持久化并标记。</p>
 */
@Service
class AluerConfigService(
    private val config: ServerGuardConfig,
    private val properties: AluerProperties,
    private val environment: Environment,
    private val logLevelService: LogLevelService,
    private val logSecretRedactor: LogSecretRedactor,
    private val dataDir: Path = AluerPaths.dataDirPath(),
    private val configFile: Path = AluerPaths.configFile(),
) {
    private val logger = LoggerFactory.getLogger(AluerConfigService::class.java)
    private val lock = ReentrantLock()
    private val yaml: Yaml = Yaml(
        DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isPrettyFlow = true
            indent = 2
        },
    )

    /** 持久化文件的可写树与扁平视图（yamlPath → 值）。 */
    private var persistedRoot: MutableMap<String, Any?> = LinkedHashMap()
    private var persistedFlat: Map<String, Any?> = emptyMap()

    init {
        loadPersisted()
    }

    /** 生成配置快照（含全部字段元数据与脱敏值）。 */
    fun snapshot(): ConfigSnapshotDto = lock.withLock { buildSnapshot() }

    /**
     * 应用设置修改。
     *
     * 请求体支持两种形式：
     * - `{ "changes": { "serverguard.monitor.cpuThreshold": 90, ... } }`（点路径）；
     * - 嵌套配置树（如 `{ "serverguard": { "monitor": { "cpuThreshold": 90 } } }`）。
     */
    fun update(body: JsonElement): ConfigUpdateResponseDto = lock.withLock {
        val rawChanges = flattenChanges(body)
        if (rawChanges.isEmpty()) {
            throw ConfigValidationException("没有需要保存的配置变更")
        }
        val fields = collectFields()
        val byPath = HashMap<String, FieldHandle>()
        for (field in fields) {
            byPath[field.meta.path] = field
            byPath[field.meta.yamlPath] = field
        }
        val applied = ArrayList<String>()
        val restartRequired = LinkedHashSet<String>()
        val persistedYamlChanges = LinkedHashMap<String, Any?>()
        val previousValues = HashMap<String, Any?>()

        // 先完整校验，避免部分写入
        val validated = ArrayList<Triple<FieldHandle, Any?, JsonElement?>>()
        for ((rawPath, element) in rawChanges) {
            val field = byPath[rawPath.trim()]
                ?: throw ConfigValidationException("未知配置项: $rawPath")
            if (field.secret) {
                val text = element?.let { jsonElementToPlain(it) }?.toString()?.trim().orEmpty()
                if (text.isEmpty() || text == MASK || text == "***") continue
                validated.add(Triple(field, text, element))
                continue
            }
            val converted = convertValue(field, element)
            validated.add(Triple(field, converted, element))
        }

        // 计算持久化 YAML 变更（kebab-case 路径）
        for ((field, value, _) in validated) {
            val yamlPath = field.meta.yamlPath
            val segments = yamlPath.split('.')
            persistedYamlChanges[yamlPath] = value
            setNested(persistedRoot, segments, value)
        }

        // 预检查运行期赋值（反射 setter 类型转换）
        for ((field, value, _) in validated) {
            field.meta.path.let { previousValues[it] = runCatching { field.read() }.getOrNull() }
        }

        // 写入持久化文件（失败不修改内存 persistedRoot？先备份）
        val previousRoot = deepCopyMap(persistedRoot)
        val previousFlat = persistedFlat
        try {
            for ((field, value, _) in validated) {
                if (!field.meta.restartRequired) {
                    field.write(value)
                    applied.add(field.meta.path)
                } else {
                    restartRequired.add(field.meta.path)
                }
            }
            writePersistedFile(persistedRoot)
            persistedFlat = flattenMap(persistedRoot)
            for ((field, value, _) in validated) {
                if (field.secret && value is String) {
                    logSecretRedactor.registerSecret(value)
                }
            }
        } catch (e: Exception) {
            // 回滚内存树与运行期已写入字段
            persistedRoot = previousRoot
            persistedFlat = previousFlat
            for ((field, _, _) in validated) {
                val old = previousValues[field.meta.path]
                if (field.meta.path in applied) {
                    runCatching { field.write(old) }
                }
            }
            if (e is ConfigValidationException) throw e
            throw ConfigValidationException("保存配置失败: ${e.message ?: e.javaClass.simpleName}")
        }

        val response = ConfigUpdateResponseDto(
            status = "saved",
            applied = applied.distinct(),
            restartRequired = restartRequired.toList(),
            snapshot = buildSnapshot(),
        )
        logger.info("配置已保存: applied={}, restartRequired={}", response.applied, response.restartRequired)
        response
    }

    // ─── 字段收集 ─────────────────────────────────────

    private data class FieldHandle(
        val meta: ConfigFieldDto,
        val read: () -> Any?,
        val write: (Any?) -> Unit,
        val javaType: Class<*>,
        val genericType: Type? = null,
        val secret: Boolean = false,
    )

    private fun collectFields(): List<FieldHandle> {
        val result = ArrayList<FieldHandle>()
        result.addAll(appFields())
        val top = topLevelProperties(ServerGuardConfig::class.java)
        val preferredOrder = listOf(
            "minecraft", "monitor", "alert", "ai", "backup", "schedule", "chatFilter",
            "security", "dashboard", "webhook", "report", "plugin", "selfhost", "announcement", "afk",
        )
        val ordered = top.sortedWith(
            compareBy<PropertyDescriptor> { descriptor ->
                val idx = preferredOrder.indexOf(descriptor.name)
                if (idx >= 0) idx else preferredOrder.size
            }.thenBy { it.name },
        )
        for (descriptor in ordered) {
            val group = descriptor.name
            val groupTitle = GROUP_TITLES[group] ?: humanize(group)
            val groupDesc = GROUP_DESCRIPTIONS[group].orEmpty()
            val prefix = listOf("serverguard")
            recurseCollect(
                parent = config,
                descriptor = descriptor,
                segments = prefix,
                group = group,
                groupTitle = groupTitle,
                subgroup = "",
                out = result,
            )
        }
        return result
    }

    private fun recurseCollect(
        parent: Any,
        descriptor: PropertyDescriptor,
        segments: List<String>,
        group: String,
        groupTitle: String,
        subgroup: String,
        out: MutableList<FieldHandle>,
    ) {
        val value = runCatching { descriptor.readMethod?.invoke(parent) }.getOrNull()
        val type = descriptor.propertyType
        val nestedConfig = type.name.startsWith("com.aluer.config.ServerGuardConfig$") ||
            type == ServerGuardConfig::class.java
        if (nestedConfig && value != null) {
            val nestedProps = allProperties(type)
            val nestedPath = segments + descriptor.name
            for (nested in nestedProps) {
                recurseCollect(
                    parent = value,
                    descriptor = nested,
                    segments = nestedPath,
                    group = group,
                    groupTitle = groupTitle,
                    subgroup = (if (subgroup.isEmpty()) "" else "$subgroup / ") + humanize(descriptor.name),
                    out = out,
                )
            }
            return
        }
        val leafSegments = segments + descriptor.name
        val camelPath = leafSegments.joinToString(".")
        val yamlPath = leafSegments.joinToString(".") { kebab(it) }
        val secret = isSecretName(descriptor.name)
        val currentValue = value
        val meta = buildMeta(
            path = camelPath,
            yamlPath = yamlPath,
            label = LEAF_LABELS[camelPath] ?: humanize(descriptor.name),
            group = group,
            subgroup = subgroup,
            type = descriptor.propertyType,
            options = enumOptions(descriptor.propertyType),
            secret = secret,
            restartRequired = isRestartRequired(camelPath),
            envAliases = ENV_ALIASES[camelPath] ?: emptyList(),
        )
        out.add(
            FieldHandle(
                meta = meta,
                read = { runCatching { descriptor.readMethod?.invoke(parent) }.getOrNull() },
                write = { newValue ->
                    val converted = coerceForSetter(newValue, descriptor.propertyType, descriptor.writeMethod?.genericParameterTypes?.firstOrNull())
                    descriptor.writeMethod.invoke(parent, converted)
                },
                javaType = descriptor.propertyType,
                genericType = descriptor.writeMethod?.genericParameterTypes?.firstOrNull(),
                secret = secret,
            ),
        )
    }

    private fun appFields(): List<FieldHandle> {
        fun boolValue(key: String, default: Boolean): Boolean {
            val value = persistedFlat[key] ?: environment.getProperty(key)
            return when (value) {
                is Boolean -> value
                is String -> value.equals("true", ignoreCase = true) || value == "1"
                else -> default
            }
        }

        val fields = ArrayList<FieldHandle>()
        fields.add(
            FieldHandle(
                meta = buildMeta(
                    path = "server.port",
                    yamlPath = "server.port",
                    label = "引擎 Web 端口",
                    group = "engine",
                    subgroup = "服务端",
                    type = Int::class.java,
                    secret = false,
                    restartRequired = true,
                    envAliases = listOf("SERVER_PORT"),
                    description = "修改后需重启 Aluer 生效",
                ),
                read = { persistedFlat["server.port"] ?: environment.getProperty("server.port", "8080").toIntOrNull() ?: 8080 },
                write = {},
                javaType = Int::class.javaObjectType,
            ),
        )
        fields.add(
            FieldHandle(
                meta = buildMeta(
                    path = "server.address",
                    yamlPath = "server.address",
                    label = "引擎绑定地址",
                    group = "engine",
                    subgroup = "服务端",
                    type = String::class.java,
                    secret = false,
                    restartRequired = true,
                    envAliases = listOf("SERVER_ADDRESS"),
                    description = "desktop Profile 固定为 127.0.0.1；修改后需重启",
                ),
                read = { persistedFlat["server.address"] ?: environment.getProperty("server.address", "") },
                write = {},
                javaType = String::class.java,
            ),
        )
        fields.add(
            FieldHandle(
                meta = buildMeta(
                    path = "spring.shell.interactive.enabled",
                    yamlPath = "spring.shell.interactive.enabled",
                    label = "交互式 Spring Shell",
                    group = "engine",
                    subgroup = "终端",
                    type = Boolean::class.java,
                    secret = false,
                    restartRequired = true,
                    envAliases = listOf("SERVERGUARD_SHELL_INTERACTIVE"),
                    description = "desktop/cli Profile 覆盖为 true；修改后需重启",
                ),
                read = { boolValue("spring.shell.interactive.enabled", false) },
                write = {},
                javaType = Boolean::class.javaObjectType,
            ),
        )
        fields.add(
            FieldHandle(
                meta = buildMeta(
                    path = "serverguard.logging.verbose",
                    yamlPath = "serverguard.logging.verbose",
                    label = "Verbose / Debug 日志",
                    group = "engine",
                    subgroup = "日志",
                    type = Boolean::class.java,
                    secret = false,
                    restartRequired = false,
                    envAliases = listOf("SERVERGUARD_VERBOSE"),
                    description = "实时切换 root/com.aluer 日志级别并持久化",
                ),
                read = { logLevelService.isVerbose() },
                write = { newValue -> logLevelService.setVerbose(newValue == true) },
                javaType = Boolean::class.javaObjectType,
            ),
        )
        fields.add(
            FieldHandle(
                meta = buildMeta(
                    path = "aluer.home",
                    yamlPath = "aluer.home",
                    label = "Aluer 所在目录",
                    group = "engine",
                    subgroup = "数据目录",
                    type = String::class.java,
                    secret = false,
                    restartRequired = true,
                    envAliases = listOf("ALUER_HOME", "aluer.home"),
                    description = "所有数据位于 <Aluer目录>/data 与 <Aluer目录>/server；修改后需重启",
                ),
                read = { persistedFlat["aluer.home"] ?: properties.home.ifBlank { AluerPaths.baseDir().toString() } },
                write = {},
                javaType = String::class.java,
            ),
        )
        fields.add(
            FieldHandle(
                meta = buildMeta(
                    path = "aluer.desktop.enabled",
                    yamlPath = "aluer.desktop.enabled",
                    label = "启用 Compose GUI",
                    group = "engine",
                    subgroup = "界面",
                    type = Boolean::class.java,
                    secret = false,
                    restartRequired = true,
                    description = "desktop Profile 下是否启动 GUI；修改后需重启",
                ),
                read = { boolValue("aluer.desktop.enabled", properties.desktop.enabled) },
                write = { newValue -> properties.desktop.enabled = newValue == true },
                javaType = Boolean::class.javaObjectType,
            ),
        )
        return fields
    }

    private fun buildMeta(
        path: String,
        yamlPath: String,
        label: String,
        group: String,
        subgroup: String,
        type: Class<*>,
        secret: Boolean,
        restartRequired: Boolean,
        options: List<String> = emptyList(),
        description: String = "",
        envAliases: List<String> = emptyList(),
    ): ConfigFieldDto = ConfigFieldDto(
        path = path,
        yamlPath = yamlPath,
        label = label,
        group = group,
        subgroup = subgroup,
        type = typeString(type),
        configured = false,
        secret = secret,
        restartRequired = restartRequired,
        options = options,
        description = description,
        envAliases = envAliases,
    )

    private fun buildSnapshot(): ConfigSnapshotDto {
        val handles = collectFields()
        val groups = LinkedHashMap<String, MutableList<ConfigFieldDto>>()
        val groupTitles = LinkedHashMap<String, String>()
        val groupDescriptions = LinkedHashMap<String, String>()
        groupTitles["engine"] = "引擎与数据目录"
        groupDescriptions["engine"] = "Web 端口、绑定地址、终端与数据目录等应用级配置"
        for (handle in handles) {
            val meta = handle.meta
            val rawValue = effectiveValue(handle)
            val secret = handle.secret
            val configured = rawValue != null && rawValue.toString().isNotBlank()
            val valueElement: JsonElement? = if (secret) null else toJsonElement(rawValue)
            val field = meta.copy(
                value = valueElement,
                configured = configured,
            )
            groups.getOrPut(meta.group) { ArrayList() }.add(field)
            if (meta.group != "engine") {
                groupTitles[meta.group] = GROUP_TITLES[meta.group] ?: humanize(meta.group)
                groupDescriptions[meta.group] = GROUP_DESCRIPTIONS[meta.group].orEmpty()
            }
        }
        val orderedGroupKeys = ArrayList<String>()
        orderedGroupKeys.add("engine")
        orderedGroupKeys.addAll(
            groups.keys.filter { it != "engine" }.sortedBy { key ->
                val idx = GROUP_ORDER.indexOf(key)
                if (idx >= 0) idx else GROUP_ORDER.size
            },
        )
        val groupDtos = orderedGroupKeys.map { key ->
            ConfigGroupDto(
                key = key,
                title = groupTitles[key] ?: humanize(key),
                description = groupDescriptions[key].orEmpty(),
                fields = groups[key].orEmpty(),
            )
        }
        return ConfigSnapshotDto(
            dataDir = dataDir.toString(),
            configFile = configFile.toString(),
            groups = groupDtos,
            restartRequiredKeys = handles.filter { it.meta.restartRequired }.map { it.meta.path },
        )
    }

    private fun effectiveValue(handle: FieldHandle): Any? {
        // 需重启字段优先展示已持久化但尚未生效的新值；密钥字段同样检查持久化值判断是否已配置
        val meta = handle.meta
        if (meta.restartRequired || meta.group == "engine") {
            if (persistedFlat.containsKey(meta.yamlPath)) {
                return persistedFlat[meta.yamlPath]
            }
        }
        if (handle.secret) {
            val persisted = persistedFlat[meta.yamlPath]
            if (persisted != null && persisted.toString().isNotBlank()) return persisted
        }
        return runCatching { handle.read() }.getOrNull()
    }

    // ─── 值转换与校验 ──────────────────────────────────

    private fun convertValue(field: FieldHandle, element: JsonElement?): Any? {
        val path = field.meta.path
        val plain = if (element == null || element is JsonNull) null else jsonElementToPlain(element)
        return when (field.meta.type) {
            "boolean" -> when (plain) {
                is Boolean -> plain
                is String -> when (plain.trim().lowercase()) {
                    "true", "1", "yes", "on" -> true
                    "false", "0", "no", "off" -> false
                    else -> throw ConfigValidationException("$path 必须为布尔值（true/false）")
                }
                else -> throw ConfigValidationException("$path 必须为布尔值（true/false）")
            }
            "int" -> {
                val number = toLongOrThrow(path, plain)
                validateNumericRange(path, number)
                if (number < Int.MIN_VALUE || number > Int.MAX_VALUE) throw ConfigValidationException("$path 超出整数范围")
                number.toInt()
            }
            "long" -> {
                val number = toLongOrThrow(path, plain)
                validateNumericRange(path, number)
                number
            }
            "double" -> {
                val number = when (plain) {
                    is Number -> plain.toDouble()
                    is String -> plain.trim().toDoubleOrNull()
                    else -> null
                } ?: throw ConfigValidationException("$path 必须为数字")
                if (!number.isFinite()) throw ConfigValidationException("$path 必须为有限数字")
                validateNumericRange(path, number.toLong())
                number
            }
            "string" -> when (plain) {
                null -> ""
                is String -> plain
                is Number, is Boolean -> plain.toString()
                else -> throw ConfigValidationException("$path 必须为文本")
            }
            "list" -> when (element) {
                is JsonArray -> {
                    val list = ArrayList<Any?>()
                    for (item in element) list.add(jsonElementToPlain(item))
                    list
                }
                else -> throw ConfigValidationException("$path 必须为数组")
            }
            else -> plain ?: ""
        }
    }

    private fun toLongOrThrow(path: String, plain: Any?): Long = when (plain) {
        is Number -> plain.toLong()
        is String -> plain.trim().toLongOrNull() ?: throw ConfigValidationException("$path 必须为整数")
        else -> throw ConfigValidationException("$path 必须为整数")
    }

    private fun validateNumericRange(path: String, value: Long) {
        val lower = path.substringAfterLast('.')
        if (lower.endsWith("Port") || lower == "port") {
            if (value !in 1..65535) throw ConfigValidationException("$path 端口必须在 1–65535 之间")
        }
        if (lower.contains("memoryMb", ignoreCase = true) || lower == "memoryMb") {
            if (value !in 128..1048576) throw ConfigValidationException("$path 内存必须在 128–1048576 MB 之间")
        }
        if (lower.contains("RefreshIntervalSeconds") || lower.contains("checkIntervalSeconds") ||
            lower.contains("intervalSeconds") || lower.contains("timeoutSeconds") || lower == "port"
        ) {
            if (value < 0) throw ConfigValidationException("$path 不能为负数")
        }
    }

    private fun coerceForSetter(value: Any?, javaType: Class<*>, genericType: Type?): Any? {
        if (value == null) return null
        return when {
            javaType == Boolean::class.javaObjectType || javaType == Boolean::class.javaPrimitiveType -> value as? Boolean ?: value
            javaType == Int::class.javaObjectType || javaType == Int::class.javaPrimitiveType -> when (value) {
                is Number -> value.toInt()
                is String -> value.toIntOrNull() ?: throw ConfigValidationException("值必须为整数: $value")
                else -> value
            }
            javaType == Long::class.javaObjectType || javaType == Long::class.javaPrimitiveType -> when (value) {
                is Number -> value.toLong()
                is String -> value.toLongOrNull() ?: throw ConfigValidationException("值必须为整数: $value")
                else -> value
            }
            javaType == Double::class.javaObjectType || javaType == Double::class.javaPrimitiveType -> when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull() ?: throw ConfigValidationException("值必须为数字: $value")
                else -> value
            }
            javaType == Float::class.javaObjectType || javaType == Float::class.javaPrimitiveType -> when (value) {
                is Number -> value.toFloat()
                is String -> value.toFloatOrNull() ?: throw ConfigValidationException("值必须为数字: $value")
                else -> value
            }
            javaType == String::class.java -> value.toString()
            List::class.java.isAssignableFrom(javaType) -> {
                if (value !is List<*>) throw ConfigValidationException("值必须为数组")
                val elementType = (genericType as? ParameterizedType)?.actualTypeArguments?.getOrNull(0)
                val elementClass = (elementType as? Class<*>) ?: String::class.java
                value.map { item -> coerceForSetter(item, elementClass, null) }
            }
            Map::class.java.isAssignableFrom(javaType) -> {
                if (value !is Map<*, *>) throw ConfigValidationException("值必须为对象")
                value
            }
            javaType.isEnum -> {
                val text = value.toString().trim()
                javaType.enumConstants
                    ?.filterIsInstance<Enum<*>>()
                    ?.firstOrNull { it.name.equals(text, ignoreCase = true) }
                    ?: throw ConfigValidationException("无效枚举值: $value（可选: ${javaType.enumConstants?.joinToString() { (it as Enum<*>).name }}）")
            }
            javaType == Any::class.java -> value
            else -> value
        }
    }

    private fun jsonElementToPlain(element: JsonElement?): Any? = when (element) {
        null, is JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            else -> element.content.toLongOrNull() ?: element.content.toDoubleOrNull() ?: element.content
        }
        is JsonArray -> element.map { jsonElementToPlain(it) }
        is JsonObject -> element.entries.associate { it.key to jsonElementToPlain(it.value) }
    }

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is Enum<*> -> JsonPrimitive(value.name)
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJsonElement(v) })
        is Collection<*> -> JsonArray(value.map { toJsonElement(it) })
        is Array<*> -> JsonArray(value.map { toJsonElement(it) })
        else -> JsonPrimitive(value.toString())
    }

    private fun flattenChanges(body: JsonElement): Map<String, JsonElement> {
        if (body !is JsonObject) throw ConfigValidationException("请求体必须为 JSON 对象")
        val changes = body["changes"]
        if (changes is JsonObject) {
            return changes.entries.associate { it.key to it.value }
        }
        val result = LinkedHashMap<String, JsonElement>()
        fun walk(obj: JsonObject, prefix: String) {
            for ((key, value) in obj) {
                val path = if (prefix.isEmpty()) key else "$prefix.$key"
                if (value is JsonObject && value.isNotEmpty()) {
                    walk(value, path)
                } else {
                    result[path] = value
                }
            }
        }
        walk(body, "")
        return result
    }

    // ─── 持久化文件读写 ───────────────────────────────

    @Suppress("UNCHECKED_CAST")
    private fun loadPersisted() {
        try {
            if (Files.isRegularFile(configFile)) {
                val loaded = yaml.load<Any?>(Files.readString(configFile))
                if (loaded is Map<*, *>) {
                    persistedRoot = deepCopyMap(loaded as Map<String, Any?>)
                    persistedFlat = flattenMap(persistedRoot)
                }
            }
        } catch (e: Exception) {
            logger.warn("读取持久化配置失败（将忽略并使用默认值）: {} - {}", configFile, e.message)
            persistedRoot = LinkedHashMap()
            persistedFlat = emptyMap()
        }
    }

    private fun writePersistedFile(root: Map<String, Any?>) {
        val parent = configFile.toAbsolutePath().parent
        if (parent != null) {
            Files.createDirectories(parent)
            runCatching { Files.setPosixFilePermissions(parent, PosixFilePermissions("rwx------")) }
        }
        val tmp = configFile.resolveSibling("${configFile.fileName}.tmp-${ProcessHandle.current().pid()}")
        try {
            val header = "# Aluer 设置中心持久化配置（由设置界面写入，0600 权限）\n"
            Files.writeString(tmp, header + yaml.dump(root))
            runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions("rw-------")) }
            try {
                Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, configFile, StandardCopyOption.REPLACE_EXISTING)
            }
            runCatching { Files.setPosixFilePermissions(configFile, PosixFilePermissions("rw-------")) }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun setNested(root: MutableMap<String, Any?>, segments: List<String>, value: Any?) {
        var current = root
        for (i in 0 until segments.size - 1) {
            val key = segments[i]
            val next = current[key]
            if (next !is MutableMap<*, *>) {
                val created = LinkedHashMap<String, Any?>()
                current[key] = created
                current = created
            } else {
                current = next as MutableMap<String, Any?>
            }
        }
        current[segments.last()] = value
    }

    @Suppress("UNCHECKED_CAST")
    private fun flattenMap(root: Map<String, Any?>, prefix: String = ""): Map<String, Any?> {
        val result = LinkedHashMap<String, Any?>()
        for ((key, value) in root) {
            val path = if (prefix.isEmpty()) key else "$prefix.$key"
            if (value is Map<*, *> && value.isNotEmpty()) {
                result.putAll(flattenMap(value as Map<String, Any?>, path))
            } else {
                result[path] = value
            }
        }
        return result
    }

    @Suppress("UNCHECKED_CAST")
    private fun deepCopyMap(source: Map<String, Any?>): MutableMap<String, Any?> {
        val copy = LinkedHashMap<String, Any?>()
        for ((key, value) in source) {
            copy[key] = when (value) {
                is Map<*, *> -> deepCopyMap(value as Map<String, Any?>)
                is List<*> -> value.map { if (it is Map<*, *>) deepCopyMap(it as Map<String, Any?>) else it }
                else -> value
            }
        }
        return copy
    }

    private fun PosixFilePermissions(mode: String): Set<PosixFilePermission> =
        SelfHostedPermissionHelper.parse(mode)

    // ─── 反射工具 ─────────────────────────────────────

    private fun topLevelProperties(type: Class<*>): List<PropertyDescriptor> = allProperties(type)

    private fun allProperties(type: Class<*>): List<PropertyDescriptor> =
        Introspector.getBeanInfo(type, Any::class.java).propertyDescriptors
            .filter { it.readMethod != null && it.writeMethod != null && it.name != "class" }
            .sortedBy { it.name }

    private fun typeString(type: Class<*>): String = when {
        type == Boolean::class.javaObjectType || type == Boolean::class.javaPrimitiveType -> "boolean"
        type == Int::class.javaObjectType || type == Int::class.javaPrimitiveType -> "int"
        type == Long::class.javaObjectType || type == Long::class.javaPrimitiveType -> "long"
        type == Double::class.javaObjectType || type == Double::class.javaPrimitiveType -> "double"
        type == Float::class.javaObjectType || type == Float::class.javaPrimitiveType -> "double"
        type == String::class.java -> "string"
        type.isEnum -> "string"
        List::class.java.isAssignableFrom(type) -> "list"
        Map::class.java.isAssignableFrom(type) -> "json"
        else -> "json"
    }

    private fun enumOptions(type: Class<*>): List<String> =
        if (type.isEnum) type.enumConstants?.filterIsInstance<Enum<*>>()?.map { it.name } ?: emptyList()
        else emptyList()

    private fun isSecretName(name: String): Boolean = SECRET_NAME_REGEX.containsMatchIn(name)

    private fun isRestartRequired(camelPath: String): Boolean =
        camelPath in RESTART_PATHS || RESTART_PREFIXES.any { camelPath.startsWith(it) }

    private fun humanize(name: String): String {
        val spaced = name.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
            .replace('-', ' ')
            .trim()
        return spaced.split(' ').filter { it.isNotBlank() }.joinToString(" ") { word ->
            word.replaceFirstChar { it.uppercase() }
        }.ifEmpty { name }
    }

    private fun kebab(name: String): String =
        name.replace(Regex("([a-z0-9])([A-Z])"), "$1-$2").replace('_', '-').lowercase()

    companion object {
        private const val MASK = "***CONFIGURED***"

        private val SECRET_NAME_REGEX = Regex(
            "(?i)(token|password|passwd|secret|apiKey|api[_-]?key|credential|privateKey)",
        )

        private val RESTART_PATHS = setOf(
            "serverguard.dashboard.apiToken",
            "serverguard.selfhost.statePath",
            "serverguard.selfhost.serverDirDefault",
            "serverguard.selfhost.paper.apiBaseUrl",
            "serverguard.selfhost.preferredVersion",
            "serverguard.selfhost.apiCacheSeconds",
            "serverguard.plugin.directory",
            "serverguard.report.dir",
            "serverguard.minecraft.agentJarPath",
        )

        private val RESTART_PREFIXES = listOf(
            "serverguard.selfhost.paper.",
            // WebhookService 通过 @Value 读取，修改后需重启生效
            "serverguard.webhook.",
        )

        private val GROUP_ORDER = listOf(
            "minecraft", "monitor", "alert", "ai", "backup", "schedule", "chatFilter",
            "security", "dashboard", "webhook", "report", "plugin", "selfhost", "announcement", "afk",
        )

        private val GROUP_TITLES = mapOf(
            "minecraft" to "Minecraft 服务端与 RCON",
            "monitor" to "监控阈值",
            "alert" to "告警与邮件",
            "ai" to "AI 与 ACP Hooks",
            "backup" to "备份",
            "schedule" to "计划任务",
            "chatFilter" to "聊天过滤",
            "security" to "安全防护",
            "dashboard" to "仪表盘与 Web 控制台",
            "webhook" to "Webhook",
            "report" to "报告",
            "plugin" to "插件系统",
            "selfhost" to "自托管与多实例",
            "announcement" to "公告",
            "afk" to "AFK 检测",
        )

        private val GROUP_DESCRIPTIONS = mapOf(
            "minecraft" to "服务端工作目录、Agent 注入、Java 参数与 RCON 连接配置",
            "monitor" to "TPS / CPU / 内存 / 连接数告警阈值",
            "alert" to "SMTP 邮件告警与频率限制",
            "ai" to "AI 分析开关、ACP Hooks 与自动处置策略",
            "security" to "全部安全防护、反作弊、网络与自愈模块配置",
            "dashboard" to "控制台标题、刷新间隔、API 令牌与 SSH 网关",
            "selfhost" to "Paper API、默认内存/端口、Java 自动托管与多实例默认值",
            "plugin" to "引擎插件目录与启停",
        )

        private val LEAF_LABELS = mapOf(
            "serverguard.minecraft.workingDir" to "服务端工作目录",
            "serverguard.minecraft.serverPort" to "服务器端口",
            "serverguard.minecraft.rcon.port" to "RCON 端口",
            "serverguard.minecraft.rcon.host" to "RCON 主机",
            "serverguard.minecraft.rcon.password" to "RCON 密码",
            "serverguard.minecraft.agentToken" to "Agent 认证令牌",
            "serverguard.dashboard.apiToken" to "API 访问令牌",
            "serverguard.selfhost.defaultMemoryMb" to "默认内存（MB）",
            "serverguard.selfhost.autoProvisionJava" to "自动下载托管 Java",
            "serverguard.selfhost.preferredVersion" to "推荐 Paper 版本",
            "serverguard.selfhost.paper.apiBaseUrl" to "PaperMC Fill API 地址",
        )

        private val ENV_ALIASES = mapOf(
            "serverguard.dashboard.apiToken" to listOf("SERVERGUARD_API_TOKEN"),
            "serverguard.minecraft.agentToken" to listOf("SERVERGUARD_AGENT_TOKEN"),
            "serverguard.minecraft.rcon.password" to listOf("RCON_PASSWORD"),
            "serverguard.minecraft.workingDir" to listOf("SERVERGUARD_WORKING_DIR"),
            "serverguard.minecraft.agentJarPath" to listOf("SERVERGUARD_AGENT_JAR_PATH"),
            "serverguard.selfhost.paper.apiBaseUrl" to listOf("SERVERGUARD_PAPER_API_BASE_URL"),
            "serverguard.selfhost.statePath" to listOf("SERVERGUARD_SELFHOST_STATE"),
            "serverguard.selfhost.serverDirDefault" to listOf("SERVERGUARD_SELFHOST_DIR"),
            "serverguard.selfhost.enabled" to listOf("SERVERGUARD_SELFHOST_ENABLED"),
            "serverguard.alert.email.password" to listOf("ALUER_ALERT_SMTP_PASSWORD"),
            "serverguard.alert.email.username" to listOf("ALUER_ALERT_SMTP_USERNAME"),
        )
    }
}

/** 复用 SelfHostedStateStore 的 POSIX 权限解析，避免重复实现。 */
private object SelfHostedPermissionHelper {
    fun parse(mode: String): Set<PosixFilePermission> =
        com.aluer.selfhost.SelfHostedStateStore.parsePermissions(mode) ?: emptySet()
}
