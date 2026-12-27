# Agent 协议 v2 说明

协议 DTO 定义位于 `protocol/src/main/kotlin/com/aluer/protocol/agent/AgentProtocol.kt`，引擎端实现位于 `engine-server/src/main/kotlin/com/aluer/server/MinecraftAgentGateway.kt`，插件端实现位于 `agent-plugin/src/main/kotlin/com/aluer/agent/plugin/client/AgentClient.kt`。旧版 `/agent` 单行自由载荷协议已废弃：连接会被 `LegacyAgentWebSocketHandler` 拒绝并返回升级提示。

## 1. 传输与握手

- 端点：`ws://<host>:<port>/agent/v2?agentId=<agentId>`（查询参数 `agentId` 必填）。
- 消息格式：单行 JSON 信封 `AgentEnvelope`。

```json
{
  "protocolVersion": 2,
  "type": "HANDSHAKE",
  "agentId": "agent-node-1",
  "requestId": null,
  "timestamp": 1760000000000,
  "payload": { }
}
```

- 连接后 10 秒内必须发送 `HANDSHAKE`，否则连接被关闭。
- `HANDSHAKE` 载荷（`AgentHandshakePayload`）：`agentVersion`、`minecraftVersion`、`serverBrand`、`capabilities`、`token`、`serverPort?`。
- 引擎校验：
  1. `protocolVersion == 2`，否则返回 `UNSUPPORTED_PROTOCOL` 并关闭；
  2. 信封 `agentId` 必须与查询参数一致，否则 `AGENT_ID_MISMATCH`；
  3. 配置了 `serverguard.minecraft.agent-token` 时，`token` 必须一致，否则 `AUTH_FAILED` 并关闭；
  4. 同一 `agentId` 重连时新连接抢占旧连接（旧连接以 `replaced by new connection` 关闭）；
  5. 成功后返回 `HANDSHAKE_ACK`：`{ "accepted": true, "serverTime": ..., "message": "protocol v2" }`，并写入 `AgentRegistry` 与审计日志。

## 2. 消息类型

| 类型 | 方向 | 载荷 DTO | 说明 |
|---|---|---|---|
| `HANDSHAKE` | Agent → 引擎 | `AgentHandshakePayload` | 握手与能力声明 |
| `HANDSHAKE_ACK` | 引擎 → Agent | `AgentHandshakeAckPayload` | 握手确认（accepted/serverTime/message） |
| `HEARTBEAT` | Agent → 引擎 | `AgentHeartbeatPayload` | status/uptimeSeconds/tps/onlinePlayers |
| `EVENT` | Agent → 引擎 | `AgentEventPayload` | eventType + data(JsonObject) |
| `METRICS` | Agent → 引擎 | `AgentMetricsPayload` | tps/onlinePlayers/connections?/packetsPerSecond?/tickTime?/source/uptimeSeconds |
| `ALERT` | Agent → 引擎 | `AgentAlertPayload` | alertType/message/confidence/source |
| `COMMAND` | 引擎 → Agent | `AgentCommandPayload` | command/target/reason/parameters，带 `requestId` |
| `COMMAND_RESULT` | Agent → 引擎 | `AgentCommandResultPayload` | command/success/details/timestamp，必须回传原 `requestId` |
| `CONFIG_SYNC` | 双向 | `AgentConfigSyncPayload` | settings(JsonObject)；当前 Agent 仅记录忽略，预留热配置 |
| `ERROR` | 双向 | `AgentErrorPayload` | code/message/requestId? |

错误码（`AgentErrorCodes`）：`INVALID_MESSAGE`、`UNSUPPORTED_PROTOCOL`、`AUTH_FAILED`、`HANDSHAKE_REQUIRED`、`AGENT_ID_MISMATCH`、`LEGACY_PROTOCOL`、`UNKNOWN_MESSAGE_TYPE`。

能力标识（`AgentCapabilities`）：`events`、`metrics`、`commands`、`alerts`、`config_sync`。当前插件声明 `events`/`metrics`/`commands`/`alerts`。

## 3. 命令与事件

