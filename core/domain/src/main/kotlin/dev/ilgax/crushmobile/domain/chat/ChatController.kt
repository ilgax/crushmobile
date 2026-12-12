package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.api.model.AgentSession
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.QuestionAnswer
import dev.ilgax.crushmobile.api.model.QuestionResponse
import dev.ilgax.crushmobile.api.model.SelectedModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.domain.mention.DetectContentType
import dev.ilgax.crushmobile.domain.mention.FileReadLog
import dev.ilgax.crushmobile.domain.mention.MentionFileSource
import dev.ilgax.crushmobile.domain.mention.MentionOutcome
import dev.ilgax.crushmobile.domain.mention.MentionPick
import dev.ilgax.crushmobile.domain.mention.recordFileReads
import dev.ilgax.crushmobile.domain.offline.ChatOutbox
import dev.ilgax.crushmobile.domain.offline.Debouncer
import dev.ilgax.crushmobile.domain.offline.TranscriptSnapshot
import java.util.UUID

/**
 * Live view of one session: loads its messages, folds the event stream into [state]
 * ([ChatReducer]) and sends prompts, cancels runs and answers permission prompts and questions.
 */
public class ChatController internal constructor(
    private val connection: WorkspaceConnection,
    private val api: CrushApi,
    initialSessionId: String?,
    private val scope: CoroutineScope,
    private val workspaceModes: dev.ilgax.crushmobile.domain.workspace.WorkspaceModes,
    private val outbox: ChatOutbox? = null,
    /** Saves the transcript for offline use (D58); called debounced, never per streaming token. */
    private val saveSnapshot: (suspend (TranscriptSnapshot) -> Unit)? = null,
    /** What a prompt sent while the agent is working does (D67); read at each send. */
    private val busyPromptMode: () -> BusyPromptMode = { BusyPromptMode.Queue },
    /**
     * Makes the session of a chat that has none (the TUI's `ensureSession`, `internal/ui/model/ui.go`): called by the
     * first send, returns the new session's id. Null for a chat of an existing session.
     */
    private val createSession: (suspend () -> String)? = null,
    /** Lists and reads the workspace's files for `@` mentions (D77); null when they cannot be reached. */
    private val mentions: MentionFileSource? = null,
    /** The files read through mentions, recorded with the file tracker at each send; shared by the chats of the workspace. */
    private val fileReads: FileReadLog = FileReadLog(),
) {
    private val _sessionId = MutableStateFlow(initialSessionId)

    /** The session this chat shows; null in the landing state, until the first send makes one. */
    public val sessionId: StateFlow<String?> = _sessionId.asStateFlow()
    private val sid: String? get() = _sessionId.value

    private val _state = MutableStateFlow(ChatState(initialSessionId.orEmpty(), loaded = initialSessionId == null))

    /** The input and permission mode of the workspace, live (D54). */
    public val modes: StateFlow<ModeState> get() = workspaceModes.state
    public val state: StateFlow<ChatState> = _state.asStateFlow()

    private var job: Job? = null
    private var outboxJob: Job? = null
    private val snapshotDebounce = Debouncer(scope, SNAPSHOT_DEBOUNCE_MS)

    /** Writes the transcript a moment after the last trigger; only a loaded transcript is worth keeping. */
    private fun scheduleSnapshot() {
        val save = saveSnapshot ?: return
        val id = sid ?: return
        snapshotDebounce.submit {
            val s = _state.value
            if (s.loaded) runCatching { save(TranscriptSnapshot(id, s.messages, s.nested, System.currentTimeMillis())) }
        }
    }

    internal fun start() {
        outbox?.let { box ->
            outboxJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                box.store.items.collect { _ -> _state.update { it.copy(outbox = box.items(sid ?: ChatOutbox.NEW)) } }
            }
        }
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.events.collect { e ->
                val sessionId = sid ?: return@collect // the landing state follows no session
                _state.update { ChatReducer.reduce(it, e) }
                if (e is CrushEvent.Reconnected) runCatching { load() }
                ChatReducer.compactionOutcome(e, sessionId)?.let(::showNotice)
                // A turn ending or a session change moves the server's queue: look again (D52).
                if (e is CrushEvent.RunCompleted && e.run.sessionId == sessionId) {
                    scheduleSnapshot()
                    if (ChatReducer.planHandoffDue(_state.value, e.run, workspaceModes.state.value.input)) {
                        _state.update { it.copy(planReady = true, planCardOpen = true) }
                    }
                    scope.launch { refreshQueue(); refreshJobs(); workspaceModes.refresh() }
                }
                // A shell started or a job tool ran: the background-job count may have moved.
                if (e is CrushEvent.MessageChanged && e.message.sessionId == sessionId && e.message.parts.any {
                        it is dev.ilgax.crushmobile.api.model.ContentPart.ToolResultPart && (it.value.name == "bash" || it.value.name.startsWith("job_"))
                    }) scope.launch { refreshJobs() }
            }
        }
    }

    /** Stops following the session. */
    public fun stop() { job?.cancel(); outboxJob?.cancel() }

    public fun reportWarning(text: String) { _state.update { it.copy(error = text) } }

    /** Re-reads the model the session runs on (it can be changed from the session settings); a failed read keeps what is shown. */
    public suspend fun refreshModel() {
        val sessionId = sid ?: return
        val agent = runCatching { connection.withWorkspace { api.getAgentSession(it, sessionId) } }.getOrNull() ?: return
        _state.update { it.copy(model = modelOf(agent) ?: it.model) }
    }

    /** (Re)loads messages and the session's busy flag and model. */
    public suspend fun load() {
        val sessionId = sid ?: return
        try {
            val msgs = connection.withWorkspace { api.listMessages(it, sessionId) }
            val agent = runCatching { connection.withWorkspace { api.getAgentSession(it, sessionId) } }.getOrNull()
            _state.update { cur ->
                // events may have arrived while loading: keep whichever copy is newer
                val merged = msgs.fold(cur.messages) { acc, m ->
                    val existing = acc.firstOrNull { it.id == m.id }
                    if (existing != null && existing.updatedAt > m.updatedAt) acc else ChatReducer.upsert(acc, m)
                }
                cur.copy(
                    loaded = true, loadError = null, messages = merged,
                    busy = agent?.isBusy ?: cur.busy, model = agent?.let(::modelOf) ?: cur.model,
                    todos = agent?.todos ?: cur.todos,
                )
            }
            refreshQueue()
            loadNested(msgs)
            refreshFiles()
            refreshJobs()
            scheduleSnapshot()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            _state.update { it.copy(loadError = e.message ?: "Could not load the session") }
        }
    }

    /** Reads the transcripts of sub-agent sessions level by level, as the TUI does (a failed or empty read is skipped). */
    private suspend fun loadNested(root: List<dev.ilgax.crushmobile.api.model.Message>) {
        val seen = HashSet<String>()
        var level = nestedIds(root)
        while (level.isNotEmpty()) {
            val fresh = level.filter { seen.add(it) }
            val fetched = fresh.map { id ->
                id to runCatching { connection.withWorkspace { api.listMessages(it, id) } }.getOrDefault(emptyList())
            }.filter { it.second.isNotEmpty() }
            if (fetched.isEmpty()) return
            _state.update { cur ->
                cur.copy(nested = cur.nested + fetched.associate { (id, msgs) ->
                    // keep anything newer that arrived as an event while we were reading
                    id to msgs.fold(cur.nested[id].orEmpty()) { acc, m -> if (acc.any { it.id == m.id && it.updatedAt > m.updatedAt }) acc else ChatReducer.upsert(acc, m) }
                })
            }
            level = fetched.flatMap { nestedIds(it.second) }
        }
    }

    private fun nestedIds(msgs: List<dev.ilgax.crushmobile.api.model.Message>): List<String> = msgs.filter { it.role == "assistant" }.flatMap { m ->
        m.parts.filterIsInstance<dev.ilgax.crushmobile.api.model.ContentPart.ToolCallPart>()
            .filter { it.value.name in NESTING_TOOLS }.map { "${m.id}$$${it.value.id}" }
    }

    /** Loads the files the session changed (`sessions/{sid}/history`). */
    public suspend fun refreshFiles() {
        val sessionId = sid ?: return
        val list = try {
            connection.withWorkspace { api.sessionHistory(it, sessionId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return
        }
        _state.update { cur -> cur.copy(files = list.fold(cur.files) { acc, f -> acc.filter { it.id != f.id } + f }) }
    }

    /** Counts the background shells running for the session (`jobs/running`). */
    public suspend fun refreshJobs() {
        val sessionId = sid ?: return
        val n = try {
            connection.withWorkspace { api.runningJobs(it, sessionId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return
        }
        _state.update { it.copy(runningJobs = n) }
    }

    private var queueGen = 0
    private var cancelTimer: Job? = null

    /** Asks the server which prompts are queued; a fetch that a send or clear overtook is dropped (the TUI's queue generation). */
    public suspend fun refreshQueue() {
        val sessionId = sid ?: return
        val gen = queueGen
        val list = try {
            connection.withWorkspace { api.queuedPrompts(it, sessionId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return
        }
        if (gen == queueGen) _state.update { it.copy(queue = it.queue.withFetched(list)) }
    }

    /**
     * Sends [prompt]. While a run is active it either steers the running turn (sent without a run id, the agent takes
     * it at its next step, as the TUI does) or is queued behind it (shows in the queue pill, runs after the turn),
     * by the app setting [busyPromptMode] (D67). The reply streams in through [state].
     */
    public fun send(prompt: String, attachments: List<PendingAttachment> = emptyList()) = send(prompt, attachments, hidden = false)

    private fun send(prompt: String, attachments: List<PendingAttachment>, hidden: Boolean) {
        val text = prompt.trim()
        if (!AttachmentRules.canSend(text, attachments)) return
        val runId = UUID.randomUUID().toString()
        val box = outbox
        // Not connected, or earlier prompts of this session are still waiting: file it behind them (D58). Without a
        // session yet it is filed under [ChatOutbox.NEW]; the flush makes the session.
        if (box != null && (connection.state.value != WorkspaceConnection.State.Connected || box.hasItems(sid ?: ChatOutbox.NEW))) {
            scope.launch { enqueue(box, sid ?: ChatOutbox.NEW, text, attachments, hidden, runId) }
            return
        }
        if (sid == null) {
            // First message of a new session: make the session, then send (UNDISPATCHED: a second send queues behind this one).
            scope.launch(start = CoroutineStart.UNDISPATCHED) { sendFirst(text, attachments, hidden) }
            return
        }
        val sessionId = sid ?: return
        queueGen++
        var pendingId: Long? = null
        var steer = false
        val mode = busyPromptMode()
        _state.update { cur ->
            steer = PromptDelivery.steers(mode, cur.busy, hidden)
            pendingId = null
            // A steered prompt joins the running turn, so it is not shown as queued behind it.
            val queued = if (cur.busy && !steer) cur.queue.added(text).also { pendingId = it.second }.first else cur.queue
            cur.copy(busy = true, error = null, queue = queued)
        }
        val keepBusy = pendingId != null || steer
        scope.launch {
            try {
                recordFileReads(connection, api, fileReads, sessionId, scope)
                val result = PromptDelivery.deliver(
                    steer, runId, canRefile = box != null,
                    post = { id -> connection.withWorkspace { api.sendPrompt(it, sessionId, id, text, attachments.map { a -> a.toWire() }, hidden) } },
                    refile = { enqueue(box!!, sessionId, text, attachments, hidden, runId) },
                )
                // A transport failure (not an answer from the server) keeps the prompt in the outbox, same run id.
                when (result) {
                    PromptDelivery.Result.Accepted -> {}
                    PromptDelivery.Result.Filed -> _state.update { it.copy(busy = if (keepBusy) it.busy else false) }
                    is PromptDelivery.Result.Refused -> _state.update { it.copy(busy = if (keepBusy) it.busy else false, error = result.message) }
                    is PromptDelivery.Result.Lost -> _state.update { it.copy(busy = if (keepBusy) it.busy else false, error = result.message) }
                }
            } finally {
                pendingId?.let { id -> _state.update { it.copy(queue = it.queue.settled(id)) } }
                queueGen++
            }
            refreshQueue()
        }
    }

    private val creation = kotlinx.coroutines.sync.Mutex()

    /**
     * Picking [path] in the `@` list (`insertFileCompletion`, the part after the text is replaced), for a model [model]. An
     * image or audio file the model cannot take is refused by extension alone. A session reads a file once: with a session the
     * server's file tracker says when it last did and the file is skipped when it has not changed since; without one this
     * chat's own list decides. The read is noted for the next send, then the bytes are read and typed like `http.DetectContentType`
     * does; a directory or a failed read attaches nothing, quietly. The file is not size-limited here, as in the TUI.
     */
    public suspend fun mention(path: String, model: ModelInfo?, attachmentId: Long): MentionOutcome {
        AttachmentRules.mentionMediaRefusal(path, model)?.let { return MentionOutcome.Warn(it) }
        val source = mentions ?: return MentionOutcome.None
        val abs = MentionPick.absolute(connection.path, path)
        val sessionId = sid
        if (sessionId != null) {
            val last = try {
                connection.withWorkspace { api.fileLastRead(it, sessionId, abs) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null // the TUI reads a failed call as "never read"
            }
            if (last != null) {
                val modified = try { source.modTime(path) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                if (modified != null && !modified.isAfter(last)) return MentionOutcome.None
            }
        } else if (fileReads.contains(null, abs)) return MentionOutcome.None
        fileReads.add(sessionId, abs)
        val bytes = try { source.read(path) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return MentionOutcome.None
        return MentionOutcome.Attach(PendingAttachment(attachmentId, MentionPick.baseName(path), DetectContentType.of(bytes), bytes, path))
    }

    /**
     * The TUI's `ensureSession` + send: makes the session on the first prompt (the server then titles it from that
     * prompt), then sends. When the session cannot be made the error shows and the text goes back to the composer.
     */
    private suspend fun sendFirst(text: String, attachments: List<PendingAttachment>, hidden: Boolean) {
        creation.withLock {
            if (sid == null) {
                try {
                    val id = createSession?.invoke() ?: throw IOException("This chat has no session")
                    _state.update { it.copy(sessionId = id, loaded = true, error = null, outbox = outbox?.items(id).orEmpty()) }
                    _sessionId.value = id
                    fileReads.bind(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update {
                        it.copy(
                            error = e.message ?: "Could not create the session",
                            unsent = if (hidden) it.unsent else UnsentPrompt(text, attachments),
                        )
                    }
                    return
                }
            }
            send(text, attachments, hidden)
        }
    }

    /** The composer took [ChatState.unsent] back. */
    public fun clearUnsent() { _state.update { it.copy(unsent = null) } }

    private suspend fun enqueue(box: ChatOutbox, sessionId: String, text: String, attachments: List<PendingAttachment>, hidden: Boolean, runId: String) {
        try {
            box.add(sessionId, text, attachments, hidden, runId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            _state.update { it.copy(error = e.message ?: "Could not keep the prompt") }
        }
    }

    /** Cancel (×) on a waiting or failed prompt. */
    public fun cancelOutbox(id: String) {
        val box = outbox ?: return
        scope.launch { runCatching { box.store.remove(id) } }
    }

    /** Retry on a failed prompt: it is sent again once the connection is up. */
    public fun retryOutbox(id: String) {
        val box = outbox ?: return
        scope.launch { runCatching { box.store.retry(id) } }
    }

    /** Cancels the current run. */
    public fun cancel() {
        val sessionId = sid ?: return
        scope.launch {
            try {
                connection.withWorkspace { api.cancelRun(it, sessionId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(error = e.message ?: "Could not cancel") }
            }
        }
    }

    /** Empties the server's prompt queue (`prompts/clear`). */
    public fun clearQueue() {
        val sessionId = sid ?: return
        queueGen++
        _state.update { it.copy(queue = it.queue.clearedServer()) }
        scope.launch {
            try {
                connection.withWorkspace { api.clearPromptQueue(it, sessionId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(error = e.message ?: "Could not clear the queue") }
            }
            queueGen++
            refreshQueue()
        }
    }

    /**
     * The Stop button, with the TUI's Esc behaviour (`cancelAgent` in `internal/ui/model/ui.go`): while prompts are
     * queued the first press clears the queue; otherwise the first press arms a cancel (2 s) and the second cancels the run.
     */
    public fun stopOrClear() {
        val s = _state.value
        when {
            s.queue.serverQueued -> clearQueue()
            s.canceling -> {
                cancelTimer?.cancel()
                _state.update { it.copy(canceling = false) }
                cancel()
            }
            else -> {
                _state.update { it.copy(canceling = true) }
                cancelTimer = scope.launch { kotlinx.coroutines.delay(CANCEL_WINDOW_MS); _state.update { it.copy(canceling = false) } }
            }
        }
    }

    /** The user's earlier prompts, newest first (at most 200), from this session or from every session (`messages/user`). */
    public suspend fun history(allSessions: Boolean): List<String> {
        val sessionId = sid
        if (!allSessions && sessionId == null) return emptyList()
        val msgs = connection.withWorkspace { if (allSessions) api.allUserMessages(it) else api.sessionUserMessages(it, sessionId!!) }
        return msgs.sortedByDescending { it.createdAt }.map { m -> m.parts.filterIsInstance<dev.ilgax.crushmobile.api.model.ContentPart.Text>().joinToString("\n") { it.value.text } }
            .filter { it.isNotBlank() }.take(HISTORY_LIMIT)
    }

    /** Answers a permission prompt with a [dev.ilgax.crushmobile.api.PermissionAction]. */
    public fun grant(request: PermissionRequest, action: String) {
        // Optimistic: the server also tells us via permission_notification.
        _state.update { s -> s.copy(permissions = s.permissions.filter { it.id != request.id }) }
        scope.launch {
            try {
                connection.withWorkspace { api.grantPermission(it, request, action) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { s -> s.copy(error = e.message ?: "Could not answer the permission request", permissions = s.permissions + request) }
            }
        }
    }

    public fun answerQuestions(responses: List<QuestionResponse>) {
        val batch = _state.value.question ?: return
        _state.update { it.copy(question = null) }
        scope.launch {
            try {
                connection.withWorkspace { api.answerQuestions(it, QuestionAnswer(batch.id, responses)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(question = batch, error = e.message ?: "Could not send the answers") }
            }
        }
    }

    public fun dismissQuestions() {
        val batch = _state.value.question ?: return
        _state.update { it.copy(question = null) }
        scope.launch { runCatching { connection.withWorkspace { api.cancelQuestions(it, batch.id) } } }
    }

    public fun clearError() { _state.update { it.copy(error = null) } }

    public fun clearNotice() { _state.update { it.copy(notice = null) } }

    private var noticeTimer: Job? = null

    private fun showNotice(text: String) {
        _state.update { it.copy(notice = text) }
        noticeTimer?.cancel()
        noticeTimer = scope.launch { kotlinx.coroutines.delay(NOTICE_MS); _state.update { it.copy(notice = null) } }
    }

    /** Switches the mode as the TUI does (D54); a refusal or failure shows as the chat error, success as a short notice. */
    public fun switchMode(action: dev.ilgax.crushmobile.domain.workspace.ModeAction) {
        scope.launch {
            try {
                showNotice(workspaceModes.apply(action, busy = _state.value.busy))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(error = e.message ?: "Could not switch the mode") }
            }
        }
    }

    /**
     * The plan handoff's Start coding (`yolo` false) or Yolo coding: answers the yolo question literally, clears the
     * pending plan, returns to the coder and sends the hidden message "Implement the plan." (`openPlanHandoff`).
     */
    public fun startCoding(yolo: Boolean) {
        _state.update { it.copy(planReady = false, planCardOpen = false) }
        scope.launch {
            try {
                workspaceModes.startCoding(yolo)
                showNotice(ModeRules.banner(workspaceModes.state.value))
                send(ModeRules.IMPLEMENT_PLAN, emptyList(), hidden = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(error = e.message ?: "Could not switch to coding") }
            }
        }
    }

    /** Revise: the feedback goes out as an ordinary message, in plan mode, and the card closes. */
    public fun revisePlan(feedback: String) {
        _state.update { it.copy(planCardOpen = false) }
        send(feedback)
    }

    /** Closing the card keeps the pending plan; [reopenPlanCard] brings it back (the TUI's Enter on an empty editor). */
    public fun dismissPlanCard() { _state.update { it.copy(planCardOpen = false) } }

    public fun reopenPlanCard() { _state.update { if (it.planReady) it.copy(planCardOpen = true) else it } }

    internal companion object {
        const val CANCEL_WINDOW_MS = 2_000L
        val NESTING_TOOLS = setOf("agent", "agent_dispatch", "agentic_fetch")
        const val HISTORY_LIMIT = 200
        const val NOTICE_MS = 6_000L
        const val SNAPSHOT_DEBOUNCE_MS = 1_500L

        fun modelOf(a: AgentSession): ModelInfo? = modelInfo(a.model, a.modelCfg)

        /** `model` is the catalog entry (has a display `name`), `cfg` the selection (model id + provider). */
        fun modelInfo(model: JsonElement?, cfg: JsonElement?): ModelInfo? {
            val sel = cfg?.takeIf { it is JsonObject }?.let { runCatching { CrushJson.decodeFromJsonElement(SelectedModel.serializer(), it) }.getOrNull() }
            val name = ((model as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: sel?.model?.takeIf { it.isNotBlank() } ?: return null
            val caps = (model as? JsonObject)?.get("capabilities") as? JsonObject
            fun flag(k: String) = (caps?.get(k) as? JsonPrimitive)?.contentOrNull == "true"
            val max = ((model as? JsonObject)?.get("max_attachments") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
            val window = ((model as? JsonObject)?.get("context_window") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            return ModelInfo(name, sel?.provider?.takeIf { it.isNotBlank() }, flag("vision"), flag("audio"), max, window, ReasoningLabel.of(model, sel))
        }
    }
}
