# 桌面端

## 1. 形态

桌面端使用 Compose Multiplatform 和 Material 3，代码位于 `desktop/`。分发有两种形态：

- **桌面原生包**（`:desktop-app`）：Windows MSI、macOS DMG（arm64/x64）、Linux AppImage / DEB / RPM 及便携压缩包，自带 JBR 21 运行时，不要求用户安装 Java；默认进入 `desktop` 形态，关闭交互式 Spring Shell，本地引擎使用随机空闲端口，同一数据目录只允许一个实例。
- **服务端 / CLI 单 JAR** `dist/aluer-serverutility.jar`：同一进程可以同时提供 Spring Boot 引擎、Spring Shell 和桌面端；也可以不启动桌面端，以 CLI 或无头服务模式运行。Agent 内嵌在 JAR 中，桌面端和引擎都不需要单独部署 Agent 文件。

桌面原生包与单 JAR 复用同一套 `ServerGuardApplication`、Compose 界面和引擎逻辑。原生包入口为 `com.aluer.desktop.app.DesktopEntrypoint`，它只设置打包模式、数据目录、端口、Shell 和单实例等进程级默认值；运行时为 JBR 21.0.13.1-b1163.136（构建期下载并校验 SHA-512，运行时不再联网下载）。Minecraft 服务端托管的 Java 仍由引擎自动配置 Temurin，不使用桌面 JBR。

### 数据目录

| 平台 | 默认数据根目录 |
|---|---|
| Windows | `%LOCALAPPDATA%\Aluer` |
| macOS | `~/Library/Application Support/Aluer` |
| Linux | `${XDG_DATA_HOME:-~/.local/share}/aluer` |

`ALUER_HOME` / `aluer.home` 始终优先，适合便携包或自定义位置；数据布局仍是 `<根目录>/data`、`<根目录>/server`、`<根目录>/tools`。从 JAR 或源码运行时沿用原来的目录解析规则。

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

# 构建桌面原生包（当前平台）
./gradlew :desktop-app:createDistributable
./gradlew :desktop-app:packageDeb   # 或 packageRpm / packageMsi / packageDmg
./scripts/build-appimage.sh          # Linux AppImage（依赖 squashfs-tools）
```

打包时默认从 JetBrains 官方发布下载 JBR SDK 并校验 SHA-512；离线构建可先解压官方 JBRSDK，再设置 `JBR_HOME` 或 `-PjbrHome=<路径>`。当前实测 Compose 桌面包在 Wayland 会话下仍使用 XToolkit（经 XWayland）；`ALUER_AWT_TOOLKIT=auto` 作为诊断开关保留，不作为开箱即用前提。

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
# 桌面端与入口测试，不依赖图形环境
./gradlew :desktop:test :desktop-app:test --console=plain

# 服务端 / CLI 单 JAR
./gradlew dist --console=plain

# 当前平台桌面 app-image 与安装包
./gradlew :desktop-app:createDistributable --console=plain
./gradlew :desktop-app:packageDeb --console=plain   # Linux，另有 packageRpm
./gradlew :desktop-app:packageMsi --console=plain   # Windows
./gradlew :desktop-app:packageDmg --console=plain   # macOS
```

桌面原生包输出位于 `desktop-app/build/compose/binaries/main/`（`app/`、`deb/`、`rpm/`、`msi/`、`dmg/`）以及 `dist/` 下的 AppImage（`scripts/build-appimage.sh`），不会影响 `dist/aluer-serverutility.jar` 的唯一 JAR 校验；Arch Linux 可使用 `packaging/arch/PKGBUILD`。

构建、Agent 和其他模块命令统一见 [构建指南](GRADLE_BUILD.md)。开发调试配置和模块边界见 [开发指南](DEVELOPER.md)。

运行数据位于数据根目录下的 `data/` 与 `server/<实例ID>`（桌面原生包默认根目录见上表，JAR 模式默认在 Aluer 所在目录）：

- `data/desktop-settings.json`：桌面连接、主题和刷新设置
- `data/onboarding.json`：首次部署是否完成
- `data/state/instances.json`：实例状态
- `data/config/aluer.yml`：引擎配置

这些文件使用 `0600` 权限。桌面原生包的默认根目录见上表；运行已构建 JAR 时默认目录在 `dist/` 下；部署在 `/opt/serverguard` 时为 `/opt/serverguard/data` 和 `/opt/serverguard/server`。`ALUER_HOME` 或 `aluer.home` 可以覆盖根目录，旧的 `~/.aluer` 会在启动时迁移。

桌面端左侧栏与首次向导使用 `logo.png` 的单色标记，并随主题着色；完整显示名使用“Aluer ServerUtility”。

## 5. 远程连接

服务端运行 `SVC=1` 后，在另一台机器打开 Aluer 桌面端，选择“连接已有引擎”，填入启动日志中的地址和访问令牌。连接成功后：

- 远程引擎未初始化且启用了服务端部署功能时，向导继续进入部署流程，所有操作在远程主机完成。
- 远程已有实例时，直接进入服务器管理。
- 连接设置会保存，桌面端重启后继续连接该远端；在设置页可以修改地址和令牌并测试连接。
- 关闭远程桌面端不会停止远程引擎或远程服务端。
- 网页控制台已移除，REST、SSE 和 Agent 接口保留。

连接失败先检查地址、端口、防火墙和令牌；通信细节在“设置 → 连接诊断”中查看。
