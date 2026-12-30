# Aluer ServerUtility V5.2 -- 开发者参考手册

## 版本信息

| 项目 | 内容 |
|------|------|
| 版本号 | V5.2.0 |
| 更新日期 | 2026-12 |
| 开发语言 | Kotlin 2.5.0 + Java 21（Kotlin/JVM 混编，JDK 21 工具链） |
| 构建工具 | Gradle 8.14.3（Wrapper）+ Kotlin DSL，20 个 Gradle 子项目；阿里云 Maven 镜像优先 |
| Spring Boot | 3.2.0 |
| PaperMC API | 1.21.1-R0.1-SNAPSHOT（compileOnly） |
| Agent 协议 | 协议 v2（`/agent/v2`），独立 `serverguard-agent.jar` |
| AI 集成 | ACP Hooks + Environment Profile 管理的本机 ACP Agent（不再内置模型 API 调用） |
| 控制台 | `web-console/`（React 19 + Vite 6，Material 3）与 `:desktop`（Compose Multiplatform 1.13.0，Material 3） |

---

## 目录

1. [系统架构](#系统架构)
2. [项目结构](#项目结构)
3. [核心设计模式](#核心设计模式)
4. [添加新反作弊模块](#添加新反作弊模块)
5. [事件监听器模式（Agent 插件）](#事件监听器模式agent-插件)
6. [Agent 通信协议 v2](#agent-通信协议-v2)
7. [ACP Hooks 与 ACP Agent](#acp-hooks-与-acp-agent)
8. [Environment Manager](#environment-manager)
9. [配置系统](#配置系统)
10. [ML/AI 集成](#mlai-集成)
11. [测试规范](#测试规范)
12. [代码风格指南](#代码风格指南)
13. [构建系统](#构建系统)

---

## 系统架构

### 整体架构

```
+--------------------------------------------------------------------------------+
|                          Aluer ServerUtility V5.2                                 |
|                                                                                  |
|  部署模式一：Agent Plugin 模式（推荐）                                             |
|  ┌────────────────────────────────────┐  WebSocket v2  ┌──────────────────────┐  |
|  │ Minecraft PaperMC JVM              │ ◄════════════► │ ServerGuard Engine   │  |
|  │  ┌──────────────────────────────┐  │ /agent/v2      │ Spring Boot :8080    │  |
|  │  │ serverguard-agent.jar        │  │ ?agentId=xxx   │  ┌────────────────┐  │  |
|  │  │ AluerPlugin / AgentClient    │  │                │  │ security:*     │  │  |
|  │  │ 8 Event Listeners            │  │ HANDSHAKE/etc  │  │ intelligence:* │  │  |
|  │  │ BukkitCommandBridge          │  │ EVENT/METRICS  │  └────────────────┘  │  |
|  │  │ 7 个 /aluer 系列命令          │  │ ALERT/COMMAND  │  ┌────────────────┐  │  |
|  │  └──────────────────────────────┘  │ COMMAND_RESULT │  │ ACP Hooks      │  │  |
|  │  （旧 /agent 协议 v1 已废弃）       │                │  │ AcpEngineService│ │  |
|  └────────────────────────────────────┘                │  │ env-manager    │  │  |
|                                                         │  └───────┬────────┘  │  |
|                                                         │          │ stdio   │  |
|                                                         │  ┌───────▼────────┐  │  |
|                                                         │  │ ACP Agent 子进程│  │  |
|                                                         │  │ claude-code-acp│  │  |
|                                                         │  │ codex-acp/自定义│  │  |
|                                                         │  └────────────────┘  │  |
|                                                         │  Web 控制台(web-console)│
|                                                         │  Desktop 客户端(:desktop)│
|                                                         └──────────────────────┘  |
|                                                                                  |
|  部署模式二：External 外部监控模式                                                 |
|  ┌──────────────────┐       RCON + 日志监控       ┌──────────────────┐           |
|  │ PaperMC Server   │ ◄════════════════════════► │ ServerGuard 引擎 │           |
|  │ (独立 JVM)       │                            │ (独立 JVM)       │           |
|  └──────────────────┘                            └──────────────────┘           |
+--------------------------------------------------------------------------------+
```

### 数据流向

```
Bukkit Events
     │
     ▼
┌──────────────────────────────┐   AgentEnvelope(v2)    ┌────────────────────────────┐
│ agent-plugin                 │ ─────────────────────► │ engine-server              │
│ 8 个 Listener                │  EVENT/METRICS/ALERT   │ MinecraftAgentGateway      │
│ AgentClient（握手/心跳/重连） │  HEARTBEAT/HANDSHAKE   │   │                        │
│ BukkitCommandBridge          │ ◄───────────────────── │   ├─► ServerGuardService   │
│ 7 个游戏内命令               │  COMMAND/CONFIG_SYNC   │   ├─► AgentRegistry        │
└──────────────────────────────┘  HANDSHAKE_ACK/ERROR   │   └─► HookService          │
                                                        │         │                  │
                                                        │         ▼                  │
                                                        │   AcpEngineService         │
                                                        │         │ stdio JSON-RPC   │
                                                        │         ▼                  │
                                                        │   ACP Agent 子进程          │
└──────────────────────────────┘                        └────────────────────────────┘
```

---

## 项目结构

项目采用 Gradle 多模块结构；根目录 `pom.xml`、`apache-maven-3.9.6/` 与旧 `src/` 单模块布局已移除。

```
Aluer/
├── settings.gradle.kts                 # 多模块声明、阿里云仓库镜像与仓库模式
├── build.gradle.kts                    # 根构建脚本（版本 5.2.0、插件 apply false）
├── gradle.properties
├── gradlew / gradlew.bat               # Gradle Wrapper 8.14.3
├── gradle/
│   ├── libs.versions.toml              # 版本目录（Kotlin/Compose/Spring/Paper 等）
│   └── wrapper/gradle-wrapper.properties  # distributionUrl 指向阿里云镜像
├── protocol/                           # 纯 Kotlin 协议模型
│   └── src/main/kotlin/com/aluer/protocol/
│       ├── agent/AgentProtocol.kt      # Agent v2 信封/握手/事件/命令/错误码
│       ├── acp/                        # ACP JSON-RPC 2.0 DTO
│       └── env/                        # EnvironmentProfile 及 JSON/YAML 桥接
├── env-manager/                        # 纯 Kotlin 环境管理
│   └── src/main/kotlin/com/aluer/env/  # DotenvParser/变量解析/SecretRedactor/ProfileStore/
│                                       # WorkspaceContextLoader/MinecraftEnvironmentLoader/
│                                       # EnvironmentLoadService/ProfileValidator
├── agent-acp/                          # 纯 Kotlin ACP 客户端运行时
│   └── src/main/kotlin/com/aluer/acp/  # AcpProcessManager/StdioJsonRpcTransport/AcpClient/
│                                       # PermissionHandler/FsHandler/PathSandbox/TerminalHandler/
│                                       # AcpEventMapper
├── core/                               # 领域模型与平台抽象（无 Spring 依赖）
│   └── src/main/java/com/aluer/
│       ├── config/ServerGuardConfig.java
│       ├── model/                      # AlertEvent/AlertType/MetricsData
│       ├── platform/                   # MinecraftVersion/PlatformType/PlatformDetector/BukkitCompat
│       └── ...                         # RconClient、旧 AgentMessage
├── security/
│   ├── anticheat/                      # com.aluer.anticheat.{combat,movement,world,player}
│   │   └── src/main/java/ac/grim/...   # Grim 数学库移植（保留原包名）
│   ├── network/                        # com.aluer.network.*
│   ├── defense/                        # com.aluer.defense.*（含原 network 迁入类）
│   └── protection/                     # com.aluer.{server,chat,audit,backup,punishment,vpn,world}
├── intelligence/
│   ├── ai/                             # com.aluer.ai.*（自适应阈值/预测/策略/自治模型）
│   ├── ml/                             # com.aluer.ml.*（行为画像/战斗/移动/威胁评分）
│   ├── kernel/                         # com.aluer.kernel.*（信号融合/任务总线/自愈编排）
│   └── hooks/                          # com.aluer.hooks.*（HookPoint/HookPolicy/HookAiPort）
├── operations/
│   ├── monitor/                        # 进程/资源/连接/日志监控、指标、剖析、定时任务
│   ├── notify/                         # 邮件/Webhook/攻击报告/导出
│   ├── console/                        # Mirage Shield/Operations Center/SSH 网关/自治服务
│   ├── cli/                            # Spring Shell 命令、AITerminal、TestService
│   └── deploy/                         # 插件系统与 AgentDeployService
├── engine-server/
│   └── src/main/
│       ├── java/com/aluer/             # ServerGuardApplication、config、service、web(部分)
│       ├── kotlin/com/aluer/           # server（Agent v2 网关/Registry）、web（Hook/Acp/Agent 控制器）、
│       │                               # server/hooks/HookService、server/acp/AcpEngineService
│       └── resources/
│           ├── application.yml         # 默认配置（约 328 行）
│           ├── banner.txt / logback.xml
│           └── static/                 # web-console 构建产物（index.html + console-assets/）
├── agent-plugin/                       # Kotlin 重写的独立 Bukkit 插件（serverguard-agent.jar）
│   └── src/main/
│       ├── kotlin/com/aluer/agent/plugin/
│       │   ├── AluerPlugin.kt          # JavaPlugin 主入口
│       │   ├── AluerCommandExecutor.kt # 7 个 /aluer 系列命令
│       │   ├── BukkitCommandBridge.kt  # 引擎命令 → Bukkit API（主线程调度+输入校验）
│       │   ├── CommandInputValidator.kt
│       │   ├── client/                 # AgentClient/JavaWebSocketTransport/调度器
│       │   ├── config/AgentConfig.kt
│       │   └── listener/               # 8 个 Bukkit 事件监听器
│       └── resources/                  # plugin.yml、config.yml
├── desktop/                            # Compose Multiplatform + Material 3 桌面客户端
│   └── src/main/kotlin/com/aluer/desktop/
│       ├── Main.kt / cli/LaunchArgs.kt / config/DesktopSettings.kt
│       ├── embedded/EmbeddedEngineManager.kt
│       ├── data/（EngineApiClient/OverviewStreamClient/Models）
│       └── ui/（AppShell/Theme/Components/pages/*）
├── web-console/                        # Material 3 Web 控制台（替代旧前端与旧静态资源）
│   ├── package.json / package-lock.json / vite.config.js
│   ├── scripts/generate-tokens.mjs     # 生成 Material 3 设计令牌（tokens.css）
│   └── src/{api,components,pages,state,styles,utils}
├── docs/                               # 架构/协议/ACP/ENV/Gradle/部署/开发文档
├── k8s/                                # Kubernetes 清单
├── .github/workflows/                  # CI 与 Release 工作流
├── Dockerfile / .dockerignore / docker-compose.yml
├── install.sh / start.sh / systemd/    # 宿主机部署脚本
├── CLAUDE.md / README.md / README_EN.md
└── LICENSE
```

> 包名说明：M1 阶段为减少存量代码改动，原有 Java 包名保持 `com.aluer.*`（例如反作弊为 `com.aluer.anticheat.*`，而非旧文档中的 `com.aluer.security.*`），仅按职责物理拆分到 `security/*` 等 Gradle 模块。

---

## 核心设计模式

### 1. 双构造函数模式（存量 Java 服务）

每个安全模块 Service 类同时提供两个构造函数，确保测试友好性和生产注入兼容性：

```java
@Service
public class AntiKillAuraService {

    private final ServerGuardConfig config;

    /** 无参构造函数：用于单元测试，使用默认配置 */
    public AntiKillAuraService() {
        this.config = new ServerGuardConfig();
    }

    /** @Autowired 构造函数：用于生产环境，Spring 自动注入 */
    @Autowired
    public AntiKillAuraService(ServerGuardConfig config) {
        this.config = config;
    }

    // ... 检测逻辑
}
```

### 2. 静态工厂方法模式

检测结果使用内部静态类 + 静态工厂方法构建，避免直接 new：

```java
public static class DetectionResult {
    public enum Status { CLEAN, BLOCKED, FLAGGED }

    private final Status status;
    private final String reason;
    private final double confidence;

    private DetectionResult(Status status, String reason, double confidence) {
        this.status = status;
        this.reason = reason;
        this.confidence = confidence;
    }

    public static DetectionResult clean() {
        return new DetectionResult(Status.CLEAN, null, 0.0);
    }

    public static DetectionResult blocked(String reason, double confidence) {
        return new DetectionResult(Status.BLOCKED, reason, confidence);
    }

    public static DetectionResult flagged(String reason, double confidence) {
        return new DetectionResult(Status.FLAGGED, reason, confidence);
    }

    // getters...
}
```

### 3. ConcurrentHashMap 玩家追踪

所有安全模块使用 `ConcurrentHashMap<String, ...>` 以玩家名称为键追踪行为数据，确保线程安全：

```java
private final Map<String, List<AttackRecord>> playerAttackHistory = new ConcurrentHashMap<>();
private final Map<String, List<Double>> playerAngleHistory = new ConcurrentHashMap<>();
```

### 4. AtomicLong 统计计数

使用 `AtomicLong` 进行线程安全的统计计数：

```java
private final AtomicLong totalChecks = new AtomicLong(0);
private final AtomicLong flaggedCount = new AtomicLong(0);
```

### 5. 配置驱动开关

每个模块通过 `SuperEvolutionConfig` 中的独立开关控制启用/禁用：

```java
if (!config.getSecurity().getSuperEvolution().isAntiKillAura()) {
    return DetectionResult.clean();  // 模块已禁用，跳过检测
}
```

### 6. Kotlin 新模块约定

- `protocol`、`env-manager`、`agent-acp`、`intelligence:hooks`、`agent-plugin`、`desktop` 与 `engine-server` 新代码均为 Kotlin，数据模型优先使用 `data class` + `kotlinx.serialization`。
- 跨模块依赖通过接口/端口解耦：例如业务模块通过 `intelligence:hooks` 的 `HookAiPort` 访问 Hook 能力，由 `engine-server` 的 `HookService` 实现注入；不依赖 Spring 的 `PluginManager` 通过 `setServiceLookup` 接收由 `PluginSystemService` 注入的 `ApplicationContext::getBean` 查找函数。
- 安全边界：`ApiTokenFilter` 对 `/api/**` 统一校验令牌；`SecretRedactor` 对 Profile、接口返回与日志脱敏；`PathSandbox` 限制 ACP 文件系统回调在工作区内。

---

## 添加新反作弊模块

### 完整步骤

**第一步：确认反作弊 Hack 类型**

查阅 Meteor Client 的 hack 分类（Combat/Movement/World/Player/Misc/Render），确定你要对抗的 hack 名称和类型。

**第二步：在 `:security:anticheat` 对应子包创建 Service 类**

路径示例：`security/anticheat/src/main/java/com/aluer/anticheat/combat/AntiNewHackService.java`（包名 `com.aluer.anticheat.combat`）。遵循命名规范 `Anti{Xxx}Service`：

```java
package com.aluer.anticheat.combat;

import com.aluer.config.ServerGuardConfig;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {Hack名称}检测服务 — 反作弊模块
 *
 * 检测原理：
 * 1. {原理1的详细说明}
 * 2. {原理2的详细说明}
 *
 * 配置开关：serverguard.security.super-evolution.anti-{xxx}
 */
@Service
public class AntiNewHackService {

    private final ServerGuardConfig config;

    /** 追踪每个玩家的行为数据 */
    private final Map<String, List<BehaviorRecord>> playerHistory = new ConcurrentHashMap<>();

    private final AtomicLong totalChecks = new AtomicLong(0);
    private final AtomicLong flaggedCount = new AtomicLong(0);

    private static final int ANALYSIS_WINDOW_MS = 3000;
    private static final double FLAG_THRESHOLD = 0.85;

    /** 无参构造函数（测试用） */
    public AntiNewHackService() {
        this.config = new ServerGuardConfig();
    }

    /** @Autowired 构造函数（生产用） */
    @Autowired
    public AntiNewHackService(ServerGuardConfig config) {
        this.config = config;
    }

    /**
     * 分析玩家行为，检测是否存在 {hack名称} 作弊。
     *
     * @param playerName 玩家名称
     * @param eventData  事件数据（根据 hack 类型确定参数）
     * @return 检测结果（CLEAN/FLAGGED/BLOCKED）
     */
    public DetectionResult analyze(String playerName, EventData eventData) {
        if (!config.getSecurity().getSuperEvolution().isAntiNewHack()) {
            return DetectionResult.clean();
        }
        totalChecks.incrementAndGet();
        // ... 更新窗口、计算异常分数并返回结果
        return DetectionResult.clean();
    }

    /** 行为记录内部类 */
    private static class BehaviorRecord {
        final EventData data;
        final long timestamp;

        BehaviorRecord(EventData data, long timestamp) {
            this.data = data;
            this.timestamp = timestamp;
        }
    }

    /** 检测结果（静态工厂） */
    public static class DetectionResult {
        public enum Status { CLEAN, BLOCKED, FLAGGED }

        private final Status status;
        private final String reason;
        private final double confidence;

        private DetectionResult(Status status, String reason, double confidence) {
            this.status = status;
            this.reason = reason;
            this.confidence = confidence;
        }

        public static DetectionResult clean() { return new DetectionResult(Status.CLEAN, null, 0.0); }
        public static DetectionResult blocked(String reason, double confidence) {
            return new DetectionResult(Status.BLOCKED, reason, confidence);
        }
        public static DetectionResult flagged(String reason, double confidence) {
            return new DetectionResult(Status.FLAGGED, reason, confidence);
        }

        public Status getStatus() { return status; }
        public String getReason() { return reason; }
        public double getConfidence() { return confidence; }
        public boolean isClean() { return status == Status.CLEAN; }
        public boolean isBlocked() { return status == Status.BLOCKED; }
        public boolean isFlagged() { return status == Status.FLAGGED; }
    }
}
```

**第三步：添加告警类型**

在 `core/src/main/java/com/aluer/model/AlertType.java` 中新增枚举值：

```java
// 在对应分类区域添加
SECURITY_NEW_HACK("NewHack", "Description of this hack detection"),
```

**第四步：添加配置开关**

在 `core/src/main/java/com/aluer/config/ServerGuardConfig.java` 的 `SuperEvolutionConfig` 中新增：

```java
// 属性声明
private boolean antiNewHack = true;

// Getter
public boolean isAntiNewHack() { return antiNewHack; }

// Setter
public void setAntiNewHack(boolean antiNewHack) { this.antiNewHack = antiNewHack; }
```

**第五步：添加 application.yml 配置**

在 `engine-server/src/main/resources/application.yml` 的 `super-evolution` 节中添加：

```yaml
anti-new-hack: true    # 新Hack检测说明
```

**第六步：编写单元测试**

在对应模块的测试目录创建测试类，例如 `security/anticheat/src/test/java/com/aluer/anticheat/combat/AntiNewHackServiceTest.java`：

```java
package com.aluer.anticheat.combat;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AntiNewHackServiceTest {

    private final AntiNewHackService service = new AntiNewHackService();

    @Test
    void testCleanBehavior() {
        // 正常玩家行为应该返回 CLEAN
    }

    @Test
    void testFlaggedBehavior() {
        // 异常行为应该返回 FLAGGED
    }

    @Test
    void testModuleDisabled() {
        // 模块关闭时应返回 CLEAN
    }
}
```

**第七步：全量测试**

```bash
./gradlew clean test --console=plain
```

确保所有模块测试全部通过；仅运行本模块测试可使用：

```bash
./gradlew :security:anticheat:test --console=plain
```

---

## 事件监听器模式（Agent 插件）

Agent 插件位于 `agent-plugin/` 模块，使用 Kotlin 重写，主入口为 `com.aluer.agent.plugin.AluerPlugin`（`extends JavaPlugin`）。结构如下：

- `AluerPlugin`：读取 `plugins/AluerServerGuard/config.yml` 并解析为 `AgentConfig`（缺少 `agent-id` 时生成 UUID 并写回）；创建 `BukkitCommandBridge` 与 `AgentClient`；注册 8 个监听器与 7 个命令；启动每 15 秒采集 TPS/在线人数的异步指标任务。
- `client/AgentClient`：协议 v2 客户端，负责 WebSocket 建连、HANDSHAKE/HANDSHAKE_ACK 认证、心跳、指数退避重连、有界待发送队列与命令回执；`JavaWebSocketTransport` 封装 `java.net.http.WebSocket`。
- `BukkitCommandBridge`：把引擎下发的 `COMMAND` 调度到 Bukkit 主线程执行（`BAN_IP`、`BAN_PLAYER`、`KICK`、`CLEAR_LAG`、`SET_SPAWN_RATE`、`ENABLE_WHITELIST`、`DISABLE_WHITELIST`、`BROADCAST`、`SAVE_ALL`、`EXECUTE`），并通过 `CommandInputValidator` 校验参数。
- `listener/*`：8 个事件监听器，仅采集并上报事件；即时拦截逻辑保留在监听器内。

```kotlin
package com.aluer.agent.plugin.listener

import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener

/**
 * {事件类别}监听器 — 拦截 Bukkit 事件并通过 AgentClient 上报协议 v2 EVENT。
 */
class XxxEventListener(
    private val client: AgentClient
) : Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    fun onXxxEvent(event: XxxEvent) {
        // 1. 提取事件数据
        // 2. 组装 com.aluer.protocol.agent 的事件载荷
        // 3. client.sendEvent(eventType, data)
    }
}
```

### 八大监听器及其监听事件

| 监听器 | 主要监听事件 | 上报事件类型 |
|--------|------------|-------------|
| `BlockEventListener` | BlockBreakEvent, BlockPlaceEvent | `BLOCK_BREAK`, `BLOCK_PLACE` |
| `ChatEventListener` | AsyncPlayerChatEvent | `PLAYER_CHAT`（含即时拦截） |
| `CombatEventListener` | EntityDamageByEntityEvent, PlayerDeathEvent | `COMBAT_ATTACK`, `COMBAT_DEATH` |
| `CommandEventListener` | PlayerCommandPreprocessEvent | `PLAYER_COMMAND` |
| `EntityEventListener` | EntitySpawnEvent, EntityPickupItemEvent 等 | `ENTITY_SPAWN`, `ENTITY_PICKUP` |
| `InventoryEventListener` | InventoryClickEvent, InventoryDragEvent | `INVENTORY_CLICK`, `INVENTORY_DRAG` |
| `PlayerEventListener` | PlayerJoinEvent, PlayerQuitEvent, PlayerMoveEvent, PlayerTeleportEvent, PlayerFishEvent 等 | `PLAYER_JOIN`, `PLAYER_QUIT`, `PLAYER_MOVE`, `PLAYER_TELEPORT`, `PLAYER_DAMAGE`, `PLAYER_FISH` |
| `WorldEventListener` | ChunkLoadEvent, ChunkUnloadEvent | `CHUNK_LOAD`, `CHUNK_UNLOAD` |

> 旧版 `PacketEventListener` 没有 `@EventHandler`，属于未接入调度的死代码，M2 已移除；指标采集职责由 `AluerPlugin` 的异步指标任务统一承担。插件声明能力为 `events`、`metrics`、`commands`、`alerts`。

---

## Agent 通信协议 v2

完整的消息格式、校验顺序与错误码见 [`docs/AGENT_PROTOCOL.md`](AGENT_PROTOCOL.md)。以下为开发要点。

### 端点与握手

- 端点：`ws://<host>:<port>/agent/v2?agentId=<agentId>`（`agentId` 查询参数必填）。
- 旧 `/agent` 端点已废弃：由 `LegacyAgentWebSocketHandler` 返回 `LEGACY_PROTOCOL` 错误信封（提示升级至 `/agent/v2`）并立即关闭连接，不做协议兼容。
- 所有消息为单行 JSON 信封 `AgentEnvelope`：

```json
{
  "protocolVersion": 2,
  "type": "EVENT",
  "agentId": "agent-node-1",
  "requestId": null,
  "timestamp": 1760000000000,
  "payload": { }
}
```

- 连接建立后 10 秒内必须发送 `HANDSHAKE`，否则断开。握手载荷包含 `agentVersion`、`minecraftVersion`、`serverBrand`、`capabilities`、`token`、`serverPort?`。
- 引擎校验顺序：`protocolVersion == 2` → 信封 `agentId` 与查询参数一致 → 配置了 `serverguard.minecraft.agent-token` 时校验 `token` → 同一 `agentId` 新连接抢占旧连接 → 返回 `HANDSHAKE_ACK` 并写入 `AgentRegistry` 与审计日志。
- 协议 JSON 定义位于 `protocol/src/main/kotlin/com/aluer/protocol/agent/AgentProtocol.kt`；引擎实现位于 `engine-server/src/main/kotlin/com/aluer/server/MinecraftAgentGateway.kt`；插件实现位于 `agent-plugin/.../client/AgentClient.kt`。

### 消息类型

| 类型 | 方向 | 说明 |
|------|------|------|
| `HANDSHAKE` | Agent → 引擎 | 握手与能力声明 |
| `HANDSHAKE_ACK` | 引擎 → Agent | 握手确认（accepted/serverTime/message） |
| `HEARTBEAT` | Agent → 引擎 | 心跳（status/uptimeSeconds/tps/onlinePlayers） |
| `EVENT` | Agent → 引擎 | `eventType` + `data`（JsonObject） |
| `METRICS` | Agent → 引擎 | tps/onlinePlayers/connections?/packetsPerSecond?/tickTime?/source/uptimeSeconds |
| `ALERT` | Agent → 引擎 | alertType/message/confidence/source |
| `COMMAND` | 引擎 → Agent | command/target/reason/parameters，带 `requestId` |
| `COMMAND_RESULT` | Agent → 引擎 | command/success/details/timestamp，回传原 `requestId` |
| `CONFIG_SYNC` | 双向 | settings(JsonObject)；当前 Agent 记录后忽略，预留热配置 |
| `ERROR` | 双向 | code/message/requestId? |

错误码：`INVALID_MESSAGE`、`UNSUPPORTED_PROTOCOL`、`AUTH_FAILED`、`HANDSHAKE_REQUIRED`、`AGENT_ID_MISMATCH`、`LEGACY_PROTOCOL`、`UNKNOWN_MESSAGE_TYPE`。

### 命令与事件

命令（`AgentCommands`）：`BAN_IP`、`BAN_PLAYER`、`KICK`、`CLEAR_LAG`、`SET_SPAWN_RATE`、`ENABLE_WHITELIST`、`DISABLE_WHITELIST`、`BROADCAST`、`SAVE_ALL`、`EXECUTE`。其中 `SET_SPAWN_RATE` 速率限制 0–100（默认 5）；`BROADCAST` 上限 1024；`EXECUTE` 拒绝控制字符/换行且长度不超过 256。

事件（`AgentEvents`）：`PLAYER_JOIN`、`PLAYER_QUIT`、`PLAYER_MOVE`、`PLAYER_TELEPORT`、`PLAYER_CHAT`、`PLAYER_COMMAND`、`PLAYER_DAMAGE`、`PLAYER_FISH`、`COMBAT_ATTACK`、`COMBAT_DEATH`、`BLOCK_BREAK`、`BLOCK_PLACE`、`INVENTORY_CLICK`、`INVENTORY_DRAG`、`ENTITY_SPAWN`、`ENTITY_PICKUP`、`CHUNK_LOAD`、`CHUNK_UNLOAD`。

### 插件端行为

- 即时拦截（保留旧版语义）：SignExploit、聊天 IP 广告/钓鱼链接/刷屏、命令注入模式、攻击距离 > 5 方块、生存模式水平速度 > 1.2 且非滑翔非载具、坠落 > 4 格但伤害 < 1、CPS > 25。
- 指标任务每 15 秒采集 `Bukkit.getServer().getTPS()` 与在线人数并发送 `METRICS`；TPS API 异常时回退 `tps=20.0`、`source="fallback"`（正常 `source="bukkit"`）；`packetsPerSecond` 当前为 null。
- 插件配置项（`agent-plugin/src/main/resources/config.yml`）：`server-url`（默认 `ws://localhost:8080/agent/v2`）、`token`、`agent-id`、`log-outbound`、`heartbeat-seconds`、`reconnect-min-seconds`、`reconnect-max-seconds`、`queue-capacity`。

### 独立 JAR 与部署

- `agent-plugin:jar` 产出独立的 `serverguard-agent.jar`：包含 Kotlin 标准库、kotlinx.serialization、`protocol` 与 `core` 平台类、插件类、`plugin.yml`、`config.yml`；排除 gson / slf4j-api / paper-api 与测试依赖。
- `operations:deploy` 的 `AgentDeployService` 直接复制独立 JAR 到 `<working-dir>/plugins/<agentJarName>`：
  - 源 JAR 查找顺序：`serverguard.minecraft.agent-jar-path`（配置后仅使用该路径）→ 系统属性 `serverguard.agent.jar` → 环境变量 `SERVERGUARD_AGENT_JAR_PATH` → 引擎 JAR 同级目录 `serverguard-agent.jar` → 当前工作目录与 `agent-plugin/build/libs/serverguard-agent.jar`；
  - 计算 SHA-256，内容一致时跳过复制；写入 `<jar>.sha256` 边车文件；从 `plugin.yml` 读取版本与主类；先写临时文件再原子替换；支持周期补注入。
- Agent 管理接口：
  - `GET /api/agents`：全部 Agent 快照（含 `connected` 与 `connectedIds`）；
  - `GET /api/agents/{id}`、`GET /api/agents/{id}/events?limit=50`；
  - `POST /api/agents/{id}/command`：`{ "command": "KICK", "target": "Steve", "reason": "cheat", "parameters": {} }`，仅允许白名单命令且要求 Agent 已连接。

---

## ACP Hooks 与 ACP Agent

原内置模型 API 调用及其配置、环境变量、测试接口、CLI 命令与相关依赖已彻底移除。智能分析能力统一迁移为 **ACP（Agent Client Protocol）Hooks**，由本机 ACP Agent 经 stdio JSON-RPC 2.0 执行。

### ACP 客户端与引擎集成

- `protocol` 的 `com.aluer.protocol.acp`：ACP JSON-RPC 2.0 信封与全部协议 DTO。
- `agent-acp`：`AcpProcessManager`（子进程启动/停止/重启）、`StdioJsonRpcTransport`（NDJSON 行协议）、`AcpClient`（initialize/authenticate/session/new/load/prompt/cancel、流式事件）、`DefaultPermissionHandler`、`FsHandler` + `PathSandbox`（工作区根目录约束）、`TerminalHandler`、`AcpEventMapper`。
- `engine-server` 的 `com.aluer.server.acp.AcpEngineService`：
  - 基于 `EnvironmentProfileStore` 管理 Profile（`<Aluer目录>/data/envs/<id>.yaml` 与项目 `.aluer/env.yaml`）；
  - 按 Profile 的 `acpAgents` 配置启动 Agent：显式 `command` 优先；预设 `CLAUDE_CODE` 回退 `claude-code-acp`，`CODEX` 回退 `codex-acp`，`CUSTOM` 必须显式配置命令；
  - 工作区根：Agent `cwd` → Profile 工作区 `cwd` → 项目目录；环境变量由 `EnvironmentLoadService` 解析（进程环境 < dotenv 文件 < Profile 内联 vars）并合并 Agent `envVars`；
  - 权限模式：`READ_ONLY`（默认，仅自动允许 read/search/think 类工具）、`WORKSPACE_WRITE`（自动允许但拒绝 execute 类工具）、`FULL_ACCESS`（全允许）；
  - 每个 Agent 首次调用时 `session/new`，后续 prompt 复用同一 `sessionId`；`runPrompt(agentId, prompt, timeoutSeconds)` 在 Agent 未启动时尝试按 Profile 自动启动。
- ACP REST 接口（`AcpController`）：
  - `GET /api/acp/profiles`、`GET /api/acp/profiles/{id}`、`POST /api/acp/profiles`、`DELETE /api/acp/profiles/{id}`（返回 Profile 均经 `SecretRedactor` 脱敏）；
  - `GET /api/acp/agents`、`GET /api/acp/agents/{agentId}`；
  - `POST /api/acp/profiles/{profileId}/agents/{agentId}/start`、`POST /api/acp/agents/{agentId}/stop`；
  - `POST /api/acp/agents/{agentId}/prompt`：`{ "prompt": "...", "timeoutSeconds": 45 }`。

### Hook 模型与触发点

`intelligence:hooks`（纯 Kotlin，无项目依赖）提供：

- `HookPoint`：

| 触发点 | 标题 | 业务调用方 |
|--------|------|-----------|
| `alert.analyze` | 告警分析 | `ServerGuardService.handleAlert` → `HookService.analyzeAlert` |
| `health.report` | 健康报告 | `ServerGuardService` 周期任务、`AIAutonomousService.predictServerIssues` |
| `autonomy.plan` | 自治决策 | `AluerSovereignEngine.decide`（经 `HookAiPort` 端口） |
| `alert.autoAction` | 自动处置建议 | 告警分析结果中的 autoAction / 自动执行决策 |
| `custom.ask` | 自定义问答 | `AdminCommands ai analyze`、`AITerminal` |
| `diagnostics.test` | 诊断测试 | `POST /api/hooks/{id}/test` |

- `HookMode`：`SUGGEST_ONLY`（默认，仅建议）、`AUTO_APPLY`（满足置信度/严重级别门槛允许自动处置）。
- `HookPolicy`：`minConfidenceForAutoApply`（默认 0.88）、`minSeverityForAutoApply`（默认 high）、`timeoutSeconds`（默认 45）、`cooldownSeconds`（默认 30）、`maxConcurrentRuns`（默认 2）。
- `HookDefinition`（id/name/point/enabled/agentId/promptTemplate/description/policy）、`HookDefinitionStore`、`HookRunHistory`、`HookAiPort`、`HookPromptRenderer`、`HookJsonExtractor`、`HookResultParser`。
- `engine-server` 的 `HookService`：实现 `HookAiPort`，负责定义 CRUD、执行流程（启用且绑定 Agent 检查 → 冷却/并发限制 → 渲染提示 → `AcpEngineService.runPrompt` → 记录 `HookRunRecord` 与审计 → 按触发点解析结构化结果）以及最近运行历史（保留 200 条）。未配置 Hook 或调用失败返回 null，调用方走确定性路径。

REST 接口（`HookController`）：

- `GET /api/hooks`（触发点、模式、状态摘要与定义列表）
- `POST /api/hooks`、`GET /api/hooks/{id}`、`PUT /api/hooks/{id}`、`DELETE /api/hooks/{id}`
- `POST /api/hooks/{id}/test`
- `GET /api/hooks/history?limit=50`

> 更完整的协议假设、权限模式、Profile 字段与沙箱行为见 [`docs/ACP.md`](ACP.md) 与 [`docs/ENV.md`](ENV.md)。

---

## Environment Manager

`env-manager/` 负责在引擎与桌面/Web 客户端之间共享同一份 Environment Profile 语义（详见 [`docs/ENV.md`](ENV.md)）：

- `DotenvParser`：解析注释、空行、`export`、引号/转义、`${VAR}` 展开，支持前向引用与循环引用安全降级。
- `EnvironmentVariableResolver`：优先级 **进程环境 < Profile 指定 dotenv 文件（按顺序）< Profile 内联 vars**；相对路径基于 Profile 工作区 cwd。
- `SecretRedactor`：按 camelCase/snake_case/kebab-case 识别敏感键，支持 Map/JSON/文本/Profile 脱敏，`*Ref/*Refs` 引用键不误脱敏。
- `EnvironmentProfileStore`：用户级 `<Aluer目录>/data/envs/<id>.yaml` 与项目级 `<projectDir>/.aluer/env.yaml`，原子写与 0600 权限，`exportRedacted` 输出脱敏 YAML。
- `WorkspaceContextLoader`：校验工作区、收集规则文件（`CLAUDE.md`、`AGENTS.md` 等）、过滤禁用的 MCP Server，生成 ACP 会话上下文。
- `MinecraftEnvironmentLoader`：只读扫描服务器目录，生成服务端 JAR、plugins、世界、日志、Agent JAR SHA-256、`server.properties` 端口/RCON 配置（不保存明文密码）等快照。
- `EnvironmentLoadService`：编排「结构校验 → 环境变量解析与脱敏 → 工作区上下文 → Minecraft 快照 → 六项就绪检查（engine、minecraft-server、agent、acp-agent、workspace、hook）」；仅 ERROR 阻塞就绪。
- `EnvironmentProfileValidator`：静态校验 Profile 各字段与 Hook 引用。

---

## 配置系统

### 配置层次结构

```
application.yml
  └── serverguard.*                    # 所有配置的前缀
       ├── mode                        # 运行模式：plugin | external
       ├── plugin.*                    # 第三方插件系统
       ├── minecraft.*                 # Minecraft 进程管理
       │    ├── auto-inject / agent-jar-name / agent-jar-path
       │    ├── agent-token            # 协议 v2 握手令牌（SERVERGUARD_AGENT_TOKEN）
       │    └── rcon.*
       ├── monitor.*                   # 监控阈值
       ├── alert.*                     # 告警配置
       │    └── email.*                #   邮件配置
       ├── ai.*                        # AI/ML 配置
       │    └── hooks.*                #   ACP Hooks 全局配置
       │         └── auto-execute.*    #   自动执行动作开关
       ├── security.*                  # 安全配置
       │    ├── minecraft-defense.*    #   协议层防御
       │    ├── ddos-defense.*         #   DDoS 防御
       │    ├── anti-intrusion.*       #   入侵检测
       │    │    └── file-integrity.*  #   文件完整性
       │    ├── host-enforcement.*     #   主机强制
       │    ├── cloud-edge.*           #   云端边缘
       │    ├── threat-feeds.*         #   威胁情报
       │    ├── orchestration.*        #   编排
       │    ├── automation.*           #   自动化
       │    ├── autonomy.*             #   自主决策（含 ai-hook-dominant）
       │    ├── shield.*               #   护盾
       │    ├── kernel.*               #   内核
       │    ├── task-bus.*             #   任务总线
       │    ├── self-healing.*         #   自愈
       │    └── super-evolution.*      #   模块开关（70+个）
       ├── dashboard.*                 # Web 控制台
       │    ├── api-token              #   /api/** 访问令牌（SERVERGUARD_API_TOKEN）
       │    └── ssh-gateway.*          #   SSH 网关
       ├── webhook.*                   # Discord/Slack Webhook
       ├── report.*                    # 报告目录
       ├── announcement.* / afk.* / chat-filter.* / backup.* / schedule.*
```

### 配置类映射关系

`ServerGuardConfig` 使用 `@ConfigurationProperties(prefix = "serverguard")` 注解，Spring Boot 自动将 YAML 配置绑定到对应的嵌套静态内部类。`core` 模块中的 `ServerGuardConfig` 不再携带 `@Configuration/@ConfigurationProperties`，由 `engine-server` 的 `com.aluer.config.CoreBeansConfig` 以 `@Bean` 方式注册绑定（保持前缀 `serverguard`）。

命名转换规则：
- YAML 中 `kebab-case`（如 `tps-threshold`、`api-token`、`agent-token`）
- Java 中 `camelCase`（如 `tpsThreshold`、`apiToken`、`agentToken`）
- Spring Boot 自动完成转换

### 环境变量覆盖

配置值可以使用 `${ENV_VAR:default}` 语法通过环境变量覆盖，示例如下：

```yaml
serverguard:
  mode: ${SERVERGUARD_MODE:external}
  minecraft:
    agent-token: ${SERVERGUARD_AGENT_TOKEN:}
    agent-jar-path: ${SERVERGUARD_AGENT_JAR_PATH:}
  ai:
    hooks:
      enabled: true
      auto-analyze-alerts: true
      analysis-interval-seconds: 45
  dashboard:
    api-token: ${SERVERGUARD_API_TOKEN:}
  alert:
    email:
      username: ${ALUER_ALERT_SMTP_USERNAME:}
      password: ${ALUER_ALERT_SMTP_PASSWORD:}
```

### 访问控制配置

- `serverguard.dashboard.api-token`（`SERVERGUARD_API_TOKEN`）：配置后 `ApiTokenFilter` 要求所有 `/api/**` 请求携带 `Authorization: Bearer <token>`、`X-Aluer-Token` 头或 SSE 的 `?token=`；比较使用 `MessageDigest.isEqual`；OPTIONS 预检直接放行；未配置时保持本地开发放行。
- `serverguard.minecraft.agent-token`（`SERVERGUARD_AGENT_TOKEN`）：Agent 协议 v2 握手令牌，仅作用于 `/agent/v2` 的 `HANDSHAKE` 校验。
- 两类令牌互相独立，生产环境建议同时配置并限制网络暴露面。

---

## ML/AI 集成

### ML 模块

| 模块 | 功能 | 算法 |
|------|------|------|
| `BehavioralProfilingEngine` | 基于统计特征建立玩家行为基线，检测偏离 | Isolation Forest, Statistical Profiling |
| `CombatPatternRecognizer` | 识别异常战斗序列（多目标切换、异常连击模式） | Pattern Matching, Sequence Analysis |
| `MovementPatternAnalyzer` | 分析移动轨迹异常（路径熵值、加速度模式） | Trajectory Analysis, Entropy Calculation |
| `ThreatScoreAggregator` | 融合多维度检测结果，生成统一威胁评分 | Weighted Aggregation, Escalation Logic |

### AI/ML 配置参数

```yaml
serverguard:
  ai:
    enabled: true
    use-isolation-forest: true       # 启用隔离森林
    use-prediction: true              # 启用时间序列预测
    sliding-window-size: 100          # 滑动窗口数据点数
    anomaly-threshold: 0.7            # 异常判定阈值 (0.0-1.0)
    prediction-horizon-minutes: 60    # 预测未来时间范围
```

### ACP Hooks 配置

```yaml
serverguard:
  ai:
    hooks:
      enabled: true                     # 全局开关；关闭后所有 Hook 跳过
      auto-analyze-alerts: true         # 收到告警时自动触发 alert.analyze
      analysis-interval-seconds: 45     # 周期健康报告/自治分析间隔
      auto-execute:
        enabled: true
        ban-ip: true
        kill-entity: true
        clear-lag: true
        set-spawn-rate: true
        kick-player: true
        whitelist: true
        min-confidence: 88              # 自动执行所需最低置信度（%）
  security:
    autonomy:
      enabled: true
      ai-hook-dominant: true            # 自治决策以 ACP Hook 结果为主导
```

> 内置模型客户端及其配置与环境变量已删除；详细 Hook 触发点、REST 接口、ACP Agent 启动与 Profile 权限模式见上文「ACP Hooks 与 ACP Agent」以及 `docs/ACP.md`、`docs/ENV.md`。

---

## 测试规范

### 测试原则

1. **打靶试验** — 测试必须模拟真实 Minecraft 服务器环境，不允许使用假数据
2. **生产对齐** — 测试数据和行为必须与实际生产环境对齐
3. **全量验证** — 修改代码前后必须执行 `./gradlew clean test`，全部模块测试一个不能挂
4. **双构造函数模式** — 存量 Java Service 必须提供无参构造函数用于测试；Kotlin 新模块通过构造参数注入依赖便于测试
5. **测试覆盖多模块** — 包括 `protocol`、`env-manager`、`agent-acp`、`agent-plugin`、`intelligence:hooks`、`desktop`、`engine-server`（ACP/Hooks/Agent 网关/API 令牌过滤）以及 `core`、`security:*`、`operations:*` 等；统一以 `./gradlew test` 结果为准，不写死固定用例数

### 测试目录约定

```
protocol/src/test/kotlin/           # Agent 协议 / ACP DTO / EnvironmentProfile
env-manager/src/test/kotlin/        # Dotenv/变量解析/脱敏/Profile/工作区/环境快照
agent-acp/src/test/kotlin/          # ACP 客户端/传输/权限/沙箱/终端
agent-plugin/src/test/kotlin/       # AgentClient/Config/命令校验
intelligence/hooks/src/test/kotlin/ # Hook 核心模型与解析
desktop/src/test/kotlin/            # LaunchArgs/DesktopSettings 等
engine-server/src/test/java/        # 存量安全模块集成测试
engine-server/src/test/kotlin/      # Agent 网关/Registry/HookService/ACP 引擎/API 令牌
security/anticheat/src/test/java/   # 反作弊检测
security/defense/src/test/java/     # 防御类检测
security/protection/src/test/java/  # 聊天/保护类检测
```

### 运行测试

```bash
# 全量 clean 测试（修改代码前后执行）
./gradlew clean test --console=plain

# 仅运行单个模块测试
./gradlew :engine-server:test --console=plain
./gradlew :protocol:test :env-manager:test :agent-acp:test --console=plain

# 运行特定测试类
./gradlew :security:anticheat:test --tests "com.aluer.anticheat.combat.AntiAimServiceTest" --console=plain

# 运行特定测试方法
./gradlew :security:anticheat:test --tests "com.aluer.anticheat.combat.AntiAimServiceTest.testFlaggedBehavior" --console=plain
```

> 单元测试为纯 JUnit 5，无需 Spring 上下文；`engine-server` 模块测试配置 `maxHeapSize = "2g"`。更多构建与各阶段验证结果见 [`docs/GRADLE_BUILD.md`](GRADLE_BUILD.md)。

---

## 代码风格指南

### 命名规范

| 元素 | 规范 | 示例 |
|------|------|------|
| 包名 | 全小写 | `com.aluer.anticheat.combat`、`com.aluer.protocol.agent` |
| 类名 | PascalCase | `AntiKillAuraService`、`AgentClient`、`HookService` |
| 方法名 | camelCase | `analyzePlayerBehavior()` |
| 常量 | UPPER_SNAKE_CASE | `MAX_ATTACK_DISTANCE` |
| 配置属性 | camelCase (Java/Kotlin) / kebab-case (YAML) | `tpsThreshold` / `tps-threshold`、`apiToken` / `api-token` |
| 枚举值 | UPPER_SNAKE_CASE | `SECURITY_KILL_AURA` |

### 注释规范

- **类级别**：必须有文档注释，说明模块功能、检测原理、配置开关
- **方法级别**：必须有注释，说明参数、返回值、算法思路
- **关键逻辑**：行内注释解释 WHY 而非 WHAT
- **语言**：使用中文注释

```java
/**
 * 杀戮光环（KillAura）检测服务 — 反作弊扩展模块
 *
 * 检测原理：
 * 1. 攻击目标切换频率检测 — 追踪每个玩家的攻击目标列表，如果在3秒窗口内切换超过3个不同目标
 * 2. 攻击角度一致性检测 — 连续攻击的角度偏差小于5度时，表明存在自动瞄准（Aimbot）
 *
 * 配置开关：serverguard.security.super-evolution.anti-kill-aura
 */
@Service
public class AntiKillAuraService {
    // ...
}
```

### 代码组织

```java
// 1. Package 声明
// 2. Import 语句（按字母排序，静态导入在后）
// 3. 类 JavaDoc
// 4. @Service 或其他注解
// 5. 类声明
// 6. 常量字段
// 7. 配置注入字段
// 8. 数据追踪字段（ConcurrentHashMap, AtomicLong）
// 9. 构造函数（无参 + @Autowired）
// 10. 公共分析方法
// 11. 私有辅助方法
// 12. 内部类（BehaviorRecord, DetectionResult）
```

### Git 提交规范

- 使用中文 commit message
- 格式：`{类型}: {简短描述}`
- 类型：新增、修复、重构、文档、测试、优化
- 频繁提交，每个有意义的改动单独提交

示例：
```
新增: AntiAutoCrystal 末影水晶自动化检测模块
修复: Reach 检测误判穿墙攻击时的距离计算错误
重构: 统一所有安全模块的 DetectionResult 返回类型
```

---

## 构建系统

### Gradle 多模块配置

项目使用 **Gradle 8.14.3 Wrapper**（`gradlew` / `gradlew.bat`），构建脚本使用 Kotlin DSL：

- `settings.gradle.kts`：声明 20 个子项目；`pluginManagement` 与 `dependencyResolutionManagement` 优先使用阿里云镜像（`gradle-plugin`、`public`、`google`），并以 Maven Central、Google、PaperMC、CodeMC 官方仓库兜底；启用 `RepositoriesMode.FAIL_ON_PROJECT_REPOS`。
- `gradle/wrapper/gradle-wrapper.properties`：`distributionUrl` 指向阿里云镜像 `https://mirrors.aliyun.com/macports/distfiles/gradle/gradle-8.14.3-bin.zip`。
- `gradle/libs.versions.toml`：统一维护 Kotlin 2.5.0、Compose Multiplatform 1.13.0、Spring Boot 3.2.0、Spring Shell 3.1.3、Paper API 1.21.1-R0.1-SNAPSHOT、PacketEvents 2.7.0、kotlinx.serialization 1.13.0、kotlinx.coroutines 1.11.0、JUnit 5.10.1 等版本。
- 根 `build.gradle.kts` 以 `apply false` 声明 Kotlin/Compose/Spring Boot 插件，避免子项目重复加载插件版本；所有项目 `group = "com.aluer"`、`version = "5.2.0"`。
- 各模块固定 JDK 21 工具链（`java.toolchain` / `kotlin.jvmToolchain(21)`）。
- 根目录旧 `pom.xml`、`apache-maven-3.9.6/` 与 Maven 构建配置已移除。

关键构建配置：

- `engine-server/build.gradle.kts`：应用 Kotlin JVM 与 Spring Boot 插件；`springBoot.mainClass = "com.aluer.ServerGuardApplication"`；`tasks.bootJar.archiveFileName = "serverguard.jar"`；聚合全部领域模块、`agent-acp`、`env-manager`、`protocol` 等。
- `agent-plugin/build.gradle.kts`：应用 Kotlin JVM 与 `java-library`；`tasks.jar.archiveFileName = "serverguard-agent.jar"`，将 Kotlin 标准库、kotlinx.serialization、`protocol`/`core` 合并进插件 JAR，并排除 `gson`、`slf4j-api`、`paper-api`、`junit` 等服务端已提供/测试依赖与签名文件；Paper/Bukkit API 仅 `compileOnly`。
- `desktop/build.gradle.kts`：应用 Kotlin JVM/Compose 插件，作为 GUI 库由 `engine-server` 运行时依赖合并进 `serverguard.jar`；不再配置独立桌面安装包。Aluer 本体入口为标准 Spring Boot 主类 `com.aluer.ServerGuardApplication`（`AluerStartupProfiles` 将开关/环境映射为 `desktop`/`cli`/`server` Profile）。
- `engine-server/src/main/resources/application-*.yml`：`application.yml` 为公共默认配置；`desktop`（GUI + Spring Shell，绑定 `127.0.0.1` 且默认开启自托管）、`cli`（仅交互式 Spring Shell）、`server`（无头服务端，默认关闭交互式 Shell）、`dev`（DEBUG 日志/Verbose 修饰）分别提供 Profile 配置。
- `web-console`：独立 npm 工程，`scripts/generate-tokens.mjs` 在 `predev`/`prebuild` 生成 Material 3 设计令牌；`vite.config.js` 指定开发端口 `0.0.0.0:4173`、`/api` 代理到 `http://localhost:8080`、构建输出 `../engine-server/src/main/resources/static`（`assetsDir: "console-assets"`、`emptyOutDir: true`）。

### 关键依赖

依赖通过 `gradle/libs.versions.toml` 引用：Spring Boot starters（`web`、`websocket`、`mail`、`actuator`、`configuration-processor`）、Spring Shell 3.1.3、PaperMC API 1.21.1-R0.1-SNAPSHOT（`compileOnly`）、PacketEvents 2.7.0（`compileOnly`）、JetBrains Annotations 24.0.0（`compileOnly`）、Apache Commons Math3 3.6.1、Gson 2.10.1、SnakeYAML 2.2、JavaMail 1.6.2、JSch 0.2.20、Lombok 1.18.38（`compileOnly`/`annotationProcessor`）、kotlinx.serialization-json 1.13.0、kotlinx-coroutines-core 1.11.0、Compose Material 3（Compose Multiplatform 1.13.0）、JUnit Jupiter 5.10.1。

### 构建命令速查

```bash
# 全量测试（所有模块；修改前后必须执行 clean test）
./gradlew clean test --console=plain

# 仅运行测试（不清理）
./gradlew test --console=plain

# 构建 Web 控制台（产物写入 engine-server/src/main/resources/static）
(cd web-console && npm ci && npm run build)

# 打包引擎 fat jar 与独立 Agent 插件 JAR
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain

# 编译桌面端
./gradlew :desktop:compileKotlin --console=plain

# 运行桌面端（需图形显示环境）
java -jar dist/serverguard.jar

# 仅生成两个产物：dist/serverguard.jar 与 dist/serverguard-agent.jar
./gradlew dist --console=plain

# 清理全部模块构建产物
./gradlew clean --console=plain

# 构建并打包（含测试与产物）
./gradlew clean test :engine-server:bootJar :agent-plugin:jar --console=plain
```

如本机 `JAVA_HOME` 未指向 JDK 21，可显式指定：

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew test --console=plain
```

### 构建产物

```
engine-server/build/libs/
├── serverguard.jar                 # Spring Boot 可执行 fat jar（内嵌 web-console 静态资源）
└── engine-server-5.2.0-plain.jar   # 未重打包的普通 jar

agent-plugin/build/libs/
└── serverguard-agent.jar           # 独立 Bukkit/Paper 插件 JAR（协议 v2）

desktop/build/compose/binaries/main/
└── dist/{serverguard.jar,serverguard-agent.jar}  # 仅两个发布产物

engine-server/src/main/resources/static/
├── index.html                      # web-console 构建产物（随 bootJar 打入 classpath）
└── console-assets/                 # Vite 产物目录
```

### 部署产物说明

- `serverguard.jar` 是 Spring Boot 可执行 JAR（fat jar），包含引擎、全部领域模块与 Web 控制台静态资源，直接通过 `java -jar serverguard.jar` 运行；**不能**作为 Paper 插件加载。
- `serverguard-agent.jar` 是独立的 Bukkit/Paper 插件 JAR，复制到 Minecraft 服务端 `plugins/` 目录（或由 `AgentDeployService` 自动注入）加载；插件不启动内嵌 Spring。
- GUI 与 CLI 已合并进单一 `serverguard.jar`（入口 `com.aluer.ServerGuardApplication`），`desktop` Profile 同时启动终端 Spring Shell 与 GUI，`cli`/`server` Profile 仅终端/无头服务；不再产出独立桌面安装包。
- 配置与 IDE 运行配置：`.idea/runConfigurations/` 提供 Application 调试配置（`dev,desktop` / `dev,cli` / `dev,server`）、Gradle 运行配置（`dist`、`:engine-server:bootRun`、Web 控制台构建）与测试配置（All Tests / Clean Test / Engine Tests / Selfhost Tests / Desktop Tests）；在 IntelliJ IDEA 中执行一次 Gradle 项目同步（Reload Gradle Project）即可识别各子模块。
