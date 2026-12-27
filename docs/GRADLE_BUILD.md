# Gradle 多模块构建与重构验证说明

本文档记录 Aluer ServerGuard 从单模块 Maven + 旧前端迁移到 Gradle 多模块（Kotlin + Java）后的模块结构、构建命令、各阶段实现与已核实的验证结果。架构总览见 `docs/ARCHITECTURE.md`，协议与专项说明见 `docs/AGENT_PROTOCOL.md`、`docs/ACP.md`、`docs/ENV.md`、`docs/DESKTOP_CLIENT.md`。

## 1. 工具链

- JDK：21（各模块通过 `java.toolchain` / `kotlin.jvmToolchain(21)` 固定）。
- Gradle：8.14.3 Wrapper（`./gradlew`），`gradle/wrapper/gradle-wrapper.properties` 的 `distributionUrl` 指向阿里云镜像 `https://mirrors.aliyun.com/macports/distfiles/gradle/gradle-8.14.3-bin.zip`。
- 依赖仓库：`settings.gradle.kts` 优先使用阿里云 Maven 镜像（`gradle-plugin`、`public`、`google`），以 Maven Central、Google、PaperMC、CodeMod 官方仓库兜底。
- 版本目录：`gradle/libs.versions.toml` 统一维护 Kotlin 2.5.0、Compose Multiplatform 1.13.0、Spring Boot 3.2.0、Paper API 1.21.1-R0.1-SNAPSHOT、PacketEvents 2.7.0、kotlinx.serialization 1.13.0、kotlinx.coroutines 1.11.0 等版本。
- Kotlin 插件在根 `build.gradle.kts` 以 `apply false` 声明，子模块复用同一插件实例；根构建另注册 `installWebConsole`（`npm ci`）与 `buildWebConsole`（`npm run build`）辅助任务。

## 2. 模块清单（20 个 Gradle 模块 + web-console）

| Gradle 模块 | 目录 | 主要职责 | 测试数 |
|---|---|---|---|
| `:protocol` | `protocol/` | Agent 协议 v2 信封/载荷 DTO、ACP JSON-RPC 协议 DTO、EnvironmentProfile 模型 | 40 |
| `:env-manager` | `env-manager/` | `.env` 解析与变量注入、密钥脱敏、Profile 存储与校验、工作区上下文、Minecraft 服务器环境快照、载入编排 | 67 |
| `:agent-acp` | `agent-acp/` | ACP 客户端运行时：stdio JSON-RPC 传输、进程管理、会话与流式事件映射、权限代理、fs/terminal 回调与路径沙箱 | 47 |
| `:core` | `core/` | 领域模型、平台抽象、ServerGuardConfig、RconClient、ServiceRegistry（无 Spring 依赖） | 28 |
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
| `:agent-plugin` | `agent-plugin/` | Kotlin 重写的 Bukkit/Paper Agent（协议 v2 客户端、8 个监听器、BukkitCommandBridge、命令与指标），产出独立 `serverguard-agent.jar` | 41 |
| `:engine-server` | `engine-server/` | Spring Boot 启动入口、认证令牌过滤器、Web/SSE/WS 控制器、Agent 协议 v2 网关与注册表、ACP 引擎服务、HookService、CoreBeansConfig、集成测试 | 316 |
| `:desktop` | `desktop/` | Compose Multiplatform Desktop 客户端（Material 3，独立连接 + `--embedded` 内嵌模式） | 86 |
| `web-console/` | `web-console/` | Vite + React 19 Material 3 Web 控制台（非 Gradle 模块，npm 构建，产物输出到 engine-server 静态资源目录） | 浏览器端冒烟（见下） |

合计 **783 项 JUnit 测试全部通过**（0 失败、0 错误、0 跳过）。

## 3. 常用命令

```bash
# 全量测试（全部 Gradle 模块，783 项）
./gradlew clean test --console=plain

# 仅运行单个模块测试
./gradlew :engine-server:test --console=plain
./gradlew :desktop:test --console=plain
./gradlew :protocol:test :env-manager:test :agent-acp:test --console=plain
./gradlew :agent-plugin:test :intelligence:hooks:test :operations:deploy:test --console=plain

# 打包引擎与独立 Agent 插件
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain
# 产物：engine-server/build/libs/serverguard.jar
#       agent-plugin/build/libs/serverguard-agent.jar

# Web 控制台（需 Node 20+ / npm）
cd web-console && npm ci && npm run build
# 或通过根任务：./gradlew buildWebConsole --console=plain
# 产物输出到 engine-server/src/main/resources/static（index.html + console-assets/）

# 桌面客户端
./gradlew :desktop:run --console=plain                       # 运行（需要图形环境）
./gradlew :desktop:packageDistributionForCurrentOS --console=plain  # 当前平台安装包
./gradlew :desktop:packageDeb --console=plain               # Linux deb
```

