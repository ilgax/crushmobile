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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.util.UUID

/**
 * Live view of one session: loads its messages, folds the event stream into [state]
 * ([ChatReducer]) and sends prompts, cancels runs and answers permission prompts and questions.
 */
public class ChatController internal constructor(
    private val connection: WorkspaceConnection,
    private val api: CrushApi,
    public val sessionId: String,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(ChatState(sessionId))
    public val state: StateFlow<ChatState> = _state.asStateFlow()

    private var job: Job? = null

    internal fun start() {
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.events.collect { e ->
                _state.update { ChatReducer.reduce(it, e) }
                if (e is CrushEvent.Reconnected) runCatching { load() }
            }
        }
    }

    /** Stops following the session. */
    public fun stop() { job?.cancel() }

    internal fun reportWarning(text: String) { _state.update { it.copy(error = text) } }

    /** (Re)loads messages and the session's busy flag and model. */
    public suspend fun load() {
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
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            _state.update { it.copy(loadError = e.message ?: "Could not load the session") }
        }
    }

    /** Queues [prompt] for the agent. The reply streams in through [state]. */
    public fun send(prompt: String) {
        val text = prompt.trim()
        if (text.isEmpty()) return
        _state.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                connection.withWorkspace { api.sendPrompt(it, sessionId, UUID.randomUUID().toString(), text) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                _state.update { it.copy(busy = false, error = e.message ?: "Could not send the prompt") }
            }
        }
    }

    /** Cancels the current run. */
    public fun cancel() {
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

    internal companion object {
        fun modelOf(a: AgentSession): ModelInfo? = modelInfo(a.model, a.modelCfg)

        /** `model` is the catalog entry (has a display `name`), `cfg` the selection (model id + provider). */
        fun modelInfo(model: JsonElement?, cfg: JsonElement?): ModelInfo? {
            val sel = cfg?.takeIf { it is JsonObject }?.let { runCatching { CrushJson.decodeFromJsonElement(SelectedModel.serializer(), it) }.getOrNull() }
            val name = ((model as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: sel?.model?.takeIf { it.isNotBlank() } ?: return null
            return ModelInfo(name, sel?.provider?.takeIf { it.isNotBlank() })
        }
    }
}
