# Aluer ServerGuard 架构说明

本文档描述 Gradle 多模块重构后的 Aluer ServerGuard 整体架构。内容基于仓库实际代码与已通过的构建/测试结果。

## 1. 总体形态

- **引擎**：Spring Boot 3.2.0 / Java 21 应用（`:engine-server`），提供 REST、SSE、WebSocket（Agent 通信）与 Spring Shell 命令行。
- **Minecraft 采集 Agent**：独立 Bukkit/Paper 插件 JAR（`:agent-plugin`，产物 `serverguard-agent.jar`），通过协议 v2 WebSocket 连接引擎 `/agent/v2`。
- **ACP 客户端**：引擎内置 ACP（Agent Client Protocol）客户端运行时（`:agent-acp`），按 Environment Profile 启动本机 ACP Agent 子进程（如 claude-code-acp、codex-acp 或自定义适配器），通过 stdio JSON-RPC 2.0 通信。
- **AI Hooks**：原内置大模型调用已移除，告警分析、健康报告、自治决策、自定义问答统一改为 `intelligence:hooks` 定义的 Hook，经引擎 HookService 调度 ACP Agent 执行。
- **Environment Manager**：`env-manager` 负责 `.env` 解析与变量注入、密钥脱敏、Workspace 上下文、Minecraft 服务器环境快照与就绪检查。
- **自托管服务端管理**：`:operations:selfhost` 提供 PaperMC Fill v3 版本目录查询与下载（SHA-256 校验）、EULA 获取与确认、`server.properties`/Agent 插件配置初始化、受管 Paper 进程托管与 RCON 接管；`engine-server` 通过 `SelfHostConfig`、`SelfHostedBootstrap` 与 `SetupController` 接入 Spring 容器与 REST/SSE。
- **统一日志**：`protocol` 定义 `LogEntry`；引擎 `EngineLogHub` + Logback `LogStreamAppender` 汇聚引擎、安装器、受管 Minecraft 与 ACP 日志，`LogController` 提供历史查询、SSE 实时流与 Verbose 切换；桌面端 `LogStreamClient`/`LogsPage` 与首次向导 `InstallerConsole` 共用该管线。
- **客户端**：
  - Compose Multiplatform GUI（`:desktop` 作为 GUI 库并入 `serverguard.jar` 单一 Aluer 本体；同一 JVM 内与 Spring Boot 终端 CLI 同时运行，无显示环境自动仅 CLI）；
  - Web 控制台（`web-console/`，Vite + React，Material 3 设计令牌，构建产物输出至引擎静态资源目录）。
- **插件系统**：`:operations:deploy` 提供第三方扩展加载器（PluginManager 等）与 Agent 部署服务；Agent 部署已改为复制独立 `serverguard-agent.jar` 并校验 SHA-256，不再从引擎 fat jar 反射抽类。

## 2. 模块依赖 DAG

```
core
├── protocol
├── security:anticheat -> core
├── security:network   -> core
├── security:protection-> core
├── security:defense   -> core, security:network, security:protection
├── intelligence:ai    -> core
├── intelligence:ml    -> core, security:anticheat
├── intelligence:hooks -> (纯 Kotlin，无项目依赖)
├── intelligence:kernel-> core, intelligence:ai, security:defense, security:protection, operations:monitor
├── operations:monitor -> core, security:protection
├── operations:notify  -> core, security:protection
├── operations:console -> core, intelligence:ai, intelligence:kernel, intelligence:hooks,
│                         operations:monitor, security:defense, security:network, security:protection
├── operations:cli     -> core, intelligence:ai, intelligence:kernel, intelligence:hooks,
│                         operations:console, operations:monitor, operations:notify,
│                         security:anticheat, security:defense, security:network, security:protection
├── operations:deploy  -> core, operations:monitor
├── operations:selfhost-> core, protocol, operations:monitor, operations:deploy（无 Spring 依赖；装配位于 engine-server SelfHostConfig）
├── agent-plugin       -> core, protocol
├── agent-acp          -> protocol
├── env-manager        -> protocol
├── protocol           -> (纯 Kotlin + kotlinx.serialization)
└── engine-server      -> 汇总全部领域模块、agent-acp、env-manager、intelligence:hooks、operations:selfhost 与协议模块
```

依赖方向严格保持无环；领域模块不反向依赖 `engine-server`。跨模块访问 AI 能力通过 `intelligence:hooks` 中的 `HookAiPort` 端口接口由 `engine-server` 的 `HookService` 实现注入。

## 3. 运行时数据流

### 3.1 Minecraft Agent 链路（协议 v2）

1. `agent-plugin` 在 Bukkit 服务端启动，读取 `plugins/AluerServerGuard/config.yml`，注册 8 类事件监听器、7 个插件命令与异步指标任务。
2. Agent 以 `ws://<engine>/agent/v2?agentId=<id>` 连接引擎，发送 `HANDSHAKE`（版本、能力、令牌）；引擎 `MinecraftAgentGateway` 校验协议版本、agentId 一致性与可选令牌后返回 `HANDSHAKE_ACK`。
3. Agent 上报 `EVENT` / `METRICS` / `ALERT` / `HEARTBEAT`，引擎写入 `AgentRegistry` 并路由到 `ServerGuardService` 的告警/指标处理管道。
4. 引擎可通过 `POST /api/agents/{id}/command` 或内部调度经网关下发 `COMMAND`（带 `requestId`），Agent 执行后回传同 `requestId` 的 `COMMAND_RESULT`。
5. 旧 `/agent` 端点的连接会被 `LegacyAgentWebSocketHandler` 发送 `LEGACY_PROTOCOL` 错误并立即关闭。

