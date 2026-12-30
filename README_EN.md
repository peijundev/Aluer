<p align="center">
  <img src="logo.png" alt="Aluer ServerUtility" width="180">
</p>

<h1 align="center">Aluer ServerUtility V5.2.0</h1>

<p align="center">
  <b>AI-Powered Multi-Platform Minecraft Server Protection System</b><br>
  <sub>170+ Security Modules · Full Hack Coverage · Agent Protocol v2 · ACP Hooks · Multi-Platform Support · Material 3 Console</sub>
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
  <a href="#quick-start">Quick Start</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#security-modules">Security Modules</a> ·
  <a href="#agent-protocol-v2">Agent Protocol v2</a> ·
  <a href="#acp-hooks--acp-agents">ACP Hooks</a> ·
  <a href="#multi-platform-support">Multi-Platform</a> ·
  <a href="#plugin-system">Plugin System</a> ·
  <a href="#deployment">Deployment</a> ·
  <a href="docs/Docker_K8S部署.md">Docker/K8S</a> ·
  <a href="#build--test">Build & Test</a> ·
  <a href="#cheat-coverage-matrix">Cheat Coverage</a> ·
  <a href="#faq">FAQ</a> ·
  <a href="README.md">中文</a>
</p>

---

## Overview

Aluer ServerUtility is a **next-generation intelligent security system** for Minecraft servers. The repository is organized as a **Gradle 8.14.3 multi-module build (20 subprojects)** using **Kotlin 2.5.0 + Java 21**:

- **Engine** (`:engine-server`, Spring Boot 3.2.0): REST API, SSE, Agent WebSocket v2, Spring Shell CLI, ACP Hooks, Environment Manager integration.
- **Minecraft Agent** (`:agent-plugin`, standalone `serverguard-agent.jar`): a Kotlin-rewritten Bukkit/Paper plugin with 8 event listeners, 7 in-game commands, `BukkitCommandBridge`, and `AgentClient` speaking Agent Protocol v2.
- **ACP runtime** (`:agent-acp` + `:env-manager`): launches local ACP Agents (`claude-code-acp`, `codex-acp`, or custom commands) configured by Environment Profiles via stdio JSON-RPC 2.0. Built-in LLM API calls have been removed.
- **Console**: Material 3 **web-console/** (Vite 6 + React 19, built into the engine's static resources) and a **Compose Multiplatform GUI merged into the single `serverguard.jar`** (runs CLI + GUI in the same process).

Through the platform abstraction layer (`com.aluer.platform`), the same Agent plugin runs across the Bukkit family — **Spigot / Paper / Purpur / Pufferfish / Folia / Leaves / Leaf** — covering **Minecraft 1.12.2 through today**.

### Why Aluer ServerUtility?

| Problem | Aluer Solution |
|---------|---------------|
| Cheat clients rampant (KillAura/Speed/Fly/Xray etc.) | Full hack coverage with millisecond-level detection across 64 anti-cheat modules |
| Traditional anti-cheats rely on rigid rules, high false-positive rate | AI + ML dual-layer: ACP Hooks drive a local ACP Agent for semantic analysis, plus Isolation Forest/Shannon Entropy/FFT statistical detection |
| DDoS attacks crash servers | Multi-layer DDoS defense (SYN/UDP/ICMP/HTTP/Slowloris/MC protocol/amplification) |
| Server crashes when admin is offline | Kernel autonomy engine + SelfHealing orchestrator: auto-detect → analyze → execute → recover |
| Multiple security tools complex to manage | Single engine deployment, Material 3 Web/Desktop console for all 170+ modules, in-game `/aluer` commands |
| Plugin mode invasive, impacts TPS | Agent architecture: lightweight plugin, analysis engine runs separately |
| Diverse cores/versions hard to protect uniformly | Platform abstraction + reflection compat layer: one Agent for Spigot→Folia, 1.12.2→1.21.x |
| LLM API key management and outbound data risk | No built-in model API calls; ACP Hooks invoke a local ACP Agent with redacted Profiles and responses |

### Core Capabilities

| Capability | Description |
|---|---|
| **Full Anti-Cheat** | 64 anti-cheat modules (Combat 20 / Movement 21 / World 14 / Player 9), merging Grim & NoCheatPlus open-source algorithms |
| **AI Decision Engine (ACP Hooks)** | Alerts, health reports, autonomy plans and free-form Q&A trigger Hooks (`alert.analyze` / `health.report` / `autonomy.plan` / `alert.autoAction` / `custom.ask` / `diagnostics.test`) executed by an ACP Agent → defense strategy → policy-gated auto-execution (ban IP / kick / whitelist / clear lag) |
| **ACP Agent Runtime** | `agent-acp` manages ACP Agent subprocesses per Environment Profile (`claude-code-acp`, `codex-acp`, custom); permission modes `READ_ONLY` (default) / `WORKSPACE_WRITE` / `FULL_ACCESS`; filesystem/terminal callbacks sandboxed to workspace |
| **Environment Manager** | One-click environment loading: Profile store, `.env` parsing and variable injection, secret redaction, workspace context, Minecraft server snapshot, readiness checks |
| **ML Behavioral Analysis** | Isolation Forest anomaly detection + time-series prediction + Shannon Entropy profiling + FFT spectrum movement analysis |
| **Agent Protocol v2** | Endpoint `/agent/v2?agentId=xxx`, handshake/heartbeat/events/metrics/alerts/commands/command results/config sync/error envelope, token auth via `serverguard.minecraft.agent-token` (`SERVERGUARD_AGENT_TOKEN`); legacy `/agent` rejects with an upgrade hint |
| **Agent Auto-Injection** | Engine locates the standalone `serverguard-agent.jar` (`serverguard.minecraft.agent-jar-path` / `SERVERGUARD_AGENT_JAR_PATH`), copies it atomically to `plugins/`, verifies SHA-256 and writes a `.sha256` sidecar |
| **Multi-Platform & Multi-Version** | Platform abstraction + reflection layer for Spigot/Paper/Purpur/Folia, Minecraft 1.12.2+ |
| **Plugin System** | Third-party JARs extend engine capabilities without modifying engine source |
| **Multi-Layer DDoS Defense** | SYN/UDP/ICMP/HTTP/Slowloris/MC Status/Login/Rcon/Query coordinated defense |
| **Host Security Scanning** | Crypto-miner / reverse shell / webshell / backdoor script / process injection detection |
| **Server Self-Healing** | TPS < 12 or CPU > 92% or Memory > 95% auto-triggers recovery (backup → clear entities → throttle → whitelist → soft restart) |
| **Dual-Mode** | Agent Plugin mode (recommended, <1ms latency) + External RCON mode (zero invasion) |
| **Material 3 Console** | Web (`web-console/`, Vite + React) and GUI merged into `serverguard.jar` (Compose Multiplatform, CLI + GUI in one JAR) |
| **API & Agent Auth** | `SERVERGUARD_API_TOKEN` protects `/api/**`; `SERVERGUARD_AGENT_TOKEN` protects Agent handshake; Profiles and logs are redacted |
| **170+ Security Modules** | Anti-cheat / network / protocol validation / host security / intrusion detection / forensics / compliance / ops automation |

---

## Quick Start

### Option 1: Download Release JAR (Recommended)

```bash
# Download the latest release
wget https://github.com/peijundev/Aluer/releases/latest/download/serverguard.jar

# Start (External mode, ready out of the box)
java -jar serverguard.jar

# Web Console
open http://localhost:8080
```

> Releases provide only two artifacts: the Aluer main JAR `serverguard.jar` (CLI + GUI merged) and the standalone Agent plugin `serverguard-agent.jar`.

### Option 2: Agent Plugin Mode (Production)

```bash
# 1. Start the ServerGuard engine
java -jar serverguard.jar

# 2. Install the standalone Agent plugin (protocol v2)
# Auto-injection is available when working-dir is configured; manual copy also works
mkdir -p /opt/minecraft/plugins/AluerServerGuard
cp serverguard-agent.jar /opt/minecraft/plugins/serverguard-agent.jar

# 3. Create the Agent config (protocol v2 endpoint; do NOT copy serverguard.jar into plugins/)
cat > /opt/minecraft/plugins/AluerServerGuard/config.yml << 'EOF'
server-url: ws://localhost:8080/agent/v2
token: ""
agent-id: ""
log-outbound: true
EOF

# 4. Start Paper — Agent performs handshake and begins streaming data
cd /opt/minecraft
java -Xms4G -Xmx4G -jar paper-1.21.1.jar nogui
```

> **Agent Auto-Injection**: with `serverguard.minecraft.auto-inject=true` (default) and `working-dir` configured, the engine copies the standalone `serverguard-agent.jar` into `workingDir/plugins/` on startup, verifies/writes SHA-256 sidecar files, and periodically re-injects if missing. The source JAR is located via `serverguard.minecraft.agent-jar-path` → system property `serverguard.agent.jar` → `SERVERGUARD_AGENT_JAR_PATH` → same directory as the engine JAR → working directory / `agent-plugin/build/libs/serverguard-agent.jar`. If `serverguard.minecraft.agent-token` / `SERVERGUARD_AGENT_TOKEN` is configured, the plugin's `config.yml` `token` must match.

### Option 3: Build from Source

```bash
# Requirements: JDK 21; Node.js 20 / npm for web-console; Gradle Wrapper 8.14.3 is bundled
git clone https://github.com/peijundev/Aluer.git
cd Aluer

# 1) Build the Material 3 Web console (output -> engine-server/src/main/resources/static)
cd web-console
npm ci
npm run build
cd ..

# 2) Full clean test across all modules (use actual ./gradlew test output as source of truth)
./gradlew clean test --console=plain

# 3) Package engine fat jar and standalone Agent plugin JAR
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain
# Artifacts:
#   engine-server/build/libs/serverguard.jar
#   agent-plugin/build/libs/serverguard-agent.jar

# Publish artifacts to dist/ (also available as IDE run configuration "Aluer - 生成产物（dist）")
./gradlew dist --console=plain
# Artifacts: dist/serverguard.jar, dist/serverguard-agent.jar (dist/ is git-ignored)

# Start the Aluer main artifact (standard Spring Boot entry; form selected by Spring Profile)
java -jar dist/serverguard.jar
java -jar dist/serverguard.jar --spring.profiles.active=desktop
java -jar dist/serverguard.jar --spring.profiles.active=server
```

> The legacy Maven build (`pom.xml`, bundled `apache-maven-3.9.6/`, `mvn` commands) has been removed. Gradle Wrapper and dependency resolution use Aliyun mirrors first (see `gradle/wrapper/gradle-wrapper.properties` and `settings.gradle.kts`). The old `frontend/` directory is superseded by `web-console/` and is no longer part of the build.

---

## Version History

| Version | Date | Highlights |
|---------|------|-----------|
| **V5.2 (current refactor)** | 2026-12 | Gradle 8.14.3 multi-module migration (20 subprojects) & Kotlin 2.5.0 refactor · Agent Protocol v2 (`/agent/v2`) with standalone `serverguard-agent.jar` · ACP client runtime and ACP Hooks (built-in LLM API calls removed) · Environment Manager · Material 3 Web console (`web-console/`) and Compose Multiplatform desktop client · API/Agent token access control · CI/Release with 3-platform desktop installers |
| **V5.2 (baseline)** | 2026-10 | Multi-platform/multi-version support (Spigot/Paper/Purpur/Folia 1.12.2+) · ServerGuard plugin system · Agent auto-injection with periodic re-injection · Grim (BadPackets/AimModulo360/GroundSpoof) & NoCheatPlus (NoSwing/GodMode/FastHeal/NoWeb/FastLadder) fusion · PacketEvents dependency · Process/file security scanning · Process locator |
| **V5.0** | 2026-05 | Agent WebSocket architecture rework · 151-file security module repackaging · Full hack coverage (Combat/Movement/World/Player 64 modules) · AI/ML behavioral analysis · Network security · Server vulnerability protection |
| **V4.0** | 2026-03 | 29-module security expansion: KillAura · Reach · Speed · Jesus · NoFall · Scaffold · Nuker · AutoClicker · player behavior · server protection · chat security · access control |

---

## Architecture

```
+--------------------------------------------------------------------------------------+
|                          Aluer ServerUtility V5.2 Architecture                         |
+--------------------------------------------------------------------------------------+
|                                                                                      |
|   +----------------------------------+        WebSocket v2        +-------------------------------+
|   |     Minecraft Server             | <=========================> |   ServerGuard Engine          |
|   |  (Spigot/Paper/Purpur/Folia)     |  ws://host:8080/agent/v2    |   (Spring Boot :8080)         |
|   |     Minecraft 1.12.2+            |  ?agentId=<id>              |                               |
|   |                                  |                             |   +-----------------------+   |
|   |  serverguard-agent.jar (Kotlin)  |  Upstream (Agent->Engine)   |   | security:* modules    |   |
|   |  +----------------------------+  |  HANDSHAKE / HEARTBEAT      |   | anti-cheat/defense/   |   |
|   |  | AluerPlugin                |  |  EVENT / METRICS / ALERT    |   | network/protection    |   |
|   |  | 8 Event Listeners          |  |  COMMAND_RESULT             |   +-----------------------+   |
|   |  | AgentClient (reconnect/hb) |  |                             |   +-----------------------+   |
|   |  | BukkitCommandBridge        |  |  Downstream (Engine->Agent) |   | intelligence:*        |   |
|   |  | 7 /aluer commands          |  |  HANDSHAKE_ACK / COMMAND    |   | ML/AI/Kernel/Hooks    |   |
|   |  +----------------------------+  |  CONFIG_SYNC / ERROR        |   +-----------------------+   |
|   |  (legacy /agent v1 rejected    |  |                             |   +-----------------------+   |
|   |   with upgrade hint)            |  |                             |   | ACP Hooks + AcpEngine |   |
|   +----------------------------------+                              |   |  +-- stdio -> ACP Agent|  |
|                                                                     |   | Environment Manager   |   |
|   External mode: RCON + log monitoring ----------------------------->   +-----------------------+   |
|                                                                     |   +-----------------------+   |
|                                                                     |   | Material 3 Console    |   |
|                                                                     |   | web-console (Vite)    |   |
|                                                                     |   | :desktop (Compose)    |   |
|                                                                     +-------------------------------+
```

### Data Flow

1. **Agent startup & connection**: `AluerPlugin` loads (`load: STARTUP`), reads `plugins/AluerServerGuard/config.yml`, creates `BukkitCommandBridge` and `AgentClient`, connects to `ws://<host>:8080/agent/v2?agentId=<id>`, sends `HANDSHAKE`, waits for `HANDSHAKE_ACK`, starts heartbeat (default 15s), registers 8 listeners, 7 commands and the async metrics task.
2. **Collection & reporting**: Bukkit events are encoded as protocol v2 `AgentEnvelope` (`EVENT`/`METRICS`/`ALERT`); messages sent before authentication or during disconnects are queued (default capacity 500, drop oldest). Immediate interception (`event.setCancelled(true)`) is preserved inside listeners for physically impossible behavior.
3. **Analysis**: `MinecraftAgentGateway` validates version, `agentId` and optional token, writes `AgentRegistry`/audit; events/metrics feed ML modules; alerts call `HookService.analyzeAlert` (`alert.analyze` Hook) → `AcpEngineService.runPrompt` → ACP Agent → parsed JSON (severity/rootCause/recommendedActions/autoAction). If no Hook/ACP Agent is available, the engine falls back to deterministic rules and kernel guardrails.
4. **Auto-defense**: `AutoExecutor`/autonomy engine issues `COMMAND` with `requestId` via `MinecraftAgentGateway`; the plugin's `BukkitCommandBridge` executes on the main thread and returns `COMMAND_RESULT` with the same `requestId`. External mode uses RCON; admins can also send whitelisted commands via `POST /api/agents/{id}/command`.

### Agent Protocol v2 Summary

JSON definitions live in `protocol/src/main/kotlin/com/aluer/protocol/agent/AgentProtocol.kt`; see [`docs/AGENT_PROTOCOL.md`](docs/AGENT_PROTOCOL.md).

```json
{
  "protocolVersion": 2,
  "type": "EVENT",
  "agentId": "agent-survival-01",
  "requestId": null,
  "timestamp": 1760000000000,
  "payload": { "eventType": "PLAYER_MOVE", "data": { "playerName": "Steve", "dx": 0.5 } }
}
```

- **Endpoint**: `ws://<host>:<port>/agent/v2?agentId=<agentId>` (handshake required within 10s).
- **Upstream**: `HANDSHAKE`, `HEARTBEAT`, `EVENT`, `METRICS`, `ALERT`, `COMMAND_RESULT`.
- **Downstream / bidirectional**: `HANDSHAKE_ACK`, `COMMAND`, `CONFIG_SYNC`, `ERROR`.
- **Error codes**: `INVALID_MESSAGE`, `UNSUPPORTED_PROTOCOL`, `AUTH_FAILED`, `HANDSHAKE_REQUIRED`, `AGENT_ID_MISMATCH`, `LEGACY_PROTOCOL`, `UNKNOWN_MESSAGE_TYPE`.
- **Authentication**: optional token check against `serverguard.minecraft.agent-token` (`SERVERGUARD_AGENT_TOKEN`).
- **Legacy endpoint**: `/agent` is rejected by `LegacyAgentWebSocketHandler` with `LEGACY_PROTOCOL` and an upgrade hint, then closed.
- **Commands**: `BAN_IP`, `BAN_PLAYER`, `KICK`, `CLEAR_LAG`, `SET_SPAWN_RATE`, `ENABLE_WHITELIST`, `DISABLE_WHITELIST`, `BROADCAST`, `SAVE_ALL`, `EXECUTE`.
- **Management API**: `GET /api/agents`, `GET /api/agents/{id}`, `GET /api/agents/{id}/events`, `POST /api/agents/{id}/command`.

---

## Security Modules

Modules are physically split into Gradle modules (`security:anticheat`, `security:defense`, `security:network`, `security:protection`, `intelligence:ml`, `intelligence:ai`, `intelligence:kernel`, `intelligence:hooks`) while existing Java package names such as `com.aluer.anticheat.*`, `com.aluer.network.*`, `com.aluer.defense.*`, `com.aluer.server.*`, `com.aluer.chat.*` are kept unchanged.

### Anti-Cheat (`:security:anticheat`, 64 modules)

**Combat (20):** `AntiKillAura` · `AntiReach` · `AntiAutoClicker` · `AntiCriticals` · `AntiAutoCrystal` · `AntiAutoTotem` · `AntiSurround` · `AntiAutoTrap` · `AntiAutoArmor` · `AntiChestSwap` · `AntiAutoLog` · `AntiHitboxes` · `AntiBowAimBot` · `AntiVelocity` · `AntiAnchor` · `AntiPistonAura` · `AntiAim` · `AntiNoSwing` · `AntiGodMode` · `AntiFastHeal`

**Movement (21):** `AntiFly` · `AntiSpeed` · `AntiJesus` · `AntiNoFall` · `AntiTimer` · `AntiPhase` · `AntiBlink` · `AntiScaffold` · `AntiSpider` · `AntiStep` · `AntiNoSlow` · `AntiPacketFly` · `AntiAirJump` · `AntiLongJump` · `AntiAntiHunger` · `AntiFastFall` · `AntiVClip` · `AntiElytraFly` · `AntiFastLadder` · `AntiNoWeb` · `AntiGroundSpoof`

**World (14):** `AntiNuker` · `AntiAutoMine` · `AntiSpeedMine` · `AntiFastBreak` · `AntiFastUse` · `AntiNoInteract` · `AntiVeinMiner` · `AntiAutoTool` · `AntiAutoFish` · `AntiChestSteal` · `AntiXray` · `AntiBaritone` · `AntiGrief` · `AntiDupe`

**Player (9):** `AntiFakePlayer` · `AntiInventoryManipulation` · `AntiNameSpoof` · `AntiSkinSpoof` · `AntiAltAccount` · `AntiOfflineModeSpoof` · `AntiVPNProxy` · `AntiBotDetection` · `AntiBadPackets`

### Server Vulnerability Protection (`:security:protection`, 6 modules)

`AntiSignExploit` (sign NBT) · `AntiBookBan` (book ban) · `AntiResourcePackExploit` · `AntiTabCompleteCrash` · `CrashExploitProtection` · `LagMachineDetection`

### Defense-in-Depth (`:security:defense`, 58 modules)

Malware detection · Stash finder · Backdoor plugin scanner · Backup integrity/security · Bot fingerprint · Chunk-load rate limiter · Command execution guard · Compliance · Config tamper detection · Handshake validator · Container security · Crash exploit signature DB · CSP enforcement · Database firewall · Data loss prevention · DDoS coordinator · Encryption · EDR · Entity count enforcer · Exploit signature · File integrity · File security scanner (webshell/backdoor scripts) · Forensics · GeoBlock · Honeypot · Host enforcement · Host intrusion countermeasure · Incident response · IDS · IPS · JWT auth · Log analysis/correlation · Memory protection · NBT exploit prevention · OP privilege monitor · Session validation/management · Plugin verification · Process injection detection · Process security (crypto-miner/reverse shell) · Protocol state validator · Redstone update limiter · Secure file deletion · Security automation · Security baseline hardening · Security orchestration · SIEM · SSRF protection · Threat hunting · Threat intelligence · Token bucket rate limiter · Traffic shaping · WAF · XXE protection · Zero Trust

### Network Security (`:security:network`, 28 modules)

API rate limit · ARP spoof detection · Brute-force protection · Cloudflare integration · Connection throttle · DDoS protection · Distributed attack mitigation · DNS security · DNS tunnel detection · Firewall · Flow analyzer · GeoIP · IP reputation · Load balancer · MC protocol security · Network monitor · Network segmentation · Network sniffer · Network threat fusion · Packet flood protection · Packet inspection · Port scan detection · Protocol analysis · Rate limit · Reverse shell detection · SSL monitor · SSL/TLS certificate · Traffic analysis

### Chat & Social Security (`:security:protection`, 6 modules)

`ChatFloodProtection` · `AntiAdvertisement` · `AntiPhishingLink` · `AntiCommandAbuse` · `PlayerPrivacy` · `ChatFilter`

### ML, AI & ACP Hooks

- **ML (`:intelligence:ml`)**: `BehavioralProfilingEngine` (5-dim feature vector · Shannon entropy · Z-score baseline) · `ThreatScoreAggregator` (exponential decay weighting) · `MovementPatternAnalyzer` (100-tick window · FFT) · `CombatPatternRecognizer` (CPS coefficient of variation).
- **AI (`:intelligence:ai`)**: `AnomalyDetector` (Isolation Forest) · `TimeSeriesPredictor` (TPS/CPU/Memory prediction) · `AIStrategyEngine` · `AdaptiveThreshold` · `AttackDetector`.
- **Kernel (`:intelligence:kernel`)**: `AluerKernelEngine` · `AluerKernelTaskBus` · `AluerSelfHealingOrchestrator`.
- **AI Autonomy (`:operations:console`)**: `AIAutonomousService` · `AluerSovereignEngine` (package `com.aluer.ai`), calling `autonomy.plan` via `HookAiPort`.
- **ACP Hooks (`:intelligence:hooks` + `engine-server`)**: `HookService` · `HookDefinition` · `HookPromptRenderer` · `HookJsonExtractor`/`HookResultParser`; built-in model clients have been removed.

---

## ACP Hooks & ACP Agents

The built-in LLM API integration and its related settings, environment variables, test endpoints and CLI commands have been removed. Intelligent analysis is now provided by **ACP (Agent Client Protocol) Hooks**:

- **Configuration**: `serverguard.ai.hooks.*` (`enabled`, `auto-analyze-alerts`, `analysis-interval-seconds`, `auto-execute.*`); autonomy config `serverguard.security.autonomy.ai-hook-dominant`.
- **Hook Points**: `alert.analyze`, `health.report`, `autonomy.plan`, `alert.autoAction`, `custom.ask`, `diagnostics.test`.
- **Hook REST**: `GET/POST /api/hooks`, `GET/PUT/DELETE /api/hooks/{id}`, `POST /api/hooks/{id}/test`, `GET /api/hooks/history?limit=50`.
- **ACP Agents**: configured in Environment Profiles (`acpAgents`) and started by `AcpEngineService`; presets support `claude-code-acp`, `codex-acp`, or a custom command. Permission modes: `READ_ONLY` (default), `WORKSPACE_WRITE`, `FULL_ACCESS`. Filesystem/terminal callbacks are restricted by `PathSandbox`; Profiles are redacted by `SecretRedactor`.
- **ACP REST**: `GET/POST/DELETE /api/acp/profiles`, `GET /api/acp/profiles/{id}`, `GET /api/acp/agents`, `GET /api/acp/agents/{agentId}`, `POST /api/acp/profiles/{profileId}/agents/{agentId}/start`, `POST /api/acp/agents/{agentId}/stop`, `POST /api/acp/agents/{agentId}/prompt`.
- If no Hook or ACP Agent is configured/available, Hook calls return null and the engine continues with deterministic rules, ML and kernel guardrails.

See [`docs/ACP.md`](docs/ACP.md) and [`docs/ENV.md`](docs/ENV.md) for details.

---

## Environment Manager

`env-manager` (pure Kotlin) shares one Profile model across the engine and Web/Desktop clients:

- **Profiles**: user-level `<AluerDir>/data/envs/<id>.yaml` (migrated from legacy `~/.aluer/envs` on startup) and project-level `<projectDir>/.aluer/env.yaml`; atomic writes with 0600 permissions; redacted export.
- **Variables**: `DotenvParser` + `EnvironmentVariableResolver` with priority **process env < Profile dotenv files (in order) < Profile inline vars**.
- **Redaction**: `SecretRedactor` covers camelCase/snake_case/kebab-case keys and Map/JSON/text/Profile output.
- **Workspace & Minecraft snapshot**: validates workspace paths and rule files (`CLAUDE.md`, `AGENTS.md`), scans the Minecraft server directory for server JAR, plugins, worlds, logs, Agent JAR SHA-256 and RCON settings (no plaintext passwords).
- **Readiness**: `EnvironmentLoadService` runs six readiness checks (`engine`, `minecraft-server`, `agent`, `acp-agent`, `workspace`, `hook`); only ERROR blocks readiness.

See [`docs/ENV.md`](docs/ENV.md) for details.

---

## Material 3 Console & Desktop Client

- **Web console** (`web-console/`): Vite 6 + React 19 + Material 3 design language. `npm ci && npm run build` outputs to `engine-server/src/main/resources/static` (served by the engine). Dev server listens on `0.0.0.0:4173` and proxies `/api` to `http://localhost:8080`. Pages: Overview (SSE live stream), Agents, ACP, Hooks, Environment, Modules, Network, Audit, Settings (engine URL, API token, refresh interval, theme, connection test).
- **GUI (merged into the Aluer main JAR)**: Compose Multiplatform 1.13.0 + Material 3 with `logo.png` branding in the navigation rail and setup wizard; pages: Overview, Server, Agents, ACP, Hooks, Environment, Modules, Network, Audit, Logs and Settings. Entry point is the standard Spring Boot main class `com.aluer.ServerGuardApplication` with `desktop`/`cli`/`server`/`dev` profiles (legacy flags remain supported). All local data lives under `<AluerDir>/data` (config/state/logs/cache/env profiles/managed Java/npm cache/reports/plugins) and `<AluerDir>/server/<instanceId>` (Paper instances); legacy `~/.aluer` and old default server dirs are migrated automatically on startup. The **Server page** manages multiple Paper 1.17+ instances (Fill v3 stable/prerelease versions and arbitrary builds, auto-provisioned Temurin Java under `data/java`) with start/restart/stop, live console, server-identity broadcast and native player controls (kick/ban/pardon/op/deop/whitelist/list). The **full Settings center** edits all `serverguard.*`/`aluer.*` configuration persisted to `data/config/aluer.yml` (secrets masked, restart-required markers, live apply where safe). **ACP quick-connect** detects local Claude Code / Codex and starts missing adapters via `npx -y @zed-industries/claude-code-acp` / `@zed-industries/codex-acp` (cached in `data/npm-cache`). Only two release artifacts are produced: `dist/serverguard.jar` and `dist/serverguard-agent.jar`. See `docs/DESKTOP_CLIENT.md`, `docs/SELF_HOSTED_SETUP.md`, `docs/SERVER_MANAGEMENT.md`, `docs/CONFIGURATION.md`, `docs/LOGGING.md`.
- The old `frontend/` directory and legacy static console assets are superseded by `web-console/`; Vite clears the engine static directory during builds to avoid stale assets.

---

## Open-Source Anti-Cheat Fusion

The project is **GPL-3.0** licensed (see `LICENSE`), compatible with GPL open-source anti-cheats such as [GrimAC](https://github.com/GrimAnticheat/Grim) and [NoCheatPlus](https://github.com/NoCheatPlus/NoCheatPlus), allowing their detection algorithms to be merged directly.

| Source | Check | Aluer Service |
|--------|-------|---------------|
| GrimAC | BadPackets A/C/D/E/F (held item slot / leave bed / pitch out-of-range / no position update / repeated sprint) | `AntiBadPacketsService` |
| GrimAC | AimModulo360 (raw yaw wrap-around) | `AntiAimService.checkModulo360` |
| GrimAC | GroundSpoof (onGround=true while falling) | `AntiGroundSpoofService` |
| NoCheatPlus | fight/NoSwing | `AntiNoSwingService` |
| NoCheatPlus | fight/GodMode | `AntiGodModeService` |
| NoCheatPlus | fight/FastHeal | `AntiFastHealService` |
| NoCheatPlus | FastLadder | `AntiFastLadderService` |
| NoCheatPlus | NoWeb | `AntiNoWebService` |

**Movement simulation engine port (in progress):** Phase 1 is complete — PacketEvents 2.7.0 dependency + the `utils/math` base library (8 files under the original `ac.grim.grimac` package) in `security/anticheat`. The full port (~80K lines) proceeds layer by layer along the dependency graph. See `docs/开源反作弊融合.md`.

---

## Multi-Platform Support

Via the `com.aluer.platform` abstraction layer, the same Agent plugin runs across the entire Bukkit family, covering **Minecraft 1.12.2 through today**.

| Family | Platforms | Notes |
|--------|-----------|-------|
| Bukkit | Vanilla (CraftBukkit) / Spigot / Paper / Purpur / Pufferfish / Folia / Leaves / Leaf / Glowstone | Runs directly (`plugin.yml`, `api-version: '1.12'` + `folia-supported: true`) |
| Proxy | BungeeCord / Waterfall / Velocity | Requires a separate adapter (engine has type recognition) |
| Mod loader | Fabric / Forge / NeoForge | Native Agent Mods (`agent-fabric` / `agent-forge` / `agent-neoforge`, currently built for MC 1.21.1); other versions fall back to RCON |
| Other | Sponge | Requires a separate adapter |

**Key types:** `MinecraftVersion` (version parsing/comparison) · `PlatformType` (enum) · `PlatformDetector` (runtime reflection) · `BukkitCompat` (cross-version reflection compat layer for `getPing` / `kick` / `broadcast` / `getTps`).

**Process locator:** `MinecraftProcessDetector` uses `ProcessHandle` to detect the Minecraft server process by known core names (paper/spigot/purpur/folia/forge/fabric …); `ServerDirectoryResolver` auto-discovers the real working directory and log path.

---

## Plugin System

Third-party developers can extend ServerGuard with independent JARs — no engine source modification required.

Core types (`com.aluer.pluginsystem`, module `operations:deploy`): `ServerGuardPlugin` (lifecycle interface) · `Plugin` (metadata annotation) · `PluginDescriptor` · `PluginManager` · `PluginContext` · `PluginClassLoader` (isolated classloader) · `PluginSystemService` (Spring integration).

```java
@Plugin(name = "my-guard", version = "1.0.0", author = "example",
        description = "Example security module", depends = {})
public class MyGuardPlugin implements ServerGuardPlugin {
    private PluginContext context;

    @Override
    public void onLoad(PluginContext context) {
        this.context = context;
        context.registerCommand("myguard-scan", "Scan example", args -> "scan complete");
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

## Agent Plugin Auto-Injection

The Agent plugin is built by the standalone `:agent-plugin` module as the standard Bukkit/Paper plugin `serverguard-agent.jar` (Kotlin rewrite, protocol v2, 8 listeners, 7 in-game commands). It is no longer repackaged by extracting classes from the engine fat jar.

`AgentDeployService` in `operations:deploy` copies the standalone JAR into `<working-dir>/plugins/`, verifies SHA-256, writes `<jar>.sha256`, extracts `plugin.yml` metadata, skips copying when hashes match (atomic temp-file replace), and periodically re-injects if missing:

```yaml
serverguard:
  minecraft:
    working-dir: /opt/minecraft
    auto-inject: true
    agent-jar-name: serverguard-agent.jar
    agent-token: ${SERVERGUARD_AGENT_TOKEN:}
    agent-jar-path: ${SERVERGUARD_AGENT_JAR_PATH:}
```

---

## Cheat Coverage Matrix

Aluer ServerUtility covers all major Minecraft cheat client hack categories.

| Category | Common Hacks | Aluer Counter-Modules |
|----------|-------------|----------------------|
| **Combat** | KillAura · AimAssist · AutoCrystal · Criticals · Surround · AutoTrap · AutoArmor · AutoTotem · BowAimbot · Hitboxes · Velocity · Anchor · PistonAura | 20 |
| **Movement** | Fly · Speed · Jesus · NoFall · Timer · Phase · Blink · Scaffold · Spider · Step · NoSlow · PacketFly · AirJump · LongJump · ElytraFly · VClip | 21 |
| **World** | Nuker · SpeedMine · VeinMiner · Xray · Grief · AutoMine · AutoFish · FastBreak · Baritone | 14 |
| **Player** | FakePlayer · InventoryTweaks · NameSpoof · AltAccount · BadPackets · Bot | 9 |
| **Total** | **110+ hacks** | **64** |

---

## Deployment

### Mode Comparison

| Feature | Agent Plugin | External |
|---------|-------------|----------|
| Communication | Protocol v2 WebSocket bidirectional real-time (`/agent/v2`) | RCON + log parsing |
| Latency | < 1ms (local) | 50-200ms (RCON) |
| Event Throughput | High-throughput event reporting (network/engine dependent) | Log-dependent |
| Data Precision | Bukkit Event level (per tick) | Log text level (seconds delay) |
| MC Invasiveness | Paper plugin (`serverguard-agent.jar`, tens of MB) | Zero (RCON port only) |
| Instant Interception | Yes (event.setCancelled) | No (post-alert only) |
| Module Coverage | Full 170+ modules | ~40 external monitor modules |
| Recommended | **Production** | Evaluation / Testing |

### One-Click Deployment Scripts

- **`install.sh`**: one-click installer — checks/installs Java 21, creates `/opt/serverguard` and a systemd service (`sudo bash install.sh`, requires `serverguard.jar` uploaded first).
- **`start.sh`**: quick-start script — runs the engine in the background via `nohup`.
- **`systemd/`**: prebuilt `serverguard.service` / `minecraft.service` / `sudoers.serverguard` unit files.

### Docker / Kubernetes

Containerized deployment is included (`Dockerfile` · `.dockerignore` · `docker-compose.yml` · `k8s/`). Multi-stage build: `node:20-alpine` builds `web-console/` → `gradle:8.14.3-jdk21` runs `gradle :engine-server:bootJar :agent-plugin:jar` → `eclipse-temurin:21-jre` runtime:

```bash
docker build -t aluer/serverguard:5.2.0 .
docker compose up -d --build          # Engine + Paper server (External mode; includes token env examples)
kubectl create namespace aluer && kubectl apply -f k8s/
```

> **Containerization caveats**: host-level modules (process scanning, network sniffing, ARP detection) are restricted inside containers — they only see the container itself. External mode (RCON + network-layer defense) and Agent mode (protocol v2 WebSocket) containerize fully; Agent auto-injection requires a shared volume and `serverguard-agent.jar`; ACP Agents require installing the CLI inside the image or using a custom command. When `SERVERGUARD_API_TOKEN` is configured, all `/api/**` (including health endpoints) require a token, so K8s probes need matching headers. See [`docs/Docker_K8S部署.md`](docs/Docker_K8S部署.md).

---

## In-Game Commands

Agent Plugin registers 7 commands (`plugins/AluerServerGuard/`):

| Command | Permission | Description |
|---------|-----------|-------------|
| `/aluer` | `aluer.admin` | `/aluer status` shows Agent connection, TPS, online count; `/aluer scan <player>` shows position/IP/ping/OP/flight; `/aluer info` shows version and Agent ID |
| `/aluerstatus` | `aluer.status` | Agent connection state, TPS, online players |
| `/aluerplayers` | `aluer.status` | Online players with IP and ping |
| `/aluerblock <player\|ip> <target> [reason]` | `aluer.admin` | Ban player or IP (via `BukkitCommandBridge`) |
| `/aluerunblock <player\|ip> <target>` | `aluer.admin` | Unban player or IP |
| `/aluerscan <player>` | `aluer.admin` | Scan an online player |
| `/aluerwhitelist <on\|off\|status>` | `aluer.admin` | Enable/disable/query whitelist |

---

## Build & Test

### CI/CD Automation

GitHub Actions workflows (`.github/workflows/`):

- **`ci.yml`**: on push/PR to `main` — install JDK 21 & Node.js 20 → build `web-console/` (`npm ci && npm run build`) → run `./gradlew test --console=plain` across all modules → run `./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain` → upload test reports and `serverguard.jar` / `serverguard-agent.jar`.
- **`release.yml`**: on `v*` tag — builds web-console, runs `./gradlew test`, and publishes exactly two artifacts: `serverguard.jar` (Aluer main: CLI + GUI merged) and `serverguard-agent.jar` (Agent plugin).

### Commands

```bash
# Build Material 3 web console (output -> engine-server/src/main/resources/static)
(cd web-console && npm ci && npm run build)

# Full clean test across all modules (source of truth)
./gradlew clean test --console=plain

# Run tests only
./gradlew test --console=plain

# Package engine fat jar + standalone Agent plugin JAR
./gradlew :engine-server:bootJar :agent-plugin:jar --console=plain

# Desktop client
java -jar dist/serverguard.jar
java -jar dist/serverguard.jar --headless
```

> The legacy Maven build has been removed; only Gradle multi-module builds remain. See [`docs/GRADLE_BUILD.md`](docs/GRADLE_BUILD.md) for module list, Aliyun mirror configuration and verification details.

### Test Statistics

| Metric | Value |
|--------|-------|
| Verification command | `./gradlew clean test` (use actual output as source of truth) |
| Module coverage | `protocol`, `env-manager`, `agent-acp`, `agent-plugin`, `intelligence:hooks`, `desktop`, `core`, `security:*`, `intelligence:kernel`, `operations:*`, `engine-server` |
| Key test areas | Agent protocol v2 & gateway, AgentClient reconnect/command results, ACP client & path sandbox, Environment Manager (dotenv/variables/redaction/Profile/environment load), ACP Hook service & history, API Token filter, anti-cheat & security modules, desktop launch args/settings |
| Test Framework | JUnit 5 (JUnit Jupiter 5.10.1, `useJUnitPlatform()`) |
| Test Mode | Pure unit tests without Spring context; legacy Java services use no-arg constructors + `new ServerGuardConfig()`; new Kotlin modules inject fakes via constructor parameters |
| Test source files | ~70 (Java 35 + Kotlin 35); case counts evolve and are no longer hard-coded |

Tests use the **dual-constructor pattern** (no-arg constructor for tests + `@Autowired` constructor for Spring) and **internal static result classes** with static factory methods (`clean()` / `suspicious()` / `blocked()` / `flagged()`), matching production thresholds without mocks or simplifications.

---

## Tech Stack

| Technology | Version | Purpose |
|-----------|---------|---------|
| Java | 21 | Runtime and legacy Java code (JDK 21 toolchain) |
| Kotlin | 2.5.0 | Protocol, Environment Manager, ACP client, Hooks, Agent plugin, desktop client, new engine code |
| Gradle | 8.14.3 (Wrapper, Aliyun mirror) | Multi-module build & dependency management (`pom.xml` and Maven removed) |
| Spring Boot | 3.2.0 | Framework (Web · WebSocket · Mail · Shell · Actuator · Configuration Processor) |
| PaperMC API | 1.21.1-R0.1-SNAPSHOT (compileOnly) | Minecraft integration (compile target) |
| PacketEvents | 2.7.0 (compileOnly) | Packet-level anti-cheat (runtime by PacketEvents plugin) |
| Spring WebSocket | 3.2.0 | Agent protocol v2 ↔ ServerGuard communication |
| Spring Mail | 3.2.0 | Alert email notifications |
| Spring Shell | 3.1.3 | CLI interaction |
| kotlinx.serialization | 1.13.0 | Protocol v2 / ACP / Profile / Agent config JSON |
| kotlinx.coroutines | 1.11.0 | Engine, ACP client, Agent and desktop async |
| Compose Multiplatform | 1.13.0 | Desktop client (Material 3) |
| Apache Commons Math3 | 3.6.1 | Statistics · ML (DescriptiveStatistics/TTest/FFT) |
| Gson | 2.10.1 | Legacy JSON serialization |
| SnakeYAML | 2.2 | YAML config parsing |
| JSch | 0.2.20 | SSH remote gateway |
| Lombok | 1.18.38 (compileOnly) | Boilerplate reduction |
| React | 19.1.0 | Web console frontend (`web-console/`, Material 3) |
| Vite | 6.3.5 | Web console build/dev server (port 4173) |
| ACP Agent | `claude-code-acp` / `codex-acp` / custom | Configured by Environment Profile and invoked via ACP Hooks; no built-in model API calls |
| JUnit Jupiter | 5.10.1 | Unit testing |

---

## Environment Variables

| Variable | Description | Default | Required |
|----------|-------------|---------|----------|
| `SERVERGUARD_MODE` | Run mode: `plugin` or `external` | `external` | No |
| `SERVERGUARD_WORKING_DIR` | Server working directory (auto-discovered if empty) | (empty) | No |
| `SERVERGUARD_LOG_PATH` | Log file path (auto-derived if empty) | (empty) | No |
| `SERVERGUARD_PLUGIN_DIR` | Third-party plugin directory | `serverguard/plugins` | No |
| `SERVERGUARD_API_TOKEN` | Web/REST API access token (`serverguard.dashboard.api-token`; empty = disabled) | (empty) | Recommended in production |
| `SERVERGUARD_AGENT_TOKEN` | Agent protocol v2 handshake token (`serverguard.minecraft.agent-token`; empty = disabled) | (empty) | Recommended in production |
| `SERVERGUARD_AGENT_JAR_PATH` | Path to standalone `serverguard-agent.jar` for deployment | (empty) | No |
| `RCON_PASSWORD` | Minecraft RCON password (External mode) | (empty) | Yes in External mode |
| `SERVER_PORT` | Web server port | `8080` | No |
| `ALUER_ALERT_SMTP_USERNAME` | Alert email SMTP username | (empty) | For email alerts |
| `ALUER_ALERT_SMTP_PASSWORD` | Alert email SMTP password | (empty) | For email alerts |
| `ALUER_ALERT_EMAIL_PRIMARY` | Primary alert recipient | (empty) | For email alerts |
| `ALUER_ALERT_EMAIL_SECONDARY` | Secondary alert recipient | (empty) | No |
| `ALUER_CLOUDFLARE_ZONE_ID` | Cloudflare Zone ID (edge defense) | (empty) | For Cloudflare |
| `ALUER_CLOUDFLARE_API_KEY` | Cloudflare API Key | (empty) | For Cloudflare |
| `ALUER_CLOUDFLARE_EMAIL` | Cloudflare account email | (empty) | For Cloudflare |
| `ALUER_WEBHOOK_DISCORD` | Discord webhook URL | (empty) | No |
| `ALUER_WEBHOOK_SLACK` | Slack webhook URL | (empty) | No |

> When `SERVERGUARD_API_TOKEN` is set, all `/api/**` requests require `Authorization: Bearer <token>` or `X-Aluer-Token: <token>`; SSE streams use `?token=<token>` and the Web/Desktop Settings page stores the same token. Legacy built-in model environment variables have been removed and are no longer read; ACP Agent credentials are managed via Environment Profiles and their `.env` variables (see `docs/ENV.md`).

---

## Project Structure

```
Aluer/
├── settings.gradle.kts / build.gradle.kts     # Multi-module root (20 subprojects) & build config
├── gradlew / gradlew.bat / gradle/            # Gradle 8.14.3 Wrapper, version catalog, Aliyun mirror
├── protocol/                                  # Kotlin: Agent v2, ACP DTOs, EnvironmentProfile
├── env-manager/                               # Kotlin: dotenv, variable resolver, redaction, profiles, env load
├── agent-acp/                                 # Kotlin: ACP client runtime (stdio JSON-RPC, sandbox, terminal)
├── core/                                      # Domain models, platform abstraction, ServerGuardConfig, RCON
├── security/{anticheat,network,defense,protection}/
├── intelligence/{ai,ml,kernel,hooks}/
├── operations/{monitor,notify,console,cli,deploy}/
├── engine-server/                             # Spring Boot engine, REST/SSE/WS, application.yml, static/
├── agent-plugin/                              # Kotlin Bukkit/Paper plugin (serverguard-agent.jar, 8 listeners)
├── desktop/                                   # Compose Multiplatform + Material 3 desktop client
├── web-console/                               # React 19 + Vite 6 Material 3 web console
├── docs/                                      # Architecture, protocol, ACP, ENV, Gradle build, deployment, dev docs
├── k8s/ · Dockerfile · docker-compose.yml · .github/workflows/
├── install.sh · start.sh · systemd/
├── README.md / README_EN.md / CLAUDE.md / LICENSE
└── (legacy pom.xml, apache-maven-3.9.6/ and src/ layout removed; frontend/ superseded by web-console/)
```

---

## FAQ

<details>
<summary><b>Agent vs External mode?</b></summary>

Agent Plugin mode is strongly recommended for production — sub-millisecond latency, per-tick Bukkit event precision, instant event cancellation, full 170+ module coverage, and controlled command execution. External mode suits evaluation or plugin-free setups.
</details>

<details>
<summary><b>Is an LLM API key required?</b></summary>

No. Built-in LLM API integration has been removed; there is no model API key configuration. Intelligent analysis is provided by ACP Hooks running a local ACP Agent configured through Environment Profiles (or custom commands). Without Hooks/ACP Agents the system works in deterministic rules + ML mode with full anti-cheat capability. Configure Profiles/Hooks via the Web or Desktop console when you want alert analysis, health reports, autonomy decisions and Q&A.
</details>

<details>
<summary><b>Java version required?</b></summary>

JDK 21. Spring Boot 3.2.0, Paper 1.21.1 API and the Gradle build target Java 21. Gradle 8.14.3 is provided via the bundled Wrapper; Node.js 20 is only needed to build `web-console/`.
</details>

<details>
<summary><b>Supported Minecraft versions?</b></summary>

Full Agent support across the Bukkit family — Vanilla (CraftBukkit) / Spigot / Paper / Purpur / Pufferfish / Folia / Glowstone, Minecraft **1.12.2+**. Compiled against Paper 1.21.1, cross-version via a reflection compatibility layer. Proxy (BungeeCord) requires a separate adapter; Velocity is managed via console/plugins; Fabric/Forge/NeoForge have native Agent Mods (currently MC 1.21.1). Legacy `/agent` protocol v1 plugins are rejected with an upgrade hint.
</details>

<details>
<summary><b>Will it false-ban legit players?</b></summary>

Layered design minimizes false bans: immediate interception only at physically impossible values, server-side multi-dimensional cross-validation, Hook policies default to `SUGGEST_ONLY` (auto-execution only in `AUTO_APPLY` when confidence/severity gates are met, e.g. `min-confidence: 88`), and SelfHealing/HostEnforcement default to dry-run mode.
</details>

<details>
<summary><b>How do I protect the console and API?</b></summary>

Set `SERVERGUARD_API_TOKEN` to protect all `/api/**` endpoints (`Authorization: Bearer <token>`, `X-Aluer-Token`, or `?token=` for SSE); set `SERVERGUARD_AGENT_TOKEN` and matching `token` in `plugins/AluerServerGuard/config.yml` to authenticate Agent handshakes. Enter the API token in the Web/Desktop Settings page and configure K8s probes with the same header.
</details>

<details>
<summary><b>How do I add a new anti-cheat module?</b></summary>

See `docs/DEVELOPER.md`: create a Service under `security/anticheat/src/main/java/com/aluer/anticheat/...` (dual-constructor + internal static result class pattern), add an alert type in `AlertType.java`, add a `boolean` switch in `ServerGuardConfig.SuperEvolutionConfig`, add a config item in `application.yml`, write a JUnit 5 test in the module, run `./gradlew clean test --console=plain`, commit.
</details>

---

## Contributors

| Contributor | GitHub | Role |
|------------|--------|------|
| Peijun Zhao | [@peijundev](https://github.com/peijundev) | Architecture Design & Core Development |
| Charlotte Yu | [@insudsobs](https://github.com/insudsobs) | Project proposer, initial version author |

---

## License

**GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) for full text. The project merges detection algorithms from GPL open-source anti-cheats (GrimAC, NoCheatPlus), hence the GPL-3.0 license for compatibility.

<p align="center">
  <br>
  <b>Aluer ServerUtility V5.2.0</b><br>
  <sub>Protecting Every Minecraft Server</sub>
</p>
