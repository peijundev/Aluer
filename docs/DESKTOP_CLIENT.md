# 桌面端

## 1. 形态

桌面端使用 Compose Multiplatform 和 Material 3，代码位于 `desktop/`，作为 `:aluer` 的运行时依赖打包进 `dist/aluer-serverutility.jar`。发布物只有一个 JAR，不再提供独立桌面安装包。

同一个进程可以同时提供 Spring Boot 引擎、Spring Shell 和桌面端；也可以不启动桌面端，以 CLI 或无头服务模式运行。Agent 内嵌在 JAR 中，桌面端和引擎都不需要单独部署 Agent 文件。

## 2. 启动方式

```bash
# 已构建产物时直接启动，自动选择运行形态
java -jar dist/aluer-serverutility.jar
./aluer

# 显式指定运行形态
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli

# 无头服务模式
SVC=1 java -jar dist/aluer-serverutility.jar
```

| 条件 | 运行形态 |
|---|---|
| 设置 `SVC=1` | `server`，优先于其他启动开关 |
| 显式 `--spring.profiles.active=...` 或 `SPRING_PROFILES_ACTIVE` | 使用指定 Profile；`dev` 可组合 |
| `--gui` | `desktop` |
| `--cli` | `cli` |
| `GUI=0`、`ALUER_HEADLESS=true`、`--headless` | 有 TTY 为 `cli`，无 TTY 为 `server` |
| 无显式参数，存在 `DISPLAY` 或 `WAYLAND_DISPLAY` | `desktop` |
| 无显式参数，有 TTY 无图形环境 | `cli` |
| 无显式参数，无 TTY 且无图形环境 | `server` |

补充说明：

- 启动入口是 `com.aluer.ServerGuardApplication`。`ServerGuard` 是保留的类名。
- `desktop` Profile 下，监控与自托管恢复先于交互式 Shell 启动；GUI 在独立线程连接同进程引擎。关闭窗口后 Spring 上下文关闭，受管服务端优雅停止。
- `desktop` Profile 默认启用服务端部署功能并绑定 `127.0.0.1`。引擎配置了 `serverguard.dashboard.api-token` 时，令牌自动传给 GUI。
- `cli` Profile 首次启动会在 Spring Shell 前运行终端向导；非交互终端会跳过并提示使用 `wizard` 或 `selfhost install`。
- `server` Profile 不启动 GUI，默认监听 `0.0.0.0:8080`。`SVC=1` 未配置 `SERVERGUARD_API_TOKEN` 时生成并保存令牌到 `data/state/service-token`，启动后打印远程连接信息。
- `SERVERGUARD_HEADLESS`、`SERVERGUARD_SHELL_INTERACTIVE`、`serverguard.selfhost.enabled`、`serverguard.dashboard.api-token` 等兼容配置名继续有效；使用说明里统一称为 Aluer。

## 3. 首次部署与主界面

首次启动且 `data/onboarding.json` 未完成时显示部署向导。设置页的“部署”卡片可以重新打开向导，不会删除已有服务端文件。

向导流程：

1. 选择“部署服务端”或“连接已有引擎”。连接远程引擎后，下载、安装、Java 选择和目录都在远程主机执行。
2. 选择服务端类型：Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge，再选择版本与构建/加载器。
3. 下载并校验产物；Forge/NeoForge 运行安装器，安装终端显示实时输出。
4. 需要 EULA 的平台展示官方文本并要求勾选同意；Velocity 自动跳过 EULA 与 RCON。
5. 写入平台配置、注入对应 Agent、启动服务端并通过 RCON 接管，或让 Velocity 以控制台模式就绪。

主界面是双栏运维布局：

- 左侧显示 Aluer 标记、“控制台”、引擎连接状态、搜索框和分组导航。
- 导航分组：
  - **运行**：总览、服务器、Agent 列表
  - **自动化**：ACP 助手、自动化规则（Hooks）、环境配置
  - **安全**：防护模块、网络、审计
  - **排障**：日志
  - **系统**：设置、关于
