package com.aluer.env

import com.aluer.protocol.env.EnvironmentProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 敏感信息脱敏器。
 *
 * WHY：Environment Manager 会处理 .env、MCP/ACP 环境变量、RCON 密码与引擎 Token 等敏感数据。
 * 只要这些值出现在日志、导出文件、错误信息或 UI 展示中，就可能造成凭据泄露。因此统一由本类
 * 提供四种形态的脱敏：
 * 1. [redactMap]：按 key 名与显式 secretRefs 脱敏键值表，并清除值中混入的已知密钥明文；
 * 2. [redactJson]：递归脱敏 JSON 字段，非法 JSON 时降级为文本脱敏，绝不原样返回；
 * 3. [redactText]：对 `KEY=VALUE`、`"key": "value"`、`key: value`、Bearer/Basic 头等常见
 *    文本格式进行脱敏，并替换文本中出现的已知密钥值；
 * 4. [redactProfile]：导出 Profile 时脱敏内联变量、MCP/ACP 环境变量及可能内嵌凭据的文本字段，
 *    同时保留 tokenRef/passwordRef/secretRefs 这类「引用名」——它们只是变量名，脱敏后仍需要
 *    告诉调用方去哪里取密钥，不属于明文。
 *
 * 敏感键名规则基于「分词」而不是简单子串匹配：
 * - 先把 camelCase / snake_case / kebab-case 拆成词元；
 * - TOKEN、SECRET、KEY、PASSWORD、PASSWD、PWD、CREDENTIAL、AUTH、BEARER、PASSPHRASE 等词元
 *   命中即视为敏感。这样 `API_TOKEN`、`clientSecret`、`db-password`、`accessKey` 都会被识别，
 *   而 `MONKEY`、`KEYBOARD` 这类普通单词不会被误伤；
 * - 带 REF/REFS 词元的键（如 `tokenRef`、`secretRefs`）视为引用而非密钥，不做脱敏。
 */
class SecretRedactor(private val mask: String = DEFAULT_MASK) {

    companion object {
        /** 默认替换掩码；不包含任何原始值信息，避免长度/前缀侧信道。 */
        const val DEFAULT_MASK: String = "***REDACTED***"

        /** 命中任意一个词元即视为敏感键名。 */
        private val SENSITIVE_TOKENS: Set<String> = setOf(
            "TOKEN",
            "SECRET",
            "PASSWORD",
            "PASSWD",
            "PWD",
            "KEY",
            "CREDENTIAL",
            "CREDENTIALS",
            "AUTH",
            "AUTHORIZATION",
            "BEARER",
            "PASSPHRASE",
            "APIKEY"
        )

        /** 表示「引用变量名」的后缀词元；这类键保存的是变量名，不是密钥明文。 */
        private val REFERENCE_TOKENS: Set<String> = setOf("REF", "REFS")

        /** JSON 字符串值字段 `"key": "value"`。 */
        private val JSON_QUOTED_VALUE = Regex("\"([^\"]+)\"(\\s*:\\s*)\"((?:[^\"\\\\]|\\\\.)*)\"")

        /** JSON 非字符串标量值字段 `"key": 123`。 */
        private val JSON_PRIMITIVE_VALUE = Regex("\"([^\"]+)\"(\\s*:\\s*)([^,}\\]\\s]+)")

        /** 环境变量/查询参数形式 `KEY=VALUE`，支持带引号且含空格的值。 */
        private val KEY_VALUE = Regex(
            "([A-Za-z_][A-Za-z0-9_.-]*)(\\s*=\\s*)" +
                "(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'|[^\\s#;,&]*)"
        )

        /** YAML 风格的 `key: value` 行（键不能以引号开头，避免与 JSON 重复处理）。 */
        private val YAML_PAIR = Regex("^(\\s*)([A-Za-z_][A-Za-z0-9_.-]*)(\\s*:\\s*)(.+)$")

        /** HTTP Authorization: Bearer 头中的令牌。 */
        private val BEARER_TOKEN = Regex("(?i)\\b(Bearer\\s+)([A-Za-z0-9._~+/=-]+)")

        /** HTTP Authorization: Basic 头中的 Base64 凭据。 */
        private val BASIC_TOKEN = Regex("(?i)\\b(Basic\\s+)([A-Za-z0-9+/=]+)")

        /**
         * 把键名拆分为大写词元。
         *
         * WHY：简单 `contains("KEY")` 会把 MONKEY/KEYBOARD 误判，而按分隔符与 camelCase 边界
         * 分词可以兼顾 `apiToken`、`API_TOKEN`、`api-token` 等常见命名风格。
         */
        fun tokenizeKey(key: String): List<String> {
            val tokens = mutableListOf<String>()
            val current = StringBuilder()
            fun flush() {
                if (current.isNotEmpty()) {
                    tokens.add(current.toString().uppercase())
                    current.clear()
                }
            }
            var previous: Char? = null
            for (ch in key) {
                if (!ch.isLetterOrDigit()) {
                    flush()
                    previous = null
                    continue
                }
                // 小写 -> 大写视为 camelCase 边界：apiToken => API + TOKEN。
                if (ch.isUpperCase() && previous != null && previous.isLowerCase()) {
                    flush()
                }
                current.append(ch)
                previous = ch
            }
            flush()
            return tokens
        }
    }

