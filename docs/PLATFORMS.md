# 多平台服务端、插件/模组与多端 Agent

## 1. 平台能力矩阵

| 平台 | 类型 | 版本范围 | 启动/安装 | RCON | 配置 | 插件/模组目录 | 原生 Agent 状态 |
|---|---|---|---|---|---|---|---|
| Paper | 服务端 | MC 1.17+ | Paper Fill v3 下载 `server.jar` | 支持 | `server.properties` | `plugins/` | Bukkit Agent（已支持） |
| Purpur | 服务端（Paper 分支） | MC 1.17+ | Purpur API 下载 JAR | 支持 | `server.properties` | `plugins/` | Bukkit Agent（已支持） |
| Leaves | 服务端（Paper 分支，实验特性/性能优化） | MC 1.17+（由 LeavesMC API 实际提供版本决定，如 1.19+） | LeavesMC v2 API `projects/leaves` 构建列表下载 JAR | 支持 | `server.properties` | `plugins/` | Bukkit Agent（已支持） |
| Leaf | 服务端（Paper 分支，性能优化） | MC 1.17+（由 Winds-Studio Releases 实际提供版本决定） | GitHub Releases `Winds-Studio/Leaf`（`ver-<mc>` / `leaf-<mc>-<build>.jar`） | 支持 | `server.properties` | `plugins/` | Bukkit Agent（已支持） |
| Folia | 服务端（区域线程分支） | MC 1.17+ | PaperMC Fill v3 `folia` 构建 | 支持 | `server.properties` | `plugins/` | Bukkit Agent（已含 Folia AsyncScheduler/GlobalRegionScheduler 反射降级） |
| Velocity | 跨服代理入口 | Velocity 3.x/4.x 版本线 | PaperMC Fill v3 `velocity` 构建 | 不支持 | `velocity.toml` | `plugins/` | **不提供 Agent**（按产品范围：仅跨服入口端，通过控制台/插件/进程托管） |
| Fabric | 模组服 | MC 1.17+（Fabric 上游可用） | Fabric Meta loader + server launcher JAR | 支持 | `server.properties` | `mods/` | 原生 Fabric Agent Mod（`agent-fabric`，当前产物 MC 1.21.1：内嵌于 `aluer-serverutility.jar`，启动释放到 `<AluerDir>/tools/`） |
| Forge | 模组服 | MC 1.17+（Forge 上游可用） | Forge installer JAR `--installServer` + argfile 启动 | 支持 | `server.properties` | `mods/` | 原生 Forge Agent Mod（`agent-forge`，当前产物 MC 1.21.1：内嵌于 `aluer-serverutility.jar`，启动释放到 `<AluerDir>/tools/`） |
| NeoForge | 模组服 | MC 1.17+（NeoForge 上游可用） | NeoForge installer JAR `--installServer` + argfile 启动 | 支持 | `server.properties` | `mods/` | 原生 NeoForge Agent Mod（`agent-neoforge`，当前产物 MC 1.21.1：内嵌于 `aluer-serverutility.jar`，启动释放到 `<AluerDir>/tools/`） |

- Java 最低版本由 `PlatformVersionRules` 与上游元数据决定（1.17–1.20.4 → 17，1.20.5–1.21.x → 21，26.x → 25；Velocity 4.x → 25）；缺失时继续由 `ManagedJavaRuntimeManager` 下载托管 Temurin 到 `<AluerDir>/data/java`。
- 仅同平台可选择新版本/构建切换（保留世界、配置、EULA、插件/模组）；跨平台不原地转换，请新建实例。
- Velocity 不写入 `eula.txt`，下载完成后直接初始化并进入 `READY`（控制台模式，`supportsRcon=false`）；`velocity.toml` 由 `VelocityConfigStore` 初始化并在服务器配置接口中编辑（`motd`、`online-mode`、`show-max-players`、`player-info-forwarding-mode` 等，`bind` 受保护）。
- Forge/NeoForge 安装器运行需要网络下载依赖库，安装日志实时进入桌面安装终端与 CLI 日志；服务模式下远程桌面连接同样可见。

## 2. 平台目录 API 与 CLI

