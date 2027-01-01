# 自托管 Paper 服务端安装与 RCON 接管

本文说明首次启动向导中的“自托管”流程：Paper 版本选择与下载、EULA 确认、服务端初始化、Aluer Agent 插件注入、Paper 进程托管与 RCON 接管。实现代码位于：

- `operations/selfhost/src/main/kotlin/com/aluer/selfhost/`（无 Spring 依赖）：`PaperApiClient`、`PaperDownloadService`、`EulaService`、`ServerPropertiesStore`、`AgentPluginProvisioner`、`MinecraftServerProcessManager`、`RconTakeoverService`、`SelfHostedStateStore`、`SelfHostedSetupService`；
- `protocol/src/main/kotlin/com/aluer/protocol/setup/SetupProtocol.kt`：请求/响应 DTO 与状态常量；
- `engine-server/src/main/kotlin/com/aluer/server/setup/`：`SelfHostConfig`（Spring 装配）、`SelfHostedBootstrap`（启动恢复与关闭清理）；
- `engine-server/src/main/kotlin/com/aluer/web/SetupController.kt`：REST/SSE 接口；
- `desktop/src/main/kotlin/com/aluer/desktop/ui/setup/`：`SetupWizard`、`InstallerConsole`；
- `desktop/src/main/kotlin/com/aluer/desktop/state/AppState.kt`：向导状态与 API 调用。

## 1. 启用条件

- 自托管功能由 `serverguard.selfhost.enabled`（环境变量 `SERVERGUARD_SELFHOST_ENABLED`）控制，默认 `false`，用于避免远程部署引擎被任意调用下载/启动进程。
- 桌面客户端本地模式启动引擎时自动注入 `SERVERGUARD_SELFHOST_ENABLED=true`，并将引擎绑定 `127.0.0.1`。
- 独立运行引擎并希望手动调试自托管流程时可显式设置 `SERVERGUARD_SELFHOST_ENABLED=true`。
- 该开关关闭时，所有自托管写接口返回 `403`（附可读错误），`GET /api/setup/status` 返回 `enabled=false`；桌面向导会禁用自托管入口。

相关配置段（`engine-server/src/main/resources/application.yml`，绑定到 `ServerGuardConfig.SelfHostConfig`）：

```yaml
serverguard:
  selfhost:
    enabled: ${SERVERGUARD_SELFHOST_ENABLED:false}
    paper:
      api-base-url: ${SERVERGUARD_PAPER_API_BASE_URL:https://fill.papermc.io/v3}
    state-path: ${SERVERGUARD_SELFHOST_STATE:}
    server-dir-default: ${SERVERGUARD_SELFHOST_DIR:}
    default-memory-mb: 2048
    startup-timeout-seconds: 600
    rcon-timeout-seconds: 30
```

`ServerGuardConfig.SelfHostConfig` 还提供 `preferred-version`（默认 `1.21.1`）与 `api-cache-seconds`（默认 300）。

## 2. Paper 版本目录与下载

- **API 来源**：PaperMC Fill v3（v2 已下线），请求带 `User-Agent`。
  - `GET /projects/paper`：版本分组；
  - `GET /projects/paper/versions/{version}`：`java.version.minimum`、`support.status`、build 编号；
  - `GET /projects/paper/versions/{version}/builds`：build 列表；下载元数据位于 `downloads["server:default"]`（`name`、`size`、`checksums.sha256`、`url`）。
- **版本选择与兼容性**：
  - 默认推荐 `preferred-version`（`1.21.1`，与 Agent 插件编译基线 `gradle/libs.versions.toml` 的 `paper` 版本一致）；
  - 每个版本读取 `java.version.minimum`，与本地探测到的 Java 运行时（当前 JVM、`JAVA_HOME`、PATH 中的 `java` 等）比较；不满足最低版本的选项在向导中禁用并说明原因；
  - 进入部署版本步骤时 Aluer 会自动扫描系统 Java（当前 JVM、`JAVA_HOME`、PATH、常见 JDK 目录）与 Aluer 托管 Java，并以列表展示版本号、厂商、路径与兼容性；用户可选择列表中的运行时，也可重新检测或手动指定 Java 可执行文件路径（如 Paper 最新版本要求 Java 25 而默认运行时为 Java 21 时）。
- **下载与校验**（`PaperDownloadService`）：
  - 流式写入 `<serverDir>/<jarName>.part` 并同步计算 SHA-256；
  - 校验响应 `size` 与 `sha256`，不匹配或中断时删除临时文件；
  - 校验通过后原子移动到 `<serverDir>/<download.name>`（例如 `paper-1.21.1-133.jar`）；
  - 进度回调节流为安装日志（下载字节、总大小、百分比、速率）；支持取消（清理 `.part`）；目标 JAR 已存在且哈希一致时复用；
  - 下载 URL 仅取 Fill API 返回值，不接收用户自定义下载地址。