    /** 判断单个键名是否属于常见敏感键（如 API_TOKEN、db_password、accessKey）。 */
    fun isSensitiveKey(key: String): Boolean {
        val tokens = tokenizeKey(key)
        // 引用类键（tokenRef/secretRefs/passwordRef）保存变量名而非明文，不参与脱敏。
        if (tokens.any { it in REFERENCE_TOKENS }) return false
        return tokens.any { it in SENSITIVE_TOKENS }
    }

    /** 将字符串值中的已知密钥明文替换为掩码；供 Map/文本脱敏复用。 */
    fun redactKnownSecrets(text: String, secretValues: Collection<String>): String {
        val secrets = prepareSecrets(secretValues)
        return scrubSecrets(text, secrets)
    }

    /**
     * 脱敏键值表（环境变量、MCP env、ACP envVars 等）。
     *
     * WHY：除了按 key 判定敏感外，还被要求清除「值里混入的已知密钥明文」——例如某个普通
     * 变量 `DATABASE_URL=postgres://user:pass@host/db` 中包含了已声明的密钥值。双管齐下才能
     * 覆盖「密钥被拼进连接串」的场景。
     */
    fun redactMap(
        map: Map<String, String>,
        secretRefs: Collection<String> = emptyList(),
        secretValues: Collection<String> = emptyList()
    ): Map<String, String> {
        val refs = prepareRefs(secretRefs)
        val secrets = prepareSecrets(secretValues)
        val result = LinkedHashMap<String, String>(map.size)
        for ((key, value) in map) {
            result[key] = if (isSensitiveFor(key, refs)) mask else scrubSecrets(value, secrets)
        }
        return result
    }

    /**
     * 递归脱敏 [JsonElement]。
     *
     * WHY：敏感键对应的值可能不是字符串（如 token 数组或 credentials 对象），直接整体替换为
     * 掩码字符串可以保证任何结构都不会泄露原始内容。
     */
    fun redactJsonElement(
        element: JsonElement,
        secretRefs: Collection<String> = emptyList(),
        secretValues: Collection<String> = emptyList()
    ): JsonElement {
        val refs = prepareRefs(secretRefs)
        val secrets = prepareSecrets(secretValues)
        return redactElement(element, refs, secrets)
    }

    /**
     * 脱敏 JSON 文本。
     *
     * WHY：解析失败时不能原样返回（可能是格式损坏但包含密钥的日志片段），因此降级到
     * [redactText] 做保守脱敏，确保调用方拿到的任何输出都不含已知明文。
     */
    fun redactJson(
        json: String,
        secretRefs: Collection<String> = emptyList(),
        secretValues: Collection<String> = emptyList()
    ): String {
        return runCatching {
            val element = Json.parseToJsonElement(json)
            redactJsonElement(element, secretRefs, secretValues).toString()
        }.getOrElse {
            redactText(json, secretRefs, secretValues)
        }
    }

