package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.Workspace
import dev.ilgax.crushmobile.domain.chat.ChatController
import dev.ilgax.crushmobile.domain.credential.CredentialPrompt
import dev.ilgax.crushmobile.domain.settings.ConfigBackend
import dev.ilgax.crushmobile.domain.settings.ConfigFileSource
import dev.ilgax.crushmobile.domain.settings.ConfigScope
import dev.ilgax.crushmobile.domain.settings.SettingsController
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
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/**
 * An open workspace: the live session list, the workspace config (and so the Crush theme,
 * D26) and chat controllers for its sessions, all fed by one [WorkspaceConnection].
 */
public class WorkspaceSession internal constructor(
    public val connection: WorkspaceConnection,
    private val api: CrushApi,
    private val scope: CoroutineScope,
    files: ((WorkspaceSession) -> ConfigFileSource)? = null,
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

    /**
     * Stores Hyper's OAuth [token] on the machine running Crush and selects Prism, mirroring the
     * TUI's sign-in (`oauth.go` saveCredential, then `handleSelectModel`/`saveModelPick`): the
     * credential goes through `config/provider-key` (kind oauth, global scope), the large model
     * becomes `hyper/prism`, the small one `hyper/prism-flash` unless already chosen, and the
     * agent is initialised. Throws if the agent still does not start.
     */
    public suspend fun useHyperToken(token: JsonElement) {
        connection.withWorkspace { api.setProviderOAuthToken(it, HYPER_PROVIDER_ID, token) }
        refreshConfig()
        connection.withWorkspace { api.setPreferredModel(it, "large", HYPER_PROVIDER_ID, PRISM_MODEL_ID) }
        val hasSmall = (_config.value as? JsonObject)?.get("models")?.let { (it as? JsonObject)?.containsKey("small") } == true
        if (!hasSmall) connection.withWorkspace { api.setPreferredModel(it, "small", HYPER_PROVIDER_ID, PRISM_FLASH_MODEL_ID) }
        retryAgentInit()
        _agentError.value?.let { throw it }
    }

    private val _config = MutableStateFlow<JsonElement?>(null)

    /** The resolved workspace config as JSON; null until known. */
    public val config: StateFlow<JsonElement?> = _config.asStateFlow()

    /** Runs [block] with the REST client and this workspace's id (settings screens: MCP, LSP, skills, restarts). */
    public suspend fun <T> withApi(block: suspend (CrushApi, String) -> T): T = connection.withWorkspace { block(api, it) }

    /** Reads and writes this workspace's Crush config (D39-D41); it shares [config], so the theme follows edits. */
    public val settings: SettingsController = SettingsController(object : ConfigBackend {
        override val config: StateFlow<JsonElement?> get() = _config
        override suspend fun set(scope: ConfigScope, key: String, value: JsonElement) {
            connection.withWorkspace { api.setConfigField(it, scope.wire, key, value) }
        }
        override suspend fun remove(scope: ConfigScope, key: String) {
            connection.withWorkspace { api.removeConfigField(it, scope.wire, key) }
        }
        override suspend fun refresh() = refreshConfig()
    }, files?.invoke(this))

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
        runCatching { settings.reloadScopes() }
        runCatching { refreshSessions() }
    }

    private fun closeCredential(id: String) {
        if (_credential.value?.id == id) _credential.value = null
        if (touchId == id) { touchId = null; _touchHint.value = null }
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
            is CrushEvent.PinentryPromptRequested ->
                if (e.action == EventAction.Deleted) closeCredential(e.request.id) else _credential.value = CredentialPrompt.Pinentry(e.request)
            is CrushEvent.PinentryPromptNotified -> closeCredential(e.notification.requestId)
            is CrushEvent.SshPromptRequested -> {
                val p = CredentialPrompt.Ssh(e.request)
                when {
                    e.action == EventAction.Deleted -> closeCredential(e.request.id)
                    p.isTouch -> { touchId = p.id; _touchHint.value = p.message }
                    else -> _credential.value = p
                }
            }
            is CrushEvent.SshPromptNotified -> closeCredential(e.notification.requestId)
            is CrushEvent.ConfigChangedEvent -> runCatching { refreshConfig() }
            is CrushEvent.Reconnected -> {
                runCatching { refreshSessions() }
                runCatching { refreshConfig() }
            }
            else -> Unit
        }
    }

    private val _credential = MutableStateFlow<CredentialPrompt?>(null)

    /** The GPG or SSH credential Crush is waiting for, if any (D52); it is workspace-wide, not tied to a session. */
    public val credential: StateFlow<CredentialPrompt?> = _credential.asStateFlow()

    private val _touchHint = MutableStateFlow<String?>(null)

    /** A security-key touch Crush is waiting for (an SSH touch prompt): a hint, nothing to answer. */
    public val touchHint: StateFlow<String?> = _touchHint.asStateFlow()
    private var touchId: String? = null

    /** Sends the secret ("yes" for a confirmation) and closes the prompt. The secret is not kept. */
    public suspend fun answerCredential(prompt: CredentialPrompt, secret: String) {
        _credential.value = null
        connection.withWorkspace {
            when (prompt) {
                is CredentialPrompt.Pinentry -> api.answerPinentry(it, prompt.id, secret)
                is CredentialPrompt.Ssh -> api.answerSsh(it, prompt.id, secret)
            }
        }
    }

    public suspend fun cancelCredential(prompt: CredentialPrompt) {
        _credential.value = null
        connection.withWorkspace {
            when (prompt) {
                is CredentialPrompt.Pinentry -> api.cancelPinentry(it, prompt.id)
                is CredentialPrompt.Ssh -> api.cancelSsh(it, prompt.id)
            }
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

/** Crush's Hyper provider id (`hyper.Name`) and its embedded catalog defaults (`provider.json`). */
internal const val HYPER_PROVIDER_ID: String = "hyper"
internal const val PRISM_MODEL_ID: String = "prism"
internal const val PRISM_FLASH_MODEL_ID: String = "prism-flash"
