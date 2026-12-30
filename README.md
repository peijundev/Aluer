# Aluer ServerUtility

Aluer ServerUtility 是面向 Minecraft 服务器的一站式实用工具：将服务端部署、多实例托管、原生 Agent 采集、安全防护、运行监控、日志审计、ACP Agent 接入与自动化 Hook 集成到同一个 Spring Boot 引擎中，并同时提供 Compose Desktop GUI、Material 3 Web 控制台与 Spring Shell CLI。

项目发布为单一自包含产物 `aluer-serverutility.jar`。主程序内嵌 Bukkit、Fabric、Forge、NeoForge 四端 Agent，启动或部署时自动释放到 `<AluerDir>/tools/`，引擎与 Agent 按平台、版本自动匹配并注入服务端。

## 核心能力

- **多平台部署**：Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge；自动解析上游版本与构建/加载器，支持下载校验、Forge/NeoForge 安装器、Minecraft EULA 确认、Velocity 控制台模式与托管 Temurin Java。
- **多实例服务器管理**：新建、编辑、删除、启停、重启、控制台命令、服务器身份广播、玩家原生操作、同平台版本切换（保留世界/配置/EULA/插件或模组，失败回滚）。
- **插件 / 模组管理**：从 `plugins/` 或 `mods/` 读取元数据，支持上传、启用/禁用（原子移动到 `*-disabled/`）、删除、SHA-256 校验、受保护 Agent 文件保护与重启生效提示。
- **服务器配置编辑**：`server.properties`（MOTD、服务器图标、正版验证、难度、白名单、最大玩家数等）与 Velocity `velocity.toml` 核心项，带字段校验与受保护键保护。
- **原生 Agent 体系**：协议 v2 WebSocket（`/agent/v2`）握手鉴权、心跳、指标、事件、告警、受控命令回执与自动重连；覆盖玩家、战斗、聊天、命令、方块、物品栏、实体、区块等采集与即时拦截。
- **安全防护模块**：反作弊检查、网络与连接防护、入侵/进程/文件/插件完整性监控、主机与云端边缘处置编排、Mirage Shield、内核态势融合与自愈任务总线。
- **监控、日志与告警**：TPS/在线玩家/资源指标、日志统一归档与 SSE 实时流（来源/级别过滤、搜索高亮、Verbose、暂停、复制）、邮件/Webhook 通知、Hook 生命周期与运行历史。
- **ACP 与工作环境**：一键连接本机 Claude Code / Codex ACP Agent（缺失时通过 `npx` 自动启动适配器），管理 ACP Profile、Prompt、环境 Profile、`.env` 变量加载与工作区上下文。
- **三端一致操作**：Android Settings 风格的双栏 Compose Desktop GUI、响应式 Material 3 Web 控制台、Spring Shell CLI 共享同一引擎状态与 REST/SSE API。
- **单产物部署**：`dist/aluer-serverutility.jar` 为唯一发布产物；内嵌 Agent 清单与 JAR 由主程序启动时释放到 `<AluerDir>/tools/`，无需单独分发 Agent 文件。

## 系统架构

Aluer 由 Gradle 多模块组成，核心分层如下：

| 模块 | 职责 |
|---|---|
| `protocol` | 协议 v2 DTO/信封、服务器平台能力模型、设置/下载/实例/插件与 ACP 协议、统一本地路径 `AluerPaths` |
| `core` | 跨版本平台探测与反射兼容层、RCON 客户端、配置模型与基础领域对象 |
| `env-manager` | Environment Profile、`.env` 变量加载、工作区与 Minecraft 环境快照 |
| `agent-acp` | ACP 客户端运行时、连接与消息处理 |
| `security:anticheat` | 战斗、移动、玩家行为、世界交互等反作弊检测模块 |
| `security:network` | 网络风险、连接分析与隔离 |
| `security:defense` | 入侵检测、主机防护、云端边缘与服务端联动处置 |
| `security:protection` | 保护策略与运行时防护 |
| `intelligence:ai` / `ml` | 异常检测、滑动窗口与预测模型 |
| `intelligence:kernel` | 内核态势、脉冲历史与事件融合 |
| `intelligence:hooks` | 生命周期 Hook 定义、触发与运行记录 |
| `operations:monitor` | 进程/服务/日志/TPS 监控与自愈 |
| `operations:notify` | 邮件、Webhook 与攻击报告通知 |
| `operations:console` | 日志与操作控制台数据支撑 |
| `operations:cli` | CLI 辅助命令与终端交互支撑 |
| `operations:deploy` | Agent 部署、内嵌 Agent 释放、插件系统加载 |
| `operations:selfhost` | 自托管目录、下载、安装器、进程管理、RCON 接管、配置/插件/平台适配 |
| `engine-server` | Spring Boot 引擎：REST/WebSocket/SSE、Spring Shell、启动 Profile、部署向导、自托管恢复与监控调度 |
| `desktop` | Compose Multiplatform + Material 3 桌面 GUI 库（合并进主程序 JAR） |
| `web-console` | React/Vite Material 3 Web 控制台（构建到引擎静态资源） |
| `agent-common` | 平台无关 Agent 运行时：协议客户端、配置、事件载荷、告警规则、命令分发与契约测试 |
| `agent-plugin` | Bukkit/Paper 系 Agent 插件（Paper、Purpur、Folia、Leaves、Leaf） |
| `agent-fabric` | Fabric 原生 Agent Mod（Fabric Loader + Fabric API + Mixin） |
| `agent-forge` | Forge 原生 Agent Mod（事件总线） |
| `agent-neoforge` | NeoForge 原生 Agent Mod（事件总线） |

