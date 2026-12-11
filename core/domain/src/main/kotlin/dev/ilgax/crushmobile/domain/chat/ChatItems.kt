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

/** [Warned] is a call the user denied, cancelled or interrupted ([ToolOutcome]): a calm warning, not a failure. */
public enum class ToolStatus { Streaming, AwaitingPermission, Running, Done, Failed, Cancelled, Warned }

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
    /** The parsed call input and the parsed result metadata (D53), for the per-tool bodies. */
    val params: JsonObject? = null,
    val meta: JsonObject? = null,
    val isError: Boolean = false,
    /** Set when the user ended the call (denied, cancelled, interrupted); then [isError] is false and [status] is [ToolStatus.Warned]. */
    val outcome: ToolOutcome? = null,
    /** When the call first appeared and when its result was recorded (Unix ms), for the elapsed timer. */
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    /** An image the tool returned (base64 data and its MIME type). */
    val image: ToolImage? = null,
    /** The hooks that ran for this call (`metadata.hook`). */
    val hooks: List<HookRun> = emptyList(),
    /** The tools a sub-agent ran, live (agent, agent_dispatch and agentic_fetch calls). */
    val nested: List<ToolItem> = emptyList(),
    /** The child session behind a sub-agent call, which the app opens as its own page. */
    val childSessionId: String? = null,
    /** The label of an `agent_dispatch` call, and whether its sub-agent has not reported back yet. */
    val dispatchLabel: String? = null,
    val dispatchRunning: Boolean = false,
)

public data class ToolImage(val data: String, val mimeType: String)

/** One hook that ran for a tool call, with its decision. */
public data class HookRun(val name: String, val matcher: String?, val decision: String, val reason: String?)

/** The model and time line under a finished reply. */
public data class ReplyFooter(
    val model: String,
    val provider: String?,
    val seconds: Long?,
    /** When the reply finished (Unix seconds), for the completion timestamp. */
    val finishedAtSec: Long? = null,
) {
    /** The line under the reply: model, provider, "in 12s" and, when [stamp] is given, " • 14:05" (the TUI's `AssistantInfoItem`). */
    public fun line(stamp: String?): String {
        val head = listOfNotNull(model, provider?.let { "via $it" }, seconds?.let { "in ${duration(it * 1000)}" }).joinToString(" \u00b7 ")
        return if (stamp.isNullOrBlank()) head else "$head \u2022 $stamp"
    }

    public companion object {
        /** Milliseconds as the TUI's `FormatDuration`: "5s", "2m 3s". */
        public fun duration(ms: Long): String {
            val s = ms / 1000
            return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
        }
    }
}

/** A finish the model did not complete normally; mirrors the TUI's REFUSED and TRUNCATED banners. */
public data class ReplyNotice(val tag: String, val title: String, val details: String)

public data class UserImage(val name: String, val mimeType: String, val data: String)

public sealed interface Block {
    public data class Text(val text: String) : Block
    public data class Reasoning(val text: String, val finished: Boolean, val durationMs: Long?) : Block

    /** A Plan mode reply drawn as a card (markers removed): [ready] once its ready marker arrived, open while it streams. */
    public data class Plan(val text: String, val ready: Boolean) : Block
    public data class Tool(val tool: ToolItem) : Block
}

public sealed interface ChatItem {
    public val key: String

    public data class User(
        override val key: String,
        val text: String,
        val attachments: List<String>,
        /** Image attachments, shown as thumbnails (D53); also listed by name in [attachments]. */
        val images: List<UserImage> = emptyList(),
    ) : ChatItem

    /** What a detached sub-agent or a finished background job reported back (a user-role message part). */
    public data class Report(
        override val key: String,
        val job: Boolean,
        val label: String,
        val output: String,
        val failed: Boolean,
        val model: String?,
    ) : ChatItem
    public data class Assistant(
        override val key: String,
        val blocks: List<Block>,
        /** The message is still being produced (no finish part yet). */
        val streaming: Boolean,
        val model: String?,
        /** Why it ended, when abnormally (`error`, `canceled`, `permission_denied`) plus any message. */
        val problem: String?,
        val footer: ReplyFooter? = null,
        val notice: ReplyNotice? = null,
    ) : ChatItem
}

