# Gradle 多模块构建与重构验证说明

本文档记录 Aluer ServerUtility 从单模块 Maven + 旧前端迁移到 Gradle 多模块（Kotlin + Java）后的模块结构、构建命令、各阶段实现与已核实的验证结果。架构总览见 `docs/ARCHITECTURE.md`，协议与专项说明见 `docs/AGENT_PROTOCOL.md`、`docs/ACP.md`、`docs/ENV.md`、`docs/DESKTOP_CLIENT.md`、`docs/SELF_HOSTED_SETUP.md`、`docs/LOGGING.md`。

## 1. 工具链

- JDK：21（各模块通过 `java.toolchain` / `kotlin.jvmToolchain(21)` 固定）。
- Gradle：8.14.3 Wrapper（`./gradlew`），`gradle/wrapper/gradle-wrapper.properties` 的 `distributionUrl` 指向阿里云镜像 `https://mirrors.aliyun.com/macports/distfiles/gradle/gradle-8.14.3-bin.zip`。
- 依赖仓库：`settings.gradle.kts` 优先使用阿里云 Maven 镜像（`gradle-plugin`、`public`、`google`），以 Maven Central、Google、PaperMC、CodeMod 官方仓库兜底。
- 版本目录：`gradle/libs.versions.toml` 统一维护 Kotlin 2.5.0、Compose Multiplatform 1.13.0、Spring Boot 3.2.0、Paper API 1.21.1-R0.1-SNAPSHOT、PacketEvents 2.7.0、kotlinx.serialization 1.13.0、kotlinx.coroutines 1.11.0 等版本。
- Kotlin 插件在根 `build.gradle.kts` 以 `apply false` 声明，子模块复用同一插件实例；根构建另注册 `installWebConsole`（`npm ci`）与 `buildWebConsole`（`npm run build`）辅助任务。

## 2. 模块清单（21 个 Gradle 模块 + web-console）

| Gradle 模块 | 目录 | 主要职责 | 测试数 |
|---|---|---|---|
| `:protocol` | `protocol/` | Agent 协议 v2 信封/载荷 DTO、ACP JSON-RPC 协议 DTO、EnvironmentProfile 模型、自托管 Setup DTO、统一日志 DTO、Server 管理 DTO、Config DTO、AluerPaths 路径工具 | 46 |
| `:env-manager` | `env-manager/` | `.env` 解析与变量注入、密钥脱敏、Profile 存储与校验、工作区上下文、Minecraft 服务器环境快照、载入编排 | 67 |
| `:agent-acp` | `agent-acp/` | ACP 客户端运行时：stdio JSON-RPC 传输、进程管理、会话与流式事件映射、权限代理、fs/terminal 回调与路径沙箱 | 47 |
| `:core` | `core/` | 领域模型、平台抽象、ServerGuardConfig、RconClient（无 Spring 依赖） | 28 |
| `:security:anticheat` | `security/anticheat/` | 反作弊检测（战斗/移动/世界/玩家）与 Grim 数学库移植代码 | 42 |
| `:security:network` | `security/network/` | 网络边界防护、DDoS、协议安全、威胁情报、流量分析 | 0 |
| `:security:defense` | `security/defense/` | 主机与服务器防御、入侵检测、WAF 核心、基线加固、取证、事件响应 | 12 |
| `:security:protection` | `security/protection/` | 审计、备份、聊天安全、惩罚、VPN 检测、世界管理与 6 个服务端协议防护服务 | 34 |
| `:intelligence:ai` | `intelligence/ai/` | 自适应阈值、AIStrategyEngine、异常/攻击检测、时间序列预测与分析结果模型 | 0 |
| `:intelligence:ml` | `intelligence/ml/` | 行为画像、战斗模式识别、移动分析、威胁评分 | 0 |
| `:intelligence:kernel` | `intelligence/kernel/` | Aluer Kernel 信号融合、内核任务总线、自愈编排 | 4 |
| `:intelligence:hooks` | `intelligence/hooks/` | ACP Hooks 框架：HookPoint/策略/定义校验/提示渲染/结构化解析/注册表/运行历史/HookAiPort 端口 | 12 |
| `:operations:monitor` | `operations/monitor/` | 进程/资源/连接/日志监控、指标采集、性能剖析、定时任务 | 29 |
| `:operations:notify` | `operations/notify/` | 邮件告警、Webhook、攻击报告、数据导出 | 0 |
| `:operations:console` | `operations/console/` | Mirage Shield、Operations Center、SSH 网关、引擎握手；AluerSovereignEngine 与 AIAutonomousService | 3 |
| `:operations:cli` | `operations/cli/` | Spring Shell 命令、AI 终端、TestService | 0 |
| `:operations:deploy` | `operations/deploy/` | 插件系统（PluginManager 等）与 AgentDeployService（独立 JAR 复制 + SHA-256 校验） | 22 |
| `:operations:selfhost` | `operations/selfhost/` | 自托管/多实例 Paper 1.17+ 安装与接管：Fill v3 版本/下载校验、EULA、server.properties、Agent 插件配置注入、受管 Paper 进程、每实例 RCON、实例注册表、托管 Temurin Java、状态机（无 Spring 依赖） | 60 |
| `:agent-plugin` | `agent-plugin/` | Kotlin 重写的 Bukkit/Paper Agent（协议 v2 客户端、8 个监听器、BukkitCommandBridge、命令与指标），产出独立 `serverguard-agent.jar` | 41 |
| `:engine-server` | `engine-server/` | Spring Boot 启动入口与 Profile 解析、认证令牌过滤器、Web/SSE/WS 控制器、ServerInstanceManager/ServerController/多实例 Agent 网关、ACP 引擎与一键连接、HookService、CoreBeansConfig、统一日志总线、AluerConfigService/ConfigController 全量设置、SelfHostConfig/SelfHostedBootstrap/SetupController、Spring Shell 命令、集成测试 | 339 |
| `:desktop` | `desktop/` | Compose Multiplatform Desktop GUI 库（Material 3，首次自托管向导、全量日志页；作为 `:engine-server` 运行时依赖合并打入单一 `serverguard.jar`，不再单独发布桌面安装包） | 103 |
| `web-console/` | `web-console/` | Vite + React 19 Material 3 Web 控制台（非 Gradle 模块，npm 构建，产物输出到 engine-server 静态资源目录） | 浏览器端冒烟（见下） |

