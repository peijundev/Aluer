package com.aluer.desktop.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 解析器测试：使用与 engine-server 返回结构一致的真实字段样本，验证嵌套解析、
 * 缺失字段默认值、枚举名归一化与错误消息提取。
 */
class ModelsJsonTest {
    private val sampleOverview = """
        {
          "title": "Aluer ServerUtility",
          "subtitle": "Minecraft defense fabric",
          "refreshIntervalSeconds": 6,
          "timestamp": 1766832999000,
          "server": {
            "serviceName": "minecraft",
            "workingDir": "/srv/minecraft",
            "processRunning": true,
            "rconConnected": true,
            "metrics": {"tps": 19.8, "cpuUsage": 42.5, "memoryUsage": 61.2, "onlinePlayers": 12, "connections": 34, "tickTime": 12.4}
          },
          "defense": {
            "network": {
              "postureScore": 78,
              "threatLevel": "medium",
              "highRiskIPs": 2,
              "criticalRiskIPs": 1,
              "quarantinedIPs": 1,
              "signals": {"ddosBlockedIPs": 3, "activeNetworkSessions": 34},
              "topRiskIPs": [
                {"ip": "203.0.113.9", "riskScore": 88, "riskLevel": "critical", "blocked": true, "quarantined": true, "reasons": ["DDoS 引擎已封禁", "融合防御已隔离该 IP"], "metadata": {"asn": "AS64500"}}
              ],
              "recommendations": ["启用 MIRAGE"]
            },
            "ddos": {"activeIncidents": 1},
            "sovereign": {"engine": "ALUER_SOVEREIGN_LOOP", "cycles": 9, "kernelHeat": 81, "hardeningExposureLevel": "medium"},
            "shield": {
              "enabled": true,
              "currentMode": "FORTIFY",
              "recommendedMode": "MIRAGE",
              "riskScore": 72,
              "kernelHeat": 81,
              "kernelResonance": 66,
              "primaryOffenderIp": "203.0.113.9",
              "deterrenceMessage": "ALUER NOTICE: source 203.0.113.9 isolated",
              "topOffenders": [
                {"ip": "203.0.113.9", "riskScore": 88, "riskLevel": "critical", "blocked": true, "quarantined": true, "reasons": ["DDoS 引擎已封禁"], "metadata": {}}
              ],
              "lastTransition": {"mode": "FORTIFY", "reason": "risk rising", "riskScore": 72, "kernelHeat": 81, "actions": [{"type": "defense-level", "success": true}], "timestamp": 1766832900000}
            },
            "hardening": {"score": 80, "exposureLevel": "medium"}
          },
          "ai": {"enabled": true},
          "kernel": {
            "engine": {"engine": "ALUER_KERNEL", "pulseCount": 42, "lastPulse": {"heat": 81, "resonance": 66}},
            "taskBus": {"queuedTasks": 2, "executedTasks": 15},
            "selfHealing": {"cycles": 4, "dryRun": true}
          },
          "backups": {"count": 3},
          "ssh": {"activeSessions": 1},
          "modules": [
            {"id": "mirage-shield", "name": "Mirage Shield", "status": "FORTIFY", "summary": "偏转护盾 / DDoS 防线", "signal": 72}
          ],
          "audit": {
            "events": [
              {"category": "ALUER_MIRAGE_SHIELD", "player": "FORTIFY", "action": "ENGAGE", "details": "risk rising", "timestamp": "2026-12-27T19:01:00.123"}
            ],
            "networkIncidents": [
              {"source": "ddos", "ip": "203.0.113.9", "type": "SYN_FLOOD", "details": "packet flood", "timestamp": 1766832990000, "riskScore": 90}
            ],
            "shieldTransitions": [
              {"mode": "FORTIFY", "reason": "risk rising", "riskScore": 72, "kernelHeat": 81, "actions": [], "timestamp": 1766832900000}
            ],
            "activeAlerts": [
              {"type": "HIGH_RISK_COMMAND", "player": "Steve", "details": "/op Steve", "timestamp": "2026-12-27T19:02:00", "resolved": false}
            ]
          }
        }
    """.trimIndent()

