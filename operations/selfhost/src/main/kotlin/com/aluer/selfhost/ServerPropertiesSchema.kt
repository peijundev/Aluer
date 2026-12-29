package com.aluer.selfhost

import com.aluer.protocol.server.ServerConfigEntryDto
import java.util.Locale

/**
 * Minecraft `server.properties` 可编辑字段元数据与校验规则。
 *
 * - 覆盖常用服务器配置（MOTD/正版验证/白名单/难度/世界/网络等），并提供中文标签、分组与取值范围；
 * - 文件中出现的其他未知键保留为“其他属性”可编辑；
 * - 由 Aluer 实例管理维护的端口与 RCON 密钥字段禁止通过该接口修改，避免与实例状态脱节或泄露密钥。
 */
object ServerPropertiesSchema {
    /** 由 Aluer 实例管理维护或敏感的键：不返回明文、不允许通过通用配置修改。 */
    val PROTECTED_KEYS: Set<String> = setOf(
        "server-port",
        "enable-rcon",
        "rcon.port",
        "rcon.password",
        "rcon.host",
    )

    private val CUSTOM_KEY_REGEX = Regex("^[A-Za-z0-9_.-]{1,128}$")

    /**
     * @param defaultValue 文件缺失该键时 Minecraft 的默认值（用于表单展示）
     */
    data class Field(
        val key: String,
        val type: String,
        val label: String,
        val description: String,
        val group: String,
        val defaultValue: String,
        val options: List<String> = emptyList(),
        val minValue: Int? = null,
        val maxValue: Int? = null,
    )

    val groupTitles: Map<String, String> = linkedMapOf(
        "basic" to "基础设置",
        "world" to "世界与玩法",
        "network" to "网络与安全",
        "custom" to "其他属性",
    )

    val fields: List<Field> = listOf(
        // ─── 基础设置 ─────────────────────────────────
        Field(
            key = "motd",
            type = "string",
            label = "服务器 MOTD（简介 / banner）",
            description = "服务器列表与客户端显示的描述，支持多行文本（写入时以 \\n 转义）",
            group = "basic",
            defaultValue = "A Minecraft Server",
        ),
        Field("online-mode", "boolean", "正版验证", "true=仅允许正版账号进入；false=允许离线/盗版客户端连接", "basic", "true"),
        Field("max-players", "int", "最大玩家数", "服务器允许同时在线的最大玩家数量", "basic", "20", minValue = 1, maxValue = 10000),
        Field("white-list", "boolean", "启用白名单", "仅允许白名单中的玩家进入服务器", "basic", "false"),
        Field("enforce-whitelist", "boolean", "强制白名单", "启用后即使 OP 不在白名单中也会被踢出", "basic", "false"),
        Field("difficulty", "enum", "游戏难度", "peaceful / easy / normal / hard", "basic", "easy", options = listOf("peaceful", "easy", "normal", "hard")),
        Field("gamemode", "enum", "默认游戏模式", "新玩家默认游戏模式", "basic", "survival", options = listOf("survival", "creative", "adventure", "spectator")),
        Field("force-gamemode", "boolean", "强制游戏模式", "玩家每次加入时强制设回默认游戏模式", "basic", "false"),
        Field("hardcore", "boolean", "极限模式", "开启后玩家死亡将被永久封禁（旁观模式）", "basic", "false"),
        Field("pvp", "boolean", "允许 PvP", "是否允许玩家之间互相伤害", "basic", "true"),
        Field("allow-flight", "boolean", "允许飞行", "允许使用飞行类模组/插件（false 时可能踢出飞行玩家）", "basic", "false"),
        Field("allow-nether", "boolean", "允许下界", "是否允许进入下界维度", "basic", "true"),
        Field("enable-status", "boolean", "响应服务器列表查询", "关闭后服务器列表不显示在线状态/MOTD/图标", "basic", "true"),
        Field("hide-online-players", "boolean", "隐藏在线玩家列表", "服务器列表不返回在线玩家名单", "basic", "false"),
        Field("enable-command-block", "boolean", "启用命令方块", "是否允许命令方块执行命令", "basic", "false"),

        // ─── 世界与玩法 ───────────────────────────────
        Field("level-name", "string", "世界存档名称", "服务端目录下的世界文件夹名（world）", "world", "world"),
        Field("level-seed", "string", "世界种子", "留空为随机种子；仅生成新世界时生效", "world", ""),
        Field("level-type", "string", "世界类型", "如 minecraft:normal / flat / large_biomes / amplified", "world", "minecraft:normal"),
        Field("view-distance", "int", "视距（区块）", "服务器向玩家发送的区块视距（3-32）", "world", "10", minValue = 3, maxValue = 32),
        Field("simulation-distance", "int", "模拟距离（区块）", "实体与方块刻模拟距离（3-32）", "world", "10", minValue = 3, maxValue = 32),
        Field("spawn-protection", "int", "出生点保护半径", "出生点保护范围（格，0 为关闭）", "world", "16", minValue = 0, maxValue = 10000),
        Field("max-world-size", "int", "世界边界最大范围", "世界边界半径上限（0-29999984）", "world", "29999984", minValue = 0, maxValue = 29999984),
        Field("spawn-monsters", "boolean", "生成怪物", "是否自然生成敌对生物", "world", "true"),
        Field("spawn-animals", "boolean", "生成动物", "是否自然生成被动生物", "world", "true"),
        Field("spawn-npcs", "boolean", "生成村民", "是否生成 NPC/村民", "world", "true"),
        Field("generate-structures", "boolean", "生成结构", "是否生成村庄、遗迹等结构", "world", "true"),
        Field("player-idle-timeout", "int", "挂机超时（分钟）", "玩家空闲超过该分钟数将被踢出；0 表示关闭", "world", "0", minValue = 0, maxValue = 10000),

        // ─── 网络与安全 ───────────────────────────────
        Field("network-compression-threshold", "int", "网络压缩阈值（字节）", "超过该大小的数据包启用压缩；-1 关闭，0 全部压缩", "network", "256", minValue = -1, maxValue = 65535),
        Field("rate-limit", "int", "数据包速率限制", "单玩家每秒最大数据包数；0 不限制", "network", "0", minValue = 0, maxValue = 10000),
        Field("enforce-secure-profile", "boolean", "强制安全聊天签名", "要求玩家使用 Mojang 公钥签名聊天消息", "network", "true"),
        Field("prevent-proxy-connections", "boolean", "阻止代理连接", "拒绝通过代理/VPN 的玩家连接（在线模式）", "network", "false"),
        Field("use-native-transport", "boolean", "使用原生网络传输", "Linux 下启用 epoll 原生传输优化", "network", "true"),
        Field("require-resource-pack", "boolean", "强制资源包", "玩家必须接受资源包才能进入服务器", "network", "false"),
        Field("resource-pack", "string", "资源包下载地址", "资源包 URL（留空为不启用）", "network", ""),
        Field("resource-pack-prompt", "string", "资源包提示文本", "请求资源包时显示的提示（可留空）", "network", ""),
    )

