# ACP（Agent Client Protocol）集成与 Hooks 说明

## 1. 模块划分

- `protocol` 的 `com.aluer.protocol.acp`：ACP JSON-RPC 2.0 信封与全部协议 DTO（initialize/authenticate/session/new/session/load/session/prompt/session/cancel、session/update 各变体、session/request_permission、fs、terminal、elicitation）。
- `agent-acp`：纯 Kotlin ACP 客户端运行时。
  - `AcpProcessManager`：子进程启动/停止/重启，启动前校验可执行文件与工作目录。
  - `StdioJsonRpcTransport`：按行分隔 JSON 的 stdio 传输，请求-响应按 id 关联，支持超时/取消、通知有序分发、入站请求并发处理与 stderr 独立采集。
  - `AcpClient`：initialize 握手与能力校验、authenticate、session/new/load、prompt（流式回调与事件）、cancel、按 sessionId 的 `SharedFlow` 事件流、权限与回调分发。
  - `DefaultPermissionHandler`：`AUTO_ALLOW` / `AUTO_DENY` / `ASK` 三种模式与 allow/deny 规则（deny 优先），支持挂起权限请求外部审批。
  - `FsHandler` + `PathSandbox`：文件读写回调严格限制在工作区根目录内（词法前缀与符号链接真实路径双重校验、大小上限）。
  - `TerminalHandler`：terminal/create|output|wait_for_exit|kill|release 全生命周期管理与会话隔离清理。
  - `AcpEventMapper`：session/update 到内部 `AcpEvent`（消息/思考分片、工具调用、计划、模式/配置、用量等）。
- `engine-server` 的 `com.aluer.server.acp.AcpEngineService`：从 Environment Profile 启动/管理 ACP Agent、复用会话执行 prompt，并注册进统一 `AgentRegistry`。

## 2. 引擎服务与接口

`AcpEngineService`：
- Profile 管理：`listProfiles`、`loadProfile`、`saveProfile`、`deleteProfile`（底层使用 `env-manager` 的 `EnvironmentProfileStore`，用户级 `<Aluer目录>/data/envs/<id>.yaml` 与项目 `.aluer/env.yaml`）。
- 一键连接：`GET /api/acp/integrations` 检测本机 Claude Code / Codex CLI 与 `claude-code-acp`/`codex-acp` 适配器；`POST /api/acp/quick-connect` 创建/更新 `system-agents` Profile 并启动 Agent。缺失适配器时使用 `npx -y @zed-industries/claude-code-acp` / `@zed-industries/codex-acp`，npm 缓存环境变量 `npm_config_cache` 指向 `<Aluer目录>/data/npm-cache`；桌面 GUI 的 ACP 页顶部提供一键连接卡片与权限模式选择（远程连接时作用于远程引擎）。
- Agent 生命周期：`startAgent(profileId, agentId)`、`stopAgent(agentId)`、`listAgents()`、`agentStatus(agentId)`、`runningAgentCount()`。
  - 命令解析：显式 `command` 优先；预设 `CLAUDE_CODE` 缺省回退 `claude-code-acp`，`CODEX` 回退 `codex-acp`；`CUSTOM` 必须显式配置命令。
  - 工作区根：Agent `cwd` → Profile 工作区 `cwd` → 项目目录。
  - 环境变量：`EnvironmentLoadService` 解析结果（进程环境 < dotenv 文件 < Profile 内联变量）+ Agent `envVars`。
  - 权限映射：`READ_ONLY` → 仅自动允许 read/search/think 类工具；`WORKSPACE_WRITE` → 自动允许但拒绝 execute 类工具；`FULL_ACCESS` → 全允许。
  - 会话复用：每个 Agent 首次调用时 `session/new`（cwd、MCP Servers、additionalDirectories、规则文件 systemPrompt），后续 prompt 复用同一 sessionId。
- `runPrompt(agentId, prompt, timeoutSeconds)`：Agent 未启动时尝试从 Profile 自动查找并启动；返回 `AcpPromptOutcome(agentId, sessionId, text, stopReason, eventCount, toolCallCount)`。

