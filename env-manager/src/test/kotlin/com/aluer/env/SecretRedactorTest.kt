package com.aluer.env

import com.aluer.protocol.env.AcpAgentConfig
import com.aluer.protocol.env.AcpAdapterPreset
import com.aluer.protocol.env.AcpPermissionMode
import com.aluer.protocol.env.EngineAuthMode
import com.aluer.protocol.env.EngineConfig
import com.aluer.protocol.env.EnvConfig
import com.aluer.protocol.env.EnvironmentProfile
import com.aluer.protocol.env.EnvironmentProfileJson
import com.aluer.protocol.env.McpServerConfig
import com.aluer.protocol.env.McpTransport
import com.aluer.protocol.env.MinecraftConfig
import com.aluer.protocol.env.RconConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SecretRedactor 单元测试：敏感键名识别、Map/JSON/文本/Profile 脱敏与明文不泄露断言。
 */
class SecretRedactorTest {

    private val redactor = SecretRedactor()
    private val mask = SecretRedactor.DEFAULT_MASK

    @Test
    fun `sensitive key detection handles common naming styles without false positives`() {
        // 正向：常见敏感命名风格
        listOf(
            "API_TOKEN",
            "apiToken",
            "mySecret",
            "DB_PASSWORD",
            "db-password",
            "PWD",
            "ACCESS_KEY",
            "accessKey",
            "AUTHORIZATION",
            "clientCredentials",
            "PASSPHRASE",
            "apiKey"
        ).forEach { key ->
            assertTrue(redactor.isSensitiveKey(key), "应判定为敏感键：$key")
        }

        // 反向：普通词元与引用类字段不应脱敏
        listOf(
            "MONKEY",
            "KEYBOARD",
            "USERNAME",
            "SERVER_PORT",
            "HOST",
            "tokenRef",
            "secretRefs",
            "passwordRef",
            "plainValue"
        ).forEach { key ->
            assertFalse(redactor.isSensitiveKey(key), "不应判定为敏感键：$key")
        }
    }

    @Test
    fun `redactMap masks sensitive keys explicit refs and secret values in values`() {
        val input = linkedMapOf(
            "API_TOKEN" to "tok-123",
            "CUSTOM_CRED" to "cred-456",
            "DATABASE_URL" to "postgres://user:tok-123@db/aluer",
            "PLAIN" to "visible",
            "SECRET_REFS" to "API_TOKEN"
        )

        val redacted = redactor.redactMap(input, secretRefs = listOf("custom_cred"), secretValues = listOf("tok-123"))

        assertEquals(mask, redacted["API_TOKEN"])
        assertEquals(mask, redacted["CUSTOM_CRED"])
        assertEquals("postgres://user:$mask@db/aluer", redacted["DATABASE_URL"])
        assertEquals("visible", redacted["PLAIN"])
        assertEquals("API_TOKEN", redacted["SECRET_REFS"])
        assertEquals(listOf("API_TOKEN", "CUSTOM_CRED", "DATABASE_URL", "PLAIN", "SECRET_REFS"), redacted.keys.toList())
    }

    @Test
    fun `redactJson recursively masks nested keys and embedded secret values`() {
        val raw = """
            {
              "name": "demo",
              "apiToken": "tok-abc",
              "nested": {
                "password": "p@ss",
                "note": "connected with tok-abc",
                "list": [
                  {"secretKey": "s1"},
                  {"value": 42},
                  "plain text"
                ]
              },
              "credentials": {"user": "a", "pass": "b"},
              "tokenRef": "ENV_TOKEN",
              "enabled": true
            }
        """.trimIndent()

        val redactedJson = redactor.redactJson(raw, secretValues = listOf("tok-abc"))
        val root = Json.parseToJsonElement(redactedJson).jsonObject

        assertEquals("demo", root["name"]!!.jsonPrimitive.content)
        assertEquals(mask, root["apiToken"]!!.jsonPrimitive.content)
        assertEquals(mask, root["nested"]!!.jsonObject["password"]!!.jsonPrimitive.content)
        assertEquals("connected with $mask", root["nested"]!!.jsonObject["note"]!!.jsonPrimitive.content)
        assertEquals(mask, root["credentials"]!!.jsonPrimitive.content)
        // tokenRef 是引用名，保持原值
        assertEquals("ENV_TOKEN", root["tokenRef"]!!.jsonPrimitive.content)
        assertEquals(true, root["enabled"]!!.jsonPrimitive.content.toBoolean())

        val list = root["nested"]!!.jsonObject["list"] as JsonArray
        assertEquals(mask, (list[0] as JsonObject)["secretKey"]!!.jsonPrimitive.content)
        assertEquals("42", (list[1] as JsonObject)["value"]!!.jsonPrimitive.content)
        assertEquals("plain text", (list[2] as JsonPrimitive).content)
        assertFalse(redactedJson.contains("tok-abc"))
        assertFalse(redactedJson.contains("p@ss"))
    }

