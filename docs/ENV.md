# Environment Manager 与 Environment Profile 说明

## 1. 目标

Environment Manager 用于在管理界面一键"载入一整个 env"：环境档案（Profile）、`.env` 变量加载与注入、工作区上下文载入、Minecraft 服务器环境载入统一建模，并由引擎与桌面客户端共享同一份 Profile 定义（远程连接时作用于远程引擎）。

## 2. Profile 模型（`protocol` 模块 `com.aluer.protocol.env`）

`EnvironmentProfile`（kotlinx.serialization `@Serializable`，支持 JSON 与 YAML）字段：

| 字段 | 说明 |
|---|---|
| `id` / `name` / `description` / `version` | 标识与展示信息；`id` 需满足字母数字开头、允许点/下划线/连字符，最长 128 |
| `engine` | `baseUrl`（默认 http://127.0.0.1:8080）、`authMode`（NONE/BEARER 等）、`tokenRef`（仅存变量名引用）、`timeoutSeconds` |
| `workspaces` | `cwd`、`additionalDirectories`、`ruleFiles`（默认 `CLAUDE.md`、`AGENTS.md`）、`readOnlyPaths` |
| `env` | `dotenvFiles` 列表、内联 `vars`、`secretRefs`（变量名列表） |
| `mcpServers` | `name`、`transport`（STDIO/SSE/HTTP）、`command`、`args`、`env`、`url`、`enabled` |
| `acpAgents` | `id`、`name`、`adapterPreset`（CLAUDE_CODE/CODEX/CUSTOM）、`command`、`args`、`cwd`、`envVars`、`autoStart`、`permissionMode`（READ_ONLY/WORKSPACE_WRITE/FULL_ACCESS） |
| `minecraft` | `serverDir`、`jarFile`、`processName`、`pluginsDir`、`logPath`、`worldDirs`、`port`、`rcon{host,port,passwordRef}` |
| `hooks` | `HookBinding{id, hookPoint, agentId, enabled}` |
| `ui` | `theme`、`density`、`refreshIntervalSeconds` |

序列化与 YAML 桥接：
- `EnvironmentProfileJson`：JSON 编解码与 `JsonElement` 互转；
- `EnvironmentProfileMapping`：任意 Map/List/标量↔JsonElement 转换；
- `EnvironmentProfileYaml`：SnakeYAML（SafeConstructor）解析为 Map 后转 kotlinx.serialization，输出块风格 YAML。

## 3. env-manager 能力

- `DotenvParser`：解析注释、空行、`export` 前缀、单/双引号、双引号转义、无引号内联注释、`${VAR}` 展开；支持前向引用、重复键后定义覆盖与 `${KEY}` 引用前值；循环引用/缺失变量安全降级为空串并记录 warning。
- `EnvironmentVariableResolver`：优先级 **进程环境 < Profile 指定 dotenv 文件（按顺序）< Profile 内联 vars**；相对路径基于 Profile 工作区 cwd；返回 `ResolvedEnvironment`（明文注入 Map、脱敏 Map、secretKeys、已加载/缺失文件、warnings），其 `toString` 已脱敏。
- `SecretRedactor`：按 camelCase/snake_case/kebab-case 识别敏感键（TOKEN/SECRET/KEY/PASSWORD/PASSWD/PWD/CREDENTIAL/AUTH/BEARER/PASSPHRASE 等；`*Ref/*Refs` 引用键不误脱敏），支持 Map、JSON、文本（KEY=VALUE/JSON/YAML/Bearer/Basic/已知明文）与 Profile 脱敏。
- `EnvironmentProfileStore`：用户级 `<Aluer目录>/data/envs/<id>.yaml`（启动时自动从旧 `~/.aluer/envs` 迁移）与项目级 `<projectDir>/.aluer/env.yaml`；临时文件原子写 + POSIX 600 权限；`exportRedacted` 输出脱敏 YAML；id 严格校验防止路径穿越。
- `WorkspaceContextLoader`：校验 `cwd` 必须为绝对路径且存在的目录、校验 `additionalDirectories`、收集规则文件（默认单文件上限 256 KiB，防超大文件）、过滤禁用 MCP Server，生成 `AcpSessionContext`。
- `MinecraftEnvironmentLoader`：只读扫描服务器目录，生成 `MinecraftServerSnapshot`（服务端 JAR 候选与选定 JAR、plugins 列表与数量、世界目录及 level.dat、最新日志路径与尾部摘要、Agent JAR 存在性与 SHA-256、配置文件、`server.properties` 端口与 RCON 配置——密码只记录是否配置与变量名引用，不保存明文）。
- `EnvironmentLoadService`：编排「结构校验 → 环境变量解析与脱敏 → 工作区上下文 → Minecraft 快照 → 六项就绪检查（engine、minecraft-server、agent、acp-agent、workspace、hook）」；仅 ERROR 阻塞就绪，WARNING（如未配置 Hook/ACP Agent、规则文件缺失）不阻塞；结果对象 `toString` 脱敏。
- `EnvironmentProfileValidator`：静态校验 id、Engine URL/认证/tokenRef、workspace 路径、MCP、ACP Agent、Minecraft 配置、Hook 引用与 UI 配置。

## 4. 引擎与管理界面集成

- `AcpEngineService` 使用 `EnvironmentProfileStore` 列出/读取/保存/删除 Profile，并通过 `EnvironmentLoadService` 解析变量与工作区上下文后启动 ACP Agent。
- REST：`GET/POST/DELETE /api/acp/profiles`、`GET /api/acp/profiles/{id}`（返回均脱敏）。
- 桌面 GUI（合并于 `aluer-serverutility.jar`）提供 Profile 列表、脱敏结构查看与 JSON 编辑保存入口；本机模式连接同进程引擎，连接远程引擎时通过远程 API 管理 Profile。
- 载入流程对应管理界面操作顺序：选择 Profile → 解析 `.env` 与内联变量 → 挂载工作区规则与 MCP Servers → 启动配置的 ACP Agent → 绑定 Hooks → 查看就绪检查与 Minecraft 服务器快照结果。