- 搜索框按页面标题、摘要和别名过滤，例如 `motd`、`claude`、`verbose`、`令牌`。
- 顶部显示页面标题、说明、连接状态、刷新操作和溢出菜单。溢出菜单提供深浅主题、自动刷新和 3/5/10/30/60 秒刷新间隔。
- 内容区最大宽度 1120dp；分组使用 10–12dp 圆角容器，列表和表格优先使用分隔线与留白。

页面职责：

- **总览**：先给出服务端运行状态、活跃告警数和风险分，再展示 TPS、玩家、CPU、内存、连接数、防护模式、趋势、健康组件和快捷操作。
- **服务器**：实例列表，启停/重启、控制台、广播、玩家操作、EULA、版本切换，`server.properties` / `velocity.toml` 配置，以及插件/模组上传和管理。
- **Agent 列表**：Minecraft Agent 和 ACP Agent 的连接状态及命令入口。
- **ACP 助手**：连接本机 Claude Code、Codex 等 ACP Agent，管理提示词和配置。
- **自动化规则（Hooks）**：触发条件、绑定动作和运行历史。
- **环境配置**：工作区、变量和 ACP 运行环境，敏感字段以占位值显示。
- **防护模块 / 网络 / 审计**：模块活动强度、风险 IP 与隔离、告警和审计记录。
- **日志**：合并引擎、Minecraft、安装器、ACP 和桌面端日志，支持来源/级别筛选、搜索高亮、暂停、复制、DEBUG/TRACE 详细日志和实时更新。
- **设置**：引擎连接、主题、刷新间隔、引擎配置和连接诊断。
- **关于**：Aluer 徽标、开发者与联系方式、Gradle/Spring 构建信息、支持的 Minecraft 平台（Java Edition、Bedrock Edition 与 Geyser/Floodgate 互通，含官方/上游链接），以及全部引用组件的图标、主页链接与可点击许可详情；页面完全离线可用。

高风险的防护模式切换、实例停止和删除操作需要确认；需要填写原因的操作会写入审计记录。错误提示先给出可读原因，原始错误放在可展开的“诊断信息”里。

## 4. 构建与测试

```bash
# 桌面端单元测试，不依赖图形环境
./gradlew :desktop:test --console=plain

# 生成唯一发布产物
./gradlew dist --console=plain
```

构建、Agent 和其他模块命令统一见 [构建指南](GRADLE_BUILD.md)。开发调试配置和模块边界见 [开发指南](DEVELOPER.md)。

运行数据位于 `<Aluer所在目录>/data` 与 `<Aluer所在目录>/server/<实例ID>`：

- `data/desktop-settings.json`：桌面连接、主题和刷新设置
- `data/onboarding.json`：首次部署是否完成
- `data/state/instances.json`：实例状态
- `data/config/aluer.yml`：引擎配置

这些文件使用 `0600` 权限。运行已构建 JAR 时默认目录在 `dist/` 下；部署在 `/opt/serverguard` 时为 `/opt/serverguard/data` 和 `/opt/serverguard/server`。`ALUER_HOME` 或 `aluer.home` 可以覆盖 Aluer 所在目录，旧的 `~/.aluer` 会在启动时迁移。

桌面端左侧栏与首次向导使用 `logo.png` 的单色标记，并随主题着色；完整显示名使用“Aluer ServerUtility”。

## 5. 远程连接

服务端运行 `SVC=1` 后，在另一台机器打开 Aluer 桌面端，选择“连接已有引擎”，填入启动日志中的地址和访问令牌。连接成功后：

- 远程引擎未初始化且启用了服务端部署功能时，向导继续进入部署流程，所有操作在远程主机完成。
- 远程已有实例时，直接进入服务器管理。
- 连接设置会保存，桌面端重启后继续连接该远端；在设置页可以修改地址和令牌并测试连接。
- 关闭远程桌面端不会停止远程引擎或远程服务端。
- 网页控制台已移除，REST、SSE 和 Agent 接口保留。

连接失败先检查地址、端口、防火墙和令牌；通信细节在“设置 → 连接诊断”中查看。
