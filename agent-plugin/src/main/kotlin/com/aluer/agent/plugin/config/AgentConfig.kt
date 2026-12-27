package com.aluer.agent.plugin.config

import java.net.URI
import java.util.UUID

/**
 * Agent 插件配置模型与解析逻辑。
 *
 * 设计为纯 Kotlin 数据类，不依赖 Bukkit 的 FileConfiguration，原因有三：
 * 1. 配置解析规则（默认值、非法值回退、上下限归一化）是纯粹的领域逻辑，可独立单元测试；
 * 2. 便于在插件之外（例如运维工具或测试）复用同一套校验规则；
 * 3. 避免配置读取与 Bukkit API 耦合，降低不同服务端版本间的兼容风险。
 *
 * 解析函数遵循「容错回退」原则：任何缺失、空白、类型不符、越界的配置项都回退到安全默认值，
 * 绝不让一份写错的 config.yml 导致插件无法启动或产生错误连接行为（例如负的重连间隔）。
 *
 * @property serverUrl 引擎 WebSocket 地址（ws:// 或 wss://）
 * @property token 握手认证令牌，服务端未启用鉴权时为空串
 * @property agentId Agent 唯一标识；为空时解析阶段会生成 UUID 并由插件写回 config.yml
 * @property logOutbound 是否把发往引擎的消息摘要打印到服务端控制台
 * @property heartbeatSeconds 认证通过后的心跳发送间隔（秒）
 * @property reconnectMinSeconds 断线重连初始退避间隔（秒）
 * @property reconnectMaxSeconds 断线重连指数退避上限（秒）
 * @property queueCapacity 断线期间待发送消息队列容量，超出时丢弃最旧消息
 */
