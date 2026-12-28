# Aluer ServerGuard V5.2 -- 项目总览与模块拆解

> 本文档提供 Aluer ServerGuard 项目的宏观总览，包括 Gradle 多模块结构、技术栈、源码统计、安全能力清单和覆盖矩阵。内容以当前仓库代码为准。

---

## 项目标识

| 属性 | 值 |
|------|-----|
| 项目名称 | Aluer ServerGuard |
| 当前版本 | V5.2.0 |
| 构建体系 | Gradle 8.14.3（Wrapper）+ Kotlin DSL，20 个 Gradle 子项目；Maven 构建（`pom.xml`、`apache-maven-3.9.6`）已移除 |
| 依赖仓库 | 阿里云 Maven 镜像优先，Maven Central / Google / PaperMC / CodeMC 兜底 |
| 开发语言 | Kotlin 2.5.0 + Java 21（Kotlin/JVM 混编），JDK 21 工具链 |
| 应用框架 | Spring Boot 3.2.0 |
| Agent 协议 | 协议 v2（`/agent/v2`，`protocol` 模块 kotlinx.serialization 定义） |
| AI 能力 | ACP（Agent Client Protocol）Hooks + Environment Profile 管理的本机 ACP Agent；不内置模型 API 调用 |
| 控制台 | Web：`web-console/`（React 19 + Vite 6，Material 3）；桌面：`:desktop`（Compose Multiplatform 1.13.0 + Material 3） |
| 目标平台 | Minecraft PaperMC 1.21.1（Agent 插件通过平台抽象兼容 Spigot/Paper/Purpur/Folia 1.12.2+） |
| 源码规模（约） | 主代码 337 个源文件（Java 249 + Kotlin 88），约 9.98 万行；测试源文件 70 个（Java 35 + Kotlin 35） |
| 缓存/构建产物 | 引擎 `engine-server/build/libs/serverguard.jar`；Agent 插件 `agent-plugin/build/libs/serverguard-agent.jar` |
| 安全能力 | `security:*` 四个模块合计约 175 个主源码文件（含反作弊检测、纵深防御、网络防护、服务器与聊天保护及 Grim 数学库移植） |
| 告警类型 | `AlertType` 枚举 90+ 种告警类型 |

### 关键环境变量与访问控制

| 变量 | 作用 | 对应配置 | 默认值 |
|------|------|----------|--------|
| `SERVERGUARD_API_TOKEN` | 保护 `/api/**`；需 `Authorization: Bearer <token>`、`X-Aluer-Token` 或 SSE `?token=` | `serverguard.dashboard.api-token` | 空（不校验） |
| `SERVERGUARD_AGENT_TOKEN` | Agent 协议 v2 握手认证令牌 | `serverguard.minecraft.agent-token` | 空（不校验） |
| `SERVERGUARD_AGENT_JAR_PATH` | 指定待部署的独立 `serverguard-agent.jar` | `serverguard.minecraft.agent-jar-path` | 空（自动查找） |
| `SERVERGUARD_MODE` | 运行模式 `external` / `plugin` | `serverguard.mode` | `external` |
| `SERVERGUARD_WORKING_DIR` | Minecraft 服务端工作目录 | `serverguard.minecraft.working-dir` | 空（自动探测） |
| `SERVERGUARD_LOG_PATH` | 引擎日志路径 | `serverguard.monitor.log-path` | 空（自动推导） |
| `SERVERGUARD_PLUGIN_DIR` | 第三方插件目录 | `serverguard.plugin.directory` | `serverguard/plugins` |
| `RCON_PASSWORD` | Minecraft RCON 密码 | `serverguard.minecraft.rcon.password` | 空 |
| `ALUER_ALERT_SMTP_USERNAME` / `_PASSWORD` / `ALUER_ALERT_EMAIL_PRIMARY` / `_SECONDARY` | 邮件告警 | `serverguard.alert.email.*` | 空 |
| `ALUER_CLOUDFLARE_ZONE_ID` / `_API_KEY` / `_EMAIL` | Cloudflare 边缘防护 | `serverguard.security.cloud-edge.*` | 空 |
| `ALUER_WEBHOOK_DISCORD` / `ALUER_WEBHOOK_SLACK` | Webhook 通知 | `serverguard.webhook.*` | 空 |

> ACP Agent 的凭据不通过引擎环境变量配置，而由 Environment Profile 与其 `.env`/内联变量提供，并经 `SecretRedactor` 脱敏（详见 `docs/ENV.md`）。

### 构建与测试速查