    private val fieldsByKey: Map<String, Field> = fields.associateBy { it.key }

    /** 生成可编辑字段列表：已知字段按 schema 顺序，未知键归入 custom 分组。 */
    fun entries(properties: Map<String, String>): List<ServerConfigEntryDto> {
        val result = ArrayList<ServerConfigEntryDto>()
        for (field in fields) {
            result.add(
                ServerConfigEntryDto(
                    key = field.key,
                    value = properties[field.key] ?: field.defaultValue,
                    type = field.type,
                    label = field.label,
                    description = field.description,
                    group = field.group,
                    groupTitle = groupTitles[field.group].orEmpty(),
                    options = field.options,
                    minValue = field.minValue,
                    maxValue = field.maxValue,
                    restartRequired = true,
                ),
            )
        }
        val knownKeys = fieldsByKey.keys
        for ((key, value) in properties) {
            if (key in knownKeys || key in PROTECTED_KEYS) continue
            result.add(
                ServerConfigEntryDto(
                    key = key,
                    value = value,
                    type = "string",
                    label = key,
                    description = "server.properties 中的其他自定义属性",
                    group = "custom",
                    groupTitle = groupTitles["custom"].orEmpty(),
                    restartRequired = true,
                ),
            )
        }
        return result
    }

    /**
     * 校验并规范化要写入的单个属性。
     *
     * @throws SetupValidationException 非法键、受保护键、类型/范围/枚举不合法或文本过长
     */
    fun normalizeProperty(key: String, rawValue: String): String {
        val normalizedKey = key.trim()
        if (normalizedKey.isEmpty()) throw SetupValidationException("配置键不能为空")
        if (normalizedKey in PROTECTED_KEYS) {
            throw SetupValidationException("$normalizedKey 由 Aluer 实例管理维护，请使用实例编辑修改端口，RCON 密钥不允许修改")
        }
        val field = fieldsByKey[normalizedKey]
        if (field == null) {
            if (!CUSTOM_KEY_REGEX.matches(normalizedKey)) {
                throw SetupValidationException("非法配置键: $normalizedKey（仅允许字母、数字、下划线、点与短横线）")
            }
            if (rawValue.contains('\u0000')) throw SetupValidationException("$normalizedKey 不能包含 NUL 字符")
            if (rawValue.length > 2048) throw SetupValidationException("$normalizedKey 值过长（最多 2048 字符）")
            return rawValue
        }
        return when (field.type) {
            "boolean" -> when (rawValue.trim().lowercase(Locale.ROOT)) {
                "true", "1", "yes", "on" -> "true"
                "false", "0", "no", "off" -> "false"
                else -> throw SetupValidationException("$normalizedKey 必须为 true/false")
            }
            "int" -> {
                val number = rawValue.trim().toIntOrNull()
                    ?: throw SetupValidationException("$normalizedKey 必须为整数")
                val min = field.minValue
                val max = field.maxValue
                if ((min != null && number < min) || (max != null && number > max)) {
                    throw SetupValidationException("$normalizedKey 超出允许范围（${min ?: "-"}..${max ?: "-"}）: $number")
                }
                number.toString()
            }
            "enum" -> {
                val value = rawValue.trim().lowercase(Locale.ROOT)
                if (value !in field.options) {
                    throw SetupValidationException("$normalizedKey 不支持的值: $rawValue（可选: ${field.options.joinToString(" / ")}）")
                }
                value
            }
            "string" -> {
                if (rawValue.contains('\u0000')) throw SetupValidationException("$normalizedKey 不能包含 NUL 字符")
                val maxLength = if (normalizedKey == "motd") 1024 else 2048
                if (rawValue.length > maxLength) {
                    throw SetupValidationException("$normalizedKey 值过长（最多 $maxLength 字符）")
                }
                if (normalizedKey == "motd") {
                    rawValue.replace("\r\n", "\n").replace('\r', '\n')
                } else {
                    if (rawValue.contains('\n') || rawValue.contains('\r')) {
                        throw SetupValidationException("$normalizedKey 不能包含换行")
                    }
                    rawValue
                }
            }
            else -> rawValue
        }
    }
}