    @Test
    fun `parseOverview 解析总览完整结构`() {
        val obj = Json.parseToJsonElement(sampleOverview) as JsonObject
        val overview = ModelsJson.parseOverview(obj)

        assertEquals("Aluer ServerUtility", overview.title)
        assertEquals("Minecraft defense fabric", overview.subtitle)
        assertEquals(1766832999000L, overview.timestamp)
        assertEquals(6, overview.refreshIntervalSeconds)
        assertEquals("minecraft", overview.server.serviceName)
        assertEquals("/srv/minecraft", overview.server.workingDir)
        assertTrue(overview.server.processRunning)
        assertTrue(overview.server.rconConnected)
        assertEquals(19.8, overview.server.metrics.tps)
        assertEquals(12, overview.server.metrics.onlinePlayers)
        assertEquals(34, overview.server.metrics.connections)
        assertEquals(12.4, overview.server.metrics.tickTime)

        assertEquals(78, overview.defense.network.postureScore)
        assertEquals("medium", overview.defense.network.threatLevel)
        assertEquals(1, overview.defense.network.topRiskIPs.size)
        assertEquals("203.0.113.9", overview.defense.network.topRiskIPs.first().ip)
        assertEquals("AS64500", overview.defense.network.topRiskIPs.first().metadata.str("asn"))
        assertEquals(listOf("启用 MIRAGE"), overview.defense.network.recommendations)

        val shield = overview.defense.shield
        assertEquals("FORTIFY", shield.currentMode)
        assertEquals("MIRAGE", shield.recommendedMode)
        assertEquals(72, shield.riskScore)
        assertEquals(81, shield.kernelHeat)
        assertEquals(66, shield.kernelResonance)
        assertEquals(1, shield.topOffenders.size)
        assertEquals("FORTIFY", shield.lastTransition?.mode)
        assertEquals(1, shield.lastTransition?.actions?.size)

        assertEquals("ALUER_KERNEL", overview.kernel.engine.str("engine"))
        assertEquals(81, overview.kernel.engine.obj("lastPulse").intOr("heat"))
        assertEquals(2, overview.kernel.taskBus.intOr("queuedTasks"))
        assertEquals(4, overview.kernel.selfHealing.intOr("cycles"))
        assertEquals(3, overview.backupsCount)
        assertEquals(1, overview.ssh.longOr("activeSessions"))
        assertEquals(1, overview.modules.size)
        assertEquals(72, overview.modules.first().signal)

        assertEquals(1, overview.audit.events.size)
        assertEquals("ALUER_MIRAGE_SHIELD", overview.audit.events.first().category)
        assertEquals(1, overview.audit.networkIncidents.size)
        assertEquals("SYN_FLOOD", overview.audit.networkIncidents.first().type)
        assertEquals(1, overview.audit.shieldTransitions.size)
        assertEquals(1, overview.audit.activeAlerts.size)
        assertFalse(overview.audit.activeAlerts.first().resolved)
    }

    @Test
    fun `parseOverview 缺失字段使用安全默认值`() {
        val overview = ModelsJson.parseOverview(JsonObject(emptyMap()))
        assertEquals("Aluer ServerUtility", overview.title)
        assertEquals(5, overview.refreshIntervalSeconds)
        assertFalse(overview.server.processRunning)
        assertEquals(0.0, overview.server.metrics.tps)
        assertEquals("OBSERVE", overview.defense.shield.currentMode)
        assertTrue(overview.defense.shield.enabled)
        assertTrue(overview.modules.isEmpty())
        assertTrue(overview.audit.events.isEmpty())
    }

    @Test
    fun `parseHealth 解析组件与系统资源`() {
        val raw = """
            {
              "status": "DEGRADED",
              "timestamp": 1766832999000,
              "uptimeSeconds": 3672,
              "version": "1.0.0",
              "components": {
                "rcon": {"status": "DOWN", "host": "localhost:25575"},
                "ai-hooks": {"status": "UP", "mode": "ACP Hooks", "definitions": 2},
                "security": {"status": "UP", "kernelEnabled": true}
              },
              "system": {
                "javaVersion": "21.0.5",
                "availableProcessors": 16,
                "systemCpuLoad": 31.4,
                "processCpuLoad": 12.0,
                "heapUsedMB": 256,
                "heapMaxMB": 4096,
                "memory": {"usedMB": 512, "freeMB": 128, "totalMB": 640, "maxMB": 2048, "usagePercent": 25.0}
              }
            }
        """.trimIndent()
        val health = ModelsJson.parseHealth(Json.parseToJsonElement(raw) as JsonObject)
        assertEquals("DEGRADED", health.status)
        assertEquals(3672L, health.uptimeSeconds)
        assertEquals("1.0.0", health.version)
        assertEquals(3, health.components.size)
        val rcon = health.components.first { it.id == "rcon" }
        assertEquals("DOWN", rcon.status)
        assertTrue(rcon.details.contains("host=localhost:25575"))
        assertEquals("21.0.5", health.javaVersion)
        assertEquals(16, health.availableProcessors)
        assertEquals(31.4, health.systemCpuLoad)
        assertEquals(256L, health.heapUsedMB)
        assertEquals(4096L, health.heapMaxMB)
        assertEquals(25.0, health.memoryUsagePercent)
        assertEquals(512L, health.memoryUsedMB)
        assertEquals(2048L, health.memoryMaxMB)
    }

