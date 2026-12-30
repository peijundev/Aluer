# Aluer GUI（已合并入 Aluer 本体）说明

## 1. 概述

Aluer 的图形界面（Compose Multiplatform Desktop + Material 3）已与 Spring Boot 引擎 / Spring Shell CLI **合并为同一个可执行 JAR**：`serverguard.jar`（Aluer 本体）。发布产物固定只有两个：

| 产物 | 路径 | 说明 |
|---|---|---|
| Aluer 本体 | `dist/serverguard.jar` | 同一进程同时提供 Spring Boot 引擎、终端 Spring Shell CLI、Web 控制台静态资源与 Compose Desktop GUI |
| Aluer Agent 插件 | `dist/serverguard-agent.jar` | 放入 Minecraft 服务端 `plugins/` 的独立 Bukkit/Paper 插件 |

`desktop/` 模块保留为 GUI 代码库（Gradle 模块 `:desktop`，由 `:engine-server` 以运行时依赖方式打包进本体 JAR），不再产出独立的桌面安装包（Deb/Msi/Dmg）或独立可执行发行版。

## 2. 启动方式

```bash
# 仓库根目录：构建两个产物并在当前终端启动 Aluer 本体（GUI + CLI）
./aluer

# 已有产物时直接启动
java -jar dist/serverguard.jar

# 显式激活 Spring Profile（desktop=GUI+Spring Shell；cli=仅 Spring Shell；server=无头服务端）
java -jar dist/serverguard.jar --spring.profiles.active=desktop
java -jar dist/serverguard.jar --spring.profiles.active=cli
java -jar dist/serverguard.jar --spring.profiles.active=server

# 兼容旧开关（映射为对应 Profile）
java -jar dist/serverguard.jar --headless

# 无显示环境但仍希望尝试 GUI（例如需要观察失败信息）
java -jar dist/serverguard.jar --gui
```

启动入口为标准 Spring Boot 主类 `com.aluer.ServerGuardApplication`：

- **Profile 解析**：`AluerStartupProfiles` 优先采用显式 `--spring.profiles.active=...`、`SPRING_PROFILES_ACTIVE` 或 `-Dspring.profiles.active=...`；未指定时按旧 UI 开关与运行环境自动选择：`--gui` → `desktop`；`--cli` → `cli`；`--headless`/`--no-gui` 有 TTY → `cli`、否则 `server`；无参数时图形显示环境（需存在 `DISPLAY` 或 `WAYLAND_DISPLAY`）→ `desktop`，仅 TTY → `cli`，否则 `server`。环境变量 `GUI=0`（或 `GUI=false`/`ALUER_GUI=0`）强制 `cli`，由 CLI 负责首次初始化（优先于 `--gui`，但不覆盖显式 Spring Profile）。
- **CLI 首次初始化**：`cli` Profile 下若 `onboarding.json` 未完成且实例未初始化，`CliSetupWizardAutoRunner` 在自托管恢复之后、Spring Shell 之前运行终端向导（版本/build/下载进度/EULA 展示与 `agree`/`decline`/初始化启动），等价于桌面端 `SetupWizard`；非交互终端跳过并提示使用 `wizard` 或 `selfhost install ... --accept-eula`。所有管理页面能力均有对应 Shell 命令（服务器管理、ACP、配置中心、日志、Agents、Hooks）以及 `api` 通用兜底命令，详见 `docs/USER_MANUAL.md`。
- **`desktop` Profile**（Linux 检测 `DISPLAY`/`WAYLAND_DISPLAY`，Windows/macOS 非 headless）：
  1. Spring Boot 在 Spring 容器内以 `@Order` 早于交互式 Shell 的 `ApplicationRunner` 启动监控与自托管恢复；
  2. `DesktopGuiLauncher` 在独立线程启动 Compose GUI，自动连接同进程引擎 `http://127.0.0.1:<实际端口>`；若引擎配置了 `serverguard.dashboard.api-token`，令牌自动传递给 GUI；
  3. 主线程随后进入标准 Spring Shell 交互提示符，终端输出 Spring Boot 日志；
  4. 本地桌面 Profile 默认启用自托管向导（`serverguard.selfhost.enabled=true`，显式环境变量优先）并绑定 `127.0.0.1`；
  5. 关闭 GUI 窗口后关闭 Spring 上下文（优雅停止受管 Paper 服务端）并退出进程。
