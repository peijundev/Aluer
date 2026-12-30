# 全量日志子系统与桌面日志页

本文说明 Aluer ServerUtility 的统一日志管线、HTTP/SSE 接口、Verbose（DEBUG/TRACE）模式以及桌面端“日志”页的使用方式。实现代码位于：

- `protocol/src/main/kotlin/com/aluer/protocol/log/LogEvent.kt`：日志 DTO 与级别/来源常量；
- `engine-server/src/main/kotlin/com/aluer/server/logs/`：`EngineLogHub`、`LogStreamAppender`、`LogSecretRedactor`、`LogLevelService`；
- `engine-server/src/main/kotlin/com/aluer/web/LogController.kt`：日志 REST/SSE 接口；
- `desktop/src/main/kotlin/com/aluer/desktop/data/LogStreamClient.kt`、`LogModels.kt`：桌面 SSE 客户端与解析；
- `desktop/src/main/kotlin/com/aluer/desktop/ui/pages/LogsPage.kt`、`desktop/src/main/kotlin/com/aluer/desktop/ui/log/`：日志页、高亮与渲染组件；
- `desktop/src/main/kotlin/com/aluer/desktop/ui/setup/InstallerConsole.kt`：首次向导黑色安装终端小窗（复用同一日志流与渲染器）。

## 1. 数据模型

`LogEntry` 字段：

| 字段 | 说明 |
|---|---|
| `seq` | 引擎日志总线单调递增序号，用于去重、断线续传与 `beforeSeq` 分页 |
| `timestamp` | epoch 毫秒 |
| `level` | `TRACE` / `DEBUG` / `INFO` / `WARN` / `ERROR` |
| `source` | `engine` / `minecraft` / `installer` / `acp` / `desktop` |
| `logger`、`thread` | 日志记录器名与线程名 |
| `message` | 日志正文（脱敏并限制最大长度，超长带截断标记） |
| `fields` | 结构化字段，如 `jobId`、`step`、`agentId`；支持服务端过滤 `jobId` |
| `throwable` | 可选异常栈全文（脱敏、限制最大长度） |

桌面本地日志（来源 `desktop`）使用负数序号保存在桌面内存中，与引擎日志按时间合并展示，不会回传引擎。

## 2. 日志采集

- **engine**：Logback `LogStreamAppender` 挂在 root logger，捕获 Spring Boot 与 `com.aluer` 全部已启用级别事件（包含启动早期日志，服务就绪后可经历史接口回补）。
- **installer**：`com.aluer.selfhost.installer` 日志经 appender 归类为 `installer`；安装阶段输出下载进度、SHA-256 校验、EULA 写入、插件注入、服务端启动、RCON 接管等步骤。
- **minecraft**：受管 Paper 进程 stdout/stderr 按行发布到 `EngineLogHub`（`source=minecraft`），并解析 Paper 日志行级别作为参考。
- **acp**：`StdioJsonRpcTransport` 保留 stderr 环形缓冲的同时，通过可选回调把 ACP 子进程 stderr 写入 `EngineLogHub`（`source=acp`，`fields.agentId`）。
- **desktop**：桌面端本地事件（本地引擎启停、向导关键动作等）在 `AppState` 内记录为 `source=desktop` 的日志条目。

日志落盘：

- 引擎滚动文件：`${SERVERGUARD_LOG_DIR:-${user.home}/.aluer/logs}/serverguard.log`（30 天、总大小上限 1GB）；
- Minecraft 自身日志仍写入服务端目录 `logs/latest.log`。

## 3. 内存缓冲与脱敏

- `EngineLogHub` 默认保留最近 10,000 条日志；每个 SSE 订阅者有独立有界队列（默认 1,000），慢客户端队列满时丢弃最旧条目并累计丢弃计数，不会阻塞日志写入线程。
- `LogSecretRedactor` 在写入前统一脱敏：已登记的 API Token、Agent Token、RCON 密码原文，以及 `Bearer ...`、`token=...`、`password=...`、JSON 密钥字段与查询参数 `?token=` 等模式均替换为 `***`。
- 引擎启动时通过 `CoreBeansConfig` 自动登记当前配置中的敏感值；自托管服务生成密钥后同样调用 `LogSecretRedactor.registerSecret(...)`。
- 单条消息与异常栈超长时截断并附加 `[truncated N chars]` 标记，避免单条日志耗尽内存。

## 4. HTTP / SSE 接口

所有 `/api/logs/**` 接口受现有 `ApiTokenFilter` 保护（Bearer、`X-Aluer-Token` 或 SSE 查询参数 `?token=`）。

### GET /api/logs/history

查询参数：`limit`（默认 2000，最大 5000）、`beforeSeq`、`minLevel`、`source`、`jobId`、`q`。

返回：