    @Test
    fun `Agent 摘要与详情解析`() {
        val agentObj = Json.parseToJsonElement(
            """
            {
              "id": "mc-1", "type": "MINECRAFT", "status": "ONLINE", "displayName": "Survival Agent",
              "version": "2.0.0", "minecraftVersion": "1.21.1", "serverBrand": "Paper",
              "capabilities": ["BAN_IP", "KICK"], "remoteAddress": "10.0.0.5:51234",
              "connectedAt": 1766832000000, "lastHeartbeatAt": 1766832990000, "disconnectedAt": null,
              "tps": 19.9, "onlinePlayers": 12, "uptimeSeconds": 3600, "metricsSource": "PLUGIN",
              "lastError": null, "eventCount": 4,
              "connected": true,
              "events": [{"type": "HANDSHAKE", "summary": "connected", "timestamp": 1766832000000}]
            }
            """.trimIndent(),
        ) as JsonObject
        val detail = ModelsJson.parseAgentDetail(agentObj)
        assertEquals("mc-1", detail.agent.id)
        assertEquals("MINECRAFT", detail.agent.type)
        assertEquals("Survival Agent", detail.agent.displayName)
        assertEquals(listOf("BAN_IP", "KICK"), detail.agent.capabilities)
        assertEquals(19.9, detail.agent.tps)
        assertEquals(12, detail.agent.onlinePlayers)
        assertEquals(4, detail.agent.eventCount)
        assertNull(detail.agent.lastError)
        assertTrue(detail.connected)
        assertEquals(1, detail.events.size)
        assertEquals("HANDSHAKE", detail.events.first().type)
    }

    @Test
    fun `ACP Profile 与 Agent 与 Prompt 结果解析`() {
        val profile = ModelsJson.parseProfile(
            Json.parseToJsonElement(
                """
                {
                  "id": "ops", "name": "Ops Profile", "description": "desc", "version": "1.0",
                  "engine": {"baseUrl": "http://127.0.0.1:8080", "authMode": "BEARER"},
                  "workspaces": {"cwd": "/srv/workspace"},
                  "acpAgents": [{"id": "analyst", "name": "Analyst"}, {"id": "fixer"}]
                }
                """.trimIndent(),
            ) as JsonObject,
        )
        assertEquals("ops", profile.id)
        assertEquals("Ops Profile", profile.name)
        assertEquals("http://127.0.0.1:8080", profile.baseUrl)
        assertEquals("BEARER", profile.authMode)
        assertEquals("/srv/workspace", profile.cwd)
        assertEquals(listOf("analyst", "fixer"), profile.acpAgentIds)

        val agent = ModelsJson.parseAcpAgent(
            Json.parseToJsonElement(
                """{"agentId":"analyst","name":"Analyst","profileId":"ops","adapterPreset":"CLAUDE_CODE","permissionMode":"READ_ONLY","running":true,"sessionId":"s-1","lastError":null,"startedAt":1766832000000}""",
            ) as JsonObject,
        )
        assertEquals("analyst", agent.agentId)
        assertTrue(agent.running)
        assertEquals("s-1", agent.sessionId)

        val prompt = ModelsJson.parsePromptResult(
            Json.parseToJsonElement(
                """{"status":"ok","agentId":"analyst","sessionId":"s-1","text":"hello","stopReason":"end_turn","eventCount":5,"toolCallCount":2}""",
            ) as JsonObject,
        )
        assertEquals("hello", prompt.text)
        assertEquals("end_turn", prompt.stopReason)
        assertEquals(5, prompt.eventCount)
        assertEquals(2, prompt.toolCallCount)
    }