- **`cli` / `server` Profile**：不启动 GUI；`cli` 提供交互式 Spring Shell，`server` 默认关闭交互式 Shell（可用 `SERVERGUARD_SHELL_INTERACTIVE=true` 开启），用于 systemd/容器/无头部署。
- **`dev` Profile**：调试修饰配置（`com.aluer` DEBUG 日志与 Verbose），与上述 Profile 组合使用。
- 兼容参数：`--server.port=...` 等 Spring Boot 参数继续透传；`--gui`、`--headless`、`--no-gui`、`--cli` 在入口消费并剥离。
- 环境变量 `ALUER_HEADLESS=true` / `SERVERGUARD_HEADLESS=true` 强制选择非桌面 Profile；`GUI=0` 明确强制 CLI 初始化。

> 合并后不再需要桌面端 `--embedded` / `--engine-jar` / `--agent-jar` / `--remote` 启动模型；如需连接远程引擎，使用浏览器访问 Web 控制台，或在 GUI 设置页修改连接地址。

## 3. 首次启动部署向导与页面

首次启动（`<Aluer目录>/data/onboarding.json` 未完成）显示 **部署** 向导（设置页“部署”卡片可重新打开）：

- 欢迎入口：**部署本地服务端** 与 **连接已有引擎**；
- 进入部署后首先选择服务端品牌：**Paper、Purpur、Folia、Leaves、Leaf、Velocity、Fabric、Forge、NeoForge**（卡片展示 RCON/Agent/EULA/插件或模组目录/配置格式能力），再选择该品牌的版本与构建/加载器（目录来自 PaperMC Fill v3 / Purpur / LeavesMC API / Leaf GitHub Releases / Fabric Meta / Forge / NeoForge 上游元数据，支持预发布开关）；
- 黑色安装终端实时显示下载/SHA-256 校验/Forge、NeoForge 安装器/托管 Temurin Java 日志；需要 Mojang EULA 的平台展示官方 EULA 并由用户明确同意（Velocity 自动跳过 EULA 与 RCON，以控制台模式初始化）；初始化阶段写入平台配置（`server.properties` 或 `velocity.toml`）、注入对应 Agent（Bukkit 插件或平台原生 Agent Mod；产物缺失时降级为 RCON/控制台托管）、启动服务端并接管；
- 多实例管理位于“服务器”页：新建实例时选择平台，下载/安装/切换版本（同平台切换保留世界、配置、EULA 与插件/模组，失败回滚）、启停/重启、实时控制台、服务器身份广播、玩家原生控制（kick/ban/pardon/op/deop/whitelist）以及 `plugins/`/`mods/` 上传、启停、删除与受保护 Agent 标识；
- 完成后写入 `<Aluer目录>/data/onboarding.json`，进入主界面。

**主界面布局（参考 Android 系统设置）**：采用 Material 3 平板/折叠屏设置双栏——左侧为设置首页风格导航（顶部 `logo.png` + “设置 / Aluer ServerUtility” 标题、引擎连接状态卡、圆角搜索框、按“设备与运行 / 安全与网络 / 系统”分组的导航列表，每项带 40dp 圆形 tonal 图标容器与摘要，选中项为 tonal pill），左侧搜索框可按页面标题、摘要与别名（如 `motd`、`claude`、`verbose`、`令牌`）即时过滤设置项；右侧为详情区，顶部是 Android 设置式大标题栏（页面大标题、副标题、连接状态胶囊、刷新按钮与溢出菜单：深浅主题切换、自动刷新开关、刷新间隔 3/5/10/30/60 秒），内容区居中限宽（最大 1120dp），以 24dp 大圆角分组卡片与设置行承载各页面内容。主题令牌同步 Android Settings 圆角/密度（`AluerDensity.settingsPaneWidth` 等），深浅主题均适用。

