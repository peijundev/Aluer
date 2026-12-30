package com.aluer.protocol.env

import kotlinx.serialization.Serializable

/**
 * Environment Profile 数据模型。
 *
 * WHY：Aluer ServerUtility 的 M3 阶段把「引擎地址、工作区、环境变量、MCP 服务器、ACP Agent、
 * Minecraft 服务端、Hook 与 UI 偏好」收敛为一份可序列化、可版本化、可在引擎与桌面端之间共享的
 * 环境档案。所有模型字段都给出合理默认值，使得：
 * 1. 配置文件可以只写关心的一部分字段，其余沿用默认值（降低手写出错概率）；
 * 2. 协议向前演进时新增字段不会破坏旧配置文件；
 * 3. 敏感信息只允许保存「变量名引用」（tokenRef / passwordRef / secretRefs），
 *    真正的明文只能来自进程环境或 .env 文件，避免 Profile 落盘时泄露凭据。
 *
 * 字段命名与 JSON/YAML 键名保持一致（camelCase），便于运营人员直接编辑 YAML。
 */
@Serializable
data class EnvironmentProfile(
    /** Profile 唯一标识；用户级存储用它作为文件名 `<Aluer目录>/data/envs/<id>.yaml`，必须为安全 slug。 */
    val id: String = "",
    /** 人类可读名称，仅用于展示，不参与路径计算。 */
    val name: String = "",
    /** 说明文本，用于在 UI 中解释该 Profile 的用途。 */
    val description: String = "",
    /** Profile 结构版本号；便于后续做迁移，当前默认 "1.0"。 */
    val version: String = "1.0",
    /** 引擎连接与认证配置。 */
    val engine: EngineConfig = EngineConfig(),
    /** 工作区路径与规则文件配置。 */
    val workspaces: WorkspaceConfig = WorkspaceConfig(),
    /** 环境变量来源（dotenv 文件、内联变量、敏感变量名列表）。 */
    val env: EnvConfig = EnvConfig(),
    /** 需要暴露给 ACP 会话的 MCP 服务器列表。 */
    val mcpServers: List<McpServerConfig> = emptyList(),
    /** 需要管理的 ACP Agent 列表。 */
    val acpAgents: List<AcpAgentConfig> = emptyList(),
    /** Minecraft 服务端扫描与连接配置。 */
    val minecraft: MinecraftConfig = MinecraftConfig(),
    /** Hook 绑定列表，将生命周期钩子点绑定到指定 ACP Agent。 */
    val hooks: List<HookBinding> = emptyList(),
    /** 桌面端 UI 偏好。 */
    val ui: UiConfig = UiConfig()
)

/**
 * 引擎认证方式。
 *
 * WHY：显式枚举而不是自由字符串，避免不同客户端对 "token"/"bearer" 等写法理解不一致；
 * 序列化时会按常量名输出（如 `API_KEY`），YAML/JSON 均稳定。
 */
@Serializable
enum class EngineAuthMode {
    /** 不携带认证信息，适用于仅监听本机的开发环境。 */
    NONE,
    /** 通过自定义请求头或握手字段传递令牌。 */
    TOKEN,
    /** 通过 API Key 方式认证。 */
    API_KEY,
    /** 通过 `Authorization: Bearer <token>` 认证。 */
    BEARER
}

/**
 * 引擎连接配置。
 *
 * WHY：只保存 tokenRef（环境变量名）而不保存明文，是因为 Profile 会写入用户目录、项目目录甚至
 * 被导出分享；把明文排除在模型之外可以从数据结构层面杜绝误写盘。
 */
@Serializable
data class EngineConfig(
    /** 引擎 HTTP/WebSocket 基地址，默认指向本机 8080 端口。 */
    val baseUrl: String = "http://127.0.0.1:8080",
    /** 认证方式。 */
    val authMode: EngineAuthMode = EngineAuthMode.NONE,
    /** 令牌所在环境变量的名称（而非令牌本身），例如 `ALUER_ENGINE_TOKEN`。 */
    val tokenRef: String = "",
    /** 请求超时时间（秒），必须为正数；默认 30 秒覆盖常规控制面调用。 */
    val timeoutSeconds: Int = 30
)

/**
 * 工作区配置。
 *
 * WHY：ACP 协议 session/new 需要 cwd、附加目录与规则文件；readOnlyPaths 用于提示下游把某些
 * 路径视为只读（例如日志目录、备份目录），防止 Agent 误写入。
 */