    /**
     * 脱敏自由文本（日志、异常消息、配置片段等）。
     *
     * WHY：实际日志里既有 `KEY=VALUE`，也有 JSON 行、YAML 片段、HTTP 头和命令参数
     * (`--token=xxx`)，单一正则无法覆盖，因此按「行」依次应用多种模式，最后再统一替换
     * 已知密钥明文，保证组合场景也不漏。
     */
    fun redactText(
        text: String,
        secretRefs: Collection<String> = emptyList(),
        secretValues: Collection<String> = emptyList()
    ): String {
        if (text.isEmpty()) return text
        val refs = prepareRefs(secretRefs)
        val secrets = prepareSecrets(secretValues)

        val lines = text.split("\n")
        val redactedLines = lines.joinToString("\n") { line ->
            val hasCr = line.endsWith("\r")
            val core = if (hasCr) line.dropLast(1) else line
            val processed = redactLine(core, refs)
            if (hasCr) "$processed\r" else processed
        }
        // 最后兜底清除散落在普通文本中的已知密钥值（如 "connecting with super-secret"）。
        return scrubSecrets(redactedLines, secrets)
    }

    /**
     * 生成脱敏后的 Profile 副本用于导出/展示。
     *
     * WHY：Profile 模型本身已经用 tokenRef/passwordRef 规避明文，但 `env.vars`、MCP `env`、
     * ACP `envVars` 以及描述/URL/启动参数仍可能手写进敏感值，必须在导出前统一清理。
     *
     * @param secretValues 已解析出的密钥明文（来自 ResolvedEnvironment），用于清除混入其他字段的明文
     */
    fun redactProfile(
        profile: EnvironmentProfile,
        secretValues: Collection<String> = emptyList()
    ): EnvironmentProfile {
        // 汇总所有被声明的密钥变量名：profile 显式 secretRefs 加上引擎令牌与 RCON 密码引用。
        val refs = buildList {
            addAll(profile.env.secretRefs)
            if (profile.engine.tokenRef.isNotBlank()) add(profile.engine.tokenRef)
            if (profile.minecraft.rcon.passwordRef.isNotBlank()) add(profile.minecraft.rcon.passwordRef)
        }.distinct()
        val knownSecrets = secretValues.toList()

        fun redactEnvMap(map: Map<String, String>): Map<String, String> =
            redactMap(map, refs, knownSecrets)

        // 文本字段统一走 redactText：既能清除已知密钥值，也能处理 URL 查询参数（?token=xxx）。
        fun redactField(value: String): String =
            if (value.isEmpty()) value else redactText(value, refs, knownSecrets)

        return profile.copy(
            description = redactField(profile.description),
            engine = profile.engine.copy(
                baseUrl = redactField(profile.engine.baseUrl),
                // tokenRef 是变量名引用，保留它才能让使用者知道从哪个环境变量取令牌。
                tokenRef = profile.engine.tokenRef
            ),
            env = profile.env.copy(
                // secretRefs 本身是变量名列表而非值，不需要脱敏。
                vars = redactEnvMap(profile.env.vars)
            ),
            mcpServers = profile.mcpServers.map { server ->
                server.copy(
                    command = redactField(server.command),
                    args = server.args.map { redactField(it) },
                    env = redactEnvMap(server.env),
                    url = redactField(server.url)
                )
            },
            acpAgents = profile.acpAgents.map { agent ->
                agent.copy(
                    command = redactField(agent.command),
                    args = agent.args.map { redactField(it) },
                    cwd = redactField(agent.cwd),
                    envVars = redactEnvMap(agent.envVars)
                )
            },
            minecraft = profile.minecraft.copy(
                // passwordRef 同样是变量名引用，原样保留。
                rcon = profile.minecraft.rcon.copy(passwordRef = profile.minecraft.rcon.passwordRef)
            )
        )
    }

    /**
     * 判断值是否为本脱敏器生成的掩码。
     *
     * WHY：管理端读取的是脱敏后的 Profile，编辑保存时会把掩码原样回传；保存前必须能识别
     * 这类占位，才能用磁盘上的真实值替换回去，避免密钥被 `***REDACTED***` 覆盖。
     */
    fun isRedactionMask(value: String): Boolean = value.trim() == mask