```bash
# 构建 Material 3 Web 控制台（产物输出到 engine-server/src/main/resources/static）
(cd web-console && npm ci && npm run build)

# 全量测试（所有模块；以实际输出为准）
./gradlew clean test --console=plain

# 打包引擎与 Agent 插件
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain
# -> engine-server/build/libs/serverguard.jar
# -> agent-plugin/build/libs/serverguard-agent.jar

# 运行桌面客户端 / 打包当前平台安装包
java -jar dist/serverguard.jar
java -jar dist/serverguard.jar --headless
```

测试覆盖 `protocol`、`env-manager`、`agent-acp`、`agent-plugin`、`intelligence:hooks`、`desktop`、`engine-server` 以及 `core`、`security:*`、`operations:*` 等模块，具体命令、模块清单与验证结果见 `docs/GRADLE_BUILD.md`。

---

## Gradle 模块总览

`settings.gradle.kts` 定义 20 个子项目，模块依赖严格无环（详见 `docs/ARCHITECTURE.md`）：

| Gradle 模块 | 目录 | 主要内容 |
|-------------|------|----------|
| `:protocol` | `protocol/` | 纯 Kotlin + kotlinx.serialization：Agent 协议 v2 信封/握手/事件/命令、ACP JSON-RPC DTO、EnvironmentProfile 模型 |
| `:env-manager` | `env-manager/` | 纯 Kotlin：`.env` 解析、变量注入、密钥脱敏、Profile 存储与校验、工作区上下文、Minecraft 环境快照、环境载入就绪检查 |
| `:agent-acp` | `agent-acp/` | 纯 Kotlin ACP 客户端运行时：stdio JSON-RPC 传输、子进程管理、会话与流式事件、权限代理、文件系统/终端回调与路径沙箱 |
| `:core` | `core/` | 领域模型（AlertEvent/AlertType/MetricsData）、平台抽象（Paper/Bukkit 兼容）、ServerGuardConfig、RconClient、旧 AgentMessage、ServiceRegistry（无 Spring 依赖） |
| `:security:anticheat` | `security/anticheat/` | 反作弊检测（战斗/移动/世界/玩家）与 Grim 数学库移植（`ac.grim.grimac.utils.math`） |
| `:security:network` | `security/network/` | 网络边界防护、DDoS、协议安全、威胁情报、流量分析 |
| `:security:defense` | `security/defense/` | 纵深防御：主机与服务器防御、入侵检测、WAF、基线加固、取证、事件响应、数据防泄漏等；含 `NetworkThreatFusionService` / `ProtocolAnalysisService` |
| `:security:protection` | `security/protection/` | 审计、备份、聊天安全、惩罚、VPN 检测、世界管理、服务器协议防护（AntiBookBan/AntiSignExploit 等） |
| `:intelligence:ai` | `intelligence/ai/` | 自适应阈值、AIStrategyEngine、异常/攻击检测、时间序列预测、自治结果模型 |
| `:intelligence:ml` | `intelligence/ml/` | 行为画像、战斗模式识别、移动分析、威胁评分 |
| `:intelligence:kernel` | `intelligence/kernel/` | Aluer Kernel 信号融合引擎、内核任务总线、自愈编排 |
| `:intelligence:hooks` | `intelligence/hooks/` | 纯 Kotlin ACP Hook 领域模型：HookPoint/HookMode/HookPolicy/HookDefinition、Hook 定义存储、运行历史、HookAiPort 端口 |
| `:operations:monitor` | `operations/monitor/` | 进程/资源/连接/日志监控、指标采集、性能剖析、定时任务 |
| `:operations:notify` | `operations/notify/` | 邮件告警、Webhook、攻击报告、数据导出 |
| `:operations:console` | `operations/console/` | Mirage Shield、Operations Center、SSH 网关、引擎握手、AluerSovereignEngine 与 AIAutonomousService |
| `:operations:cli` | `operations/cli/` | Spring Shell 命令（AdminCommands/TestCommands）、AI 终端（AITerminal）、TestService |
| `:operations:deploy` | `operations/deploy/` | 第三方插件系统（PluginManager 等）与 `AgentDeployService`（独立 Agent JAR 复制、SHA-256 校验） |
| `:engine-server` | `engine-server/` | Spring Boot 启动入口、CoreBeansConfig、REST 控制器（Dashboard/Hooks/ACP/Agents/Test 等）、SSE、Agent v2 WebSocket 网关、ServerGuardService、HookService、AcpEngineService、ApiTokenFilter、健康服务与跨模块集成测试 |
| `:agent-plugin` | `agent-plugin/` | Kotlin 重写的 Bukkit/Paper 独立插件（协议 v2）：8 个事件监听器、`AluerPlugin`、`AluerCommandExecutor`、`BukkitCommandBridge`、`AgentClient`、配置与命令校验；产出 `serverguard-agent.jar` |
| `:desktop` | `desktop/` | Compose Multiplatform + Material 3 GUI 库（合并打入单一 `serverguard.jar`，CLI + GUI 同进程），10 个页面 |