    @Test
    fun `redactJson falls back to text redaction on invalid json`() {
        val broken = """{"apiToken": "tok-broken", "note": "oops"""

        val redacted = redactor.redactJson(broken, secretValues = listOf("tok-broken"))

        assertFalse(redacted.contains("tok-broken"))
        assertTrue(redacted.contains(mask))
    }

    @Test
    fun `redactText masks env assignments json yaml bearer and known secrets`() {
        val text = listOf(
            "API_TOKEN=tok-123",
            "DB_PASSWORD=\"p a s s\"",
            "export RCON_PASSWORD='rcon-pass'",
            "cmd --token=cmd-token --host=localhost",
            "GET /api?apiKey=query-key&page=1",
            "{\"clientSecret\": \"json-secret\", \"normal\": 1}",
            "  apiKey: yaml-secret",
            "Authorization: Bearer eyJhbGciOi.payload.sig",
            "Authorization: Basic dXNlcjpwYXNz",
            "using Bearer standalone-bearer-token in log",
            "plain log line with tok-123 inside"
        ).joinToString("\n")

        val redacted = redactor.redactText(text, secretValues = listOf("tok-123"))
        val lines = redacted.split("\n")

        assertEquals("API_TOKEN=$mask", lines[0])
        assertEquals("DB_PASSWORD=\"$mask\"", lines[1])
        assertEquals("export RCON_PASSWORD='$mask'", lines[2])
        assertEquals("cmd --token=$mask --host=localhost", lines[3])
        assertEquals("GET /api?apiKey=$mask&page=1", lines[4])
        assertEquals("{\"clientSecret\": \"$mask\", \"normal\": 1}", lines[5])
        assertEquals("  apiKey: $mask", lines[6])
        // Authorization 键名命中敏感规则，整个值被替换为掩码
        assertEquals("Authorization: $mask", lines[7])
        assertEquals("Authorization: $mask", lines[8])
        // 没有敏感键名的 Bearer 令牌由专用规则脱敏
        assertEquals("using Bearer $mask in log", lines[9])
        assertEquals("plain log line with $mask inside", lines[10])
        listOf(
            "tok-123", "p a s s", "rcon-pass", "cmd-token", "query-key",
            "json-secret", "yaml-secret", "eyJhbGciOi", "dXNlcjpwYXNz", "standalone-bearer-token"
        ).forEach {
            assertFalse(redacted.contains(it), "文本中不应残留明文：$it")
        }
    }

    @Test
    fun `redactText leaves non sensitive text unchanged`() {
        val text = "host: 127.0.0.1\nport=8080\nurl: http://localhost:8080/api\nstatus: ok"

        assertEquals(text, redactor.redactText(text))
    }

    @Test
    fun `redactText respects explicit secret refs even for unusual key names`() {
        val text = "MY_UNUSUAL_NAME=abc123\nOTHER=keep"

        val redacted = redactor.redactText(text, secretRefs = listOf("MY_UNUSUAL_NAME"))

        assertEquals("MY_UNUSUAL_NAME=$mask\nOTHER=keep", redacted)
    }