合计 **889 项 JUnit 测试全部通过**（0 失败、0 错误、0 跳过，共 16 个含测试的 Gradle 模块）。

## 3. 常用命令

```bash
# 全量测试（全部 Gradle 模块，889 项）
./gradlew clean test --console=plain

# 仅运行单个模块测试
./gradlew :engine-server:test --console=plain
./gradlew :desktop:test --console=plain
./gradlew :protocol:test :env-manager:test :agent-acp:test --console=plain
./gradlew :agent-plugin:test :intelligence:hooks:test :operations:deploy:test :operations:selfhost:test --console=plain

# 打包引擎与独立 Agent 插件
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain
# 产物：engine-server/build/libs/serverguard.jar
#       agent-plugin/build/libs/serverguard-agent.jar

# 生成发布产物到产物目录 dist/（IDE 配置「Aluer - 生成产物（dist）」等价于此任务）
./gradlew dist --console=plain
# 产物：dist/aluer-serverutility.jar（唯一产物，内嵌全部平台 Agent；启动/部署释放到 tools/）

# Web 控制台（需 Node 20+ / npm）
cd web-console && npm ci && npm run build
# 或通过根任务：./gradlew buildWebConsole --console=plain
# 产物输出到 engine-server/src/main/resources/static（index.html + console-assets/）

# Aluer 本体（GUI + CLI 合一，单一 JAR）
./aluer                                                      # 构建 dist/ 并在当前终端启动（自动选择 Profile）
java -jar dist/aluer-serverutility.jar                               # 直接启动 Aluer 本体（自动选择 Profile）
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop # GUI + Spring Shell 终端
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli     # 仅 Spring Shell 终端
java -jar dist/aluer-serverutility.jar --spring.profiles.active=server  # 无头服务端（容器/systemd）
java -jar dist/aluer-serverutility.jar --spring.profiles.active=dev,desktop # IDE 调试等价参数
java -jar dist/aluer-serverutility.jar --headless                    # 兼容旧开关：非 TTY 映射为 server
./gradlew :engine-server:bootRun --args="--spring.profiles.active=dev,desktop"  # Gradle 本地调试
./gradlew :desktop:test --console=plain                      # 仅 GUI 代码库单元测试
```

