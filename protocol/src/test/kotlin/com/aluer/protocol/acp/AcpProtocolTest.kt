package com.aluer.protocol.acp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * ACP 协议 DTO 与 JSON-RPC 编解码单元测试。
 *
 * 覆盖信封分类、判别联合体（ContentBlock / SessionUpdate / PermissionOutcome）往返、
 * 握手与会话 DTO 字段命名，确保协议层与任务书要点一致，并锁定前向兼容行为。
 */
class AcpProtocolTest {

    @Test
    fun `json rpc request with numeric id round trips`() {
        val request = JsonRpcRequest(
            id = JsonRpcId.NumberId(42),
            method = AcpMethods.INITIALIZE,
            params = JsonObject(mapOf("protocolVersion" to JsonPrimitive(1)))
        )
        val encoded = JsonRpcCodec.encode(request)
        assertTrue(encoded.contains("\"id\":42"), "数字 id 应保持 JSON 数字类型: $encoded")
        assertFalse(encoded.contains("\"id\":\"42\""), "数字 id 不应被加引号")

        val decoded = JsonRpcCodec.decode(encoded)
        assertInstanceOf(JsonRpcRequest::class.java, decoded)
        val req = decoded as JsonRpcRequest
        assertEquals(JsonRpcId.NumberId(42), req.id)
        assertEquals(AcpMethods.INITIALIZE, req.method)
        assertEquals(1, req.params!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `json rpc request with string id round trips`() {
        val request = JsonRpcRequest(id = JsonRpcId.StringId("req-abc"), method = "mock/echo")
        val encoded = JsonRpcCodec.encode(request)
        assertTrue(encoded.contains("\"id\":\"req-abc\""))
        val decoded = JsonRpcCodec.decode(encoded) as JsonRpcRequest
        assertEquals(JsonRpcId.StringId("req-abc"), decoded.id)
        assertEquals("req-abc", decoded.id.asString())
    }

    @Test
    fun `json rpc notification has no id and is classified correctly`() {
        val notification = JsonRpcNotification(
            method = AcpMethods.SESSION_CANCEL,
            params = AcpJson.encodeToElement(SessionCancelParams.serializer(), SessionCancelParams("s-1"))
        )
        val encoded = JsonRpcCodec.encode(notification)
        assertFalse(encoded.contains("\"id\""), "通知不应包含 id 字段")
        val decoded = JsonRpcCodec.decode(encoded)
        assertInstanceOf(JsonRpcNotification::class.java, decoded)
        assertEquals(AcpMethods.SESSION_CANCEL, (decoded as JsonRpcNotification).method)
    }

    @Test
    fun `json rpc success response round trips and matches request id type`() {
        val response = JsonRpcResponse.success(
            JsonRpcId.StringId("x"),
            buildJsonObject { put("sessionId", "s-1") }
        )
        val encoded = JsonRpcCodec.encode(response)
        val decoded = JsonRpcCodec.decode(encoded) as JsonRpcResponse
        assertEquals(JsonRpcId.StringId("x"), decoded.id)
        assertTrue(decoded.isSuccess)
        assertEquals("s-1", decoded.result!!.jsonObject["sessionId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `json rpc error response preserves code message data`() {
        val response = JsonRpcResponse.failure(
            id = JsonRpcId.NumberId(7),
            code = JsonRpcErrorCodes.INVALID_PARAMS,
            message = "bad params",
            data = buildJsonObject { put("field", "cwd") }
        )
        val encoded = JsonRpcCodec.encode(response)
        val decoded = JsonRpcCodec.decode(encoded) as JsonRpcResponse
        assertFalse(decoded.isSuccess)
        assertEquals(JsonRpcErrorCodes.INVALID_PARAMS, decoded.error!!.code)
        assertEquals("bad params", decoded.error!!.message)
        assertEquals("cwd", decoded.error!!.data!!.jsonObject["field"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parse error response keeps explicit null id`() {
        val encoded = JsonRpcCodec.encode(JsonRpcCodec.parseError("broken"))
        assertTrue(encoded.contains("\"id\":null"), "解析错误响应需要显式 id:null: $encoded")
        assertEquals(JsonRpcErrorCodes.PARSE_ERROR, JsonRpcCodec.decode(encoded).let { (it as JsonRpcResponse).error!!.code })
    }

    @Test
    fun `codec rejects invalid jsonrpc envelope`() {
        assertThrows(JsonRpcParseException::class.java) { JsonRpcCodec.decode("not-json") }
        assertThrows(JsonRpcParseException::class.java) { JsonRpcCodec.decode("""{"jsonrpc":"1.0","id":1,"method":"x"}""") }
        assertThrows(JsonRpcParseException::class.java) { JsonRpcCodec.decode("""{"jsonrpc":"2.0","id":1}""") }
        assertThrows(JsonRpcParseException::class.java) { JsonRpcCodec.decode("""[1,2,3]""") }
    }

    @Test
    fun `initialize params serializes required client capabilities and info`() {
        val params = InitializeParams(
            protocolVersion = ACP_PROTOCOL_VERSION,
            clientCapabilities = ClientCapabilities(
                fs = FileSystemCapabilities(readTextFile = true, writeTextFile = true),
                terminal = true,
                plan = true,
                session = SessionClientCapabilities(
                    configOptions = ConfigOptionsClientCapabilities(boolean = true)
                )
            ),
            clientInfo = AcpImplementation(name = "aluer", title = "Aluer ServerUtility", version = "7.0.0")
        )
        val obj = AcpJson.encodeToElement(InitializeParams.serializer(), params).jsonObject
        assertEquals(1, obj["protocolVersion"]!!.jsonPrimitive.content.toInt())
        val caps = obj["clientCapabilities"]!!.jsonObject
        assertEquals("true", caps["fs"]!!.jsonObject["readTextFile"]!!.jsonPrimitive.content)
        assertEquals("true", caps["fs"]!!.jsonObject["writeTextFile"]!!.jsonPrimitive.content)
        assertEquals("true", caps["terminal"]!!.jsonPrimitive.content)
        assertEquals("true", caps["plan"]!!.jsonPrimitive.content)
        assertEquals(
            "true",
            caps["session"]!!.jsonObject["configOptions"]!!.jsonObject["boolean"]!!.jsonPrimitive.content
        )
        assertEquals("aluer", obj["clientInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("Aluer ServerUtility", obj["clientInfo"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals("7.0.0", obj["clientInfo"]!!.jsonObject["version"]!!.jsonPrimitive.content)
    }

    @Test
    fun `initialize response parses agent capabilities agent info and auth methods`() {
        val raw = """
            {
              "protocolVersion": 1,
              "agentCapabilities": {
                "loadSession": true,
                "promptCapabilities": {"image": true, "audio": false, "embeddedContext": true},
                "mcpCapabilities": {"http": true, "sse": false},
                "sessionCapabilities": {"close": true, "list": true, "resume": false}
              },
              "agentInfo": {"name": "mock-agent", "title": "Mock Agent", "version": "1.0.0"},
              "authMethods": [{"id": "mock-auth", "name": "Mock Auth", "description": "test"}]
            }
        """.trimIndent()
        val result = AcpJson.json.decodeFromString(InitializeResponse.serializer(), raw)
        assertEquals(1, result.protocolVersion)
        assertTrue(result.agentCapabilities!!.loadSession)
        assertTrue(result.agentCapabilities!!.promptCapabilities!!.image)
        assertTrue(result.agentCapabilities!!.promptCapabilities!!.embeddedContext)
        assertTrue(result.agentCapabilities!!.mcpCapabilities!!.http)
        assertTrue(result.agentCapabilities!!.sessionCapabilities!!.close!!.supported)
        assertEquals("mock-agent", result.agentInfo!!.name)
        assertEquals(1, result.authMethods.size)
        assertEquals("mock-auth", result.authMethods[0].id)
    }

    @Test
    fun `session new params and response round trip`() {
        val params = SessionNewParams(
            cwd = "/workspace/project",
            mcpServers = listOf(
                McpServerConfig(
                    name = "local",
                    type = "stdio",
                    command = "npx",
                    args = listOf("-y", "some-server"),
                    env = listOf(AcpEnvVariable("TOKEN", "abc"))
                )
            ),
            additionalDirectories = listOf("/workspace/shared"),
            systemPrompt = "Be careful",
            configOptions = listOf(ConfigOptionSelection("mode", "safe"))
        )
        val encoded = AcpJson.encodeToElement(SessionNewParams.serializer(), params).jsonObject
        assertEquals("/workspace/project", encoded["cwd"]!!.jsonPrimitive.content)
        assertNotNull(encoded["mcpServers"])
        assertTrue(encoded["additionalDirectories"].toString().contains("/workspace/shared"))
        val decoded = AcpJson.json.decodeFromJsonElement(SessionNewParams.serializer(), encoded)
        assertEquals(params, decoded)

        val resp = AcpJson.json.decodeFromString(SessionNewResponse.serializer(), """{"sessionId":"session-1"}""")
        assertEquals("session-1", resp.sessionId)
    }

    @Test
    fun `session prompt params and stop reasons round trip`() {
        val params = SessionPromptParams(
            sessionId = "session-1",
            prompt = listOf(ContentBlock.Text("hello"), ContentBlock.ResourceLink(uri = "file:///a", name = "a"))
        )
        val encoded = AcpJson.encodeToElement(SessionPromptParams.serializer(), params).jsonObject
        assertEquals("session-1", encoded["sessionId"]!!.jsonPrimitive.content)
        val promptArray = encoded["prompt"]!!.let { it as kotlinx.serialization.json.JsonArray }
        assertEquals("text", promptArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("hello", promptArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        val decoded = AcpJson.json.decodeFromJsonElement(SessionPromptParams.serializer(), encoded)
        assertEquals(params, decoded)

        StopReason.ALL.forEach { reason ->
            val resp = SessionPromptResponse(stopReason = reason)
            val obj = AcpJson.encodeToElement(SessionPromptResponse.serializer(), resp).jsonObject
            assertEquals(reason.value, obj["stopReason"]!!.jsonPrimitive.content)
            val back = AcpJson.json.decodeFromJsonElement(SessionPromptResponse.serializer(), obj)
            assertEquals(reason, back.stopReason)
        }
        assertTrue(StopReason.CANCELLED.isCancelled)
        assertFalse(StopReason.END_TURN.isCancelled)
    }

    @Test
    fun `all content block variants round trip through session update`() {
        val blocks: List<ContentBlock> = listOf(
            ContentBlock.Text("plain", annotations = buildJsonObject { put("audience", "user") }),
            ContentBlock.Image(data = "aGVsbG8=", mimeType = "image/png", uri = "file:///x.png"),
            ContentBlock.Audio(data = "YXVkaW8=", mimeType = "audio/wav"),
            ContentBlock.ResourceLink(uri = "file:///a.txt", name = "a.txt", mimeType = "text/plain", title = "A", description = "desc", size = 12),
            ContentBlock.Resource(EmbeddedResource(uri = "file:///b.txt", mimeType = "text/plain", text = "embedded")),
            ContentBlock.Diff(path = "src/A.kt", oldText = "old", newText = "new"),
            ContentBlock.Terminal(terminalId = "term-1"),
            ContentBlock.Session(sessionId = "sub-1"),
            ContentBlock.Unknown(type = "future_kind", raw = buildJsonObject { put("type", "future_kind"); put("foo", "bar") })
        )
        val update = SessionUpdate.ToolCall(
            toolCallId = "tool-1",
            title = "Mixed",
            kind = ToolKind.EDIT,
            status = ToolCallStatus.IN_PROGRESS,
            content = blocks,
            locations = listOf(ToolCallLocation(path = "src/A.kt", line = 10)),
            rawInput = buildJsonObject { put("path", "src/A.kt") }
        )
        val encoded = AcpJson.encodeToElement(SessionUpdate.ToolCall.serializer(), update)
            .jsonObject
        val contentArray = encoded["content"] as kotlinx.serialization.json.JsonArray
        assertEquals(blocks.size, contentArray.size)
        assertEquals("text", contentArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("diff", contentArray[5].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("new", contentArray[5].jsonObject["newText"]!!.jsonPrimitive.content)

        // 通过 SessionUpdate 判别序列化器往返，验证嵌套 ContentBlock 自定义序列化器生效
        val wrapped = buildJsonObject {
            put("sessionUpdate", AcpSessionUpdateTypes.TOOL_CALL)
            encoded.forEach { (k, v) -> put(k, v) }
        }
        val decoded = AcpJson.json.decodeFromJsonElement(SessionUpdate.serializer(), wrapped)
        val tool = decoded as SessionUpdate.ToolCall
        assertEquals(blocks, tool.content)
        assertEquals(ToolKind.EDIT, tool.kind)
        assertEquals(10L, tool.locations[0].line)
    }

    @Test
    fun `content block serializer unwraps official content wrapper`() {
        val raw = """
            {"type":"content","content":{"type":"text","text":"wrapped hello"}}
        """.trimIndent()
        val decoded = AcpJson.json.decodeFromString(ContentBlock.serializer(), raw)
        assertEquals(ContentBlock.Text("wrapped hello"), decoded)
    }

    @Test
    fun `session update discriminator handles every defined variant`() {
        val updates: List<SessionUpdate> = listOf(
            SessionUpdate.AgentMessageChunk(ContentBlock.Text("msg")),
            SessionUpdate.AgentThoughtChunk(ContentBlock.Text("think")),
            SessionUpdate.UserMessageChunk(ContentBlock.Text("user")),
            SessionUpdate.ToolCall(toolCallId = "t1", title = "Run", kind = ToolKind.EXECUTE, status = ToolCallStatus.PENDING),
            SessionUpdate.ToolCallUpdate(toolCallId = "t1", status = ToolCallStatus.COMPLETED, content = listOf(ContentBlock.Text("done"))),
            SessionUpdate.Plan(
                entries = listOf(
                    PlanEntry("Step 1", PlanEntryPriority.HIGH, PlanEntryStatus.COMPLETED),
                    PlanEntry("Step 2", PlanEntryPriority.LOW, PlanEntryStatus.IN_PROGRESS)
                )
            ),
            SessionUpdate.AvailableCommandsUpdate(
                availableCommands = listOf(AvailableCommand("compact", "Compact context", AvailableCommandInput("notes")))
            ),
            SessionUpdate.CurrentModeUpdate("plan"),
            SessionUpdate.ConfigOptionUpdate(
                configOptions = listOf(ConfigOption(id = "model", name = "Model", currentValue = JsonPrimitive("fast")))
            ),
            SessionUpdate.UsageUpdate(used = 120, size = 2000, cost = UsageCost(0.01, "USD")),
            SessionUpdate.Unknown("brand_new_update", buildJsonObject { put("x", "y") })
        )
        updates.forEach { update ->
            val params = SessionUpdateParams(sessionId = "s-1", update = update)
            val encoded = AcpJson.encodeToElement(SessionUpdateParams.serializer(), params).jsonObject
            assertEquals(
                update.sessionUpdateType,
                encoded["update"]!!.jsonObject["sessionUpdate"]!!.jsonPrimitive.content,
                "update 应携带 sessionUpdate 判别字段"
            )
            val decoded = AcpJson.json.decodeFromJsonElement(SessionUpdateParams.serializer(), encoded)
            assertEquals("s-1", decoded.sessionId)
            assertEquals(update.sessionUpdateType, decoded.update.sessionUpdateType)
            assertEquals(update, decoded.update, "变体 ${update.sessionUpdateType} 往返后应保持相等")
        }
    }

    @Test
    fun `tool call update only serializes provided optional fields`() {
        val update = SessionUpdate.ToolCallUpdate(toolCallId = "t1", status = ToolCallStatus.FAILED)
        val encoded = AcpJson.encodeToElement(SessionUpdate.ToolCallUpdate.serializer(), update).jsonObject
        assertEquals("t1", encoded["toolCallId"]!!.jsonPrimitive.content)
        assertEquals("failed", encoded["status"]!!.jsonPrimitive.content)
        assertFalse(encoded.containsKey("title"), "未提供的 title 不应输出")
        assertFalse(encoded.containsKey("content"), "未提供的 content 不应输出为空数组")
        assertFalse(encoded.containsKey("locations"), "未提供的 locations 不应输出为空数组")
    }

    @Test
    fun `permission request and outcomes round trip`() {
        val params = SessionRequestPermissionParams(
            sessionId = "s-1",
            toolCall = AcpToolCallInfo(
                toolCallId = "t1",
                title = "Run command",
                kind = ToolKind.EXECUTE,
                status = ToolCallStatus.IN_PROGRESS
            ),
            options = listOf(
                PermissionOption("opt-1", "Allow once", PermissionOptionKind.ALLOW_ONCE),
                PermissionOption("opt-2", "Reject once", PermissionOptionKind.REJECT_ONCE)
            )
        )
        val encodedParams = AcpJson.encodeToElement(SessionRequestPermissionParams.serializer(), params).jsonObject
        assertEquals("allow_once", encodedParams["options"]!!.let { (it as kotlinx.serialization.json.JsonArray)[0].jsonObject["kind"]!!.jsonPrimitive.content })
        val decodedParams = AcpJson.json.decodeFromJsonElement(SessionRequestPermissionParams.serializer(), encodedParams)
        assertEquals(params, decodedParams)

        val selected = SessionRequestPermissionResponse(RequestPermissionOutcome.Selected("opt-1"))
        val selectedObj = AcpJson.encodeToElement(SessionRequestPermissionResponse.serializer(), selected).jsonObject
        assertEquals("selected", selectedObj["outcome"]!!.jsonObject["outcome"]!!.jsonPrimitive.content)
        assertEquals("opt-1", selectedObj["outcome"]!!.jsonObject["optionId"]!!.jsonPrimitive.content)
        assertEquals(selected, AcpJson.json.decodeFromJsonElement(SessionRequestPermissionResponse.serializer(), selectedObj))

        val cancelled = SessionRequestPermissionResponse(RequestPermissionOutcome.Cancelled)
        val cancelledObj = AcpJson.encodeToElement(SessionRequestPermissionResponse.serializer(), cancelled).jsonObject
        assertEquals("cancelled", cancelledObj["outcome"]!!.jsonObject["outcome"]!!.jsonPrimitive.content)
        assertEquals(cancelled, AcpJson.json.decodeFromJsonElement(SessionRequestPermissionResponse.serializer(), cancelledObj))
    }

    @Test
    fun `fs and terminal DTOs round trip including both wait exit shapes`() {
        val read = ReadTextFileParams(sessionId = "s", path = "/ws/a.txt", line = 2, limit = 5)
        val readBack = AcpJson.json.decodeFromJsonElement(
            ReadTextFileParams.serializer(),
            AcpJson.encodeToElement(ReadTextFileParams.serializer(), read)
        )
        assertEquals(read, readBack)

        val write = WriteTextFileParams(sessionId = "s", path = "/ws/a.txt", content = "data")
        assertEquals(
            write,
            AcpJson.json.decodeFromJsonElement(
                WriteTextFileParams.serializer(),
                AcpJson.encodeToElement(WriteTextFileParams.serializer(), write)
            )
        )

        val create = TerminalCreateParams(
            sessionId = "s",
            command = "echo",
            args = listOf("hi"),
            cwd = "/ws",
            env = listOf(AcpEnvVariable("A", "1")),
            outputByteLimit = 1024
        )
        assertEquals(
            create,
            AcpJson.json.decodeFromJsonElement(
                TerminalCreateParams.serializer(),
                AcpJson.encodeToElement(TerminalCreateParams.serializer(), create)
            )
        )
        val output = TerminalOutputResponse(
            output = "hi\n",
            truncated = false,
            exitStatus = TerminalExitStatus(exitCode = 0)
        )
        assertEquals(
            output,
            AcpJson.json.decodeFromJsonElement(
                TerminalOutputResponse.serializer(),
                AcpJson.encodeToElement(TerminalOutputResponse.serializer(), output)
            )
        )

        val nested = AcpJson.json.decodeFromString(
            TerminalWaitForExitResponse.serializer(),
            """{"exitStatus":{"exitCode":3,"signal":"SIGTERM"}}"""
        )
        assertEquals(3, nested.resolvedExitStatus()!!.exitCode)
        val flat = AcpJson.json.decodeFromString(
            TerminalWaitForExitResponse.serializer(),
            """{"exitCode":0}"""
        )
        assertEquals(0, flat.resolvedExitStatus()!!.exitCode)
    }

    @Test
    fun `elicitation and authenticate DTOs round trip`() {
        val auth = AuthenticateParams("mock-auth")
        assertEquals(
            auth,
            AcpJson.json.decodeFromJsonElement(
                AuthenticateParams.serializer(),
                AcpJson.encodeToElement(AuthenticateParams.serializer(), auth)
            )
        )
        val elicit = ElicitationCreateParams(
            sessionId = "s",
            message = "Need input",
            requestedSchema = buildJsonObject { put("type", "object") }
        )
        assertEquals(
            elicit,
            AcpJson.json.decodeFromJsonElement(
                ElicitationCreateParams.serializer(),
                AcpJson.encodeToElement(ElicitationCreateParams.serializer(), elicit)
            )
        )
        val resp = ElicitationCreateResponse(action = "accept", content = buildJsonObject { put("answer", "yes") })
        assertEquals(
            resp,
            AcpJson.json.decodeFromJsonElement(
                ElicitationCreateResponse.serializer(),
                AcpJson.encodeToElement(ElicitationCreateResponse.serializer(), resp)
            )
        )
    }

    @Test
    fun `initialize response accepts object and boolean session capabilities`() {
        // 真实 claude-code-acp 0.16.1 的 initialize 响应：会话能力为对象（存在即支持）
        val claudeCode = """
            {
              "protocolVersion": 1,
              "agentCapabilities": {
                "promptCapabilities": {"image": true, "embeddedContext": true},
                "mcpCapabilities": {"http": true, "sse": true},
                "loadSession": true,
                "sessionCapabilities": {"fork": {}, "list": {}, "resume": {}}
              },
              "agentInfo": {"name": "@zed-industries/claude-code-acp", "title": "Claude Code", "version": "0.16.1"},
              "authMethods": [{"description": "Run claude /login in the terminal", "name": "Log in with Claude Code", "id": "claude-login"}]
            }
        """.trimIndent()
        val parsed = AcpJson.json.decodeFromString(InitializeResponse.serializer(), claudeCode)
        assertEquals(1, parsed.protocolVersion)
        val caps = parsed.agentCapabilities!!
        assertTrue(caps.loadSession)
        assertEquals(true, caps.promptCapabilities?.image)
        assertEquals(true, caps.promptCapabilities?.embeddedContext)
        val session = caps.sessionCapabilities!!
        assertEquals(true, session.list?.supported)
        assertEquals(true, session.fork?.supported)
        assertEquals(true, session.resume?.supported)
        assertNull(session.close)
        assertEquals("claude-login", parsed.authMethods.single().id)

        // 兼容旧适配器使用的布尔写法
        val legacy = """{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"list":true,"resume":false}}}"""
        val legacySession = AcpJson.json.decodeFromString(InitializeResponse.serializer(), legacy)
            .agentCapabilities!!.sessionCapabilities!!
        assertEquals(true, legacySession.list?.supported)
        assertEquals(false, legacySession.resume?.supported)
    }

    @Test
    fun `unknown fields in agent payloads are ignored`() {
        val raw = """
            {"protocolVersion":1,"futureField":"x","agentCapabilities":{"loadSession":false,"extra":123}}
        """.trimIndent()
        val parsed = AcpJson.json.decodeFromString(InitializeResponse.serializer(), raw)
        assertEquals(1, parsed.protocolVersion)
        assertFalse(parsed.agentCapabilities!!.loadSession)
        assertNull(parsed.agentInfo)
    }
}
