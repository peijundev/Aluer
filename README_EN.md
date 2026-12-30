# Aluer ServerUtility

Aluer ServerUtility is an all-in-one utility for Minecraft servers. It combines server deployment, multi-instance hosting, native Agent telemetry, security protection, monitoring, log auditing, ACP Agent integration and automation hooks in a single Spring Boot engine, exposed through a Compose Desktop GUI, a Material 3 web console and a Spring Shell CLI.

The project ships as one self-contained artifact, `aluer-serverutility.jar`. The main program embeds Bukkit, Fabric, Forge and NeoForge Agent artifacts and releases them to `<AluerDir>/tools/` at startup or deployment, so the engine can match and inject the right Agent for each platform and version automatically.

## Capabilities

- **Multi-platform deployment**: Paper, Purpur, Folia, Leaves, Leaf, Velocity, Fabric, Forge and NeoForge. Resolves upstream versions/builds/loaders, verifies downloads, runs Forge/NeoForge installers, handles Minecraft EULA, supports Velocity console mode and provisions managed Temurin Java.
- **Multi-instance management**: create, edit, delete, start, stop and restart instances; console commands; server-identity broadcasts; native player actions; same-platform version switching with world/config/EULA/addon preservation and rollback on failure.
- **Plugin / mod management**: reads metadata from `plugins/` or `mods/`, supports upload, enable/disable via atomic moves to `*-disabled/`, deletion, SHA-256 verification, protected Agent files and restart-required notices.
- **Server configuration editing**: `server.properties` (MOTD, icon, online mode, difficulty, whitelist, max players and more) and Velocity `velocity.toml` core options with field validation and protected keys.
- **Native Agent system**: protocol v2 WebSocket (`/agent/v2`) with handshake authentication, heartbeat, metrics, events, alerts, command results and automatic reconnect. Collects and optionally blocks players, combat, chat, commands, blocks, inventory, entities and chunks.
- **Security modules**: anti-cheat checks, network/connection protection, intrusion/process/file/plugin integrity monitoring, host and cloud-edge enforcement orchestration, Mirage Shield, kernel situation fusion and self-healing task bus.
- **Monitoring, logs and alerts**: TPS/player/resource metrics, unified log archive with SSE live stream (source/level filters, search highlight, verbose mode, pause, copy), email/Webhook notifications and hook lifecycle history.
- **ACP and workspaces**: one-click connection to local Claude Code / Codex ACP Agents (auto-starting adapters through `npx` when missing), ACP profiles, prompts, environment profiles, `.env` loading and workspace context.
- **Consistent surfaces**: Android Settings-style two-pane Compose Desktop GUI, responsive Material 3 web console and Spring Shell CLI share the same engine state and REST/SSE API.
- **Single-artifact deployment**: `dist/aluer-serverutility.jar` is the only release artifact. Its embedded Agent manifest and JARs are extracted to `<AluerDir>/tools/` at startup, with no separately distributed Agent files required.

## Architecture

Aluer is a Gradle multi-module project:

| Module | Responsibility |
|---|---|
| `protocol` | Protocol v2 DTOs/envelopes, server platform capability models, setup/download/instance/addon/ACP protocols and shared `AluerPaths` |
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
| `operations:console` | Console and log operations support |
| `operations:cli` | CLI helper commands and terminal support |
| `operations:deploy` | Agent provisioning, embedded Agent extraction and plugin system loading |
| `operations:selfhost` | Self-hosted layout, downloads, installers, process lifecycle, RCON takeover, configuration/addon/platform adapters |
| `engine-server` | Spring Boot engine: REST/WebSocket/SSE, Spring Shell, startup profiles, deployment wizard, self-hosted recovery and monitoring orchestration |
| `desktop` | Compose Multiplatform + Material 3 desktop GUI library (merged into the main JAR) |
| `web-console` | React/Vite Material 3 web console (built into engine static resources) |
| `agent-common` | Platform-neutral Agent runtime: protocol client, config, event payloads, alert rules, command dispatcher and contract tests |
| `agent-plugin` | Bukkit-family Agent plugin (Paper, Purpur, Folia, Leaves, Leaf) |
| `agent-fabric` | Native Fabric Agent mod (Fabric Loader + Fabric API + Mixin) |
| `agent-forge` | Native Forge Agent mod (event bus) |
| `agent-neoforge` | Native NeoForge Agent mod (event bus) |

