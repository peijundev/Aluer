<div align="center">

<img src="logo.png" alt="Aluer logo" width="148" />

# Aluer ServerUtility

**Deploy, host and monitor Minecraft servers**

[简体中文](README.md) · [English](README_EN.md)

[![CI](https://github.com/peijundev/Aluer/actions/workflows/ci.yml/badge.svg)](https://github.com/peijundev/Aluer/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange?style=flat-square&logo=openjdk&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-8.14.3-02303A?style=flat-square&logo=gradle&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square&logo=license&logoColor=white)

</div>

---

Aluer brings Minecraft server deployment, instance management, monitoring, logs and security events into one desktop app, with a Spring Shell CLI and REST/SSE endpoints alongside it. Servers can run on the same machine, or a headless server can start in service mode and be managed from Aluer Desktop on another machine.

Use it to:

- Download and deploy Paper, Purpur, Folia, Leaves, Leaf, Velocity, Fabric, Forge and NeoForge servers, then manage instances, consoles, files and configuration.
- Watch TPS, players, CPU, memory, log streams and security events, and filter logs by source and level.
- Load an Aluer Agent into a server to collect player, combat, chat, command, block, inventory and chunk events and run controlled commands.
- Connect local Claude Code, Codex or another ACP Agent for optional alert analysis and health reports.

Aluer is distributed in two forms:

- **Native desktop packages** (Windows / macOS / Linux): bundle JetBrains Runtime (JBR) 21, so users do not need to install Java; available as installers and portable archives.
- **Server / CLI single JAR** `aluer-serverutility.jar`: embeds the Bukkit, Fabric, Forge and NeoForge Agents, releases them to `<AluerDir>/tools/` at startup or deployment, and requires system JDK 21. Docker, systemd and headless deployments continue to use it.

> [!NOTE]
> Supports **Paper, Purpur, Folia, Leaves, Leaf, Velocity, Fabric, Forge and NeoForge**, plus Bedrock Edition targets BDS, Endstone, PowerNukkitX, Endlink, LeviLamina and PocketMine-MP. Velocity is a proxy entry and is managed through its console and plugins; it has no Agent.

## Quick Start

### Use the desktop app (recommended for end users)

Download the package for your OS from GitHub Releases: Windows MSI, macOS DMG (arm64 / x64), Linux AppImage / DEB / RPM, or a portable archive. Desktop packages bundle JBR 21.0.13.1 and **do not require Java to be installed**. The default data directory is:

| Platform | Default data directory |
|---|---|
| Windows | `%LOCALAPPDATA%\Aluer` |
| macOS | `~/Library/Application Support/Aluer` |
| Linux | `${XDG_DATA_HOME:-~/.local/share}/aluer` |

Set `ALUER_HOME` to choose another location (useful for portable archives). The desktop app uses an ephemeral local port, allows only one instance per data directory, and does not start an interactive Spring Shell; use the single JAR for CLI use. Minecraft server Java is still provisioned as Temurin by the engine and is independent of the desktop JBR.

### Build from source / run the server

Requirements: JDK 21 and Git. The first build of the Fabric, Forge and NeoForge Agents downloads toolchains and game dependencies from their upstream repositories; configure a Gradle proxy if those hosts are not reachable.

```bash
# Run all tests
./gradlew test

# Build the server / CLI single JAR: dist/aluer-serverutility.jar
./gradlew dist

# Build the desktop app image and installer for the current platform (downloads and verifies JBR 21.0.13.1)
./gradlew :desktop-app:createDistributable
./gradlew :desktop-app:packageDeb :desktop-app:packageRpm   # Linux
./scripts/build-appimage.sh                                 # Linux AppImage
./gradlew :desktop-app:packageMsi                          # Windows
./gradlew :desktop-app:packageDmg                          # macOS
```

From a source checkout:

```bash
# Choose a profile automatically
./aluer
java -jar dist/aluer-serverutility.jar

# Select a profile explicitly
java -jar dist/aluer-serverutility.jar --spring.profiles.active=desktop
java -jar dist/aluer-serverutility.jar --spring.profiles.active=cli

# Headless service mode: listen on 0.0.0.0, enable self-hosting and print the remote URL and token
SVC=1 java -jar dist/aluer-serverutility.jar

# No display, or force the CLI
GUI=0 java -jar dist/aluer-serverutility.jar
```

| Profile | Behavior |
|---|---|
| `desktop` | Starts the Compose desktop app and Spring Shell together |
| `cli` | Interactive Spring Shell only |
| `server` | Headless REST/SSE/Agent service; prefer starting it with `SVC=1` |
| `dev` | Debug settings combined with one of the profiles above |

Without X11 or Wayland, Aluer selects `cli` when a TTY is present and `server` otherwise. `GUI=0`, `ALUER_HEADLESS=true` and `--headless` can also change the startup mode.

On first launch, the setup wizard asks for a server type and version/build, downloads it or runs its installer, asks for EULA acceptance where the platform needs one, then initializes and starts the server.

Service mode (`SVC=1`) listens on `0.0.0.0:8080` by default and enables self-hosting. If `SERVERGUARD_API_TOKEN` is not set, Aluer generates a token, stores it at `data/state/service-token` with mode `0600`, and prints the remote engine URL, token and connection steps after startup. Open Aluer Desktop on another machine, choose “Connect to existing engine” and enter those details. `SERVERGUARD_API_TOKEN` is an existing compatibility variable name.

### Docker and Kubernetes

```bash
docker build -t aluer/serverutility .
docker run --rm -e SVC=1 -p 8080:8080 \
  -v aluer-data:/opt/serverguard/data -v aluer-server:/opt/serverguard/server \
  aluer/serverutility
```

The `Dockerfile` builds the `bootJar` with Gradle, then copies only `aluer-serverutility.jar` into a Temurin JRE 21 runtime image and starts it with `SVC=1`. Agents are released to `/opt/serverguard/tools/` when the container starts. `/opt/serverguard` is a compatibility path. Use `docker logs` or `journalctl -u aluer` to read the connection details. Kubernetes manifests live in `k8s/`; the systemd template lives in `systemd/`.

## Supported Platforms

| Platform | Type | Plugin/mod directory | Configuration | Agent |
|---|---|---|---|---|
| Paper | Bukkit server | `plugins/` | `server.properties` | Bukkit Agent |
| Purpur | Paper fork | `plugins/` | `server.properties` | Bukkit Agent |
| Folia | Region-threaded Paper fork | `plugins/` | `server.properties` | Bukkit Agent (Folia scheduler support) |
| Leaves | Paper fork | `plugins/` | `server.properties` | Bukkit Agent |
| Leaf | Paper fork | `plugins/` | `server.properties` | Bukkit Agent |
| Velocity | Proxy | `plugins/` | `velocity.toml` | No Agent (console mode) |
| Fabric | Modded server | `mods/` | `server.properties` | Fabric Agent Mod |
| Forge | Modded server | `mods/` | `server.properties` | Forge Agent Mod |
| NeoForge | Modded server | `mods/` | `server.properties` | NeoForge Agent Mod |

- `PlatformCatalogService` resolves version catalogs, prerelease filtering, minimum Java versions and build/loader choices.
- The embedded Fabric, Forge and NeoForge Agents target Minecraft 1.21.1. For a version without a matching build, Aluer falls back to RCON or console management.
- Event coverage and limits for each platform are listed in [`docs/PLATFORMS.md`](docs/PLATFORMS.md).

## Single Artifact and Embedded Agents

> [!IMPORTANT]
> `./gradlew dist` produces only `dist/aluer-serverutility.jar`. The main program embeds the Agents for every supported platform and the manifest at `BOOT-INF/classes/aluer/tools/agents.properties`; no separate Agent artifacts are published.

- Before startup or deployment, `EmbeddedAgentExtractor` atomically releases embedded artifacts to `<AluerDir>/tools/` (by default under the Aluer directory). Override it with `ALUER_TOOLS_DIR` or `aluer.tools.dir`.
- Release verifies SHA-256 and writes a `.sha256` sidecar file. An existing file with a matching checksum is left untouched.
- `AgentDeployService` looks in `tools/` first, then falls back to an explicit configured path, `ALUER_AGENT_DIR`, the engine directory and module `build/libs` directories.

## Runtime Data and Configuration

Runtime data lives under the Aluer directory by default; deleting that directory removes all runtime data. Existing data under `~/.aluer` is migrated at startup.

```text
<AluerDir>/
├── data/                 # Configuration, state, logs, cache, environments, managed Java, reports, desktop settings
│   ├── config/aluer.yml  # Engine configuration, saved by the settings page
│   ├── state/            # Persisted instance state
│   └── logs/             # Engine and runtime logs
├── server/<instanceId>/  # Server instances (worlds, configuration, plugins/mods, EULA)
└── tools/                # Extracted Agent JARs and checksum files
```

- Path overrides: `ALUER_HOME` / `aluer.home`, `ALUER_DATA_DIR` / `aluer.data.dir`, `ALUER_TOOLS_DIR` / `aluer.tools.dir`.
- The desktop settings page edits `serverguard.*` and `aluer.*` values and saves them to `data/config/aluer.yml`; `serverguard.*` is a compatibility prefix. Secret fields are masked.
- State and configuration files use mode `0600`. Tokens, RCON passwords and Agent tokens are not written to logs or returned in plain text by the API.
- REST/SSE routes live under `/api/**`. When `SERVERGUARD_API_TOKEN` is configured, every API request must carry a Bearer token.

## Documentation

| Goal | Document |
|---|---|
| Understand the architecture and module boundaries | [Architecture](docs/ARCHITECTURE.md) |
| Check platform, addon and Agent support | [Platforms and Agents](docs/PLATFORMS.md) |
| Manage multiple server instances | [Server Management](docs/SERVER_MANAGEMENT.md) |
| Install Paper and hand it over to RCON | [Self-hosted Setup](docs/SELF_HOSTED_SETUP.md) |
| Learn the desktop pages and startup modes | [Desktop App](docs/DESKTOP_CLIENT.md) |
| Follow first-time setup and daily tasks | [User Manual](docs/USER_MANUAL.md) |
| Look up configuration keys | [Configuration](docs/CONFIGURATION.md) |
| Integrate with the Agent protocol | [Agent Protocol](docs/AGENT_PROTOCOL.md) |
| Connect Claude Code or Codex | [ACP Integration](docs/ACP.md) |
| Manage variables and workspaces | [Environments](docs/ENV.md) |
| Read logs and live log streams | [Logging](docs/LOGGING.md) |
| Build the project and run tests | [Build Guide](docs/GRADLE_BUILD.md) |
| Change code or add a module | [Developer Guide](docs/DEVELOPER.md) |
| Deploy with containers or Kubernetes | [Docker and Kubernetes](docs/Docker_K8S部署.md) |
| Edit documentation or interface copy | [Copy and documentation style](docs/STYLE_GUIDE.md) |

## License

This project is licensed under [GPL-3.0](LICENSE).
