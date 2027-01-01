package com.aluer.desktop.ui.deployment

import com.aluer.desktop.data.DeploymentModels
import com.aluer.desktop.data.ServerModels
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeploymentModelsTest {
    @Test
    fun `解析 BE 目标兼容性、能力清单与版本`() {
        val json = Json.parseToJsonElement(
            """
            {
              "edition":"BEDROCK","os":"linux","arch":"x86_64",
              "targets":[{
                "id":"BDS","edition":"BEDROCK","displayName":"Bedrock Dedicated Server",
                "description":"official","role":"SERVER","maintenanceStatus":"ACTIVE",
                "compatibility":{
                  "status":"AVAILABLE","summary":"可直接运行","os":"linux","arch":"x86_64",
                  "runtimeKind":"NONE","runtimeRequired":false,"runtimeSources":[],
                  "issues":[{"severity":"WARNING","code":"linux-distro","message":"非 Ubuntu"}]
                },
                "capabilities":{
                  "lifecycle":true,"stdinConsole":true,"logs":true,"configEditing":true,
                  "networkProtection":true,"rcon":false,"agent":false,"plugins":false,
                  "mods":false,"geyser":false,"eulaFile":false
                },
                "versions":[{"version":"1.26.71.1","label":"stable","recommended":true}],
                "recommendedVersion":"1.26.71.1",
                "requiresLicenseAcceptance":true,
                "licenseTitle":"EULA","licenseSummary":"...",
                "notes":["无 RCON","无插件"],"securityNotice":""
              }]
            }
            """.trimIndent(),
        )
        val payload = DeploymentModels.parseTargets(json)
        assertEquals("linux", payload.os)
        assertEquals(1, payload.targets.size)
        val target = payload.targets.single()
        assertEquals("BDS", target.id)
        assertEquals("可用", target.compatibility.statusLabel())
        assertEquals("success", target.compatibility.severityKey())
        assertTrue(target.capabilities.networkProtection)
        assertFalse(target.capabilities.rcon)
        assertFalse(target.capabilities.addonsSupported)
        assertEquals(listOf("生命周期", "控制台", "日志", "配置", "网络保护"), target.capabilities.summaryLabels())
        assertTrue(target.requiresLicenseAcceptance)
        assertTrue(target.compatibility.issues.single().message.contains("Ubuntu"))
    }

    @Test
    fun `解析运行时、构建依赖与部署任务日志`() {
        val runtimes = DeploymentModels.parseRuntimes(
            Json.parseToJsonElement(
                """
                {
                  "target":"ENDSTONE","runtimeKind":"PYTHON","runtimeStorePath":"/data/runtimes",
                  "defaultVersion":"3.12",
                  "system":[{"kind":"PYTHON","version":"3.11.8","path":"/usr/bin/python3","source":"SYSTEM","usable":true,"summary":"Python 3.11"}],
                  "managed":[],
                  "recipe":{
                    "supported":true,"label":"源码构建 CPython","description":"desc","version":"3.12.7","ready":false,
                    "dependencies":[{"name":"make","required":true,"found":false,"hint":"安装 make"}]
                  }
                }
                """.trimIndent(),
            ),
        )
        assertEquals("ENDSTONE", runtimes.target)
        assertTrue(runtimes.system.single().usable)
        assertTrue(runtimes.recipe.supported)
        assertFalse(runtimes.recipe.ready)
        assertEquals("make", runtimes.recipe.dependencies.single().name)
        assertEquals("安装 make", runtimes.recipe.dependencies.single().hint)

        val task = DeploymentModels.parseTask(
            Json.parseToJsonElement(
                """
                {"id":"t1","kind":"INSTALL","target":"BDS","instanceId":"i1","phase":"INSTALLING","status":"RUNNING",
                 "progressPercent":42,"message":"下载中","logs":["line1","line2"],"error":"","startedAt":123}
                """.trimIndent(),
            ),
        )!!
        assertTrue(task.running)
        assertEquals(42, task.progressPercent)
        assertEquals(listOf("line1", "line2"), task.logs)
        val failed = DeploymentModels.parseTask(
            Json.parseToJsonElement("""{"id":"t2","status":"FAILED","error":"boom"}"""),
        )!!
        assertTrue(failed.failed)
        assertTrue(failed.terminal)
    }

    @Test
    fun `旧 JE 实例 JSON 默认 JAVA 并兼容解析 BE 能力字段`() {
        val legacy = ServerModels.parseInstance(Json.parseToJsonElement("""{"id":"s1","name":"Paper","platform":"PAPER"}""").let { it as kotlinx.serialization.json.JsonObject })
        assertEquals("JAVA", legacy.edition)
        assertFalse(legacy.isBedrock)
        assertTrue(legacy.supportsRcon)

        val bedrock = ServerModels.parseInstance(
            Json.parseToJsonElement(
                """
                {"id":"b1","name":"BDS","platform":"BDS","edition":"BEDROCK","bedrockTarget":"BDS",
                 "phase":"READY","serverRunning":true,"serverPort":19132,"rconPort":0,
                 "capabilities":{"networkProtection":true,"rcon":false,"plugins":false},
                 "runtimeKind":"NONE","maintenanceStatus":"ACTIVE"}
                """.trimIndent(),
            ) as kotlinx.serialization.json.JsonObject,
        )
        assertTrue(bedrock.isBedrock)
        assertEquals("BDS", bedrock.bedrockTarget)
        assertTrue(bedrock.isInitialized)
        assertEquals(true, bedrock.capabilities?.networkProtection)
        assertEquals(false, bedrock.capabilities?.rcon)
    }
}