    @Test
    fun `Hook 引导数据解析并归一化 Jackson 枚举点名字段`() {
        val bootstrap = ModelsJson.parseHookBootstrap(
            Json.parseToJsonElement(
                """
                {
                  "points": [{"id":"alert.analyze","title":"告警分析"},{"id":"health.report","title":"健康报告"}],
                  "modes": ["SUGGEST_ONLY", "AUTO_APPLY"],
                  "status": {"enabled": true, "definitionCount": 1},
                  "items": [
                    {
                      "id": "alert-default", "name": "告警分析", "point": "ALERT_ANALYZE", "enabled": true,
                      "agentId": "analyst", "promptTemplate": "分析 {{contextJson}}", "description": "默认",
                      "policy": {"mode":"AUTO_APPLY","minConfidenceForAutoApply":0.92,"minSeverityForAutoApply":"critical","timeoutSeconds":60,"cooldownSeconds":15,"maxConcurrentRuns":3},
                      "updatedAt": 1766832999000
                    }
                  ]
                }
                """.trimIndent(),
            ) as JsonObject,
        )
        assertEquals(2, bootstrap.points.size)
        assertEquals("alert-default", bootstrap.items.single().id)
        assertEquals("alert.analyze", bootstrap.items.single().point)
        assertEquals("AUTO_APPLY", bootstrap.items.single().policy.mode)
        assertEquals(0.92, bootstrap.items.single().policy.minConfidenceForAutoApply)
        assertEquals("critical", bootstrap.items.single().policy.minSeverityForAutoApply)
        assertEquals(60L, bootstrap.items.single().policy.timeoutSeconds)
        assertEquals(15L, bootstrap.items.single().policy.cooldownSeconds)
        assertEquals(3, bootstrap.items.single().policy.maxConcurrentRuns)
        assertTrue(bootstrap.status.boolOr("enabled"))
    }

    @Test
    fun `Hook 缺失字段使用默认策略且历史记录解析`() {
        val hook = ModelsJson.parseHookDefinition(
            Json.parseToJsonElement("""{"id":"h1","name":"H1","point":"custom.ask"}""") as JsonObject,
        )
        assertEquals("SUGGEST_ONLY", hook.policy.mode)
        assertEquals(0.88, hook.policy.minConfidenceForAutoApply)
        assertEquals(45L, hook.policy.timeoutSeconds)
        assertTrue(hook.enabled)

        val history = ModelsJson.parseHookHistory(
            Json.parseToJsonElement(
                """{"id":"run-1","hookId":"h1","point":"CUSTOM_ASK","agentId":"analyst","sessionId":"s","success":true,"rawResponse":"{\"status\":\"ok\"}","error":"","skippedReason":"","startedAt":1766832999000,"durationMs":820,"stopReason":"end_turn"}""",
            ) as JsonObject,
        )
        assertEquals("custom.ask", history.point)
        assertTrue(history.success)
        assertEquals(820L, history.durationMs)
    }

    @Test
    fun `网络评估与事件解析及严重度映射`() {
        val offender = ModelsJson.parseOffender(
            Json.parseToJsonElement(
                """{"ip":"198.51.100.7","riskScore":91,"riskLevel":"critical","blocked":true,"quarantined":false,"reasons":["短时间连接端口过多"],"metadata":{"connections":120}}""",
            ) as JsonObject,
        )
        assertEquals("198.51.100.7", offender.ip)
        assertEquals(91, offender.riskScore)
        assertEquals("critical", offender.severityKey())
        assertEquals(listOf("短时间连接端口过多"), offender.reasons)
        assertEquals("info", ModelsJson.parseOffender(Json.parseToJsonElement("""{"ip":"1.1.1.1","riskScore":10,"riskLevel":"low"}""") as JsonObject).severityKey())
        assertEquals("critical", ModelsJson.parseOffender(Json.parseToJsonElement("""{"ip":"1.1.1.2","riskScore":0,"riskLevel":"low","quarantined":true}""") as JsonObject).severityKey())
        assertEquals("warning", ModelsJson.parseOffender(Json.parseToJsonElement("""{"ip":"1.1.1.3","riskScore":60,"riskLevel":"high"}""") as JsonObject).severityKey())
        assertEquals("success", ModelsJson.parseOffender(Json.parseToJsonElement("""{"ip":"1.1.1.4","riskScore":0,"riskLevel":"low"}""") as JsonObject).severityKey())

        val incident = ModelsJson.parseIncident(
            Json.parseToJsonElement("""{"source":"port-scan","ip":"198.51.100.7","type":"PORT_SCAN","details":"扫描 22 端口","timestamp":1766832990000,"riskScore":65}""") as JsonObject,
        )
        assertEquals("port-scan", incident.source)
        assertEquals(65, incident.riskScore)
        assertEquals("扫描 22 端口", incident.details)
    }