> 包名约定：M1 阶段为减少存量代码 import 改动，原有 Java 包名（`com.aluer.*`、`ac.grim.grimac.utils.math`）保持不变，按职责物理拆分到各模块；例如反作弊服务位于 `security/anticheat/src/main/java/com/aluer/anticheat/{combat,movement,world,player}`，网络服务位于 `security/network/src/main/java/com/aluer/network`，纵深防御位于 `security/defense/src/main/java/com/aluer/defense`，保护类服务位于 `security/protection/src/main/java/com/aluer/{server,chat,audit,backup,punishment,vpn,world}`。新增代码采用 Kotlin，位于对应模块 `src/main/kotlin`。

---

## 安全能力清单

以下清单按 `security:*` 四个模块与 `intelligence:*` 领域模块归并，保留现有安全检测与防护能力说明。

### 反作弊 -- 战斗类（`security:anticheat`，`com.aluer.anticheat.combat`）

| 类名 | 对抗外挂 | 检测维度 |
|------|---------|---------|
| `AntiKillAuraService` | KillAura | 目标切换频率、Aimbot 角度一致性、极限距离攻击 |
| `AntiReachService` | Reach | 攻击距离验证、位置回溯 |
| `AntiCriticalsService` | Criticals | 零速度暴击、暴击率统计、无跳跃暴击 |
| `AntiAutoCrystalService` | AutoCrystal | 水晶放置/引爆速度、最优位置计算 |
| `AntiAutoTotemService` | AutoTotem | 图腾换装速度、连续使用模式 |
| `AntiSurroundService` | Surround | 四向方块放置速度、防御方块模式 |
| `AntiAutoTrapService` | AutoTrap | 围笼构建速度、活塞陷阱自动化 |
| `AntiAutoArmorService` | AutoArmor | 多槽位装甲切换速度、背包扫描 |
| `AntiChestSwapService` | ChestSwap | 胸甲/鞘翅互换 tick 检测 |
| `AntiAutoLogService` | AutoLog | 受伤后立即断线、低血量脱战 |
| `AntiHitboxesService` | Hitboxes | 边缘命中率、射线追踪距离分析 |
| `AntiBowAimBotService` | BowAimbot | 移动目标命中率、弹道一致性、瞬发精准 |
| `AntiVelocityService` | Velocity | 击退幅度异常、抗击退 |
| `AntiAutoClickerService` | AutoClicker | CPS 统计、点击间隔熵值分析 |
| `AntiAimService` | AimModulo360（Grim） | 原始 yaw 环绕（360° 模运算绕过） |
| `AntiNoSwingService` | NoSwing（NCP） | 挥臂标志缺失 + VL 累积/衰减 |
| `AntiGodModeService` | GodMode（NCP） | 受击后生命值不下降 |
| `AntiFastHealService` | FastHeal（NCP） | 回血间隔异常 |
| `AntiAnchorService` | Anchor | 封闭空间受击零位移 |
| `AntiPistonAuraService` | PistonAura | 活塞陷阱自动化 |

### 反作弊 -- 移动类（`security:anticheat`，`com.aluer.anticheat.movement`）

| 类名 | 对抗外挂 | 检测维度 |
|------|---------|---------|
| `AntiFlyDetectionService` | Fly | 垂直/水平速度、悬空时间 |
| `AntiJesusService` | Jesus | 水面/岩浆面移动验证 |
| `AntiNoFallService` | NoFall | 落地检测、摔落伤害验证 |
| `AntiSpeedService` | Speed | 水平移动速度异常 |
| `AntiTimerService` | Timer | 游戏 tick 间隔异常 |
| `AntiPhaseService` | Phase | 方块剪切/穿越检测 |
| `AntiBlinkService` | Blink | 快速断连躲避伤害 |
| `AntiScaffoldService` | Scaffold | 方块放置频率/角度/速度 |
| `AntiSpiderService` | Spider | 无攀爬方块贴墙移动 |
| `AntiStepService` | Step | 无跳跃跨越完整方块 |
| `AntiNoSlowService` | NoSlow | 使用物品时移速不减 |
| `AntiPacketFlyService` | PacketFly | 数据包操控飞行、震荡模式 |
| `AntiAirJumpService` | AirJump | 半空跳跃数据包 |
| `AntiLongJumpService` | LongJump | 极端水平跳跃距离 |
| `AntiAntiHungerService` | AntiHunger | 高活动量零饥饿消耗 |
| `AntiFastFallService` | FastFall | 超终端速度下落 |
| `AntiVClipService` | VClip | 瞬间垂直穿透方块 |
| `AntiElytraFlyService` | ElytraFly | 鞘翅速度/高度操控 |
| `AntiFastLadderService` | FastLadder（NCP） | 攀爬状态单 tick 上升超速 |
| `AntiNoWebService` | NoWeb（NCP） | 蜘蛛网内水平位移超速 |
| `AntiGroundSpoofService` | GroundSpoof（Grim） | 伪造地面状态 |