## Repository Layout

```text
Aluer/
├── build.gradle.kts              # Root build and one-shot dist task
├── settings.gradle.kts           # Modules and repositories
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
├── engine-server/                # Spring Boot engine, Web API, CLI shell, deployment wizard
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

## Supported Server Platforms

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

- Version rules and upstream catalogs are resolved by `PlatformCatalogService`, including prerelease filtering, minimum Java mappings and build/loader selection. The embedded Fabric/Forge/NeoForge Agent artifacts currently target Minecraft 1.21.1; other versions fall back to RCON/console management when no matching Agent artifact is available.
- Velocity is managed as a proxy entry with console lifecycle, commands and `plugins/` management; it intentionally has no Agent.
- Event coverage and platform-specific limitations are documented in `docs/PLATFORMS.md`.

## Build and Run

Requirements: JDK 21, Node.js 20 (for the web console), Git. The first Fabric/Forge/NeoForge Agent build downloads their upstream toolchains and Minecraft dependencies; configure a Gradle system proxy when network access requires one.

```bash
# Run all tests
./gradlew test

# Build the web console into engine-server/src/main/resources/static
cd web-console && npm ci && npm run build && cd ..
# or
./gradlew buildWebConsole

# Build the single self-contained artifact dist/aluer-serverutility.jar
./gradlew dist

# Run with automatic profile selection
./aluer
java -jar dist/aluer-serverutility.jar

# Explicit profiles
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli
java -jar dist/aluer-serverutility.jar --spring.profiles.active=server