    @Test
    fun `redactProfile masks env maps and keeps references`() {
        val profile = EnvironmentProfile(
            id = "redact-test",
            name = "脱敏测试",
            description = "连接串 postgres://user:tok-profile@db，令牌 tok-profile",
            engine = EngineConfig(
                baseUrl = "http://localhost:8080/?token=tok-profile",
                authMode = EngineAuthMode.BEARER,
                tokenRef = "ALUER_ENGINE_TOKEN"
            ),
            env = EnvConfig(
                vars = mapOf(
                    "ALUER_ENGINE_TOKEN" to "tok-profile",
                    "RCON_PASSWORD" to "rcon-secret",
                    "CUSTOM_KEY_NAME" to "custom-secret",
                    "NORMAL" to "normal-value"
                ),
                secretRefs = listOf("CUSTOM_KEY_NAME")
            ),
            mcpServers = listOf(
                McpServerConfig(
                    name = "fs",
                    transport = McpTransport.STDIO,
                    command = "node",
                    args = listOf("--token=tok-profile"),
                    env = mapOf("MCP_TOKEN" to "mcp-secret", "MODE" to "ro")
                )
            ),
            acpAgents = listOf(
                AcpAgentConfig(
                    id = "agent",
                    name = "agent",
                    adapterPreset = AcpAdapterPreset.CUSTOM,
                    command = "/bin/agent",
                    args = listOf("--api-key=tok-profile"),
                    envVars = mapOf("ANTHROPIC_API_KEY" to "anthropic-secret", "LANG" to "C.UTF-8"),
                    permissionMode = AcpPermissionMode.READ_ONLY
                )
            ),
            minecraft = MinecraftConfig(
                serverDir = "/opt/minecraft",
                rcon = RconConfig(host = "127.0.0.1", port = 25575, passwordRef = "RCON_PASSWORD")
            )
        )

        val redacted = redactor.redactProfile(profile, secretValues = listOf("tok-profile"))

        assertEquals("ALUER_ENGINE_TOKEN", redacted.engine.tokenRef)
        assertEquals("RCON_PASSWORD", redacted.minecraft.rcon.passwordRef)
        assertEquals(listOf("CUSTOM_KEY_NAME"), redacted.env.secretRefs)
        assertEquals(mask, redacted.env.vars["ALUER_ENGINE_TOKEN"])
        assertEquals(mask, redacted.env.vars["RCON_PASSWORD"])
        assertEquals(mask, redacted.env.vars["CUSTOM_KEY_NAME"])
        assertEquals("normal-value", redacted.env.vars["NORMAL"])
        assertEquals(mask, redacted.mcpServers.first().env["MCP_TOKEN"])
        assertEquals("ro", redacted.mcpServers.first().env["MODE"])
        assertEquals(mask, redacted.acpAgents.first().envVars["ANTHROPIC_API_KEY"])
        assertEquals("C.UTF-8", redacted.acpAgents.first().envVars["LANG"])

        val encoded = EnvironmentProfileJson.encode(redacted)
        listOf("tok-profile", "rcon-secret", "custom-secret", "mcp-secret", "anthropic-secret").forEach {
            assertFalse(encoded.contains(it), "脱敏后的 Profile 不应包含明文：$it")
        }
        // 变量名引用仍需保留
        assertTrue(encoded.contains("ALUER_ENGINE_TOKEN"))
        assertTrue(encoded.contains("RCON_PASSWORD"))
        // 非敏感值保持可读
        assertTrue(encoded.contains("normal-value"))
    }

    @Test
    fun `isRedactionMask only matches the configured mask`() {
        assertTrue(redactor.isRedactionMask(SecretRedactor.DEFAULT_MASK))
        assertTrue(redactor.isRedactionMask("  $mask  "))
        assertFalse(redactor.isRedactionMask("real-secret"))
        assertFalse(redactor.isRedactionMask(""))
    }