data class AgentConfig(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val token: String = "",
    val agentId: String = "",
    val logOutbound: Boolean = DEFAULT_LOG_OUTBOUND,
    val heartbeatSeconds: Int = DEFAULT_HEARTBEAT_SECONDS,
    val reconnectMinSeconds: Int = DEFAULT_RECONNECT_MIN_SECONDS,
    val reconnectMaxSeconds: Int = DEFAULT_RECONNECT_MAX_SECONDS,
    val queueCapacity: Int = DEFAULT_QUEUE_CAPACITY
) {

    /**
     * 返回一份已保证字段合法的配置副本。
     *
     * 主要供直接构造 AgentConfig 的调用方（尤其是测试代码）使用：即便构造时绕过了 [parse]，
     * 也能通过它把非法值归一化，保证 AgentClient 内部始终基于合法配置运行。
     */
    fun normalized(): AgentConfig = fromMap(
        mapOf(
            KEY_SERVER_URL to serverUrl,
            KEY_TOKEN to token,
            KEY_AGENT_ID to agentId,
            KEY_LOG_OUTBOUND to logOutbound,
            KEY_HEARTBEAT_SECONDS to heartbeatSeconds,
            KEY_RECONNECT_MIN_SECONDS to reconnectMinSeconds,
            KEY_RECONNECT_MAX_SECONDS to reconnectMaxSeconds,
            KEY_QUEUE_CAPACITY to queueCapacity
        ),
        // normalized() 不负责生成新的 agentId：传入 null 时空白 agentId 保持空白，由调用方决定是否补发 UUID
        generateAgentId = null
    )

    companion object {
        /** 协议 v2 默认连接路径；与引擎侧 `/agent/v2` 端点保持一致 */
        const val DEFAULT_SERVER_URL: String = "ws://localhost:8080/agent/v2"

        /** 默认在控制台回显发往引擎的消息摘要，便于运维观察 Agent 是否正常上报 */
        const val DEFAULT_LOG_OUTBOUND: Boolean = true

        /** 心跳间隔默认 15 秒：足够及时地反映存活状态，又不会产生明显带宽开销 */
        const val DEFAULT_HEARTBEAT_SECONDS: Int = 15

        /** 首次断线重连等待 5 秒，给引擎重启留出短暂窗口 */
        const val DEFAULT_RECONNECT_MIN_SECONDS: Int = 5

        /** 指数退避上限 60 秒，避免长期断线时持续冲击引擎或刷爆日志 */
        const val DEFAULT_RECONNECT_MAX_SECONDS: Int = 60

        /** 断线缓存队列默认 500 条，与旧版插件保持一致，限制内存占用 */
        const val DEFAULT_QUEUE_CAPACITY: Int = 500

        const val KEY_SERVER_URL: String = "server-url"
        const val KEY_TOKEN: String = "token"
        const val KEY_AGENT_ID: String = "agent-id"
        const val KEY_LOG_OUTBOUND: String = "log-outbound"
        const val KEY_HEARTBEAT_SECONDS: String = "heartbeat-seconds"
        const val KEY_RECONNECT_MIN_SECONDS: String = "reconnect-min-seconds"
        const val KEY_RECONNECT_MAX_SECONDS: String = "reconnect-max-seconds"
        const val KEY_QUEUE_CAPACITY: String = "queue-capacity"

        /**
         * 从键值对解析配置。
         *
         * 该入口直接对接 Bukkit 的 `FileConfiguration.getValues(false)` 或任意 Map，
         * 适合配置文件的平铺键结构。
         *
         * @param values 原始配置键值对
         * @param generateAgentId 当 agent-id 缺失或为空白时用于生成新标识的函数，默认生成随机 UUID
         */
        fun parse(
            values: Map<String, Any?>,
            generateAgentId: () -> String = { UUID.randomUUID().toString() }
        ): AgentConfig = fromMap(values, generateAgentId)

        /**
         * 从按键取值的函数解析配置，便于对接 Bukkit 的 FileConfiguration（避免先构建 Map）。
         */
        fun parseByGetter(
            getter: (String) -> Any?,
            generateAgentId: () -> String = { UUID.randomUUID().toString() }
        ): AgentConfig = fromMap(
            mapOf(
                KEY_SERVER_URL to getter(KEY_SERVER_URL),
                KEY_TOKEN to getter(KEY_TOKEN),
                KEY_AGENT_ID to getter(KEY_AGENT_ID),
                KEY_LOG_OUTBOUND to getter(KEY_LOG_OUTBOUND),
                KEY_HEARTBEAT_SECONDS to getter(KEY_HEARTBEAT_SECONDS),
                KEY_RECONNECT_MIN_SECONDS to getter(KEY_RECONNECT_MIN_SECONDS),
                KEY_RECONNECT_MAX_SECONDS to getter(KEY_RECONNECT_MAX_SECONDS),
                KEY_QUEUE_CAPACITY to getter(KEY_QUEUE_CAPACITY)
            ),
            generateAgentId
        )

        /**
         * 核心解析实现：逐项校验并回退默认值。
         */
        private fun fromMap(values: Map<String, Any?>, generateAgentId: (() -> String)?): AgentConfig {
            val serverUrl = parseServerUrl(values[KEY_SERVER_URL])
            val token = values[KEY_TOKEN]?.toString()?.trim().orEmpty()
            val agentId = parseAgentId(values[KEY_AGENT_ID], generateAgentId)
            val logOutbound = parseBoolean(values[KEY_LOG_OUTBOUND], DEFAULT_LOG_OUTBOUND)

            val heartbeatSeconds = parsePositiveInt(
                values[KEY_HEARTBEAT_SECONDS],
                DEFAULT_HEARTBEAT_SECONDS
            )
            val reconnectMinSeconds = parsePositiveInt(
                values[KEY_RECONNECT_MIN_SECONDS],
                DEFAULT_RECONNECT_MIN_SECONDS
            )
            var reconnectMaxSeconds = parsePositiveInt(
                values[KEY_RECONNECT_MAX_SECONDS],
                DEFAULT_RECONNECT_MAX_SECONDS
            )
            // 上限小于下限会让退避算法永远停在非法区间；此时把上限抬到下限，保证单调不减
            if (reconnectMaxSeconds < reconnectMinSeconds) {
                reconnectMaxSeconds = reconnectMinSeconds
            }
            val queueCapacity = parsePositiveInt(
                values[KEY_QUEUE_CAPACITY],
                DEFAULT_QUEUE_CAPACITY
            )

            return AgentConfig(
                serverUrl = serverUrl,
                token = token,
                agentId = agentId,
                logOutbound = logOutbound,
                heartbeatSeconds = heartbeatSeconds,
                reconnectMinSeconds = reconnectMinSeconds,
                reconnectMaxSeconds = reconnectMaxSeconds,
                queueCapacity = queueCapacity
            )
        }

        /**
         * 校验并归一化服务端地址。
         *
         * 仅接受 ws / wss 协议且包含主机名的 URI；任何非法值（拼写错误、http 协议、空串）
         * 都回退默认地址，避免 java.net.http 在连接阶段反复抛出难以理解的 URI 异常。
         */
        private fun parseServerUrl(raw: Any?): String {
            val candidate = raw?.toString()?.trim().orEmpty()
            if (candidate.isEmpty()) {
                return DEFAULT_SERVER_URL
            }
            val uri = runCatching { URI(candidate) }.getOrNull() ?: return DEFAULT_SERVER_URL
            val scheme = uri.scheme?.lowercase()
            if (scheme != "ws" && scheme != "wss") {
                return DEFAULT_SERVER_URL
            }
            if (uri.host.isNullOrBlank()) {
                return DEFAULT_SERVER_URL
            }
            return candidate
        }

        /**
         * 解析 agentId：空白时生成新标识，非空白时去除首尾空白。
         */
        private fun parseAgentId(raw: Any?, generateAgentId: (() -> String)?): String {
            val candidate = raw?.toString()?.trim().orEmpty()
            if (candidate.isNotEmpty()) {
                return candidate
            }
            // normalized() 场景下不允许生成新标识，空白保持空白
            val generator = generateAgentId ?: return ""
            val generated = generator().trim()
            // 注入的生成器返回空串属于调用方错误，仍兜底为随机 UUID，绝不允许空 agentId 上线
            return generated.ifEmpty { UUID.randomUUID().toString() }
        }

        /**
         * 解析布尔值：兼容真实的 Boolean 以及 YAML 中常见的 "true"/"false"/"1"/"0" 字符串。
         * 其余无法识别的值回退默认值，而不是静默当成 false。
         */
        private fun parseBoolean(raw: Any?, default: Boolean): Boolean {
            return when (raw) {
                is Boolean -> raw
                is Number -> when (raw.toInt()) {
                    1 -> true
                    0 -> false
                    else -> default
                }
                is String -> when (raw.trim().lowercase()) {
                    "true", "yes", "on", "1" -> true
                    "false", "no", "off", "0" -> false
                    else -> default
                }
                else -> default
            }
        }

        /**
         * 解析正整数：仅接受严格大于 0 的数值；0、负数、非数字字符串与超出 Int 范围的值
         * 均回退默认值，防止和 0/负数相关的调度异常（例如 scheduleAtFixedRate 周期为 0 抛异常）。
         */
        private fun parsePositiveInt(raw: Any?, default: Int): Int {
            val parsed: Int? = when (raw) {
                is Int -> raw
                is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
                is Short -> raw.toInt()
                is Byte -> raw.toInt()
                is Double -> if (raw.isFinite() && raw % 1.0 == 0.0 &&
                    raw >= Int.MIN_VALUE && raw <= Int.MAX_VALUE
                ) raw.toInt() else null
                is Float -> if (raw.isFinite() && raw % 1.0f == 0.0f &&
                    raw >= Int.MIN_VALUE && raw <= Int.MAX_VALUE
                ) raw.toInt() else null
                is Number -> runCatching { raw.toInt() }.getOrNull()
                is String -> raw.trim().toIntOrNull()
                else -> null
            }
            return if (parsed != null && parsed > 0) parsed else default
        }
    }
}
