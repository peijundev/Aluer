<p align="center">
  <img src="logo.png" alt="Aluer ServerUtility" width="180">
</p>

<h1 align="center">Aluer ServerUtility V5.2.0</h1>

<p align="center">
  <b>AI 驱动的 Minecraft 多平台服务器全方位安全防护系统</b><br>
  <sub>170+ 安全模块 · 全类型外挂对抗覆盖 · Agent 协议 v2 · ACP Hooks · 多平台多版本支持 · Material 3 控制台</sub>
</p>

<p align="center">
  <a href="https://github.com/peijundev/Aluer/releases/latest"><img src="https://img.shields.io/github/v/release/peijundev/Aluer?style=for-the-badge&color=6366f1" alt="Latest Release"></a>
  <a href="https://github.com/peijundev/Aluer/actions/workflows/ci.yml"><img src="https://github.com/peijundev/Aluer/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <a href="#"><img src="https://img.shields.io/badge/tests-./gradlew%20test-green?style=for-the-badge" alt="Gradle Test"></a>
  <a href="#"><img src="https://img.shields.io/badge/Java-21-red?style=for-the-badge&logo=openjdk" alt="Java 21"></a>
  <a href="#"><img src="https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?style=for-the-badge&logo=kotlin" alt="Kotlin 2.5.0"></a>
  <a href="#"><img src="https://img.shields.io/badge/Minecraft-1.12.2%2B-blue?style=for-the-badge" alt="Minecraft 1.12.2+"></a>
  <a href="#"><img src="https://img.shields.io/badge/modules-170%2B-purple?style=for-the-badge" alt="170+ Modules"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL%203.0-orange?style=for-the-badge" alt="GPL 3.0 License"></a>
</p>

<p align="center">
  <a href="#快速开始">快速开始</a> ·
  <a href="#系统架构">系统架构</a> ·
  <a href="#安全模块完整清单">安全模块</a> ·
  <a href="#agent-协议-v2">Agent 协议 v2</a> ·
  <a href="#acp-hooks-与-acp-agent">ACP Hooks</a> ·
  <a href="#多平台多版本支持">多平台支持</a> ·
  <a href="#插件系统">插件系统</a> ·
  <a href="#部署指南">部署指南</a> ·
  <a href="docs/Docker_K8S部署.md">Docker/K8S</a> ·
  <a href="#配置参考">配置参考</a> ·
  <a href="#构建与测试">构建与测试</a> ·
  <a href="#外挂对抗覆盖矩阵">外挂覆盖</a> ·
  <a href="#常见问题">FAQ</a> ·
  <a href="README_EN.md">English</a>
</p>

---

## 项目概述

Aluer ServerUtility 是一款**专为 Minecraft 服务器打造的新一代智能安全防护系统**。系统采用 **Gradle 8.14.3 多模块 + Kotlin/Java 21** 架构，通过轻量级 Bukkit 插件 `serverguard-agent.jar` 采集服务端实时事件，配合外部 Spring Boot 分析引擎独立运行，双方通过 **Agent 协议 v2 WebSocket**（`/agent/v2`）双向实时通信。

项目已完成 Kotlin 重构：Agent 插件、协议、Environment Manager、ACP 客户端、ACP Hooks 与桌面客户端均由 Kotlin 实现；控制台由 Material 3 设计语言的 `web-console/`（React 19 + Vite 6）与 Compose Multiplatform 桌面端提供。智能分析采用 **ACP（Agent Client Protocol）Hooks**，由 Environment Profile 管理的本机 ACP Agent 执行，不再内置大模型 API 调用。

通过平台抽象层（`com.aluer.platform`），同一个 Agent 插件可运行于 **Spigot / Paper / Purpur / Pufferfish / Folia** 等全部 Bukkit 系平台，覆盖 **Minecraft 1.12.2 至今**的全部版本。

### 为什么选择 Aluer ServerUtility？

| 痛点 | Aluer 解决方案 |
|------|---------------|
| 外挂客户端泛滥（KillAura/Speed/Fly/Xray 等） | 全类型外挂对抗覆盖，实时检测毫秒级响应 |
| 传统反作弊依赖规则引擎，误报率高 | AI + ML 双层分析：ACP Hooks 调度本机 ACP Agent 语义分析 + 隔离森林/香农熵/FFT 统计检测 |
| DDoS 攻击导致服务器瘫痪 | 多层 DDoS 协同防御（SYN/UDP/ICMP/HTTP/Slowloris/MC协议/放大攻击） |
| 管理员不在线时服务器崩溃无人处理 | Kernel 自治引擎 + SelfHealing 自愈系统，自动检测→分析→执行→恢复 |
| 多个安全工具管理复杂 | 单引擎部署 + Material 3 Web/Desktop 控制台统一管理 170+ 模块，游戏内 /aluer 命令 |
| 插件模式侵入性高，影响服务器性能 | Agent 架构分离：插件仅几十 MB 内存占用，分析引擎独立运行不影响 TPS |
| 服务器核心/版本各异，难以统一防护 | 平台抽象层 + 反射兼容，一套 Agent 适配 Spigot→Folia、1.12.2→1.21.x |
| 大模型 API 密钥管理与外发风险 | 不内置模型 API 调用；经 ACP Hooks 驱动本机 ACP Agent（`claude-code-acp` / `codex-acp` / 自定义命令），Profile 与接口返回统一脱敏 |

### 核心能力一览

| 能力 | 说明 |
|------|------|
| **全类型反作弊** | 64 个反作弊模块（战斗 20 / 移动 21 / 世界 14 / 玩家 9），融合 Grim / NoCheatPlus 开源算法 |
| **AI 决策引擎（ACP Hooks）** | 告警分析、健康报告、自治决策、自由问答经 `alert.analyze` / `health.report` / `autonomy.plan` / `custom.ask` 等 Hook 调度 ACP Agent → 生成防御策略 → 按策略自动执行（ban IP / kick player / enable whitelist / clear lag） |
| **ACP Agent 运行时** | 内置 `agent-acp` 客户端，按 Environment Profile 启动/停止 `claude-code-acp`、`codex-acp` 或自定义命令；权限模式 `READ_ONLY` / `WORKSPACE_WRITE` / `FULL_ACCESS`，文件系统回调受路径沙箱约束 |
| **Environment Manager** | 一键载入整套环境：Profile、`.env` 解析与变量注入、密钥脱敏、工作区规则与 MCP、Minecraft 环境快照与就绪检查 |
| **ML 行为分析** | 隔离森林（Isolation Forest）异常检测 + 时间序列预测 + 香农熵（Shannon Entropy）玩家行为画像 + FFT 频谱移动分析 |
| **多平台多版本** | 平台抽象层 + 反射兼容层，Spigot/Paper/Purpur/Folia，Minecraft 1.12.2+ |
| **插件系统** | 第三方独立 JAR 扩展引擎能力，无需修改引擎源码 |
| **Agent 协议 v2 与自动注入** | 独立 `serverguard-agent.jar`（Kotlin 重写，8 个监听器、7 个游戏内命令）；`AgentDeployService` 复制独立 JAR 并校验 SHA-256 |
| **DDoS 多层防御** | SYN Flood / UDP Flood / ICMP Flood / HTTP Flood / Slowloris / Minecraft Status/Login/Rcon/Query 协同防御 |
| **主机安全扫描** | 挖矿木马 / 反弹 Shell / webshell / 后门脚本 / 进程注入检测 |
| **服务器自愈** | TPS < 12 或 CPU > 92% 或 Memory > 95% 自动触发恢复流程（备份 → 清理实体 → 限制连接 → 白名单 → 软重启） |
| **双模式部署** | Agent Plugin 模式（推荐，< 1ms 延迟）+ External RCON 模式（零侵入） |
| **Material 3 控制台** | Web（`web-console/`，Vite + React）与合并入单一 `serverguard.jar` 的 Compose Multiplatform GUI（同进程运行 CLI + GUI） |
| **接口与 Agent 访问控制** | `SERVERGUARD_API_TOKEN` 保护 `/api/**`；`SERVERGUARD_AGENT_TOKEN` 保护 Agent 握手；Profile 与日志统一脱敏 |
| **170+ 安全模块** | 反作弊 / 网络安全 / 协议验证 / 主机安全 / 入侵检测 / 取证分析 / 合规审计 / 运维自动化 |

---

## 快速开始

### 方式一：下载 Release JAR（推荐）

```bash
# 下载最新版本引擎
wget https://github.com/peijundev/Aluer/releases/latest/download/serverguard.jar

# 启动（External 模式，开箱即用）
java -jar serverguard.jar

# 浏览器访问 Web 控制台
open http://localhost:8080
```

> Release 仅提供两个产物：Aluer 本体 `serverguard.jar`（同一 JAR 内包含 Spring 终端 CLI 与 Compose GUI）与独立 Agent 插件 `serverguard-agent.jar`。

### 方式二：Agent Plugin 模式（生产环境推荐）

```bash
# 步骤 1：启动 ServerGuard 引擎
java -jar serverguard.jar

# 步骤 2：安装独立 Agent 插件（协议 v2）
# 引擎启动时可在配置 working-dir 后自动注入 serverguard-agent.jar；也可手动复制
mkdir -p /opt/minecraft/plugins/AluerServerGuard
cp serverguard-agent.jar /opt/minecraft/plugins/serverguard-agent.jar

# 步骤 3：创建 Agent 配置（协议 v2 地址；无需把引擎 JAR 放进 plugins/）
cat > /opt/minecraft/plugins/AluerServerGuard/config.yml << 'EOF'
server-url: ws://localhost:8080/agent/v2
token: ""
agent-id: ""
log-outbound: true
EOF

# 步骤 4：启动 Paper 服务器——Agent 自动握手并开始推送数据
cd /opt/minecraft
java -Xms4G -Xmx4G -jar paper-1.21.1.jar nogui
```

> **Agent 自动注入**：引擎在 `serverguard.minecraft.auto-inject=true`（默认开启）且 `working-dir` 已配置时，会在启动时把独立 `serverguard-agent.jar` 复制到 `workingDir/plugins/`，校验 SHA-256 并写出 `.sha256` 边车文件，且会周期补注入；待部署 JAR 可通过 `serverguard.minecraft.agent-jar-path` 或环境变量 `SERVERGUARD_AGENT_JAR_PATH` 指定。引擎端配置 `serverguard.minecraft.agent-token` / `SERVERGUARD_AGENT_TOKEN` 后，插件 `config.yml` 的 `token` 必须与其一致。

### 方式三：从源码构建

```bash
# 环境要求：JDK 21；构建 Web 控制台需要 Node.js 20 / npm；Gradle 使用仓库自带 Wrapper（8.14.3）
git clone https://github.com/peijundev/Aluer.git
cd Aluer

# 1) 构建 Material 3 Web 控制台（产物输出到 engine-server/src/main/resources/static）
cd web-console
npm ci
npm run build
cd ..

# 2) 全量测试（Gradle 多模块，以 ./gradlew test 实际结果为准）
./gradlew clean test --console=plain

# 3) 打包引擎 fat jar 与独立 Agent 插件 JAR
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain

# 产物：
#   engine-server/build/libs/serverguard.jar
#   agent-plugin/build/libs/serverguard-agent.jar

# 启动 Aluer 本体（标准 Spring Boot 入口，按 Spring Profile 决定形态）
java -jar dist/serverguard.jar
# 或 ./aluer（自动构建并启动）；显式 Profile：--spring.profiles.active=desktop|cli|server
java -jar dist/serverguard.jar --spring.profiles.active=desktop
java -jar dist/serverguard.jar --spring.profiles.active=server
```

> 根目录旧 Maven 构建（`pom.xml`、`apache-maven-3.9.6/` 与 `mvn` 命令）已移除；Gradle Wrapper 与依赖仓库默认优先使用阿里云镜像（见 `gradle/wrapper/gradle-wrapper.properties` 与 `settings.gradle.kts`）。`frontend/` 旧前端目录已被 `web-console/` 取代，不再参与构建。

---

## 版本历史