### 反作弊 -- 世界/玩家类（`security:anticheat`，`com.aluer.anticheat.world` / `player`）

| 类名 | 对抗外挂 | 类别 | 检测维度 |
|------|---------|------|---------|
| `AntiNukerService` | Nuker | World | 挖矿速度/范围/模式识别 |
| `AntiAutoMineService` | AutoMine | World | 自动化采矿行为 |
| `AntiSpeedMineService` | SpeedMine | World | InstaMine/PacketMine 检测 |
| `AntiVeinMinerService` | VeinMiner | World | 矿脉自动化挖掘 |
| `AntiXrayDetectionService` | Xray | World | 钻石比率/直线挖掘/暗处精准 |
| `AntiBaritoneService` | Baritone | World | 路径平滑度/行为重复率 |
| `AntiGriefDetectionService` | Grief | World | 方块破坏率/TNT/纵火 |
| `AntiDupeDetectionService` | AntiDupe | World | 9 种复制法检测 |
| `AntiFastBreakService` | FastBreak | World | 方块破坏速度异常 |
| `AntiFastUseService` | FastUse | World | 物品使用加速 |
| `AntiNoInteractService` | NoInteract | World | 交互绕过 |
| `AntiAutoToolService` | AutoTool | Player | 即时工具切换 |
| `AntiAutoFishService` | AutoFish | Player | 钓鱼行为时序分析 |
| `AntiChestStealService` | ChestSteal | Player | 开箱/取物速度 |
| `AntiInventoryManipulationService` | InventoryManipulation | Player | 背包操作速度/非法槽位 |
| `AntiFakePlayerService` | FakePlayer | Player | 假人实体检测 |
| `AntiNameSpoofService` | NameSpoof | Player | 管理员/知名玩家昵称伪造 |
| `AntiSkinSpoofService` | SkinSpoof | Player | 皮肤模型/URL 异常 |
| `AntiAltAccountService` | AltAccount | Player | IP 关联/行为相似度/登录模式 |
| `AntiBotDetectionService` | Bot | Player | 命名模式/加入速率/行为熵值 |
| `AntiBadPacketsService` | BadPackets（Grim） | Player | 恶意数据包序列检测 |

### 服务器漏洞与聊天保护（`security:protection`）

| 类名 | 防护对象 |
|------|---------|
| `AntiSignExploitService` | 告示牌 NBT 漏洞（超长 JSON / 无效组件 / NBT 炸弹） |
| `AntiBookBanService` | 书与笔封禁漏洞（超大页码 / 超深 JSON 层级） |
| `AntiResourcePackExploitService` | 资源包漏洞（恶意 URL / 超大文件 / 格式校验） |
| `AntiTabCompleteCrashService` | Tab 补全崩溃（长文本 / 深度嵌套补全限制） |
| `CrashExploitProtectionService` | 崩溃漏洞防护（超大包 / NBT 炸弹 / 书与笔攻击） |
| `LagMachineDetectionService` | 卡服机检测（Observer 链 / TNT 堆 / 红石密度） |
| `ChatFloodProtectionService` | 聊天洪水 |
| `AntiAdvertisementService` | IP/域名/群号广告 |
| `AntiPhishingLinkService` | 钓鱼链接/短链接/可疑域名 |
| `AntiCommandAbuseService` | 敏感命令滥用与命令注入 |
| `PlayerPrivacyService` | IP 脱敏/坐标隐藏/日志匿名化 |
| `ChatFilterService` | 聊天内容过滤 |
| `SecurityAuditService` / `BackupService` / `PunishmentService` / `VPNDetectionService` / `WorldManagementService` | 审计、备份、惩罚、VPN 检测、世界管理 |

### 网络安全（`security:network` 与 `security:defense` 中的网络类）

