# Aluer ServerUtility — Docker / Kubernetes 部署指南

本文档介绍如何将 Aluer ServerUtility 引擎以容器化方式部署到 Docker 与 Kubernetes。

配套文件：

| 文件 | 用途 |
|------|------|
| `Dockerfile` | 多阶段构建镜像（web-console 构建 → Gradle 打包 → JRE 21 运行） |
| `.dockerignore` | 精简构建上下文 |
| `docker-compose.yml` | External 模式一键编排（引擎 + Paper 服务端） |
| `k8s/` | Kubernetes 清单（ConfigMap / Secret / PVC / Deployment / Service） |

---

## 1. 容器化能力边界（先读）

Aluer ServerUtility 是一个**主机级安全引擎**：它内置进程扫描（`ProcessSecurityService`）、进程注入检测（`ProcessInjectionDetectionService`）、网络嗅探（`NetworkSnifferService`）、ARP 欺骗检测、`/proc` 探测、`ProcessHandle` 进程定位等依赖宿主机内核与文件系统的能力。**容器化会改变这些模块的行为**，务必先理解下面的边界：

| 能力 | 容器内表现 |
|------|-----------|
| External 模式（RCON 外部监控） | ✅ 完全可用，最适合容器化 |
| Web 控制台 / REST API / Agent WebSocket v2 | ✅ 完全可用（配置 `SERVERGUARD_API_TOKEN` 后 `/api/**` 需携带令牌） |
| ML 行为分析（隔离森林、时间序列预测、行为画像） | ✅ 完全可用，不依赖外部模型 |
| ACP Hooks / ACP Agent | ⚠️ 条件可用：`AcpEngineService` 在引擎容器内以子进程启动 ACP Agent（如 `claude-code-acp`、`codex-acp` 或自定义命令），需要镜像内已安装对应 CLI、凭据与工作区；默认运行时镜像仅包含 JRE 21，未配置可用 ACP Agent 时自动退化为规则 + ML 路径 |
| 网络层防护（WAF / DDoS / 速率限制 / 流量分析） | ✅ 可用（基于应用层流量，无需特权） |
| Agent 插件注入 | ⚠️ 需与 Minecraft 服务端共享卷，并提供 `serverguard-agent.jar`（见 3.2 节） |
| 进程扫描 / 进程注入检测 / 进程定位 | ⚠️ 只能看到**容器自身**的进程，看不到宿主机/其他容器 |
| 网络嗅探（raw socket）/ ARP 欺骗检测 | ❌ 需 `privileged` + `hostNetwork`，且仅对宿主网络有效 |
| 文件完整性监控 / 主机入侵对抗 | ⚠️ 仅监控容器内挂载的文件系统 |

**结论**：
- 需要「远程监控一台物理机上的 Minecraft 服务器」→ 用 **External 模式**，容器化无额外成本。
- 需要「事件级反作弊（Agent 插件）」→ Agent 插件跑在 Minecraft 端（通过协议 v2 WebSocket 连接引擎 `ws://<引擎地址>:8080/agent/v2`），引擎容器只需能收到 Agent 连接即可，无需特权；自动注入需要共享卷并确保引擎能定位到 `serverguard-agent.jar`。
- 需要「容器化引擎同时做宿主机安全」→ 建议直接以 systemd 部署到宿主机（见 `install.sh` / `systemd/`），容器化不是合适载体。

---

## 2. 构建镜像

```bash
docker build -t aluer/serverguard:5.2.0 .
```

镜像采用三阶段构建：

1. `node:20-alpine` 构建 Material 3 Web 控制台：在 `/app/web-console` 执行 `npm ci` 与 `npm run build`，产物由 `web-console/vite.config.js` 的 `outDir` 输出到 `engine-server/src/main/resources/static`；
2. `gradle:8.14.3-jdk21` 复制 `settings.gradle.kts`、`build.gradle.kts`、`gradle/` 与全部子模块源码，用阶段 1 的静态资源覆盖 `engine-server/src/main/resources/static`，执行：
   ```bash
   gradle :engine-server:bootJar :agent-plugin:jar --no-daemon --console=plain
   ```
   产出 `engine-server/build/libs/serverguard.jar`（Spring Boot 可执行 fat jar）与 `agent-plugin/build/libs/serverguard-agent.jar`（独立 Bukkit/Paper 插件 JAR）；
3. `eclipse-temurin:21-jre` 作为精简运行时，将 `serverguard.jar` 与 `serverguard-agent.jar` 复制到 `/opt/serverguard/`，入口为 `java -jar serverguard.jar`。

