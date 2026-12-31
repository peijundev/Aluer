# Aluer ServerUtility V5.2 -- 用户手册

## 目录

1. [系统简介](#系统简介)
2. [功能特性概览](#功能特性概览)
3. [安装部署](#安装部署)
4. [配置说明](#配置说明)
5. [命令参考](#命令参考)
6. [控制台使用](#控制台使用)
7. [告警与通知](#告警与通知)
8. [故障排查](#故障排查)
9. [性能调优](#性能调优)
10. [常见问题](#常见问题)

---

## 系统简介

Aluer ServerUtility 是一款面向 Minecraft PaperMC 服务器的全方位安全防护系统。当前版本采用 Gradle 多模块架构，核心由 Kotlin 与 Java 21 混编实现，提供两种运行模式：

- **Agent Plugin 模式（推荐）**：Minecraft 服务端加载独立插件 `serverguard-agent.jar`（Kotlin 重写，含 8 个事件监听器、`AgentClient`、`BukkitCommandBridge` 与 7 个游戏内命令），经协议 v2 WebSocket（`/agent/v2`）与外部分析引擎双向通信。插件负责事件采集、即时拦截与命令执行，引擎负责检测、分析、自动处置与界面展示。
- **External 外部监控模式**：引擎以独立进程运行，通过 RCON 和日志监控进行外部防护，无需安装插件。

系统包含反作弊、纵深防御、网络安全、服务器漏洞防护、聊天安全、主机安全、ML 行为分析、ACP Hooks 智能分析、Environment Manager 与自愈编排等能力，并提供 Material 3 风格的 Web 控制台（`web-console/`）与 Compose Multiplatform 桌面客户端（`:desktop`）。

---

## 功能特性概览

### 核心功能

| 功能 | 说明 |
|------|------|
| AI 行为分析 | 基于 Isolation Forest 的异常检测、时间序列预测、香农熵画像与 FFT 频谱分析 |
| ACP Hooks 智能分析 | 告警分析、健康报告、自治决策与自由问答统一经 ACP Hooks 调度本机 ACP Agent 执行（如 `claude-code-acp`、`codex-acp` 或自定义命令）；未配置时自动走确定性规则与 ML 路径 |
| ACP Agent 运行时 | 引擎内置 `agent-acp` 客户端，按 Environment Profile 以子进程方式启动并管理 ACP Agent，支持权限模式与路径沙箱 |
| Environment Manager | 统一管理 Environment Profile、`.env` 解析与变量注入、密钥脱敏、工作区上下文、Minecraft 环境快照与就绪检查 |
| 全量反作弊 | 覆盖 Meteor Client 各类 hack 模块的反作弊检测，融合 Grim / NoCheatPlus 开源算法 |
| DDoS 防御 | 多层协同防御（SYN/UDP/ICMP/HTTP/Minecraft 专属） |
| 自愈系统 | TPS/CPU/内存异常自动恢复，自动白名单、自动备份 |
| Web 控制台 | Material 3 设计语言（React 19 + Vite 6），支持总览、Agents、ACP、Hooks、环境、模块、网络、审计与设置 |
| GUI + CLI（合并） | Compose Multiplatform + Material 3 GUI 已合并入 Aluer 本体 `serverguard.jar`；同一进程同时提供 Spring Boot 终端（Spring Shell）与 GUI，支持首次自托管向导、全量日志页；无显示环境自动仅 CLI |
| 邮件告警 | SMTP 邮件通知，支持速率限制和多收件人 |
| 备份管理 | 定时全量/增量备份，完整性校验（SHA-256） |
| 定时任务 | 每日重启/清 lag/周备份，全自动调度 |
| 聊天过滤 | 广告/钓鱼/洪水/敏感词检测，自动禁言/踢出 |
| 接口访问控制 | 配置 `serverguard.dashboard.api-token`（`SERVERGUARD_API_TOKEN`）后，`/api/**` 需携带令牌访问 |

---

## 安装部署

### 环境要求

| 依赖 | 最低版本 | 说明 |
|------|---------|------|
| Java JDK | 21 | 编译和运行（构建使用 JDK 21 工具链） |
| Gradle | 8.14.3（Wrapper） | 仓库自带 `gradlew`，Gradle 发行包与 Maven 依赖优先走阿里云镜像 |
| Node.js / npm | Node 20 推荐 | 仅在构建 `web-console/` 时需要（`npm ci && npm run build`） |
| PaperMC | 1.21.1 | Minecraft 服务端（Agent 模式；编译基于 PaperMC API 1.21.1-R0.1-SNAPSHOT） |
| 操作系统 | Linux (推荐) / Windows / macOS | 64 位；单个 `serverguard.jar` 内含 GUI 与 CLI，有图形环境显示 GUI，无图形环境自动 CLI |
| 内存 | 512 MB 可用 | 引擎 JVM 占用约 200MB（视模块启用情况浮动） |
| 磁盘 | 100 MB | 不含日志和备份 |

> 旧 Maven 构建（根目录 `pom.xml`、`apache-maven-3.9.6/`、`mvn` 命令）已移除，当前仅使用 Gradle 多模块构建，详见 `docs/GRADLE_BUILD.md`。

### 方式一：Agent Plugin 模式（推荐）

**步骤 1：获取构建产物**

从源码构建（在项目根目录执行）：

```bash
# 1) 先构建 Web 控制台，产物输出到 engine-server/src/main/resources/static
cd web-console
npm ci
npm run build
cd ..

# 2) 全量测试（以实际输出为准，覆盖所有模块）
./gradlew clean test

# 3) 打包引擎 fat jar 与独立 Agent 插件 JAR
./gradlew :aluer:bootJar :agent-plugin:jar
```

产物位置：
- 引擎：`engine-server/build/libs/serverguard.jar`
- Agent 插件：`agent-plugin/build/libs/serverguard-agent.jar`

也可从 GitHub Release 下载唯一自包含产物 `aluer-serverutility.jar`（内含 GUI、CLI、Web 控制台与全部平台 Agent，启动/部署时自动释放到 `<AluerDir>/tools/`）。

**步骤 2：安装 Agent 插件**

```bash
mkdir -p /opt/minecraft/plugins/AluerServerGuard
cp agent-plugin/build/libs/serverguard-agent.jar /opt/minecraft/plugins/serverguard-agent.jar
```

引擎也支持自动注入：配置 `serverguard.minecraft.auto-inject=true`（默认开启）与 `serverguard.minecraft.working-dir` 后，`AgentDeployService` 会在启动时复制独立的 `serverguard-agent.jar` 到 `workingDir/plugins/`，并校验 SHA-256、写出 `.sha256` 边车文件。待部署 JAR 的查找顺序为：`serverguard.minecraft.agent-jar-path`（配置后仅使用该路径）→ 系统属性 `serverguard.agent.jar` → 环境变量 `SERVERGUARD_AGENT_JAR_PATH` → 引擎 JAR 同级目录 `serverguard-agent.jar` → 当前工作目录与 `agent-plugin/build/libs/serverguard-agent.jar`。

**步骤 3：创建 Agent 配置** `/opt/minecraft/plugins/AluerServerGuard/config.yml`：

```yaml
# 协议 v2 WebSocket 地址（必须为 ws:// 或 wss://；插件连接时自动追加 ?agentId=<agent-id>）
server-url: ws://localhost:8080/agent/v2
# 与引擎 serverguard.minecraft.agent-token / SERVERGUARD_AGENT_TOKEN 一致；引擎未启用校验时留空
token: ""
# 留空首次启用自动生成 UUID 并写回本文件，建议生成后保持固定
agent-id: ""
log-outbound: true
heartbeat-seconds: 15
reconnect-min-seconds: 5
reconnect-max-seconds: 60
queue-capacity: 500
```

**步骤 4：配置环境变量（可选但推荐）**

```bash
# Web 控制台 / REST API 访问令牌（生产环境建议配置）
export SERVERGUARD_API_TOKEN="your-strong-api-token"
# Agent 协议 v2 握手认证令牌（与插件 config.yml 的 token 保持一致）
export SERVERGUARD_AGENT_TOKEN="your-strong-agent-token"
# 邮件告警（可选）
export ALUER_ALERT_SMTP_USERNAME="your-email@qq.com"
export ALUER_ALERT_SMTP_PASSWORD="your-smtp-password"
export ALUER_ALERT_EMAIL_PRIMARY="admin@example.com"
# External 模式所需 RCON 密码
export RCON_PASSWORD="your-rcon-password"
```

**步骤 5：启动 ServerGuard 引擎**

```bash
java -jar engine-server/build/libs/serverguard.jar
```

引擎启动日志会输出 Web 控制台地址与协议 v2 端点（`ws://0.0.0.0:8080/agent/v2`）。

**步骤 6：启动 Minecraft 服务器**

```bash
cd /opt/minecraft
java -Xms4G -Xmx4G -jar paper-1.21.1.jar nogui
```

**验证安装成功：**

查看 Minecraft 控制台输出，应看到 Agent 插件启动日志（Aluer ServerUtility Agent v6.0.0，协议 v2）以及连接/握手结果。

查看 ServerGuard 引擎日志，或调用 Agent 管理接口（配置了 API 令牌时需携带 `Authorization: Bearer <token>`）：

```bash
curl -H "Authorization: Bearer $SERVERGUARD_API_TOKEN" http://localhost:8080/api/agents
```

返回的 `connected`、`connectedIds` 与 `items` 应包含对应 Agent；在 Web 控制台“Agents”页面也可查看实时状态。

### 方式二：External 外部监控模式

**步骤 1：获取引擎 JAR**

按方式一的步骤 1 构建 `engine-server/build/libs/serverguard.jar` 或下载 Release 产物。

**步骤 2：配置 `application.yml`（或环境变量）**

```yaml
serverguard:
  mode: external
  minecraft:
    working-dir: /opt/minecraft
    rcon:
      enabled: true
      host: localhost
      port: 25575
      password: "${RCON_PASSWORD}"
    process-name: ""
```

**步骤 3：在 Minecraft `server.properties` 中启用 RCON**

```properties
enable-rcon=true
rcon.port=25575
rcon.password=your-rcon-password-here
```

**步骤 4：启动 ServerGuard**

```bash
java -jar engine-server/build/libs/serverguard.jar
```

### 方式三：Aluer 本体（GUI + CLI 合一，推荐一站式本机使用）

Aluer 的 GUI 与 Spring Boot CLI 已合并为同一个可执行 JAR；发布产物仅两个：`dist/serverguard.jar`（Aluer 本体）与 `dist/serverguard-agent.jar`（Agent 插件）。

- 在终端运行 `./aluer`，或先执行 `./gradlew dist` 后运行 `java -jar dist/aluer-serverutility.jar`：
  - 入口为标准 Spring Boot 主类 `com.aluer.ServerGuardApplication`，按 Spring Profile 决定形态：`desktop`（Compose GUI + Spring Shell 终端）、`cli`（仅交互式 Spring Shell）、`server`（无头 Web 服务，默认关闭交互式 Shell）；可用 `--spring.profiles.active=...` 显式指定，`dev` 可与三者组合；
  - `desktop` Profile 下，容器内高优先级 `ApplicationRunner` 在独立线程打开 Compose GUI 并自动连接同进程引擎（实际端口与 API 令牌），主线程进入标准 Spring Shell 提示符；监控与自托管恢复在 Shell 之前完成；
  - 有图形显示环境时默认 `desktop`；无 X11/Wayland 显示环境（`DISPLAY` 与 `WAYLAND_DISPLAY` 均为空）或设置环境变量 `GUI=0`（也支持 `GUI=false` / `ALUER_GUI=0`）时禁用 GUI，由 CLI 负责首次初始化：无显示且有 TTY 时选 `cli`，无 TTY 时选 `server`；`GUI=0` 明确强制 `cli`；旧的 `--headless` / `--no-gui` / `--cli` / `--gui` 参数仍兼容并映射到对应 Profile（显式 `--spring.profiles.active` 仍最高优先）；
  - `cli` Profile 首次启动（onboarding 未完成且实例未初始化）时，在 Spring Shell 之前自动运行终端初始化向导（与 GUI 向导等价：启用自托管 → 选择 Paper 1.17+ 版本/build → 下载进度 → 展示 EULA 并要求输入 `agree`/`decline` → 自动初始化/注入 Agent/启动/RCON 接管 → 写入 `data/onboarding.json`）。非交互终端会跳过并提示改用 `wizard` 或 `selfhost install --version <版本> --accept-eula`；`ALUER_CLI_WIZARD=always|never` 可覆盖自动策略；
  - 关闭 GUI 窗口后关闭 Spring 上下文（含受管 Paper 服务端）并退出；
- **首次启动部署向导**：欢迎页提供“部署本地服务端”和“连接已有引擎”入口，进入部署后先选择服务端品牌（Paper / Purpur / Folia / Leaves / Leaf / Velocity / Fabric / Forge / NeoForge），再选择版本与构建/加载器。所有 Aluer 数据位于 `<Aluer所在目录>/data`（配置/状态/日志/缓存/环境 Profile/托管 Java/npm 缓存/报告），服务端实例位于 `<Aluer所在目录>/server/<实例ID>`（默认实例 `default`）；旧 `~/.aluer` 会自动迁移。部署流程：
  1. 选择平台后加载上游目录（Paper/Folia/Velocity Fill v3、Purpur API、Fabric Meta、Forge/NeoForge Maven；支持预发布开关）；同时自动检测系统 Java 并列出可用运行时，可选择本次部署使用的 Java（留空自动选择，缺少兼容 Java 时自动下载 Temurin 到 `data/java`）；
  2. 下载服务端/安装器并校验完整性（Forge/NeoForge 进入 `INSTALLING` 执行 `--installServer`），GUI 黑色安装终端实时显示安装日志与进度；
  3. 需要 Mojang EULA 的平台展示官方 EULA 正文，用户勾选同意后写入 `eula.txt`；选择“退出”不写 `eula.txt`、不初始化并关闭应用；Velocity 无需 EULA 自动跳过；
  4. 自动初始化服务端：写入 `server.properties`（开启 RCON、端口与随机强密码）或 `velocity.toml` → 注入对应 Agent（Bukkit 插件或平台原生 Agent Mod；缺少匹配产物时降级为 RCON/控制台托管）→ 启动服务端 → 等待就绪 → RCON 认证并执行 `list` 接管或控制台模式就绪（Velocity）；
  5. 完成后标记写入 `<Aluer目录>/data/onboarding.json`，后续启动自动恢复并拉起全部 `autoStart` 实例；在“服务器”页可管理多个平台实例、启动/重启/停止、实时控制台、广播、玩家原生控制、切换同平台版本以及上传/启停/删除插件或模组。
- **日志页**：导航栏“日志”实时展示引擎、Minecraft 服务端、安装器、ACP 与桌面日志；支持级别/来源筛选、搜索高亮、暂停/恢复、复制、Verbose（DEBUG/TRACE）开关；详见 `docs/LOGGING.md`。

```bash
# 构建并启动（当前终端：Spring 终端 + GUI；无显示环境仅 CLI）
./aluer

# 仅构建两个发布产物
./gradlew dist

# 直接启动 Aluer 本体（自动选择 Profile）
java -jar dist/aluer-serverutility.jar
# 显式指定 Spring Profile
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
java -jar dist/aluer-serverutility.jar --spring.profiles.active=server
# 兼容旧开关
java -jar dist/aluer-serverutility.jar --headless
# 强制禁用 GUI（即使存在桌面环境），由 CLI 负责初始化
GUI=0 java -jar dist/aluer-serverutility.jar
```

设置持久化到 `<Aluer目录>/data/desktop-settings.json`，向导标记 `data/onboarding.json`，多实例状态 `data/state/instances.json`，全量配置 `data/config/aluer.yml`（均为 0600 权限并原子写入；令牌/密码不写日志）。设置页提供全量引擎配置编辑（不再需要猜环境变量）；ACP 页提供 Claude Code/Codex 一键连接（缺失适配器时通过 npx 启动并缓存于 `data/npm-cache`）。详见 `docs/SELF_HOSTED_SETUP.md`、`docs/SERVER_MANAGEMENT.md`、`docs/CONFIGURATION.md`、`docs/DESKTOP_CLIENT.md`。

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
| `serverguard.dashboard` | Web 控制台与 API | `api-token`, `ssh-gateway`, 刷新间隔 |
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
    agent-jar-name: serverguard-agent.jar
    agent-token: ${SERVERGUARD_AGENT_TOKEN:}
    agent-jar-path: ${SERVERGUARD_AGENT_JAR_PATH:}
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
| `SERVERGUARD_API_TOKEN` | Web 控制台 / REST API 访问令牌（对应 `serverguard.dashboard.api-token`；留空不校验） | 生产环境建议 |
| `SERVERGUARD_AGENT_TOKEN` | Agent 协议 v2 握手认证令牌（对应 `serverguard.minecraft.agent-token`） | 生产环境建议 |
| `SERVERGUARD_AGENT_JAR_PATH` | 待部署的 `serverguard-agent.jar` 路径 | 否 |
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

> 配置 `SERVERGUARD_API_TOKEN` 后，`/api/**` 全部接口（含 `/api/health*`、`/api/hooks`、`/api/acp`、`/api/agents`）需要携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token: <token>`；SSE（如 `/api/console/stream/overview`）通过 `?token=<token>` 传递。Web 控制台与桌面端均在“设置”页填写该令牌。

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

#### ACP、配置中心、日志、Agents 与 Hooks（与管理页面等价）

| 命令 | 说明 |
|------|------|
| `acp integrations` | 检测本机 Claude Code / Codex CLI 与 ACP 适配器、npx 可用性与一键连接方式 |
| `acp connect <CLAUDE_CODE\|CODEX> [--permission-mode ...] [--workspace-dir ...] [--profile-id ...] [--agent-id ...]` | 一键连接并启动系统 ACP Agent（缺失适配器时经 npx 自动拉取，缓存位于 `data/npm-cache`） |
| `acp profiles` / `acp profile <id>` / `acp profile-save <json>` / `acp profile-delete <id>` | 查看（密钥脱敏）/保存/删除 Environment Profile |
| `acp agents` / `acp agent-start <profileId> <agentId>` / `acp agent-stop <agentId>` / `acp prompt <agentId> <text> [--timeout-seconds N]` | 查看、启停 ACP Agent 并发送 Prompt |
| `config list [--group <key>] [--search <关键字>]` / `config get <path>` / `config set <path> <value>` / `config apply <json>` | 全量配置中心：列出/查看/修改配置并持久化到 `data/config/aluer.yml`，返回实时生效与需重启项（密钥不回显） |
| `log history [--limit N] [--level DEBUG|INFO|WARN|ERROR] [--source ...] [--instance <id>] [--query ...]` / `log verbose [on|off]` | 查询历史日志（可按实例/级别/来源/关键字过滤）与切换 Debug/Verbose 全量日志（实时日志直接输出在终端） |
| `agent list` / `agent show <id>` / `agent events <id> [--limit N]` / `agent command <id> <COMMAND> [--target ...] [--reason ...] [--params-json ...]` | 查看 Minecraft 插件 Agent 与下发受控命令 |
| `hook list` / `hook history [--limit N]` / `hook test <id>` / `hook delete <id>` | 查看 ACP Hook 定义与运行历史、测试触发、删除 |
| `api <GET\|POST\|PUT\|DELETE\|PATCH> </api/路径> [JSON]` | 通用本地 API 调用（自动附带本机端口与 API 令牌），用于调用总览/护盾/快速动作/网络隔离/模块/审计等全部管理界面接口 |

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

### Web 控制台（web-console）

Web 控制台已由 `web-console/` 取代旧版前端与旧静态资源，采用 **Vite 6 + React 19 + Material 3 设计语言**，构建产物由 `vite.config.js` 输出到 `engine-server/src/main/resources/static`（`assetsDir: console-assets`），随后随 `serverguard.jar` 同源托管。

**生产访问**：`http://<host>:8080`

**本地开发**：

```bash
cd web-console
npm ci
npm run dev   # 0.0.0.0:4173，/api 代理到 http://localhost:8080
```

**页面功能：**

1. **总览** — 通过 SSE（`/api/console/stream/overview`）与 `/api/console/overview`、`/api/health` 展示引擎状态、性能、模块信号、活动告警等；支持护盾介入与快捷受控动作（`/api/console/quick-action`）
2. **Agents** — 查看 Minecraft Agent 与 ACP Agent 统一列表、连接状态、详情与事件轨迹；向 Minecraft Agent 下发白名单命令（`POST /api/agents/{id}/command`）
3. **ACP** — 查看脱敏后的 Environment Profile、运行中的 ACP Agent 状态，启停 Agent 并发送一次性 prompt（`POST /api/acp/agents/{agentId}/prompt`）
4. **Hooks** — Hook 定义增删改查、绑定 ACP Agent、测试触发（`POST /api/hooks/{id}/test`）与运行历史（`GET /api/hooks/history`）
5. **环境** — 查看与编辑 Environment Profile（JSON），保存至 `<Aluer目录>/data/envs`
6. **模块** — 查看引擎已注册的安全与运维模块及其实时信号（`GET /api/console/modules`）
7. **网络** — IP 风险查询、攻击者与事件列表、隔离/解除隔离（`/api/security/network/*`）
8. **审计** — 聚合安全审计事件、网络事件、护盾切换与活动告警（`GET /api/console/audit`）
9. **设置** — 配置引擎地址、API 令牌、刷新间隔、主题与连接测试（`/api/health`）

### Aluer GUI（合并于 `serverguard.jar`）

GUI 使用 Compose Multiplatform + Material 3，界面参考 **Android 系统设置** 重新设计为平板双栏布局：左侧为设置首页式导航（`logo.png` 与“设置 / Aluer ServerUtility”标题、引擎连接状态卡、圆角搜索框、按“设备与运行 / 安全与网络 / 系统”分组的图标列表与选中 pill），右侧为大标题详情区（页面标题与说明、连接状态胶囊、刷新与溢出菜单：深浅主题 / 自动刷新 / 刷新间隔），内容采用 24dp 圆角分组卡片与设置行；页面包括：总览、服务器、Agents、ACP、Hooks、环境、模块、网络、审计、日志、设置；与 Spring Boot CLI 运行在同一进程。

- `java -jar dist/aluer-serverutility.jar` / `./aluer`：标准 Spring Boot 入口按 Profile 运行——有显示环境默认 `desktop`（终端 Spring Shell + GUI）；无显示环境有 TTY 默认 `cli`、否则 `server`。也可用 `--spring.profiles.active=desktop|cli|server` 显式指定（`dev` 可组合，如 `dev,desktop`）；旧 `--headless`/`--gui`/`--cli` 开关继续兼容；
- 所有本地数据位于 `<Aluer所在目录>/data` 与 `<Aluer所在目录>/server/<实例ID>`；支持多实例 Paper 1.17+、自动托管 Java、服务器启停/重启/控制台/广播/玩家原生控制、全量设置中心与 ACP 一键连接；
- 首次启动部署向导（选择服务端品牌 / 连接已有引擎）与全量日志页（来源/级别筛选、高亮、Verbose）；详见 `docs/SELF_HOSTED_SETUP.md`、`docs/PLATFORMS.md` 与 `docs/LOGGING.md`；
- 左侧“搜索设置”框可按页面名、摘要与关键词（如 `motd`、`claude`、`verbose`、`令牌`）过滤导航项；右上角溢出菜单可切换深浅主题、自动刷新与刷新间隔；
- 设置保存于 `<Aluer目录>/data/desktop-settings.json`（0600 权限，令牌脱敏），支持连接测试、部署状态查看、全量引擎配置与“打开部署”；
- 最终产物只有一个：`dist/aluer-serverutility.jar`（内嵌 GUI、CLI、Web 控制台与全部平台 Agent，启动/部署时自动释放到 `<AluerDir>/tools/`）。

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
| Web 控制台 | `serverguard.dashboard.enabled` | 通过 SSE 实时推送 |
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

#### 1. Agent 插件无法连接到 ServerGuard

**症状**：Minecraft 控制台显示连接失败，或引擎日志出现升级提示 / 握手失败

**排查步骤**：
1. 确认 ServerGuard 引擎已启动：`ps aux | grep serverguard`
2. 确认端口 8080 未被占用：`netstat -tlnp | grep 8080`
3. 确认 `plugins/AluerServerGuard/config.yml` 中 `server-url` 为 `ws://<引擎地址>:8080/agent/v2`（旧 `/agent` 已废弃，连接会返回 `LEGACY_PROTOCOL` 并关闭）
4. 确认引擎已安装的是独立插件 `serverguard-agent.jar`（不是 `serverguard.jar`），旧版插件需升级
5. 确认 `config.yml` 中 `token` 与引擎 `serverguard.minecraft.agent-token` / `SERVERGUARD_AGENT_TOKEN` 一致，否则握手返回 `AUTH_FAILED`
6. 查看引擎日志 `/var/log/serverguard.log`，并调用 `GET /api/agents` 查看连接状态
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

**症状**：浏览器控制台/接口请求返回 `{"status":"error","message":"unauthorized: missing or invalid API token"}`

**排查步骤**：
1. 确认引擎是否配置了 `SERVERGUARD_API_TOKEN` / `serverguard.dashboard.api-token`
2. REST 请求携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token: <token>`
3. SSE 连接在 URL 中携带 `?token=<token>`
4. 在 Web 控制台或桌面端“设置”页填写相同令牌并测试连接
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
5. 若 Web 控制台构建失败：确认 Node.js / npm 版本并重新执行 `cd web-console && npm ci && npm run build`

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
2. 在控制台“Agents”页或通过 `ai analyze <数据>`（需配置 `custom.ask` Hook）查看分析结果
3. 调整对应模块的检测阈值或暂时禁用
4. 确保 `self-healing.dry-run: true` 在测试阶段启用（干燥运行不会实际执行封锁）
5. 核查 Hook 策略：`SUGGEST_ONLY` 模式不会自动执行处置动作，`AUTO_APPLY` 需同时满足置信度与严重级别门槛

### Q5: 系统对服务器性能影响有多大？

**A**: 在 Agent Plugin 模式下，插件部分内存占用约几十 MB，外部引擎约 200 MB；在 50 人服务器上，引擎 CPU 额外开销约 5-10%。External 模式下对 Minecraft 进程零影响，但检测能力有限。ACP Agent 仅在 Hook 触发时按配置启动/调用，负载取决于所选 Agent 与触发频率。

### Q6: 如何更新到最新版本？

**A**:
1. 备份当前配置 `cp application.yml application.yml.bak`
2. 拉取最新代码 `git pull`
3. 构建 Web 控制台：`cd web-console && npm ci && npm run build`
4. 重新打包：`./gradlew :aluer:bootJar :agent-plugin:jar`
5. 同步替换 `engine-server/build/libs/serverguard.jar` 与 Minecraft 端 `plugins/serverguard-agent.jar`（协议 v2 需要新旧两端同时升级）
6. 对比新旧 `application.yml` 合并新增配置项（关注 `serverguard.ai.hooks.*`、`serverguard.minecraft.agent-token`、`serverguard.minecraft.agent-jar-path`、`serverguard.dashboard.api-token`）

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