| 版本 | 日期 | 核心更新 |
|------|------|----------|
| **V5.2（当前重构迭代）** | 2026-12 | Gradle 8.14.3 多模块迁移（20 个子项目）与 Kotlin 2.5.0 重构 · Agent 协议 v2（`/agent/v2`）与独立 `serverguard-agent.jar` · ACP 客户端运行时与 ACP Hooks（彻底移除内置大模型 API 调用）· Environment Manager · Material 3 Web 控制台（`web-console/`）与 Compose Multiplatform GUI（已合并入单一 Aluer 本体 JAR，GUI + CLI 同进程） · API/Agent 令牌访问控制 · Release 仅产出 Aluer 本体与 Agent 插件两个 JAR |
| **V5.2（基础能力）** | 2026-10 | 多平台/多版本支持（Spigot/Paper/Purpur/Folia 1.12.2+）· ServerGuard 插件系统 · Agent 自动注入与周期补注入 · 融合 Grim（BadPackets/AimModulo360/GroundSpoof）与 NoCheatPlus（NoSwing/GodMode/FastHeal/NoWeb/FastLadder）· PacketEvents 依赖 · 进程/文件安全扫描 · 进程定位器 |
| **V5.0** | 2026-05 | Agent WebSocket 架构重构 · 151 文件安全模块分包 · 全类型外挂对抗（战斗/移动/世界/玩家 64 模块）· AI/ML 行为分析 · 网络安全 · 服务器漏洞防护 |
| **V4.0** | 2026-03 | 29 模块安全大扩展：KillAura · Reach · Speed · Jesus · NoFall · Scaffold · Nuker · AutoClicker · 玩家行为 · 服务器保护 · 聊天安全 · 访问控制 |

---

## 系统架构

```
+--------------------------------------------------------------------------------------+
|                          Aluer ServerUtility V5.2 系统架构                               |
+--------------------------------------------------------------------------------------+
|                                                                                      |
|   +----------------------------------+        WebSocket v2        +-------------------------------+
|   |     Minecraft Server             | <=========================> |   ServerGuard Engine          |
|   |  (Spigot/Paper/Purpur/Folia)     |  ws://host:8080/agent/v2    |   (Spring Boot :8080)         |
|   |     Minecraft 1.12.2+            |  ?agentId=<id>              |                               |
|   |                                  |                             |   +-----------------------+   |
|   |  serverguard-agent.jar (Kotlin)  |  上行 (Agent → Engine)       |   | security:* 领域模块    |   |
|   |  ┌────────────────────────────┐  |  HANDSHAKE / HEARTBEAT      |   | 反作弊/防御/网络/保护  |   |
|   |  │ AluerPlugin                │  |  EVENT / METRICS / ALERT    |   +-----------------------+   |
|   |  │ 8 个 Event Listener        │  |  COMMAND_RESULT             |   +-----------------------+   |
|   |  │ AgentClient + 重连/心跳     │  |                             |   | intelligence:*        |   |
|   |  │ BukkitCommandBridge        │  |  下行 (Engine → Agent)       |   | ML/AI/Kernel/Hooks    |   |
|   |  │ 7 个 /aluer 命令           │  |  HANDSHAKE_ACK / COMMAND    |   +-----------------------+   |
|   |  └────────────────────────────┘  |  CONFIG_SYNC / ERROR        |   +-----------------------+   |
|   |  （旧 /agent v1 已废弃：返回升级提示）|                          |   | ACP Hooks + AcpEngine │   |
|   +----------------------------------+                             |   |  └─ stdio → ACP Agent │   |
|                                                                     |   | Environment Manager   │   |
|   External 模式：RCON + 日志监控 ────────────────────────────────────►  +-----------------------+   |
|                                                                     |   +-----------------------+   |
|                                                                     |   | Material 3 控制台      |   |
|                                                                     |   | web-console (Vite)    |   |
|                                                                     |   | :desktop (Compose)    |   |
|                                                                     |   +-----------------------+   |
|                                                                     +-------------------------------+
```

### 数据流详解

**阶段 1：Agent 启动与连接**
1. Minecraft 服务端加载 `serverguard-agent.jar` 中的 `com.aluer.agent.plugin.AluerPlugin`（`load: STARTUP`）
2. `onEnable()` 解析 `plugins/AluerServerGuard/config.yml`（必要时生成并写回 `agent-id`），创建 `BukkitCommandBridge` 与 `AgentClient`，异步连接 `ws://<host>:8080/agent/v2?agentId=<id>`
3. 连接建立后发送 `HANDSHAKE`（协议版本、插件版本、服务端版本/品牌、能力、令牌）
4. 引擎校验协议版本、`agentId` 与可选令牌后返回 `HANDSHAKE_ACK`；Agent 进入已认证状态，启动心跳（默认 15 秒）、注册 8 个事件监听器、7 个命令与异步指标任务

**阶段 2：事件采集与上报**
1. 玩家在游戏中产生动作 → Bukkit 触发对应 Event
2. 监听器捕获事件并提取关键数据，经 `AgentClient` 编码为协议 v2 `AgentEnvelope`（EVENT / METRICS / ALERT）上报
3. 未认证或断线期间消息进入有界队列（默认容量 500，满时丢弃最旧消息），认证后自动排空
4. Agent 端保留即时拦截（超高速移动 / 超远攻击 / 命令注入 / 广告等），对可取消事件直接 `event.setCancelled(true)`

**阶段 3：ServerGuard 分析**
1. `MinecraftAgentGateway` 在 `/agent/v2` 校验握手、心跳与消息状态机，写入 `AgentRegistry` 与审计日志
2. EVENT / METRICS → `ServerGuardService` 注入指标流 → `AnomalyDetector` / `TimeSeriesPredictor` 等 ML 模块
3. ALERT → `ServerGuardService.handleAlert()` → `HookService.analyzeAlert`（`alert.analyze` Hook）
4. `HookService` 渲染提示模板，经 `AcpEngineService.runPrompt` 调用配置的 ACP Agent，并解析返回 JSON（severity / rootCause / recommendedActions / autoAction）；未配置 Hook 或调用失败时返回 null，系统继续走确定性规则与内核护栏路径

**阶段 4：自动防御执行**
1. `AutoExecutor` / 自治引擎根据 Hook 分析结果或确定性规则生成处置动作
2. Agent 模式：经 `MinecraftAgentGateway` 向 Agent 下发带 `requestId` 的 `COMMAND`
3. Agent 端 `BukkitCommandBridge` 在主线程通过 Bukkit API 执行（ban IP / kick player / clear lag / enable whitelist 等），回传同 `requestId` 的 `COMMAND_RESULT`
4. External 模式：通过 RCON 协议执行；管理面亦可通过 `POST /api/agents/{id}/command` 下发白名单命令

### Agent 协议 v2 通信概要

协议 DTO 位于 `protocol/src/main/kotlin/com/aluer/protocol/agent/AgentProtocol.kt`，完整说明见 [`docs/AGENT_PROTOCOL.md`](docs/AGENT_PROTOCOL.md)。所有消息为单行 JSON 信封，通过 WebSocket 文本帧双向传输：

```json
{
  "protocolVersion": 2,
  "type": "EVENT",
  "agentId": "agent-survival-01",
  "requestId": null,
  "timestamp": 1760000000000,
  "payload": {
    "eventType": "PLAYER_MOVE",
    "data": { "playerName": "Steve", "dx": 0.5, "dy": 0.0, "dz": 0.3 }
  }
}
```

**上行消息（Agent → Engine）：** `HANDSHAKE` · `HEARTBEAT` · `EVENT` · `METRICS` · `ALERT` · `COMMAND_RESULT`

**下行/双向消息（Engine → Agent）：** `HANDSHAKE_ACK` · `COMMAND` · `CONFIG_SYNC`（双向）· `ERROR`（双向）

**错误码：** `INVALID_MESSAGE`、`UNSUPPORTED_PROTOCOL`、`AUTH_FAILED`、`HANDSHAKE_REQUIRED`、`AGENT_ID_MISMATCH`、`LEGACY_PROTOCOL`、`UNKNOWN_MESSAGE_TYPE`。旧 `/agent` 端点由 `LegacyAgentWebSocketHandler` 返回 `LEGACY_PROTOCOL` 与升级提示并立即关闭。

**下行命令（Server → Agent，经 `BukkitCommandBridge` 执行）：**

| 命令 | 对应操作 | 实现方式 |
|------|---------|---------|
| `BAN_IP` | 封禁 IP 地址 | Bukkit 封禁接口 / 控制台命令 |
| `BAN_PLAYER` | 封禁玩家账号 | Bukkit 封禁接口 / 控制台命令 |
| `KICK` | 踢出玩家 | 跨版本 `BukkitCompat.kick` |
| `CLEAR_LAG` | 清理所有掉落物 | 遍历世界清除掉落物实体 |
| `SET_SPAWN_RATE` | 调整生物生成率 | 服务端生成限制（0–100，默认 5） |
| `ENABLE_WHITELIST` | 启用紧急白名单 | `Bukkit.setWhitelist(true)` |
| `DISABLE_WHITELIST` | 关闭白名单 | `Bukkit.setWhitelist(false)` |
| `BROADCAST` | 全服广播消息 | 服务端广播（上限 1024 字符） |
| `SAVE_ALL` | 强制保存所有世界 | 控制台命令 / 世界保存 |
| `EXECUTE` | 执行受控控制台命令 | `dispatchCommand`（拒绝控制字符/换行，长度 ≤ 256） |

**Agent 管理 REST 接口：**

| 接口 | 说明 |
|------|------|
| `GET /api/agents` | 全部 Agent 快照（含 `connected` 与 `connectedIds`） |
| `GET /api/agents/{id}` | Agent 详情与最近事件 |
| `GET /api/agents/{id}/events?limit=50` | Agent 事件轨迹 |
| `POST /api/agents/{id}/command` | 下发白名单命令（要求 Agent 已连接；写审计日志） |

---

## 安全模块完整清单

安全能力已按职责物理拆分到 Gradle 多模块：`security:anticheat`（反作弊）、`security:defense`（纵深防御）、`security:network`（网络安全）、`security:protection`（服务器漏洞/聊天/审计/备份/惩罚/VPN/世界管理）、`intelligence:ml` / `intelligence:ai` / `intelligence:kernel` / `intelligence:hooks`（行为分析、AI、内核与 Hooks）。存量 Java 包名保持 `com.aluer.*` 不变（例如反作弊类位于 `com.aluer.anticheat.*`，不再使用旧文档中的 `com.aluer.security.*` 单包结构）。

### 战斗类反作弊（`security:anticheat` · `com.aluer.anticheat.combat`，20 模块）