> 构建配置优先使用阿里云 Maven 镜像（`settings.gradle.kts`），并以 Maven Central、Google、PaperMC、CodeMC 官方仓库兜底；首次构建会下载 Gradle 依赖与 PaperMC API，耗时较长，后续构建命中 Docker 层缓存后显著加速。
>
> Gradle 8.14.3 Wrapper 的 `distributionUrl` 同样指向阿里云镜像；镜像构建阶段使用官方 `gradle:8.14.3-jdk21` 基础镜像，不依赖宿主机安装 Gradle。

---

## 3. Docker 运行

### 3.1 External 模式（推荐容器化）

引擎通过 RCON 连接 Minecraft 服务端，零侵入、无需共享文件系统。

```bash
docker run -d \
  --name aluer-serverguard \
  -p 8080:8080 \
  -e SERVERGUARD_MODE=external \
  -e SERVERGUARD_MINECRAFT_RCON_HOST=192.168.1.10 \
  -e SERVERGUARD_MINECRAFT_RCON_PORT=25575 \
  -e RCON_PASSWORD=your-rcon-password \
  -e SERVERGUARD_API_TOKEN=your-api-token \
  -v serverguard-logs:/var/log \
  -v serverguard-reports:/opt/serverguard/reports \
  -v serverguard-plugins:/opt/serverguard/serverguard \
  aluer/serverguard:5.2.0
```

访问 Web 控制台：`http://localhost:8080`。

若配置了 `SERVERGUARD_API_TOKEN`（对应 `serverguard.dashboard.api-token`），所有 `/api/**` 请求必须携带令牌，否则返回 HTTP 401：

```bash
# REST 示例：Authorization: Bearer <token> 或 X-Aluer-Token
curl -H "Authorization: Bearer your-api-token" http://localhost:8080/api/health

# SSE 示例：EventSource 无法设置请求头，使用查询参数 ?token=
curl -N "http://localhost:8080/api/console/stream/overview?token=your-api-token"
```

未配置 `SERVERGUARD_API_TOKEN` 时保持本地开发放行；生产环境建议务必配置。

### 3.2 Agent 模式（需共享卷）

Agent 插件运行在 Minecraft 服务端内，通过协议 v2 WebSocket 连接引擎（`ws://<引擎地址>:8080/agent/v2?agentId=<id>`）。引擎可通过 `AgentDeployService` 把独立插件 JAR `serverguard-agent.jar` 注入到 Minecraft 的 `plugins/` 目录，因此**必须共享卷**：

```bash
# 1. 启动引擎，挂载 Minecraft 工作目录，配置 working-dir 与 Agent 协议 v2 令牌
docker run -d \
  --name aluer-serverguard \
  -p 8080:8080 \
  -e SERVERGUARD_MODE=plugin \
  -e SERVERGUARD_WORKING_DIR=/minecraft \
  -e SERVERGUARD_AGENT_TOKEN=your-agent-token \
  -e SERVERGUARD_API_TOKEN=your-api-token \
  -v /opt/minecraft:/minecraft \
  -v serverguard-logs:/var/log \
  aluer/serverguard:5.2.0

# 2. Minecraft 端：Agent 插件配置连接引擎（协议 v2）
mkdir -p /opt/minecraft/plugins/AluerServerGuard
cat > /opt/minecraft/plugins/AluerServerGuard/config.yml << 'EOF'
server-url: ws://<引擎地址>:8080/agent/v2
token: your-agent-token
agent-id: ""
log-outbound: true
EOF
```

说明：
- 镜像内 `/opt/serverguard/serverguard-agent.jar` 与引擎 JAR 同级，`AgentDeployService` 默认即可找到；若使用其他路径，配置 `serverguard.minecraft.agent-jar-path`（环境变量 `SERVERGUARD_AGENT_JAR_PATH`）。
- 部署时引擎计算源 JAR 的 SHA-256，复制到 `<working-dir>/plugins/serverguard-agent.jar`（先写临时文件再原子替换），写出 `serverguard-agent.jar.sha256` 校验边车文件，目标已一致时跳过复制；启动后会按 `check-interval-seconds` 周期补注入。
- `SERVERGUARD_AGENT_TOKEN` 必须与插件 `config.yml` 中的 `token` 一致，否则握手返回 `AUTH_FAILED` 并断开；留空表示不校验（仅建议本地开发使用）。
- 容器内 `MinecraftProcessDetector` 无法看到宿主机进程，因此 Agent 模式必须显式配置 `SERVERGUARD_WORKING_DIR`（不要留空依赖自动探测）。
- 部署后可通过 `GET /api/agents`（需 API 令牌）查看 Agent 连接状态，旧版 `/agent` 端点会返回 `LEGACY_PROTOCOL` 升级提示并关闭连接。