如本机 `JAVA_HOME` 未指向 JDK 21，可显式指定：

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew test --console=plain
```

## 4. 各阶段实现与验证状态

### P1–P5：本机启动体验、自托管向导与统一日志（2026-12-27 增量）
- **GUI 与 CLI 合并（单一 Aluer 本体 JAR）+ Spring 原生重构**：`engine-server` 以运行时依赖方式打包 `desktop` GUI 库；`serverguard.jar` 入口为标准 Spring Boot 主类 `com.aluer.ServerGuardApplication`，通过 `AluerStartupProfiles` 将显式 profile 或旧开关/显示环境/TTY 映射为 `desktop`/`cli`/`server`（可与 `dev` 组合）。`desktop` Profile 下 `DesktopGuiLauncher` 作为高优先级 `ApplicationRunner` 在独立线程启动 Compose GUI 并连接同进程引擎（实际端口与 API 令牌）；`ServerGuardService` 与 `SelfHostedBootstrap` 改为负 `@Order` 的 `ApplicationRunner`，在交互式 Spring Shell（`DefaultShellApplicationRunner`，`@Order(0)`）之前执行启动监控与自托管恢复；关闭 GUI 后关闭 Spring 上下文并退出。`dist` 任务仅输出唯一产物 `dist/aluer-serverutility.jar`（GUI + CLI + 内嵌全部平台 Agent，启动/部署时释放到 `<AluerDir>/tools/`）；`desktop` 模块不再配置 nativeDistributions/独立安装包，`release.yml` 移除桌面打包矩阵。`aluer`/`aluer.cmd` 构建 `dist` 后用当前 Java 启动 `dist/aluer-serverutility.jar`；容器/systemd 使用 `--spring.profiles.active=server`。
- **首次部署向导**：`desktop/.../config/OnboardingStore.kt`（`~/.aluer/onboarding.json`）、`ui/setup/SetupWizard.kt`、`ui/setup/InstallerConsole.kt` 与 `AppState` 的 setup 状态/动作实现入口选择（自托管 / 连接已有引擎）、Paper 版本选择、下载黑色安装终端、EULA 展示/同意/退出、初始化步骤清单与完成摘要；状态由引擎 `/api/setup/status` 轮询驱动。设置页新增自托管状态卡片与“打开部署”。
- **自托管后端与指标**：新增 `:operations:selfhost`（无 Spring 依赖）+ `engine-server` 的 `SelfHostConfig`/`SelfHostedBootstrap`/`SetupController`。实现 PaperMC Fill v3 版本/构建目录（Java 最低版本兼容筛选、推荐 1.21.1）、流式下载与 SHA-256/size 校验、EULA 抓取缓存与 `eula.txt` 显式同意写入、`server.properties` 合并写入、Agent 插件复制与 `plugins/AluerServerGuard/config.yml` 生成、受管 Paper 进程启动/停止/日志采集、RCON 重试接管与周期探活、状态文件（`~/.aluer/selfhost.json`，0600）与启动恢复/autoStart；`RconClient` 重写为线程安全的 Socket 实现（配置变更自动重连），`ResourceMonitor`/`ConnectionMonitor` 优先使用内置 RCON；自托管启用时跳过 `ProcessMonitor` 的 `systemctl` 保活，修正 `ResourceMonitor` 内存占比为 Minecraft 进程 RSS 相对宿主机总内存（0–100%）并限制 CPU 显示上限 100%。
- **统一日志**：`protocol/log/LogEvent.kt`、`engine-server/.../logs/`（`EngineLogHub` 环 10k + 订阅者有界队列 + 脱敏 + `LogStreamAppender` 挂载 Logback + `LogLevelService` 持久化 Verbose 开关）、`LogController`（`/api/logs/history`、`/api/logs/stream` SSE、`/api/logs/settings`）；ACP stderr 经 `StdioJsonRpcTransport` 回调进入日志总线。桌面新增“日志”导航页（`LogsPage`、`LogRow`、`LogHighlighter`、`LogStreamClient`）：级别/来源筛选、搜索高亮、ANSI 去除与关键词/异常栈配色、暂停/恢复、复制、Verbose（DEBUG/TRACE）切换、SSE 断线续传与 overflow 回补。Logback 控制台改为 ANSI 彩色并统一日志目录为 `${SERVERGUARD_LOG_DIR:-~/.aluer/logs}`。
- **协议稳定性**：`WebMvcConfig` 将 Spring 6.1 默认的 kotlinx.serialization 消息转换器替换为 `encodeDefaults=true`，确保 Setup DTO 的默认字段（phase、serverRunning 等）稳定输出；`JacksonConfig` 与 `spring.jackson.default-property-inclusion=always` 保证 Jackson 路径同样完整。
- 上述模块新增测试：protocol +2、operations:selfhost 41、engine-server 新增日志/自托管相关 10 项（合计 326）、desktop +17（合计 103）。

### 2026-12-29：数据收归 / 多实例服务器管理 / 全量配置中心 / ACP 一键连接 / 多版本 Paper

- **数据目录收归 Aluer 所在目录**：新增 `protocol/.../paths/AluerPaths.kt` 与 `engine-server/.../data/AluerDataBootstrap.kt`；启动前设置 `aluer.home`、`aluer.data.dir` 并自动迁移旧 `~/.aluer`（保留旧目录）与旧默认服务端目录；统一布局为 `<Aluer目录>/data/{config,state,logs,cache,envs,java,npm-cache,reports,plugins,shell}` + `<Aluer目录>/server/<instanceId>`；Logback、Spring Shell 历史、DesktopSettings、Onboarding、LogLevel、Eula、EnvironmentProfileStore 路径全部切换。
- **多实例 Paper 1.17+**：新增 `ServerInstance`/`ServerInstanceStore`（`data/state/instances.json`，0600，迁移旧 `selfhost.json`）/`ServerInstanceManager`；每实例独立 `MinecraftServerProcessManager`、RCON 端点（`RconClient.setEndpoint`）、`SelfHostedSetupService` 状态机与日志 `instanceId` 字段；`MinecraftAgentGateway` 按 agentId 支持实例独立 token；`SelfHostedBootstrap` 启动恢复/关闭全部实例；`ServerController` 提供 `/api/server/instances/**` 实例 CRUD、下载/EULA/初始化、启停/重启、版本切换（保留世界/EULA、失败回滚）、控制台/广播/玩家原生控制、Java 运行时管理；旧 `/api/setup/*` 委托默认实例。GUI 新增“服务器”页与 Web 新增 `/server` 页；Spring Shell 新增 `server list/start/stop/restart/console/broadcast/players/ban/kick`。
- **Paper 版本与托管 Java**：`PaperApiClient` 仅保留 Paper 1.17+，支持预发布开关、任意 build 与 Fill v3 推荐 JVM 参数（`MinecraftServerProcessManager.validateJvmFlags` 仅允许 `-X*`/`-XX:*`/`-D*`）；新增 `ManagedJavaRuntimeManager` 从 Adoptium API 下载 Temurin、校验 SHA-256、安全解压到 `data/java`；`agent-plugin`/`core`/`protocol` 编译目标调整为 Java 17，`agent-plugin` 使用 Paper 1.17.1 API 编译。
- **全量设置中心**：新增 `AluerConfigService` + `ConfigController`（`GET/PUT /api/config`），反射生成全部 `serverguard.*`/`aluer.*` 字段（352 个字段，含 `webhook`/`report`），密钥脱敏/留空保持、类型范围校验、持久化 `data/config/aluer.yml`（0600，Spring `spring.config.import` 加载）与实时应用/重启标记；GUI 设置页与 Web 设置页新增动态表单。
- **ACP 一键连接**：新增 `SystemAgentDetector`/`AcpIntegrationService` + `/api/acp/integrations`、`/api/acp/quick-connect`，检测本机 `claude`/`codex` 与 `claude-code-acp`/`codex-acp`，缺失适配器时通过 `npx -y @zed-industries/claude-code-acp|codex-acp` 启动且 `npm_config_cache` 指向 `data/npm-cache`；GUI/Web ACP 页新增一键连接卡片。
- **Logo**：`desktop/src/main/resources/logo.png` 替换导航栏与首次向导的 “A” 徽标，并设置窗口图标。
- 新增测试覆盖：`AluerPathsTest`、`ServerInstanceStoreTest`、`ServerRuntimeHelpersTest`、`ManagedJavaRuntimeManagerTest`、`PaperApiModernCatalogTest`、`AluerConfigServiceTest`、`AcpIntegrationServiceTest` 等；全量 `./gradlew test` 通过（889 项，0 失败；`agent-acp` 的 stderr 超时测试在高负载下偶发，单独重跑通过），Web `npm run build` 通过。

### M0 / M1：Gradle 脚手架与模块迁移
- 建立 Gradle 8.14.3 Wrapper（阿里云镜像）、版本目录、多模块 settings；Java 21 + Kotlin 2.5.0 混编；原 456 项存量测试全部分配到对应模块并保持通过。
- `core` 去除 Spring 依赖，`ServerGuardConfig`/`RconClient` 由 `engine-server` 的 `CoreBeansConfig` 注册并按 `serverguard` 前缀绑定；`PluginManager` 通过注入的 Bean 查找函数访问 Spring 容器（`PluginSystemService` 传入 `ApplicationContext::getBean`），不再使用全局静态 `ServiceRegistry`；`NetworkThreatFusionService`/`ProtocolAnalysisService` 迁入 `security:defense` 以打破循环依赖。
- 旧 `src/` 单模块目录、根 `pom.xml`、`apache-maven-3.9.6/`、`maven.zip` 与旧 `frontend/` 已移除。

### M2：Agent 协议 v2 与重写
- `protocol/agent` 定义 v2 信封与强类型载荷（11 项协议测试）；`engine-server` 实现 `MinecraftAgentGateway`（`/agent/v2`，握手/令牌/能力校验、重复连接抢占、命令与结果关联、审计、事件记录）、`AgentRegistry`、`AgentController`（`/api/agents*`）、`LegacyAgentWebSocketHandler`（`/agent` 返回 `LEGACY_PROTOCOL` 升级提示并关闭）。
- `agent-plugin` 用 Kotlin 全面重写：`AgentClient` 状态机（握手、心跳、有界队列、指数退避重连、COMMAND 处理与回执）、`AgentConfig`、`BukkitCommandBridge`、`CommandInputValidator`、`AluerCommandExecutor`、8 个事件监听器；构建产物为自包含 fat 插件 JAR（含 Kotlin 标准库、kotlinx.serialization、protocol 与 core 平台类、`plugin.yml`、`config.yml`，排除 gson/slf4j-api/paper-api 与测试类）。
- `AgentDeployService` 改为复制独立 `serverguard-agent.jar`（支持 `agent-jar-path`、系统属性、环境变量与自动探测），校验 SHA-256、写入 `.sha256` 边车、解析 `plugin.yml` 版本/主类、已一致时跳过复制。

### M3：ACP Client、Hooks、Environment Manager 与旧模型移除
- `agent-acp` 完成 ACP 客户端运行时与 mock ACP Agent 集成测试（47 项）；`env-manager` 完成 Profile/`.env`/工作区/Minecraft 环境快照与就绪检查（67 项）；`intelligence:hooks` 完成 Hook 模型、模板渲染、JSON 提取/结果解析、定义存储与运行历史（12 项）。
- `engine-server` 新增 `AcpEngineService`（Profile 管理、ACP 子进程启动与 Prompt 会话复用、权限映射、工作区沙箱）、`HookService`（Hook CRUD、执行编排、冷却/并发限制、运行历史与审计）、`AcpController`、`HookController`。
- 原内置模型客户端已彻底移除：对应客户端类、`serverguard.ai.*` 旧模型配置段与 `*_API_KEY` 旧环境变量、旧模型测试接口与测试命令均已删除；相关调用点迁移为 Hook 或确定性降级路径，配置改为 `serverguard.ai.hooks.*` 与 `serverguard.security.autonomy.ai-hook-dominant`。源码、配置与部署清单中已无旧模型字段/依赖。
- 新增 `ApiTokenFilter`：配置 `serverguard.dashboard.api-token`（`SERVERGUARD_API_TOKEN`）后保护全部 `/api/**`（Bearer 头、`X-Aluer-Token` 头或 SSE `?token=`）。

### M4：Material 3 Desktop 客户端
- `desktop/` 完成 Compose Multiplatform Material 3 客户端：主题 web/暗切换与完整设计令牌映射、NavigationRail 应用壳、9 个功能页面（总览/Agents/ACP/Hooks/环境/模块/网络/审计/设置）、Canvas 内存历史趋势、ConfirmDialog/Snackbar/DataTable 等组件、可选 Bearer 令牌、SSE 断线降级轮询；`~/.aluer/desktop-settings.json`（0600）持久化；后续已改为合并进 `engine-server` 单一 `serverguard.jar`（GUI + CLI 同进程）。
- 验证：`:desktop:test` 通过；当前形态已调整为 `desktop` 作为 GUI 库合并进 `engine-server` 的单一 `serverguard.jar`（见 P1–P5 增量说明），不再产出独立安装包。

### M5：Material 3 Web 控制台
- `web-console/` 完成 Vite + React 19 Material 3 控制台：由 `config/design-tokens/material3.json` 生成 CSS 令牌（深/浅主题）、9 个页面（总览/Agents/ACP/Hooks/环境/模块/网络/审计/设置）、SSE 实时流与断线轮询回退、可选 Bearer 令牌、Hooks/ACP/环境管理操作。
- 验证：`npm run build` 成功，产物 `engine-server/src/main/resources/static/index.html`（1.65 kB）与 `console-assets/index-CmZWjzBh.css`（57.3 kB，gzip 9.1 kB）、`console-assets/index-gELL8ia9.js`（376.6 kB，gzip 113.7 kB）；旧 `nebula-assets` 已被清理；开发服务器（4173）页面与模块冒烟通过；使用 mock 后端 + 无头 Chrome 完成 9 个页面核心交互 30/30 冒烟通过。

### M6：清理、文档与交付
- 更新 `README.md`、`README_EN.md`、`docs/USER_MANUAL.md`、`docs/PROJECT_SUMMARY.md`、`docs/DEVELOPER.md`、`docs/Docker_K8S部署.md`、`docs/ACP.md`；新增 `docs/ARCHITECTURE.md`、`docs/AGENT_PROTOCOL.md`、`docs/ENV.md`、`docs/DESKTOP_CLIENT.md`；K8s ConfigMap/Secret 与 Docker Compose 同步新令牌变量并移除旧模型键。
- `.github/workflows/ci.yml`、`release.yml` 改为 web-console + Gradle 构建；最终只上传 `serverguard.jar`（Aluer 本体：GUI + CLI）与 `serverguard-agent.jar`（Agent 插件）两个产物；`Dockerfile` 为 Node（web-console）→ Gradle（bootJar + agent jar）→ JRE 21 三阶段构建，容器入口使用 `--spring.profiles.active=server`。
- `.idea/` 已整理为 Gradle 链接工程：`.idea/gradle.xml` 关联全部 21 个子项目并使用 JDK 21（`ms-21`）；移除旧 Maven 工程管理配置、旧 `serverguard` 单模块 `serverguard.iml`、旧 `target/serverguard.jar` 库引用、旧 Maven/JUnit/JAR 运行配置与前端 `node_modules` 库映射。`compiler.xml` 仅保留 JDK 21 字节码目标与 `engine-server` 的 `-parameters` 编译参数。
- `.idea/runConfigurations/` 同步整理为：Gradle 任务配置（`Aluer - 生成产物（dist）`、`Aluer - 终端 + GUI（本地）`、`Gradle - All Tests`、`Gradle - Clean Test`、`Gradle - Package Engine and Agent`、`Gradle - Desktop Tests`、`Gradle - Build Web Console`），以及可直接下断点的 Java 应用程序调试配置：
  - `Aluer - 调试（GUI + CLI · dev,desktop）` / `Aluer - 调试（Spring Shell CLI · dev,cli）` / `Aluer - 调试（服务端 · dev,server）`：Application 配置，主类 `com.aluer.ServerGuardApplication`，模块 `aluer-serverguard.engine-server.main`，分别使用 `--spring.profiles.active=dev,desktop` / `dev,cli` / `dev,server`，工作目录项目根目录；可直接断点调试 GUI、Spring Shell 命令与自托管启动链路。另有 `Gradle - Engine Tests`、`Gradle - Selfhost Tests` 等测试配置。

## 5. 最终验证记录

- `JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew clean test --console=plain`：BUILD SUCCESSFUL，16 个含测试模块共 **889 项测试全部通过**（各模块数量见上表；0 失败、0 错误、0 跳过）。
- Spring 原生启动/Profile/默认目录改造（2026-12-28）：
  - 标准入口 `com.aluer.ServerGuardApplication` + `AluerStartupProfiles`（`desktop`/`cli`/`server`/`dev`）与 `application-*.yml`；`DesktopGuiLauncher` 作为 Spring Bean 在独立线程启动 GUI；`ServerGuardService` 与 `SelfHostedBootstrap` 改为负 `@Order` 的 `ApplicationRunner` + `@PreDestroy`；删除 `AluerLauncher` 与静态 `ServiceRegistry`，`PluginManager` 改为注入式 Bean 查找；`AITerminal` 构造器注入；新增 `SelfHostShellCommands`（`selfhost status/start/stop`）；`LogHub`/`LogSecretRedactor` 注册为 Bean 注入。
  - 修复 Spring Shell 3.1.3 `NonInteractiveShellRunner` 将 Spring Boot 参数当作 Shell 命令执行的问题（关闭 `spring.shell.noninteractive.enabled` / `script.enabled`）；`cli` Profile 在 Shell 退出后关闭上下文并退出进程。
  - 自托管默认安装目录曾改为 `<Aluer 所在目录>/aluer-server`（`DefaultAluerPaths`）；2026-12-29 进一步统一为 `<Aluer目录>/data` + `<Aluer目录>/server/<instanceId>`（见上方 2026-12-29 增量），保留旧配置覆盖与逐级回退语义；`AluerStartupProfilesTest`、`DefaultAluerPathsTest` 等测试持续通过，当前全量 889 项通过。
  - 实测 `--spring.profiles.active=server` 启动单 JAR：`/api/health` 200，`/api/setup/status` 的 `defaults.serverDir` 为 `/home/zpjdev/IdeaProjects/Aluer/dist/aluer-server`；`cli` Profile 在 PTY 中执行 `selfhost status` 成功；`desktop` Profile 在 linux-use 虚拟桌面同时显示 `Aluer ServerUtility` 窗口与终端 Spring Shell 提示符。
- `./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain`：成功产出合并后的 `serverguard.jar`（约 107 MB，内含 Compose GUI、Skiko、引擎与 Web 控制台静态资源）与 `serverguard-agent.jar`（约 3.5 MB）。`./gradlew dist` 仅将这两个 JAR 复制到 `dist/`。
- 真实引擎 HTTP/SSE 冒烟（隔离 `user.home`，`SERVER_PORT=18081/18083/18085`，`SERVERGUARD_API_TOKEN=test-token`，`SERVERGUARD_SELFHOST_ENABLED=true`）：
  - `/api/health` 无令牌 401、Bearer 令牌 200；
  - `/api/logs/history` 返回引擎启动全量日志；`PUT /api/logs/settings {"verbose":true}` 后出现 DEBUG 日志（含请求/Spring 调试）；`/api/logs/stream` 输出 `event:ready`、`event:log`（带 `id` 与 JSON `LogEntry`）；
  - `/api/setup/status` 完整输出默认字段（`phase=NOT_CONFIGURED`、`serverRunning=false` 等）；`/api/setup/paper/versions` 通过 Fill v3 返回 57 个稳定版本并正确标记 `26.4.x`（Java 25）不兼容、推荐 `1.21.1`（Java 21）；`/api/setup/eula` 获取官方 EULA 正文 17,046 字符。
- 真实 Paper 1.21.1 自托管端到端冒烟（隔离 `user.home`，端口 `18086`，服务器端口 `25566`，RCON 端口 `25576`，隔离 serverDir）：
  - `POST /api/setup/selfhost/download` 下载 `paper-1.21.1-133.jar`（49,394,394 字节）并校验 SHA-256 `39bd8c00…` 成功，阶段 `EULA_PENDING`；
  - `POST /api/setup/eula/agree` 写入 `eula.txt`、`server.properties`（`enable-rcon=true`、随机密码、端口）、`plugins/serverguard-agent.jar` 与 `plugins/AluerServerGuard/config.yml`，启动 Paper 1.21.1（首次启动约 96.5 秒后输出 `Done (96.497s)!`），RCON 认证并执行 `list` 接管成功，Agent 以 `agentId` 连接 `/agent/v2` 并在 `/api/agents` 显示 ONLINE；最终阶段 `READY`（`serverRunning=true`、`rconConnected=true`、`agentConnected=true`）；退出时清理无残留引擎/Paper 进程。
- `cd web-console && npm run build`：Web 控制台构建保持通过（本次未改动 Web 页面）。

- 单一 Aluer 本体 JAR 验证（合并 GUI + CLI）：
  - `--headless` 模式在无显示环境启动成功，`/api/health` 可访问且日志正常；
  - 在 linux-use 虚拟桌面以终端 PTY 启动 `java -jar serverguard.jar`：同一进程同时打开 `Aluer ServerUtility` Compose 窗口（截图确认首次配置向导正常渲染）并输出 Spring Boot 日志与 Spring Shell 提示符；`/api/health` 正常；
  - 修复/规避过程中验证：早期曾用 `ApplicationStartedEvent` 回调避免 Spring Shell runner 阻塞 GUI（现已改为 Spring Profile + 有序 `ApplicationRunner` + 独立 GUI 线程）；排除 Compose 空壳 `org.jetbrains.compose.runtime` JAR、保留 `androidx.compose.runtime` 实现 JAR 以消除 bootJar 同名冲突与 `NoClassDefFoundError: androidx/compose/runtime/Composer`。

## 6. 已知状态与后续事项

- 后端认证目前为单令牌（`SERVERGUARD_API_TOKEN`）级访问控制；细粒度 RBAC（ADMIN/OPERATOR/VIEWER 登录、SSH/高危接口分级权限）尚未实现，属于后续增强项。
- Agent 网关单元测试覆盖握手/令牌/协议校验/事件路由/命令关联/抢占/离线/旧端点拒绝；自托管端到端冒烟已验证真实 Paper 1.21.1 加载 `serverguard-agent.jar` 并以协议 v2 上线（`/api/agents` ONLINE）。
- 早期独立桌面形态在 linux-use 虚拟桌面中以 `Aluer-Desktop --local --port 18088` 实测图形流程（窗口截图确认）；当前已合并为单一 `serverguard.jar`（见下方合并 JAR 验证）：
  - 主窗口显示首次配置向导（欢迎/入口页，引擎实时流已连接）；自动通过 `konsole` 打开 Spring Boot 引擎终端；进入部署向导后直接选择服务端品牌（Paper/Purpur/Folia/Leaves/Leaf/Velocity/Fabric/Forge/NeoForge），再加载对应上游版本目录（如 Paper 推荐 1.21.1，build 133，Java ≥ 21）；点击“下载并继续”后黑色 `InstallerConsole` 显示下载日志、进度条、字节/百分比/速率；
  - 点击“取消下载”清理 `.part` 并返回版本页；复用同哈希 JAR 后再次下载立即完成并进入 EULA 页（展示官方 EULA 正文、来源 URL 与获取时间）；
  - 勾选同意并继续后进入自动初始化页，步骤清单与终端日志实时显示 EULA/`server.properties` 写入、Agent 插件注入、Paper 1.21.1 启动（含世界生成与 Agent `HANDSHAKE v5.2.0 protocol v2`）、RCON 接管与 Agent 上线；完成后自动补齐 `~/.aluer/onboarding.json` 并进入主导航“总览”；
  - “日志”页显示实时流与引擎/Minecraft/安装器/ACP/桌面来源计数、级别/来源筛选、搜索框、Verbose 开关、暂停/刷新/复制/清空；终端渲染等宽字体、级别色、来源色、成功/品牌高亮与异常栈样式；
  - 向桌面进程发送 SIGTERM 后：桌面与终端退出，引擎关闭钩子触发受管 Paper 优雅停止（日志显示停止保存世界），无残留进程；macOS 终端回收仍需发布前人工走查（代码中保留 `TODO(aluer-setup)` / `TODO(aluer-logs)` 标记）。
- Web 控制台日志页本期未实现，`/api/logs/**` 接口已就绪可供后续复用。
- 仓库内部分测试总数与代码统计会随后续提交变化；以 `./gradlew test` 实际输出为准。
- 根目录旧 `frontend/node_modules` 中部分文件由 root 创建导致无法直接删除；已通过 `git rm` 从版本库移除并移出项目目录，如需释放磁盘可手动删除遗留的 `/home/zpjdev/aluer-old-frontend-removed`。

## 多端 Agent 模块（agent-common / agent-fabric / agent-forge / agent-neoforge）

- `agent-common`：平台无关协议 v2 客户端、配置（YAML/JSON）、命令校验、事件载荷/告警规则与受控命令分发，并包含契约测试。
- `agent-fabric`：Fabric 1.21.1 原生 Agent Mod（Fabric Loader + Fabric API + Mixin），构建任务 `:agent-fabric:remapJar`，产物 `build/libs/aluer-serverutility-agent-fabric-1.21.1.jar`。
- `agent-forge`：Forge 1.21.1 原生 Agent Mod（ForgeGradle 6.0.54），构建任务 `:agent-forge:jar`，产物 `build/libs/aluer-serverutility-agent-forge-1.21.1.jar`。
- `agent-neoforge`：NeoForge 1.21.1 原生 Agent Mod（ModDevGradle 2.0.152），构建任务 `:agent-neoforge:jar`，产物 `build/libs/aluer-serverutility-agent-neoforge-1.21.1.jar`。
- 首次配置 Mod 工具链需要访问 Fabric Maven、Minecraft Forge Maven、NeoForge Maven 与 Mojang 资源；网络受限时可配置系统代理（Gradle `-Dhttps.proxyHost/-Dhttps.proxyPort`）。
- `./gradlew dist` 只生成自包含的 `dist/aluer-serverutility.jar`：构建时通过 `engine-server:prepareEmbeddedAgents` 将三端 Agent 与 Bukkit Agent 内嵌到 `BOOT-INF/classes/aluer/tools/`，程序启动/部署时由 `EmbeddedAgentExtractor` 释放到 `<AluerDir>/tools/`，引擎按平台与版本自动查找并注入。
