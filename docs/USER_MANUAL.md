# Aluer ServerUtility 用户手册

本手册按使用顺序说明安装、部署、日常运行和排障。架构、协议和模块开发见 [架构说明](ARCHITECTURE.md)、[开发指南](DEVELOPER.md)；平台支持和限制见 [多平台与 Agent](PLATFORMS.md)。

## 目录

1. [系统简介](#系统简介)
2. [第一次部署](#第一次部署)
3. [日常运行](#日常运行)
4. [服务模式与远程管理](#服务模式与远程管理)
5. [配置说明](#配置说明)
6. [命令参考](#命令参考)
7. [控制台使用](#控制台使用)
8. [告警与通知](#告警与通知)
9. [故障排查](#故障排查)
10. [性能调优](#性能调优)
11. [常见问题](#常见问题)

---

## 系统简介

Aluer 用于部署和托管 Minecraft 服务端，并提供运行监控、日志、安全事件处理和管理接口：

- 服务端：支持 Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge。Aluer 可以下载版本、运行安装器、配置 EULA、启动实例并通过 RCON 或控制台管理。支持的版本范围见 [多平台与 Agent](PLATFORMS.md)。
- Agent：Bukkit 插件与 Fabric/Forge/NeoForge 模组采集玩家、战斗、聊天、命令、方块、物品栏、实体和区块事件，接收受控命令。Agent 内嵌在发布产物中，部署时自动释放并注入；没有匹配产物的版本会降级为 RCON 或控制台托管。
- 引擎：Spring Boot 应用，提供 REST、SSE、WebSocket 和 Spring Shell。桌面端、CLI 和远程桌面客户端连接同一个引擎。
- 安全与自动化：反作弊、网络防护、风险 IP 隔离、备份、通知、自愈任务和 Hooks。Hooks 可以调用本机 ACP Agent（如 Claude Code、Codex）分析告警或生成报告；未配置时仍执行确定性的规则和 ML 检测。

分不清某个功能是否需要额外安装时，先在 [多平台与 Agent](PLATFORMS.md) 查支持状态；界面里显示“不可用”的功能通常是当前平台或引擎配置未开启。

## 第一次部署

### 环境要求

| 依赖 | 要求 | 说明 |
|---|---|---|
| Java | 21 | 运行 Aluer。托管服务端需要其他 Java 版本时，Aluer 可检测系统运行时或下载 Temurin 到 `data/java` |
| 操作系统 | Linux / Windows / macOS | 有图形环境时显示桌面端；无图形环境使用 CLI 或服务模式 |
| 内存 | 至少 512 MB 可用 | 不含托管的 Minecraft 服务端；实际占用随模块和日志量变化 |
| 磁盘 | 至少 100 MB | 不含世界、日志和备份 |

从源码构建还需要 JDK 21 和 Git；首次构建 Fabric/Forge/NeoForge Agent 会访问对应上游仓库。构建细节见 [构建指南](GRADLE_BUILD.md)。

### 获取并启动 Aluer

普通用户从 Release 下载对应系统的桌面原生包（内置 JBR，不需要安装 Java）；服务端/CLI 用户下载 `aluer-serverutility.jar`，或在仓库根目录构建：

```bash
# 运行全部测试
./gradlew test

# 服务端 / CLI 单 JAR
./gradlew dist

# 当前平台桌面 app-image / 安装包
./gradlew :desktop-app:createDistributable
```

启动：

```bash
# 自动选择运行形态
./aluer
java -jar dist/aluer-serverutility.jar

# 显式指定运行形态
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
```

| Profile | 行为 |
|---|---|
| `desktop` | 同时启动 Compose 桌面端和 Spring Shell |
| `cli` | 仅交互式 Spring Shell |
| `server` | 无头 REST/SSE/Agent 服务；推荐用 `SVC=1` 启动 |
| `dev` | 与上述 Profile 组合使用的调试配置 |

没有 X11/Wayland 时，有 TTY 默认进入 `cli`，无 TTY 默认进入 `server`。`GUI=0`、`ALUER_HEADLESS=true` 和 `--headless` 也会启用非图形模式。发布产物只有一个 JAR，不再单独分发或安装 Agent 文件。

### 在桌面端部署服务端

首次启动会进入部署向导：

1. **选择入口**：“部署服务端”在当前引擎上创建实例；“连接已有引擎”连接已运行的本地或远程 Aluer。
2. **选择服务端类型和版本**：类型包括 Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge。选择后加载上游版本和构建/加载器列表；可开启预发布版本。
3. **选择 Java、目录和端口**：默认自动选择兼容的 Java；缺少时可下载托管 Java。内存、端口、安装目录和 Java 路径在高级选项中修改。
4. **下载并安装**：Forge/NeoForge 会运行安装器；安装终端显示实时输出。下载内容校验 SHA-256。
5. **同意 EULA**：需要 Mojang EULA 的平台会显示官方文本，勾选同意后才写入 `eula.txt` 并继续。选择退出不会写入 EULA，也不会启动服务端。Velocity 不需要 EULA，自动跳过。
6. **初始化并启动**：写入平台配置，注入对应 Agent，启动服务端并通过 RCON 接管；Velocity 以控制台模式就绪。完成后写入 `data/onboarding.json`，后续启动按实例的 `autoStart` 恢复。

部署失败时，向导会给出概括原因；展开“诊断信息”可以复制原始错误。若没有可用服务端列表，先确认引擎连接正常并已启用服务端部署功能。

### 数据目录

所有运行数据默认位于 Aluer 所在目录：

```text
<AluerDir>/
├── data/
│   ├── config/aluer.yml      # 引擎配置
│   ├── state/                # 实例状态、服务令牌
│   ├── logs/                 # 引擎日志
│   └── desktop-settings.json # 桌面端连接、主题和刷新设置
├── server/<instanceId>/      # 各实例的世界、配置、插件/模组和 EULA
└── tools/                    # 释放的内嵌 Agent 与校验文件
```

可用 `ALUER_HOME`、`ALUER_DATA_DIR`、`ALUER_TOOLS_DIR` 或对应的 `aluer.*` 配置覆盖路径。状态和配置文件使用 `0600` 权限。旧的 `~/.aluer` 数据会在启动时迁移。

## 日常运行

### 管理服务端实例

进入“服务器”页可以：

- 新建实例并选择平台、版本、构建/加载器、内存、端口与 Java。
- 启动、停止、重启实例；运行中的实例会先优雅执行停止，再断开 RCON 与 Agent 连接。
- 打开实时控制台、发送广播、执行 `list`、`kick`、`ban`、`pardon`、`op`、`deop`、`whitelist` 等原生命令。
- 在同一平台内切换版本并保留世界、配置、EULA 和插件/模组；切换失败时回滚到原版本。跨平台不会原地转换，需要新建实例。
- 上传、启用/禁用或删除 `plugins/`、`mods/` 中的文件。Aluer 注入的 Agent 文件受保护，不能通过插件管理覆盖、禁用或删除。

关闭 Aluer 时，受管服务端会按配置优雅停止；在远程模式下关闭桌面端不会停止远程引擎或远程服务端。

### 查看状态与处理安全事件

“总览”页先显示服务端是否运行、活跃告警数量和风险分，再列出 TPS、在线玩家、CPU、内存、连接数和风险指标。内存历史、健康组件、服务端与内核状态、审计摘要和快捷操作在同一页下方。

常见操作：

- 风险 IP 隔离：把目标地址加入黑名单并记录审计事件。操作前确认目标正确，误封会影响正常玩家。
- 白名单：通过 RCON 启用 Minecraft 白名单，不在名单内的玩家将被拒绝进入。
- 备份：触发一次计划备份；备份期间可能占用磁盘 I/O。
- 防护模式：偏转、强化、封锁和恢复。封锁模式会锁定白名单、封禁高风险 IP 并影响所有在线玩家，必须填写原因并再次确认。切换前先看模式说明和当前风险分。

网络、审计和防护模块页面分别展示风险 IP、事件记录和模块活动强度。页面中显示的风险分和活动强度用于判断变化趋势，不能替代日志和事件详情。

### 日志与排障

“日志”页汇总引擎、Minecraft 服务端、安装器、ACP 和桌面端日志，支持按来源和级别筛选、搜索高亮、暂停、复制以及 DEBUG/TRACE 详细日志开关。实时连接中断时页面会提示，并可手动刷新；通信细节放在“设置 → 连接诊断”。

遇到问题时按这个顺序检查：

1. 确认引擎连接状态和当前目标（本地或远程）。
2. 在日志页筛选对应服务端实例和 ERROR/WARN。
3. 查看页面上的“诊断信息”或复制日志，再对照 [故障排查](#故障排查)。

## 服务模式与远程管理

无头服务器使用服务模式启动：

```bash
SVC=1 java -jar dist/aluer-serverutility.jar
```

服务模式默认监听 `0.0.0.0:8080` 并启用服务端部署功能。未配置 `SERVERGUARD_API_TOKEN` 时，Aluer 会生成访问令牌并保存到 `data/state/service-token`（权限 0600），同时在标准输出打印：

- 引擎地址
- 访问令牌
- 连接步骤

在另一台机器打开 Aluer 桌面端，选择“连接已有引擎”，填入地址和令牌即可远程部署和管理。远程模式下，下载、安装、Java 选择和目录操作都在远程主机执行，不使用桌面端本机路径。

注意：

- `SERVERGUARD_API_TOKEN`、`SERVERGUARD_AGENT_TOKEN`、`serverguard.*` 和 `/opt/serverguard` 是现有兼容标识，配置和部署脚本可以继续使用；界面展示名为 Aluer。
- 生产环境建议显式设置强令牌，并通过防火墙或反向代理限制 `8080`、`25575` 等端口的访问范围。
- `SERVERGUARD_API_TOKEN` 保护 `/api/**`；SSE 可使用查询参数 `token`。Agent 握手使用独立的 `SERVERGUARD_AGENT_TOKEN`。不要把令牌写入日志或提交到版本库。
- 远程连接失败时先检查地址、端口、防火墙和令牌；控制台或 Agent 连接异常另查对应实例日志。

---

## 配置说明

### 配置文件位置

- **ServerGuard 引擎配置**：`engine-server/src/main/resources/application.yml`（打包进 JAR 的 classpath；可在 JAR 同目录放置 `application.yml` 覆盖，或通过环境变量/启动参数覆盖）
- **Agent 插件配置**：`plugins/AluerServerGuard/config.yml`（首次加载由插件内默认配置复制）
- **Environment Profile**：用户级 `<Aluer目录>/data/envs/<id>.yaml` 与项目级 `<projectDir>/.aluer/env.yaml`（详见 `docs/ENV.md`）
- **桌面端设置**：`<Aluer目录>/data/desktop-settings.json`
- **首次向导标记**：`<Aluer目录>/data/onboarding.json`
- **多实例/自托管状态**：`<Aluer目录>/data/state/instances.json`（0600，含 RCON 密码与 Agent 令牌，不对外回显）
- **环境变量**：通过 `${ENV_VAR:default}` 语法覆盖或 Spring Boot relaxed binding 覆盖

### 配置节导航

`application.yml` 包含以下顶层配置节：

| 配置节 | 说明 | 关键参数 |
|--------|------|---------|
| `serverguard.mode` | 运行模式 | `plugin` / `external` |
| `serverguard.plugin` | 第三方插件系统 | `enabled`, `directory` |
| `serverguard.minecraft` | Minecraft 进程与 Agent 管理 | working-dir, process-name, rcon, auto-inject, agent-jar-name, agent-token, agent-jar-path |
| `serverguard.monitor` | 监控阈值 | tps-threshold, cpu-threshold, memory-threshold, log-path |
| `serverguard.alert` | 邮件告警 | smtp 配置, 收件人, 速率限制 |
| `serverguard.ai` | AI/ML 与 ACP Hooks | 隔离森林、预测、`hooks.*` |
| `serverguard.security` | 安全防御总配置 | 各子配置节、`autonomy.ai-hook-dominant`、`super-evolution` 模块开关 |
| `serverguard.dashboard` | 桌面客户端与远程 API | `api-token`, `ssh-gateway`, 刷新间隔 |
| `serverguard.webhook` | Webhook 通知 | Discord / Slack URL |
| `serverguard.report` | 报告输出目录 | `dir` |
| `serverguard.backup` | 自动备份 | 备份目录, 压缩, 保留数量 |
| `serverguard.schedule` | 定时任务 | 每日重启, 周备份, 清 lag |
| `serverguard.chat-filter` | 聊天过滤 | 广告/钓鱼/洪水/禁言 |
| `serverguard.afk` | AFK 管理 | 超时时间, AFK 区域, 自动踢出 |

### ACP Hooks 与 ACP Agent 配置

原内置模型 API 调用及其配置、环境变量、测试接口与 CLI 命令已彻底移除。智能分析能力统一由 **ACP（Agent Client Protocol）Hooks** 提供：

```yaml
serverguard:
  ai:
    enabled: true
    use-isolation-forest: true
    use-prediction: true
    sliding-window-size: 100
    anomaly-threshold: 0.7
    prediction-horizon-minutes: 60
    hooks:
      # 全局开关：关闭后所有 Hook 跳过，业务走确定性规则 / ML 路径
      enabled: true
      # 是否在收到告警时自动触发 alert.analyze Hook
      auto-analyze-alerts: true
      # 周期健康报告 / 自治循环分析间隔（秒）
      analysis-interval-seconds: 45
      auto-execute:
        enabled: true
        ban-ip: true
        kill-entity: true
        clear-lag: true
        set-spawn-rate: true
        kick-player: true
        whitelist: true
        min-confidence: 88
  security:
    autonomy:
      enabled: true
      # ACP Hook 结果在自治决策中占主导（false 时更多依赖确定性规则与内核护栏）
      ai-hook-dominant: true
```

Hook 定义（触发点、绑定的 ACP Agent、提示模板、策略）通过 REST 或 Web/桌面控制台管理：

- 触发点：`alert.analyze`、`health.report`、`autonomy.plan`、`alert.autoAction`、`custom.ask`、`diagnostics.test`
- 策略模式：`SUGGEST_ONLY`（默认，仅生成建议）、`AUTO_APPLY`（满足置信度/严重级别门槛时允许自动处置）
- REST：`GET/POST /api/hooks`、`GET/PUT/DELETE /api/hooks/{id}`、`POST /api/hooks/{id}/test`、`GET /api/hooks/history?limit=50`

ACP Agent 由 Environment Profile 的 `acpAgents` 配置并通过 `AcpEngineService` 启动：

- CLI 预设支持 `claude-code-acp`、`codex-acp` 或自定义命令（`adapterPreset`：`CLAUDE_CODE` / `CODEX` / `CUSTOM`）
- 权限模式：`READ_ONLY`（默认，自动允许 read/search/think 类工具）、`WORKSPACE_WRITE`（拒绝 execute 类工具）、`FULL_ACCESS`
- REST：`GET/POST /api/acp/profiles`、`GET/DELETE /api/acp/profiles/{id}`、`GET /api/acp/agents`、`GET /api/acp/agents/{agentId}`、`POST /api/acp/profiles/{profileId}/agents/{agentId}/start`、`POST /api/acp/agents/{agentId}/stop`、`POST /api/acp/agents/{agentId}/prompt`
- 返回的 Profile 与导出内容均经 `SecretRedactor` 脱敏

完整协议与 Profile 字段见 `docs/ACP.md` 与 `docs/ENV.md`。

### 快速配置示例

**最小化生产配置：**

```yaml
serverguard:
  mode: plugin
  minecraft:
    working-dir: /opt/minecraft
    auto-inject: true
    agent-token: ${SERVERGUARD_AGENT_TOKEN:}
    rcon:
      password: "${RCON_PASSWORD}"
  dashboard:
    api-token: ${SERVERGUARD_API_TOKEN:}
  monitor:
    tps-threshold: 15
    cpu-threshold: 80.0
    memory-threshold: 85.0
  security:
    enabled: true
    super-evolution:
      anti-kill-aura: true
      anti-reach: true
      anti-speed: true
      anti-fly: true
      anti-xray: true
      anti-dupe: true
      # ... 按需启用其他模块
```

**启用全部反作弊模块：**

在 `super-evolution` 节中将所有 `anti-*` 开关设置为 `true`。默认配置中全部模块已默认启用。

### 环境变量参考

| 变量名 | 说明 | 必需 |
|--------|------|------|
| `SERVERGUARD_MODE` | 运行模式（`external` / `plugin`） | 否 |
| `SERVERGUARD_WORKING_DIR` | Minecraft 服务端工作目录（留空自动寻找） | 自动注入时建议 |
| `SERVERGUARD_LOG_PATH` | 引擎日志路径（留空按工作目录自动推导） | 否 |
| `SERVERGUARD_PLUGIN_DIR` | 第三方插件目录（默认 `serverguard/plugins`） | 否 |
| `SERVERGUARD_API_TOKEN` | 桌面客户端 / REST API 访问令牌（对应 `serverguard.dashboard.api-token`；服务模式留空时自动生成并持久化） | 生产环境建议 |
| `SERVERGUARD_AGENT_TOKEN` | Agent 协议 v2 握手认证令牌（对应 `serverguard.minecraft.agent-token`） | 生产环境建议 |
| `SERVERGUARD_AGENT_JAR_PATH` | 兼容的 Agent JAR 路径；通常由内嵌产物释放，无需设置 | 否 |
| `RCON_PASSWORD` | Minecraft RCON 密码 | 是（External 模式） |
| `SERVER_PORT` | HTTP 服务端口（默认 `8080`） | 否 |
| `ALUER_ALERT_SMTP_USERNAME` | SMTP 发件邮箱 | 建议（告警功能） |
| `ALUER_ALERT_SMTP_PASSWORD` | SMTP 密码/授权码 | 建议（告警功能） |
| `ALUER_ALERT_EMAIL_PRIMARY` | 主告警接收邮箱 | 建议（告警功能） |
| `ALUER_ALERT_EMAIL_SECONDARY` | 备用告警接收邮箱 | 否 |
| `ALUER_CLOUDFLARE_ZONE_ID` | Cloudflare Zone ID | 否 |
| `ALUER_CLOUDFLARE_API_KEY` | Cloudflare API Key | 否 |
| `ALUER_CLOUDFLARE_EMAIL` | Cloudflare 账号邮箱 | 否 |
| `ALUER_WEBHOOK_DISCORD` | Discord Webhook URL | 否 |
| `ALUER_WEBHOOK_SLACK` | Slack Webhook URL | 否 |

> 配置 `SERVERGUARD_API_TOKEN` 后，`/api/**` 全部接口（含 `/api/health*`、`/api/hooks`、`/api/acp`、`/api/agents`）需要携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token: <token>`；SSE（如 `/api/console/stream/overview`）通过 `?token=<token>` 传递。桌面端在“设置”页或“连接已有引擎”中填写该令牌。

---

## 命令参考

### Spring Shell CLI 命令

ServerGuard 引擎启动后提供交互式命令行（Spring Shell，默认启用）。主要命令如下（以实际 `help` 输出为准）：

#### 系统状态与管理

| 命令 | 说明 |
|------|------|
| `server status` | 显示引擎运行状态（模式、端口、ACP Hooks、自治与自愈状态等） |
| `tps` | 显示 TPS 性能评估 |
| `memory` | 显示 JVM 内存使用详情 |
| `config reload` | 读取配置文件（部分配置需重启生效） |
| `player kick <player>` | 通过 RCON 踢出玩家 |
| `player ban <player> [reason]` | 通过 RCON 封禁玩家 |
| `player mute <player>` | 通过 RCON 禁言玩家 |
| `world list` | 列出已加载世界及区块/实体数量 |

#### 智能分析与运维终端

| 命令 | 说明 |
|------|------|
| `ai analyze <data>` | 通过 `custom.ask` ACP Hook 分析指定数据（需已配置启用的 Hook 与 ACP Agent） |
| `ask <question>` | 向 ACP Hooks 提问（`custom.ask`） |
| `ai <command>` | 自然语言智能助手（解析为对应运维动作） |
| `status` / `defense` / `security` / `autonomy` / `kernel` / `heal` / `bus` | 查看或管理服务器状态、防御、自治、内核与自愈系统 |
| `metrics` / `audit` / `tasks` / `network` / `alert` | 查看性能指标、安全审计、计划任务、网络分析与告警 |
| `world` / `kick <player>` / `ban <player>` / `unban <player>` | 世界管理、玩家处置与解封 |
| `quarantine <ip>` / `unquarantine <ip>` | 隔离 / 解除隔离高风险 IP |
| `backup` | 备份管理 |
| `help` | 显示全部可用命令 |

#### 无 GUI / CLI 初始化与服务器管理（与桌面端向导、服务器页等价）

| 命令 | 说明 |
|------|------|
| `wizard` | 运行终端初始化向导（Paper 版本/build 选择、下载进度、EULA 展示与交互同意、初始化、启动、RCON 接管；成功后写入 `onboarding.json`） |
| `selfhost versions [--prerelease]` | 列出 Paper 1.17+ 可用版本（推荐/预发布/Java 最低版本） |
| `selfhost builds <version> [--prerelease]` | 列出指定版本构建与 Fill v3 推荐 JVM 参数 |
| `selfhost install --version <v> [--build-id <id>] [--memory-mb <MB>] [--server-port <port>] [--rcon-port <port>] [--server-dir <dir>] [--java-path <path>] [--accept-eula]` | 非交互安装默认实例；`--accept-eula` 表示明确同意 EULA 并继续初始化，否则停在 `EULA_PENDING` |
| `selfhost eula` / `selfhost agree` / `selfhost decline` / `selfhost init` / `selfhost cancel` | 查看 EULA 全文、同意/拒绝、重试初始化、取消下载 |
| `selfhost java-list` / `selfhost java-ensure <major>` / `selfhost java-delete <path>` | 查看本地与 Aluer 托管 Java、下载 Temurin 到 `data/java`、删除托管运行时 |
| `server list` / `server create <id> [--name ...] [--memory-mb ...] [--server-port ...] [--rcon-port ...] [--paper-version ...]` | 列出 / 创建实例 |
| `server edit <id> [--name ...] [--memory-mb ...] [--server-port ...] [--rcon-port ...] [--auto-start true/false] [--jvm-flags ...]` / `server delete <id> [--delete-files]` / `server default <id>` | 修改 / 删除实例 / 设为默认实例 |
| `server start\|stop\|restart <id>` | 启动 / 停止 / 重启实例并重新接管 RCON |
| `server download <id> --version <v> [--build-id ...]` / `server version <id> --version <v>` / `server cancel <id>` | 首次下载 / 切换版本（保留世界与配置，失败回滚）/ 取消下载 |
| `server eula <id> agree\|decline` / `server init <id>` | 同意或拒绝实例 EULA / 初始化实例 |
| `server console <id> <command>` / `server history <id> [--limit N]` | 执行服务端控制台命令 / 查看实例控制台日志历史 |
| `server broadcast <id> <message>` | 以服务器身份向全体玩家广播（`say`） |
| `server players <id>` | 解析 `list` 显示在线玩家 |
| `server action <id> <player> <action> [reason] [value]` | 原生玩家操作：`kick` / `ban` / `ban-ip` / `pardon` / `pardon-ip` / `op` / `deop` / `whitelist-add` / `whitelist-remove` / `kill` / `gamemode` / `teleport` |
| `server config <id>` / `server config-set <id> <key> <value> [--restart]` | 查看/修改 `server.properties`（MOTD 简介、`online-mode` 正版验证、难度、白名单、最大玩家数、视距、资源包等；`--restart` 保存后自动重启生效） |
| `server icon <id> <pngPath> [--restart]` / `server icon-delete <id> [--restart]` | 上传/删除服务器图标 `server-icon.png`（必须为 64×64 PNG，≤ 512 KB） |
| `server whitelist <id> on\|off\|list` | 白名单开关与查看 |
| `server ban\|kick <id> <player> [reason]` | 常用玩家操作的快捷命令 |

#### ACP、配置中心、日志、Agent 与自动化规则（与管理页面等价）

| 命令 | 说明 |
|------|------|
| `acp integrations` | 检测本机 Claude Code / Codex CLI 与 ACP 适配器、npx 可用性与一键连接方式 |
| `acp connect <CLAUDE_CODE\|CODEX> [--permission-mode ...] [--workspace-dir ...] [--profile-id ...] [--agent-id ...]` | 一键连接并启动系统 ACP Agent（缺失适配器时经 npx 自动拉取，缓存位于 `data/npm-cache`） |
| `acp profiles` / `acp profile <id>` / `acp profile-save <json>` / `acp profile-delete <id>` | 查看（密钥脱敏）/保存/删除 Environment Profile |
| `acp agents` / `acp agent-start <profileId> <agentId>` / `acp agent-stop <agentId>` / `acp prompt <agentId> <text> [--timeout-seconds N]` | 查看、启停 ACP Agent 并发送 Prompt |
| `config list [--group <key>] [--search <关键字>]` / `config get <path>` / `config set <path> <value>` / `config apply <json>` | 配置中心：列出、查看或修改配置并保存到 `data/config/aluer.yml`，返回实时生效与需重启项（密钥不回显） |
| `log history [--limit N] [--level DEBUG|INFO|WARN|ERROR] [--source ...] [--instance <id>] [--query ...]` / `log verbose [on|off]` | 查询历史日志（可按实例/级别/来源/关键字过滤）与切换 DEBUG/TRACE 详细日志（实时日志直接输出在终端） |
| `agent list` / `agent show <id>` / `agent events <id> [--limit N]` / `agent command <id> <COMMAND> [--target ...] [--reason ...] [--params-json ...]` | 查看 Minecraft 插件 Agent 与下发受控命令 |
| `hook list` / `hook history [--limit N]` / `hook test <id>` / `hook delete <id>` | 查看 ACP Hook 定义与运行历史、测试触发、删除 |
| `api <GET\|POST\|PUT\|DELETE\|PATCH> </api/路径> [JSON]` | 通用本地 API 调用（自动附带本机端口与 API 令牌），用于调用总览、防护模式、快捷操作、网络隔离、模块和审计等管理接口 |

#### 系统自检

| 命令 | 说明 |
|------|------|
| `test all` | 运行全部系统自检 |
| `test quick` | 快速自检（配置、RCON、邮件） |
| `test config` | 测试配置 |
| `test rcon` | 测试 RCON 连接 |
| `test process` / `test resource` / `test connection` | 测试进程 / 资源 / 连接监控 |
| `test email` / `test email send` | 测试邮件服务 / 发送测试邮件 |
| `test autoexecute` | 查看自动执行配置 |
| `test simulate attack` | 模拟攻击测试 |
| `test rcon exec <command>` | 通过 RCON 执行命令 |

> 旧版文档中列出的 `ai status`、`ai report`、`modules list|enable|disable`、`whitelist`、`save-all`、`clear-lag` 等命令在当前 Spring Shell 实现中不存在；对应能力请使用 `server status`、`config reload`、Web/桌面控制台模块页或 Agent 命令接口。

### Minecraft 游戏内命令（Agent 插件）

Agent 插件（`plugins/AluerServerGuard/`）注册以下 7 个 Bukkit 命令（权限见 `plugin.yml`）：

| 命令 | 权限 | 说明 |
|------|------|------|
| `/aluer` | `aluer.admin` | 主控命令；`status` 查看 Agent 连接状态/TPS/在线人数，`scan <玩家>` 查看玩家位置/IP/Ping/OP/飞行状态，`info` 显示版本与 Agent ID，无参数显示帮助 |
| `/aluerstatus` | `aluer.status` | 查看 Agent 连接状态、TPS 与在线人数 |
| `/aluerplayers` | `aluer.status` | 列出在线玩家、IP 与延迟 |
| `/aluerblock <player\|ip> <目标> [理由]` | `aluer.admin` | 封禁玩家或 IP |
| `/aluerunblock <player\|ip> <目标>` | `aluer.admin` | 解封玩家或 IP |
| `/aluerscan <玩家>` | `aluer.admin` | 扫描指定在线玩家 |
| `/aluerwhitelist <on\|off\|status>` | `aluer.admin` | 启用/关闭/查询白名单 |

---

## 控制台使用

### 无头服务模式与远程桌面连接

Web 控制台已移除，远程管理统一使用 Aluer 桌面客户端。无头服务器执行：

```bash
SVC=1 java -jar dist/aluer-serverutility.jar
```

服务模式会自动选择 `server` Profile，默认监听 `0.0.0.0:8080`、启用自托管并关闭交互式 Shell；未配置 `SERVERGUARD_API_TOKEN` 时会在首次启动生成随机令牌并持久化到 `<Aluer目录>/data/state/service-token`（0600 权限），重启复用。启动完成后标准输出会打印：

- 远程引擎地址（自动列出可用局域网 IPv4 地址与端口，同时给出本机回环地址）；
- 访问令牌与令牌来源；
- 连接步骤与防火墙提示。

在另一台机器打开 Aluer 桌面端，进入首次向导或设置页的“连接已有引擎”，填写上面的地址与令牌：

- 远程引擎未初始化且启用了自托管时，向导会继续进入平台/版本/Java/EULA/下载/初始化流程，所有操作都在远程主机执行；
- 远程已有受管实例或未启用自托管时，连接后直接进入服务器管理界面；
- 桌面端会保存远程连接设置，重启后继续连接该远程引擎；设置页可随时修改地址/令牌并“测试连接 / 保存并应用”；
- 远程引擎部署完成后的日志、任务进度、服务器配置、插件/模组、Geyser 与玩家管理均通过远程 API/SSE 完成。

### Aluer 桌面端

桌面端使用 Compose Multiplatform 和 Material 3，与 Spring Boot 引擎、Spring Shell 运行在同一进程。主界面是双栏布局：

- 左侧是导航：Aluer 标记、“控制台”标题、引擎连接状态、搜索框，以及按“运行 / 自动化 / 安全 / 排障 / 系统”分组的页面入口。
- 右侧顶部显示当前页面标题、说明、连接状态和刷新操作；溢出菜单可切换深浅主题、自动刷新和刷新间隔。
- 页面包括：总览、服务器、Agent 列表、ACP 助手、自动化规则、环境配置、防护模块、网络、审计、日志、设置。

各页面的职责：

- **总览**：先显示服务端是否运行、活跃告警数和风险分，再展示 TPS、在线玩家、CPU、内存、连接数、防护模式、内存趋势、健康组件和快捷操作。
- **服务器**：实例列表、控制台、配置、插件/模组、玩家操作、部署状态和 EULA。
- **Agent 列表**：Minecraft Agent 与 ACP Agent 的连接状态和命令入口。
- **ACP 助手**：连接本机 Claude Code、Codex 等 ACP Agent，管理提示词和配置。
- **自动化规则**：Hook 定义、触发条件和运行历史。
- **环境配置**：工作区、变量和 ACP 所需环境；敏感字段只显示占位值。
- **防护模块 / 网络 / 审计**：模块活动强度、风险 IP 与隔离、告警与审计记录。
- **日志**：引擎、服务端、安装器、ACP 和桌面端日志的合并视图。
- **设置**：引擎连接、主题、刷新间隔、引擎配置和连接诊断。

启动方式：

```bash
# 有图形环境时默认启动桌面端和 Spring Shell
./aluer
java -jar dist/aluer-serverutility.jar

# 显式指定运行形态
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
```

有显示环境时默认进入 `desktop`；无显示环境有 TTY 进入 `cli`，无 TTY 进入 `server`。`--headless`、`--gui`、`--cli` 仍可用于覆盖默认选择。关闭桌面窗口会关闭 Spring 上下文和受管服务端并退出进程。

界面设置保存在 `<Aluer目录>/data/desktop-settings.json`（权限 0600）；部署标记在 `data/onboarding.json`，实例状态在 `data/state/instances.json`，引擎配置在 `data/config/aluer.yml`。令牌和密码不会以明文显示。网页控制台已移除，REST、SSE 和 Agent 接口仍然保留。

### SSH 网关

引擎保留 SSH 网关服务（`serverguard.dashboard.ssh-gateway.*`）及 `/api/console/ssh/*` 接口，用于远程运维会话。配置示例：

```yaml
serverguard:
  dashboard:
    api-token: ${SERVERGUARD_API_TOKEN:}
    ssh-gateway:
      enabled: true
      session-timeout-minutes: 30
      max-sessions: 6
      command-timeout-seconds: 25
      strict-host-key-checking: false
      allow-private-key-paste: true
      require-engine-handshake: true
      handshake-ttl-seconds: 30
```

当前 Material 3 控制台导航未内置独立 SSH 页面，可通过运维接口（`/api/console/ssh/handshake`、`/api/console/ssh/connect`、`/api/console/ssh/execute` 等）或后续扩展页面使用；所有 `/api/console/ssh/*` 请求受 `api-token` 保护。

---

## 告警与通知

### 告警渠道

| 渠道 | 配置 | 说明 |
|------|------|------|
| 邮件 | `serverguard.alert.email.*` | SMTP 邮件通知 |
| Discord | `serverguard.webhook.discord-url` | Discord Webhook |
| Slack | `serverguard.webhook.slack-url` | Slack Webhook |
| 控制台 | 默认启用 | Spring Shell/日志输出 |
| 桌面客户端 | `serverguard.dashboard.enabled` | 通过 SSE 实时推送与远程管理 |
| ACP Hook 分析 | `serverguard.ai.hooks.*` + Hook 定义 | 告警深度分析（`alert.analyze`）与自动处置建议（`alert.autoAction`） |

### 告警级别

| 级别 | 说明 | 自动响应 |
|------|------|---------|
| INFO | 信息性通知 | 无 |
| WARNING | 潜在威胁 | 记录日志 |
| CRITICAL | 严重威胁 | 自动防御（如配置） |
| EMERGENCY | 紧急情况 | 全自动响应 + 通知 |

### 邮件告警配置

```yaml
serverguard:
  alert:
    enabled: true
    email:
      smtp-host: smtp.qq.com        # QQ邮箱
      smtp-port: 587
      username: "your-email@qq.com"
      password: "授权码（非密码）"
      to:
        - "admin@example.com"
        - "backup-admin@example.com"
      rate-limit:
        per-type-seconds: 300       # 同类型告警 5 分钟内只发一次
        max-emails-per-minute: 10   # 每分钟最多 10 封
```

**QQ 邮箱 SMTP 配置步骤：**
1. 登录 QQ 邮箱
2. 设置 -> 账户 -> POP3/IMAP/SMTP 服务
3. 开启 SMTP 服务
4. 获取授权码（不是 QQ 密码）
5. 将授权码填入 `password` 字段

---

## 故障排查

### 常见问题与解决方案

#### 1. Agent 无法连接到 Aluer

**症状**：Minecraft 控制台显示连接失败，或引擎日志出现升级提示 / 握手失败

**排查步骤**：
1. 确认 Aluer 引擎已启动，并检查桌面端或日志页的连接状态
2. 确认端口 8080 未被占用：`netstat -tlnp | grep 8080`
3. 确认 `plugins/AluerServerGuard/config.yml` 中 `server-url` 为 `ws://<引擎地址>:8080/agent/v2`（旧 `/agent` 已废弃，连接会返回 `LEGACY_PROTOCOL` 并关闭）
4. 确认服务端使用的是当前 Aluer 版本释放的 Agent（`<AluerDir>/tools/` 或服务端的 `plugins/`、`mods/`）；旧版 Agent 需随引擎一起升级
5. 确认 `config.yml` 中 `token` 与引擎 `serverguard.minecraft.agent-token` / `SERVERGUARD_AGENT_TOKEN` 一致，否则握手返回 `AUTH_FAILED`
6. 查看 Aluer 日志或调用 `GET /api/agents` 确认连接状态
7. 检查防火墙是否阻止了连接

#### 2. ACP Hooks / ACP Agent 不可用

**症状**：日志提示 Hook 跳过、ACP Agent 未运行，或 `POST /api/acp/agents/{agentId}/prompt` 返回错误

**排查步骤**：
1. 确认 `serverguard.ai.hooks.enabled=true`（以及需要自动分析的 `auto-analyze-alerts`）
2. 在 Web/桌面控制台“Hooks”页检查 Hook 定义是否启用、是否绑定了存在的 `agentId`
3. 在 `GET /api/hooks/history` 查看 `error` / `skippedReason`，并用 `POST /api/hooks/{id}/test` 触发诊断测试
4. 在 `GET /api/acp/profiles` 检查 Environment Profile 的 `acpAgents` 配置（命令/参数/工作区/权限模式），确认本机已安装 `claude-code-acp`、`codex-acp` 或自定义命令
5. 在“ACP”页或 `GET /api/acp/agents` 确认 Agent 已启动；查看引擎日志中的 ACP 进程初始化与 stderr 输出
6. 未配置 Hook 或 ACP Agent 时系统会自动退化到规则 + ML 路径，这是预期行为

#### 3. 访问控制台或 API 返回 401

**症状**：桌面客户端或接口请求返回 `{"status":"error","message":"unauthorized: missing or invalid API token"}`

**排查步骤**：
1. 确认引擎是否配置了 `SERVERGUARD_API_TOKEN` / `serverguard.dashboard.api-token`
2. REST 请求携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token: <token>`
3. SSE 连接在 URL 中携带 `?token=<token>`
4. 在桌面端“设置”或“连接已有引擎”中填写相同令牌并测试连接
5. 健康检查探针（K8s 等）同样受保护，需配置对应请求头

#### 4. TPS 持续偏低

**症状**：告警 "Low TPS" 频繁触发

**排查步骤**：
1. 使用 `/aluer status` 查看实时 TPS 与在线人数
2. 检查实体数量与区块加载情况
3. 通过引擎 `clear-lag` 处置命令或控制台快捷动作清理掉落物
4. 调整 `entity-count-enforcer` 阈值
5. 检查 `redstone-update-limiter` 是否启用

#### 5. 误判/误封

**症状**：正常玩家被标记为作弊

**排查步骤**：
1. 执行 `ai analyze <数据>`（需已配置 `custom.ask` Hook 与 ACP Agent）获取分析结果
2. 检查该玩家触发了哪些检测模块
3. 调整对应模块的检测阈值
4. 将玩家加入白名单（临时方案）
5. 查看 `GET /api/hooks/history` 中告警分析记录以了解误判原因

#### 6. 构建或测试失败

**症状**：`./gradlew test` 或 `./gradlew :aluer:bootJar :agent-plugin:jar` 失败

**排查步骤**：
1. 确认 Java 版本：`java -version`（需要 JDK 21；可显式指定 `JAVA_HOME=/path/to/jdk-21`）
2. 清理构建缓存：`./gradlew clean`
3. 检查阿里云镜像与 PaperMC / CodeMC 仓库网络连通性（配置见 `settings.gradle.kts` 与 `gradle/wrapper/gradle-wrapper.properties`）
4. 使用 `./gradlew clean test --console=plain` 查看完整失败堆栈；详情参考 `docs/GRADLE_BUILD.md`

---

## 性能调优

### TPS 优化

```yaml
serverguard:
  monitor:
    tps-threshold: 15          # 根据服务器性能调整

  security:
    super-evolution:
      # 在低性能服务器上可选择性禁用高开销模块
      entity-count-enforcer: true     # 自动清理过多实体
      redstone-update-limiter: true   # 限制红石更新
      chunk-load-rate-limiter: true   # 限制区块加载
```

### 内存优化

```yaml
serverguard:
  minecraft:
    java-opts: -Xms4G -Xmx4G  # 根据实际内存调整

  monitor:
    memory-threshold: 85.0     # 内存告警阈值

  ai:
    sliding-window-size: 100   # 减小窗口降低内存占用
```

### AI 性能调优

```yaml
serverguard:
  ai:
    use-isolation-forest: true   # 隔离森林（轻量）
    use-prediction: false        # 在低配服务器上关闭预测
    sliding-window-size: 50      # 减小窗口提高响应速度
    anomaly-threshold: 0.8       # 提高阈值减少误报
    hooks:
      analysis-interval-seconds: 90   # 降低 Hook 分析频率

  security:
    autonomy:
      loop-interval-seconds: 60   # 增大间隔降低 CPU 占用
      max-actions-per-hour: 5     # 限制自动操作频率
```

> ACP Agent 为独立子进程，其 CPU/内存消耗不计入引擎 JVM；高频率 Hook 触发会增加子进程负载，可通过 `analysis-interval-seconds` 与 Hook 策略的 `cooldownSeconds`/`maxConcurrentRuns` 控制。

### 大型服务器推荐配置（100+ 玩家）

```yaml
serverguard:
  monitor:
    tps-threshold: 18            # 更严格的 TPS 阈值
    connection-threshold: 200    # 更高的连接阈值

  security:
    autonomy:
      loop-interval-seconds: 60
    minecraft-defense:
      login-burst-threshold: 30   # 允许更高的登录突发
      bot-swarm-threshold: 30
    ddos-defense:
      syn-flood-threshold: 300
      minecraft-status-threshold: 50

  ai:
    sliding-window-size: 200     # 更大的分析窗口
    hooks:
      analysis-interval-seconds: 120  # 降低 Hook 分析频率
```

### 小型服务器推荐配置（< 20 玩家）

```yaml
serverguard:
  monitor:
    tps-threshold: 12
    cpu-threshold: 90.0

  ai:
    use-prediction: false        # 关闭预测功能节省资源
    sliding-window-size: 50

  security:
    super-evolution:
      # 低资源消耗模块全部启用
      anti-kill-aura: true
      anti-reach: true
      anti-speed: true
      anti-fly: true
      anti-xray: true
      # ... 按需开启
```

---

## 常见问题

### Q1: Agent Plugin 模式和 External 模式如何选择？

**A**: 如果服务器可以安装插件，强烈推荐 Agent Plugin 模式。该模式通过协议 v2 WebSocket 实时通信，能够获取完整 Bukkit 事件数据，检测精度和实时性远超 External 模式，并支持即时拦截与命令下发。External 模式适用于无法安装插件或仅需要基础监控的场景。

### Q2: ACP Hooks 是必需的吗？不配置有什么影响？

**A**: 不是必需的。系统不内置任何大模型 API 调用，智能分析能力完全由 ACP Hooks 提供。未配置 Hook 或未启动 ACP Agent 时，系统自动退化为确定性规则引擎 + ML 模式，所有反作弊、网络防护、自愈等模块正常工作；配置 Environment Profile 与 Hook 后，可额外获得告警深度分析、健康报告、自治决策与自由问答能力。可在 `serverguard.ai.hooks.enabled: false` 全局关闭。

### Q3: 如何只启用反作弊功能？

**A**: 在 `application.yml` 的 `super-evolution` 节中，将不需要的模块开关设置为 `false`，仅保留 `anti-*` 相关的反作弊开关；同时可在控制台“模块”页查看已注册模块与实时信号。

### Q4: 误封了玩家怎么办？

**A**:
1. 使用 `/aluerunblock player <玩家>` 命令或 `unban <player>` 立即解封
2. 在桌面端“Agent 列表”页或通过 `ai analyze <数据>`（需配置 `custom.ask` Hook）查看分析结果
3. 调整对应模块的检测阈值或暂时禁用
4. 确保 `self-healing.dry-run: true` 在测试阶段启用（干燥运行不会实际执行封锁）
5. 核查 Hook 策略：`SUGGEST_ONLY` 模式不会自动执行处置动作，`AUTO_APPLY` 需同时满足置信度与严重级别门槛

### Q5: 系统对服务器性能影响有多大？

**A**: 在 Agent Plugin 模式下，插件部分内存占用约几十 MB，外部引擎约 200 MB；在 50 人服务器上，引擎 CPU 额外开销约 5-10%。External 模式下对 Minecraft 进程零影响，但检测能力有限。ACP Agent 仅在 Hook 触发时按配置启动/调用，负载取决于所选 Agent 与触发频率。

### Q6: 如何更新到最新版本？

**A**:
1. 备份当前配置 `data/config/aluer.yml` 和服务端世界
2. 拉取最新代码或下载新的 `aluer-serverutility.jar`
3. 重新生成产物：`./gradlew dist`（或从 Release 下载）
4. 停止旧版本和运行中的服务端，替换 `aluer-serverutility.jar` 后重新启动；Agent 会在部署或启动时从新产物释放，无需单独替换
5. 核对新版本新增或变化的配置项（关注 `serverguard.minecraft.agent-token`、`serverguard.dashboard.api-token`）

### Q7: 日志文件在哪里？

**A**:
- ServerGuard 引擎日志：`${SERVERGUARD_LOG_DIR:-<Aluer目录>/data/logs}/serverguard.log`（滚动保留 30 天；日志页实时查看全部来源并支持 Verbose）
- Minecraft 服务器日志：`/opt/minecraft/logs/latest.log`
- Agent 启动日志：Minecraft 服务端控制台与日志（`plugins/AluerServerGuard/` 配置目录）
- 告警报告：`./reports/`（可在 `serverguard.report.dir` 配置）

### Q8: 支持哪些 Minecraft 版本？

**A**: 当前基于 PaperMC API 1.21.1-R0.1-SNAPSHOT 编译，Agent 插件通过平台抽象层与反射兼容层（`BukkitCompat`）适配 Spigot / Paper / Purpur / Pufferfish / Folia，覆盖 Minecraft 1.12.2 及以上；其他平台（代理端/模组加载器）需要独立适配器。旧版插件连接 `/agent` 会收到升级提示，必须使用新协议 v2 插件。

### Q9: 如何保护控制台和 REST API 不被未授权访问？

**A**: 配置环境变量 `SERVERGUARD_API_TOKEN`（或 `serverguard.dashboard.api-token`），重启后所有 `/api/**` 请求都需要携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token`，SSE 使用 `?token=`；同时在 Agent 插件 `config.yml` 与引擎端配置一致的 `SERVERGUARD_AGENT_TOKEN`，并通过防火墙/反向代理限制 8080、25575 等端口暴露范围。

---

## 技术支持

- 项目文档：`docs/` 目录
- ACP 与 Hooks：`docs/ACP.md`
- Environment Manager：`docs/ENV.md`
- Agent 协议 v2：`docs/AGENT_PROTOCOL.md`
- 架构说明：`docs/ARCHITECTURE.md`
- Gradle 构建：`docs/GRADLE_BUILD.md`
- 开发规范：`CLAUDE.md`
- 项目结构：`README.md`