---

## 4. Docker Compose

仓库根目录的 `docker-compose.yml` 提供了一个 External 模式的一体化示例（引擎 + Paper 1.21.1 服务端），并已预置 `SERVERGUARD_API_TOKEN` 与 `SERVERGUARD_AGENT_TOKEN` 环境变量示例：

```bash
# 修改 RCON_PASSWORD、SERVERGUARD_API_TOKEN、SERVERGUARD_AGENT_TOKEN 后启动
docker compose up -d --build
docker compose logs -f serverguard
```

启动后访问 `http://localhost:8080`（配置了 API 令牌时需在控制台“设置”页填写相同令牌）。

**Agent 模式 Compose 片段**（共享卷注入）：

```yaml
services:
  serverguard:
    image: aluer/serverguard:5.2.0
    ports: ["8080:8080"]
    environment:
      SERVERGUARD_MODE: plugin
      SERVERGUARD_WORKING_DIR: /minecraft
      SERVERGUARD_AGENT_TOKEN: your-agent-token
      SERVERGUARD_API_TOKEN: your-api-token
      # 可选：显式指定独立 Agent JAR 路径
      # SERVERGUARD_AGENT_JAR_PATH: /opt/serverguard/serverguard-agent.jar
    volumes:
      - minecraft-data:/minecraft      # 与 minecraft 服务共享同一卷
  minecraft:
    image: itzg/minecraft-server:latest
    environment:
      EULA: "TRUE"
      TYPE: PAPER
      VERSION: "1.21.1"
    volumes:
      - minecraft-data:/data           # itzg 镜像插件目录即 /data/plugins
volumes:
  minecraft-data:
```

> 注意：上面两个容器对同一个卷的挂载路径不同（引擎挂到 `/minecraft`，服务端挂到 `/data`），引擎写入 `/minecraft/plugins/` 时对应的正是服务端的 `/data/plugins/`，实现插件注入。
>
> Minecraft 侧需在 `plugins/AluerServerGuard/config.yml` 写入 `server-url: ws://<引擎地址>:8080/agent/v2` 以及与 `SERVERGUARD_AGENT_TOKEN` 一致的 `token`。

---

## 5. Kubernetes 部署

以下清单位于 `k8s/`，采用 `aluer` 命名空间，默认面向 External 模式（RCON 连接外部/集群内 Minecraft）。

### 5.1 准备命名空间

```bash
kubectl create namespace aluer
```

### 5.2 配置 ConfigMap 与 Secret

```bash
# 编辑 k8s/configmap.yaml 中的 RCON host/port，指向你的 Minecraft 服务端
vim k8s/configmap.yaml

# 编辑 k8s/secret.yaml，填入真实密钥（base64）
# 生成：echo -n 'your-password' | base64
# 生产环境建议配置 SERVERGUARD_API_TOKEN 与 SERVERGUARD_AGENT_TOKEN
vim k8s/secret.yaml

kubectl apply -f k8s/configmap.yaml -f k8s/secret.yaml
```

> 注意：当前仓库 `k8s/configmap.yaml` 与 `k8s/secret.yaml` 仍带有历史遗留的模型 API 配置键，引擎已不再读取；部署时请将其移除，并按需补充 `SERVERGUARD_API_TOKEN`（Web/API 访问令牌）与 `SERVERGUARD_AGENT_TOKEN`（Agent 协议 v2 连接令牌）。上述清单文件不在本次文档修订范围内，后续由维护者同步清理。

> 若在 Secret/ConfigMap 中配置了 `SERVERGUARD_API_TOKEN`，`/api/**`（包括 `/api/health/live` 与 `/api/health/ready`）均需携带令牌。K8s 的探针需在 `httpGet` 中增加 `httpHeaders: [{name: Authorization, value: "Bearer <token>"}]`，否则探针会收到 401；或者仅在 Service/Ingress 层配置认证。

### 5.3 持久化与部署

```bash
kubectl apply -f k8s/pvc.yaml
kubectl apply -f k8s/deployment.yaml
kubectl apply -f k8s/service.yaml
```

### 5.4 验证

