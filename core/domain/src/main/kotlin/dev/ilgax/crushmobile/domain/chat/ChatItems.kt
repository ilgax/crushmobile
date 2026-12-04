package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.ToolCall
import dev.ilgax.crushmobile.api.model.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

public enum class ToolStatus { Streaming, AwaitingPermission, Running, Done, Failed, Cancelled }

/** A tool call as the chat card shows it. */
public data class ToolItem(
    val callId: String,
    val name: String,
    /** Short, human line for the collapsed card (command, path, pattern...). */
    val summary: String,
    val status: ToolStatus,
    /** Pretty input, shown when expanded and no diff is available. */
    val input: String,
    /** Final result text, or the live output while running. */
    val output: String?,
    val diff: Diff?,
    val file: String?,
)

public sealed interface Block {
    public data class Text(val text: String) : Block
    public data class Reasoning(val text: String, val finished: Boolean, val durationMs: Long?) : Block
    public data class Tool(val tool: ToolItem) : Block
}

public sealed interface ChatItem {
    public val key: String

    public data class User(override val key: String, val text: String, val attachments: List<String>) : ChatItem
    public data class Assistant(
        override val key: String,
        val blocks: List<Block>,
        /** The message is still being produced (no finish part yet). */
        val streaming: Boolean,
        val model: String?,
        /** Why it ended, when abnormally (`error`, `canceled`, `permission_denied`) plus any message. */
        val problem: String?,
    ) : ChatItem
}

/** Turns raw messages (user / assistant / tool roles) into the cards the chat shows. */
public object ChatItems {
    public fun build(
        messages: List<Message>,
        toolOutput: Map<String, String> = emptyMap(),
        permissions: List<PermissionRequest> = emptyList(),
    ): List<ChatItem> {
        val results = HashMap<String, ToolResult>()
        for (m in messages) for (p in m.parts) if (p is ContentPart.ToolResultPart) results[p.value.toolCallId] = p.value
        val awaiting = permissions.map { it.toolCallId }.toSet()
        val out = ArrayList<ChatItem>()
        for (m in messages) {
            when (m.role) {
                "user" -> {
                    val text = m.parts.filterIsInstance<ContentPart.Text>().joinToString("\n") { it.value.text }
                    val files = m.parts.filterIsInstance<ContentPart.Binary>().map { it.value.path.ifBlank { "attachment" } }
                    if (text.isNotBlank() || files.isNotEmpty()) out += ChatItem.User(m.id, text, files)
                }
                "assistant" -> assistant(m, results, toolOutput, awaiting)?.let { out += it }
            }
        }
        return out
    }

    private fun assistant(m: Message, results: Map<String, ToolResult>, live: Map<String, String>, awaiting: Set<String>): ChatItem.Assistant? {
        val finish = m.parts.firstNotNullOfOrNull { (it as? ContentPart.FinishPart)?.value }
        val blocks = ArrayList<Block>()
        for (p in m.parts) {
            when (p) {
                is ContentPart.Reasoning -> if (p.value.thinking.isNotBlank()) {
                    val v = p.value
                    blocks += Block.Reasoning(v.thinking, v.finishedAt != null && v.finishedAt != 0L, duration(v.startedAt, v.finishedAt))
                }
                is ContentPart.Text -> if (p.value.text.isNotBlank() && p.value.hidden != true) blocks += Block.Text(p.value.text)
                is ContentPart.ToolCallPart -> blocks += Block.Tool(tool(p.value, results[p.value.id], live[p.value.id], p.value.id in awaiting, finish?.reason))
                else -> {}
            }
        }
        val reason = finish?.reason
        val problem = when (reason) {
            "error" -> listOfNotNull("Failed", finish.message, finish.details).joinToString(": ").ifBlank { "Failed" }
            "canceled" -> "Cancelled"
            "permission_denied" -> "Permission denied"
            else -> null
        }
        if (blocks.isEmpty() && problem == null && finish != null) return null // an empty finished turn: nothing to show
        return ChatItem.Assistant(m.id, blocks, streaming = finish == null, model = m.modelName ?: m.model.ifBlank { null }, problem = problem)
    }

    private fun duration(start: Long?, end: Long?): Long? =
        if (start != null && end != null && start > 0 && end >= start) (end - start) * 1000 else null // Crush stores seconds

    private fun tool(call: ToolCall, result: ToolResult?, live: String?, awaiting: Boolean, finishReason: String?): ToolItem {
        val input = parseInput(call.input)
        val status = when {
            result != null -> if (result.isError) ToolStatus.Failed else ToolStatus.Done
            awaiting -> ToolStatus.AwaitingPermission
            finishReason == "canceled" || finishReason == "permission_denied" || finishReason == "error" -> ToolStatus.Cancelled
            call.finished != true -> ToolStatus.Streaming
            else -> ToolStatus.Running
        }
        val file = input.str("file_path") ?: input.str("path")
        return ToolItem(
            callId = call.id, name = call.name, summary = summary(call.name, input, call.input), status = status,
            input = prettyInput(call.input), output = result?.content?.takeIf { it.isNotBlank() } ?: live,
            diff = diffFor(call.name, input, result), file = file,
        )
    }

    private fun JsonObject?.str(k: String): String? = (this?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun parseInput(s: String): JsonObject? =
        runCatching { CrushJson.parseToJsonElement(s).jsonObject }.getOrNull()

    private fun prettyInput(s: String): String =
        runCatching { PRETTY.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), CrushJson.parseToJsonElement(s)) }.getOrDefault(s)

    private val PRETTY = kotlinx.serialization.json.Json { prettyPrint = true }

    private fun summary(name: String, input: JsonObject?, raw: String): String {
        fun first(vararg keys: String) = keys.firstNotNullOfOrNull { input.str(it) }
        return when (name) {
            "bash" -> input.str("description")?.let { d -> d } ?: first("command") ?: ""
            "view", "edit", "multiedit", "write", "ls", "lsp_diagnostics" -> first("file_path", "path") ?: ""
            "grep", "glob" -> first("pattern") ?: ""
            "fetch", "download", "web_fetch", "agentic_fetch" -> first("url") ?: ""
            "web_search", "sourcegraph" -> first("query") ?: ""
            "agent" -> first("prompt") ?: ""
            else -> first("file_path", "path", "command", "pattern", "query", "url", "description") ?: if (input == null) raw.take(120) else ""
        }.lineSequence().firstOrNull().orEmpty().take(160)
    }

    private fun diffFor(name: String, input: JsonObject?, result: ToolResult?): Diff? {
        val meta = result?.metadata?.takeIf { it.isNotBlank() }?.let(::parseInput)
        return when (name) {
            "edit", "multiedit" -> {
                val old = meta.str("old_content")
                val new = meta.str("new_content")
                when {
                    old != null || new != null -> DiffEngine.diff(old.orEmpty(), new.orEmpty())
                    // before the result arrives (or when it failed): what the model asked for
                    result == null && input.str("old_string") != null || input.str("new_string") != null ->
                        DiffEngine.diff(input.str("old_string").orEmpty(), input.str("new_string").orEmpty())
                    else -> null
                }
            }
            "write" -> {
                val d = meta.str("diff")
                if (d != null) DiffEngine.parseUnified(d)
                else input.str("content")?.let { DiffEngine.diff("", it, 0) }
            }
            else -> null
        }?.takeUnless { it.isEmpty }
    }
}