## 目录结构

```text
Aluer/
├── build.gradle.kts              # 根构建与一键 dist 任务
├── settings.gradle.kts           # 多模块与仓库配置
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
├── engine-server/                # Spring Boot 引擎、Web API、CLI Shell、部署向导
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

- 服务端版本规则与上游目录由 `PlatformCatalogService` 统一解析，支持预发布过滤、Java 最低版本映射与构建/加载器选择；当前内嵌的 Fabric/Forge/NeoForge Agent 产物面向 Minecraft 1.21.1，其他版本在没有匹配 Agent 产物时自动降级为 RCON/控制台托管。
- Velocity 仅作为跨服入口托管，不提供 Agent；支持控制台启停、命令、插件管理与 `plugins/` 上传/启停/删除。
- 各平台 Agent 事件覆盖与限制详见 `docs/PLATFORMS.md`。

## 构建与运行

环境要求：JDK 21、Node.js 20（构建 Web 控制台时）、Git；首次构建 Fabric/Forge/NeoForge Agent 需要访问对应上游仓库，网络受限时可配置 Gradle 系统代理。

```bash
# 运行全部测试
./gradlew test

# 构建 Web 控制台静态资源（产物写入 engine-server/src/main/resources/static）
cd web-console && npm ci && npm run build && cd ..
# 或
./gradlew buildWebConsole

# 一键生成唯一自包含产物 dist/aluer-serverutility.jar
./gradlew dist

# 直接运行（自动选择运行 Profile）
./aluer
java -jar dist/aluer-serverutility.jar

# 显式指定 Profile
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
java -jar dist/aluer-serverutility.jar --spring.profiles.active=server