```bash
# 查看 Pod 状态
kubectl -n aluer get pods

# 查看日志（含启动 Banner 与 Agent 连接日志）
kubectl -n aluer logs -f deployment/serverguard

# 端口转发本地访问 Web 控制台
kubectl -n aluer port-forward svc/serverguard 8080:8080
# 浏览器打开 http://localhost:8080

# 健康检查（未配置 API 令牌时）
kubectl -n aluer exec deployment/serverguard -- \
  curl -sf http://localhost:8080/api/health/live

# 配置了 API 令牌时
kubectl -n aluer exec deployment/serverguard -- \
  curl -sf -H "Authorization: Bearer <token>" http://localhost:8080/api/health/live
```

若 Service 类型为 `LoadBalancer`，通过 `kubectl -n aluer get svc serverguard` 获取外部 IP。

### 5.5 Agent 模式（K8S）

在 K8S 中推荐**手动部署独立 Agent JAR**而非自动注入（跨节点共享卷复杂）：

1. 将 `serverguard-agent.jar`（由 `./gradlew :agent-plugin:jar` 产出或从 Release 获取）放入 Minecraft 服务端的 `plugins/` 目录；
2. 在 `plugins/AluerServerGuard/config.yml` 中配置协议 v2 连接：
   ```yaml
   server-url: ws://serverguard.aluer.svc.cluster.local:8080/agent/v2
   token: your-agent-token
   agent-id: ""
   log-outbound: true
   heartbeat-seconds: 15
   reconnect-min-seconds: 5
   reconnect-max-seconds: 60
   queue-capacity: 500
   ```
   其中 `token` 与引擎端 `SERVERGUARD_AGENT_TOKEN`（`serverguard.minecraft.agent-token`）保持一致；
3. 引擎容器无需挂载 Minecraft 卷，`SERVERGUARD_MODE` 设为 `plugin`（或保持 `external`，Agent 连接由插件主动发起）；
4. 通过 `GET /api/agents` 或 Web 控制台“Agents”页面确认连接与握手状态；API 启用令牌时请求需携带 `Authorization: Bearer <token>`。

---

## 6. 健康检查端点

引擎提供以下健康检查 HTTP 端点（由 `DashboardController` 暴露）：

| 端点 | 用途 | HTTP 行为 |
|------|------|----------|
| `/api/health/live` | 存活探测 | 始终 200，返回 `{"status":"UP"}` |
| `/api/health/ready` | 就绪探测 | 始终 200，返回 `{"status":"READY"/"NOT_READY","rcon":...}` |
| `/api/health` | 完整健康报告 | 返回组件状态、系统信息、内存等 |

**重要**：
- `/api/health/ready` 的业务状态（`READY`/`NOT_READY`）体现在**响应体**而非 HTTP 状态码，该端点始终返回 200。因此 K8S 的 `readinessProbe` 只能表达「进程可服务」，RCON 连通性需另看响应体 `status` 字段或告警系统。
- 配置 `serverguard.dashboard.api-token`（`SERVERGUARD_API_TOKEN`）后，所有 `/api/**` 路径（含以上健康检查端点）都需要 `Authorization: Bearer <token>`、`X-Aluer-Token` 头或 `?token=` 查询参数；未配置时保持本地开发放行。

K8S 探针已在 `k8s/deployment.yaml` 中配置（liveness → `/api/health/live`，readiness → `/api/health/ready`）。

---

## 7. 环境变量参考

| 变量 | 说明 | 默认值 |
|------|------|--------|
| `SERVERGUARD_MODE` | 运行模式 `external` / `plugin` | `external` |
| `SERVERGUARD_WORKING_DIR` | 服务端工作目录（Agent 注入用，容器内需显式设置） | (空) |
| `SERVERGUARD_MINECRAFT_RCON_HOST` | RCON 主机（覆盖 application.yml 默认 localhost） | `localhost` |
| `SERVERGUARD_MINECRAFT_RCON_PORT` | RCON 端口 | `25575` |
| `RCON_PASSWORD` | RCON 密码 | (空) |
| `SERVERGUARD_API_TOKEN` | Web 控制台 / REST API 访问令牌（空则不校验） | (空) |
| `SERVERGUARD_AGENT_TOKEN` | Agent 协议 v2 握手认证令牌（空则不校验） | (空) |
| `SERVERGUARD_AGENT_JAR_PATH` | 待部署的 `serverguard-agent.jar` 路径（留空自动查找引擎同级目录等候选路径） | (空) |
| `SERVERGUARD_PLUGIN_DIR` | 第三方插件目录 | `serverguard/plugins` |
| `SERVERGUARD_LOG_PATH` | 日志路径（留空自动推导） | (空) |
| `ALUER_ALERT_SMTP_USERNAME` / `_PASSWORD` | 邮件告警 SMTP 凭据 | (空) |
| `ALUER_ALERT_EMAIL_PRIMARY` / `_SECONDARY` | 告警收件邮箱 | (空) |
| `ALUER_CLOUDFLARE_ZONE_ID` / `_API_KEY` / `_EMAIL` | Cloudflare 边缘防护凭据 | (空) |
| `ALUER_WEBHOOK_DISCORD` / `_SLACK` | Discord / Slack Webhook | (空) |

