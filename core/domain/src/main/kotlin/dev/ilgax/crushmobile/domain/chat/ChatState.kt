package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.QuestionRequest
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.Todo

/** The model a session runs on, for display. */
public data class ModelInfo(
    val name: String,
    val provider: String?,
    /** The catalog's capability flags and attachment limit (0 = no hard limit); false/0 when the catalog entry is missing. */
    val vision: Boolean = false,
    val audio: Boolean = false,
    val maxAttachments: Int = 0,
    /** The context window of the model (0 = unknown); the session's context percentage is measured against it. */
    val contextWindow: Long = 0L,
    /** The TUI sidebar's reasoning line ("Reasoning High", "Thinking On"); null for a model that cannot reason. */
    val reasoning: String? = null,
)

/** Everything the chat screen shows about one session. */
public data class ChatState(
    /** Empty while the chat has no session yet (the landing state; the session is made by the first send). */
    val sessionId: String,
    val loaded: Boolean = false,
    val loadError: String? = null,
    /** Ordered by creation time. Messages are replaced by id, never appended to. */
    val messages: List<Message> = emptyList(),
    /** Live output of running tool calls (display only), by tool call id. */
    val toolOutput: Map<String, String> = emptyMap(),
    val busy: Boolean = false,
    /** Permission prompts waiting for an answer, oldest first. */
    val permissions: List<PermissionRequest> = emptyList(),
    val question: QuestionRequest? = null,
    /** Error of the last run (or a transient notice), shown inline. */
    val error: String? = null,
    val session: Session? = null,
    val model: ModelInfo? = null,
    /** Prompts waiting behind the running turn (D52). */
    val queue: PromptQueue = PromptQueue(),
    /** The first Stop was tapped and a second one will cancel the run (the TUI's "press esc again", 2 s). */
    val canceling: Boolean = false,
    /** The session's to-do list, live from session events (D52). */
    val todos: List<Todo> = emptyList(),
    /** Transcripts of the sessions sub-agents run in, by child session id (`messageId$$toolCallId`), live (D53). */
    val nested: Map<String, List<Message>> = emptyMap(),
    /** Every tracked version of the files this session touched, live from `file` events (D53). */
    val files: List<dev.ilgax.crushmobile.api.model.File> = emptyList(),
    /** Background shells running for this session (the TUI header's "N jobs"). */
    val runningJobs: Int = 0,
    /** A finished plan waits for the answer to "Ready to start coding?" (D54); it survives dismissing the card. */
    val planReady: Boolean = false,
    /** The plan handoff card is showing. */
    val planCardOpen: Boolean = false,
    /** The status of a compaction under way ("Compacting · 12 Messages"), from the server's `summarize` notifications; null when none runs. */
    val compaction: String? = null,
    /** A short info notice, e.g. the banner after a mode switch; clears itself. */
    val notice: String? = null,
    /** Prompts of this session waiting in the outbox for a connection, or failed (D58). */
    val outbox: List<dev.ilgax.crushmobile.domain.offline.OutboxItem> = emptyList(),
    /** The prompt whose session could not be created: the composer takes it back (text and files), then clears this. */
    val unsent: UnsentPrompt? = null,
)

/** A prompt that was not sent because the session it needed could not be made. */
public data class UnsentPrompt(val text: String, val attachments: List<PendingAttachment>)