```json
{
  "items": [ /* 按 seq 升序的 LogEntry */ ],
  "latestSeq": 12345,
  "oldestSeq": 2346,
  "dropped": 0,
  "levels": ["TRACE", "DEBUG", "INFO", "WARN", "ERROR"],
  "sources": ["engine", "minecraft", "installer", "acp", "desktop"]
}
```

`minLevel` 按不低于该级别过滤（例如 `minLevel=WARN` 返回 WARN/ERROR）；`jobId` 精确匹配 `fields.jobId`；`q` 在消息、logger、source、异常栈中大小写不敏感匹配。

### GET /api/logs/stream

`text/event-stream`，查询参数 `afterSeq`、`minLevel`、`source`、`jobId`，也支持 `Last-Event-ID` 请求头断线续传：

- `event: ready`：`{latestSeq, oldestSeq, verbose}`；
- `event: log`：`LogEntry` JSON，`id` 为该条 `seq`；
- `event: overflow`：请求的 `afterSeq` 早于环形缓冲最旧记录，或慢客户端丢弃日志时发送，客户端应重新拉取 `/api/logs/history`；
- 每 15 秒发送注释心跳 `:heartbeat`。

### GET / PUT /api/logs/settings

- `GET` 返回 `{verbose, level, rootLevel, comAulerLevel}`；
- `PUT` 请求体 `{"verbose": true|false}`，运行时切换 Verbose 并持久化到 `<Aluer目录>/data/logging.json`（也可在设置中心“引擎全量配置”中切换）；`verbose=true` 时 root 与 `com.aluer` 提升为 `DEBUG`，`com.aluer.selfhost` 提升为 `TRACE`；关闭时恢复 `INFO`。

## 5. Verbose / Debug 输出

- 触发：桌面日志页“Verbose”开关（调用 `PUT /api/logs/settings`）、本地启动参数 `--verbose`（通过 `SERVERGUARD_LOG_LEVEL=DEBUG` / `SERVERGUARD_VERBOSE=true` 传给本地引擎）、环境变量 `SERVERGUARD_VERBOSE=true`。
- 启用后 `RequestLoggingFilter` 会记录所有 HTTP 请求（方法、路径、状态码、耗时；不记录查询参数值），自托管安装器与 ACP/工具链输出更详细的 DEBUG/TRACE 日志。
- 关闭后恢复默认 INFO；日志页默认展示全部已采集日志，级别筛选支持 `TRACE+/DEBUG+/INFO+/WARN+/ERROR` 与来源筛选。

## 6. 桌面日志页

- 导航栏“日志”入口；页面由 `LogsPage` 实现，状态保存在 `AppState.logs`（上限 5,000 条）。
- 工具栏：实时流连接状态、Verbose 开关、暂停/继续接收（恢复时从引擎重新拉取历史补齐）、刷新、复制当前过滤结果、清空视图。
- 筛选：级别下限与来源筛选 chips（带计数）、搜索框（消息/logger/异常栈，高亮匹配文本）。
- 渲染：`LazyColumn` 虚拟化，等宽字体，固定深色控制台配色（见 `config/design-tokens/material3.json` 的 `logConsole` 节点与 `LogPalette`）：
  - 级别色：TRACE 紫灰、DEBUG 蓝、INFO 浅色、WARN 琥珀、ERROR 红；
  - 来源色：引擎/Minecraft/安装器/ACP/桌面各自颜色；
  - 关键词：`ERROR`/`Exception`/`Caused by:`/`Failed`/`失败` 红色加粗；`WARN`/`警告` 琥珀；`Done (`/`SUCCESS`/`校验通过`/`已接管`/`READY` 绿色；URL、IP:端口 青色；`[Aluer...]` 品牌色；搜索匹配黄色高亮；异常栈行整行红色系；
  - 解析并去除 ANSI 控制序列（Paper/Spring 控制台颜色码），避免终端转义字符污染界面。
- 安装向导 `InstallerConsole` 复用 `LogRow`/`LogPalette`，只展示 `installer`（以及初始化阶段的 `minecraft`）日志，并展示进度、字节数与速率。

## 7. 已知边界

- 内存环形缓冲仅保留最近 10,000 条引擎日志；更久历史请查看滚动日志文件或 Paper 的 `logs/latest.log`。桌面列表上限 5,000 条。
- Web 控制台本期未新增日志页；`/api/logs/**` 接口可直接复用（前端可在后续版本增加对应页面）。
- 日志 SSE 与概览 SSE 使用相同的令牌认证与退避重连策略；断线期间日志由 `afterSeq` 续传或 overflow 后回补历史补齐。

## 8. TODO 位置

- `desktop/src/main/kotlin/com/aluer/desktop/data/LogStreamClient.kt`：如需把公共 SSE 连接循环从 `OverviewStreamClient` 进一步抽取共享，可在此重构。
- `engine-server/src/main/kotlin/com/aluer/web/LogController.kt`：Web 控制台日志页复用（按需）。
