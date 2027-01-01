# 多实例服务器管理与原生控制

本文说明 Aluer 的 Paper 多实例托管、服务器启停/重启、实时控制台、服务器身份广播与玩家原生控制实现。

## 1. 范围与版本

- 仅支持 **Paper 1.17+**（Fill v3 版本目录中的 `1.17`、`1.17.1`、`1.18.x` … `1.21.x`、`26.x`）；1.16 及更早版本不会出现在目录中。
- 支持预发布版本（`rc`/`pre` 等）开关与任意 build 选择；Fill v3 返回的 `java.flags.recommended` 会随实例保存并在启动 Paper 时作为 JVM 参数传入（仅允许 `-X*` / `-XX:*` / `-D*`，使用参数列表、不经过 shell）。
- 缺少兼容 Java 时，默认自动从 Adoptium API 下载 Eclipse Temurin JRE 并校验 SHA-256，解压到 `<Aluer目录>/data/java/`；也可使用本机 Java 或手动指定 javaPath。托管 Java 主版本映射：`min <= 17 → 17`、`<= 21 → 21`、`<= 25 → 25`。
- Agent 插件（`agent-plugin`）与 `core`/`protocol` 编译目标为 **Java 17**，并针对 Paper 1.17.1 API 编译，以适配 Java 17/21/25 的 Paper 1.17+ 服务端。

## 2. 目录布局

```
<Aluer 所在目录>/
├── data/
│   ├── state/instances.json      多实例注册表与状态（0600，含 RCON/Agent 密钥）
│   ├── config/aluer.yml          设置中心持久化配置（0600）
│   ├── java/                     托管 Temurin 运行时（data/java/temurin-<major>-<os>-<arch>）
│   ├── cache/                    EULA/Java 缓存
│   ├── envs/                     Environment Profiles
│   ├── logs/                     引擎滚动日志
│   ├── npm-cache/                ACP npx 适配器缓存
│   ├── reports/ plugins/         报告与引擎插件
│   └── shell/                    Spring Shell 历史
└── server/
    └── <instanceId>/             每个实例独立的 Paper 目录（jar/world/plugins/eula.txt/server.properties）
```

启动时 `AluerDataBootstrap` 在 Spring/Logback 初始化前设置 `aluer.home`、`aluer.data.dir`，并把旧 `~/.aluer` 中的已知文件/目录复制到 `<Aluer目录>/data`（旧 `~/.aluer` 不会被删除），旧单实例 `selfhost.json` 迁移为实例 `default`；旧默认服务端目录（`~/aluer-server`、`<Aluer目录>/aluer-server`、`<Aluer目录>/dist/aluer-server`）会移动到 `<Aluer目录>/server/default`。旧自定义路径不会强制移动。

## 3. 实例模型与 API

实例 ID 允许 `[a-z0-9][a-z0-9_-]{0,31}`，目录固定在 `<Aluer目录>/server/<id>`；端口在实例间唯一（未指定时自动分配空闲的 25565+/25575+）。所有接口位于 `/api/**`，由 `ApiTokenFilter` 保护；旧 `/api/setup/*`、`/api/minecraft/server/*` 委托默认实例保持兼容。