    /**
     * 合并「客户端回传的（可能已脱敏）Profile」与磁盘已有 Profile。
     *
     * 合并规则：
     * 1. `env.vars`、MCP `env`、ACP `envVars` 中值等于掩码且旧值存在时沿用旧值；
     *    空字符串仍表示显式清空，键缺失仍表示删除。
     * 2. 文本字段（description、engine.baseUrl、MCP/ACP command/args/url/cwd）若含掩码，
     *    且旧值存在且不含掩码，则整字段沿用旧值——掩码无法还原明文，保守保留旧值。
     * 3. MCP 服务器按 name 匹配、ACP Agent 按 id 匹配；新增项原样保留。
     *
     * @param existing 磁盘上已有的 Profile；不存在时原样返回 [incoming]
     */
    fun mergeRedactedProfile(
        incoming: EnvironmentProfile,
        existing: EnvironmentProfile?
    ): EnvironmentProfile {
        if (existing == null) return incoming

        fun mergeMap(incomingMap: Map<String, String>, existingMap: Map<String, String>): Map<String, String> {
            if (incomingMap.isEmpty()) return incomingMap
            val result = LinkedHashMap<String, String>(incomingMap.size)
            for ((key, value) in incomingMap) {
                result[key] = if (isRedactionMask(value) && existingMap.containsKey(key)) {
                    existingMap.getValue(key)
                } else {
                    value
                }
            }
            return result
        }

        fun mergeText(incomingValue: String, existingValue: String): String {
            if (incomingValue.isEmpty() || !incomingValue.contains(mask)) return incomingValue
            return if (existingValue.isNotEmpty() && !existingValue.contains(mask)) existingValue else incomingValue
        }

        fun mergeArgs(incomingArgs: List<String>, existingArgs: List<String>): List<String> {
            if (incomingArgs.none { it.contains(mask) }) return incomingArgs
            if (existingArgs.isNotEmpty() && existingArgs.none { it.contains(mask) }) return existingArgs
            return if (existingArgs.size == incomingArgs.size) {
                incomingArgs.mapIndexed { index, value -> mergeText(value, existingArgs[index]) }
            } else {
                incomingArgs
            }
        }

        val existingMcpByName = existing.mcpServers.associateBy { it.name }
        val existingAgentById = existing.acpAgents.associateBy { it.id }

        return incoming.copy(
            description = mergeText(incoming.description, existing.description),
            engine = incoming.engine.copy(
                baseUrl = mergeText(incoming.engine.baseUrl, existing.engine.baseUrl)
            ),
            env = incoming.env.copy(
                vars = mergeMap(incoming.env.vars, existing.env.vars)
            ),
            mcpServers = incoming.mcpServers.mapIndexed { index, server ->
                val old = if (server.name.isNotBlank()) {
                    existingMcpByName[server.name]
                } else if (existing.mcpServers.size == incoming.mcpServers.size) {
                    existing.mcpServers.getOrNull(index)
                } else {
                    null
                }
                if (old == null) {
                    server
                } else {
                    server.copy(
                        command = mergeText(server.command, old.command),
                        args = mergeArgs(server.args, old.args),
                        env = mergeMap(server.env, old.env),
                        url = mergeText(server.url, old.url)
                    )
                }
            },
            acpAgents = incoming.acpAgents.mapIndexed { index, agent ->
                val old = if (agent.id.isNotBlank()) {
                    existingAgentById[agent.id]
                } else if (existing.acpAgents.size == incoming.acpAgents.size) {
                    existing.acpAgents.getOrNull(index)
                } else {
                    null
                }
                if (old == null) {
                    agent
                } else {
                    agent.copy(
                        command = mergeText(agent.command, old.command),
                        args = mergeArgs(agent.args, old.args),
                        cwd = mergeText(agent.cwd, old.cwd),
                        envVars = mergeMap(agent.envVars, old.envVars)
                    )
                }
            }
        )
    }