如本机 `JAVA_HOME` 未指向 JDK 21，可显式指定：

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew test --console=plain
```

## 4. 各阶段实现与验证状态

### M0 / M1：Gradle 脚手架与模块迁移
- 建立 Gradle 8.14.3 Wrapper（阿里云镜像）、版本目录、多模块 settings；Java 21 + Kotlin 2.5.0 混编；原 456 项存量测试全部分配到对应模块并保持通过。
- `core` 去除 Spring 依赖，`ServerGuardConfig`/`RconClient` 由 `engine-server` 的 `CoreBeansConfig` 注册并按 `serverguard` 前缀绑定；`PluginManager` 通过 `core` 的 `ServiceRegistry` 解耦启动类；`NetworkThreatFusionService`/`ProtocolAnalysisService` 迁入 `security:defense` 以打破循环依赖。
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
- `desktop/` 完成 Compose Multiplatform Material 3 客户端：主题 web/暗切换与完整设计令牌映射、NavigationRail 应用壳、9 个功能页面（总览/Agents/ACP/Hooks/环境/模块/网络/审计/设置）、Canvas 内存历史趋势、ConfirmDialog/Snackbar/DataTable 等组件、可选 Bearer 令牌、SSE 断线降级轮询；`--embedded --engine-jar` 本地内嵌引擎子进程管理与 `~/.aluer/desktop-settings.json`（0600）持久化。
- 验证：`:desktop:test` 86 项通过；`:desktop:packageDeb` 成功产出 `desktop/build/compose/binaries/main/deb/aluer-desktop_5.2.0_amd64.deb`；曾以 mock 引擎做真实窗口冒烟验证总览页实时渲染。

### M5：Material 3 Web 控制台
- `web-console/` 完成 Vite + React 19 Material 3 控制台：由 `config/design-tokens/material3.json` 生成 CSS 令牌（深/浅主题）、9 个页面（总览/Agents/ACP/Hooks/环境/模块/网络/审计/设置）、SSE 实时流与断线轮询回退、可选 Bearer 令牌、Hooks/ACP/环境管理操作。
- 验证：`npm run build` 成功，产物 `engine-server/src/main/resources/static/index.html`（1.65 kB）与 `console-assets/index-CmZWjzBh.css`（57.3 kB，gzip 9.1 kB）、`console-assets/index-gELL8ia9.js`（376.6 kB，gzip 113.7 kB）；旧 `nebula-assets` 已被清理；开发服务器（4173）页面与模块冒烟通过；使用 mock 后端 + 无头 Chrome 完成 9 个页面核心交互 30/30 冒烟通过。

### M6：清理、文档与交付
- 更新 `README.md`、`README_EN.md`、`docs/USER_MANUAL.md`、`docs/PROJECT_SUMMARY.md`、`docs/DEVELOPER.md`、`docs/Docker_K8S部署.md`、`docs/ACP.md`；新增 `docs/ARCHITECTURE.md`、`docs/AGENT_PROTOCOL.md`、`docs/ENV.md`、`docs/DESKTOP_CLIENT.md`；K8s ConfigMap/Secret 与 Docker Compose 同步新令牌变量并移除旧模型键。
- `.github/workflows/ci.yml`、`release.yml` 改为 web-console + Gradle 构建，并增加三平台桌面安装包矩阵；`Dockerfile` 改为 Node（web-console）→ Gradle（bootJar + agent jar）→ JRE 21 三阶段构建。
- `.idea/runConfigurations/` 已更新为 Gradle 任务配置（All Tests、Clean Test、Engine Server、Package Engine and Agent、Desktop Client、Desktop Tests、Build Web Console 等）；在 IntelliJ IDEA 中执行一次 Gradle 项目同步即可生成多模块工程视图。

## 5. 最终验证记录

- `./gradlew clean test --console=plain`：BUILD SUCCESSFUL，15 个测试模块共 **783 项测试全部通过**（各模块数量见上表）。
- `./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain`：成功产出 `serverguard.jar` 与 `serverguard-agent.jar`；确认 `serverguard.jar` 内包含 `BOOT-INF/classes/static/index.html` 与 `console-assets/`。
- 真实 HTTP 端到端冒烟（`SERVER_PORT=18080 SERVERGUARD_API_TOKEN=test-token java -jar serverguard.jar`）：
  - `/api/health` 无令牌返回 401，带 `Authorization: Bearer test-token` 返回 200；
  - `/` 返回 Web 控制台 `index.html`，引用的 `console-assets/index-gELL8ia9.js` 返回 200（376563 字节）；
  - `/api/agents` → `{"count":0,"connected":0,...}`；`/api/hooks` 返回 6 个触发点与状态；`/api/acp/profiles` 与 `/api/acp/agents` 正常返回；`/api/console/overview` 返回完整总览 JSON。
- `./gradlew :desktop:packageDeb`：成功产出 deb 安装包（约 1 分 14 秒）。
- `cd web-console && npm run build`：成功，产物输出至 `engine-server/src/main/resources/static`。

## 6. 已知状态与后续事项

- 后端认证目前为单令牌（`SERVERGUARD_API_TOKEN`）级访问控制；细粒度 RBAC（ADMIN/OPERATOR/VIEWER 登录、SSH/高危接口分级权限）尚未实现，属于后续增强项。
- Agent 网关单元测试覆盖握手/令牌/协议校验/事件路由/命令关联/抢占/离线/旧端点拒绝；尚未连接真实 Paper 1.21.1 服务端做打靶联调（需本机或容器内启动 Paper 服务并放入 `serverguard-agent.jar`）。
- Desktop 客户端与 Web 控制台均基于现有 REST/SSE 接口完成，真机图形界面仅 Desktop 总览页做过窗口截图冒烟，Web 端使用 mock 后端完成无头浏览器冒烟；与本仓库真实引擎的联合浏览器/桌面回归仍建议在发布前人工执行。
- 仓库内部分测试总数与代码统计会随后续提交变化；以 `./gradlew test` 实际输出为准。
- 根目录旧 `frontend/node_modules` 中部分文件由 root 创建导致无法直接删除；已通过 `git rm` 从版本库移除并移出项目目录，如需释放磁盘可手动删除遗留的 `/home/zpjdev/aluer-old-frontend-removed`。