| 方法与路径 | 说明 |
|---|---|
| `GET /api/server/instances` | 全部实例摘要、默认实例 ID、Java 运行时列表 |
| `POST /api/server/instances` | 创建实例 `{name, id?, memoryMb, serverPort?, rconPort?, autoStart?, paperVersion?}` |
| `GET/PUT/DELETE /api/server/instances/{id}` | 查询、修改（运行/任务中禁止）、删除（`?deleteFiles=true` 同时删除实例目录） |
| `POST /api/server/instances/{id}/default` | 设为默认实例 |
| `POST /api/server/instances/{id}/download` | 首次下载/安装 `{version, buildId?, memoryMb?, serverPort?, rconPort?, javaPath?}` |
| `POST /api/server/instances/{id}/version` | 切换版本/build：先优雅停止（如运行中），下载失败回滚旧状态；保留世界/插件/`server.properties`/已同意 EULA |
| `POST /api/server/instances/{id}/download/cancel` | 取消当前下载并清理 `.part` |
| `POST /api/server/instances/{id}/eula/agree` / `decline` | 写入 `eula.txt` 并自动初始化 / 暂不接受 |
| `POST /api/server/instances/{id}/initialize` | 失败重试初始化 |
| `POST /api/server/instances/{id}/start` / `stop` / `restart` | 启动、优雅停止、异步重启（停止后重新启动并重新接管 RCON） |
| `POST /api/server/instances/{id}/console/command` | 发送控制台命令 `{command}`，优先 RCON 返回输出，回退 Paper stdin |
| `GET /api/server/instances/{id}/console/history` / `console/stream` | 按 `instanceId` 过滤的控制台历史与 SSE 日志流 |
| `POST /api/server/instances/{id}/broadcast` | 以服务器身份执行 `say <message>` |
| `GET /api/server/instances/{id}/players` | 执行 `list` 解析在线玩家/上限 |
| `POST /api/server/instances/{id}/players/{player}/action` | 原生玩家操作：`kick`/`ban`/`ban-ip`/`pardon`/`pardon-ip`/`op`/`deop`/`whitelist-add`/`whitelist-remove`/`kill`/`gamemode`/`teleport` |
| `POST /api/server/instances/{id}/whitelist` | `{action: "on"|"off"|"list"}` |
| `GET /api/server/java/runtimes`、`POST /api/server/java/ensure`、`DELETE /api/server/java/runtimes?path=` | 托管 Java 探测、后台下载指定主版本、删除托管运行时 |
| `GET /api/server/instances/{id}/config` | 读取 `server.properties` 可编辑字段（含中文标签/类型/分组/范围/枚举元数据，`rcon.password`、`server-port`、`enable-rcon`、`rcon.port` 等受保护键不返回）与 `server-icon.png` 信息（含 data URL 预览） |
| `PUT /api/server/instances/{id}/config` | 提交 `{properties: {key: value}, restart?}`：按 schema 校验（布尔/整数范围/枚举/文本长度）后保留式合并写入 `server.properties`；实例运行中返回 `restartRequired=true`，`restart=true` 时保存后自动提交重启任务 |
| `GET /api/server/instances/{id}/icon` | 返回 `server-icon.png` 原始 PNG 字节（无图标返回 404） |
| `PUT /api/server/instances/{id}/icon` | 上传图标 `{pngBase64, restart?}`（支持 data URL 前缀）；校验 PNG 签名/IHDR/IEND、必须为 64×64 像素且 ≤ 512 KB，原子写入 `server-icon.png` |
| `DELETE /api/server/instances/{id}/icon?restart=` | 删除服务器图标 |
| `GET /api/server/geyser/availability?platform=&gameVersion=` | 部署向导解析指定平台/游戏版本的 Geyser 与 Floodgate 上游可用性及原因 |
| `GET /api/server/instances/{id}/geyser` | 实例 Geyser/Floodgate 状态、版本、Bedrock/Java/auth-type 自动配置、Fabric API 状态、警告与异步安装进度/日志 |
| `POST /api/server/instances/{id}/geyser/install` | 异步安装/更新并自动配置 `{floodgate?, bedrockPort?, restart?}`；运行中需 `restart=true`（先优雅停止再安装并重启），否则 409；返回 202 与任务状态 |
| `DELETE /api/server/instances/{id}/geyser?removeConfig=false` | 卸载 Geyser/Floodgate JAR；默认保留配置目录，运行中禁止卸载 |

- 可编辑的 `server.properties` 常用项：`motd`（多行 MOTD/简介，写入以 `\n` 转义）、`online-mode`（正版验证）、`max-players`、`white-list`/`enforce-whitelist`、`difficulty`、`gamemode`/`force-gamemode`/`hardcore`/`pvp`/`allow-flight`/`allow-nether`、`enable-status`/`hide-online-players`/`enable-command-block`、`level-name`/`level-seed`/`level-type`/`view-distance`/`simulation-distance`/`spawn-protection`/`max-world-size`/`generate-structures`/`player-idle-timeout`、`network-compression-threshold`/`rate-limit`/`enforce-secure-profile`/`prevent-proxy-connections`/`use-native-transport`/`require-resource-pack`/`resource-pack`/`resource-pack-prompt`，以及 `server.properties` 中的其他自定义键（“其他属性”分组）。端口与 RCON 字段由实例状态维护，通过 `PUT /api/server/instances/{id}` 修改实例端口。

- 玩家名必须匹配 `[A-Za-z0-9_]{1,16}`（`ban-ip`/`pardon-ip` 允许 IP 目标）；命令/原因过滤换行与控制字符并限制长度。
- 所有控制台、广播、玩家操作写入 `SERVER_MANAGEMENT` 审计；密钥不写入日志。
- 每实例日志字段包含 `instanceId`，统一日志接口 `/api/logs/history?instanceId=` 与 `/api/logs/stream?instanceId=` 支持按实例筛选。
- Spring Shell 命令：`server list`、`server create`、`server edit`、`server delete`、`server default`、`server config <id>`、`server config-set <id> <key> <value> [--restart]`、`server icon <id> <pngPath> [--restart]`、`server icon-delete <id> [--restart]`、`server start/stop/restart <id>`、`server download/version/cancel`、`server eula <id> agree|decline`、`server init`、`server console <id> <command>`、`server history <id>`、`server broadcast <id> <message>`、`server players <id>`、`server action <id> <player> <action> [reason] [value]`、`server whitelist <id> on|off|list`、`server ban <id> <player> [reason]`、`server kick <id> <player> [reason]`；`selfhost status/start/stop/agree/init/decline/cancel/versions/builds/install/eula/java-list/java-ensure/java-delete` 仍作用于默认实例；无 GUI 环境下由 `wizard`/自动 CLI 初始化向导完成首次安装（见 `docs/USER_MANUAL.md`）。