> 完整配置项见 `engine-server/src/main/resources/application.yml`。Spring Boot 支持 relaxed binding，任何 `serverguard.*` 配置均可通过 `SERVERGUARD_` 前缀的大写下划线环境变量覆盖（推荐直接使用 `application.yml` 已显式绑定的 `SERVERGUARD_API_TOKEN`）。ACP Hooks 与 ACP Agent 配置说明见 `docs/ACP.md` 与 `docs/ENV.md`。

---

## 8. 常见问题

**Q：容器里为什么看不到宿主机进程？**
引擎的进程扫描/注入检测依赖 `/proc` 与 `ProcessHandle`，容器默认只有自己的 PID 命名空间。需要 `hostPID: true` + `privileged: true` 才能看到宿主机进程，但即便这样也不等于与宿主机 systemd 部署等价。主机级安全建议直接部署到宿主机。

**Q：Agent 模式在容器里自动注入失败？**
确认已配置 `SERVERGUARD_WORKING_DIR` 并挂载了 Minecraft 的 `plugins/` 目录，且引擎容器内存在 `serverguard-agent.jar`（默认位于 `/opt/serverguard/serverguard-agent.jar`）或通过 `SERVERGUARD_AGENT_JAR_PATH` 指定了正确路径。容器内无法自动探测宿主机进程，不能留空依赖探测。

**Q：Agent 连接被拒绝或握手失败？**
- 确认插件 `config.yml` 的 `server-url` 指向 `/agent/v2`（旧 `/agent` 已废弃，会收到 `LEGACY_PROTOCOL` 升级提示）；
- 确认 `token` 与引擎 `SERVERGUARD_AGENT_TOKEN` 一致，不一致返回 `AUTH_FAILED`；
- 确认 `agentId` 查询参数存在（插件自动追加）且信封中的 `agentId` 与之一致；
- 查看 `GET /api/agents` 与引擎日志中的握手/审计记录。

**Q：调用 `/api/**` 返回 401 unauthorized？**
引擎配置了 `SERVERGUARD_API_TOKEN`。请在请求头携带 `Authorization: Bearer <token>` 或 `X-Aluer-Token: <token>`；SSE 流使用 `?token=<token>`；Web 控制台在“设置”页填写同一令牌。

**Q：`/api/health/ready` 返回 NOT_READY 怎么办？**
表示 RCON 未连通或未启用。检查 `SERVERGUARD_MINECRAFT_RCON_HOST/PORT` 与 `RCON_PASSWORD` 是否与 Minecraft 端一致，网络是否互通。External 模式下 RCON 连不上引擎仍可运行，但就绪状态为 `NOT_READY`。

**Q：ACP Hooks 在容器内不可用？**
ACP Agent 由 `AcpEngineService` 作为本机子进程启动（如 `claude-code-acp`、`codex-acp` 或自定义命令），默认 JRE 运行时镜像未内置这些 CLI。请基于 `Dockerfile` 增加安装步骤与工作区，或在 Environment Profile 中配置容器内可执行的自定义 ACP 命令，并确认 `docs/ACP.md`、`docs/ENV.md` 中的约束。未配置或调用失败时，引擎自动走确定性规则与 ML 路径。

**Q：如何升级镜像？**
```bash
docker build -t aluer/serverguard:5.2.0 .
kubectl -n aluer set image deployment/serverguard serverguard=aluer/serverguard:5.2.0
```

**Q：多副本可以吗？**
不建议。引擎依赖本机状态（进程表、文件监控、插件目录、单机自愈决策），多副本会互相干扰。需要高可用时，建议按「一个 Minecraft 集群一个引擎」的方式拆分为多个独立单副本实例，而非水平扩展单实例。