`DDoSProtectionService`、`DDoSDefenseCoordinator`、`DistributedAttackMitigationService`、`ProtocolStateValidator` / `MinecraftProtocolSecurityService`、`BotFingerprintDetector`、`NBTExploitPrevention`、`ConnectionHandshakeValidator`、`PacketFloodProtectionService`、`PortScanDetectionService`、`BruteForceProtectionService`、`AntiVPNProxyService`、`DNSTunnelDetectionService`、`DNSSecurityService`、`ReverseShellDetectionService`、`ARPSpoofDetectionService`、`NetworkMonitorService`、`NetworkSnifferService`、`NetworkThreatFusionService`、`FlowAnalyzerService`、`TrafficAnalysisService`、`TrafficShapingService`、`PacketInspectionService`、`ProtocolAnalysisService`、`TokenBucketRateLimiter`、`FirewallService`、`API/Connection 限速`、`GeoIP/IP 信誉`、`Cloudflare 集成`、`LoadBalancer`、`SSL/TLS 监控` 等。

### 纵深防御与基础设施（`security:defense`，`com.aluer.defense`）

`AdvancedMalwareDetectionService`、`AntiStashFinderService`、`BackdoorPluginScannerService`、`BackupIntegrityService`、`BackupSecurityService`、`ChunkLoadRateLimiter`、`CommandExecutionGuardService`、`ComplianceScannerService`、`ConfigTamperDetectionService`、`ContainerSecurityService`、`CrashExploitSignatureDB`、`CSPEnforcementService`、`DatabaseFirewallService`、`DataLossPreventionService`、`EncryptionService`、`EndpointDetectionResponseService`、`EntityCountEnforcer`、`ExploitSignatureService`、`FileIntegrityMonitorService`、`FileSecurityScannerService`、`ForensicsCollectorService`、`GeoBlockService`、`HoneypotService`、`HostEnforcementService`、`HostIntrusionCountermeasureService`、`IncidentResponseService`、`IntrusionDetectionService`、`IntrusionPreventionSystem`、`JwtAuthService`、`LogAnalysisService`、`LogCorrelationService`、`MemoryProtectionService`、`OPPrivilegeMonitorService`、`PlayerSessionValidationService`、`PluginVerificationService`、`ProcessInjectionDetectionService`、`ProcessSecurityService`、`RedstoneUpdateLimiter`、`SecureFileDeletionService`、`SecurityAutomationScheduler`、`SecurityBaselineHardeningService`、`SecurityOrchestrationService`、`SessionManagementService`、`SIEMService`、`SSRFProtectionService`、`ThreatHuntingService`、`ThreatIntelligenceService`、`WafRequestFilter`、`WebApplicationFirewall`、`XXEProtectionService`、`ZeroTrustArchitectureService` 等。

### ML / AI / ACP Hooks 与自治内核

| 模块 | 类/组件 | 说明 |
|------|--------|------|
| `intelligence:ml` | `BehavioralProfilingEngine`、`CombatPatternRecognizer`、`MovementPatternAnalyzer`、`ThreatScoreAggregator` | 行为画像（隔离森林/统计画像）、战斗模式识别、移动轨迹分析、威胁评分聚合 |
| `intelligence:ai` | `AdaptiveThreshold`、`AnomalyDetector`、`TimeSeriesPredictor`、`AttackDetector`、`AIStrategyEngine`、`AIAutonomousService`（`operations:console` 中保持 `com.aluer.ai` 包） | 自适应阈值、异常检测、TPS/CPU/内存预测、攻击模式检测与策略引擎 |
| `operations:console` | `AluerSovereignEngine`（`com.aluer.ai` 包） | 自治决策循环，经 `HookAiPort.planAutonomy` 调用 `autonomy.plan` Hook；受 `serverguard.security.autonomy.ai-hook-dominant` 控制 |
| `intelligence:hooks` + `engine-server` | `HookService`、`AcpEngineService` | ACP Hooks 定义与执行、结果解析、运行历史；ACP Agent 生命周期与 prompt 管理 |
| `agent-acp` + `env-manager` | ACP 客户端运行时、Environment Manager | 本机 ACP Agent 子进程管理、JSON-RPC 2.0、权限代理、路径沙箱；Profile/`.env`/工作区/环境快照与就绪检查 |

> 原内置模型客户端及其配置、环境变量、测试接口与命令均已移除，相关能力由 ACP Hooks 承担。详见 `docs/ACP.md`、`docs/ENV.md`、`docs/ARCHITECTURE.md`。

---

## 技术栈详情