| # | 模块类名 | 对抗的外挂 | 检测原理 |
|---|---------|----------|---------|
| 1 | `AntiKillAuraService` | KillAura（杀戮光环） | 3 秒窗口内目标切换 > 4 个 · 连续 5 次攻击角度偏差 < 5° · 最大攻击距离精确命中 · 单 tick 多点攻击 |
| 2 | `AntiReachService` | Reach（攻击距离扩展） | 攻击距离 > 3.3 方块标记可疑 · > 5.0 方块即时拦截 · 位置回溯验证 |
| 3 | `AntiAutoClickerService` | AutoClicker（自动连点） | CPS > 20 标记 · 连续 50+ 次攻击间隔方差 < 0.08 · 点击间隔香农熵分析 |
| 4 | `AntiCriticalsService` | Criticals（自动暴击） | 零垂直速度 + 地面状态 + 产生暴击 → 不可能 · 无跳跃暴击率 > 20% |
| 5 | `AntiAutoCrystalService` | AutoCrystal（自动末影水晶） | 末影水晶同 tick 放置于黑曜石上方 · 水晶引爆 < 2 tick · 最优爆炸位置计算 |
| 6 | `AntiAutoTotemService` | AutoTotem（自动不死图腾） | 图腾消耗 → 新图腾装备 < 50ms · 连续 5+ 图腾使用均 < 100ms |
| 7 | `AntiSurroundService` | Surround（自动包围） | 脚下方块 4 方向同时放置 · 放置间隔 < 2 tick · 防御方块类型检测 |
| 8 | `AntiAutoTrapService` | AutoTrap（自动困笼） | 目标周围方块网格 < 1 秒完成 · 活塞放置 + 激活同 tick |
| 9 | `AntiAutoArmorService` | AutoArmor（自动盔甲） | 4 个盔甲槽位同 tick 更换 · 打开背包 → 换装 → 关闭 < 3 tick |
| 10 | `AntiChestSwapService` | ChestSwap（快速胸甲切换） | 胸甲 ↔ 鞘翅互换 < 1 tick · 受伤时即时切换 |
| 11 | `AntiAutoLogService` | AutoLog（自动断线） | 受伤 → 断线 < 500ms · 低血量断线 · 排除正常超时 |
| 12 | `AntiHitboxesService` | Hitboxes（扩大碰撞箱） | 攻击射线到实体中心最小距离异常 · 边缘命中率 > 60% |
| 13 | `AntiBowAimBotService` | BowAimbot（弓箭自瞄） | 移动目标命中率 > 90% · 弓箭瞬发精准命中 · 弹道预测精准度 |
| 14 | `AntiVelocityService` | Velocity（击退修改） | 受击后水平速度变化 < 预期 50% · 零击退连续受击 |
| 15 | `AntiAnchorService` | Anchor（洞穴锚定） | 封闭空间受击零位移 < 0.01 方块 · 连续多次受击同一坐标 |
| 16 | `AntiPistonAuraService` | PistonAura（活塞光环） | 战斗上下文活塞激活率异常 · 放置 + 激活同 tick · 活塞方向瞄准玩家 |
| 17 | `AntiAimService` | AimModulo360（Grim） | 原始 yaw 环绕（>320° 且上次 <30°）· 360° 模运算绕过检测 |
| 18 | `AntiNoSwingService` | NoSwing（无挥臂，NCP） | 挥臂标志缺失 + VL 累积/衰减判定 |
| 19 | `AntiGodModeService` | GodMode（无敌，NCP） | 受击后生命值不下降（无敌状态异常） |
| 20 | `AntiFastHealService` | FastHeal（快速回血，NCP） | 回血间隔小于合法间隔 |

### 移动类反作弊（`security:anticheat` · `com.aluer.anticheat.movement`，21 模块）

| # | 模块类名 | 对抗的外挂 | 检测原理 |
|---|---------|----------|---------|
| 1 | `AntiFlyDetectionService` | Fly（飞行外挂） | 非创造/旁观/鞘翅状态垂直上升 · 悬空 > 5 秒 · 上下震荡模式 |
| 2 | `AntiSpeedService` | Speed（加速） | 生存模式水平速度 > 0.65 方块/tick · > 1.2 方块/tick 即时拦截 |
| 3 | `AntiJesusService` | Jesus（水上行走） | 水/岩浆中 y 坐标不下降 · 水中水平高速移动 |
| 4 | `AntiNoFallService` | NoFall（无摔伤） | 坠落距离 > 3.5 方块但伤害 < 1.0 · GroundSpoof + VClip 组合 |
| 5 | `AntiTimerService` | Timer（游戏加速） | 移动 tick 间隔 < 50ms · 持续 30 个加速 tick → 确认 |
| 6 | `AntiPhaseService` | Phase（穿墙） | 两次位置间存在固体方块 · 射线追踪验证 · 排除合法穿透 |
| 7 | `AntiBlinkService` | Blink（闪烁） | 断线 → 重连 < 5 秒 · 受伤后 < 1 秒断线 |
| 8 | `AntiScaffoldService` | Scaffold（自动搭路） | 脚下方块快速连续放置 · 悬空搭路模式 |
| 9 | `AntiSpiderService` | Spider（爬墙） | 无爬墙方块贴墙垂直上升 · 连续贴墙移动 |
| 10 | `AntiStepService` | Step（自动跨步） | 非跳跃 ΔY > 0.9 单 tick · 无跳跃粒子/音效 |
| 11 | `AntiNoSlowService` | NoSlow（无减速） | 使用物品时移速 > 正常值 · 各物品类型独立阈值 |
| 12 | `AntiPacketFlyService` | PacketFly（数据包飞行） | 连续悬浮不落地 · 上下快速震荡模式 |
| 13 | `AntiAirJumpService` | AirJump（空中跳跃） | 离地 > 1 方块时发出跳跃包 · 连续空中跳跃 |
| 14 | `AntiLongJumpService` | LongJump（远跳） | 单次跳跃水平距离 > 8 方块 · 水平速度衰减曲线异常 |
| 15 | `AntiAntiHungerService` | AntiHunger（免饥饿） | 高活动量零饥饿消耗 · onGround 伪造跳过饥饿 tick |
| 16 | `AntiFastFallService` | FastFall（快速下落） | 持续下落速度 > 5 方块/tick（终端速度 3.92） |
| 17 | `AntiVClipService` | VClip（垂直穿墙） | 单 tick ΔY > 3 方块 · 中间位置存在固体方块 · 排除合法传送 |
| 18 | `AntiElytraFlyService` | ElytraFly（鞘翅操控） | 鞘翅滑翔速度 > 60 方块/秒 · 无烟花持续上升 |
| 19 | `AntiFastLadderService` | FastLadder（快速爬梯，NCP） | 攀爬状态单 tick 上升超速 |
| 20 | `AntiNoWebService` | NoWeb（蜘蛛网减速绕过，NCP） | 蜘蛛网内水平位移超速 |
| 21 | `AntiGroundSpoofService` | GroundSpoof（伪造地面，Grim） | onGround=true 却持续下落的伪造地面状态 |

### 世界类反作弊（`security:anticheat` · `com.aluer.anticheat.world`，14 模块）

| # | 模块类名 | 对抗的外挂 | 检测原理 |
|---|---------|----------|---------|
| 1 | `AntiNukerService` | Nuker（炸图） | 短时间内破坏方块 > 25 个 · 同 tick 破坏多个不相邻方块 |
| 2 | `AntiAutoMineService` | AutoMine（自动挖矿） | 挖掘间隔方差 < 0.05 秒 · 连续精准切换目标 · 无交互挖掘 |
| 3 | `AntiSpeedMineService` | SpeedMine（加速挖掘） | 黑曜石破坏 < 1 秒 · 石头破坏 < 0.1 秒 · 无视线挖掘 |
| 4 | `AntiFastBreakService` | FastBreak（快速破坏） | 方块破坏时间 < 标准时间 × 0.5 · 附魔/状态效果调整 |
| 5 | `AntiFastUseService` | FastUse（快速使用） | 食物消耗 < 1.0 秒 · 弓箭拉满 < 0.5 秒 · 药水 < 0.8 秒 |
| 6 | `AntiNoInteractService` | NoInteract（交互绕过） | 持剑打开箱子 · 未潜行 + 持有阻挡物品 + 成功打开容器 |
| 7 | `AntiVeinMinerService` | VeinMiner（连锁挖矿） | 相邻同类型矿石连续快速破坏 · 穿墙矿石挖掘 |
| 8 | `AntiAutoToolService` | AutoTool（自动工具） | 切换最优工具 + 开始挖掘同 tick · 完美工具匹配率 > 90% |
| 9 | `AntiAutoFishService` | AutoFish（自动钓鱼） | 鱼咬钩 < 100ms 收杆 · 连续快速收杆 > 5 次/30 秒 |
| 10 | `AntiChestStealService` | ChestSteal（自动偷箱） | 打开箱子 → 取物 < 200ms · 连续快速取走整组物品 |
| 11 | `AntiXrayDetectionService` | Xray（透视） | 钻石/矿石发现率异常 · 直线挖掘轨迹 · 暗处精准定位矿物 |
| 12 | `AntiBaritoneService` | Baritone（AI 矿透） | 路径平滑度 > 0.95 · 行为重复率异常 · 无视觉反馈挖掘 |
| 13 | `AntiGriefDetectionService` | Grief（破坏） | 贵重方块大量破坏 · TNT 频繁使用 · 纵火模式 |
| 14 | `AntiDupeDetectionService` | Dupe（物品复制） | 堆叠异常 / 高价值暴涨 / 容器复制 / 死亡复制等 |

### 玩家类反作弊（`security:anticheat` · `com.aluer.anticheat.player`，9 模块）

| # | 模块类名 | 对抗的外挂 | 检测原理 |
|---|---------|----------|---------|
| 1 | `AntiFakePlayerService` | FakePlayer（假人） | 无心跳响应 · 无世界交互 · 完美静止或循环巡逻 · 受击无反 |
| 2 | `AntiInventoryManipulationService` | Inventory（背包操控） | 非正常速度背包操作 · 非法槽位移动 · 一键整理异常速度 |
| 3 | `AntiNameSpoofService` | NameSpoof（名称冒充） | 管理员/知名玩家昵称匹配 · Unicode 同形字替换 |
| 4 | `AntiSkinSpoofService` | SkinSpoof（皮肤伪造） | 皮肤模型数据异常 · 皮肤 URL 来源检测 |
| 5 | `AntiAltAccountService` | AltAccount（小号） | 同 IP 多账号在线 · 行为相似度分析 · 登录时间模式关联 |
| 6 | `AntiOfflineModeSpoofService` | OfflineSpoof（离线 UUID） | 正版 UUID 冲突检测 · IP 关联验证 · 离线-正版交叉验证 |
| 7 | `AntiVPNProxyService` | VPN/Proxy（代理） | 已知 VPN IP 库 · 托管 ASN 匹配 |
| 8 | `AntiBotDetectionService` | Bot（机器人） | 命名模式 · 加入速率 · 行为熵值 |
| 9 | `AntiBadPacketsService` | BadPackets（恶意数据包，Grim） | 重复 held item slot / 未睡觉却发送起床 / pitch 越界 / 连续移动包无位置更新 / 重复 sprint 状态 |

### 服务器漏洞防护（`security:protection` · `com.aluer.server`，6 模块）

| # | 模块类名 | 防护对象 |
|---|---------|---------|
| 1 | `AntiSignExploitService` | 告示牌 NBT 漏洞（超长 JSON / 无效组件 / NBT 炸弹） |
| 2 | `AntiBookBanService` | 书与笔封禁漏洞（超大页码 / 超深 JSON 层级） |
| 3 | `AntiResourcePackExploitService` | 资源包漏洞（恶意 URL / 超大文件 / 格式校验） |
| 4 | `AntiTabCompleteCrashService` | Tab 补全崩溃（长文本 / 深度嵌套补全限制） |
| 5 | `CrashExploitProtectionService` | 崩溃漏洞防护（超大包 / NBT 炸弹 / 书与笔攻击） |
| 6 | `LagMachineDetectionService` | 卡服机检测（Observer 链 / TNT 堆 / 红石密度） |

### 纵深防御（`security:defense` · `com.aluer.defense`，58 模块）