## 4. 界面

- GUI 新增 **服务器** 页面：左侧实例列表与状态；右侧实例详情（启动/重启/停止/删除/设为默认）、安装向导（版本/预发布开关/build/Java 准备/内存端口/下载）、EULA 同意、版本切换、服务器配置卡片（MOTD 多行编辑、64×64 PNG 服务器图标上传/预览/删除、正版验证开关、分组表单与“保存 / 保存并重启生效”）、黑底实时控制台（命令输入、快捷命令、命令输出）、服务器身份广播、在线玩家列表与原生操作、白名单开关。
- 总览/日志页可与新接口共用；旧单实例向导仍可使用 `/api/setup/*`（委托默认实例）。桌面端连接远程引擎（`SVC=1` 服务模式）时，服务器页的操作全部通过远程 `/api/server/*` 执行。

## 5. 兼容性与迁移说明

- 旧单实例状态（`<Aluer目录>/data/selfhost.json`）在首次加载 `instances.json` 时转换为 `default` 实例，旧文件重命名为 `selfhost.json.migrated`。
- 现有 `RconClient` 支持每实例端点覆盖（`setEndpoint`）；默认实例继续同步全局 `ServerGuardConfig` 的 Minecraft/RCON 配置以兼容现有监控与总览，其余实例使用独立 RCON 连接与密码。
- `MinecraftAgentGateway` 优先按 `agentId` 从实例注册表校验独立 `agentToken`，未匹配时回退全局 `minecraft.agentToken` 以兼容外部 Agent。
- 非默认实例的全部实例级遥测（TPS/资源独立聚合）为后续增强；当前总览仍以默认实例为主。
- 监控时机：`serverguard.selfhost.enabled=true` 且没有任何托管实例进程运行时，`ServerGuardService` 跳过资源采集、阈值告警与健康报告 Hook，`ResourceMonitor` 不再输出进程缺失告警；任意托管实例启动后自动恢复采集。外部模式下若未找到 Minecraft 进程，指标采集标记进程不可用并跳过阈值告警，避免 TPS 0.0 误报。


## 6. 多平台与插件/模组管理

- 支持平台：Paper、Purpur、Folia、Leaves、Leaf、Velocity（无 Agent 的跨服入口端）、Fabric、Forge、NeoForge；平台目录接口 `/api/server/platforms`、`/api/server/platforms/{platform}/versions` 与 `.../loaders`，CLI `server platforms/versions/loaders`。
- 插件/模组管理：`GET/POST /api/server/instances/{id}/addons`、`POST .../addons/{fileName}/toggle`、`DELETE .../addons/{fileName}`、`GET .../addons/{fileName}/download`；GUI 服务器页提供上传/列表/启停/删除；CLI `server addon list|upload|toggle|remove`。
- 详细能力矩阵、安全约束与多端 Agent 支持状态见 `docs/PLATFORMS.md`。

## 5. Geyser / Floodgate 基岩版互通

服务器页（桌面，含远程连接模式）提供“基岩版互通（Geyser / Floodgate）”卡片，部署/首次安装表单也提供同款选项；自动配置并保留 `config.yml` 其他自定义项。

- 支持平台：Paper/Purpur/Folia/Leaves/Leaf（Spigot 插件）、Velocity（代理插件）、Fabric/NeoForge（模组）；Forge 上游无产物，界面显示不可用并拒绝安装。
- 自动配置：`bedrock.port` 为用户输入（默认 19132）；同服平台写 `java.address=127.0.0.1`、`java.port=实例端口`（旧配置沿用 `remote` 段）；`java.auth-type` 在安装 Floodgate 时为 `floodgate`，否则按 `online-mode` 选择 `online`/`offline`。Velocity 不写 Java 连接地址/端口。
- Fabric 缺失 Fabric API 时自动下载匹配游戏版本；Floodgate 首次启动生成 `key.pem`，如 Geyser 未连接基岩玩家请重启一次服务端。
- 运行中安装需要勾选自动重启（API `restart=true`）：后台任务先优雅停止服务端，安装完成后重新启动；运行中未指定重启返回 409。GUI 安装复用任务进度/日志窗口。
- CLI：`server geyser status <id>`、`server geyser install <id> [--floodgate] [--bedrock-port <端口>] [--restart]`、`server geyser remove <id> [--remove-config]`。