| 技术 | 版本 | 许可证 | 用途 |
|------|------|--------|------|
| Java | 21 (LTS) | Oracle GPL | 运行时与存量 Java 代码 |
| Kotlin | 2.5.0 | Apache 2.0 | 新模块与协议/Agent/ACP/桌面端开发 |
| Gradle | 8.14.3（Wrapper） | Apache 2.0 | 多模块构建与依赖管理（阿里云镜像优先） |
| Spring Boot | 3.2.0 | Apache 2.0 | 引擎框架（IoC, Web, WebSocket, Mail, Actuator） |
| Spring Shell | 3.1.3 | Apache 2.0 | 交互式 CLI |
| PaperMC API | 1.21.1-R0.1-SNAPSHOT | MIT | Minecraft 服务端 API（provided/compileOnly） |
| PacketEvents | 2.7.0 | GPL-3.0 | 数据包级检测依赖（compileOnly） |
| kotlinx.serialization | 1.13.0 | Apache 2.0 | 协议 v2 / ACP / Profile / Agent 配置序列化 |
| kotlinx.coroutines | 1.11.0 | Apache 2.0 | 引擎、ACP 客户端、Agent 与桌面端异步 |
| Compose Multiplatform | 1.13.0 | Apache 2.0 | 桌面客户端（Material 3） |
| React | 19.1.0 | MIT | Web 控制台（`web-console/`） |
| Vite | 6.3.5 | MIT | Web 控制台构建（输出到引擎 static） |
| Node.js | 20（推荐） | MIT | Web 控制台构建与开发服务器 |
| SnakeYAML | 2.2 | Apache 2.0 | YAML 配置解析 |
| Apache Commons Math | 3.6.1 | Apache 2.0 | 统计与 FFT 计算 |
| Gson | 2.10.1 | Apache 2.0 | 存量 JSON 序列化（Agent 插件排除打包，由服务端提供） |
| Jakarta Mail / JavaMail | 1.6.2 | GPLv2+CE | SMTP 邮件发送 |
| JSch | 0.2.20 | BSD | SSH 远程网关 |
| JUnit Jupiter | 5.10.1 | EPL 2.0 | 单元测试（`./gradlew test`） |

---

## 部署形态与性能特征

### 部署模式对比

| 指标 | Agent Plugin 模式 | External 外部模式 |
|------|-------------------|-------------------|
| 通信方式 | 协议 v2 WebSocket（`/agent/v2`） | RCON + 日志 |
| 通信延迟 | < 1ms（同机） | 20-200ms |
| 事件吞吐量 | 高吞吐事件上报（受网络与引擎处理能力影响） | 依赖日志解析 |
| 数据完整性 | 完整（Bukkit 事件） | 有限（仅日志 + RCON） |
| 实时性 | 实时（事件级） | 准实时（秒级延迟） |
| 内存占用（插件部分） | 几十 MB | 0 MB |
| 内存占用（引擎） | ~200 MB（视模块与 JVM 参数浮动） | ~200 MB |
| 推荐场景 | 生产服务器 | 监控/备份/测试 |

### 资源消耗参考

| 场景 | CPU 使用率 | 内存使用 | 网络带宽 |
|------|-----------|---------|---------|
| 空闲 (0 玩家) | < 1% | ~200 MB | < 1 KB/s |
| 低负载 (20 玩家) | 2-5% | ~250 MB | ~50 KB/s |
| 中负载 (50 玩家) | 5-10% | ~300 MB | ~200 KB/s |
| 高负载 (100 玩家) | 10-20% | ~400 MB | ~500 KB/s |
| DDoS 攻击中 | 20-40% | ~500 MB | ~10 MB/s |

> 以上为历史参考值，实际消耗受启用模块、日志量、Hook/ACP Agent 调用频率与 JVM 堆配置影响。ACP Agent 作为独立子进程运行，其资源消耗单独计入操作系统。

---

## Meteor Client 安全覆盖矩阵

本矩阵展示 Aluer ServerGuard 对 Meteor Client 各 hack 模块的检测覆盖情况。

### Combat 类别

| Meteor Hack | Aluer 检测模块 | 检测方法 | 覆盖度 |
|------------|---------------|---------|--------|
| KillAura | AntiKillAuraService | 目标切换频率 + Aimbot 角度一致性 + 距离模式 | 完整 |
| Reach | AntiReachService | 攻击距离验证 + 位置回溯 | 完整 |
| Criticals | AntiCriticalsService | 零速度暴击 + 暴击率统计 | 完整 |
| AutoCrystal | AntiAutoCrystalService | 水晶放置/引爆速度 + 位置计算 | 完整 |
| AutoTotem | AntiAutoTotemService | 图腾换装速度 | 完整 |
| Surround | AntiSurroundService | 四向方块放置模式 | 完整 |
| AutoTrap | AntiAutoTrapService | 围笼构建速度 | 完整 |
| AutoArmor | AntiAutoArmorService | 多槽位装甲切换速度 | 完整 |
| ChestSwap | AntiChestSwapService | 胸甲/鞘翅 Tick 检测 | 完整 |
| AutoLog | AntiAutoLogService | 受伤后断线模式 | 完整 |
| Hitboxes | AntiHitboxesService | 边缘命中率 + 射线分析 | 完整 |
| BowAimbot | AntiBowAimBotService | 移动命中率 + 弹道一致性 | 完整 |
| Velocity | AntiVelocityService | 击退幅度 + 抗击退检测 | 完整 |
| AutoClicker | AntiAutoClickerService | CPS 统计 + 熵值分析 | 完整 |
| Anchor | AntiAnchorService | 洞穴锚点 Knockback 防御 | 完整 |