## 3. 状态模型与持久化

- 多实例状态默认存储在 `<Aluer目录>/data/state/instances.json`（0600，原子写），旧单实例 `selfhost.json` 会迁移为 `default` 实例；测试可通过 `aluer.instances.state` / `serverguard.selfhost.state-path` 覆盖。每个实例目录固定在 `<Aluer目录>/server/<instanceId>`。
- 脱敏后的状态通过 `/api/setup/status` 暴露；`rconPassword`、`agentToken` 明文只写入 0600 状态文件、不返回 API、不写入日志，并登记到 `LogSecretRedactor`。
- 主要阶段（`SetupPhases`）：`NOT_CONFIGURED` → `DOWNLOADING` → `EULA_PENDING` → `INITIALIZING` → `STARTING_SERVER` → `CONNECTING_RCON` → `READY`；另有 `STOPPED`、`FAILED`。
- 活跃任务 `SetupJobDto` 描述 `phase`、`status`（`RUNNING`/`SUCCEEDED`/`FAILED`/`CANCELLED`）、`progress`、`downloadedBytes`、`totalBytes`、`speedBps`、`message`。
- 同一时间只运行一个后台任务（下载与初始化互斥）；失败保留错误信息与日志，`POST /api/setup/initialize` 可在 EULA 已同意、下载已校验后重试初始化。

## 4. 初始化步骤

由 `SelfHostedSetupService` 在 `POST /api/setup/eula/agree` 后自动执行：

1. **目录与 EULA**：校验 `serverDir`（新实例默认 `<Aluer 所在目录>/server/<instanceId>`，`default` 实例为 `<Aluer目录>/server/default`；兼容显式 `server-dir-default` / `SERVERGUARD_SELFHOST_DIR` 覆盖，规范化、拒绝根目录/系统目录、可写检查）；写入 `eula.txt`（包含同意时间说明与 `eula=true`）。`POST /api/setup/eula/decline` 不写 `eula.txt`、不初始化。每个实例独立同意 EULA；版本切换保留已同意 EULA。
2. **`server.properties`**：`ServerPropertiesStore` 保留已有注释、顺序和未知键，覆盖写入 `server-port`、`enable-rcon=true`、`rcon.port`、`rcon.password`（`SecureRandom` 生成强密码）。
3. **Agent 注入**：`AgentPluginProvisioner` 通过 `AgentDeployService` 从内嵌产物中选择与平台、版本匹配的 Agent（Bukkit 插件或 Fabric/Forge/NeoForge 模组），写入对应服务端目录并校验 SHA-256；Bukkit 平台同时写入/合并 `serverDir/plugins/AluerServerGuard/config.yml`：
   - `server-url: ws://127.0.0.1:<enginePort>/agent/v2`（端口由 `EnginePortProvider` 读取当前 Web 服务器实际端口；后续每次启动 `SelfHostedBootstrap` 会同步该地址）；
   - `token`：`agentToken`（自动生成 UUID/随机令牌并持久化+脱敏）；
   - `agent-id`：生成的稳定 UUID；
   - 其余键保留原值或使用 `AgentConfig` 默认值（`log-outbound`、心跳/重连/队列参数）。
4. **运行时配置**：更新 `ServerGuardConfig` 的 `minecraft.workingDir`、`agentJarPath`、`agentToken`、`autoInject` 与 `rcon.enabled/host/port/password`，使 `MinecraftAgentGateway`、`AgentDeployService`、`RconClient` 与监控模块立即使用新配置。
5. **启动 Paper**：`MinecraftServerProcessManager` 使用 `ProcessBuilder(javaPath, -Xms<mem>M, -Xmx<mem>M, -jar, jarName, nogui)` 在 `serverDir` 启动；stdout/stderr 合并读取并逐行发布到 `EngineLogHub`（`source=minecraft`）；等待匹配 `Done (…)! For help, type "help"`（默认超时 600 秒（10 分钟））；保留 stdin 写入；退出/超时给出含日志摘要的错误。
6. **RCON 接管**：`RconTakeoverService` 使用上述 host/port/password 通过 `RconClient` 重试连接（默认总超时 30 秒，间隔 500ms），认证成功后执行 `list` 验证可用性，记录接管日志与审计事件，并在服务端运行期间维持连接/重连。
7. **Agent 上线确认**：轮询 `MinecraftAgentGateway.isAgentConnected(agentId)`（默认等待约 15 秒）；成功记录上线，超时记录警告并保留“已注入、待上线”状态，不阻断向导完成。
8. **READY**：状态持久化为 `READY` 并通知订阅者。

## 5. 启动恢复与关闭

`SelfHostedBootstrap`：

