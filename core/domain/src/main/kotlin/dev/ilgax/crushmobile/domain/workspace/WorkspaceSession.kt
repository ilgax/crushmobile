package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.TerminalResult
import dev.ilgax.crushmobile.domain.terminal.TerminalCallResult
import dev.ilgax.crushmobile.domain.terminal.TerminalHost
import dev.ilgax.crushmobile.api.model.finish
import dev.ilgax.crushmobile.api.model.Workspace
import dev.ilgax.crushmobile.api.model.MCPPrompt
import dev.ilgax.crushmobile.api.model.SkillInfo
import dev.ilgax.crushmobile.api.model.UpdateAvailable
import dev.ilgax.crushmobile.domain.chat.AgentEventType
import dev.ilgax.crushmobile.domain.chat.ChatController
import dev.ilgax.crushmobile.domain.chat.CommandFileSource
import dev.ilgax.crushmobile.domain.chat.CustomCommand
import dev.ilgax.crushmobile.domain.chat.CustomCommands
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.credential.CredentialPrompt
import dev.ilgax.crushmobile.domain.mention.FileReadLog
import dev.ilgax.crushmobile.domain.mention.MentionFileSource
import dev.ilgax.crushmobile.domain.mention.MentionLimits
import dev.ilgax.crushmobile.domain.mention.recordFileReads
import dev.ilgax.crushmobile.domain.offline.ChatOutbox
import dev.ilgax.crushmobile.domain.offline.Debouncer
import dev.ilgax.crushmobile.domain.offline.DraftKey
import dev.ilgax.crushmobile.domain.offline.DraftStore
import dev.ilgax.crushmobile.domain.offline.OutboxFlusher
import dev.ilgax.crushmobile.domain.offline.OutboxStore
import dev.ilgax.crushmobile.domain.offline.SessionDrafts
import dev.ilgax.crushmobile.domain.offline.SnapshotStore
import dev.ilgax.crushmobile.domain.session.SeenStore
import dev.ilgax.crushmobile.domain.session.SessionStatus
import dev.ilgax.crushmobile.domain.session.SessionStatusTracker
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import dev.ilgax.crushmobile.api.WorkspaceConnection.State as ConnState
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import java.io.IOException

/** The stores a workspace files its offline data in (D58), with the id of the connection it belongs to. */
public class OfflineBinding(
    public val connectionId: String,
    public val outbox: OutboxStore? = null,
    public val drafts: DraftStore? = null,
    public val snapshots: SnapshotStore? = null,
    public val seen: SeenStore? = null,
)

/**
 * An open workspace: the live session list, the workspace config (and so the Crush theme,
 * D26) and chat controllers for its sessions, all fed by one [WorkspaceConnection].
 */
