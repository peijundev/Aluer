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

# 无图形显示环境（SSH/systemd/容器）自动仅启动 CLI；也可显式指定
java -jar dist/serverguard.jar --headless

# 无显示环境但仍希望尝试 GUI（例如需要观察失败信息）
java -jar dist/serverguard.jar --gui
```

启动入口为 `com.aluer.launcher.AluerLauncher`：

- **有图形显示环境**（Linux 检测 `DISPLAY`/`WAYLAND_DISPLAY`，Windows/macOS 非 headless）：
  1. 后台线程启动 `ServerGuardApplication.start(...)`，终端输出 Spring Boot 日志与 Spring Shell 交互提示符（Spring Boot 由 `ApplicationStartedEvent` 报告就绪，不等待 Spring Shell 阻塞的 runner）；
  2. 主线程启动 Compose GUI，自动连接同进程引擎 `http://127.0.0.1:<实际端口>`；若引擎配置了 `serverguard.dashboard.api-token`，令牌自动传递给 GUI；
  3. 本地合并模式默认启用自托管向导（`serverguard.selfhost.enabled=true`，显式环境变量/系统属性优先）；
  4. 关闭 GUI 窗口后关闭 Spring 上下文（优雅停止受管 Paper 服务端）并退出进程。
- **无图形显示环境 / `--headless` / `--no-gui` / `--cli`**：只启动 Spring Boot 引擎与 Spring Shell（与旧版 CLI 行为一致）。
- 兼容参数：`--server.port=...` 等 Spring Boot 参数继续透传；`--gui`、`--headless`、`--no-gui`、`--cli` 由启动器消费。
- 环境变量 `ALUER_HEADLESS=true` / `SERVERGUARD_HEADLESS=true` 可强制 CLI 模式。

> 合并后不再需要桌面端 `--embedded` / `--engine-jar` / `--agent-jar` / `--remote` 启动模型；如需连接远程引擎，使用浏览器访问 Web 控制台，或在 GUI 设置页修改连接地址。

## 3. 首次启动配置向导与页面

首次启动（`~/.aluer/onboarding.json` 未完成）显示配置向导：

- 欢迎入口：**自托管（本机安装 Paper 服务端）** 与 **连接已有引擎**；
- 自托管流程：PaperMC Fill v3 版本选择（推荐 1.21.1，按 Java 最低版本筛选）→ 黑色安装终端小窗实时显示下载/校验日志 → 展示 EULA 并同意/退出 → 自动写入 `server.properties`、注入 `serverguard-agent.jar` 与插件配置、启动 Paper、RCON 接管、等待 Agent 上线；
- 完成后写入 `~/.aluer/onboarding.json`，进入主界面。

页面：总览、Agents、ACP、Hooks、环境、模块、网络、审计、日志、设置。日志页展示合并来源的引擎/Minecraft/安装器/ACP/桌面全量日志，支持级别/来源筛选、搜索高亮、暂停/恢复、复制、Verbose（DEBUG/TRACE）与 SSE 实时流；详见 `docs/LOGGING.md`。

设置保存于 `~/.aluer/desktop-settings.json`（0600）；向导标记 `~/.aluer/onboarding.json`；自托管状态 `~/.aluer/selfhost.json`（0600）。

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
- **`Aluer - 调试（GUI + CLI）`**：Application 配置，主类 `com.aluer.launcher.AluerLauncher`，模块 `aluer-serverguard.engine-server.main`，可直接下断点调试引擎与 GUI（在图形环境中同时打开 GUI 与终端 Spring Shell）；
- **`Aluer - 生成产物（dist）`**：Gradle 配置，执行 `dist` 任务，直接生成仅有的两个产物到 `dist/`；
- **`Aluer - 终端 + GUI（本地）`**：Gradle 配置，执行 `:engine-server:bootRun`。

## 5. 迁移说明

- 独立的 `desktop` 桌面安装包构建（`packageDistributionForCurrentOS` / `packageDeb` 等）与 `desktop` 独立入口已移除；`desktop` 模块仅作为 GUI 库被 `engine-server` 合并打包。
- `DesktopSettings` 中的旧本地内嵌字段保留用于设置文件兼容，但合并形态不会启动独立引擎子进程。
- Linux 桌面/服务器上 `ServerGuardApplication` 与 GUI 在同一 JVM 中运行；无显示环境（systemd、Docker、K8s）仅启动 CLI，可继续使用 Web 控制台或 Spring Shell。