REST 接口（`AcpController`）：
- `GET /api/acp/profiles`、`GET /api/acp/profiles/{id}`、`POST /api/acp/profiles`、`DELETE /api/acp/profiles/{id}`（返回 Profile 均经 `SecretRedactor` 脱敏）。
- `GET /api/acp/agents`、`GET /api/acp/agents/{agentId}`。
- `POST /api/acp/profiles/{profileId}/agents/{agentId}/start`、`POST /api/acp/agents/{agentId}/stop`。
- `POST /api/acp/agents/{agentId}/prompt`：`{ "prompt": "...", "timeoutSeconds": 45 }`。

## 3. Hooks 触发点与能力映射

引擎已不再内置模型客户端，相关配置、测试接口、命令与依赖已同步删除；告警分析、健康报告、自治决策与自由问答统一改为经 ACP Hooks 调度已配置的 ACP Agent。能力映射如下：

| 触发点（HookPoint） | 业务场景 | 调用方 |
|---|---|---|
| `alert.analyze` | 告警深度分析 | `ServerGuardService.handleAlert` → `HookService.analyzeAlert` |
| `health.report` | 服务器健康报告/预测 | `ServerGuardService` 周期任务、`AIAutonomousService.predictServerIssues` |
| `autonomy.plan` | 自治防御决策 | `AluerSovereignEngine.decide`（经 `HookAiPort` 端口） |
| `alert.autoAction` | 自动动作建议 | 预留（可在告警分析结果中给出 autoAction） |
| `custom.ask` | 自由问答 | `AdminCommands ai analyze`、`AITerminal` |
| `diagnostics.test` | 连通性诊断测试 | Hook 测试接口 `POST /api/hooks/{id}/test` |

`intelligence:hooks`（纯 Kotlin）：
- `HookPoint`、`HookMode`（`SUGGEST_ONLY` / `AUTO_APPLY`）、`HookPolicy`（置信度/严重级别门槛、超时、冷却、并发上限）、`HookDefinition`（含校验）。
- `HookPromptRenderer`：按触发点提供默认严格 JSON 提示模板，支持 `{{point}}`、`{{contextJson}}`、命名字段替换。
- `HookJsonExtractor` / `HookResultParser`：从代码块或自由文本中提取首个顶层 JSON 对象（正确跳过字符串内花括号），解析 `HookAnalysis`、`HookAutonomyDirective`、`HookActionSuggestion`；解析失败返回安全默认值。
- `HookDefinitionStore`、`HookRunHistory`、`HookAiPort`（业务模块访问 Hook 的端口接口）。

`engine-server` 的 `HookService`：
- 实现 `HookAiPort`；管理 Hook 定义（内存 CRUD，接口见下）与最近 200 条运行记录。
- 执行流程：启用且绑定 Agent 检查 → 冷却/并发限制 → 渲染提示 → `AcpEngineService.runPrompt` → 记录 `HookRunRecord` 与审计 → 按触发点解析结构化结果。
- 未配置 Hook 或调用失败返回 null，调用方走确定性路径；配置开关位于 `serverguard.ai.hooks.*`（`enabled`、`auto-analyze-alerts`、`analysis-interval-seconds`、`auto-execute.*`）。

REST 接口（`HookController`）：
- `GET /api/hooks`（触发点、模式、状态、定义列表）
- `POST /api/hooks`、`PUT /api/hooks/{id}`、`DELETE /api/hooks/{id}`、`GET /api/hooks/{id}`
- `POST /api/hooks/{id}/test`、`GET /api/hooks/history?limit=50`

## 4. 已核实的协议实现假设

以下点在 `agent-acp` 源码注释中标明并以单元测试锁定，接入真实适配器前建议用官方 schema/TCK 二次核对：
1. stdio 采用按行分隔 JSON（NDJSON）；
2. `clientCapabilities` 中 `plan`、`session.configOptions.boolean` 字段层级；
3. `authenticate` 参数使用 `methodId` 字段；
4. MCP Server 以宽松单数据类承载 stdio/http/sse 字段；
5. `session/new` 的 `configOptions` 按 `{configId, value}` 列表建模；
6. ToolCall content 兼容直接变体与 `{type:"content", content:{...}}` 包装；
7. `terminal/wait_for_exit` 响应兼容嵌套与平铺两种形态；
8. `elicitation/create` 当前返回 UNSUPPORTED 并记录日志；
9. `session/cancel` 按通知发送；取消前先对挂起权限请求回复 cancelled。