    @Test
    fun `mergeRedactedProfile keeps stored secrets when redacted profile is saved back`() {
        val original = mergeTestProfile()
        val redacted = redactor.redactProfile(original, secretValues = listOf("tok-profile"))
        // 模拟管理端在脱敏结果上改了普通字段后回存
        val edited = redacted.copy(
            name = "用户改了名字",
            env = redacted.env.copy(vars = redacted.env.vars + ("NORMAL" to "changed")),
            acpAgents = redacted.acpAgents.map { it.copy(envVars = it.envVars + ("LANG" to "en_US.UTF-8")) }
        )

        val merged = redactor.mergeRedactedProfile(edited, original)

        assertEquals("用户改了名字", merged.name)
        assertEquals("changed", merged.env.vars["NORMAL"])
        assertEquals("tok-profile", merged.env.vars["ALUER_ENGINE_TOKEN"])
        assertEquals("rcon-secret", merged.env.vars["RCON_PASSWORD"])
        assertEquals("mcp-secret", merged.mcpServers.first().env["MCP_TOKEN"])
        assertEquals("ro", merged.mcpServers.first().env["MODE"])
        assertEquals(listOf("--token=tok-profile"), merged.mcpServers.first().args)
        assertEquals("anthropic-secret", merged.acpAgents.first().envVars["ANTHROPIC_API_KEY"])
        assertEquals("en_US.UTF-8", merged.acpAgents.first().envVars["LANG"])
        assertEquals("http://localhost:8080/?token=tok-profile", merged.engine.baseUrl)
        assertTrue(merged.description.contains("tok-profile"))
    }

    @Test
    fun `mergeRedactedProfile allows explicit clear removal and new entries`() {
        val original = mergeTestProfile()
        val incoming = original.copy(
            env = original.env.copy(
                vars = mapOf("ALUER_ENGINE_TOKEN" to "", "NEW_TOKEN" to "new-secret")
            ),
            mcpServers = emptyList(),
            acpAgents = listOf(
                AcpAgentConfig(id = "new-agent", command = "/bin/new", envVars = mapOf("NEW_KEY" to mask))
            )
        )

        val merged = redactor.mergeRedactedProfile(incoming, original)

        assertEquals("", merged.env.vars["ALUER_ENGINE_TOKEN"])
        assertEquals("new-secret", merged.env.vars["NEW_TOKEN"])
        assertTrue(merged.mcpServers.isEmpty())
        assertEquals(1, merged.acpAgents.size)
        // 新 Agent 没有旧值可合并，原样保留
        assertEquals(mask, merged.acpAgents.first().envVars["NEW_KEY"])
    }

    @Test
    fun `mergeRedactedProfile returns incoming when no existing profile`() {
        val incoming = mergeTestProfile()
        assertEquals(incoming, redactor.mergeRedactedProfile(incoming, null))
    }

    private fun mergeTestProfile(): EnvironmentProfile = EnvironmentProfile(
        id = "merge-test",
        name = "合并测试",
        description = "连接串 postgres://user:tok-profile@db，令牌 tok-profile",
        engine = EngineConfig(
            baseUrl = "http://localhost:8080/?token=tok-profile",
            authMode = EngineAuthMode.BEARER,
            tokenRef = "ALUER_ENGINE_TOKEN"
        ),
        env = EnvConfig(
            vars = mapOf(
                "ALUER_ENGINE_TOKEN" to "tok-profile",
                "RCON_PASSWORD" to "rcon-secret",
                "NORMAL" to "normal-value"
            ),
            secretRefs = listOf("ALUER_ENGINE_TOKEN", "RCON_PASSWORD")
        ),
        mcpServers = listOf(
            McpServerConfig(
                name = "fs",
                transport = McpTransport.STDIO,
                command = "node",
                args = listOf("--token=tok-profile"),
                env = mapOf("MCP_TOKEN" to "mcp-secret", "MODE" to "ro")
            )
        ),
        acpAgents = listOf(
            AcpAgentConfig(
                id = "agent",
                name = "agent",
                adapterPreset = AcpAdapterPreset.CUSTOM,
                command = "/bin/agent",
                args = listOf("--api-key=tok-profile"),
                envVars = mapOf("ANTHROPIC_API_KEY" to "anthropic-secret", "LANG" to "C.UTF-8"),
                permissionMode = AcpPermissionMode.READ_ONLY
            )
        )
    )
}