`AdvancedMalwareDetectionService`（恶意软件检测）· `AntiStashFinderService`（仓库扫描）· `BackdoorPluginScannerService`（后门插件）· `BackupIntegrityService`（备份完整性）· `BackupSecurityService`（备份安全）· `BotFingerprintDetector`（机器人指纹）· `ChunkLoadRateLimiter`（区块加载限速）· `CommandExecutionGuardService`（命令执行守护）· `ComplianceScannerService`（合规审计）· `ConfigTamperDetectionService`（配置篡改）· `ConnectionHandshakeValidator`（握手验证）· `ContainerSecurityService`（容器安全）· `CrashExploitSignatureDB`（崩溃签名库）· `CSPEnforcementService`（CSP 头强制）· `DatabaseFirewallService`（数据库防火墙）· `DataLossPreventionService`（数据防泄漏）· `DDoSDefenseCoordinator`（DDoS 协调）· `EncryptionService`（加密）· `EndpointDetectionResponseService`（EDR）· `EntityCountEnforcer`（实体数量）· `ExploitSignatureService`（漏洞签名）· `FileIntegrityMonitorService`（文件完整性）· `FileSecurityScannerService`（文件安全扫描：webshell/后门脚本）· `ForensicsCollectorService`（取证收集）· `GeoBlockService`（地理封锁）· `HoneypotService`（蜜罐）· `HostEnforcementService`（主机强制执行）· `HostIntrusionCountermeasureService`（主机入侵对抗）· `IncidentResponseService`（事件响应）· `IntrusionDetectionService`（IDS）· `IntrusionPreventionSystem`（IPS）· `JwtAuthService`（JWT 认证）· `LogAnalysisService`（日志分析）· `LogCorrelationService`（日志关联）· `MemoryProtectionService`（内存保护）· `NBTExploitPrevention`（NBT 漏洞防护）· `OPPrivilegeMonitorService`（OP 权限监控）· `PlayerSessionValidationService`（会话验证）· `PluginVerificationService`（插件校验）· `ProcessInjectionDetectionService`（进程注入检测）· `ProcessSecurityService`（进程安全扫描：挖矿木马/反弹 shell）· `ProtocolStateValidator`（协议状态机）· `RedstoneUpdateLimiter`（红石更新限速）· `SecureFileDeletionService`（安全删除）· `SecurityAutomationScheduler`（安全自动化）· `SecurityBaselineHardeningService`（安全基线）· `SecurityOrchestrationService`（安全编排）· `SessionManagementService`（会话管理）· `SIEMService`（SIEM）· `SSRFProtectionService`（SSRF 防护）· `ThreatHuntingService`（威胁狩猎）· `ThreatIntelligenceService`（威胁情报）· `TokenBucketRateLimiter`（令牌桶限速）· `TrafficShapingService`（流量整形）· `WafRequestFilter`（WAF 过滤器）· `WebApplicationFirewall`（WAF）· `XXEProtectionService`（XXE 防护）· `ZeroTrustArchitectureService`（零信任）

### 网络安全（`security:network` · `com.aluer.network` 与 `security:defense` 迁入类，28 模块）

`APIRateLimitService`（API 限速）· `ARPSpoofDetectionService`（ARP 欺骗）· `BruteForceProtectionService`（暴力破解）· `CloudflareIntegrationService`（Cloudflare 集成）· `ConnectionThrottleService`（连接限速）· `DDoSProtectionService`（DDoS 防护）· `DistributedAttackMitigationService`（分布式攻击缓解）· `DNSSecurityService`（DNS 安全）· `DNSTunnelDetectionService`（DNS 隧道）· `FirewallService`（防火墙）· `FlowAnalyzerService`（流量分析）· `GeoIPService`（GeoIP）· `IPReputationService`（IP 信誉）· `LoadBalancerService`（负载均衡）· `MinecraftProtocolSecurityService`（MC 协议安全）· `NetworkMonitorService`（网络监控）· `NetworkSegmentationService`（网络分段）· `NetworkSnifferService`（网络嗅探）· `NetworkThreatFusionService`（网络威胁融合）· `PacketFloodProtectionService`（数据包洪水）· `PacketInspectionService`（数据包检测）· `PortScanDetectionService`（端口扫描）· `ProtocolAnalysisService`（协议分析）· `RateLimitService`（速率限制）· `ReverseShellDetectionService`（反弹 Shell）· `SSLMonitorService`（SSL 监控）· `SSLTLSCertificateService`（SSL/TLS 证书）· `TrafficAnalysisService`（流量分析）

### 聊天与社交安全（`security:protection` · `com.aluer.chat`，6 模块）

| # | 模块类名 | 防护对象 |
|---|---------|---------|
| 1 | `ChatFloodProtectionService` | 聊天洪水（10 秒内 5 条消息触发） |
| 2 | `AntiAdvertisementService` | IP/域名/群号正则匹配 |
| 3 | `AntiPhishingLinkService` | 钓鱼链接/短链接/可疑域名 |
| 4 | `AntiCommandAbuseService` | 敏感命令监控 + 命令注入检测 |
| 5 | `PlayerPrivacyService` | IP 脱敏/坐标隐藏/日志匿名化 |
| 6 | `ChatFilterService` | 聊天内容过滤 |

### ML 与 AI 行为分析引擎

| # | 类/组件 | 所属模块 | 技术方法 |
|---|---------|---------|---------|
| 1 | `BehavioralProfilingEngine` | `intelligence:ml` | 5 维特征向量 · Shannon 熵 · Z-score 基线 · 6 类玩家画像 |
| 2 | `ThreatScoreAggregator` | `intelligence:ml` | 指数衰减加权 · 4 级威胁上报 · Top-N 威胁排名 |
| 3 | `MovementPatternAnalyzer` | `intelligence:ml` | 100 tick 滑动窗口 · FFT 频谱分析 · 旋转平滑度 · 宏匹配 |
| 4 | `CombatPatternRecognizer` | `intelligence:ml` | CPS 变异系数 · 多目标熵 · 扫视分析 · 超距攻击比 |
| 5 | `AnomalyDetector` | `intelligence:ai` | 隔离森林（Isolation Forest）异常检测 |
| 6 | `TimeSeriesPredictor` | `intelligence:ai` | TPS/CPU/Memory 时间序列预测 · 60 分钟预测视野 |
| 7 | `AIStrategyEngine` / `AdaptiveThreshold` / `AttackDetector` | `intelligence:ai` | AI 策略、自适应阈值与攻击模式检测 |
| 8 | `AIAutonomousService` / `AluerSovereignEngine` | `operations:console`（`com.aluer.ai` 包） | AI 自治防御服务与主权决策引擎，经 `HookAiPort` 调用 `autonomy.plan` Hook |
| 9 | `AluerKernelEngine` / `AluerKernelTaskBus` / `AluerSelfHealingOrchestrator` | `intelligence:kernel` | 信号融合、任务总线与自愈编排 |
| 10 | ACP Hooks（`HookService` / `HookDefinition` / `HookPromptRenderer`） | `intelligence:hooks` + `engine-server` | 将告警分析、健康报告、自治决策、自由问答映射为 `alert.analyze` / `health.report` / `autonomy.plan` / `alert.autoAction` / `custom.ask` / `diagnostics.test` Hook，经 ACP Agent 执行 |
| 11 | `AcpEngineService` + `agent-acp` | `engine-server` + `agent-acp` | 按 Environment Profile 启停本机 ACP Agent（`claude-code-acp` / `codex-acp` / 自定义），stdio JSON-RPC 2.0 会话与权限/路径沙箱 |
| 12 | `EnvironmentLoadService` 等 | `env-manager` | Profile 管理、`.env` 解析与注入、密钥脱敏、工作区上下文、Minecraft 环境快照与就绪检查 |

---

## 开源反作弊融合