public class WorkspaceSession internal constructor(
    public val connection: WorkspaceConnection,
    private val api: CrushApi,
    private val scope: CoroutineScope,
    files: ((WorkspaceSession) -> ConfigFileSource)? = null,
    commandFiles: ((WorkspaceSession) -> CommandFileSource)? = null,
    mentionFiles: ((WorkspaceSession) -> MentionFileSource)? = null,
    private val offline: OfflineBinding? = null,
    private val busyPromptMode: () -> dev.ilgax.crushmobile.domain.chat.BusyPromptMode = { dev.ilgax.crushmobile.domain.chat.BusyPromptMode.Queue },
    /** The agent's terminals running on this device (D66); null when the setting is off. */
    public val terminals: TerminalHost? = null,
) {
    private val commandSource: CommandFileSource? = commandFiles?.invoke(this)
    private val mentionSource: MentionFileSource? = mentionFiles?.invoke(this)

    /** The files the chats of this workspace read through `@` mentions, recorded with the file tracker when a prompt goes out (D77). */
    internal val fileReads = FileReadLog()

    /** True when the files of the workspace can be listed and read for an `@` mention (over SSH, D77). */
    public val canMention: Boolean get() = mentionSource != null

    /**
     * The `@` list (`completions.Open`): the workspace's files below the limits of `options.tui.completions`, ignore rules
     * applied, sorted. Throws [IOException] when they cannot be listed.
     */
    public suspend fun listMentionFiles(): List<String> {
        val src = mentionSource ?: return emptyList()
        val limits = MentionLimits.of(_config.value)
        return src.list(limits.depth, limits.items)
    }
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
        if (_reAuth.value == HYPER_PROVIDER_ID) _reAuth.value = null
        _agentError.value?.let { throw it }
    }

    /**
     * Stores the OAuth [token] of an account sign-in (ChatGPT, Grok, Copilot) the way the TUI does after `ActionCompleteOAuth`:
     * `SetProviderAPIKey(ScopeGlobal, providerId, token)` through `config/provider-key` (kind oauth). The server writes
     * `providers.<id>.oauth` (and `api_key` for all but ChatGPT), sets Copilot up and, for ChatGPT and Grok, fetches the
     * models the account grants. The config is re-read and the agent rebuilt (`UpdateAgentModel`), so a turn waiting for a
     * re-sign-in goes on. No model is chosen: that is the model picker's job, as in the TUI.
     */
    public suspend fun saveAccountToken(providerId: String, token: JsonElement) {
        connection.withWorkspace { api.setProviderOAuthToken(it, providerId, token) }
        refreshConfig()
        if (_agentError.value != null) retryAgentInit() else runCatching { connection.withWorkspace { api.updateAgent(it) } }
        if (_reAuth.value == providerId) _reAuth.value = null
    }

    private val _reAuth = MutableStateFlow<String?>(null)

    /** The provider whose credential Crush asked to sign in again (`notify.TypeReAuthenticate`), until dismissed or signed in. */
    public val reAuthenticate: StateFlow<String?> = _reAuth.asStateFlow()

    public fun dismissReAuthenticate() { _reAuth.value = null }

    /**
     * Makes [target] the mode every new session starts in (`options.default_mode`, global scope as the TUI saves it),
     * through the same settings controller as the settings screen. Returns the notice to show; throws [IOException] with
     * Crush's message when it refuses.
     */
    public suspend fun setDefaultMode(target: ModeAction): String {
        settings.setScope(ConfigScope.Global)
        if (!settings.set("options.default_mode", emptyList(), kotlinx.serialization.json.JsonPrimitive(DefaultMode.wire(target)))) {
            throw IOException(settings.error.value ?: "Crush rejected the change")
        }
        return DefaultMode.notice(target, DefaultMode.of(_config.value))
    }

    // ---- summarize (D63) ----

    /** Summarizes [sessionId] with optional [instructions] and adopts the result. */
    public suspend fun summarize(sessionId: String, instructions: String?) {
        connection.withWorkspace { api.summarizeSession(it, sessionId, instructions) }
    }

    /** Writes a checkpoint without adopting it; the session keeps its full history until [acceptSummary]. */
    public suspend fun previewSummary(sessionId: String, instructions: String?): dev.ilgax.crushmobile.api.SummaryPreview =
        connection.withWorkspace { api.previewSummarize(it, sessionId, instructions) }

    public suspend fun acceptSummary(sessionId: String, preview: dev.ilgax.crushmobile.api.SummaryPreview) {
        connection.withWorkspace { api.acceptSummarizePreview(it, sessionId, preview) }
    }

    public suspend fun discardSummary(sessionId: String, preview: dev.ilgax.crushmobile.api.SummaryPreview) {
        connection.withWorkspace { api.discardSummarizePreview(it, sessionId, preview.checkpointId) }
    }

    /** Undoes the session's latest compaction. */
    public suspend fun undoSummary(sessionId: String) {
        connection.withWorkspace { api.undoSummarize(it, sessionId) }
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

    private val seenDebounce = Debouncer(scope, SEEN_DEBOUNCE_MS)
    private val tracker = SessionStatusTracker { seen ->
        val o = offline; val store = o?.seen
        if (o != null && store != null) seenDebounce.submit { runCatching { store.save(o.connectionId, path, seen) } }
    }

    /** Which sessions are working, need you or have news (D59); the dots of the drawer and the menu button. */
    public val status: StateFlow<SessionStatus> get() = tracker.state

    /** The input and permission mode (D54), shared by every session of the workspace. */
    public val modes: WorkspaceModes = WorkspaceModes(connection, api) {
        ((_config.value as? JsonObject)?.get("options") as? JsonObject)?.get("default_mode")
            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull } == "plan"
    }

    private val _needsInit = MutableStateFlow(false)

    /** True while the project has not been initialized and the user has not answered (the TUI's onboarding "initialize" step). */
    public val needsInit: StateFlow<Boolean> = _needsInit.asStateFlow()

    /** Marks the project initialized so it is not asked again; also what answering No does. */
    public suspend fun markInitialized() {
        connection.withWorkspace { api.markProjectInitialized(it) }
        _needsInit.value = false
    }

    /** The prompt that has the agent write the project context file (`InitializePrompt`). */
    public suspend fun initPrompt(): String = connection.withWorkspace { api.projectInitPrompt(it) }

    /** Re-checks `project/needs-init`; a failed check leaves the answer as it was. */
    public suspend fun checkNeedsInit() {
        runCatching { connection.withWorkspace { api.projectNeedsInit(it) } }.onSuccess { _needsInit.value = it }
    }

    private val _update = MutableStateFlow<UpdateAvailable?>(null)

    /** The newest `update_available` notice that was not dismissed; kept apart from the pinned-version banner. */
    public val update: StateFlow<UpdateAvailable?> = _update.asStateFlow()

    public fun dismissUpdate() { _update.value = null }

    /** The user-invocable skills and MCP prompts the `/` list offers; a failed read gives an empty list. */
    public suspend fun slashSources(): Pair<List<SkillInfo>, List<MCPPrompt>> = Pair(
        runCatching { connection.withWorkspace { api.listSkills(it) } }.getOrDefault(emptyList()),
        runCatching { connection.withWorkspace { api.mcpPrompts(it) } }.getOrDefault(emptyList()),
    )

    /**
     * The user and project markdown commands (D55), read over the connection's SSH. A source that cannot be read gives
     * none, quietly: the failure is only logged at debug level.
     */
    public suspend fun customCommands(): List<CustomCommand> {
        val src = commandSource ?: return emptyList()
        return try {
            CustomCommands.parse(src.read())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            java.util.logging.Logger.getLogger("WorkspaceSession").log(java.util.logging.Level.FINE, "Custom commands not read: ${e.message}")
            emptyList()
        }
    }

    /** "Attach skill" (`attachSkill`): reads the skill (the server sends its body base64 encoded) and returns it as a markdown attachment named after the skill. */
    public suspend fun skillAttachment(skill: SkillInfo, id: Long): PendingAttachment {
        val r = connection.withWorkspace { api.readSkill(it, skill.id) }
        val name = r.result.name.ifBlank { skill.name }
        return PendingAttachment(id, name, "text/markdown", java.util.Base64.getDecoder().decode(r.content))
    }

    /** Renders an MCP prompt with its arguments into the text that is sent (`runMCPPrompt`). */
    public suspend fun mcpPromptText(prompt: MCPPrompt, args: Map<String, String>): String =
        connection.withWorkspace { api.mcpGetPrompt(it, prompt.clientId, prompt.promptId, args) }

    // ---- details drawer status: LSP, MCP, skills, git branch ----

    private val _details = MutableStateFlow(WorkspaceStatus())

    private val providerUsage = dev.ilgax.crushmobile.domain.usage.ProviderUsage(
        scope, _config,
        refreshToken = { id -> connection.withWorkspace { api.refreshOAuthToken(it, id) }; refreshConfig() },
        connected = { connection.state.value == ConnState.Connected },
        busy = { _sessions.value.any { it.isBusy } },
    )

    /** Hyper credits and the provider quota meters (D74), read from the phone; show them with `UsageDisplay.of(it, config)`. */
    public val usage: StateFlow<dev.ilgax.crushmobile.domain.usage.UsageState> get() = providerUsage.state

    /** LSP servers, MCP servers, skills and the git branch, live from events and polls; what the details drawer and the top bar show. */
    public val details: StateFlow<WorkspaceStatus> = _details.asStateFlow()

    @Volatile private var focused = true
    private var gitJob: Job? = null
    private val lspRefresh = Coalesced(scope) { refreshLsps() }
    private val mcpRefresh = Coalesced(scope) { refreshMcps() }
    private val skillsRefresh = Coalesced(scope) { refreshSkills() }
    private val gitRefresh = Coalesced(scope) { refreshGitBranch() }

    /** The app went to the background or came back: the branch poll slows down or runs at once (`ui.go`: focus events). */
    public fun setFocused(value: Boolean) {
        val regained = value && !focused
        focused = value
        if (regained) { gitRefresh.request(); refreshStatus() }
    }

    /** Re-reads LSP, MCP and skills (the TUI's TTL backstop for events lost with the stream); also run when the drawer opens. */
    public fun refreshStatus() { lspRefresh.request(); mcpRefresh.request(); skillsRefresh.request(); overridesRefresh.request() }

    private val _overrides = MutableStateFlow(RepoOverrides())
    private val overridesRefresh = Coalesced(scope) { refreshOverrides() }

    /** This repository's MCP and skill toggles (D75); the drawer and the settings page overlay them on the config. */
    public val overrides: StateFlow<RepoOverrides> = _overrides.asStateFlow()

    /** Fails open like the TUI's `refreshSkillOverrides`: an older server or a failed read keeps what is shown. */
    private suspend fun refreshOverrides() {
        val next = runCatching {
            connection.withWorkspace { id ->
                RepoOverrides(
                    api.mcpDisabled(id).toSet(), api.mcpEnabled(id).toSet(),
                    api.skillsDisabled(id).toSet(), api.skillsEnabled(id).toSet(),
                )
            }
        }.getOrNull() ?: return
        _overrides.value = next
    }

    /**
     * Turns an MCP server off or on for this repository or in the config (the TUI's Toggle MCPs). Local stops or starts the
     * running client at once; Global only writes the flag. Throws [java.io.IOException] when Crush refuses; the shown state
     * is then re-read from the server.
     */
    public suspend fun setMcpDisabled(name: String, disabled: Boolean, scope: ToggleScope) {
        try {
            if (scope == ToggleScope.Local) {
                _overrides.update { it.withMcp(name, disabled) }
                connection.withWorkspace { api.setMcpDisabled(it, name, disabled) }
            } else {
                connection.withWorkspace { api.setMcpConfigDisabled(it, name, disabled) }
                refreshConfig()
            }
        } finally {
            refreshOverrides(); mcpRefresh.request()
        }
    }

    /** Turns a skill off or on for this repository or in the config; takes effect from the next message, no restart (the TUI's Toggle Skills). */
    public suspend fun setSkillDisabled(name: String, disabled: Boolean, scope: ToggleScope) {
        try {
            if (scope == ToggleScope.Local) {
                val configDisabled = name in RepoToggles.configDisabledSkills(_config.value)
                _overrides.update { it.withSkill(name, disabled, configDisabled) }
                connection.withWorkspace { api.setSkillDisabled(it, name, disabled) }
            } else {
                connection.withWorkspace { api.setSkillConfigDisabled(it, name, disabled) }
                refreshConfig()
            }
        } finally {
            refreshOverrides(); skillsRefresh.request()
        }
    }

    private suspend fun refreshLsps() {
        val info = runCatching { connection.withWorkspace { api.listLsps(it) } }.getOrNull() ?: return
        val counts = HashMap<String, dev.ilgax.crushmobile.api.model.LSPDiagnosticCounts>()
        for (name in info.values.map { it.name }.filter { it.isNotBlank() }) {
            runCatching { connection.withWorkspace { api.lspDiagnosticCounts(it, name) } }.getOrNull()?.let { counts[name] = it }
        }
        _details.update { it.copy(lsps = StatusReducer.lsps(info, counts)) }
    }

    private suspend fun refreshMcps() {
        val states = runCatching { connection.withWorkspace { api.mcpStates(it) } }.getOrNull() ?: return
        _details.update { it.copy(mcps = StatusReducer.mcps(states)) }
    }

    /** Skills the server lists plus the failed ones the last `skills_event` named. */
    private suspend fun refreshSkills() {
        val loaded = runCatching { connection.withWorkspace { api.listSkills(it) } }.getOrNull() ?: return
        _details.update { it.copy(skills = StatusReducer.skills(loaded, skillStates)) }
    }

    @Volatile private var skillStates: List<dev.ilgax.crushmobile.api.model.SkillState> = emptyList()

    /** A failed read keeps whatever the last poll reported. */
    private suspend fun refreshGitBranch() {
        val branch = runCatching { connection.withWorkspace { api.gitBranch(it) } }.getOrNull() ?: return
        _details.update { if (it.gitBranch == branch) it else it.copy(gitBranch = branch) }
    }

    private fun startGitPoll() {
        gitJob?.cancel()
        gitJob = scope.launch {
            while (true) {
                if (connection.state.value == ConnState.Connected) refreshGitBranch()
                delay(GitBranchPoll.delayMs(focused))
            }
        }
    }

    private var eventsJob: Job? = null
    private var errorJob: Job? = null
    private var credentialJob: Job? = null

    /** The Crush palette for [config] (D26). */
    public fun palette(config: JsonElement?): CrushPalette = ThemeResolver.fromConfig(config)

    internal fun start() {
        // UNDISPATCHED: the collector must be subscribed before the stream attaches (no replay).
        eventsJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { connection.events.collect(::onEvent) }
        errorJob = scope.launch { connection.agentInitError.collect { _agentError.value = it } }
        credentialJob = scope.launch { _credential.collect { tracker.credential(it != null) } }
        startOutbox()
    }

    /** Hands a terminal call's result back to the server (the agent is blocked on it); a call it no longer waits for is dropped. */
    private suspend fun answerTerminal(callId: String, r: TerminalCallResult) {
        val body = TerminalResult(callId, r.content, r.metadata, r.isError.takeIf { it })
        var attempt = 0
        while (true) {
            try {
                connection.withWorkspace { api.answerTerminal(it, connection.clientId, body) }
                return
            } catch (e: IOException) {
                if (++attempt >= 5) return
                delay(500L * attempt)
            }
        }
    }

    internal fun stop() { gitJob?.cancel(); terminals?.killAll(); eventsJob?.cancel(); errorJob?.cancel(); outboxJob?.cancel(); credentialJob?.cancel() }

    // ---- offline: outbox, drafts, snapshots (D58) ----

    private var outboxJob: Job? = null
    @Volatile private var sessionsLoaded = false
    private val sessionsDebounce = Debouncer(scope, SNAPSHOT_DEBOUNCE_MS)

    private val _createdByOutbox = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** A session the outbox made for a first message written without one (the landing chat); the open landing chat adopts it. */
    public val createdByOutbox: SharedFlow<String> = _createdByOutbox.asSharedFlow()

    /** The outbox as the chat of this workspace files prompts in; null without a store. */
    private fun chatOutbox(): ChatOutbox? = offline?.outbox?.let { ChatOutbox(it, offline.connectionId, path) }

    /** The composer drafts of [sessionId] (null = a session that does not exist yet); null without a store. */
    public fun drafts(sessionId: String?): SessionDrafts? {
        val o = offline ?: return null
        return o.drafts?.let { SessionDrafts(it, DraftKey(o.connectionId, path, sessionId), scope) }
    }

    private fun scheduleSessionsSnapshot() {
        val o = offline ?: return
        val store = o.snapshots ?: return
        if (!sessionsLoaded) return
        sessionsDebounce.submit { runCatching { store.saveSessions(o.connectionId, path, _sessions.value) } }
    }

    /**
     * Sends the outbox when the connection is up and the agent ready: one prompt at a time, in order, the next one only
     * after the server accepted the previous (a flush in progress is never cancelled, so nothing is sent twice).
     */
    private fun startOutbox() {
        val o = offline ?: return
        val store = o.outbox ?: return
        val flusher = OutboxFlusher(store)
        outboxJob = scope.launch {
            combine(
                connection.state, _agentError,
                store.items.map { l -> l.count { it.connectionId == o.connectionId && it.workspace == path && !it.failed } },
            ) { st, err, n -> st == ConnState.Connected && err == null && n > 0 }
                .distinctUntilChanged().conflate()
                .collect { due ->
                    if (!due) return@collect
                    while (connection.state.value == ConnState.Connected) {
                        if (!sessionsLoaded) {
                            try { refreshSessions() } catch (e: IOException) { delay(OUTBOX_RETRY_MS); continue }
                        }
                        val ready = try { connection.withWorkspace { api.getAgent(it) }.isReady } catch (e: IOException) { false }
                        if (!ready) { delay(OUTBOX_RETRY_MS); continue }
                        val out = flusher.flush(
                            o.connectionId, path, { sid -> _sessions.value.any { it.id == sid } },
                            create = { createSession(NEW_SESSION_TITLE).id.also { fileReads.bind(it); _createdByOutbox.tryEmit(it) } },
                        ) { item, atts ->
                            recordFileReads(connection, api, fileReads, item.sessionId, scope)
                            connection.withWorkspace { api.sendPrompt(it, item.sessionId, item.id, item.prompt, atts.map { a -> a.toWire() }, item.hidden) }
                        }
                        if (out == OutboxFlusher.Outcome.Done) break
                        delay(OUTBOX_RETRY_MS)
                    }
                }
        }
    }

    internal suspend fun afterOpen() {
        _config.value = connection.workspace.value?.config
        modes.setPermissionFromServer(connection.workspace.value?.permissionMode)
        runCatching { refreshConfig() }
        runCatching { modes.refresh() }
        checkNeedsInit()
        runCatching { settings.reloadScopes() }
        offline?.let { o -> o.seen?.let { st -> runCatching { tracker.loadSeen(st.load(o.connectionId, path)) } } }
        runCatching { refreshSessions() }
        startGitPoll()
        providerUsage.start()
        refreshStatus()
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
                // Session events carry no busy flag; keep what is known.
                val known = _sessions.value.firstOrNull { it.id == s.id }
                _sessions.value = when (e.action) {
                    EventAction.Deleted -> _sessions.value.filter { it.id != s.id }
                    else -> sorted(_sessions.value.filter { it.id != s.id } + s.copy(isBusy = known?.isBusy ?: false))
                }
                tracker.changed(s, e.action == EventAction.Deleted)
                scheduleSessionsSnapshot()
            }
            is CrushEvent.MessageChanged -> {
                val m = e.message
                if (e.action != EventAction.Deleted && m.role == "assistant" && m.finish == null) markBusy(m.sessionId)
            }
            is CrushEvent.RunCompleted -> {
                tracker.runCompleted(e.run.sessionId)
                providerUsage.turnFinished()
                _sessions.value = _sessions.value.map { if (it.id == e.run.sessionId) it.copy(isBusy = false) else it }
                // A queued prompt may have started the next run; the list knows.
                runCatching { refreshSessions() }
            }
            is CrushEvent.PermissionRequested ->
                tracker.need(e.request.sessionId, "p" + e.request.toolCallId, e.action != EventAction.Deleted)
            is CrushEvent.PermissionNotified -> tracker.need(e.notification.sessionId, "p" + e.notification.toolCallId, false)
            is CrushEvent.QuestionBatchRequested ->
                tracker.need(e.request.sessionId, "q" + e.request.id, e.action != EventAction.Deleted)
            is CrushEvent.QuestionBatchNotified -> tracker.need(e.notification.sessionId, "q" + e.notification.batchId, false)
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
            is CrushEvent.PermissionModeChanged -> if (e.action != EventAction.Deleted) modes.setPermissionFromServer(e.event.mode)
            is CrushEvent.TerminalCallRequested -> terminals?.handle(e.call) { id, r -> answerTerminal(id, r) }
            is CrushEvent.UpdateAvailableEvent -> _update.value = e.update
            // `agent_event` with type `re_authenticate` and the provider_id (internal/server/events.go maps `notify.Notification`).
            is CrushEvent.AgentNotice ->
                if (e.event.type == AgentEventType.RE_AUTHENTICATE) e.event.providerId?.takeIf { it.isNotBlank() }?.let { _reAuth.value = it }
            is CrushEvent.ConfigChangedEvent -> runCatching { refreshConfig() }
            // The event shows at once; the TUI then re-reads the states, as there is no replay for a missed one.
            is CrushEvent.LspChanged -> { _details.update { it.copy(lsps = StatusReducer.applyLsp(it.lsps, e.action, e.event)) }; lspRefresh.request() }
            is CrushEvent.McpChanged -> { _details.update { it.copy(mcps = StatusReducer.applyMcp(it.mcps, e.action, e.event)) }; mcpRefresh.request() }
            is CrushEvent.SkillsChanged -> { skillStates = e.event.states; skillsRefresh.request() }
            is CrushEvent.Reconnected -> {
                refreshStatus(); gitRefresh.request()
                tracker.clearNeeds()
                runCatching { refreshSessions() }
                runCatching { refreshConfig() }
                runCatching { modes.refresh() }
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

    private fun markBusy(id: String) {
        tracker.running(id)
        if (_sessions.value.any { it.id == id && !it.isBusy }) _sessions.value = _sessions.value.map { if (it.id == id) it.copy(isBusy = true) else it }
    }

    private fun sorted(l: List<Session>) = l.sortedByDescending { it.updatedAt }

    public suspend fun refreshSessions() {
        _sessions.value = sorted(connection.withWorkspace { api.listSessions(it) }.filter { it.parentSessionId.isEmpty() })
        tracker.replace(_sessions.value)
        sessionsLoaded = true
        scheduleSessionsSnapshot()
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
        val snaps = offline?.snapshots
        tracker.view(sessionId)
        val chat = ChatController(
            connection, api, sessionId, scope, modes, chatOutbox(),
            snaps?.let { st -> { snap -> st.saveTranscript(offline.connectionId, path, snap) } },
            busyPromptMode, mentions = mentionSource, fileReads = fileReads,
        )
        chat.start()
        try {
            connection.setCurrentSession(sessionId)
        } catch (e: IOException) {
            // Not fatal: chatting works, prompts just may not be routed to this client until a retry.
            chat.reportWarning("Could not select the session on the server: ${e.message}")
        }
        chat.load()
        // Plan mode belongs to the session it was enabled in (D54); a mode another client set is kept.
        runCatching { modes.refresh() }
        modes.resetForSession(chat.state.value.busy)
        return chat
    }

    /**
     * The landing state of a new session (the TUI's `newSession`, `internal/ui/model/ui.go`): a chat with no session on
     * the server. Nothing is created until the first send (`ensureSession`), which makes the session titled "New Session"
     * and sends into it; leaving the chat unused leaves nothing behind.
     */
    public suspend fun openNewChat(): ChatController {
        val snaps = offline?.snapshots
        tracker.view(null)
        fileReads.clear(null) // a new session starts without reads (`newSession` clears `sessionFileReads`)
        val chat = ChatController(
            connection, api, null, scope, modes, chatOutbox(),
            snaps?.let { st -> { snap -> st.saveTranscript(offline.connectionId, path, snap) } },
            busyPromptMode, createSession = { startSession().id },
            mentions = mentionSource, fileReads = fileReads,
        )
        chat.start()
        // As the TUI's `newSession` resets plan mode; a mode another client set is kept.
        runCatching { modes.refresh() }
        modes.resetForSession(false)
        return chat
    }

    /** Makes the session of a landing chat and makes it the one this client is looking at. */
    private suspend fun startSession(): Session {
        val s = createSession(NEW_SESSION_TITLE)
        tracker.view(s.id)
        // Not fatal: the connection repeats it on reconnect, prompts just may not be routed here until then.
        try { connection.setCurrentSession(s.id) } catch (_: IOException) { }
        return s
    }

    public suspend fun close() {
        gitJob?.cancelAndJoin()
        terminals?.killAll()
        eventsJob?.cancelAndJoin()
        errorJob?.cancelAndJoin()
        outboxJob?.cancelAndJoin()
        connection.close()
    }
}