命令（`AgentCommands`）：
`BAN_IP`、`BAN_PLAYER`、`KICK`、`CLEAR_LAG`、`SET_SPAWN_RATE`、`ENABLE_WHITELIST`、`DISABLE_WHITELIST`、`BROADCAST`、`SAVE_ALL`、`EXECUTE`。
- `SET_SPAWN_RATE` 从 `parameters.rate` 或 `target` 解析速率（限制 0–100，默认 5）。
- `BROADCAST` 从 `target` 或 `parameters.message` 获取广播文本（上限 1024）。
- `EXECUTE` 拒绝控制字符/换行且长度不超过 256，其余命令校验目标长度与理由清洗。

事件（`AgentEvents`）：
`PLAYER_JOIN`、`PLAYER_QUIT`、`PLAYER_MOVE`、`PLAYER_TELEPORT`、`PLAYER_CHAT`、`PLAYER_COMMAND`、`PLAYER_DAMAGE`、`PLAYER_FISH`、`COMBAT_ATTACK`、`COMBAT_DEATH`、`BLOCK_BREAK`、`BLOCK_PLACE`、`INVENTORY_CLICK`、`INVENTORY_DRAG`、`ENTITY_SPAWN`、`ENTITY_PICKUP`、`CHUNK_LOAD`、`CHUNK_UNLOAD`。
字段语义与重构前插件保持一致（例如 `PLAYER_MOVE` 的 from/to/dx/dy/dz/horizontal/yaw/pitch/状态标志等）。

## 4. 插件端即时拦截与指标

- 即时拦截（保留旧版语义）：SignExploit（单行 >128 取消）、聊天 IP 广告/钓鱼链接/2 秒内 ≥4 条刷屏取消、命令注入模式取消、攻击距离 >5 方块取消并告警、生存模式水平速度 >1.2 且非滑翔非载具取消、坠落 >4 格但伤害 <1 告警、CPS >25 告警。
- 指标任务每 15 秒采集 `Bukkit.getServer().getTPS()` 与在线人数并发送 `METRICS`；TPS API 异常时 `tps=20.0` 且 `source="fallback"`（正常为 `source="bukkit"`）。
- `packetsPerSecond` 当前为 null（旧 PacketEventListener 无实际采集逻辑）。
- 配置项（`agent-plugin/src/main/resources/config.yml`）：`server-url`（默认 `ws://localhost:8080/agent/v2`）、`token`、`agent-id`（留空自动生成并写回）、`log-outbound`、`heartbeat-seconds`、`reconnect-min-seconds`、`reconnect-max-seconds`、`queue-capacity`。

## 5. 管理接口

- `GET /api/agents`：全部 Agent 快照（含 `connected` 与 `connectedIds`）。
- `GET /api/agents/{id}`：详情与最近事件；`GET /api/agents/{id}/events?limit=50`。
- `POST /api/agents/{id}/command`：`{ "command": "KICK", "target": "Steve", "reason": "cheat", "parameters": {} }`，仅允许白名单命令，要求 Agent 已连接。

## 6. 部署

`operations:deploy` 的 `AgentDeployService` 将独立插件 JAR 复制到服务端 `plugins/<agentJarName>`：
- 源 JAR 查找顺序：`serverguard.minecraft.agent-jar-path`（配置后仅使用该路径）→ 系统属性 `serverguard.agent.jar` → 环境变量 `SERVERGUARD_AGENT_JAR_PATH` → 引擎 JAR 同级目录 `serverguard-agent.jar` → 当前目录与 `agent-plugin/build/libs/serverguard-agent.jar`。
- 部署时计算 SHA-256，写出 `<jar>.sha256` 边车文件，并从 `plugin.yml` 提取版本/主类；已一致时跳过复制。
- 构建产物：`agent-plugin/build/libs/serverguard-agent.jar`，为独立 fat 插件 JAR（包含 Kotlin 标准库、kotlinx.serialization、protocol 与 core 平台类、插件类、`plugin.yml`、`config.yml`，排除 gson/slf4j-api/paper-api 与测试类）。
