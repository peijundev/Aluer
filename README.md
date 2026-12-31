<div align="center">

<img src="logo.png" alt="Aluer logo" width="148" />

# Aluer ServerUtility

**面向 Minecraft 服务器的一站式实用工具**

[简体中文](README.md) · [English](README_EN.md)

[![CI](https://github.com/peijundev/Aluer/actions/workflows/ci.yml/badge.svg)](https://github.com/peijundev/Aluer/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange?style=flat-square&logo=openjdk&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-8.14.3-02303A?style=flat-square&logo=gradle&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)

</div>

---

Aluer 将 Minecraft 服务端部署、多实例托管、原生 Agent 采集、安全防护、运行监控、日志审计、ACP Agent 接入与自动化 Hook 集成到同一个 Spring Boot 引擎中，并提供 Compose Desktop GUI、Material 3 Web 控制台与 Spring Shell CLI 三种交互方式。

发布产物只有一个自包含的 **`aluer-serverutility.jar`**：主程序内嵌 Bukkit、Fabric、Forge、NeoForge 四端 Agent，启动或部署时自动释放到 `<AluerDir>/tools/`，按服务端平台与版本自动匹配注入。

> [!NOTE]
> 支持 **Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge**。Velocity 作为跨服入口端仅通过控制台/插件管理，不提供 Agent。

## 目录

- [核心能力](#核心能力)
- [系统架构](#系统架构)
- [目录结构](#目录结构)
- [支持的服务器平台](#支持的服务器平台)
- [快速开始](#快速开始)
- [单产物与内嵌 Agent](#单产物与内嵌-agent)
- [运行时数据与配置](#运行时数据与配置)
- [Agent 协议](#agent-协议)
- [开发与测试](#开发与测试)
- [文档索引](#文档索引)

## 核心能力

| 能力 | 说明 |
|---|---|
| **多平台部署** | 解析 PaperMC Fill v3、Purpur、LeavesMC、Leaf Releases、Fabric Meta、Forge、NeoForge 上游目录；支持版本/构建/加载器选择、系统 Java 检测与选择、下载校验、Forge/NeoForge 安装器、EULA、Velocity 控制台模式与托管 Temurin Java |
| **多实例管理** | 创建、编辑、删除、启停、重启、控制台命令、服务器身份广播、玩家原生操作；同平台版本切换保留世界、配置、EULA 与插件/模组，失败自动回滚 |
| **插件 / 模组管理** | 读取 `plugins/` 或 `mods/` 中的元数据，支持上传、启用/禁用、删除、SHA-256 校验、受保护 Agent 文件保护与重启生效提示 |
| **服务器配置** | 编辑 `server.properties`（MOTD、服务器图标、正版验证、难度、白名单、最大玩家数等）与 `velocity.toml` 核心项，带校验与受保护键 |
| **原生 Agent** | 协议 v2 WebSocket（`/agent/v2`）握手鉴权、心跳、指标、事件、告警、命令回执与自动重连；覆盖玩家、战斗、聊天、命令、方块、物品栏、实体与区块 |
| **安全防护** | 反作弊检测、网络与连接防护、入侵/进程/文件/插件完整性监控、主机与云端边缘联动处置、Mirage Shield、内核态势融合与自愈任务总线 |
| **监控与日志** | TPS、在线玩家与资源指标；统一日志归档与 SSE 实时流（来源/级别过滤、搜索高亮、Verbose、暂停、复制）；邮件/Webhook 通知与 Hook 运行历史 |
| **ACP 与工作环境** | 一键连接本机 Claude Code / Codex ACP Agent；管理 ACP Profile、Prompt、Environment Profile、`.env` 变量与工作区上下文 |
| **三端一致** | Compose Desktop GUI、Material 3 Web 控制台、Spring Shell CLI 共享同一引擎状态与 REST/SSE API |

## 系统架构

```mermaid
flowchart LR
    U["Desktop GUI / Web Console / Spring Shell"] --> E["Spring Boot Engine<br/>:aluer"]
    E --> SH["Self-hosted Manager<br/>Deploy · Config · Addons · RCON"]
    E --> SEC["Security & Intelligence<br/>Anti-cheat · Network · Defense · Hooks"]
    E --> ACP["ACP Runtime<br/>Claude Code / Codex"]
    SH --> S["Minecraft Servers<br/>Paper · Purpur · Folia · Leaves · Leaf<br/>Velocity · Fabric · Forge · NeoForge"]
    S --> A["Agent Runtime<br/>protocol v2"]
    A -->|EVENT · METRICS · ALERT<br/>COMMAND_RESULT| E
```

<details>
<summary><strong>查看 Gradle 模块职责</strong></summary>

| 模块 | 职责 |
|---|---|
| `protocol` | 协议 v2 DTO/信封、平台能力模型、设置/下载/实例/插件/ACP 协议与 `AluerPaths` |
| `core` | 跨版本平台探测与反射兼容层、RCON 客户端、配置与领域对象 |
| `env-manager` | Environment Profile、`.env` 变量加载、工作区与 Minecraft 环境快照 |
| `agent-acp` | ACP 客户端运行时、连接与消息处理 |
| `security:anticheat` | 战斗、移动、玩家行为与世界交互反作弊检测 |
| `security:network` | 网络风险、连接分析与隔离 |
| `security:defense` | 入侵检测、主机防护、云端边缘与服务端联动处置 |
| `security:protection` | 保护策略与运行时防护 |
| `intelligence:ai` / `ml` | 异常检测、滑动窗口与预测模型 |
| `intelligence:kernel` | 内核态势、脉冲历史与事件融合 |
| `intelligence:hooks` | 生命周期 Hook 定义、触发与运行记录 |
| `operations:monitor` | 进程/服务/日志/TPS 监控与自愈 |
| `operations:notify` | 邮件、Webhook 与攻击报告通知 |
| `operations:console` / `cli` | 控制台数据支撑与 CLI 辅助命令 |
| `operations:deploy` | Agent 部署、内嵌 Agent 释放与插件系统加载 |
| `operations:selfhost` | 自托管目录、下载、安装器、进程管理、RCON 接管、配置/插件/平台适配 |
| `aluer`（源码目录 `engine-server/`） | Aluer 主模块：Spring Boot 引擎、REST/WebSocket/SSE、Spring Shell、Profile、部署向导与启动恢复 |
| `desktop` | Compose Multiplatform + Material 3 桌面 GUI 库（合并入主程序 JAR） |
| `web-console` | React/Vite Material 3 Web 控制台（构建到引擎静态资源） |
| `agent-common` | 平台无关 Agent 运行时：协议客户端、配置、事件载荷、告警规则、命令分发与契约测试 |
| `agent-plugin` | Bukkit 系 Agent 插件（Paper、Purpur、Folia、Leaves、Leaf） |
| `agent-fabric` | Fabric 原生 Agent Mod（Fabric Loader + Fabric API + Mixin） |
| `agent-forge` | Forge 原生 Agent Mod（事件总线） |
| `agent-neoforge` | NeoForge 原生 Agent Mod（事件总线） |

</details>

## 目录结构

```text
Aluer/
├── build.gradle.kts              # 根构建与一键 dist 任务
├── settings.gradle.kts           # 多模块与仓库配置（主模块 :aluer）
├── gradle.properties             # Gradle JVM 参数
├── aluer / aluer.cmd / start.sh  # 启动脚本
├── Dockerfile / docker-compose.yml
├── install.sh / systemd/ / k8s/  # 安装与部署模板
├── config/design-tokens/         # Material 3 设计令牌
├── protocol/                     # 协议与平台模型
├── core/                         # 平台抽象、RCON、配置
├── env-manager/                  # 环境 Profile 与工作区上下文
├── agent-acp/                    # ACP 客户端运行时
├── security/                     # anticheat / network / defense / protection
├── intelligence/                 # ai / ml / kernel / hooks
├── operations/                   # monitor / notify / console / cli / deploy / selfhost
├── engine-server/                # 主模块 :aluer — Spring Boot 引擎、Web API、CLI Shell、部署向导
├── desktop/                      # Compose Desktop GUI
├── web-console/                  # Web 控制台（Vite + React）
├── agent-common/                 # Agent 公共核心与契约测试
├── agent-plugin/                 # Bukkit 系 Agent 插件
├── agent-fabric/                 # Fabric Agent Mod
├── agent-forge/                  # Forge Agent Mod
├── agent-neoforge/               # NeoForge Agent Mod
├── docs/                         # 架构、部署、平台、配置与开发文档
└── dist/                         # 发布产物（Git 忽略）
```

## 支持的服务器平台

| 平台 | 类型 | 插件/模组目录 | 配置 | Agent |
|---|---|---|---|---|
| Paper | Bukkit 服务端 | `plugins/` | `server.properties` | Bukkit Agent |
| Purpur | Paper 分支 | `plugins/` | `server.properties` | Bukkit Agent |
| Folia | Paper 区域线程分支 | `plugins/` | `server.properties` | Bukkit Agent（Folia 调度适配） |
| Leaves | Paper 分支 | `plugins/` | `server.properties` | Bukkit Agent |
| Leaf | Paper 分支 | `plugins/` | `server.properties` | Bukkit Agent |
| Velocity | 跨服代理入口 | `plugins/` | `velocity.toml` | 无 Agent（控制台模式） |
| Fabric | 模组服 | `mods/` | `server.properties` | Fabric Agent Mod |
| Forge | 模组服 | `mods/` | `server.properties` | Forge Agent Mod |
| NeoForge | 模组服 | `mods/` | `server.properties` | NeoForge Agent Mod |

- 版本规则与上游目录由 `PlatformCatalogService` 统一解析，支持预发布过滤、Java 最低版本映射与构建/加载器选择。
- 当前内嵌的 Fabric/Forge/NeoForge Agent 产物面向 Minecraft 1.21.1；其他版本无匹配产物时自动降级为 RCON/控制台托管。
- 各平台 Agent 事件覆盖与限制详见 [`docs/PLATFORMS.md`](docs/PLATFORMS.md)。

## 快速开始

**环境要求：** JDK 21、Git；构建 Web 控制台需 Node.js 20；首次构建 Fabric/Forge/NeoForge Agent 需访问上游仓库（网络受限时可配置 Gradle 系统代理）。

```bash
# 运行全部测试
./gradlew test

# 构建 Web 控制台静态资源
cd web-console && npm ci && npm run build && cd ..
# 或
./gradlew buildWebConsole

# 一键生成唯一自包含产物 dist/aluer-serverutility.jar
./gradlew dist
```

### 运行

```bash
# 自动选择运行 Profile
./aluer
java -jar dist/aluer-serverutility.jar

# 显式指定 Profile
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
java -jar dist/aluer-serverutility.jar --spring.profiles.active=server

# 无显示环境或强制 CLI
GUI=0 java -jar dist/aluer-serverutility.jar
```

| Profile | 行为 |
|---|---|
| `desktop` | 同时启动 Compose GUI 与 Spring Shell |
| `cli` | 仅交互式 Spring Shell |
| `server` | 无头 Web/API 服务 |
| `dev` | 可与上述 Profile 组合的调试配置 |

- 无 X11/Wayland：有 TTY 默认 `cli`，无 TTY 默认 `server`；`GUI=0`、`ALUER_HEADLESS=true`、`--headless` 均可控制启动形态。
- 首次启动进入部署向导：选择服务端品牌与版本/构建或加载器 → 下载或运行安装器 → 确认 EULA（无需 EULA 的平台自动跳过）→ 初始化并接管。

### Docker 与 Kubernetes

```bash
docker build -t aluer/serverutility .
docker run --rm -p 8080:8080 aluer/serverutility
```

`Dockerfile` 为 Node（Web 控制台）→ Gradle（`bootJar`，内嵌 Agent）→ Temurin JRE 21 三阶段构建，运行时只复制 `aluer-serverutility.jar`；Agent 在容器启动时释放到 `/opt/serverguard/tools/`。Kubernetes 清单位于 `k8s/`，systemd 模板位于 `systemd/`。

## 单产物与内嵌 Agent

> [!IMPORTANT]
> `./gradlew dist` 只生成 `dist/aluer-serverutility.jar`。主程序内嵌全部平台 Agent 与清单 `BOOT-INF/classes/aluer/tools/agents.properties`，不再分发独立 Agent 产物。

- `EmbeddedAgentExtractor` 在程序启动或部署 Agent 前，将内嵌产物原子释放到 `<AluerDir>/tools/`（默认即 Aluer 所在目录下的 `./tools/`，可通过 `ALUER_TOOLS_DIR` 或 `aluer.tools.dir` 覆盖）。
- 释放时校验 SHA-256、写出 `.sha256` 边车文件；已存在且一致的文件不会重复写入。
- `AgentDeployService` 优先从 `tools/` 解析 Agent，同时保留显式配置路径、`ALUER_AGENT_DIR`、引擎同级目录与模块 `build/libs` 回退。

## 运行时数据与配置

所有运行期数据默认保存在 Aluer 所在目录，删除该目录即可完整清理；旧 `~/.aluer` 数据启动时自动迁移。

```text
<AluerDir>/
├── data/                 # 配置、状态、日志、缓存、环境 Profile、托管 Java、报告、桌面设置
│   ├── config/aluer.yml  # 全量引擎配置（设置中心保存）
│   ├── state/            # 实例状态等持久化状态
│   └── logs/             # 引擎与运行日志
├── server/<instanceId>/  # 各服务端实例目录（世界、配置、插件/模组、EULA）
└── tools/                # 主程序释放的内嵌 Agent JAR 与校验文件
```

- 路径覆盖：`ALUER_HOME` / `aluer.home`、`ALUER_DATA_DIR` / `aluer.data.dir`、`ALUER_TOOLS_DIR` / `aluer.tools.dir`。
- 全量设置中心可在 GUI/Web 中编辑 `serverguard.*` 与 `aluer.*` 配置并持久化到 `data/config/aluer.yml`，密钥字段脱敏显示。
- 状态与配置文件限制为 `0600` 权限；令牌、RCON 密码与 Agent Token 不写入日志或 API 明文。
- REST/SSE 路由位于 `/api/**`；配置 `SERVERGUARD_API_TOKEN` 后所有 API 请求需携带 Bearer Token。

## Agent 协议

- **端点**：`ws://<engine-host>:<port>/agent/v2`；握手携带 `agentId`、`agentVersion`、`minecraftVersion`、`serverBrand`、能力列表与可选 Token。
- **消息类型**：`HANDSHAKE`、`HANDSHAKE_ACK`、`HEARTBEAT`、`EVENT`、`METRICS`、`ALERT`、`COMMAND`、`COMMAND_RESULT`、`CONFIG_SYNC`、`ERROR`。
- **采集事件**：`PLAYER_JOIN`、`PLAYER_QUIT`、`PLAYER_MOVE`、`PLAYER_TELEPORT`、`PLAYER_CHAT`、`PLAYER_COMMAND`、`PLAYER_DAMAGE`、`PLAYER_FISH`、`COMBAT_ATTACK`、`COMBAT_DEATH`、`BLOCK_BREAK`、`BLOCK_PLACE`、`INVENTORY_CLICK`、`INVENTORY_DRAG`、`ENTITY_SPAWN`、`ENTITY_PICKUP`、`CHUNK_LOAD`、`CHUNK_UNLOAD`。
- **受控命令**：`BAN_IP`、`BAN_PLAYER`、`KICK`、`CLEAR_LAG`、`SET_SPAWN_RATE`、`ENABLE_WHITELIST`、`DISABLE_WHITELIST`、`BROADCAST`、`SAVE_ALL`、`EXECUTE`；命令参数在执行前统一校验控制字符、长度与目标格式。
- **配置**：Bukkit 使用 `plugins/AluerServerGuard/config.yml`；Fabric/Forge/NeoForge 使用 `config/aluer-serverutility-agent.json`。

## 开发与测试

```bash
# 全量测试
./gradlew test

# 按模块测试
./gradlew :protocol:test :operations:selfhost:test :operations:deploy:test
./gradlew :aluer:test :desktop:test :agent-common:test

# Agent 模块构建
./gradlew :agent-common:test
./gradlew :agent-plugin:jar :agent-fabric:remapJar :agent-forge:jar :agent-neoforge:jar

# 生成唯一发布产物
./gradlew dist
```

- `.idea/runConfigurations/` 提供 GUI/CLI/服务端调试、各模块测试、Web 控制台构建与 `dist` 产物生成等 IDE 运行配置。
- Web 控制台构建依赖 `web-console/` 下的 Node 依赖；首次配置 Fabric/Forge/NeoForge 模块会下载对应工具链与 Minecraft 依赖。
- 新增或调整功能时，请同步更新文档、IDE 运行配置与测试配置。

## 文档索引

| 文档 | 内容 |
|---|---|
| [架构与模块](docs/ARCHITECTURE.md) | 引擎、模块依赖与数据流 |
| [多平台与 Agent](docs/PLATFORMS.md) | 平台矩阵、版本目录、插件/模组与多端 Agent |
| [服务器管理](docs/SERVER_MANAGEMENT.md) | 多实例、部署向导、控制台与配置管理 |
| [自托管安装](docs/SELF_HOSTED_SETUP.md) | 下载、安装器、EULA 与 RCON 接管 |
| [桌面客户端](docs/DESKTOP_CLIENT.md) | GUI 布局、页面与启动 Profile |
| [配置参考](docs/CONFIGURATION.md) | 全量配置项说明 |
| [Agent 协议](docs/AGENT_PROTOCOL.md) | 协议 v2 消息、事件与命令 |
| [ACP 集成](docs/ACP.md) | Claude Code / Codex 接入与 Profile |
| [环境 Profile](docs/ENV.md) | `.env` 与工作区上下文 |
| [日志系统](docs/LOGGING.md) | 日志归档与实时流 |
| [构建指南](docs/GRADLE_BUILD.md) | Gradle 构建与依赖 |
| [开发指南](docs/DEVELOPER.md) | 开发约定与调试 |
| [Docker 与 Kubernetes](docs/Docker_K8S部署.md) | 容器镜像与集群部署 |
| [插件系统与多平台支持](docs/插件系统与多平台支持.md) | 插件系统与平台细节 |
| [开源反作弊融合](docs/开源反作弊融合.md) | 安全模块融合说明 |

## 许可证

本项目基于 [GPL-3.0](LICENSE) 许可证开源。
