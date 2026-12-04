package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.Workspace
import dev.ilgax.crushmobile.domain.chat.ChatController
import dev.ilgax.crushmobile.theme.CrushPalette
import dev.ilgax.crushmobile.theme.ThemeResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.io.IOException

/**
 * An open workspace: the live session list, the workspace config (and so the Crush theme,
 * D26) and chat controllers for its sessions, all fed by one [WorkspaceConnection].
 */
public class WorkspaceSession internal constructor(
    public val connection: WorkspaceConnection,
    private val api: CrushApi,
    private val scope: CoroutineScope,
) {
    public val path: String get() = connection.path
    public val workspace: StateFlow<Workspace?> get() = connection.workspace
    public val connectionState: StateFlow<WorkspaceConnection.State> get() = connection.state

    private val _agentError = MutableStateFlow<IOException?>(null)

    /** Last agent-init failure, e.g. "coder agent configuration is missing" (no provider yet). */
    public val agentError: StateFlow<IOException?> = _agentError.asStateFlow()

    /** Asks the server to build the agent again (after a provider was configured); updates [agentError]. */
    public suspend fun retryAgentInit() {
        try {
            connection.withWorkspace { api.initAgent(it, interactive = true) }
            _agentError.value = null
        } catch (e: IOException) {
            _agentError.value = e
        }
    }

    private val _config = MutableStateFlow<JsonElement?>(null)

    /** The resolved workspace config as JSON; null until known. */
    public val config: StateFlow<JsonElement?> = _config.asStateFlow()

    private val _sessions = MutableStateFlow<List<Session>>(emptyList())

    /** Top-level sessions, most recently updated first. */
    public val sessions: StateFlow<List<Session>> = _sessions.asStateFlow()

    private var eventsJob: Job? = null
    private var errorJob: Job? = null

    /** The Crush palette for [config] (D26). */
    public fun palette(config: JsonElement?): CrushPalette = ThemeResolver.fromConfig(config)

    internal fun start() {
        // UNDISPATCHED: the collector must be subscribed before the stream attaches (no replay).
        eventsJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { connection.events.collect(::onEvent) }
        errorJob = scope.launch { connection.agentInitError.collect { _agentError.value = it } }
    }

    internal fun stop() { eventsJob?.cancel(); errorJob?.cancel() }

    internal suspend fun afterOpen() {
        _config.value = connection.workspace.value?.config
        runCatching { refreshConfig() }
        runCatching { refreshSessions() }
    }

    private suspend fun onEvent(e: CrushEvent) {
        when (e) {
            is CrushEvent.SessionChanged -> {
                val s = e.session
                if (s.parentSessionId.isNotEmpty()) return
                _sessions.value = when (e.action) {
                    EventAction.Deleted -> _sessions.value.filter { it.id != s.id }
                    else -> sorted(_sessions.value.filter { it.id != s.id } + s)
                }
            }
            is CrushEvent.ConfigChangedEvent -> runCatching { refreshConfig() }
            is CrushEvent.Reconnected -> {
                runCatching { refreshSessions() }
                runCatching { refreshConfig() }
            }
            else -> Unit
        }
    }

    private fun sorted(l: List<Session>) = l.sortedByDescending { it.updatedAt }

    public suspend fun refreshSessions() {
        _sessions.value = sorted(connection.withWorkspace { api.listSessions(it) }.filter { it.parentSessionId.isEmpty() })
    }

    public suspend fun refreshConfig() {
        _config.value = connection.withWorkspace { api.getWorkspaceConfig(it) }
    }

    public suspend fun createSession(title: String = ""): Session =
        connection.withWorkspace { api.createSession(it, title) }.also { s ->
            _sessions.value = sorted(_sessions.value.filter { it.id != s.id } + s)
        }

    public suspend fun deleteSession(id: String) {
        connection.withWorkspace { api.deleteSession(it, id) }
        _sessions.value = _sessions.value.filter { it.id != id }
    }

    /**
     * Opens [sessionId] for viewing: tells the server it is the current session (so permission
     * prompts and questions come here) and returns the controller that keeps its messages live.
     */
    public suspend fun openChat(sessionId: String): ChatController {
        val chat = ChatController(connection, api, sessionId, scope)
        chat.start()
        try {
            connection.setCurrentSession(sessionId)
        } catch (e: IOException) {
            // Not fatal: chatting works, prompts just may not be routed to this client until a retry.
            chat.reportWarning("Could not select the session on the server: ${e.message}")
        }
        chat.load()
        return chat
    }

    public suspend fun close() {
        eventsJob?.cancelAndJoin()
        errorJob?.cancelAndJoin()
        connection.close()
    }
}