- `@PostConstruct` 读取状态文件，登记密钥脱敏并应用 `workingDir`/RCON/Agent token 等配置；
- 以负 `@Order` 的 `ApplicationRunner`（早于 `@Order(0)` 的 Spring Shell 交互式 Runner）遍历所有实例，把各实例插件 `config.yml` 的 `server-url` 同步为本次引擎实际端口；对 `autoStart=true` 且状态为 `READY`/`STOPPED` 且未运行或 RCON 未连接的实例异步恢复启动并接管；默认实例的配置同步到全局 `ServerGuardConfig` 以兼容现有监控；
- `@PreDestroy` 停止受管进程并清理 RCON/进程管理器。
- 引擎关闭 hook 同样触发 Spring 上下文关闭，因此桌面关闭引擎时受管 Paper 会被优雅停止。

## 6. 受管服务端启停与指标

- `POST /api/minecraft/server/start`、`POST /api/minecraft/server/stop`、`GET /api/minecraft/server/status` 提供受管服务端控制；`GET /api/setup/status` 同源状态包含 `serverRunning`、`rconConnected`、`agentConnected` 等字段。
- `RconClient` 已改为线程安全、支持配置变更重连并暴露显式连接状态；`ResourceMonitor` 的 TPS/`tick`/`list` 采集与 `ConnectionMonitor` 的 `ban-ip`/`pardon-ip` 优先通过内置 `RconClient` 执行，不再依赖外部 `rcon-cli`（兼容回退仍保留）。

## 7. REST / SSE 接口（均在 `/api/**`，由 `ApiTokenFilter` 鉴权）

| 方法与路径 | 说明 |
|---|---|
| `GET /api/setup/status` | 自托管状态快照：`enabled`、`phase`、Paper 版本/目录、服务端/RCON/Agent 状态、活跃任务、默认值、Java 运行时列表等（不返回密钥明文） |
| `GET /api/setup/stream` | SSE，事件名 `state`，在状态变化时推送状态快照；每 15 秒心跳 |
| `GET /api/setup/java/runtimes?refresh=false` | 检测并列出可用于自托管部署的系统 Java 与 Aluer 托管 Java（`runtimes`、`managedJavaRoot`）；`refresh=true` 强制重新扫描 |
| `GET /api/setup/paper/versions` | Fill v3 版本目录（`versions`、`javaRuntimes`、`selectedJava`、`preferredVersion`、`recommendedVersion`） |
| `GET /api/setup/paper/versions/{version}/builds` | 指定版本的 build 列表（含下载 URL、大小、SHA-256） |
| `POST /api/setup/selfhost/download` | 请求体 `{version, buildId?, serverDir, memoryMb, serverPort, rconPort, javaPath?, installGeyser?, installFloodgate?, geyserBedrockPort?}`；返回 202 `{jobId, state}` |
| `POST /api/setup/download/cancel` | 取消当前下载并清理临时文件 |
| `GET /api/setup/eula` | 获取官方 EULA 正文（`sourceUrl`、`fetchedAt`、`text`；带本地缓存） |
| `POST /api/setup/eula/agree` | 写入 `eula.txt` 并自动启动初始化任务，返回 202 状态 |
| `POST /api/setup/eula/decline` | 记录拒绝退出，不写 `eula.txt`、不初始化 |
| `POST /api/setup/initialize` | 初始化失败后的重试（需已同意 EULA 且已下载校验） |
| `POST /api/minecraft/server/start` / `stop` | 启动或停止受管 Paper 服务端 |
| `GET /api/minecraft/server/status` | 同 `/api/setup/status` 状态快照 |

错误统一返回 `{"status":"error","message":"..."}`（参数校验 400、未启用 403、状态冲突 409）。

## 8. 安全约定

- 默认 `enabled=false`；桌面本地启动器自动以 `SERVERGUARD_SELFHOST_ENABLED=true` 启动绑定 `127.0.0.1` 的本地引擎。
- EULA 必须由用户显式同意后写入 `eula.txt`；获取/展示 EULA 不产生同意文件。
- 所有密钥不进入日志、SSE、命令行参数或 API 明文；状态文件权限 0600。
- 路径和端口参数在服务端校验；进程命令使用参数列表 `ProcessBuilder(List<String>)`，不经过 shell 拼接。
- 下载 URL 与校验值仅取 PaperMC Fill v3 响应；校验失败不落地最终 JAR。

## 9. 已知边界