/** Turns raw messages (user / assistant / tool roles) into the cards the chat shows. */
public object ChatItems {
    public fun build(
        messages: List<Message>,
        toolOutput: Map<String, String> = emptyMap(),
        permissions: List<PermissionRequest> = emptyList(),
        /** Transcripts of child sessions by id (`messageId$$toolCallId`), for the nested tools of sub-agents. */
        nested: Map<String, List<Message>> = emptyMap(),
    ): List<ChatItem> {
        val ctx = Ctx(messages, toolOutput, permissions.map { it.toolCallId }.toSet(), nested)
        val out = ArrayList<ChatItem>()
        var lastUserAt = 0L
        for (m in messages) {
            when (m.role) {
                "user" -> {
                    lastUserAt = m.createdAt
                    val reports = m.parts.filterIsInstance<ContentPart.SubAgent>()
                    if (reports.isNotEmpty()) {
                        reports.forEachIndexed { i, r ->
                            out += ChatItem.Report("${m.id}#$i", r.value.job != null, r.value.label, r.value.output, r.value.failed == true, r.value.model)
                        }
                        continue
                    }
                    val text = m.parts.filterIsInstance<ContentPart.Text>().filter { it.value.hidden != true }.joinToString("\n") { it.value.text }
                    val bins = m.parts.filterIsInstance<ContentPart.Binary>().map { it.value }
                    val files = bins.map { it.path.ifBlank { "attachment" } }
                    val images = bins.filter { it.mimeType.startsWith("image/") && it.data.isNotEmpty() }
                        .map { UserImage(it.path.ifBlank { "image" }, it.mimeType, it.data) }
                    if (text.isNotBlank() || files.isNotEmpty()) out += ChatItem.User(m.id, text, files, images)
                }
                "assistant" -> assistant(m, ctx, lastUserAt)?.let { out += it }
            }
        }
        return out
    }

    /** Dispatched sub-agents of the transcript (`agent_dispatch` calls) with whether each still works, oldest first. */
    public fun dispatches(messages: List<Message>): List<Dispatch> {
        val reported = HashSet<String>()
        val calls = ArrayList<Pair<ToolCall, String>>()
        val results = HashMap<String, ToolResult>()
        for (m in messages) for (p in m.parts) {
            when (p) {
                is ContentPart.SubAgent -> if (p.value.job == null) reported += p.value.label
                is ContentPart.ToolResultPart -> results[p.value.toolCallId] = p.value
                is ContentPart.ToolCallPart -> if (p.value.name == AGENT_DISPATCH) calls += p.value to m.id
                else -> {}
            }
        }
        return calls.mapNotNull { (c, messageId) ->
            // The server names the sub-agent it starts (the report carries that name), so the result's label wins over the asked-for one.
            val label = parseInput(results[c.id]?.metadata.orEmpty()).str("label") ?: parseInput(c.input).str("label") ?: return@mapNotNull null
            val failed = results[c.id]?.isError == true
            if (failed) null else Dispatch(c.id, label, running = label !in reported, startedAtMs = c.startedAtMs, childSessionId = "$messageId\$\$${c.id}")
        }
    }

    public data class Dispatch(val callId: String, val label: String, val running: Boolean, val startedAtMs: Long?, val childSessionId: String)

    private class Ctx(
        messages: List<Message>,
        val live: Map<String, String>,
        val awaiting: Set<String>,
        val nested: Map<String, List<Message>>,
    ) {
        val results = HashMap<String, ToolResult>()
        val reported = HashSet<String>()

        init {
            for (m in messages) for (p in m.parts) {
                if (p is ContentPart.ToolResultPart) results[p.value.toolCallId] = p.value
                if (p is ContentPart.SubAgent && p.value.job == null) reported += p.value.label
            }
        }
    }

    private const val AGENT_DISPATCH = "agent_dispatch"
    private val NESTING = setOf("agent", AGENT_DISPATCH, "agentic_fetch")

    private fun finishNotice(f: dev.ilgax.crushmobile.api.model.Finish?): ReplyNotice? = when (f?.reason) {
        "content_filter" -> ReplyNotice(
            "REFUSED", f.message?.takeIf { it.isNotBlank() } ?: "Model refused to continue",
            f.details?.takeIf { it.isNotBlank() }
                ?: "The provider's safety classifier stopped this response before any usable content was produced. Rephrase the request, start a fresh session, or try a different model.",
        )
        "max_tokens" -> ReplyNotice(
            "TRUNCATED", f.message?.takeIf { it.isNotBlank() } ?: "Response cut off at the token limit",
            f.details?.takeIf { it.isNotBlank() }
                ?: "The model reached its output token limit and stopped mid-response. Raise the model's max tokens to get the full answer, or retry with a narrower request.",
        )
        else -> null
    }