### Movement 类别

| Meteor Hack | Aluer 检测模块 | 检测方法 | 覆盖度 |
|------------|---------------|---------|--------|
| Fly | AntiFlyDetectionService | 垂直/水平速度 + 悬空时间 | 完整 |
| Jesus | AntiJesusService | 水面/岩浆面移动验证 | 完整 |
| NoFall | AntiNoFallService | 落地检测 + 伤害验证 | 完整 |
| Speed | AntiSpeedService | 水平速度异常分析 | 完整 |
| Timer | AntiTimerService | Tick 间隔异常 | 完整 |
| Phase | AntiPhaseService | 方块剪切/穿越检测 | 完整 |
| Blink | AntiBlinkService | 快速断连躲避 | 完整 |
| Spider | AntiSpiderService | 无攀爬方块贴墙 | 完整 |
| Step | AntiStepService | 无跳跃跨越方块 | 完整 |
| NoSlow | AntiNoSlowService | 物品使用时移速不减 | 完整 |
| PacketFly | AntiPacketFlyService | 数据包操控 + 震荡模式 | 完整 |
| AirJump | AntiAirJumpService | 半空跳跃数据包 | 完整 |
| LongJump | AntiLongJumpService | 极端水平跳跃距离 | 完整 |
| AntiHunger | AntiAntiHungerService | 高活动量零饥饿消耗 | 完整 |
| FastFall | AntiFastFallService | 超终端速度下落 | 完整 |
| VClip | AntiVClipService | 瞬间垂直穿透方块 | 完整 |
| ElytraFly | AntiElytraFlyService | 鞘翅速度/高度操控 | 完整 |
| Scaffold | AntiScaffoldService | 方块放置频率/角度 | 完整 |

### World / Player / Misc 类别

| 类别 | Meteor Hack | Aluer 检测模块 | 覆盖度 |
|------|------------|---------------|--------|
| World | Nuker | AntiNukerService | 完整 |
| World | AutoMine | AntiAutoMineService | 完整 |
| World | SpeedMine | AntiSpeedMineService | 完整 |
| World | VeinMiner | AntiVeinMinerService | 完整 |
| World | Xray | AntiXrayDetectionService | 完整 |
| World | PistonAura | AntiPistonAuraService | 完整 |
| World | StashFinder | AntiStashFinderService | 完整 |
| Player | AutoFish | AntiAutoFishService | 完整 |
| Player | ChestSteal | AntiChestStealService | 完整 |
| Player | AutoTool | AntiAutoToolService | 完整 |
| Player | Baritone | AntiBaritoneService | 完整 |
| Player | InventoryManipulation | AntiInventoryManipulationService | 完整 |
| Player | FakePlayer | AntiFakePlayerService | 完整 |
| Misc | FastUse | AntiFastUseService | 完整 |
| Misc | FastBreak | AntiFastBreakService | 完整 |
| Misc | NoInteract | AntiNoInteractService | 完整 |
| Misc | AntiDupe | AntiDupeDetectionService | 完整 |
| Misc | Grief | AntiGriefDetectionService | 完整 |

---

## 与同类解决方案对比

| 特性 | Aluer ServerGuard | GrimAC | AntiAura | Vulcan | Themis |
|------|------------------|--------|----------|--------|--------|
| 部署方式 | 双模式 (Agent Plugin v2 + External) | Plugin | Plugin | Plugin | Plugin |
| AI 行为分析 | 是 (Isolation Forest / 预测 / 行为画像) | 否 | 否 | 否 | 否 |
| LLM/ACP Agent 集成 | 是 (ACP Hooks + Environment Profile 管理本机 ACP Agent) | 否 | 否 | 否 | 否 |
| DDoS 防护 | 是 (多层) | 否 | 否 | 否 | 否 |
| 主机安全 | 是 (文件/进程/入侵) | 否 | 否 | 否 | 否 |
| 自愈能力 | 是 (TPS/CPU/内存) | 否 | 否 | 否 | 否 |
| Web 控制台 | 是 (Material 3 Web + Desktop) | 否 | 否 | 否 | 否 |
| SSH 远程管理 | 是（SSH 网关服务/API） | 否 | 否 | 否 | 否 |
| 威胁情报 | 是 (多源聚合) | 否 | 否 | 否 | 否 |
| 聊天安全 | 是 | 否 | 否 | 否 | 否 |
| 取证/合规 | 是 | 否 | 否 | 否 | 否 |
| Meteor Client 覆盖 | 全面覆盖（见上表与 README） | ~60% | ~70% | ~80% | ~50% |
| 开源 | 是 (GPL-3.0) | 开源 (GPL) | 付费 | 付费 | 闭源 |
| 目标用户 | 企业/大型社区服 | 通用 | 通用 | 通用 | 通用 |

