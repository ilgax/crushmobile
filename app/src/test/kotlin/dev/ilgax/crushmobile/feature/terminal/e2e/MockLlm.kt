package dev.ilgax.crushmobile.feature.terminal.e2e

import dev.ilgax.crushmobile.api.*

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Minimal OpenAI-compatible `/v1/chat/completions` streaming mock.
 *
 * Crush sends two kinds of request to it: a title-generation call or a compaction
 * checkpoint (no `tools`) answered with a fixed text ("Mock title"), and the agent turns (with `tools`) answered by
 * [script].
 */
class MockLlm(var script: (body: JsonObject, agentIndex: Int) -> Reply) : Closeable {
    sealed interface Reply {
        data class Text(val text: String) : Reply
        data class ToolCall(val name: String, val argumentsJson: String, val id: String = "call_mock_1") : Reply
    }

    val agentRequests = CopyOnWriteArrayList<JsonObject>()

    /** Requests without `tools`: title generation and compaction checkpoints. */
    val plainRequests = CopyOnWriteArrayList<JsonObject>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}/v1"

    init {
        server.executor = Executors.newCachedThreadPool { r -> Thread(r, "mock-llm").apply { isDaemon = true } }
        server.createContext("/v1/chat/completions") { ex -> handle(ex) }
        server.createContext("/") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        server.start()
    }

    private fun handle(ex: HttpExchange) {
        val body = CrushJson.parseToJsonElement(ex.requestBody.readBytes().decodeToString()).jsonObject
        val isAgent = (body["tools"] as? JsonArray)?.isNotEmpty() == true
        val reply: Reply = if (isAgent) {
            val idx = agentRequests.size
            agentRequests.add(body)
            script(body, idx)
        } else {
            plainRequests.add(body)
            Reply.Text("Mock title")
        }
        ex.responseHeaders.add("Content-Type", "text/event-stream")
        ex.sendResponseHeaders(200, 0) // chunked
        ex.responseBody.use { out ->
            fun send(o: JsonObject) { out.write("data: $o\n\n".toByteArray()); out.flush() }
            val base = { choice: JsonObject, usage: Boolean ->
                buildJsonObject {
                    put("id", "chatcmpl-mock"); put("object", "chat.completion.chunk"); put("created", 1); put("model", "mock-model")
                    putJsonArray("choices") { add(choice) }
                    if (usage) putJsonObject("usage") { put("prompt_tokens", 5); put("completion_tokens", 3); put("total_tokens", 8) }
                }
            }
            fun choice(delta: JsonObject, finish: String?) = buildJsonObject {
                put("index", 0); put("delta", delta)
                if (finish == null) put("finish_reason", kotlinx.serialization.json.JsonNull) else put("finish_reason", finish)
            }
            when (reply) {
                is Reply.Text -> {
                    val half = reply.text.length / 2
                    send(base(choice(buildJsonObject { put("role", "assistant"); put("content", reply.text.substring(0, half)) }, null), false))
                    send(base(choice(buildJsonObject { put("content", reply.text.substring(half)) }, null), false))
                    send(base(choice(buildJsonObject { }, "stop"), true))
                }
                is Reply.ToolCall -> {
                    fun tc(args: String, withHead: Boolean) = buildJsonObject {
                        if (withHead) put("role", "assistant")
                        putJsonArray("tool_calls") {
                            add(buildJsonObject {
                                put("index", 0)
                                if (withHead) { put("id", reply.id); put("type", "function") }
                                putJsonObject("function") {
                                    if (withHead) put("name", reply.name)
                                    put("arguments", args)
                                }
                            })
                        }
                    }
                    send(base(choice(tc("", true), null), false))
                    send(base(choice(tc(reply.argumentsJson, false), null), false))
                    send(base(choice(buildJsonObject { }, "tool_calls"), true))
                }
            }
            out.write("data: [DONE]\n\n".toByteArray()); out.flush()
        }
    }

    override fun close() = server.stop(0)
}

/** True if any message in the chat-completions request [body] has the given role. */
fun hasRole(body: JsonObject, role: String): Boolean =
    body["messages"]!!.jsonArray.any { it.jsonObject["role"]?.jsonPrimitive?.content == role }