/**
 * Runs [block] off the caller; requests that arrive while it runs are folded into one more run (the TUI's
 * `requestLSPRefresh`: in-flight + queued flag), so a burst of events costs at most two reads.
 */
internal class Coalesced(private val scope: CoroutineScope, private val block: suspend () -> Unit) {
    private val lock = Any()
    private var running = false
    private var queued = false

    fun request() {
        synchronized(lock) { if (running) { queued = true; return }; running = true }
        scope.launch {
            var clean = false
            try {
                while (true) {
                    block()
                    synchronized(lock) { if (!queued) { running = false; clean = true; return@launch }; queued = false }
                }
            } finally {
                if (!clean) synchronized(lock) { running = false; queued = false }
            }
        }
    }
}

/** Crush's Hyper provider id (`hyper.Name`) and its embedded catalog defaults (`provider.json`). */
private const val SNAPSHOT_DEBOUNCE_MS = 2_000L
private const val SEEN_DEBOUNCE_MS = 1_000L
private const val OUTBOX_RETRY_MS = 3_000L
private const val NEW_SESSION_TITLE = "New Session"

internal const val HYPER_PROVIDER_ID: String = "hyper"
internal const val PRISM_MODEL_ID: String = "prism"
internal const val PRISM_FLASH_MODEL_ID: String = "prism-flash"