- `GET /api/server/platforms`：平台能力列表（含 Leaves / Leaf，两者均为 Paper 系 Bukkit 平台）
- `GET /api/server/platforms/{platform}/versions?includePrereleases=`：版本目录
- `GET /api/server/platforms/{platform}/versions/{gameVersion}/loaders?includePrereleases=`：构建/加载器目录（含 Java 最低版本与推荐 JVM 参数）
- CLI：`server platforms`、`server versions <platform>`、`server loaders <platform> <version>`、`server create <id> --platform <...> [--game-version ...] [--loader-version ...]`、`server download/version <id> --game-version ... [--loader-version ...]`、`selfhost install --version <版本> --platform <平台> [--accept-eula]`。
- 平台实现位于 `operations/selfhost/platform/`：`PlatformCatalogService`（Paper/Folia/Velocity Fill v3、Purpur、LeavesMC v2 API、Leaf GitHub Releases、Fabric Meta、Forge Maven/Promotions、NeoForge Maven）、`PlatformArtifactDownloader`、`PlatformVersionRules`。
- Leaves/Leaf 可通过环境变量或系统属性覆盖目录地址：`ALUER_LEAVES_API` / `aluer.leaves.api`、`ALUER_LEAF_RELEASES_URL` / `aluer.leaf.releases.url`；GitHub API 限流时可设置 `GITHUB_TOKEN`（或 `aluer.github.token`）。两者均直接使用 Bukkit Agent、`server.properties`、`plugins/` 与 RCON 接管。

## 3. 插件 / 模组管理

- API：
  - `GET /api/server/instances/{id}/addons`
  - `POST /api/server/instances/{id}/addons?filename=<name>&replace=&restart=`（`application/octet-stream` 原始字节上传）
  - `POST /api/server/instances/{id}/addons/{fileName}/toggle`
  - `DELETE /api/server/instances/{id}/addons/{fileName}?restart=`
  - `GET /api/server/instances/{id}/addons/{fileName}/download`
- 目录：插件平台与 Velocity 使用 `plugins/`，Fabric/Forge/NeoForge 使用 `mods/`；禁用项移动到 `plugins-disabled/` / `mods-disabled/`。
- 元数据只读解析：`plugin.yml`/`paper-plugin.yml`、`velocity-plugin.json`、`fabric.mod.json`、`META-INF/mods.toml`、`META-INF/neoforge.mods.toml`（ZIP 条目数/解压体积限制防 Zip Bomb）。
- 安全：文件名 basename 与白名单校验、禁止路径穿越/符号链接、`.jar` 扩展名、ZIP 有效性校验、SHA-256、流式上传大小上限（默认 100 MB，可用 `ALUER_ADDON_MAX_UPLOAD_MB` 或系统属性 `aluer.addon.maxUploadMb` 调整，1–2048 MB）、原子写入；Aluer 注入的 Agent JAR（`aluer-serverutility-agent-*.jar`、旧 `serverguard-agent.jar`）标记 `protected/managed`，禁止上传覆盖、启用/禁用、删除。
- 运行中修改返回 `restartRequired=true`，可传 `restart=true` 自动提交重启任务；CLI 使用 `--restart`。
- CLI：`server addon list <id>`、`server addon upload <id> <file> [--replace] [--restart]`、`server addon toggle <id> <file> [--restart]`、`server addon remove <id> <file> [--restart]`。
- 桌面端“服务器”页（含远程连接模式）提供文件上传、列表、启用开关、删除与受保护标识。

## 4. Agent 支持状态

