<div align="center">

<img src="logo.png" alt="Aluer logo" width="148" />

# Aluer ServerUtility

**The all-in-one utility for Minecraft servers**

[简体中文](README.md) · [English](README_EN.md)

[![CI](https://github.com/peijundev/Aluer/actions/workflows/ci.yml/badge.svg)](https://github.com/peijundev/Aluer/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange?style=flat-square&logo=openjdk&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-8.14.3-02303A?style=flat-square&logo=gradle&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)

</div>

---

Aluer brings Minecraft server deployment, multi-instance hosting, native Agent telemetry, security protection, monitoring, log auditing, ACP Agent integration and automation hooks into a single Spring Boot engine, exposed through a Compose Desktop GUI, a Material 3 web console and a Spring Shell CLI.

The release artifact is a single self-contained **`aluer-serverutility.jar`**. It embeds the Bukkit, Fabric, Forge and NeoForge Agents and releases them to `<AluerDir>/tools/` at startup or deployment, matching the right Agent to each server platform and version automatically.

> [!NOTE]
> Supports **Paper, Purpur, Folia, Leaves, Leaf, Velocity, Fabric, Forge and NeoForge**. Velocity is a proxy entry managed through console and plugins only; it intentionally has no Agent.

## Contents

- [Capabilities](#capabilities)
- [Architecture](#architecture)
- [Repository Layout](#repository-layout)
- [Supported Platforms](#supported-platforms)
- [Quick Start](#quick-start)
- [Single Artifact and Embedded Agents](#single-artifact-and-embedded-agents)
- [Runtime Data and Configuration](#runtime-data-and-configuration)
- [Agent Protocol](#agent-protocol)
- [Development and Testing](#development-and-testing)
- [Documentation](#documentation)

## Capabilities

| Area | Summary |
|---|---|
| **Multi-platform deployment** | Resolves PaperMC Fill v3, Purpur, LeavesMC, Leaf Releases, Fabric Meta, Forge and NeoForge catalogs; version/build/loader selection, system Java detection and selection, checksum verification, Forge/NeoForge installers, EULA flow, Velocity console mode and managed Temurin Java |
| **Multi-instance management** | Create, edit, delete, start, stop and restart instances; console commands, server-identity broadcasts, native player actions; same-platform version switching preserving world/config/EULA/addons with rollback on failure |
| **Plugin / mod management** | Reads metadata from `plugins/` or `mods/`; upload, enable/disable, delete, SHA-256 verification, protected Agent file protection and restart-required notices |
| **Server configuration** | Edits `server.properties` (MOTD, server icon, online mode, difficulty, whitelist, max players and more) and `velocity.toml` core options with validation and protected keys |
| **Native Agents** | Protocol v2 WebSocket (`/agent/v2`) with handshake authentication, heartbeat, metrics, events, alerts, command results and automatic reconnect; covers players, combat, chat, commands, blocks, inventory, entities and chunks |
| **Security** | Anti-cheat checks, network and connection protection, intrusion/process/file/plugin integrity monitoring, host and cloud-edge orchestration, Mirage Shield, kernel situation fusion and self-healing task bus |
| **Monitoring and logs** | TPS, player and resource metrics; unified log archive with SSE live stream (source/level filters, highlight, verbose, pause, copy); email/Webhook notifications and hook history |
| **ACP and workspaces** | One-click local Claude Code / Codex ACP Agent connection; ACP profiles, prompts, environment profiles, `.env` variables and workspace context |
| **Three surfaces** | Compose Desktop GUI, Material 3 web console and Spring Shell CLI share the same engine state and REST/SSE API |

## Architecture

```mermaid
flowchart LR
    U["Desktop GUI / Web Console / Spring Shell"] --> E["Spring Boot Engine<br/>:aluer"]
    E --> SH["Self-hosted Manager<br/>Deploy · Config · Addons · RCON"]
    E --> SEC["Security & Intelligence<br/>Anti-cheat · Network · Defense · Hooks"]
    E --> ACP["ACP Runtime<br/>Claude Code / Codex"]
    SH --> S["Minecraft Servers<br/>Paper · Purpur · Folia · Leaves · Leaf<br/>Velocity · Fabric · Forge · NeoForge"]
    S --> A["Agent Runtime<br/>protocol v2"]
    A -->|EVENT · METRICS · ALERT<br/>COMMAND_RESULT| E
```

<details>
<summary><strong>Gradle module responsibilities</strong></summary>

| Module | Responsibility |
|---|---|
| `protocol` | Protocol v2 DTOs/envelopes, platform capability models, setup/download/instance/addon/ACP protocols and `AluerPaths` |
| `core` | Cross-version platform detection and reflection compatibility, RCON client, configuration and core domain types |
| `env-manager` | Environment profiles, `.env` loading, workspace and Minecraft environment snapshots |
| `agent-acp` | ACP client runtime, connections and message handling |
| `security:anticheat` | Combat, movement, player behavior and world interaction anti-cheat checks |
| `security:network` | Network risk analysis, connection intelligence and isolation |
| `security:defense` | Intrusion detection, host protection, cloud-edge and server-side response orchestration |
| `security:protection` | Protection policies and runtime safeguards |
| `intelligence:ai` / `ml` | Anomaly detection, sliding windows and prediction models |
| `intelligence:kernel` | Kernel situation model, pulse history and event fusion |
| `intelligence:hooks` | Lifecycle hook definitions, triggers and run history |
| `operations:monitor` | Process/service/log/TPS monitoring and self-healing |
| `operations:notify` | Email, Webhook and attack report notifications |
| `operations:console` / `cli` | Console data support and CLI helpers |
| `operations:deploy` | Agent provisioning, embedded Agent extraction and plugin system loading |
| `operations:selfhost` | Self-hosted layout, downloads, installers, process lifecycle, RCON takeover, configuration/addon/platform adapters |
| `aluer` (source directory `engine-server/`) | Main Aluer module: Spring Boot engine, REST/WebSocket/SSE, Spring Shell, profiles, deployment wizard and startup recovery |
| `desktop` | Compose Multiplatform + Material 3 desktop GUI library (merged into the main JAR) |
| `web-console` | React/Vite Material 3 web console (built into engine static resources) |
| `agent-common` | Platform-neutral Agent runtime: protocol client, config, event payloads, alert rules, command dispatcher and contract tests |
| `agent-plugin` | Bukkit-family Agent plugin (Paper, Purpur, Folia, Leaves, Leaf) |
| `agent-fabric` | Native Fabric Agent mod (Fabric Loader + Fabric API + Mixin) |
| `agent-forge` | Native Forge Agent mod (event bus) |
| `agent-neoforge` | Native NeoForge Agent mod (event bus) |

</details>

## Repository Layout

```text
Aluer/
├── build.gradle.kts              # Root build and one-shot dist task
├── settings.gradle.kts           # Modules and repositories (main module :aluer)
├── gradle.properties             # Gradle JVM settings
├── aluer / aluer.cmd / start.sh  # Launchers
├── Dockerfile / docker-compose.yml
├── install.sh / systemd/ / k8s/  # Installation and deployment templates
├── config/design-tokens/         # Material 3 design tokens
├── protocol/                     # Protocols and platform models
├── core/                         # Platform abstraction, RCON, configuration
├── env-manager/                  # Environment profiles and workspace context
├── agent-acp/                    # ACP client runtime
├── security/                     # anticheat / network / defense / protection
├── intelligence/                 # ai / ml / kernel / hooks
├── operations/                   # monitor / notify / console / cli / deploy / selfhost
├── engine-server/                # Main module :aluer — Spring Boot engine, Web API, CLI shell, deployment wizard
├── desktop/                      # Compose Desktop GUI
├── web-console/                  # Web console (Vite + React)
├── agent-common/                 # Shared Agent core and contract tests
├── agent-plugin/                 # Bukkit-family Agent plugin
├── agent-fabric/                 # Fabric Agent mod
├── agent-forge/                  # Forge Agent mod
├── agent-neoforge/               # NeoForge Agent mod
├── docs/                         # Architecture, deployment, platform and developer docs
└── dist/                         # Release artifacts (Git-ignored)
```

## Supported Platforms

| Platform | Type | Addon directory | Configuration | Agent |
|---|---|---|---|---|
| Paper | Bukkit server | `plugins/` | `server.properties` | Bukkit Agent |
| Purpur | Paper fork | `plugins/` | `server.properties` | Bukkit Agent |
| Folia | Paper region-threaded fork | `plugins/` | `server.properties` | Bukkit Agent (Folia scheduler adaptation) |
| Leaves | Paper fork | `plugins/` | `server.properties` | Bukkit Agent |
| Leaf | Paper fork | `plugins/` | `server.properties` | Bukkit Agent |
| Velocity | Proxy entry | `plugins/` | `velocity.toml` | None (console mode) |
| Fabric | Modded server | `mods/` | `server.properties` | Fabric Agent mod |
| Forge | Modded server | `mods/` | `server.properties` | Forge Agent mod |
| NeoForge | Modded server | `mods/` | `server.properties` | NeoForge Agent mod |

- Version rules and upstream catalogs are resolved by `PlatformCatalogService`, including prerelease filtering, minimum Java mappings and build/loader selection.
- Embedded Fabric/Forge/NeoForge Agent artifacts currently target Minecraft 1.21.1; other versions fall back to RCON/console management when no matching artifact is available.
- Event coverage and platform-specific limitations are documented in [`docs/PLATFORMS.md`](docs/PLATFORMS.md).

## Quick Start

**Requirements:** JDK 21 and Git; Node.js 20 for building the web console; network access to upstream repositories for the first Fabric/Forge/NeoForge Agent build (configure a Gradle system proxy when required).

```bash
# Run all tests
./gradlew test

# Build the web console into engine-server/src/main/resources/static
cd web-console && npm ci && npm run build && cd ..
# or
./gradlew buildWebConsole

# Build the single self-contained artifact dist/aluer-serverutility.jar
./gradlew dist
```

### Run

```bash
# Automatic profile selection
./aluer
java -jar dist/aluer-serverutility.jar

# Explicit profiles
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
java -jar dist/aluer-serverutility.jar --spring.profiles.active=server

# Headless or forced CLI
GUI=0 java -jar dist/aluer-serverutility.jar
```

| Profile | Behavior |
|---|---|
| `desktop` | Starts the Compose GUI together with Spring Shell |
| `cli` | Interactive Spring Shell only |
| `server` | Headless Web/API service |
| `dev` | Debug profile combinable with the profiles above |

- Without X11/Wayland, `cli` is selected with a TTY and `server` otherwise; `GUI=0`, `ALUER_HEADLESS=true` and `--headless` also control the startup mode.
- On first launch the deployment wizard guides server brand and version/build or loader selection, download or installer execution, EULA confirmation when required, initialization and takeover.

### Docker and Kubernetes

```bash
docker build -t aluer/serverutility .
docker run --rm -p 8080:8080 aluer/serverutility
```

The `Dockerfile` is a three-stage build: Node (web console) → Gradle (`bootJar` with embedded Agents) → Temurin JRE 21. Only `aluer-serverutility.jar` is copied into the runtime image; Agents are extracted to `/opt/serverguard/tools/` at startup. Kubernetes manifests live in `k8s/`, and systemd templates live in `systemd/`.

## Single Artifact and Embedded Agents

> [!IMPORTANT]
> `./gradlew dist` produces only `dist/aluer-serverutility.jar`. All platform Agents and the manifest `BOOT-INF/classes/aluer/tools/agents.properties` are embedded in the main JAR; no separate Agent artifacts are distributed.

- `EmbeddedAgentExtractor` atomically releases embedded artifacts to `<AluerDir>/tools/` (default `./tools/` beside the Aluer base directory; override with `ALUER_TOOLS_DIR` or `aluer.tools.dir`) at startup or before Agent provisioning.
- Extraction verifies SHA-256 and writes `.sha256` sidecars; unchanged files are skipped.
- `AgentDeployService` resolves Agents from `tools/` first, with fallbacks to an explicit configured path, `ALUER_AGENT_DIR`, the engine directory and module `build/libs`.

## Runtime Data and Configuration

Runtime data lives under the Aluer base directory by default; removing that directory cleans everything. Legacy `~/.aluer` data is migrated on startup.

```text
<AluerDir>/
├── data/                 # config, state, logs, cache, env profiles, managed Java, reports, desktop settings
│   ├── config/aluer.yml  # Full engine configuration saved by the Settings center
│   ├── state/            # Persisted state such as instances
│   └── logs/             # Engine and runtime logs
├── server/<instanceId>/  # Per-instance server directory (world, config, plugins/mods, EULA)
└── tools/                # Embedded Agent JARs and checksum files released by the main program
```

- Path overrides: `ALUER_HOME` / `aluer.home`, `ALUER_DATA_DIR` / `aluer.data.dir`, `ALUER_TOOLS_DIR` / `aluer.tools.dir`.
- The GUI/Web Settings center edits `serverguard.*` and `aluer.*` options and persists them to `data/config/aluer.yml`; secret fields are masked.
- State and configuration files use `0600` permissions; tokens, RCON passwords and Agent tokens are never written to logs or returned in plaintext by APIs.
- REST/SSE endpoints live under `/api/**`; setting `SERVERGUARD_API_TOKEN` requires a Bearer token for all API requests.

## Agent Protocol

- **Endpoint**: `ws://<engine-host>:<port>/agent/v2`; the handshake carries `agentId`, `agentVersion`, `minecraftVersion`, `serverBrand`, capability list and optional token.
- **Message types**: `HANDSHAKE`, `HANDSHAKE_ACK`, `HEARTBEAT`, `EVENT`, `METRICS`, `ALERT`, `COMMAND`, `COMMAND_RESULT`, `CONFIG_SYNC`, `ERROR`.
- **Events**: `PLAYER_JOIN`, `PLAYER_QUIT`, `PLAYER_MOVE`, `PLAYER_TELEPORT`, `PLAYER_CHAT`, `PLAYER_COMMAND`, `PLAYER_DAMAGE`, `PLAYER_FISH`, `COMBAT_ATTACK`, `COMBAT_DEATH`, `BLOCK_BREAK`, `BLOCK_PLACE`, `INVENTORY_CLICK`, `INVENTORY_DRAG`, `ENTITY_SPAWN`, `ENTITY_PICKUP`, `CHUNK_LOAD`, `CHUNK_UNLOAD`.
- **Controlled commands**: `BAN_IP`, `BAN_PLAYER`, `KICK`, `CLEAR_LAG`, `SET_SPAWN_RATE`, `ENABLE_WHITELIST`, `DISABLE_WHITELIST`, `BROADCAST`, `SAVE_ALL`, `EXECUTE`; arguments are validated for control characters, length and syntax before execution.
- **Configuration**: Bukkit uses `plugins/AluerServerGuard/config.yml`; Fabric/Forge/NeoForge use `config/aluer-serverutility-agent.json`.

## Development and Testing

```bash
# Full test suite
./gradlew test

# Module-specific tests
./gradlew :protocol:test :operations:selfhost:test :operations:deploy:test
./gradlew :aluer:test :desktop:test :agent-common:test

# Agent builds
./gradlew :agent-common:test
./gradlew :agent-plugin:jar :agent-fabric:remapJar :agent-forge:jar :agent-neoforge:jar

# Single release artifact
./gradlew dist
```

- `.idea/runConfigurations/` provides IDE run configurations for GUI/CLI/server debugging, module tests, web console build and `dist`.
- Building the web console requires Node dependencies under `web-console/`; first Gradle configuration of Fabric/Forge/NeoForge modules downloads their toolchains and Minecraft dependencies.
- Keep documentation, IDE run configurations and test configurations in sync when changing features.

## Documentation

| Document | Contents |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | Engine, module dependencies and data flow |
| [Platforms and Agents](docs/PLATFORMS.md) | Platform matrix, catalogs, plugins/mods and multi-platform Agents |
| [Server Management](docs/SERVER_MANAGEMENT.md) | Instances, deployment wizard, console and configuration management |
| [Self-hosted Setup](docs/SELF_HOSTED_SETUP.md) | Downloads, installers, EULA and RCON takeover |
| [Desktop Client](docs/DESKTOP_CLIENT.md) | GUI layout, pages and startup profiles |
| [Configuration](docs/CONFIGURATION.md) | Configuration reference |
| [Agent Protocol](docs/AGENT_PROTOCOL.md) | Protocol v2 messages, events and commands |
| [ACP Integration](docs/ACP.md) | Claude Code / Codex integration and profiles |
| [Environment Profiles](docs/ENV.md) | `.env` and workspace context |
| [Logging](docs/LOGGING.md) | Log archive and live streams |
| [Build Guide](docs/GRADLE_BUILD.md) | Gradle build and dependencies |
| [Developer Guide](docs/DEVELOPER.md) | Development conventions and debugging |
| [Docker and Kubernetes](docs/Docker_K8S部署.md) | Container image and cluster deployment |
| [Plugin System and Platforms](docs/插件系统与多平台支持.md) | Plugin system and platform details |
| [Open-source Anti-cheat Integration](docs/开源反作弊融合.md) | Security module integration |

## License

Licensed under [GPL-3.0](LICENSE).