    private fun assistant(m: Message, ctx: Ctx, lastUserAt: Long): ChatItem.Assistant? {
        val finish = m.parts.firstNotNullOfOrNull { (it as? ContentPart.FinishPart)?.value }
        val blocks = ArrayList<Block>()
        for (p in m.parts) {
            when (p) {
                is ContentPart.Reasoning -> if (p.value.thinking.isNotBlank()) {
                    val v = p.value
                    blocks += Block.Reasoning(v.thinking, v.finishedAt != null && v.finishedAt != 0L, duration(v.startedAt, v.finishedAt))
                }
                is ContentPart.Text -> if (p.value.text.isNotBlank() && p.value.hidden != true) {
                    val raw = p.value.text
                    val stripped = PlanMarkers.strip(raw)
                    // The TUI's `renderContent`: a ready marker closes the card, a start marker opens one while the reply streams.
                    when {
                        PlanMarkers.readyPresent(raw) -> blocks += Block.Plan(stripped, ready = true)
                        finish == null && PlanMarkers.startPresent(raw) -> blocks += Block.Plan(stripped, ready = false)
                        stripped.isNotBlank() -> blocks += Block.Text(stripped)
                    }
                }
                is ContentPart.ToolCallPart -> blocks += Block.Tool(tool(m.id, p.value, ctx, finish?.reason))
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
        val notice = finishNotice(finish)
        if (blocks.isEmpty() && problem == null && notice == null && finish != null) return null // an empty finished turn: nothing to show
        // The footer closes a turn that ended for good (the TUI's AssistantInfoItem): a normal end or a truncation.
        val footer = if (finish != null && (finish.reason == "end_turn" || finish.reason == "max_tokens")) {
            val seconds = if (lastUserAt > 0 && finish.time >= lastUserAt) finish.time - lastUserAt else null
            ReplyFooter(
                m.modelName?.takeIf { it.isNotBlank() } ?: m.model.ifBlank { "Unknown Model" }, m.provider.ifBlank { null }, seconds,
                finishedAtSec = finish.time.takeIf { it > 0 },
            )
        } else null
        return ChatItem.Assistant(
            m.id, blocks, streaming = finish == null, model = m.modelName ?: m.model.ifBlank { null }, problem = problem,
            footer = footer, notice = notice,
        )
    }

    private fun duration(start: Long?, end: Long?): Long? =
        if (start != null && end != null && start > 0 && end >= start) (end - start) * 1000 else null // Crush stores seconds

    private fun tool(messageId: String, call: ToolCall, ctx: Ctx, finishReason: String?, depth: Int = 0): ToolItem {
        val result = ctx.results[call.id]
        val live = ctx.live[call.id]
        val awaiting = call.id in ctx.awaiting
        val input = parseInput(call.input)
        val outcome = if (result?.isError == true) ToolOutcome.of(result) else null
        val status = when {
            result != null -> if (outcome != null) ToolStatus.Warned else if (result.isError) ToolStatus.Failed else ToolStatus.Done
            awaiting -> ToolStatus.AwaitingPermission
            finishReason == "canceled" || finishReason == "permission_denied" || finishReason == "error" -> ToolStatus.Cancelled
            call.finished != true -> ToolStatus.Streaming
            else -> ToolStatus.Running
        }
        val file = input.str("file_path") ?: input.str("path")
        val meta = result?.metadata?.takeIf { it.isNotBlank() }?.let(::parseInput)
        val image = result?.data?.takeIf { it.isNotEmpty() && result.mimeType?.startsWith("image/") == true }?.let { ToolImage(it, result.mimeType.orEmpty()) }
        val childId = if (call.name in NESTING) "$messageId\$\$${call.id}" else null
        val child = childId?.let { ctx.nested[it] }
        val nestedTools = if (child != null && depth < 6) {
            val sub = Ctx(child, ctx.live, ctx.awaiting, ctx.nested)
            child.filter { it.role == "assistant" }.flatMap { cm ->
                val f = cm.parts.firstNotNullOfOrNull { (it as? ContentPart.FinishPart)?.value }?.reason
                cm.parts.filterIsInstance<ContentPart.ToolCallPart>().map { tool(cm.id, it.value, sub, f, depth + 1) }
            }
        } else emptyList()
        val label = if (call.name == AGENT_DISPATCH) meta.str("label") ?: input.str("label") else null
        return ToolItem(
            callId = call.id, name = call.name, summary = summary(call.name, input, call.input), status = status,
            input = prettyInput(call.input), output = result?.content?.takeIf { it.isNotBlank() } ?: live,
            diff = diffFor(call.name, input, result), file = file,
            params = input, meta = meta, isError = result?.isError == true && outcome == null, outcome = outcome,
            startedAtMs = call.startedAtMs, finishedAtMs = result?.finishedAtMs, image = image,
            hooks = hooksOf(meta), nested = nestedTools, childSessionId = childId?.takeIf { call.name in NESTING },
            dispatchLabel = label, dispatchRunning = label != null && label !in ctx.reported && result?.isError != true && status != ToolStatus.Cancelled && status != ToolStatus.Warned,
        )
    }

    private fun hooksOf(meta: JsonObject?): List<HookRun> {
        val arr = ((meta?.get("hook") as? JsonObject)?.get("hooks") as? kotlinx.serialization.json.JsonArray) ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            HookRun(o.str("name").orEmpty(), o.str("matcher"), o.str("decision").orEmpty(), o.str("reason"))
        }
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
            "terminal" -> dev.ilgax.crushmobile.domain.terminal.TerminalCardText.detail(input, null)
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