页面：总览、服务器、Agents、ACP、Hooks、环境、模块、网络、审计、日志、设置。日志页展示合并来源的引擎/Minecraft/安装器/ACP/桌面全量日志，支持级别/来源筛选、圆角搜索栏高亮、暂停/恢复、复制、Verbose（DEBUG/TRACE）与 SSE 实时流；详见 `docs/LOGGING.md`。服务器页包含多平台实例列表、电源/控制台/广播/玩家操作、`server.properties`（MOTD、64×64 图标、正版验证等）/`velocity.toml` 配置表单、平台版本选择与插件/模组管理。首次启动部署向导 `SetupWizard` 使用同一 Material 3 圆角卡片与步骤胶囊样式，首页步骤为“选择品牌 → 选择版本 → 下载安装 → EULA → 初始化接管 → 完成”。

设置保存于 `<Aluer目录>/data/desktop-settings.json`（0600）；向导标记 `data/onboarding.json`；多实例状态 `data/state/instances.json`（0600）；全量配置 `data/config/aluer.yml`（0600）。页面新增“服务器”页与设置页内“引擎全量配置”。

## 4. 构建、调试与测试

```bash
# 仅运行 GUI 代码库的单元测试（不依赖图形环境）
./gradlew :desktop:test --console=plain

# 生成两个发布产物到 dist/
./gradlew dist --console=plain
# 产物：dist/serverguard.jar（Aluer 本体：GUI + CLI）
#       dist/serverguard-agent.jar（Agent 插件）

# 生成引擎/Agent 构建产物到各模块 build/libs
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain
```

IDE 配置：

- `.idea/gradle.xml` 关联 Gradle 多模块（JDK 21 `ms-21`）；
- **`Aluer - 调试（GUI + CLI · dev,desktop）`**：Application 配置，主类 `com.aluer.ServerGuardApplication`，模块 `aluer-serverguard.engine-server.main`，程序参数 `--spring.profiles.active=dev,desktop`，可直接下断点调试引擎与 GUI（同时打开 GUI 与终端 Spring Shell）；
- **`Aluer - 调试（Spring Shell CLI · dev,cli）`**：仅终端 Spring Shell；
- **`Aluer - 调试（服务端 · dev,server）`**：无头服务端；
- **`Aluer - 生成产物（dist）`**：Gradle 配置，执行 `dist` 任务，直接生成仅有的两个产物到 `dist/`；
- **`Aluer - 终端 + GUI（本地）`**：Gradle 配置，执行 `:engine-server:bootRun --args=--spring.profiles.active=dev,desktop`。

所有本地数据位于 `<Aluer所在目录>/data` 与 `<Aluer所在目录>/server/<实例ID>`（运行 `dist/serverguard.jar` 时为 `dist/data` 与 `dist/server`；部署在 `/opt/serverguard` 时为 `/opt/serverguard/data` 与 `/opt/serverguard/server`；IDE/开发为项目根目录下）。启动时自动迁移旧 `~/.aluer` 与旧默认服务端目录；`aluer.home`/`ALUER_HOME` 可覆盖 Aluer 所在目录。GUI 侧边栏与首次向导徽标使用 `logo.png`。

## 5. 迁移说明

- 独立的 `desktop` 桌面安装包构建（`packageDistributionForCurrentOS` / `packageDeb` 等）与 `desktop` 独立入口已移除；`desktop` 模块仅作为 GUI 库被 `engine-server` 合并打包。
- `DesktopSettings` 中的旧本地内嵌字段保留用于设置文件兼容，但合并形态不会启动独立引擎子进程。
- Linux 桌面/服务器上 `ServerGuardApplication` 与 GUI 在同一 JVM 中运行；无显示环境（systemd、Docker、K8s）仅启动 CLI，可继续使用 Web 控制台或 Spring Shell。
