# Aluer ServerGuard 架构说明

本文档描述 Gradle 多模块重构后的 Aluer ServerGuard 整体架构。内容基于仓库实际代码与已通过的构建/测试结果。

## 1. 总体形态

- **引擎**：Spring Boot 3.2.0 / Java 21 应用（`:engine-server`），提供 REST、SSE、WebSocket（Agent 通信）与 Spring Shell 命令行。
- **Minecraft 采集 Agent**：独立 Bukkit/Paper 插件 JAR（`:agent-plugin`，产物 `serverguard-agent.jar`），通过协议 v2 WebSocket 连接引擎 `/agent/v2`。
- **ACP 客户端**：引擎内置 ACP（Agent Client Protocol）客户端运行时（`:agent-acp`），按 Environment Profile 启动本机 ACP Agent 子进程（如 claude-code-acp、codex-acp 或自定义适配器），通过 stdio JSON-RPC 2.0 通信。
- **AI Hooks**：原内置大模型调用已移除，告警分析、健康报告、自治决策、自定义问答统一改为 `intelligence:hooks` 定义的 Hook，经引擎 HookService 调度 ACP Agent 执行。
- **Environment Manager**：`env-manager` 负责 `.env` 解析与变量注入、密钥脱敏、Workspace 上下文、Minecraft 服务器环境快照与就绪检查。
- **客户端**：
  - Compose Multiplatform Desktop 客户端（`:desktop`，Material 3 设计语言，支持独立连接与本地内嵌引擎模式）；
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
├── agent-plugin       -> core, protocol
├── agent-acp          -> protocol
├── env-manager        -> protocol
├── protocol           -> (纯 Kotlin + kotlinx.serialization)
└── engine-server      -> 汇总全部领域模块、agent-acp、env-manager、intelligence:hooks 与协议模块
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

## 4. 构建与测试

- Gradle 8.14.3 多模块；`./gradlew clean test` 运行全部模块测试；`:engine-server:bootJar` 产出 `serverguard.jar`；`:agent-plugin:jar` 产出独立 `serverguard-agent.jar`；`:desktop:run` 运行桌面端。
- 详细命令、模块清单与各阶段验证结果见 `docs/GRADLE_BUILD.md`。