项目采用 **GPL-3.0** 许可证（见根目录 `LICENSE`），与 [GrimAC](https://github.com/GrimAnticheat/Grim)、[NoCheatPlus](https://github.com/NoCheatPlus/NoCheatPlus) 等 GPL 开源反作弊许可证兼容，因此可直接合并其检测算法。

**已合并的检测算法：**

| 来源 | Check | Aluer 服务 |
|------|-------|-----------|
| GrimAC | BadPacketsA/C/D/E/F（held item slot / leave bed / pitch 越界 / 移动包无位置更新 / 重复 sprint） | `AntiBadPacketsService` |
| GrimAC | AimModulo360（原始 yaw 环绕） | `AntiAimService.checkModulo360` |
| GrimAC | GroundSpoof（onGround=true 却持续下落） | `AntiGroundSpoofService` |
| NoCheatPlus | fight/NoSwing（挥臂标志 + VL） | `AntiNoSwingService` |
| NoCheatPlus | fight/GodMode（受击后生命不降） | `AntiGodModeService` |
| NoCheatPlus | fight/FastHeal（回血间隔过短） | `AntiFastHealService` |
| NoCheatPlus | FastLadder（爬梯超速） | `AntiFastLadderService` |
| NoCheatPlus | NoWeb（蜘蛛网内位移超速） | `AntiNoWebService` |

**移动模拟引擎移植（进行中）：** 为支持 Reach / Timer / Velocity 等预测式检测，已启动 Grim 移动模拟引擎移植，保留 `ac.grim.grimac` 原始包名以便同步上游。当前已完成 **Phase 1**（引入 PacketEvents 2.7.0 依赖 + `utils/math` 基础库 8 个文件），完整移植约 8 万行，按依赖图逐层推进。

详见 [`docs/开源反作弊融合.md`](docs/开源反作弊融合.md)。

---

## 多平台多版本支持

通过 `com.aluer.platform` 平台抽象层，同一 Agent 插件可运行于全部 Bukkit 系平台，覆盖 **Minecraft 1.12.2 至今**。

| 平台族 | 平台 | 说明 |
|--------|------|------|
| Bukkit 系 | Vanilla(CraftBukkit) / Spigot / Paper / Purpur / Pufferfish / Folia / Leaves / Leaf / Glowstone | 直接运行（`plugin.yml`，`api-version: '1.12'` + `folia-supported: true`） |
| 代理端 | BungeeCord / Waterfall / Velocity | 需独立适配器（引擎已具备类型识别能力） |
| 模组加载器 | Fabric / Forge / NeoForge | 原生 Agent Mod（`agent-fabric` / `agent-forge` / `agent-neoforge`，当前构建目标 MC 1.21.1）；其他版本降级 RCON 托管 |
| 其他 | Sponge | 需独立适配器 |

**核心类型：**
- `MinecraftVersion`：解析、比较版本号（1.12.2 → 1.21.x），支持 `isAtLeast` / `isSupported`。
- `PlatformType`：平台类型枚举（Bukkit 系 / 代理端 / 模组加载器）。
- `PlatformDetector`：运行时反射探测平台与版本。
- `BukkitCompat`：跨版本反射兼容层，收敛所有"版本敏感"调用（`getPing` / `kick` / `broadcast` / `getTps`）。

**进程定位器：** `MinecraftProcessDetector` 使用 `ProcessHandle` API 检测 Minecraft 服务器进程，支持按已知核心名（paper/spigot/purpur/folia/forge/fabric 等）自动识别，无需硬编码；`ServerDirectoryResolver` 自动寻找服务端真实工作目录与日志路径。

详见 [`docs/插件系统与多平台支持.md`](docs/插件系统与多平台支持.md)。

---

## 插件系统

插件系统允许第三方开发者以独立 JAR 扩展 ServerGuard 引擎能力，无需修改引擎源码。

**核心类型（`com.aluer.pluginsystem`）：** `ServerGuardPlugin`（生命周期接口）· `Plugin`（元数据注解）· `PluginDescriptor`（描述符）· `PluginManager`（发现/加载/启用/停用）· `PluginContext`（插件上下文）· `PluginClassLoader`（隔离类加载器）· `PluginSystemService`（Spring 集成）。

插件实现 `ServerGuardPlugin` 接口并用 `@Plugin` 注解声明元数据，打包后放入 `serverguard/plugins/` 目录即可自动加载：

```java
@Plugin(name = "my-guard", version = "1.0.0", author = "example",
        description = "示例安全模块", depends = {})
public class MyGuardPlugin implements ServerGuardPlugin {
    private PluginContext context;

    @Override
    public void onLoad(PluginContext context) {
        this.context = context;
        context.registerCommand("myguard-scan", "扫描示例", args -> "scan complete");
    }
    // onEnable / onDisable ...
}
```

```yaml
serverguard:
  plugin:
    enabled: true
    directory: ${SERVERGUARD_PLUGIN_DIR:serverguard/plugins}
```

---

## Agent 插件自动注入

Agent 插件现由独立 Gradle 模块 `:agent-plugin` 构建为标准的 Bukkit/Paper 插件 JAR `serverguard-agent.jar`（Kotlin 重写，协议 v2，8 个事件监听器、7 个游戏内命令、`BukkitCommandBridge` 与 `AgentClient`），不再从引擎 fat jar 反射抽类重新打包。

`operations:deploy` 模块中的 `AgentDeployService` 在引擎启动时及周期检查中直接复制独立 `serverguard-agent.jar` 到 Minecraft 服务端 `workingDir/plugins/`，计算并校验 SHA-256、写出 `<jar>.sha256` 边车文件、从 `plugin.yml` 提取版本/主类；目标文件哈希与源 JAR 一致时跳过复制，写入时先写临时文件再原子替换。

```yaml
serverguard:
  minecraft:
    working-dir: /opt/minecraft
    auto-inject: true
    agent-jar-name: serverguard-agent.jar
    # 与插件 config.yml 的 token 保持一致；留空不校验
    agent-token: ${SERVERGUARD_AGENT_TOKEN:}
    # 待部署的独立 Agent JAR 路径；留空按自动查找顺序
    agent-jar-path: ${SERVERGUARD_AGENT_JAR_PATH:}
```

源 JAR 查找顺序：`serverguard.minecraft.agent-jar-path`（配置后仅使用该路径）→ 系统属性 `serverguard.agent.jar` → 环境变量 `SERVERGUARD_AGENT_JAR_PATH` → 引擎 JAR 同级目录 `serverguard-agent.jar` → 当前工作目录与 `agent-plugin/build/libs/serverguard-agent.jar`。

---

## ACP Hooks 与 ACP Agent

引擎已彻底移除原内置模型 API 调用及其相关配置、环境变量、测试接口与命令。智能分析统一由 **ACP（Agent Client Protocol）Hooks** 完成：

- **触发点（HookPoint）**：`alert.analyze`（告警分析）、`health.report`（健康报告）、`autonomy.plan`（自治决策）、`alert.autoAction`（自动处置建议）、`custom.ask`（自由问答）、`diagnostics.test`（诊断测试）。
- **配置项**：`serverguard.ai.hooks.*`，包含 `enabled`、`auto-analyze-alerts`、`analysis-interval-seconds`、`auto-execute.*`；自治配置 `serverguard.security.autonomy.ai-hook-dominant` 控制 Hook 结果在自治决策中的主导地位。
- **Hook 管理 REST**：`GET/POST /api/hooks`、`GET/PUT/DELETE /api/hooks/{id}`、`POST /api/hooks/{id}/test`、`GET /api/hooks/history?limit=50`。
- **ACP Agent 管理**：ACP Agent 由 Environment Profile 的 `acpAgents` 配置，并通过 `AcpEngineService` 启动/停止。支持 `claude-code-acp`、`codex-acp` 或自定义命令；权限模式为 `READ_ONLY`（默认）、`WORKSPACE_WRITE`、`FULL_ACCESS`；文件系统回调受 `PathSandbox` 工作区约束，Profile/返回结果经 `SecretRedactor` 脱敏。
- **ACP REST**：`GET/POST/DELETE /api/acp/profiles`、`GET /api/acp/profiles/{id}`、`GET /api/acp/agents`、`GET /api/acp/agents/{agentId}`、`POST /api/acp/profiles/{profileId}/agents/{agentId}/start`、`POST /api/acp/agents/{agentId}/stop`、`POST /api/acp/agents/{agentId}/prompt`。
- 未配置 Hook 或 ACP Agent 不可用时返回 null，系统继续走确定性规则 / ML / 内核护栏路径。

完整说明见 [`docs/ACP.md`](docs/ACP.md) 与 [`docs/ENV.md`](docs/ENV.md)。

---

## Environment Manager

`env-manager` 模块提供统一的环境载入能力，并由引擎与 Web/桌面客户端共享同一份 Profile 模型：

- **Profile 存储**：用户级 `<Aluer所在目录>/data/envs/<id>.yaml`（启动时自动从旧 `~/.aluer/envs` 迁移）、项目级 `<projectDir>/.aluer/env.yaml`；支持 JSON/YAML 编辑，原子写与 0600 权限，导出自动脱敏。
- **环境变量**：`DotenvParser` 解析 `.env`（注释、引号、转义、`${VAR}` 展开），优先级为「进程环境 < Profile 指定 dotenv 文件（按顺序）< Profile 内联 vars」。
- **密钥脱敏**：`SecretRedactor` 覆盖 camelCase/snake_case/kebab-case 敏感键与文本/JSON/YAML 中的令牌，Profile 与接口返回不回显明文密钥。
- **工作区与 Minecraft 快照**：校验工作区目录与规则文件（`CLAUDE.md`、`AGENTS.md`），只读扫描 Minecraft 目录生成服务端 JAR、plugins、世界、日志、Agent JAR SHA-256 与 RCON 配置快照。
- **就绪检查**：`EnvironmentLoadService` 编排结构校验、变量解析、工作区上下文、Minecraft 快照与 engine / minecraft-server / agent / acp-agent / workspace / hook 六项检查。

详见 [`docs/ENV.md`](docs/ENV.md)。

---

## Material 3 控制台与桌面客户端

- **Web 控制台**（`web-console/`）：Vite 6 + React 19 + Material 3 设计语言，构建产物输出到 `engine-server/src/main/resources/static`，随引擎同源托管。开发模式使用 `npm run dev`，监听 `0.0.0.0:4173` 并将 `/api` 代理到 `http://localhost:8080`。页面包括总览（SSE 实时流）、Agents、ACP、Hooks、环境、模块、网络、审计、设置；支持配置引擎地址与 API 令牌、深色/浅色主题与刷新间隔。
- **GUI（已合并入 Aluer 本体 JAR）**：Compose Multiplatform 1.13.0 + Material 3，侧边栏与向导使用 `logo.png` 徽标；页面包括总览、服务器、Agents、ACP、Hooks、环境、模块、网络、审计、日志、设置。入口为标准 Spring Boot 主类 `com.aluer.ServerGuardApplication`，由 `AluerStartupProfiles` 映射 `desktop`/`cli`/`server`/`dev` Profile（旧 `--headless`/`--gui`/`--cli` 参数继续兼容）。所有本地数据收归 `<Aluer所在目录>/data`（配置/状态/日志/缓存/环境 Profile/托管 Java/npm 缓存/报告/插件）与 `<Aluer所在目录>/server/<实例ID>`（Paper 实例），启动时自动迁移旧 `~/.aluer` 与旧默认服务端目录。**服务器管理页**支持多实例 Paper 1.17+（Fill v3 全版本/预发布开关/任意 build，自动下载托管 Temurin Java 到 `data/java`）、启动/重启/停止、实时控制台、服务器身份广播与玩家原生控制（kick/ban/pardon/op/deop/whitelist/list 等）。**全量设置中心**可配置全部 `serverguard.*`/`aluer.*` 配置并持久化到 `data/config/aluer.yml`（密钥脱敏、需重启项提示）。**ACP 一键连接**检测本机 Claude Code / Codex，缺失适配器时用 `npx -y @zed-industries/claude-code-acp` / `@zed-industries/codex-acp` 自动启动（缓存于 `data/npm-cache`）。旧单实例 `/api/setup/*` 接口保持兼容。详见 `docs/DESKTOP_CLIENT.md`、`docs/SELF_HOSTED_SETUP.md`、`docs/SERVER_MANAGEMENT.md`、`docs/CONFIGURATION.md`、`docs/LOGGING.md`。
- **旧前端与静态资源**：`frontend/` 与旧 Nebula Console 静态资源已被 `web-console/` 取代，不参与当前构建；Vite 构建会清空 `engine-server/src/main/resources/static` 避免旧产物残留。

---

## 外挂对抗覆盖矩阵

Aluer ServerUtility 实现对主流 Minecraft 外挂客户端全类型 hack 模块的检测覆盖。

| 类别 | 常见外挂模块 | Aluer 对抗模块数 |
|------|-------------|----------------|
| **Combat（战斗）** | KillAura · AimAssist · AutoCrystal · Criticals · Surround · AutoTrap · AutoArmor · AutoTotem · BowAimbot · Hitboxes · Velocity · Anchor · PistonAura 等 | 20 |
| **Movement（移动）** | Fly · Speed · Jesus · NoFall · Timer · Phase · Blink · Scaffold · Spider · Step · NoSlow · PacketFly · AirJump · LongJump · ElytraFly · VClip 等 | 21 |
| **World（世界）** | Nuker · SpeedMine · VeinMiner · Xray · Grief · AutoMine · AutoFish · FastBreak · Baritone 等 | 14 |
| **Player（玩家）** | FakePlayer · InventoryTweaks · NameSpoof · AltAccount · BadPackets · Bot 等 | 9 |
| **总计** | **110+ 种外挂** | **64** |

---

## 部署指南

### Agent Plugin 模式部署（推荐）

生产环境首选。Agent 插件植入 Minecraft 服务器进程内部，局域网/同机延迟极低；协议 v2 通过 `ws://<引擎地址>:8080/agent/v2?agentId=<id>` 与引擎双向通信。

**系统要求：**
- Java 21（引擎运行）；Minecraft 服务端按 PaperMC 要求
- Bukkit 系服务器（Spigot / Paper / Purpur / Folia / Leaves / Leaf），Minecraft 1.12.2+
- ServerGuard 引擎与服务器可网络互通（同机 localhost 最优）
- 独立 Agent 插件 `serverguard-agent.jar`

**步骤 1：启动 ServerGuard 引擎**

```bash
java -jar serverguard.jar
# 引擎日志会输出：
# Agent WebSocket endpoint: ws://0.0.0.0:8080/agent/v2
```

建议同时配置环境变量（或 `application.yml`）：

```bash
export SERVERGUARD_API_TOKEN="your-strong-api-token"     # 保护 /api/**
export SERVERGUARD_AGENT_TOKEN="your-strong-agent-token" # 与插件 config.yml 的 token 一致
```

**步骤 2：安装 Agent 插件**（引擎可自动注入，或手动安装）

```bash
# 方式 A：自动注入（推荐）—— 配置 working-dir 与 agent-jar-path 后引擎自动复制独立 JAR
# 方式 B：手动复制独立插件 JAR 到 plugins 目录
cp serverguard-agent.jar /opt/minecraft/plugins/serverguard-agent.jar

# 创建 Agent 配置目录和文件
mkdir -p /opt/minecraft/plugins/AluerServerGuard
cat > /opt/minecraft/plugins/AluerServerGuard/config.yml << 'EOF'
# Aluer Agent 配置文件（协议 v2）
# Agent 通过 /agent/v2 连接外部 ServerGuard 引擎；agentId 由插件自动追加
server-url: ws://localhost:8080/agent/v2
# 与引擎 serverguard.minecraft.agent-token / SERVERGUARD_AGENT_TOKEN 一致
token: ""
# 留空首次启用自动生成 UUID 并写回
agent-id: ""
# 是否在服务器控制台回显发往引擎的消息摘要（默认开启）
log-outbound: true
heartbeat-seconds: 15
reconnect-min-seconds: 5
reconnect-max-seconds: 60
queue-capacity: 500
EOF
```

**步骤 3：启动 Minecraft 服务器**

```bash
cd /opt/minecraft
java -Xms4G -Xmx4G -jar paper-1.21.1.jar nogui

# Agent 启动日志示例：
# [AluerServerGuard] Aluer ServerUtility Agent v5.2.0（协议 v2）
# [AluerServerGuard] 轻量数据采集前端 — 连接外部 ServerGuard 引擎
# [AluerServerGuard] 已生成新的 agent-id 并写回 config.yml: ...
```

**步骤 4：验证连接**

- 在 Minecraft 游戏内执行 `/aluer status`，应显示 Agent 已连接、当前 TPS、在线人数；
- 引擎侧调用 `GET /api/agents`（配置 API 令牌时携带 `Authorization: Bearer <token>`），查看 `connected`、`connectedIds` 与 `items`；
- 在 Web/桌面控制台“Agents”页查看连接状态与事件轨迹。

### External 外部模式部署

适用于不想安装插件的场景。通过 RCON 和日志解析进行外部监控。引擎仍可通过 `SERVERGUARD_API_TOKEN` 保护管理接口。

**步骤 1：配置 Minecraft RCON**

编辑 `server.properties`：
```properties
enable-rcon=true
rcon.port=25575
rcon.password=YOUR_STRONG_PASSWORD
```

**步骤 2：配置 ServerGuard**

创建 `application.yml`：
```yaml
serverguard:
  mode: external
  minecraft:
    process-name: ""          # 留空则自动识别
    working-dir: ""           # 留空则自动寻找
    rcon:
      enabled: true
      host: localhost
      port: 25575
      password: YOUR_STRONG_PASSWORD
```

**步骤 3：启动 ServerGuard**
```bash
java -jar serverguard.jar
```

### 模式对比

| 特性 | Agent Plugin 模式 | External 外部模式 |
|------|------------------|-------------------|
| 通信方式 | 协议 v2 WebSocket 双向实时（`/agent/v2`） | RCON + 日志解析 |
| 延迟 | < 1ms（同机） | RCON 50-200ms |
| 事件吞吐 | 高吞吐事件上报（受网络与引擎处理能力影响） | 依赖日志写入速度 |
| 数据精度 | Bukkit 事件级（精确到 tick） | 日志文本级（秒级延迟） |
| Minecraft 侵入性 | 需安装独立插件 `serverguard-agent.jar`（几十 MB） | 零侵入（仅需 RCON 端口） |
| 即时拦截能力 | 是（event.setCancelled） | 否（告警后执行） |
| 反作弊精度 | 最高（原始事件数据） | 较低（日志文本匹配） |
| 模块覆盖 | 全部 170+ 模块 | 外部监控模块（约 40 模块） |
| 推荐场景 | **生产服务器（首选）** | 评测 / 临时监控 / 测试 |

### Docker / Kubernetes 部署

项目内置容器化部署支持（`Dockerfile` · `.dockerignore` · `docker-compose.yml` · `k8s/`）。镜像多阶段构建为 `node:20-alpine`（构建 `web-console/`）→ `gradle:8.14.3-jdk21`（`gradle :engine-server:bootJar :agent-plugin:jar`）→ `eclipse-temurin:21-jre`：

```bash
# 构建镜像
docker build -t aluer/serverguard:5.2.0 .

# Docker Compose 一键编排（引擎 + Paper 服务端，External 模式；已含 SERVERGUARD_API_TOKEN / SERVERGUARD_AGENT_TOKEN 示例）
docker compose up -d --build

# Kubernetes 部署（External 模式）
kubectl create namespace aluer
kubectl apply -f k8s/
```

> **容器化能力边界**：引擎内置的进程扫描 / 网络嗅探 / ARP 检测等主机级模块在容器内受限（只能看到容器自身）；External 模式（RCON 远程监控 + 网络层防护）与 Agent 模式（协议 v2 WebSocket 通信）可完整容器化，Agent 自动注入需共享卷并提供 `serverguard-agent.jar`；ACP Agent 需在镜像内安装对应 CLI 或使用自定义命令。容器内配置 `SERVERGUARD_API_TOKEN` 后，`/api/**`（包括健康检查端点）均需令牌，K8s 探针需配置对应请求头。详见 [`docs/Docker_K8S部署.md`](docs/Docker_K8S部署.md)。

---

## 配置参考

### 核心配置（serverguard.*）

```yaml
serverguard:
  # 运行模式：plugin（Paper 插件 Agent 模式）或 external（传统外部监控）
  mode: ${SERVERGUARD_MODE:external}

  # 插件系统
  plugin:
    enabled: true
    directory: ${SERVERGUARD_PLUGIN_DIR:serverguard/plugins}

  minecraft:
    service-name: minecraft           # 系统服务名（用于 systemd 管理）
    process-name: ""                  # 留空则按已知核心名自动识别
    jar-file: ""                      # 服务端 JAR 文件名
    working-dir: ${SERVERGUARD_WORKING_DIR:}  # 留空则自动寻找
    auto-inject: true                 # 启动时自动注入独立 Agent 插件 JAR
    agent-jar-name: serverguard-agent.jar
    agent-token: ${SERVERGUARD_AGENT_TOKEN:}      # 协议 v2 握手认证令牌；空则不校验
    agent-jar-path: ${SERVERGUARD_AGENT_JAR_PATH:} # 待部署的 serverguard-agent.jar 路径
    java-opts: -Xms4G -Xmx4G          # JVM 启动参数
    check-interval-seconds: 5         # 进程保活检查间隔（秒）
    rcon:
      enabled: true
      host: localhost
      port: 25575
      password: ${RCON_PASSWORD:}

  monitor:
    tps-threshold: 15
    cpu-threshold: 80.0
    memory-threshold: 85.0
    connection-threshold: 50
    log-watch-lines: 100
    log-path: ${SERVERGUARD_LOG_PATH:}  # 留空则自动推导

  dashboard:
    enabled: true
    api-token: ${SERVERGUARD_API_TOKEN:}   # 配置后 /api/** 需 Bearer / X-Aluer-Token / ?token=
    refresh-interval-seconds: 6
    ssh-gateway:
      enabled: true
      session-timeout-minutes: 30
      max-sessions: 6
```

### AI 配置（serverguard.ai.*）

```yaml
  ai:
    enabled: true
    use-isolation-forest: true        # 隔离森林异常检测
    use-prediction: true              # 时间序列预测
    sliding-window-size: 100
    anomaly-threshold: 0.7
    prediction-horizon-minutes: 60
    hooks:                            # ACP Hooks：替代原内置大模型调用
      enabled: true
      auto-analyze-alerts: true
      analysis-interval-seconds: 45
      auto-execute:
        enabled: true
        ban-ip: true
        kill-entity: true
        clear-lag: true
        set-spawn-rate: true
        kick-player: true
        whitelist: true
        min-confidence: 88            # 自动执行所需最低置信度（%）
```

> 智能分析不再读取任何模型 API 密钥配置。Hook 定义（触发点、绑定 ACP Agent、提示模板、策略）通过 `/api/hooks` 或控制台“Hooks”页面管理；ACP Agent 通过 Environment Profile 配置并由 `/api/acp/*` 启停与调用。

### 安全策略配置（serverguard.security.*）

```yaml
  security:
    enabled: true
    auto-ban-vpn: true
    check-on-login: true
    max-connections-per-ip: 3
    block-common-exploits: true
    log-all-commands: true
    anti-intrusion:
      enabled: true
      monitor-commands: true
      monitor-processes: true
      monitor-files: true
      monitor-plugins: true
      monitor-systemd: true
      monitor-rcon: true
      file-integrity:
        enabled: true
        max-depth: 5
    host-enforcement:
      enabled: true
      dry-run: true                   # 仅记录不执行
    cloud-edge:
      enabled: false
      dry-run: true
      provider: cloudflare
    orchestration:
      enabled: true
    autonomy:
      enabled: true
      ai-hook-dominant: true          # ACP Hook 结果在自治决策中占主导
      loop-interval-seconds: 45
      min-risk-score-for-action: 70
      critical-risk-score: 90
      workflow-cooldown-seconds: 180
      max-actions-per-hour: 12
      require-second-signal-for-containment: true
    shield:
      enabled: true
      auto-mode: true
    self-healing:
      enabled: true
      dry-run: true
      tps-emergency-threshold: 12
      cpu-emergency-threshold: 92.0
      memory-emergency-threshold: 95.0
    kernel:
      enabled: true
      pulse-interval-seconds: 30
    task-bus:
      enabled: true
      auto-dispatch: true
    super-evolution:
      # 反作弊 / 网络 / 主机 / 聊天 等 70+ 个模块开关
      anti-kill-aura: true
      anti-speed: true
      # ...（完整清单见 application.yml）
```

完整配置文件参考见 `engine-server/src/main/resources/application.yml`，包含完整配置及中文注释。

---

## 游戏内命令参考

Agent Plugin 模式（`serverguard-agent.jar`）注册以下 7 个游戏内命令：

| 命令 | 权限 | 说明 |
|------|------|------|
| `/aluer` | `aluer.admin` | 主命令；`/aluer status` 查看 Agent 连接/认证状态、TPS 与在线人数；`/aluer scan <玩家名>` 查看玩家位置、IP、Ping、OP、飞行/滑翔状态；`/aluer info` 显示版本、连接状态与 Agent ID；无参数显示帮助 |
| `/aluerstatus` | `aluer.status` | 查看 Agent 连接状态、TPS 与在线人数 |
| `/aluerplayers` | `aluer.status` | 列出在线玩家、IP 与延迟 |
| `/aluerblock <player\|ip> <目标> [理由]` | `aluer.admin` | 封禁玩家或 IP（委托 `BukkitCommandBridge`，与引擎下发命令共享主线程调度与审计逻辑） |
| `/aluerunblock <player\|ip> <目标>` | `aluer.admin` | 解除玩家或 IP 封禁 |
| `/aluerscan <玩家>` | `aluer.admin` | 扫描指定在线玩家 |
| `/aluerwhitelist <on\|off\|status>` | `aluer.admin` | 启用 / 关闭 / 查询白名单 |

---

## 构建与测试

### 构建命令

```bash
# 环境：JDK 21；Web 控制台构建需要 Node.js 20 / npm；Gradle 使用仓库自带 Wrapper 8.14.3（阿里云镜像）

# 构建 Web 控制台（产物输出到 engine-server/src/main/resources/static）
cd web-console && npm ci && npm run build && cd ..

# 全量 clean 测试（所有模块；修改代码前后必须执行）
./gradlew clean test --console=plain

# 仅运行全量测试（不清理）
./gradlew test --console=plain

# 仅运行单模块测试
./gradlew :engine-server:test --console=plain

# 打包引擎 fat jar 与独立 Agent 插件 JAR
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain
# 产物：engine-server/build/libs/serverguard.jar
#       agent-plugin/build/libs/serverguard-agent.jar

# 启动 Aluer 本体（GUI + CLI 合一）；无 X11/Wayland 显示环境自动 CLI 并负责首次初始化
java -jar dist/serverguard.jar
java -jar dist/serverguard.jar --headless
GUI=0 java -jar dist/serverguard.jar   # 强制禁用 GUI，由 CLI 初始化向导负责首次安装

# 清理全部构建产物
./gradlew clean --console=plain
```

> 根目录旧 Maven 构建（`pom.xml`、`apache-maven-3.9.6/`、`mvn` 命令）已移除，仅保留 Gradle 多模块构建；完整镜像、模块与命令说明见 [`docs/GRADLE_BUILD.md`](docs/GRADLE_BUILD.md)。

### CI/CD 自动化

项目内置 GitHub Actions 工作流（`.github/workflows/`）：

- **`ci.yml`**：推送到 `main` 或发起 PR 时触发。安装 JDK 21 与 Node.js 20 → 在 `web-console/` 执行 `npm ci && npm run build` → `./gradlew test --console=plain` 跑全量模块测试 → `./gradlew :engine-server:bootJar :agent-plugin:jar` 打包 → 上传各模块测试报告与 `serverguard.jar`、`serverguard-agent.jar` 产物。
- **`release.yml`**：推送 `v*` 标签时触发。构建 Web 控制台、执行 `./gradlew test`，仅打包两个发布产物：`serverguard.jar`（Aluer 本体：GUI + CLI 合一）与 `serverguard-agent.jar`（Agent 插件），并创建 GitHub Release 上传这两个 JAR。

### 一键部署脚本

- **`install.sh`**：一键安装脚本，检查/安装 Java 21、创建 `/opt/serverguard` 与 systemd 服务并启动（`sudo bash install.sh`，需预先上传 `serverguard.jar`）。
- **`start.sh`**：快速启动脚本，`nohup` 后台运行引擎并输出日志。
- **`systemd/`**：预置 `serverguard.service` / `minecraft.service` / `sudoers.serverguard` 单元文件。

### 测试统计与覆盖

| 指标 | 说明 |
|------|------|
| 统一验证命令 | `./gradlew clean test`（以实际输出为准） |
| 测试覆盖模块 | `protocol`、`env-manager`、`agent-acp`、`agent-plugin`、`intelligence:hooks`、`desktop`、`core`、`security:*`、`intelligence:kernel`、`operations:*`、`engine-server` 等 |
| 重点测试域 | Agent 协议 v2 与网关（握手/令牌/错误码）、AgentClient 重连与命令回执、ACP 客户端与路径沙箱、Environment Manager（dotenv/变量解析/脱敏/Profile/环境快照）、ACP Hooks 服务与历史、API Token 过滤器、反作弊与安全模块检测、桌面端参数与设置 |
| 测试框架 | JUnit 5（JUnit Jupiter 5.10.1，`useJUnitPlatform()`） |
| 测试模式 | 纯单元测试，无 Spring 上下文；存量 Java 服务使用无参构造函数 + `new ServerGuardConfig()`，新 Kotlin 模块通过构造参数注入 fakes |
| 测试源文件 | 约 70 个（Java 35 + Kotlin 35），具体用例数随开发演进，不再写死固定用例数 |

> 模块测试分布、各阶段验证结果与详细命令见 [`docs/GRADLE_BUILD.md`](docs/GRADLE_BUILD.md)。

### 测试规范（打靶试验）

项目遵循严格的"打靶试验"测试纪律：

- **双构造函数模式**：每个存量 Java `@Service` 类同时提供无参构造函数（用于测试）和 `@Autowired` 全参构造函数（用于 Spring 注入），确保测试零依赖
- **内部静态结果类**：检测结果统一使用内部静态结果类 + 静态工厂方法（`clean()` / `suspicious()` / `blocked()` / `flagged()`），类型安全
- **生产对齐**：测试数据和阈值与生产环境完全一致，不做简化或 mock
- **全量验证**：修改代码前后必须跑全量 `./gradlew clean test`，任何失败必须立即修复

---

## 技术栈

| 技术 | 版本 | 用途 |
|------|------|------|
| Java | 21 | 运行时与存量 Java 代码（JDK 21 工具链） |
| Kotlin | 2.5.0 | 协议、Environment Manager、ACP 客户端、Hooks、Agent 插件、桌面端与新引擎代码 |
| Gradle | 8.14.3（Wrapper，阿里云镜像） | 多模块构建与依赖管理（根 `pom.xml` 与旧 Maven 已移除） |
| Spring Boot | 3.2.0 | 应用框架（Web · WebSocket · Mail · Shell · Actuator · Configuration Processor） |
| PaperMC API | 1.21.1-R0.1-SNAPSHOT（compileOnly） | Minecraft 服务端集成（编译目标） |
| PacketEvents | 2.7.0（compileOnly） | 数据包级反作弊（运行时由 PacketEvents 插件提供） |
| JetBrains Annotations | 24.0.0（compileOnly） | Grim 引擎代码编译期注解 |
| Spring WebSocket | 3.2.0 | Agent 协议 v2 ↔ ServerGuard 双向通信 |
| Spring Mail | 3.2.0 | 邮件告警通知 |
| Spring Shell | 3.1.3 | CLI 命令行交互 |
| kotlinx.serialization | 1.13.0 | 协议 v2 / ACP / Profile / Agent 配置 JSON 序列化 |
| kotlinx.coroutines | 1.11.0 | 引擎、ACP 客户端、Agent 与桌面端异步 |
| Compose Multiplatform | 1.13.0 | 桌面客户端（Material 3） |
| Apache Commons Math3 | 3.6.1 | 统计分析（DescriptiveStatistics/TTest/FastFourierTransformer） |
| Gson | 2.10.1 | 存量 JSON 序列化/反序列化 |
| SnakeYAML | 2.2 | YAML 配置文件解析 |
| JSch | 0.2.20 | SSH 远程网关 |
| Lombok | 1.18.38（compileOnly） | 代码简化 |
| React | 19.1.0 | Web 控制台前端（`web-console/`，Material 3） |
| Vite | 6.3.5 | Web 控制台构建与开发服务器（端口 4173） |
| ACP Agent | `claude-code-acp` / `codex-acp` / 自定义 | 由 Environment Profile 配置、经 ACP Hooks 调用；不内置模型 API 调用 |
| JUnit Jupiter | 5.10.1 | 单元测试 |

---

## 环境变量参考

| 变量 | 说明 | 默认值 | 必须 |
|------|------|--------|------|
| `SERVERGUARD_MODE` | 运行模式：`plugin` 或 `external` | `external` | 否 |
| `SERVERGUARD_WORKING_DIR` | 服务端工作目录（留空自动寻找） | (空) | 否 |
| `SERVERGUARD_LOG_PATH` | 日志文件路径（留空自动推导） | (空) | 否 |
| `SERVERGUARD_PLUGIN_DIR` | 第三方插件目录 | `serverguard/plugins` | 否 |
| `SERVERGUARD_API_TOKEN` | Web 控制台 / REST API 访问令牌（对应 `serverguard.dashboard.api-token`；留空不校验） | (空) | 生产环境建议 |
| `SERVERGUARD_AGENT_TOKEN` | Agent 协议 v2 握手认证令牌（对应 `serverguard.minecraft.agent-token`；留空不校验） | (空) | 生产环境建议 |
| `SERVERGUARD_AGENT_JAR_PATH` | 待部署的 `serverguard-agent.jar` 路径 | (空) | 否 |
| `RCON_PASSWORD` | Minecraft RCON 密码（External 模式） | (空) | External 模式须 |
| `SERVER_PORT` | ServerGuard Web 服务端口 | `8080` | 否 |
| `ALUER_ALERT_SMTP_USERNAME` | 告警邮件 SMTP 发件用户名 | (空) | 邮件告警须 |
| `ALUER_ALERT_SMTP_PASSWORD` | 告警邮件 SMTP 发件密码 | (空) | 邮件告警须 |
| `ALUER_ALERT_EMAIL_PRIMARY` | 主告警接收邮箱 | (空) | 邮件告警须 |
| `ALUER_ALERT_EMAIL_SECONDARY` | 备用告警接收邮箱 | (空) | 否 |
| `ALUER_CLOUDFLARE_ZONE_ID` | Cloudflare Zone ID（边缘防御） | (空) | Cloudflare 须 |
| `ALUER_CLOUDFLARE_API_KEY` | Cloudflare API Key | (空) | Cloudflare 须 |
| `ALUER_CLOUDFLARE_EMAIL` | Cloudflare 账户邮箱 | (空) | Cloudflare 须 |
| `ALUER_WEBHOOK_DISCORD` | Discord Webhook 通知地址 | (空) | 否 |
| `ALUER_WEBHOOK_SLACK` | Slack Webhook 通知地址 | (空) | 否 |

> 配置 `SERVERGUARD_API_TOKEN` 后，所有 `/api/**` 请求需携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token: <token>`；SSE 使用 `?token=<token>`。原内置模型相关环境变量已移除，不再被引擎读取；ACP Agent 的模型/CLI 凭据由 Environment Profile 与其 `.env` 变量管理，详见 `docs/ENV.md`。

---

## 项目结构

```
Aluer/
├── settings.gradle.kts                        # Gradle 多模块声明（20 个子项目）与阿里云仓库镜像
├── build.gradle.kts                           # 根构建脚本（版本 5.2.0，插件 apply false）
├── gradlew / gradlew.bat / gradle/            # Gradle 8.14.3 Wrapper、libs.versions.toml、阿里云分发镜像
├── LICENSE                                    # GPL-3.0 许可证
├── CLAUDE.md                                  # 开发规范（并行 Agent / 打靶试验 / 零伪代码等）
├── README.md / README_EN.md                   # 中文 / 英文项目说明
├── logo.png                                   # 项目 Logo
├── install.sh / start.sh / systemd/           # 宿主机部署脚本与 systemd 单元
├── Dockerfile                                 # 多阶段构建（web-console → Gradle 打包 → JRE 21）
├── .dockerignore / docker-compose.yml         # 容器构建上下文与 Compose 编排（含 API/Agent 令牌示例）
├── k8s/                                       # Kubernetes 清单（ConfigMap/Secret/PVC/Deployment/Service）
├── .github/workflows/                         # CI 与 Release（仅两个 JAR 产物）
├── docs/
│   ├── ARCHITECTURE.md                        # 架构说明（Gradle 多模块重构后）
│   ├── AGENT_PROTOCOL.md                      # Agent 协议 v2 详细说明
│   ├── ACP.md                                 # ACP 集成与 Hooks 说明
│   ├── ENV.md                                 # Environment Manager 与 Environment Profile 说明
│   ├── GRADLE_BUILD.md                        # Gradle 多模块构建与验证结果
│   ├── DEVELOPER.md / PROJECT_SUMMARY.md / USER_MANUAL.md
│   ├── Docker_K8S部署.md                      # 容器与 Kubernetes 部署指南
│   ├── 开源反作弊融合.md                       # Grim/NCP 融合说明与许可证合规
│   └── 插件系统与多平台支持.md                   # 插件系统与多平台/多版本支持说明
├── protocol/                                  # 协议模型（Kotlin）
│   └── src/main/kotlin/com/aluer/protocol/{agent,acp,env}/
├── env-manager/                               # Environment Manager（Kotlin）
│   └── src/main/kotlin/com/aluer/env/
├── agent-acp/                                 # ACP 客户端运行时（Kotlin）
│   └── src/main/kotlin/com/aluer/acp/
├── core/                                      # 领域模型、平台抽象、ServerGuardConfig、RconClient（无 Spring）
│   └── src/main/java/com/aluer/{config,model,platform,...}/
├── security/
│   ├── anticheat/                             # 反作弊（com.aluer.anticheat.*，含 Grim 数学库移植 ac.grim.grimac.utils.math）
│   ├── network/                               # 网络安全（com.aluer.network.*）
│   ├── defense/                               # 纵深防御与主机安全（com.aluer.defense.*）
│   └── protection/                            # 漏洞/聊天/审计/备份/惩罚/VPN/世界管理（com.aluer.*）
├── intelligence/
│   ├── ai/                                    # 自适应阈值、预测、策略引擎
│   ├── ml/                                    # 行为画像/战斗/移动/威胁评分
│   ├── kernel/                                # Kernel 信号融合/任务总线/自愈编排
│   └── hooks/                                 # ACP Hook 模型、存储、运行历史与 HookAiPort
├── operations/
│   ├── monitor/                               # 进程定位/资源监控/指标/剖析/定时任务
│   ├── notify/                                # 邮件/Webhook/攻击报告/导出
│   ├── console/                               # Mirage Shield/Operations Center/SSH 网关/自治服务
│   ├── cli/                                   # Spring Shell 命令、AITerminal、TestService
│   └── deploy/                                # 插件系统与 AgentDeployService（独立 JAR 复制 + SHA-256）
├── engine-server/                             # Spring Boot 引擎
│   └── src/main/
│       ├── java/com/aluer/                    # ServerGuardApplication、config、service、web 等
│       ├── kotlin/com/aluer/                  # server（Agent v2 网关/Registry）、web（Hook/Acp/Agent 控制器）、
│       │                                     # server/hooks/HookService、server/acp/AcpEngineService
│       └── resources/
│           ├── application.yml                # 默认配置（含 ai.hooks、agent-token、api-token 等）
│           ├── banner.txt / logback.xml
│           └── static/                        # web-console 构建产物（index.html + console-assets/）
├── agent-plugin/                              # 独立 Bukkit/Paper Agent 插件（serverguard-agent.jar，Kotlin）
│   └── src/main/
│       ├── kotlin/com/aluer/agent/plugin/     # AluerPlugin、AluerCommandExecutor、BukkitCommandBridge、
│       │                                     # CommandInputValidator、client/、config/、listener/（8 个监听器）
│       └── resources/                         # plugin.yml、config.yml（协议 v2）
├── desktop/                                   # Compose Multiplatform + Material 3 GUI 库（合并进 serverguard.jar）
│   └── src/main/kotlin/com/aluer/desktop/     # Main、cli、config、embedded、data、state、ui/pages
├── web-console/                               # Material 3 Web 控制台（React 19 + Vite 6，取代旧前端）
│   ├── package.json / vite.config.js          # dev 端口 4173，/api 代理 8080，build 输出到引擎 static
│   ├── scripts/generate-tokens.mjs            # Material 3 设计令牌生成
│   └── src/{api,components,pages,state,styles,utils}/
└── （根目录旧 pom.xml、apache-maven-3.9.6/ 与旧 src/ 单模块布局已移除；
    历史 frontend/ 目录已被 web-console/ 取代，不参与当前构建）
```

---

## 性能特性

| 指标 | Agent Plugin 模式 | External 外部模式 |
|------|------------------|-------------------|
| 通信延迟 | < 1ms（本地 WebSocket） | 50-200ms（RCON 往返） |
| 单 Agent 事件吞吐 | 高吞吐事件上报（受网络与引擎处理能力影响） | — |
| 在线玩家支持 | 100+（单 Agent） | 无直接限制 |
| Agent 内存占用 | 几十 MB（插件部分） | 0 |
| ServerGuard 内存占用 | ~200MB（含 JVM） | ~200MB（含 JVM） |
| Agent CPU 占用 | < 5%（100 人在线） | 0 |
| ServerGuard CPU 占用 | < 10%（中等负载） | < 5%（仅 RCON 轮询） |
| 模块热开关 | 支持（application.yml 即时生效） | 支持 |
| 自动恢复 | 全自动（Kernel 自治 + SelfHealing） | 全自动（RCON 执行） |
| AI 决策延迟 | ~45 秒（ACP Hook 分析周期，`analysis-interval-seconds` 可配；ACP Agent 独立子进程） | ~45 秒 |
| DDoS 防御延迟 | 即时（事件驱动） | 秒级（日志轮询） |

---

## 常见问题

<details>
<summary><b>Q1: Agent 模式和 External 模式如何选择？</b></summary>

生产环境强烈推荐 **Agent Plugin 模式**。只有 Agent 模式能提供：
- 毫秒级即时拦截（`event.setCancelled(true)` 在事件处理中直接阻止作弊行为）
- Bukkit 事件级数据精度（精确到每个 tick 的玩家移动、攻击、物品使用）
- 完整事件上报与受控命令下发（协议 v2 `/agent/v2`）
- 全部 170+ 模块的完整检测能力

External 模式适合不想安装插件的临时评测或已有其他反作弊插件的场景。
</details>

<details>
<summary><b>Q2: ACP Hooks 是必须的吗？不配置有什么影响？</b></summary>

不是必须的。系统已彻底移除内置模型 API 调用及对应配置与环境变量。未配置 Hook 或未启动 ACP Agent 时，系统自动退化为：

- **规则引擎模式**：所有 170+ 模块基于固定阈值检测
- **ML 模式**：隔离森林异常检测 + 时间序列预测 + 香农熵行为画像均无需 ACP Agent
- **自动防御降级**：ACP Hook 返回 null，`AutoExecutor` 不执行依赖 Hook `autoAction` 的自动处置；管理员仍可手动 `/aluerblock` 或通过 Agent 命令接口下发处置

配置 Environment Profile 与 Hook（或使用控制台“ACP”“Hooks”页面）后额外获得：告警深度分析（根因 + 建议措施）、健康报告、自治防御决策生成与自由问答。
</details>

<details>
<summary><b>Q3: 支持哪些 Minecraft 版本和核心类型？</b></summary>

- **完整支持（Agent 模式）**：Bukkit 系全部平台——Vanilla(CraftBukkit) / Spigot / Paper / Purpur / Pufferfish / Folia / Glowstone，Minecraft **1.12.2 至今**全部版本
- **编译目标**：PaperMC 1.21.1（`api-version: '1.12'` + `folia-supported: true` + 反射兼容层实现跨版本）
- **模组加载器（原生 Agent Mod）**：Fabric / Forge / NeoForge（当前产物目标 Minecraft 1.21.1，其他版本可降级 RCON/控制台托管）；**代理端**：Velocity 通过控制台/插件托管（按产品范围不提供 Agent），BungeeCord / Waterfall / Sponge 需独立适配器
- **不支持**：Bedrock 版
</details>

<details>
<summary><b>Q4: 如何验证 Agent 正常工作？</b></summary>

1. 在 Minecraft 游戏内执行 `/aluer status`——应显示 TPS、在线人数、Agent 连接状态；`/aluer info` 显示 Agent ID
2. 查看 ServerGuard 引擎日志——应有握手/连接记录；调用 `GET /api/agents` 应看到对应 Agent 在线且 `connected` 计数正确
3. 查看服务器控制台——Agent 插件启动时应输出协议 v2 启动日志，并回显发往引擎的消息摘要
4. Web 控制台 http://localhost:8080/（“总览”与“Agents”页面）——可看到系统状态与 Agent 事件轨迹
</details>

<details>
<summary><b>Q5: 可以同时运行多个 Agent 吗？</b></summary>

可以。`MinecraftAgentGateway` 支持多 Agent 同时连接（每个服务器一个 Agent）。不同服务器的 Agent 通过不同的 `agentId` 区分；同一 `agentId` 重连时新连接会抢占旧连接。可通过 `GET /api/agents` 查看全部连接，并通过 `POST /api/agents/{id}/command` 定向下发白名单命令。适用于 BungeeCord/Velocity 群组服多子服场景。
</details>

<details>
<summary><b>Q6: 会误封正常玩家吗？怎么办？</b></summary>

分层设计尽量减少误封：

1. **Agent 端即时拦截**：仅拦截极端异常（速度 > 1.2 blocks/tick、攻击距离 > 5.0 blocks），阈值设置为物理不可能值
2. **Server 端分析**：多维度交叉验证后才会生成告警
3. **ACP Hook 自动执行**：Hook 策略默认为 `SUGGEST_ONLY`；仅 `AUTO_APPLY` 且满足置信度/严重级别门槛（如 `min-confidence: 88` / `minConfidenceForAutoApply`）时才自动执行 ban/kick 等动作
4. **Dry Run 模式**：SelfHealing 和 HostEnforcement 默认 `dry-run: true`，仅记录不执行

可在 `application.yml` 中提高 `min-confidence` 阈值、调整 Hook 策略或关闭特定模块的自动执行；误封时可使用 `/aluerunblock` 或监听接口解封。
</details>

<details>
<summary><b>Q7: 性能优化建议？</b></summary>

- 大型服务器（50+ 人）：提高 `check-interval-seconds` 到 10，降低 `ai.hooks.analysis-interval-seconds` 到 120
- 内存受限：关闭部分不需要的 `super-evolution` 模块开关
- External 模式：减小 `log-watch-lines` 降低日志解析开销
- 关闭非必要的 `auto-execute` 子项（如 `whitelist` 在大服务器可能导致误操作）
- ACP Agent 为独立子进程，可通过 Hook 策略的 `timeoutSeconds`/`cooldownSeconds`/`maxConcurrentRuns` 控制调用频率与并发
</details>

<details>
<summary><b>Q8: 如何添加新的反作弊模块？</b></summary>

参见 `docs/DEVELOPER.md`，完整流程包括 7 个步骤：

1. 在 `security/anticheat/src/main/java/com/aluer/anticheat/` 对应子包下创建新 Service 类（遵循双构造函数 + 内部静态结果类模式）
2. 在 `core/src/main/java/com/aluer/model/AlertType.java` 中添加告警类型枚举
3. 在 `ServerGuardConfig.java` 的 `SuperEvolutionConfig` 中添加 `boolean` 开关 + getter/setter
4. 在 `engine-server/src/main/resources/application.yml` 的 `super-evolution` 节中添加配置项
5. 在模块测试目录编写 JUnit 5 测试（模拟真实数据，打靶试验）
6. 运行 `./gradlew clean test --console=plain` 验证全量通过
7. Git commit（中文 commit message）
</details>

<details>
<summary><b>Q9: 如何在 IDE 中调试？</b></summary>

1. 在 IntelliJ IDEA 中先执行一次 Gradle 项目同步（Reload Gradle Project），识别全部子模块
2. 在 `engine-server` 的 `ServerGuardApplication.main()` 中设断点，使用 `.idea/runConfigurations/` 下的 Gradle 运行配置（All Tests / Clean Test / Engine Server 8080 / Desktop Run）启动
3. 或启动 Minecraft 服务器（Agent 插件自动加载），在 `AluerPlugin.onEnable()` 设断点远程调试
4. 测试直接运行 JUnit 5——单元测试无需 Spring 上下文，无需 Paper 环境；`./gradlew :security:anticheat:test --tests "com.aluer.anticheat.combat.AntiAimServiceTest"` 可定向执行
5. 所有 `.idea/` 配置已纳入 Git，IntelliJ IDEA 同步 Gradle 后开箱即用
</details>

<details>
<summary><b>Q10: 如何开发 ServerGuard 第三方插件？</b></summary>

实现 `ServerGuardPlugin` 接口并用 `@Plugin` 注解声明元数据，打包 JAR 放入 `serverguard/plugins/` 目录即可自动加载。详见 [插件系统](#插件系统) 章节与 `docs/插件系统与多平台支持.md`。
</details>

<details>
<summary><b>Q11: 项目技术规范是什么？</b></summary>

详见 `CLAUDE.md`：YOLO 模式（直接执行不等确认）、中文注释（解释 WHY 非 WHAT）、打靶试验（真实 Minecraft 数据）、零伪代码（每行可运行可验证）、频繁提交（中文 commit message）、并行 Agent 开发、IDE 配置同步（每次影响调试/运行的改动同步 `.idea/` 运行配置）。
</details>

<details>
<summary><b>Q12: 如何配置和使用 ACP Hooks / 桌面客户端？</b></summary>

1. 在 Web 控制台“环境”页或 `POST /api/acp/profiles` 创建 Environment Profile，在 `acpAgents` 中配置 `claude-code-acp`、`codex-acp` 或自定义命令及权限模式（`READ_ONLY` / `WORKSPACE_WRITE` / `FULL_ACCESS`）；
2. 在“ACP”页或 `POST /api/acp/profiles/{profileId}/agents/{agentId}/start` 启动 Agent，必要时用 `POST /api/acp/agents/{agentId}/prompt` 验证；
3. 在“Hooks”页或 `POST /api/hooks` 创建 Hook（选择触发点、绑定 Agent、配置提示模板与策略），用 `POST /api/hooks/{id}/test` 测试，`GET /api/hooks/history` 查看运行记录；
4. GUI 与 CLI 合并在 `serverguard.jar` 中：`java -jar dist/serverguard.jar`（或 `./aluer`）由 Spring Profile 决定形态（`desktop`/`cli`/`server`，可用 `--spring.profiles.active=...` 指定）；`desktop` 同时启动 Spring Shell 终端与 GUI。数据与配置位于 `<Aluer所在目录>/data` 与 `server/`，客户端设置保存于 `data/desktop-settings.json`。
</details>

<details>
<summary><b>Q13: 如何保护控制台与 REST API？</b></summary>

- 引擎：设置 `SERVERGUARD_API_TOKEN`（对应 `serverguard.dashboard.api-token`），所有 `/api/**` 需携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token`，SSE 使用 `?token=`；控制台“设置”页、桌面端“设置”页和 K8s 探针需填写/携带相同令牌。
- Agent：设置 `SERVERGUARD_AGENT_TOKEN`（对应 `serverguard.minecraft.agent-token`）并在插件 `plugins/AluerServerGuard/config.yml` 中填写一致的 `token`。
- 两者相互独立，生产环境建议同时配置并结合防火墙/反向代理限制端口暴露。
</details>

---

## 贡献者

| 贡献者 | GitHub | 角色 |
|--------|--------|------|
| Peijun Zhao | [@peijundev](https://github.com/peijundev) | 架构设计、核心开发、全部安全模块实现 |
| Charlotte Yu | [@insudsobs](https://github.com/insudsobs) |项目提出者，最初版本编写者|


---

## 许可证

本项目基于 **GNU General Public License v3.0（GPL-3.0）** 开源。

```
Aluer ServerUtility — AI-powered Minecraft multi-platform Server Protection System
Copyright (C) 2026 Peijun Zhao

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.
```

完整许可证文本见 [LICENSE](LICENSE)。

> 说明：本项目融合了 GrimAC、NoCheatPlus 等 GPL 开源反作弊的检测算法，因此采用 GPL-3.0 许可证以保证许可证兼容。详见 `docs/开源反作弊融合.md`。

<p align="center">
  <br>
  <b>Aluer ServerUtility V5.2.0</b><br>
  <sub>AI-Powered Minecraft Multi-Platform Server Protection</sub><br>
  <sub>保护每一台 Minecraft 服务器</sub>
</p>