@Serializable
data class WorkspaceConfig(
    /** 工作区根目录，必须为绝对路径且指向存在的目录。 */
    val cwd: String = "",
    /** 额外允许访问的目录列表，同样要求绝对路径且存在。 */
    val additionalDirectories: List<String> = emptyList(),
    /** 需要作为会话指令收集的规则文件，相对 cwd 解析；默认关注 Claude 与通用 Agent 规则文件。 */
    val ruleFiles: List<String> = listOf("CLAUDE.md", "AGENTS.md"),
    /** 只读路径列表，仅做校验与上下文传递，不在环境载入阶段改动文件系统。 */
    val readOnlyPaths: List<String> = emptyList()
)

/**
 * 环境变量来源配置。
 *
 * WHY：secretRefs 显式声明哪些变量属于密钥，使脱敏逻辑不依赖猜测；同时脱敏器仍会叠加常见敏感
 * 键名规则作为兜底，避免漏配时把密钥打进日志。
 */
@Serializable
data class EnvConfig(
    /** dotenv 文件路径列表，按顺序加载（后者覆盖前者）；相对路径基于工作区 cwd 解析。 */
    val dotenvFiles: List<String> = emptyList(),
    /** Profile 内联变量，优先级高于 dotenv 文件与进程环境。 */
    val vars: Map<String, String> = emptyMap(),
    /** 需要脱敏的环境变量名列表（变量名，不是值）。 */
    val secretRefs: List<String> = emptyList()
)

/** MCP 服务器传输方式。 */
@Serializable
enum class McpTransport {
    /** 通过子进程标准输入输出通信。 */
    STDIO,
    /** 通过 Server-Sent Events 通信。 */
    SSE,
    /** 通过普通 HTTP 请求通信。 */
    HTTP
}

/**
 * MCP 服务器配置。
 *
 * WHY：STDIO 与 SSE/HTTP 所需字段不同，因此用统一 DTO 加默认值表示，校验阶段再按 transport
 * 检查 command/url 是否齐全，避免使用多态序列化给 YAML 手写配置带来复杂度。
 */
@Serializable
data class McpServerConfig(
    /** MCP 服务器唯一名称。 */
    val name: String = "",
    /** 传输方式，默认 STDIO（最常用）。 */
    val transport: McpTransport = McpTransport.STDIO,
    /** STDIO 模式下要启动的可执行文件。 */
    val command: String = "",
    /** STDIO 模式下传给可执行文件的参数列表。 */
    val args: List<String> = emptyList(),
    /** 传给 MCP 子进程的环境变量；敏感值在导出时应被脱敏。 */
    val env: Map<String, String> = emptyMap(),
    /** SSE/HTTP 模式下的服务地址。 */
    val url: String = "",
    /** 是否启用；禁用后不会进入 ACP session/new 上下文。 */
    val enabled: Boolean = true
)

/** ACP Agent 适配器预设，用于区分常见 CLI Agent 与自定义适配器。 */
@Serializable
enum class AcpAdapterPreset {
    /** Claude Code 适配器预设，未显式指定 command 时默认使用 `claude`。 */
    CLAUDE_CODE,
    /** Codex 适配器预设，未显式指定 command 时默认使用 `codex`。 */
    CODEX,
    /** 自定义适配器，必须显式提供 command。 */
    CUSTOM
}

/** ACP Agent 权限模式，越靠后权限越大，默认只读最安全。 */
@Serializable
enum class AcpPermissionMode {
    /** 只读：禁止写工作区。 */
    READ_ONLY,
    /** 允许写工作区，禁止超出工作区。 */
    WORKSPACE_WRITE,
    /** 完全访问：不做路径限制，需用户明确选择。 */
    FULL_ACCESS
}

/**
 * ACP Agent 配置。
 *
 * WHY：一个 Profile 可同时管理多个 Agent（例如只读审查 Agent 与可写修复 Agent）。
 * permissionMode 默认 READ_ONLY，保证未显式授权时不会误改文件。
 */