# Headless or forced CLI
GUI=0 java -jar dist/aluer-serverutility.jar
```

- `desktop` starts the Compose GUI together with Spring Shell; `cli` provides an interactive Spring Shell only; `server` runs the headless Web/API service; `dev` can be combined with any of them.
- Without X11/Wayland, the launcher selects `cli` when a TTY is attached and `server` otherwise; `GUI=0`, `ALUER_HEADLESS=true` and `--headless` are also supported.
- On first launch (or first GUI start), the deployment wizard lets you choose a server brand and version/build or loader, download the server or run the installer, confirm EULA when required, initialize and take over the instance.

### Docker and Kubernetes

```bash
docker build -t aluer/serverutility .
docker run --rm -p 8080:8080 aluer/serverutility
```

The `Dockerfile` is a three-stage build: Node (web console) → Gradle (`bootJar` with embedded Agents) → Temurin JRE 21. Only `aluer-serverutility.jar` is copied into the runtime image; Agents are extracted to `/opt/serverguard/tools/` at startup. Kubernetes manifests live in `k8s/`, and systemd templates live in `systemd/`.

## Release Artifact and Embedded Agents

- `./gradlew dist` produces only `dist/aluer-serverutility.jar` and automatically builds and embeds the Bukkit, Fabric, Forge and NeoForge Agent artifacts plus `BOOT-INF/classes/aluer/tools/agents.properties`.
- At startup or before Agent provisioning, `EmbeddedAgentExtractor` atomically releases embedded artifacts to `<AluerDir>/tools/` (default `./tools/` beside the Aluer base directory; override with `ALUER_TOOLS_DIR` or `aluer.tools.dir`), verifies SHA-256 and writes `.sha256` sidecars. Unchanged files are skipped.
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

- Path overrides: `ALUER_HOME` / `aluer.home` (Aluer base directory), `ALUER_DATA_DIR` / `aluer.data.dir`, `ALUER_TOOLS_DIR` / `aluer.tools.dir`.
- The GUI/Web Settings center edits `serverguard.*` and `aluer.*` options and persists them to `data/config/aluer.yml`; secret fields are masked. State and configuration files use restricted permissions (`0600`); tokens, RCON passwords and Agent tokens are never written to logs or returned in plaintext by APIs.
- REST/SSE endpoints live under `/api/**`; setting `SERVERGUARD_API_TOKEN` requires a Bearer token for all API requests.

## Agent Protocol

- Endpoint: `ws://<engine-host>:<port>/agent/v2`. The handshake carries `agentId`, `agentVersion`, `minecraftVersion`, `serverBrand`, capability list and optional token.
- Message types: `HANDSHAKE`, `HANDSHAKE_ACK`, `HEARTBEAT`, `EVENT`, `METRICS`, `ALERT`, `COMMAND`, `COMMAND_RESULT`, `CONFIG_SYNC`, `ERROR`.
- Events: `PLAYER_JOIN`, `PLAYER_QUIT`, `PLAYER_MOVE`, `PLAYER_TELEPORT`, `PLAYER_CHAT`, `PLAYER_COMMAND`, `PLAYER_DAMAGE`, `PLAYER_FISH`, `COMBAT_ATTACK`, `COMBAT_DEATH`, `BLOCK_BREAK`, `BLOCK_PLACE`, `INVENTORY_CLICK`, `INVENTORY_DRAG`, `ENTITY_SPAWN`, `ENTITY_PICKUP`, `CHUNK_LOAD`, `CHUNK_UNLOAD`.
- Controlled commands: `BAN_IP`, `BAN_PLAYER`, `KICK`, `CLEAR_LAG`, `SET_SPAWN_RATE`, `ENABLE_WHITELIST`, `DISABLE_WHITELIST`, `BROADCAST`, `SAVE_ALL`, `EXECUTE`. Command arguments are validated for control characters, length and target syntax before execution.
- Configuration: Bukkit uses `plugins/AluerServerGuard/config.yml`; Fabric/Forge/NeoForge use `config/aluer-serverutility-agent.json`, populated during deployment with engine URL, token, Agent ID and platform version metadata.

## Development and Testing

```bash
# Full test suite
./gradlew test

# Module-specific tests
./gradlew :protocol:test :operations:selfhost:test :operations:deploy:test
./gradlew :engine-server:test :desktop:test :agent-common:test

# Agent builds
./gradlew :agent-common:test
./gradlew :agent-plugin:jar :agent-fabric:remapJar :agent-forge:jar :agent-neoforge:jar

# Single release artifact
./gradlew dist
```

- `.idea/runConfigurations/` contains run configurations for GUI/CLI/server debugging, module tests, web console build and `dist`.
- Building the web console requires Node dependencies under `web-console/`; first Gradle configuration of Fabric/Forge/NeoForge modules downloads their toolchains and Minecraft dependencies.
- Keep documentation, IDE run configurations and test configurations in sync when changing features.

## Documentation

- `docs/ARCHITECTURE.md` — architecture and module dependencies
- `docs/PLATFORMS.md` — platforms, catalogs, plugins/mods and multi-platform Agents
- `docs/SERVER_MANAGEMENT.md` — instances, deployment wizard, console and configuration management
- `docs/SELF_HOSTED_SETUP.md` — self-hosted installation and EULA/RCON takeover
- `docs/DESKTOP_CLIENT.md` — desktop client and page layout
- `docs/CONFIGURATION.md` — configuration reference
- `docs/AGENT_PROTOCOL.md` — Agent protocol v2
- `docs/ACP.md` — ACP integration and profiles
- `docs/ENV.md` — environment profiles and workspaces
- `docs/LOGGING.md` — logging and live streams
- `docs/GRADLE_BUILD.md` — build and dependencies
- `docs/DEVELOPER.md` — developer guide
- `docs/Docker_K8S部署.md` — Docker and Kubernetes deployment
- `docs/插件系统与多平台支持.md`, `docs/开源反作弊融合.md` — plugin system and security modules

## License

GPL-3.0. See `LICENSE`.
