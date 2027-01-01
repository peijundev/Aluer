package com.aluer.server.acp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 引擎侧 ACP 集成测试使用的 Mock ACP Agent 子进程。
 *
 * <p>WHY：端到端验证 AcpEngineService → AcpProcessManager → StdioJsonRpcTransport → AcpClient
 * 的完整链路，不依赖本机安装真实 claude-code-acp/codex-acp。按行读取 JSON-RPC 请求，
 * 支持 initialize、session/new、session/prompt、session/cancel，并在 prompt 时先发送
 * session/update 的 agent_message_chunk 通知再返回 stopReason。</p>
 */
object MockAcpAdapterMain {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @JvmStatic
    fun main(args: Array<String>) {
        val sessionId = "mock-session-1"
        generateSequence(::readLine).forEach { line ->
            if (line.isBlank()) return@forEach
            val message = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEach
            val id = message["id"]
            val method = message["method"]?.jsonPrimitive?.contentOrNull()
            when (method) {
                "initialize" -> respond(id, buildJsonObject {
                    put("protocolVersion", 1)
                    put("agentCapabilities", buildJsonObject {
                        put("loadSession", false)
                    })
                    put("agentInfo", buildJsonObject {
                        put("name", "mock-acp-adapter")
                        put("title", "Mock ACP Adapter")
                        put("version", "1.0.0")
                    })
                    put("authMethods", kotlinx.serialization.json.JsonArray(emptyList()))
                })
                "authenticate" -> respond(id, buildJsonObject {})
                "session/new" -> respond(id, buildJsonObject { put("sessionId", sessionId) })
                "session/load" -> respond(id, buildJsonObject {})
                "session/prompt" -> {
                    val promptText = extractPromptText(message).ifBlank { "empty" }
                    if (promptText.contains("call-terminal")) {
                        // 模拟 Agent 越过权限回调客户端执行终端命令，验证客户端能力声明与拒绝行为
                        val request = buildJsonObject {
                            put("jsonrpc", "2.0")
                            put("id", "mock-terminal-1")
                            put("method", "terminal/create")
                            put("params", buildJsonObject {
                                put("sessionId", sessionId)
                                put("command", "echo")
                                put("args", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("hi"))))
                            })
                        }
                        emit(request)
                        val responseLine = readLine()
                        val response = responseLine?.let {
                            runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull()
                        }
                        val errorMessage = response
                            ?.get("error")?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull()
                            ?: "no-error"
                        notifyUpdate(sessionId, "terminal-result:$errorMessage")
                    } else {
                        notifyUpdate(sessionId, "mock-reply:$promptText")
                    }
                    respond(id, buildJsonObject { put("stopReason", "end_turn") })
                }
                "session/cancel" -> {
                    // 通知无 id，无需响应
                }
                else -> {
                    if (id != null) respondError(id, -32601, "method not found: $method")
                }
            }
        }
    }

    private fun extractPromptText(message: JsonObject): String {
        val prompt = message["params"]?.jsonObject?.get("prompt") as? kotlinx.serialization.json.JsonArray ?: return ""
        return prompt.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            if (obj["type"]?.jsonPrimitive?.contentOrNull() == "text") {
                obj["text"]?.jsonPrimitive?.contentOrNull()
            } else {
                null
            }
        }.joinToString("\n")
    }

    private fun notifyUpdate(sessionId: String, text: String) {
        val notification = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "session/update")
            put("params", buildJsonObject {
                put("sessionId", sessionId)
                put("update", buildJsonObject {
                    put("sessionUpdate", "agent_message_chunk")
                    put("content", buildJsonObject {
                        put("type", "text")
                        put("text", text)
                    })
                })
            })
        }
        emit(notification)
    }

    private fun respond(id: JsonElement?, result: JsonObject) {
        val response = buildJsonObject {
            put("jsonrpc", "2.0")
            if (id != null) put("id", id)
            put("result", result)
        }
        emit(response)
    }

    private fun respondError(id: JsonElement, code: Int, message: String) {
        val response = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        }
        emit(response)
    }

    private fun emit(obj: JsonObject) {
        println(json.encodeToString(JsonObject.serializer(), obj))
        System.out.flush()
    }

    private fun JsonPrimitive.contentOrNull(): String? = content.takeIf { it.isNotEmpty() }
}