@Serializable
data class AcpAgentConfig(
    /** Agent 唯一标识，Hook 通过该 id 绑定。 */
    val id: String = "",
    /** 展示名称。 */
    val name: String = "",
    /** 适配器预设。 */
    val adapterPreset: AcpAdapterPreset = AcpAdapterPreset.CUSTOM,
    /** 启动命令；预设模式留空时由 [effectiveCommand] 回退到预设默认命令。 */
    val command: String = "",
    /** 启动参数列表。 */
    val args: List<String> = emptyList(),
    /** Agent 工作目录；留空时由调用方使用工作区 cwd。 */
    val cwd: String = "",
    /** 传给 Agent 进程的环境变量。 */
    val envVars: Map<String, String> = emptyMap(),
    /** Profile 载入后是否自动启动该 Agent。 */
    val autoStart: Boolean = false,
    /** 权限模式，默认只读。 */
    val permissionMode: AcpPermissionMode = AcpPermissionMode.READ_ONLY
) {
    /**
     * 返回实际用于启动的 command。
     *
     * WHY：CLAUDE_CODE/CODEX 预设本身已经约定好 CLI 可执行文件名，允许用户省略 command；
     * CUSTOM 没有约定，必须显式配置，否则返回空串交由校验器报错。
     */
    fun effectiveCommand(): String = command.trim().ifEmpty {
        when (adapterPreset) {
            AcpAdapterPreset.CLAUDE_CODE -> "claude"
            AcpAdapterPreset.CODEX -> "codex"
            AcpAdapterPreset.CUSTOM -> ""
        }
    }
}

/**
 * RCON 连接配置。
 *
 * WHY：passwordRef 只保存环境变量名，真正的 RCON 密码不应写入 Profile；扫描 server.properties
 * 时也只记录「是否已配置密码」而不保存明文。
 */
@Serializable
data class RconConfig(
    /** RCON 主机地址，默认本机。 */
    val host: String = "127.0.0.1",
    /** RCON 端口，默认 25575。 */
    val port: Int = 25575,
    /** RCON 密码对应的环境变量名。 */
    val passwordRef: String = ""
)

/**
 * Minecraft 服务端配置。
 *
 * WHY：所有路径既支持相对 serverDir 的写法（常见部署结构），也支持绝对路径（多磁盘部署）；
 * 扫描器只读不写，确保载入 Profile 不会改变服务端目录状态。
 */
@Serializable
data class MinecraftConfig(
    /** Minecraft 服务端根目录，必须为绝对路径。 */
    val serverDir: String = "",
    /** 服务端主 JAR 文件名（相对 serverDir 或绝对路径）；不存在时由扫描器按候选规则自动挑选。 */
    val jarFile: String = "server.jar",
    /** 服务端进程名（用于后续进程探测，当前仅保留在 Profile 中）。 */
    val processName: String = "java",
    /** 插件目录，默认相对 serverDir 的 `plugins`。 */
    val pluginsDir: String = "plugins",
    /** 最新日志路径，默认相对 serverDir 的 `logs/latest.log`；不存在时会回退扫描 logs 目录最新 .log。 */
    val logPath: String = "logs/latest.log",
    /** 世界目录名列表，默认包含主世界、下界与末地。 */
    val worldDirs: List<String> = listOf("world", "world_nether", "world_the_end"),
    /** 服务端监听端口，server.properties 未声明时作为兜底。 */
    val port: Int = 25565,
    /** RCON 配置。 */
    val rcon: RconConfig = RconConfig()
)

/**
 * Hook 绑定，把某个 Hook 点绑定到指定 ACP Agent。
 *
 * WHY：hookPoint 使用字符串而非封闭枚举，便于后续引擎新增生命周期点而不需要同步升级协议版本；
 * 校验阶段会检查非空与引用完整性。
 */
@Serializable
data class HookBinding(
    /** Hook 绑定唯一标识。 */
    val id: String = "",
    /** 生命周期钩子点名称，例如 SESSION_START / TOOL_CALL。 */
    val hookPoint: String = "",
    /** 要触发的 ACP Agent id，必须存在于 [EnvironmentProfile.acpAgents]。 */
    val agentId: String = "",
    /** 是否启用。 */
    val enabled: Boolean = true
)

/**
 * 桌面端 UI 偏好。
 *
 * WHY：把主题、密度与刷新间隔放进 Profile，使同一个 Profile 在桌面端打开时获得一致体验；
 * 刷新间隔默认 5 秒，兼顾实时性与负载。
 */
@Serializable
data class UiConfig(
    /** 主题名称，例如 dark / light / system。 */
    val theme: String = "dark",
    /** 界面密度，例如 compact / comfortable。 */
    val density: String = "comfortable",
    /** 状态刷新间隔（秒）。 */
    val refreshIntervalSeconds: Int = 5
)