# 无显示环境或强制 CLI
GUI=0 java -jar dist/aluer-serverutility.jar
```

- `desktop`：同时启动 Compose GUI 与 Spring Shell；`cli`：仅交互式 Spring Shell；`server`：无头 Web/API 服务；`dev` 可与上述 Profile 组合。
- 无 X11/Wayland 且有 TTY 时默认 `cli`，无 TTY 时默认 `server`；`GUI=0`、`ALUER_HEADLESS=true`、`--headless` 等均可控制启动形态。
- 首次启动（无 GUI 或 GUI 首次运行）进入部署向导：选择服务端品牌与版本/构建或加载器 → 下载或运行安装器 → 确认 EULA（无需 EULA 的平台自动跳过）→ 初始化并接管。

### Docker 与 Kubernetes

```bash
docker build -t aluer/serverutility .
docker run --rm -p 8080:8080 aluer/serverutility
```

`Dockerfile` 为 Node（Web 控制台）→ Gradle（`bootJar`，内嵌 Agent）→ Temurin JRE 21 三阶段构建，运行时只复制 `aluer-serverutility.jar`；Agent 会在容器启动时释放到 `/opt/serverguard/tools/`。Kubernetes 清单位于 `k8s/`，systemd 模板位于 `systemd/`。

## 发布产物与内嵌 Agent

- `./gradlew dist` 只生成 `dist/aluer-serverutility.jar`，同时自动构建并内嵌 Bukkit、Fabric、Forge、NeoForge Agent 产物及 `BOOT-INF/classes/aluer/tools/agents.properties` 清单。
- 程序启动或部署 Agent 时，`EmbeddedAgentExtractor` 将内嵌产物原子释放到 `<AluerDir>/tools/`（默认即 Aluer 所在目录下的 `./tools/`，可通过 `ALUER_TOOLS_DIR` 或 `aluer.tools.dir` 覆盖），校验 SHA-256 并写出 `.sha256` 边车文件；已存在且一致的文件不会重复写入。
- `AgentDeployService` 优先从 `tools/` 解析 Agent 产物，并保留显式配置路径、`ALUER_AGENT_DIR`、引擎同级目录与模块 `build/libs` 回退。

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

- 关键路径覆盖：`ALUER_HOME` / `aluer.home`（Aluer 基准目录）、`ALUER_DATA_DIR` / `aluer.data.dir`、`ALUER_TOOLS_DIR` / `aluer.tools.dir`。
- 全量设置中心可在 GUI/Web 中编辑 `serverguard.*` 与 `aluer.*` 配置并持久化到 `data/config/aluer.yml`，密钥字段脱敏显示；状态与配置文件限制为 `0600` 权限，令牌、RCON 密码与 Agent Token 不写入日志或 API 明文。
- REST/SSE 路由位于 `/api/**`；配置 `SERVERGUARD_API_TOKEN` 后所有 API 请求需携带 Bearer Token。

## Agent 协议

- 连接端点：`ws://<engine-host>:<port>/agent/v2`，握手中携带 `agentId`、`agentVersion`、`minecraftVersion`、`serverBrand`、能力列表与可选 Token。
- 消息类型：`HANDSHAKE`、`HANDSHAKE_ACK`、`HEARTBEAT`、`EVENT`、`METRICS`、`ALERT`、`COMMAND`、`COMMAND_RESULT`、`CONFIG_SYNC`、`ERROR`。
- 采集事件：`PLAYER_JOIN`、`PLAYER_QUIT`、`PLAYER_MOVE`、`PLAYER_TELEPORT`、`PLAYER_CHAT`、`PLAYER_COMMAND`、`PLAYER_DAMAGE`、`PLAYER_FISH`、`COMBAT_ATTACK`、`COMBAT_DEATH`、`BLOCK_BREAK`、`BLOCK_PLACE`、`INVENTORY_CLICK`、`INVENTORY_DRAG`、`ENTITY_SPAWN`、`ENTITY_PICKUP`、`CHUNK_LOAD`、`CHUNK_UNLOAD`。
- 受控命令：`BAN_IP`、`BAN_PLAYER`、`KICK`、`CLEAR_LAG`、`SET_SPAWN_RATE`、`ENABLE_WHITELIST`、`DISABLE_WHITELIST`、`BROADCAST`、`SAVE_ALL`、`EXECUTE`；命令参数在执行前统一校验控制字符、长度与目标格式。
- 配置：Bukkit 使用 `plugins/AluerServerGuard/config.yml`；Fabric/Forge/NeoForge 使用 `config/aluer-serverutility-agent.json`（部署时自动写入引擎地址、Token、Agent ID 与平台版本信息）。

## 开发与测试

```bash
# 全量测试
./gradlew test

# 按模块测试
./gradlew :protocol:test :operations:selfhost:test :operations:deploy:test
./gradlew :engine-server:test :desktop:test :agent-common:test

# Agent 模块构建
./gradlew :agent-common:test
./gradlew :agent-plugin:jar :agent-fabric:remapJar :agent-forge:jar :agent-neoforge:jar

# 生成唯一发布产物
./gradlew dist
```

- `.idea/runConfigurations/` 提供 GUI/CLI/服务端调试、各模块测试、Web 控制台构建与 dist 产物生成等运行配置。
- Web 控制台构建依赖 `web-console/` 下的 Node 依赖；Gradle 首次配置 Fabric/Forge/NeoForge 模块会下载对应构建工具链与 Minecraft 依赖。
- 新增或调整功能时，相关文档、IDE 运行配置与测试配置应同步更新。

## 文档

- `docs/ARCHITECTURE.md`：架构与模块依赖
- `docs/PLATFORMS.md`：多平台、版本目录、插件/模组与多端 Agent
- `docs/SERVER_MANAGEMENT.md`：多实例、部署向导、控制台与配置管理
- `docs/SELF_HOSTED_SETUP.md`：自托管安装与 EULA/RCON 接管
- `docs/DESKTOP_CLIENT.md`：桌面客户端与页面布局
- `docs/CONFIGURATION.md`：全量配置项说明
- `docs/AGENT_PROTOCOL.md`：Agent 协议 v2
- `docs/ACP.md`：ACP 集成与 Profile
- `docs/ENV.md`：Environment Profile 与工作区
- `docs/LOGGING.md`：日志与实时流
- `docs/GRADLE_BUILD.md`：构建与依赖
- `docs/DEVELOPER.md`：开发指南
- `docs/Docker_K8S部署.md`：容器与 Kubernetes 部署
- `docs/插件系统与多平台支持.md`、`docs/开源反作弊融合.md`：插件系统与安全模块说明

## 许可证

GPL-3.0，详见 `LICENSE`。