    @Test
    fun `HookPoints 归一化枚举名与点号 id`() {
        assertEquals("alert.analyze", HookPoints.normalize("ALERT_ANALYZE"))
        assertEquals("alert.analyze", HookPoints.normalize("alert.analyze"))
        assertEquals("alert.autoAction", HookPoints.normalize("ALERT_AUTO_ACTION"))
        assertEquals("diagnostics.test", HookPoints.normalize("DIAGNOSTICS_TEST"))
        assertEquals("unknown.id", HookPoints.normalize("unknown.id"))
        assertEquals("", HookPoints.normalize("  "))
        assertEquals(6, HookPoints.defaultPoints().size)
    }

    @Test
    fun `extractErrorMessage 优先 JSON message 其次 error 最后截断原文`() {
        assertEquals("业务错误", extractErrorMessage("""{"status":"error","message":"业务错误"}""", "fallback"))
        assertEquals("spring error", extractErrorMessage("""{"error":"spring error"}""", "fallback"))
        assertEquals("detail", extractErrorMessage("""{"detail":"detail"}""", "fallback"))
        assertEquals("fallback", extractErrorMessage("", "fallback"))
        assertEquals("plain failure", extractErrorMessage("plain failure", "fallback"))
        val long = "x".repeat(500)
        assertEquals(280, extractErrorMessage(long, "fallback").length)
        assertEquals("{}", JsonObject(emptyMap()).compactText())
        assertEquals(10, kotlinx.serialization.json.JsonPrimitive("y".repeat(40)).compactText(10).length)
        assertNull(ModelsJson.parseOrNull("  "))
        assertEquals("{\"a\":1}", ModelsJson.parseOrNull("{\"a\":1}")?.toString())
    }

    @Test
    fun `解析 Geyser 状态与平台 Geyser 能力字段`() {
        val platforms = ServerModels.parsePlatforms(
            Json.parseToJsonElement(
                """{"items":[
                  {"id":"PAPER","displayName":"Paper","supportsGeyser":true,"supportsFloodgate":true},
                  {"id":"FORGE","displayName":"Forge","supportsGeyser":false,"supportsFloodgate":false}
                ]}""",
            ),
        )
        assertTrue(platforms.first { it.id == "PAPER" }.supportsGeyser)
        assertFalse(platforms.first { it.id == "FORGE" }.supportsGeyser)
        assertFalse(platforms.first { it.id == "FORGE" }.supportsFloodgate)

        val geyser = ServerModels.parseGeyserStatus(
            Json.parseToJsonElement(
                """{
                  "instanceId":"lobby","platform":"FABRIC","gameVersion":"1.21.1",
                  "supported":true,"geyserAvailable":true,"geyserInstalled":true,
                  "geyserVersion":"2.13.4-b705","floodgateSupported":true,
                  "floodgateAvailable":false,"floodgateUnavailableReason":"无兼容版本",
                  "fabricApiRequired":true,"fabricApiInstalled":true,
                  "bedrockPort":19133,"javaPort":25565,"authType":"online",
                  "configPath":"/srv/mods/Geyser-Fabric/config.yml",
                  "installing":false,"installLogs":["[INFO] done"],"warnings":["restart"]
                }""",
            ),
        )
        assertEquals("lobby", geyser.instanceId)
        assertEquals("FABRIC", geyser.platform)
        assertTrue(geyser.supported && geyser.geyserInstalled)
        assertEquals("2.13.4-b705", geyser.geyserVersion)
        assertTrue(geyser.floodgateSupported)
        assertFalse(geyser.floodgateAvailable)
        assertEquals("无兼容版本", geyser.floodgateUnavailableReason)
        assertTrue(geyser.fabricApiRequired && geyser.fabricApiInstalled)
        assertEquals(19133, geyser.bedrockPort)
        assertEquals(25565, geyser.javaPort)
        assertEquals("online", geyser.authType)
        assertEquals(listOf("[INFO] done"), geyser.installLogs)
        assertEquals(listOf("restart"), geyser.warnings)
    }
}
