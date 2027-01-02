<div align="center">

<img src="logo.png" alt="Aluer logo" width="148" />

# Aluer ServerUtility

**部署、托管和监控 Minecraft 服务端**

[简体中文](README.md) · [English](README_EN.md)

[![CI](https://github.com/peijundev/Aluer/actions/workflows/ci.yml/badge.svg)](https://github.com/peijundev/Aluer/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange?style=flat-square&logo=openjdk&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-8.14.3-02303A?style=flat-square&logo=gradle&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square&logo=license&logoColor=white)

</div>

---

Aluer 把 Minecraft 服务端的部署、实例管理、状态监控、日志和安全事件集中到一个桌面端，同时提供 Spring Shell CLI 和 REST/SSE 接口。服务端可以运行本机，也可以在无头服务器上以服务模式启动，再由另一台机器的 Aluer 桌面端连接管理。

用它完成这些事：

- 下载并部署 Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge 服务端，管理多个实例、控制台、文件与配置。
- 查看 TPS、在线玩家、CPU、内存、日志流和安全事件，按来源和级别筛选日志。
- 在服务端加载 Aluer Agent，采集玩家、战斗、聊天、命令、方块、物品栏和区块事件，并下发受控命令。
- 通过 ACP 连接本机 Claude Code、Codex 等 Agent，为告警分析和健康报告提供可选的分析能力。

发布提供两种形态：

- **桌面原生包**（Windows / macOS / Linux）：自带 JetBrains Runtime（JBR）21，用户不需要安装 Java；提供安装包与便携包。
- **服务端 / CLI 单 JAR** `aluer-serverutility.jar`：内嵌 Bukkit、Fabric、Forge、NeoForge 四端 Agent，启动或部署时释放到 `<AluerDir>/tools/`，需要系统 JDK 21；Docker、systemd 和无头部署继续使用它。

> [!NOTE]
> 支持 **Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge**，以及基岩版 BDS、Endstone、PowerNukkitX、Endlink、LeviLamina、PocketMine-MP。Velocity 作为跨服入口端只通过控制台和插件管理，不提供 Agent。

## 快速开始

### 直接使用桌面端（推荐普通用户）

从 GitHub Releases 下载对应系统的桌面包：Windows MSI、macOS DMG（arm64 / x64）、Linux AppImage / DEB / RPM，或便携压缩包。桌面包内置 JBR 21.0.13.1，**不需要预先安装 Java**；双击启动后首次进入部署向导。桌面版数据默认写入用户目录：

| 平台 | 默认数据目录 |
|---|---|
| Windows | `%LOCALAPPDATA%\Aluer` |
| macOS | `~/Library/Application Support/Aluer` |
| Linux | `${XDG_DATA_HOME:-~/.local/share}/aluer` |

需要把数据放在指定位置时设置 `ALUER_HOME`（适合便携包）。桌面版使用本地空闲端口并限制同一数据目录只运行一个实例，不启动交互式 Spring Shell；需要 CLI 时使用单 JAR。Minecraft 服务端所需的 Java 仍由引擎按平台版本自动配置 Temurin，与桌面 JBR 相互独立。

### 从源码构建 / 运行服务端

环境要求：JDK 21、Git。首次构建 Fabric、Forge、NeoForge Agent 需要访问对应上游仓库；网络受限时可配置 Gradle 代理。

```bash
# 运行全部测试
./gradlew test

# 生成服务端 / CLI 单 JAR：dist/aluer-serverutility.jar
./gradlew dist

# 生成当前平台桌面应用镜像与安装包（构建期下载并校验 JBR 21.0.13.1）
./gradlew :desktop-app:createDistributable
./gradlew :desktop-app:packageDeb :desktop-app:packageRpm   # Linux
./scripts/build-appimage.sh                                 # Linux AppImage
./gradlew :desktop-app:packageMsi                          # Windows
./gradlew :desktop-app:packageDmg                          # macOS
```

从源码运行时：

```bash
# 自动选择运行 Profile
./aluer
java -jar dist/aluer-serverutility.jar

# 显式指定 Profile
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli

# 无头服务模式：监听 0.0.0.0，启用自托管，并在日志输出远程连接地址与访问令牌
SVC=1 java -jar dist/aluer-serverutility.jar

# 无显示环境或强制 CLI
GUI=0 java -jar dist/aluer-serverutility.jar
```

| Profile | 行为 |
|---|---|
| `desktop` | 同时启动 Compose 桌面端与 Spring Shell |
| `cli` | 仅交互式 Spring Shell |
| `server` | 无头 REST/SSE/Agent 服务；推荐通过 `SVC=1` 启用 |
| `dev` | 与上述 Profile 组合使用的调试配置 |

无 X11/Wayland 时，有 TTY 默认进入 `cli`，无 TTY 默认进入 `server`。`GUI=0`、`ALUER_HEADLESS=true`、`--headless` 都可以改变启动形态。

首次启动进入部署向导：选择服务端类型和版本/构建 → 下载或运行安装器 → 确认 EULA（不需要 EULA 的平台自动跳过）→ 初始化并启动服务端。

服务模式（`SVC=1`）默认监听 `0.0.0.0:8080` 并启用自托管。没有配置 `SERVERGUARD_API_TOKEN` 时，程序会生成访问令牌并保存到 `data/state/service-token`（权限 0600），启动后把远程引擎地址、令牌和连接步骤打印到标准输出。在另一台机器打开 Aluer 桌面端，选择“连接已有引擎”并填入这些信息即可。`SERVERGUARD_API_TOKEN` 是现有兼容变量名。

### Docker 与 Kubernetes

```bash
docker build -t aluer/serverutility .
docker run --rm -e SVC=1 -p 8080:8080 \
  -v aluer-data:/opt/serverguard/data -v aluer-server:/opt/serverguard/server \
  aluer/serverutility
```

`Dockerfile` 先用 Gradle 构建 `bootJar`，再进入 Temurin JRE 21 运行阶段；镜像中只复制 `aluer-serverutility.jar`，以 `SVC=1` 启动。Agent 在容器启动时释放到 `/opt/serverguard/tools/`。`/opt/serverguard` 是兼容路径。用 `docker logs` 或 `journalctl -u aluer` 查看连接信息；Kubernetes 清单位于 `k8s/`，systemd 模板位于 `systemd/`。

## 支持的平台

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

- 版本目录、预发布过滤、Java 最低版本和构建/加载器选择由 `PlatformCatalogService` 统一解析。
- 内嵌的 Fabric/Forge/NeoForge Agent 面向 Minecraft 1.21.1；其他版本没有匹配产物时降级为 RCON 或控制台托管。
- 各平台 Agent 的事件覆盖和限制见 [`docs/PLATFORMS.md`](docs/PLATFORMS.md)。

## 单产物与内嵌 Agent

> [!IMPORTANT]
> `./gradlew dist` 只生成 `dist/aluer-serverutility.jar`。主程序内嵌全部平台 Agent 和清单 `BOOT-INF/classes/aluer/tools/agents.properties`，不再分发独立 Agent 产物。

- `EmbeddedAgentExtractor` 在启动或部署 Agent 前，把内嵌产物原子释放到 `<AluerDir>/tools/`，默认位于 Aluer 所在目录下，可通过 `ALUER_TOOLS_DIR` 或 `aluer.tools.dir` 覆盖。
- 释放时校验 SHA-256 并写出 `.sha256` 文件；已存在且校验一致的文件不会重复写入。
- `AgentDeployService` 优先从 `tools/` 查找 Agent，同时保留显式配置路径、`ALUER_AGENT_DIR`、引擎同级目录和模块 `build/libs` 作为回退。

## 运行时数据与配置

运行期数据默认保存在 Aluer 所在目录，删除该目录会移除全部运行数据；旧的 `~/.aluer` 数据会在启动时迁移。

```text
<AluerDir>/
├── data/                 # 配置、状态、日志、缓存、环境配置、托管 Java、报告、桌面设置
│   ├── config/aluer.yml  # 引擎配置（设置页保存）
│   ├── state/            # 实例状态等持久化状态
│   └── logs/             # 引擎与运行日志
├── server/<instanceId>/  # 各服务端实例目录（世界、配置、插件/模组、EULA）
└── tools/                # 主程序释放的内嵌 Agent JAR 与校验文件
```

- 路径覆盖：`ALUER_HOME` / `aluer.home`、`ALUER_DATA_DIR` / `aluer.data.dir`、`ALUER_TOOLS_DIR` / `aluer.tools.dir`。
- 桌面端的设置页可以编辑 `serverguard.*` 与 `aluer.*` 配置并保存到 `data/config/aluer.yml`；`serverguard.*` 是兼容配置前缀。密钥字段脱敏显示。
- 状态与配置文件限制为 `0600` 权限；令牌、RCON 密码和 Agent Token 不写入日志或 API 明文。
- REST/SSE 路由位于 `/api/**`；配置 `SERVERGUARD_API_TOKEN` 后，所有 API 请求需要携带 Bearer Token。

## 文档

| 想做什么 | 文档 |
|---|---|
| 了解架构与模块边界 | [架构说明](docs/ARCHITECTURE.md) |
| 查看平台、插件/模组与 Agent 支持 | [多平台与 Agent](docs/PLATFORMS.md) |
| 管理多个服务端实例 | [服务器管理](docs/SERVER_MANAGEMENT.md) |
| 安装 Paper 并用 RCON 接管 | [自托管安装](docs/SELF_HOSTED_SETUP.md) |
| 了解桌面端页面和启动方式 | [桌面端](docs/DESKTOP_CLIENT.md) |
| 按任务完成首次部署和日常操作 | [用户手册](docs/USER_MANUAL.md) |
| 查询配置项 | [配置参考](docs/CONFIGURATION.md) |
| 对接 Agent 协议 | [Agent 协议](docs/AGENT_PROTOCOL.md) |
| 接入 Claude Code / Codex | [ACP 集成](docs/ACP.md) |
| 管理环境变量和工作区 | [环境配置](docs/ENV.md) |
| 查看日志与实时日志流 | [日志系统](docs/LOGGING.md) |
| 构建项目与运行测试 | [构建指南](docs/GRADLE_BUILD.md) |
| 修改代码或新增模块 | [开发指南](docs/DEVELOPER.md) |
| 容器与集群部署 | [Docker 与 Kubernetes](docs/Docker_K8S部署.md) |
| 修改文档或界面文案 | [文案与文档风格](docs/STYLE_GUIDE.md) |

## 许可证

本项目基于 [GPL-3.0](LICENSE) 许可证开源。