- **Bukkit / Paper / Purpur / Folia**：现有 `agent-plugin` 已适配并产出 `aluer-serverutility-agent-bukkit.jar`（内嵌于主程序 JAR，启动/部署时释放到 `<AluerDir>/tools/`）。Folia 模式下 `startMetricsTask` 与 `callOnMain` 对 `BukkitScheduler` 不可用进行捕获并反射使用 `AsyncScheduler`/`GlobalRegionScheduler`，失败时降级执行并记录日志；`plugin.yml` 已声明 `folia-supported: true`。
- **Velocity**：按确认不做 Agent（跨服入口端），管理通过控制台 stdin、`plugins/` 与 `velocity.toml`。
- **Fabric / Forge / NeoForge**：已提供原生 Agent Mod 模块 `agent-fabric`、`agent-forge`、`agent-neoforge`（当前构建目标 Minecraft 1.21.1，均复用 `agent-common` 协议客户端/配置/命令分发/事件载荷与告警规则）：
  - `agent-fabric` 使用 Fabric Loader + Fabric API（内嵌 `fabric-api-0.116.0+1.21.1`）+ Mixin，覆盖玩家加入/退出/移动/传送/受伤、战斗、聊天、命令、方块破坏/放置、物品栏、实体生成/拾取/钓鱼、区块，以及游戏内 `/aluer*` 命令。
  - `agent-forge` / `agent-neoforge` 使用 Forge/NeoForge 事件总线，并通过服务端数据包 Mixin 补齐移动速度取消、物品栏点击/拖拽与告示牌更新拦截；同时覆盖真实传送、`CAUGHT_ENTITY` 钓鱼与方块事件最终结果，事件/拦截/游戏内命令语义与 Bukkit/Fabric 对齐。
  - 四端 Agent 统一声明并支持 `CONFIG_SYNC` 热配置（引擎 `POST /api/agents/{id}/config-sync` 或 CLI `agent config-sync`），配置回写保留 provisioner 写入的未知字段。
  - 引擎注入链路：`AgentDeployService.resolvePlatformAgentJar` 按平台与游戏版本优先在 `<AluerDir>/tools/`、`ALUER_AGENT_DIR`/`aluer.agent.dir`、引擎同级 `agents/<platform>/<mc>/` 与各模块 `build/libs` 查找匹配产物；`AgentPluginProvisioner.provisionPlatform` 原子部署到 `mods/` 并写入 `config/aluer-serverutility-agent.json`（0600）；受保护规则按 `aluer-serverutility-agent-*` 前缀阻止上传覆盖/启停/删除；找不到匹配版本产物时记录告警并降级为 RCON/控制台托管。
  - 根构建 `./gradlew dist` 只产出一个自包含发布产物 `dist/aluer-serverutility.jar`；其中内嵌 Bukkit/Fabric/Forge/NeoForge Agent 产物及 `aluer/tools/agents.properties` 清单，程序启动或部署时自动释放到 `<AluerDir>/tools/`（默认即当前 Aluer 所在目录旁的 `tools/`，如 `dist/tools/` 或 `/opt/serverguard/tools/`）。其他 Minecraft 版本在未提供匹配构建时继续通过 RCON/控制台托管。
- 名称：用户可见名称为 **Aluer ServerUtility**，发布产物为 `aluer-serverutility.jar`，内嵌全部平台 Agent。Java 包、`serverguard.*` 配置键、`SERVERGUARD_*` 环境变量、`/api/**` 和数据目录保留兼容名。

## 5. Geyser / Floodgate 基岩版互通支持

| 平台 | Geyser | Floodgate | 产物目录 | 配置目录 |
|---|---|---|---|---|
| Paper/Purpur/Folia/Leaves/Leaf | 支持（Spigot 插件） | 支持（Spigot 插件） | `plugins/` | `plugins/Geyser-Spigot/config.yml` |
| Velocity | 支持（Velocity 插件） | 支持（Velocity 插件） | `plugins/` | `plugins/Geyser-Velocity/config.yml` |
| Fabric | 支持（模组，自动补 Fabric API） | 支持（Modrinth 模组） | `mods/` | `config/Geyser-Fabric/config.yml` |
| NeoForge | 支持（模组） | 支持（Modrinth 模组） | `mods/` | `config/Geyser-NeoForge/config.yml` |
| Forge | 不支持 | 不支持 | — | — |

Geyser 按平台 loader 与实例游戏版本从 Modrinth 解析，失败时回退官方最新构建并提示兼容性；Floodgate 在 Fabric/NeoForge 使用 Modrinth，在 Spigot/Velocity 使用官方下载 API。`GET /api/server/platforms` 返回的 `supportsGeyser`/`supportsFloodgate` 用于界面展示与校验。

## 6. 基岩版（BE）独立模块

基岩版（BDS / Endstone / PowerNukkitX / Endlink / LeviLamina / PocketMine-MP）与 Java 版逻辑体系完全分开，每个目标独立 Gradle 模块并提供系统兼容性、能力清单与运行时（系统/托管/源码构建）选择。详见 [BEDROCK.md](BEDROCK.md)。