    /** 单行文本脱敏：JSON 键值 -> 环境变量赋值 -> YAML 键值 -> HTTP 认证头。 */
    private fun redactLine(line: String, refs: Set<String>): String {
        if (line.isEmpty()) return line

        // 1) JSON 字符串值："apiToken": "abc" -> "apiToken": "***REDACTED***"
        var result = JSON_QUOTED_VALUE.replace(line) { match ->
            val key = match.groupValues[1]
            if (!isSensitiveFor(key, refs)) {
                match.value
            } else {
                "\"$key\"${match.groupValues[2]}\"$mask\""
            }
        }

        // 2) JSON 标量值："apiToken": 12345 -> "apiToken": "***REDACTED***"
        //    跳过已被上一步替换为带引号掩码的片段，避免破坏引号结构。
        result = JSON_PRIMITIVE_VALUE.replace(result) { match ->
            val key = match.groupValues[1]
            val rawValue = match.groupValues[3]
            if (!isSensitiveFor(key, refs) || rawValue.startsWith("\"")) {
                match.value
            } else {
                "\"$key\"${match.groupValues[2]}\"$mask\""
            }
        }

        // 3) KEY=VALUE / --key=value / 查询参数 token=xxx
        result = KEY_VALUE.replace(result) { match ->
            val key = match.groupValues[1]
            val separator = match.groupValues[2]
            val value = match.groupValues[3]
            if (!isSensitiveFor(key, refs)) {
                match.value
            } else {
                // 原始值带引号时保留引号，使脱敏后的配置仍保持原有结构。
                val maskedValue = when {
                    value.length >= 2 && value.first() == '"' && value.last() == '"' -> "\"$mask\""
                    value.length >= 2 && value.first() == '\'' && value.last() == '\'' -> "'$mask'"
                    else -> mask
                }
                "$key$separator$maskedValue"
            }
        }

        // 4) YAML 行：apiToken: abc -> apiToken: ***REDACTED***
        result = YAML_PAIR.matchEntire(result)?.let { match ->
            val indent = match.groupValues[1]
            val key = match.groupValues[2]
            val separator = match.groupValues[3]
            if (isSensitiveFor(key, refs)) "$indent$key$separator$mask" else result
        } ?: result

        // 5) Authorization 头中的 Bearer / Basic 凭据
        result = BEARER_TOKEN.replace(result) { match -> match.groupValues[1] + mask }
        result = BASIC_TOKEN.replace(result) { match -> match.groupValues[1] + mask }

        return result
    }

    /** 递归处理 JsonElement；敏感键整体替换为掩码，字符串值则清除混入的已知密钥。 */
    private fun redactElement(
        element: JsonElement,
        refs: Set<String>,
        secrets: List<String>
    ): JsonElement = when (element) {
        is JsonObject -> {
            val result = LinkedHashMap<String, JsonElement>(element.size)
            for ((key, value) in element) {
                result[key] = if (isSensitiveFor(key, refs) && value !is JsonNull) {
                    JsonPrimitive(mask)
                } else {
                    redactElement(value, refs, secrets)
                }
            }
            JsonObject(result)
        }
        is JsonArray -> JsonArray(element.map { redactElement(it, refs, secrets) })
        is JsonPrimitive -> if (element.isString) {
            JsonPrimitive(scrubSecrets(element.content, secrets))
        } else {
            element
        }
        JsonNull -> JsonNull
    }

    /** 统一判断键名是否敏感：显式 secretRefs 匹配（忽略大小写/空白）或常见敏感词元命中。 */
    private fun isSensitiveFor(key: String, refs: Set<String>): Boolean =
        key.trim().uppercase() in refs || isSensitiveKey(key)

    /** 规范化引用名集合，避免调用方传入带空白或大小写混杂导致漏匹配。 */
    private fun prepareRefs(secretRefs: Collection<String>): Set<String> =
        secretRefs.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    /** 规范化密钥明文列表：去空、去重、按长度降序，防止短值先替换破坏长值匹配。 */
    private fun prepareSecrets(secretValues: Collection<String>): List<String> =
        secretValues.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }

    /** 将文本中所有已知密钥明文替换为掩码。 */
    private fun scrubSecrets(text: String, secrets: List<String>): String {
        var result = text
        for (secret in secrets) {
            if (result.contains(secret)) {
                result = result.replace(secret, mask)
            }
        }
        return result
    }
}