### 3.2 ACP Hooks 链路

1. 管理界面通过 `/api/hooks` 创建 Hook 定义（触发点、绑定的 ACP Agent、提示模板、策略）。
2. 引擎业务事件（如 `ServerGuardService` 收到告警、周期健康检查、`AluerSovereignEngine` 自治循环）调用 `HookService`。
3. `HookService` 渲染提示模板并以策略超时调用 `AcpEngineService.runPrompt`，后者确保对应 ACP Agent 已启动并复用会话，调用 `session/prompt` 并收集 `MessageChunk` 文本。
4. `HookResultParser` 从回复文本提取 JSON，解析为 `HookAnalysis` / `HookAutonomyDirective` / 动作建议；运行结果写入 Hook 历史与审计日志。
5. 未配置 Hook 或 ACP Agent 不可用时返回 null，引擎继续走确定性规则/内核护栏路径。

### 3.3 安全边界

- `ApiTokenFilter`：配置 `serverguard.dashboard.api-token`（环境变量 `SERVERGUARD_API_TOKEN`）后，所有 `/api/**` 请求需要 `Authorization: Bearer <token>`、`X-Aluer-Token` 头或 SSE 的 `?token=`；未配置时保持本地开发放行。
- Agent 网关：独立的 `serverguard.minecraft.agent-token`（`SERVERGUARD_AGENT_TOKEN`）校验；握手前仅允许 `HANDSHAKE`，未握手连接 10 秒超时断开。
- ACP 客户端：文件系统与终端回调受 `PathSandbox` 工作区根目录约束；权限模式 `READ_ONLY`（默认，仅自动允许 read/search/think）、`WORKSPACE_WRITE`（拒绝 execute 工具）、`FULL_ACCESS`。
- Profile 与导出结果统一经 `SecretRedactor` 脱敏，不向接口或日志回显明文密钥；令牌引用只存变量名。

### 3.4 自托管启动与安装链路

1. 运行 `./aluer` 或 `java -jar dist/serverguard.jar`（入口 `com.aluer.launcher.AluerLauncher`）：检测到图形显示环境时，后台线程启动 `ServerGuardApplication.start(...)`，通过 `ApplicationStartedEvent` 在 Web 容器就绪后回调（Spring Shell 交互 runner 在后台线程继续读取终端输入，不阻塞启动），主线程调用 `desktop` 模块的 `launchAluerDesktopInProcess` 打开 Compose GUI 并连接同进程引擎的实际端口与 API 令牌；关闭 GUI 后关闭 Spring 上下文并退出。无显示环境或 `--headless`/`--no-gui`/`--cli` 仅启动 Spring Boot + Spring Shell CLI。
2. 首次启动（`~/.aluer/onboarding.json` 未完成）GUI 显示 `SetupWizard`：读取 `GET /api/setup/status` → `GET /api/setup/paper/versions`（Fill v3）→ `POST /api/setup/selfhost/download`（异步下载 + SHA-256 校验）→ `POST /api/setup/eula/agree`（写 `eula.txt` 并自动初始化）→ 状态轮询显示 `INITIALIZING/STARTING_SERVER/CONNECTING_RCON/READY`。
3. 初始化任务写入 `server.properties`（开启 RCON、端口与随机强密码）、通过 `AgentDeployService` 注入 `serverguard-agent.jar` 并生成 `plugins/AluerServerGuard/config.yml`、更新 `ServerGuardConfig` 运行时配置、启动受管 Paper 进程（stdout/stderr 发布至日志总线）、通过 `RconClient`/`RconTakeoverService` 认证并执行 `list` 验证接管。
4. 引擎重启时 `SelfHostedBootstrap` 读取 `~/.aluer/selfhost.json`，应用 workingDir/RCON/Agent token 等配置，并在状态为 `READY` 且 `autoStart=true` 时自动重新启动受管服务端与恢复接管；关闭引擎时优雅停止 Paper 进程。

### 3.5 统一日志链路

- 引擎 SLF4J/Logback 事件与 `com.aluer.selfhost.installer`/`minecraft` logger 由 `LogStreamAppender` 写入进程级 `EngineLogHub`（环形缓冲 + 订阅者有界队列 + 脱敏）。
- 受管 Paper stdout/stderr 与 ACP 子进程 stderr 按行发布到同一日志总线；桌面本地事件作为 `source=desktop` 保存在桌面侧。
- `LogController` 提供 `/api/logs/history`、`/api/logs/stream`（SSE，`afterSeq` 续传/`overflow` 回补）与 `/api/logs/settings`（运行时 Verbose）；桌面 `LogsPage` 与 `InstallerConsole` 共用 `LogRow`/`LogPalette`/`LogHighlighter` 渲染。

## 4. 构建与测试

- Gradle 8.14.3 多模块；`./gradlew clean test` 运行全部模块测试；`:engine-server:bootJar` 产出合并 GUI + CLI 的 `serverguard.jar`（Aluer 本体）；`:agent-plugin:jar` 产出独立 `serverguard-agent.jar`（Agent 插件）；`./gradlew dist` 仅将这两个产物复制到 `dist/`。
- 详细命令、模块清单与各阶段验证结果见 `docs/GRADLE_BUILD.md`。