/** Folds server events into a [ChatState]. Pure, so it is unit-tested without a server. */
public object ChatReducer {
    public fun reduce(s: ChatState, e: CrushEvent): ChatState = when (e) {
        is CrushEvent.MessageChanged -> if (e.message.sessionId != s.sessionId) nestedMessage(s, e) else when (e.action) {
            EventAction.Deleted -> s.copy(messages = s.messages.filter { it.id != e.message.id })
            else -> s.copy(messages = upsert(s.messages, e.message))
        }
        is CrushEvent.ToolProgressed ->
            if (e.progress.sessionId != s.sessionId) s else s.copy(toolOutput = s.toolOutput + (e.progress.toolCallId to e.progress.output))
        is CrushEvent.FileChanged ->
            if (e.file.sessionId != s.sessionId) s
            else if (e.action == EventAction.Deleted) s.copy(files = s.files.filter { it.id != e.file.id })
            else s.copy(files = s.files.filter { it.id != e.file.id } + e.file)
        is CrushEvent.SessionChanged ->
            if (e.session.id != s.sessionId) s else // Session events never carry is_busy; busy comes from runs and the session list.
                s.copy(session = e.session, busy = s.busy || e.session.isBusy, todos = e.session.todos)
        is CrushEvent.RunCompleted ->
            if (e.run.sessionId != s.sessionId) s
            else s.copy(busy = false, error = e.run.error?.takeIf { it.isNotBlank() }, toolOutput = emptyMap())
        is CrushEvent.AgentNotice ->
            if (e.event.type == AgentEventType.SUMMARIZE) summarizing(s, e.event)
            else if (e.event.type == "error" && (e.event.message.sessionId == s.sessionId || e.event.message.sessionId.isEmpty()))
                s.copy(error = e.event.error?.takeIf { it.isNotBlank() } ?: s.error)
            else s
        is CrushEvent.PermissionRequested ->
            if (e.request.sessionId != s.sessionId) s
            else if (e.action == EventAction.Deleted) s.copy(permissions = s.permissions.filter { it.id != e.request.id })
            else s.copy(permissions = s.permissions.filter { it.id != e.request.id } + e.request)
        is CrushEvent.PermissionNotified ->
            // Resolved (here or on another client): drop the prompt for that tool call.
            if (e.notification.sessionId != s.sessionId) s
            else s.copy(permissions = s.permissions.filter { it.toolCallId != e.notification.toolCallId })
        is CrushEvent.QuestionBatchRequested ->
            if (e.request.sessionId != s.sessionId) s
            else if (e.action == EventAction.Deleted) s.copy(question = s.question?.takeUnless { it.id == e.request.id })
            else s.copy(question = e.request)
        is CrushEvent.QuestionBatchNotified ->
            if (e.notification.sessionId != s.sessionId) s else s.copy(question = s.question?.takeUnless { it.id == e.notification.batchId })
        // The closing notification may have been lost with the stream; a stale progress line must not stay.
        CrushEvent.Reconnected -> s.copy(compaction = null)
        else -> s
    }

    /**
     * A `summarize` notification (`notify.TypeSummarizing`): `progress` says what is happening while it runs, and `done`
     * closes the pair with the outcome. Notifications are scoped to the session the client views, but a stray one is ignored.
     */
    private fun summarizing(s: ChatState, e: dev.ilgax.crushmobile.api.model.AgentEvent): ChatState =
        if (e.sessionId != s.sessionId) s
        else if (e.done == true) s.copy(compaction = null)
        else s.copy(compaction = e.progress?.takeIf { it.isNotBlank() } ?: s.compaction)

    /** The outcome the closing `summarize` notification reports (the TUI's toast), or null for anything else. */
    public fun compactionOutcome(e: CrushEvent, sessionId: String): String? =
        (e as? CrushEvent.AgentNotice)?.event?.takeIf {
            it.type == AgentEventType.SUMMARIZE && it.sessionId == sessionId && it.done == true
        }?.progress?.takeIf { it.isNotBlank() }

    /** The TUI's `handlePlanHandoff`: a plan-mode run that ended cleanly with the plan-ready marker, in this session. */
    public fun planHandoffDue(s: ChatState, run: dev.ilgax.crushmobile.api.model.RunComplete, input: InputMode): Boolean =
        input == InputMode.Plan && run.sessionId == s.sessionId && run.error.isNullOrBlank() && run.cancelled != true &&
            ModeRules.planReady(run.text)

    /** A message of a child session: kept when it hangs off a message we already show (nested sessions are `messageId$$toolCallId`). */
    private fun nestedMessage(s: ChatState, e: CrushEvent.MessageChanged): ChatState {
        val sid = e.message.sessionId
        if (!sid.contains("$$")) return s
        val parent = sid.substringBefore("$$")
        val known = s.nested.containsKey(sid) || s.messages.any { it.id == parent } || s.nested.values.any { l -> l.any { it.id == parent } }
        if (!known) return s
        val cur = s.nested[sid].orEmpty()
        val next = if (e.action == EventAction.Deleted) cur.filter { it.id != e.message.id } else upsert(cur, e.message)
        return s.copy(nested = s.nested + (sid to next))
    }

    /** Replaces the message with the same id, or inserts it keeping creation-time order. */
    public fun upsert(list: List<Message>, m: Message): List<Message> {
        val i = list.indexOfFirst { it.id == m.id }
        if (i >= 0) return list.toMutableList().also { it[i] = m }
        val at = list.indexOfLast { it.createdAt <= m.createdAt } + 1
        return list.toMutableList().also { it.add(at, m) }
    }
}

/** `proto.AgentEventType` values of `agent_event`. */
public object AgentEventType {
    public const val SUMMARIZE: String = "summarize"

    /** `notify.TypeReAuthenticate`: the credential of `provider_id` was refused and the user must sign in again. */
    public const val RE_AUTHENTICATE: String = "re_authenticate"
}