---

## 关键文件清单

| 文件 | 说明 |
|------|------|
| `settings.gradle.kts` / `build.gradle.kts` / `gradle/libs.versions.toml` | Gradle 多模块声明、根构建配置与版本目录 |
| `core/src/main/java/com/aluer/config/ServerGuardConfig.java` | 完整配置类（含 Minecraft/Hook/Autonomy/Dashboard 等内部配置类与 SuperEvolutionConfig 模块开关） |
| `core/src/main/java/com/aluer/model/AlertType.java` | 告警类型枚举（90+ 种） |
| `protocol/src/main/kotlin/com/aluer/protocol/agent/AgentProtocol.kt` | Agent 协议 v2 信封、消息类型、命令/事件与错误码定义 |
| `protocol/src/main/kotlin/com/aluer/protocol/acp/`、`com/aluer/protocol/env/` | ACP JSON-RPC DTO 与 EnvironmentProfile 模型 |
| `engine-server/src/main/resources/application.yml` | 默认 Spring Boot 配置（328 行，含 ACP Hooks、Agent v2、API 令牌等） |
| `engine-server/src/main/kotlin/com/aluer/server/MinecraftAgentGateway.kt` | Agent v2 WebSocket 网关（握手/认证/心跳/命令路由） |
| `engine-server/src/main/kotlin/com/aluer/server/hooks/HookService.kt` | ACP Hooks 定义管理、执行、结果解析与历史 |
| `engine-server/src/main/kotlin/com/aluer/server/acp/AcpEngineService.kt` | 基于 Environment Profile 的 ACP Agent 生命周期与会话管理 |
| `engine-server/src/main/kotlin/com/aluer/web/ApiTokenFilter.kt` | `/api/**` 访问令牌校验过滤器 |
| `agent-plugin/src/main/kotlin/com/aluer/agent/plugin/AluerPlugin.kt` | Kotlin Agent 插件主入口（8 个监听器、7 个命令、指标任务） |
| `agent-plugin/src/main/kotlin/com/aluer/agent/plugin/client/AgentClient.kt` | 协议 v2 Agent 客户端（握手/心跳/重连/有界队列/命令回执） |
| `agent-plugin/src/main/resources/plugin.yml` / `config.yml` | Bukkit 插件描述与协议 v2 默认配置 |
| `operations/deploy/src/main/kotlin/com/aluer/deploy/AgentDeployService.kt` | 独立 Agent JAR 部署、SHA-256 校验与周期补注入 |
| `web-console/` | Material 3 Web 控制台（React 19 + Vite 6，产物输出至引擎静态资源目录） |
| `desktop/` | Compose Multiplatform GUI 库（合并进 `serverguard.jar` 单一 Aluer 本体） |
| `.github/workflows/ci.yml` / `release.yml` | CI 测试打包与仅两个 JAR 产物发布工作流 |

---

## 项目历史

| 版本 | 日期 | 里程碑 |
|------|------|--------|
| V5.2 | 2026-12 | Gradle 8.14.3 多模块迁移与 Kotlin 重构 · Agent 协议 v2 与独立 `serverguard-agent.jar` · ACP 客户端与 ACP Hooks（移除内置模型调用） · Environment Manager · Material 3 Web/Desktop 控制台 · API/Agent 令牌访问控制 · 单一 Aluer 本体 JAR（GUI + CLI 合并）与 Agent 插件两个产物 |
| V5.2 | 2026-10 | 多平台/多版本支持 · 插件系统 · Agent 自动注入与周期补注入 · Grim/NoCheatPlus 融合 · PacketEvents · 进程/文件安全扫描 · 进程定位器 |
| V5.0 | 2026-05 | Agent 架构重构，WebSocket 实时通信 · 151 文件安全模块分包 · 全类型外挂对抗（64 模块） |
| V4.0 | 2026-03 | 基础反作弊框架（KillAura, Reach, Speed 等） |
| V1.0-V3.0 | 2025-2026 | 系统监控、基础防护、告警系统 |