- 真实 Paper 1.21.1 服务端的端到端打靶（含首次世界生成、插件加载、客户端连接）需在具备网络和显示环境的手工验证中完成；自动测试使用测试替身/本地 HTTP 与假进程。
- Paper 最新版本可能要求高于 Java 21 的运行时；向导以 Fill 元数据 `java.version.minimum` 为准禁用不兼容版本或允许选择更高版本 Java。
- 受管 Paper 进程与桌面客户端生命周期绑定：关闭 Aluer 会优雅停止服务端；如需独立守护进程部署，请继续使用 systemd/容器方式运行引擎与 Minecraft 服务端。
- 自托管状态文件、下载缓存、托管 Java 与实例目录均位于 `<AluerDir>/data`、`<AluerDir>/server/<id>` 及系统临时缓存；macOS Terminal.app 启动的内嵌引擎通过 PID 文件跟踪并在停止/退出时回收。

## 10. Geyser / Floodgate 基岩版互通（可选）

部署向导与 `selfhost install` 可在安装服务端 JAR 之后、进入 `EULA_PENDING` 之前可选安装并自动配置 Geyser，`installFloodgate=true` 时同时安装 Floodgate。

- 部署请求字段：`installGeyser`、`installFloodgate`、`geyserBedrockPort?`（默认 19132；不能与服务器/RCON 端口冲突；`installFloodgate` 必须同时 `installGeyser`）。
- 上游解析（`operations/selfhost/geyser/GeyserCatalogClient`）：
  - Geyser 优先通过 Modrinth 按平台 loader 与实例游戏版本解析，失败时回退 GeyserMC 官方最新构建并记录兼容性警告；
  - Floodgate 在 Fabric/NeoForge 通过 Modrinth 按游戏版本解析，在 Spigot/Velocity 使用官方 API（官方接口不按游戏版本筛选，会产生提示）；
  - Fabric 缺少 Fabric API 时自动安装匹配游戏版本的 Modrinth `fabric-api`；
  - 下载缓存位于 `<serverDir>/.aluer/cache/geyser/`，校验 SHA-256/SHA-512 与大小后原子复制。
- 平台目录与配置：

| 平台 | Geyser / Floodgate 文件 | 配置目录 |
|---|---|---|
| Paper/Purpur/Folia/Leaves/Leaf | `plugins/Geyser-Spigot.jar`、`plugins/floodgate-spigot.jar` | `plugins/Geyser-Spigot/config.yml` |
| Velocity | `plugins/Geyser-Velocity.jar`、`plugins/floodgate-velocity.jar` | `plugins/Geyser-Velocity/config.yml` |
| Fabric | `mods/Geyser-Fabric.jar`、`mods/Floodgate-Fabric.jar`（+ `fabric-api-*.jar`） | `config/Geyser-Fabric/config.yml` |
| NeoForge | `mods/Geyser-NeoForge.jar`、`mods/Floodgate-NeoForge.jar` | `config/Geyser-NeoForge/config.yml` |
| Forge | 不支持（上游无产物，向导/API 明确拒绝） | — |

- `config.yml` 使用 SnakeYAML 合并：只更新 `bedrock.port`、`java`（旧版为 `remote`）段的 `auth-type` 与同服 `address=127.0.0.1`/`port=实例端口`，保留其他自定义配置项；Velocity 不写 Java 连接地址/端口。未安装 Floodgate 时按 `server.properties`/`velocity.toml` 的 `online-mode` 自动选择 `online` 或 `offline`，安装 Floodgate 时为 `floodgate`。
- Floodgate 首次启动生成 `key.pem`，Aluer 不生成/覆盖该密钥；首次启动后若 Geyser 未连接基岩玩家，重启一次服务端即可。
- 部署阶段安装失败会使当前安装任务失败并保留日志，已下载的服务端 JAR 可用于重试；取消下载会清理 `.part` 临时文件且不写入半安装插件。

## 11. 无头服务模式与远程桌面初始化

无头服务器可使用 `SVC=1` 启动服务模式：

```bash
SVC=1 java -jar aluer-serverutility.jar
```

- 自动进入 `server` Profile，关闭 GUI/交互式 Shell，默认监听 `0.0.0.0:8080`（`SERVER_ADDRESS`/`SERVER_PORT` 可覆盖）并启用自托管（`SERVERGUARD_SELFHOST_ENABLED` 可显式关闭）。
- 未配置 `SERVERGUARD_API_TOKEN`（或 `serverguard.dashboard.api-token`）时，首次启动生成随机令牌并持久化到 `<AluerDir>/data/state/service-token`（0600），重启复用；启动完成后在标准输出打印远程引擎地址、访问令牌与连接步骤。
- 另一台机器打开 Aluer 桌面端，在首次向导或设置页选择“连接已有引擎”，填写日志中的地址与访问令牌。若远程引擎尚未初始化且启用了自托管，向导会继续执行平台/版本/Java/EULA/下载/初始化流程；所有路径、Java 检测、下载与启动均在远程主机完成，不会使用客户端本机默认目录。
- 远程已有受管实例时直接进入服务器管理；连接设置保存在客户端 `data/desktop-settings.json`，重启后继续使用远程目标。
