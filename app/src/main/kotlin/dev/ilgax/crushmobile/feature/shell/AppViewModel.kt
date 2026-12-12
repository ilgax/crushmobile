package dev.ilgax.crushmobile.feature.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.ilgax.crushmobile.api.NetworkMonitor
import dev.ilgax.crushmobile.domain.chat.ChatController
import dev.ilgax.crushmobile.domain.chat.ChatState
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.offline.DraftKey
import dev.ilgax.crushmobile.domain.offline.DraftStore
import dev.ilgax.crushmobile.domain.offline.OutboxItem
import dev.ilgax.crushmobile.domain.offline.OutboxStore
import dev.ilgax.crushmobile.domain.offline.SessionDrafts
import dev.ilgax.crushmobile.domain.offline.SnapshotStore
import dev.ilgax.crushmobile.domain.connection.ConnectionFailure
import dev.ilgax.crushmobile.domain.connection.ConnectionFailureException
import dev.ilgax.crushmobile.domain.connection.ConnectionState
import dev.ilgax.crushmobile.domain.connection.ServerConnection
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.FolderDefaults
import dev.ilgax.crushmobile.domain.profile.AppearanceSettings
import dev.ilgax.crushmobile.domain.profile.FolderSettings
import dev.ilgax.crushmobile.domain.profile.ProfileKind
import dev.ilgax.crushmobile.domain.profile.ProfileRepository
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.termux.TermuxSetupKeeper
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.session.Connections
import dev.ilgax.crushmobile.session.PromptBridge
import dev.ilgax.crushmobile.theme.CrushPalette
import dev.ilgax.crushmobile.theme.ThemeResolver
import dev.ilgax.crushmobile.transport.KnownHostsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.ilgax.crushmobile.domain.hyper.HyperAuthClient
import dev.ilgax.crushmobile.domain.hyper.HyperSignIn
import dev.ilgax.crushmobile.domain.oauth.AccountProvider
import dev.ilgax.crushmobile.domain.oauth.ProviderSignIn
import okhttp3.OkHttpClient
import java.util.UUID
import javax.inject.Inject

/** Which full screen is showing; [Main] is the chat/terminal area. */
sealed interface Screen {
    data object Main : Screen
    data object Settings : Screen
    data class EditConnection(val profileId: String?) : Screen
    data object TermuxSetup : Screen

    /** Crush settings of a connection (Global) or of a folder (Project), D48; what it shows is in [AppViewModel.crushSettings]. */
    data object CrushSettings : Screen

    /** Settings of one session of the open workspace (D48). */
    data class SessionSettings(val sessionId: String) : Screen
}

/** The Crush settings screen's target: a scope on a machine or a folder, the workspace used for the API calls, and its texts (D48). */
sealed interface CrushSettingsUi {
    val title: String
    data class Loading(override val title: String) : CrushSettingsUi
    data class Failed(override val title: String, val message: String) : CrushSettingsUi
    data class Ready(
        override val title: String, val scope: dev.ilgax.crushmobile.domain.settings.ConfigScope,
        val connection: ServerConnection, val session: WorkspaceSession,
    ) : CrushSettingsUi
}

enum class Tab { Chat, Terminal }

/** State of the workspace the user picked on the selected connection. */
sealed interface WorkspaceUi {
    val path: String
    data class Opening(override val path: String) : WorkspaceUi
    data class Open(override val path: String, val session: WorkspaceSession) : WorkspaceUi
    data class Failed(override val path: String, val message: String) : WorkspaceUi
}

/**
 * What was last seen of a workspace and session, shown read-only while the live data loads or the server is not
 * reachable (D58). [state] is null when only the session list was saved.
 */
data class OfflineView(
    val profileId: String,
    val workspace: String,
    val sessionId: String?,
    val title: String?,
    val state: ChatState?,
)

/** Navigation and selection state of the whole app: connection -> workspace -> session (D27). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AppViewModel @Inject constructor(
    private val repo: ProfileRepository,
    private val secrets: SecretStore,
    private val connections: Connections,
    private val keeper: TermuxSetupKeeper,
    private val folderSettings: FolderSettings,
    appearance: AppearanceSettings,
    private val knownHosts: KnownHostsStore,
    val prompts: PromptBridge,
    network: NetworkMonitor,
    private val snapshots: SnapshotStore,
    private val outbox: OutboxStore,
    private val drafts: DraftStore,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    val profiles: StateFlow<List<ConnectionProfile>> =
        repo.profiles.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** All live connections by profile id; the drawer reads each one's state. */
    val liveConnections: StateFlow<Map<String, ServerConnection>> = connections.connections

    private val _screen = MutableStateFlow<Screen>(Screen.Main)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _tab = MutableStateFlow(Tab.Chat)
    val tab: StateFlow<Tab> = _tab.asStateFlow()

    private val _selectedProfileId = MutableStateFlow<String?>(null)
    val selectedProfileId: StateFlow<String?> = _selectedProfileId.asStateFlow()

    /** What the open-a-folder fields start with for the selected connection (Settings, D36). */
    val defaultFolder: StateFlow<String> by lazy {
        combine(selectedProfile, folderSettings.defaults) { p, d -> p?.let(d::forProfile).orEmpty() }
            .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    }

    /** A folder that does not exist on an SSH server: the user is asked before it is created. */
    data class PendingFolder(val absolute: String, val serverName: String)
    private val _pendingFolder = MutableStateFlow<PendingFolder?>(null)
    val pendingFolder: StateFlow<PendingFolder?> = _pendingFolder.asStateFlow()

    val selectedProfile: StateFlow<ConnectionProfile?> = combine(profiles, _selectedProfileId) { ps, id -> ps.firstOrNull { it.id == id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val selectedConnection: StateFlow<ServerConnection?> = combine(liveConnections, _selectedProfileId) { m, id -> id?.let(m::get) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val connectionState: StateFlow<ConnectionState> = selectedConnection
        .flatMapLatest { it?.state ?: flowOf(ConnectionState.Disconnected) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ConnectionState.Disconnected)

    private val _notice = MutableStateFlow<String?>(null)

    /** Progress line shown while connecting (e.g. starting Termux services). */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _workspace = MutableStateFlow<WorkspaceUi?>(null)
    val workspace: StateFlow<WorkspaceUi?> = _workspace.asStateFlow()

    private val _chat = MutableStateFlow<ChatController?>(null)
    val chat: StateFlow<ChatController?> = _chat.asStateFlow()

    private val _sessionId = MutableStateFlow<String?>(null)
    val sessionId: StateFlow<String?> = _sessionId.asStateFlow()

    private val _sessionLoading = MutableStateFlow(false)
    val sessionLoading: StateFlow<Boolean> = _sessionLoading.asStateFlow()

    /** The Crush palette of the open workspace's config (D26); charmtone-panther until then. */
    val palette: StateFlow<CrushPalette> = _workspace
        .flatMapLatest { (it as? WorkspaceUi.Open)?.session?.config ?: flowOf(null) }
        .map(ThemeResolver::fromConfig)
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeResolver.default)

    /** False while the device has no network (D58). */
    val online: StateFlow<Boolean> = network.status.map { it.available }.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** True while the selected connection's workspace lost its event stream and is getting it back. */
    val reconnecting: StateFlow<Boolean> = selectedConnection
        .flatMapLatest { it?.reconnecting ?: flowOf(false) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _offlineView = MutableStateFlow<OfflineView?>(null)

    /** The saved copy of what is being opened; shown until the live chat is ready. */
    val offlineView: StateFlow<OfflineView?> = _offlineView.asStateFlow()

    /** Prompts waiting for a connection (all of them; the screens pick theirs). */
    val outboxItems: StateFlow<List<OutboxItem>> = outbox.items

    private var offlineJob: Job? = null

    /** Loads the snapshot of [workspace] (and of [sessionId], else the newest session) into [offlineView]. */
    private fun showSnapshot(profileId: String, workspace: String?, sessionId: String? = null) {
        offlineJob?.cancel()
        if (workspace == null) { _offlineView.value = null; return }
        offlineJob = viewModelScope.launch {
            val sessions = snapshots.loadSessions(profileId, workspace)
            val sid = sessionId ?: sessions?.firstOrNull()?.id
            val t = sid?.let { snapshots.loadTranscript(profileId, workspace, it) }
            _offlineView.value = if (sessions == null && t == null) null else OfflineView(
                profileId, workspace, sid, sessions?.firstOrNull { it.id == sid }?.title?.ifBlank { null },
                t?.let { ChatState(it.sessionId, loaded = true, messages = it.messages, nested = it.nested) },
            )
        }
    }

    /** A prompt written against the saved copy: it goes to the outbox and is sent once the workspace is open. */
    fun sendOffline(view: OfflineView, text: String, attachments: List<PendingAttachment>) {
        val sid = view.sessionId ?: return
        val t = text.trim()
        viewModelScope.launch {
            runCatching { outbox.add(view.profileId, view.workspace, sid, t, attachments, false, UUID.randomUUID().toString()) }
        }
    }

    fun cancelOutbox(id: String) { viewModelScope.launch { runCatching { outbox.remove(id) } } }
    fun retryOutbox(id: String) { viewModelScope.launch { runCatching { outbox.retry(id) } } }

    /** The composer drafts of the saved copy (a session that is not open yet). */
    fun draftsFor(view: OfflineView): SessionDrafts? =
        view.sessionId?.let { SessionDrafts(drafts, DraftKey(view.profileId, view.workspace, it), viewModelScope) }

    /** Pure black backgrounds in dark themes (Settings, Appearance). */
    val amoled: StateFlow<Boolean> = appearance.amoled.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Whether the CRUSH logo stretches a letter (Settings, Appearance; D69). */
    val stretchLogo: StateFlow<Boolean> = appearance.stretchLogo.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** The open connection's Crush version for the logo, null until connected (D69). */
    val crushVersion: StateFlow<String?> = connectionState
        .map { (it as? ConnectionState.Connected)?.version?.version?.takeIf { v -> v.isNotBlank() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var connectJob: Job? = null
    private var workspaceJob: Job? = null
    private var chatJob: Job? = null
    private var adoptJob: Job? = null

    fun navigate(s: Screen) { _screen.value = s }
    fun back() { _screen.value = Screen.Main }
    fun selectTab(t: Tab) { _tab.value = t }

    // ---- connections -----------------------------------------------------

    fun selectProfile(id: String) {
        if (_selectedProfileId.value == id) { if (connectionState.value is ConnectionState.Failed) connect(id) else return }
        else {
            _selectedProfileId.value = id
            clearWorkspace()
            _tab.value = Tab.Chat
            showSnapshot(id, profiles.value.firstOrNull { it.id == id }?.recentWorkspaces?.firstOrNull())
            connect(id)
        }
        _screen.value = Screen.Main
    }

    fun connect(id: String) {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            val profile = repo.get(id) ?: return@launch
            val conn = connections.connectionFor(profile)
            val isTermux = profile.kind == ProfileKind.LocalTermux
            try {
                // Keep the Termux setup current (D34): re-applies only config and services when the app or setup changed.
                if (isTermux) {
                    try {
                        keeper.ensureCurrent { _notice.value = "Updating Termux setup" }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Termux not reachable right now: the connect below reports what is wrong
                    }
                    _notice.value = null
                }
                try {
                    conn.connect()
                } catch (e: ConnectionFailureException) {
                    // After a Termux restart nothing listens, or the setup is stale: re-apply once, then retry.
                    val f = e.failure
                    val recoverable = f is ConnectionFailure.Network || f is ConnectionFailure.ServerUnreachable || f is ConnectionFailure.ServerStartFailed
                    if (!isTermux || !recoverable) throw e
                    _notice.value = "Updating Termux setup"
                    try { keeper.reapply() } catch (x: CancellationException) { throw x } catch (_: Exception) { throw e }
                    conn.connect()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch // the failure is on conn.state
            } finally {
                _notice.value = null
            }
            if (_selectedProfileId.value == id && _workspace.value == null) {
                (repo.get(id) ?: profile).recentWorkspaces.firstOrNull()?.let(::openWorkspace)
            }
        }
    }

    /** After a changed host key the user knows is legitimate: forget the old key and connect (asks to trust the new one). */
    fun forgetHostKeyAndRetry(failure: ConnectionFailure.HostKeyChanged) {
        val spec = if (failure.port == 22) failure.host else "[${failure.host}]:${failure.port}"
        viewModelScope.launch {
            knownHosts.remove(spec)
            _selectedProfileId.value?.let(::connect)
        }
    }

    fun disconnect(id: String) {
        viewModelScope.launch {
            if (_selectedProfileId.value == id) clearWorkspace()
            connections.disconnect(id)
        }
    }

    fun deleteProfile(p: ConnectionProfile) {
        viewModelScope.launch {
            if (_selectedProfileId.value == p.id) { _selectedProfileId.value = null; clearWorkspace() }
            connections.disconnect(p.id)
            secrets.deleteImportedKey(p.id)
            secrets.forgetPassword(p.id)
            repo.delete(p.id)
            _screen.value = Screen.Main
        }
    }

    // ---- workspaces and sessions -----------------------------------------

    private fun clearWorkspace() {
        workspaceJob?.cancel(); chatJob?.cancel(); adoptJob?.cancel()
        _chat.value?.stop()
        offlineJob?.cancel(); _offlineView.value = null
        _workspace.value = null; _chat.value = null; _sessionId.value = null; _sessionLoading.value = false
    }

    fun openWorkspace(path: String) {
        val p = path.trim()
        val conn = selectedConnection.value ?: return
        if (p.isEmpty()) return
        clearWorkspace()
        _pendingFolder.value = null
        _workspace.value = WorkspaceUi.Opening(p)
        _tab.value = Tab.Chat
        showSnapshot(conn.profile.id, p)
        workspaceJob = viewModelScope.launch {
            try {
                val info = conn.inspectFolder(p) // `~` forms become absolute
                if (info.absolute != p) _workspace.value = WorkspaceUi.Opening(info.absolute)
                if (!info.exists) {
                    if (conn.profile.kind == ProfileKind.LocalTermux) {
                        conn.createFolder(info.absolute) // on the phone: silently
                    } else {
                        _workspace.value = null // back on the folder screen, with the question on top
                        _pendingFolder.value = PendingFolder(info.absolute, conn.profile.name)
                        return@launch
                    }
                }
                openResolved(conn, info.absolute)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _workspace.value = WorkspaceUi.Failed(p, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** The user agreed to create the missing folder on the SSH server. */
    fun confirmCreateFolder() {
        val pending = _pendingFolder.value ?: return
        val conn = selectedConnection.value ?: return
        _pendingFolder.value = null
        _workspace.value = WorkspaceUi.Opening(pending.absolute)
        workspaceJob = viewModelScope.launch {
            try {
                conn.createFolder(pending.absolute)
                openResolved(conn, pending.absolute)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _workspace.value = WorkspaceUi.Failed(pending.absolute, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun cancelCreateFolder() { _pendingFolder.value = null }

    private suspend fun openResolved(conn: ServerConnection, abs: String) {
        val ws = connections.workspace(conn, abs)
        _workspace.value = WorkspaceUi.Open(abs, ws)
        repo.get(conn.profile.id)?.let { repo.upsert(it.withRecentWorkspace(abs)) }
        adoptJob?.cancel()
        // A first message filed offline made its session when the outbox flushed: the landing chat moves into it.
        adoptJob = viewModelScope.launch {
            ws.createdByOutbox.collect { id -> if (_sessionId.value == null && _chat.value != null) selectSession(id) }
        }
        selectNewestOrLanding(ws)
    }

    /** "Restart Crush" (D45): null when idle, the line to show while the server restarts, or the failure. */
    sealed interface CrushRestart {
        data object Running : CrushRestart
        data class Failed(val message: String) : CrushRestart
    }
    private val _crushRestart = MutableStateFlow<CrushRestart?>(null)
    val crushRestart: StateFlow<CrushRestart?> = _crushRestart.asStateFlow()
    fun dismissCrushRestart() { if (_crushRestart.value is CrushRestart.Failed) _crushRestart.value = null }

    /**
     * Restarts the Crush server of the selected connection, then reopens every workspace that was open
     * and swaps the current one in place, so the settings screen carries on with the new session.
     */
    fun restartCrush() {
        val ui = _crushSettings.value as? CrushSettingsUi.Ready
        val conn = ui?.connection ?: selectedConnection.value ?: return
        if (_crushRestart.value is CrushRestart.Running) return
        val current = _workspace.value?.path?.takeIf { conn === selectedConnection.value }
        _crushRestart.value = CrushRestart.Running
        workspaceJob?.cancel(); chatJob?.cancel()
        _chat.value?.stop()
        _chat.value = null; _sessionId.value = null
        workspaceJob = viewModelScope.launch {
            try {
                val paths = connections.restartServer(conn)
                val open = (paths + listOfNotNull(current)).distinct()
                var last: Throwable? = null
                for (p in open) {
                    try {
                        if (p == current) openResolved(conn, p) else connections.workspace(conn, p)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        last = e
                        if (p == current) _workspace.value = WorkspaceUi.Failed(p, e.message ?: e.javaClass.simpleName)
                    }
                }
                if (ui != null) {
                    try {
                        _crushSettings.value = ui.copy(session = connections.workspace(conn, ui.session.path))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        last = e
                        _crushSettings.value = CrushSettingsUi.Failed(ui.title, e.message ?: e.javaClass.simpleName)
                    }
                }
                _crushRestart.value = last?.let { CrushRestart.Failed("Crush restarted, but a workspace did not reopen: " + (it.message ?: it.javaClass.simpleName)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _workspace.value = current?.let { WorkspaceUi.Failed(it, e.message ?: e.javaClass.simpleName) }
                _crushRestart.value = CrushRestart.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private var updateJob: Job? = null

    /**
     * "Update" of the Termux banner (D65), on the user's tap only: installs the pinned Crush, restarts the server,
     * reopens the workspaces. The connection refuses while an agent is working and reports progress and errors.
     */
    fun updateTermuxCrush() {
        val conn = selectedConnection.value ?: return
        if (updateJob?.isActive == true) return
        val current = _workspace.value?.path
        updateJob = viewModelScope.launch {
            conn.updateTermuxCrush {
                workspaceJob?.cancel(); chatJob?.cancel()
                _chat.value?.stop()
                _chat.value = null; _sessionId.value = null
                val paths = connections.restartServer(conn)
                for (p in (paths + listOfNotNull(current)).distinct()) {
                    try {
                        if (p == current) openResolved(conn, p) else connections.workspace(conn, p)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (p == current) _workspace.value = WorkspaceUi.Failed(p, e.message ?: e.javaClass.simpleName)
                    }
                }
            }
        }
    }

    private val _crushSettings = MutableStateFlow<CrushSettingsUi?>(null)
    val crushSettings: StateFlow<CrushSettingsUi?> = _crushSettings.asStateFlow()
    private var settingsJob: Job? = null

    private fun short(name: String) = if (name.length > 28) name.take(27) + "\u2026" else name

    /**
     * "Crush settings" of a connection (D48): its global config. Needs a connected server; connects first when it
     * is not (the drawer asks before). Any open workspace of the connection serves the API calls, else the default
     * folder is opened quietly.
     */
    fun openCrushSettings(profileId: String) {
        val profile = profiles.value.firstOrNull { it.id == profileId } ?: return
        val title = "Crush settings \u00b7 ${short(profile.name)}"
        _crushSettings.value = CrushSettingsUi.Loading(title)
        _screen.value = Screen.CrushSettings
        settingsJob?.cancel()
        settingsJob = viewModelScope.launch {
            try {
                if (connections.existing(profileId)?.state?.value !is ConnectionState.Connected) {
                    if (_selectedProfileId.value == profileId) connect(profileId) else selectProfile(profileId)
                    _screen.value = Screen.CrushSettings
                    withTimeout(180_000) {
                        connections.connections.flatMapLatest { it[profileId]?.state ?: flowOf(ConnectionState.Disconnected) }
                            .first { it is ConnectionState.Connected || it is ConnectionState.Failed }
                    }
                }
                val conn = connections.existing(profileId)?.takeIf { it.state.value is ConnectionState.Connected }
                    ?: throw IllegalStateException("${profile.name} is not connected.")
                val ws = connections.anyWorkspace(profileId) ?: run {
                    val folder = folderSettings.defaults.first().forProfile(profile)
                    val info = conn.inspectFolder(folder)
                    if (!info.exists) {
                        if (profile.kind == ProfileKind.LocalTermux) conn.createFolder(info.absolute)
                        else throw IllegalStateException("Open a folder on ${profile.name} first: its default folder ${info.absolute} does not exist.")
                    }
                    connections.workspace(conn, info.absolute)
                }
                _crushSettings.value = CrushSettingsUi.Ready(
                    title, dev.ilgax.crushmobile.domain.settings.ConfigScope.Global, conn, ws,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _crushSettings.value = CrushSettingsUi.Failed(title, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** "Project settings" of a folder of the selected connection (D48): that folder's own `.crush/crush.json`. */
    fun openProjectSettings(path: String) {
        val conn = selectedConnection.value ?: return
        val title = "Project settings \u00b7 ${short(path.trimEnd('/').substringAfterLast('/').ifBlank { path })}"
        _crushSettings.value = CrushSettingsUi.Loading(title)
        _screen.value = Screen.CrushSettings
        settingsJob?.cancel()
        settingsJob = viewModelScope.launch {
            try {
                val ws = connections.workspace(conn, path)
                _crushSettings.value = CrushSettingsUi.Ready(
                    title, dev.ilgax.crushmobile.domain.settings.ConfigScope.Project, conn, ws,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _crushSettings.value = CrushSettingsUi.Failed(title, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun openSessionSettings(sessionId: String) { _screen.value = Screen.SessionSettings(sessionId) }

    fun closeWorkspace() {
        val conn = selectedConnection.value
        val path = _workspace.value?.path
        clearWorkspace()
        if (conn != null && path != null) viewModelScope.launch { runCatching { connections.closeWorkspace(conn.profile.id, path) } }
    }

    private fun openSession(): WorkspaceSession? = (_workspace.value as? WorkspaceUi.Open)?.session

    fun selectSession(id: String) {
        val ws = openSession() ?: return
        if (_sessionId.value == id && _chat.value != null) return
        chatJob?.cancel()
        _chat.value?.stop()
        _chat.value = null
        _sessionId.value = id
        _sessionLoading.value = true
        _tab.value = Tab.Chat
        selectedProfileId.value?.let { showSnapshot(it, ws.path, id) }
        chatJob = viewModelScope.launch {
            try {
                _chat.value = ws.openChat(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _sessionId.value = null
            } finally {
                _sessionLoading.value = false
            }
        }
    }

    /**
     * "New session" (D71), as the TUI's `newSession`: the chat goes to the landing state of the folder with no session.
     * The session is made by the first send (`ensureSession`), so leaving this state leaves nothing behind. Already
     * there is a no-op.
     */
    fun newSession() {
        val ws = openSession() ?: return
        if (_sessionId.value == null && _chat.value?.sessionId?.value == null && _chat.value != null) return
        startLanding(ws)
    }

    private fun startLanding(ws: WorkspaceSession) {
        chatJob?.cancel()
        _chat.value?.stop()
        _chat.value = null
        _sessionId.value = null
        _sessionLoading.value = true
        _tab.value = Tab.Chat
        chatJob = viewModelScope.launch {
            try {
                val c = ws.openNewChat()
                _chat.value = c
                // The first send makes the session: from then on the selection follows it.
                launch {
                    val id = c.sessionId.filterNotNull().first()
                    if (_chat.value === c) _sessionId.value = id
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                _sessionLoading.value = false
            }
        }
    }

    /** No session left to show: the landing state, as the TUI starts in. */
    private fun selectNewestOrLanding(ws: WorkspaceSession) {
        ws.sessions.value.firstOrNull()?.let { selectSession(it.id) } ?: startLanding(ws)
    }

    /**
     * The TUI's `initializeProject` (D54): a new session, Crush's init prompt sent as its first message, and the project
     * marked initialized so it is not asked again.
     */
    fun initializeProject() {
        val ws = openSession() ?: return
        viewModelScope.launch {
            try {
                val prompt = ws.initPrompt()
                selectSession(ws.createSession().id)
                chatJob?.join()
                _chat.value?.send(prompt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _chat.value?.reportWarning("Failed to initialize project: ${e.message}")
            }
            runCatching { ws.markInitialized() }
        }
    }

    /** "Nope" on the init prompt: just mark the project initialized. */
    fun skipInitialize() {
        val ws = openSession() ?: return
        viewModelScope.launch { runCatching { ws.markInitialized() } }
    }

    fun deleteSession(id: String) {
        val ws = openSession() ?: return
        viewModelScope.launch {
            runCatching { ws.deleteSession(id) }
            if (_sessionId.value == id) {
                chatJob?.cancel(); _chat.value?.stop(); _chat.value = null; _sessionId.value = null
                selectNewestOrLanding(ws)
            }
        }
    }

    /**
     * Deletes [ids] one after the other (D50); [onDone] gets the failures ("title: reason"), empty when all went.
     * If the open session is among them the next one is selected, as for a single delete.
     */
    fun deleteSessions(ids: List<String>, onDone: (List<String>) -> Unit) {
        val ws = openSession() ?: return
        viewModelScope.launch {
            val failures = mutableListOf<String>()
            for (id in ids) {
                val title = ws.sessions.value.firstOrNull { it.id == id }?.title?.ifBlank { null } ?: "New session"
                try {
                    ws.deleteSession(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += "$title: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            if (_sessionId.value in ids && ws.sessions.value.none { it.id == _sessionId.value }) {
                chatJob?.cancel(); _chat.value?.stop(); _chat.value = null; _sessionId.value = null
                selectNewestOrLanding(ws)
            }
            onDone(failures)
        }
    }

    private val _hyperSignIn = MutableStateFlow<HyperSignIn?>(null)

    /** The running "Use Prism (Charm Hyper)" sign-in, shown as a sheet over the chat (D37). */
    val hyperSignIn: StateFlow<HyperSignIn?> = _hyperSignIn.asStateFlow()

    fun startHyperSignIn() {
        val ws = openSession() ?: return
        _hyperSignIn.value?.cancel()
        // Hyper is reached from the phone; only the resulting credential goes to the Crush server.
        val prefs = appContext.getSharedPreferences("hyper", Context.MODE_PRIVATE)
        val id = prefs.getString("client_id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("client_id", it).apply() }
        val auth = HyperAuthClient(OkHttpClient(), "Crush (${Build.MODEL})", id)
        _hyperSignIn.value = HyperSignIn(auth, ws, viewModelScope).also { it.start() }
    }

    fun closeHyperSignIn() {
        _hyperSignIn.value?.cancel()
        _hyperSignIn.value = null
    }

    private val _providerSignIn = MutableStateFlow<ProviderSignIn?>(null)

    /** The running ChatGPT, Grok or GitHub Copilot sign-in (D76), shown as a sheet. */
    val providerSignIn: StateFlow<ProviderSignIn?> = _providerSignIn.asStateFlow()

    /** Starts the account sign-in of [provider] (the flows run on the phone; only the token goes to the Crush server). */
    fun startProviderSignIn(provider: AccountProvider) {
        val ws = openSession() ?: return
        _providerSignIn.value?.cancel()
        _providerSignIn.value = ProviderSignIn(provider, OkHttpClient(), ws, viewModelScope).also { it.start() }
    }

    /** A re-authenticate prompt (D76): the providers with an account sign-in start it, Hyper its own. Returns false for any other. */
    fun startReSignIn(providerId: String): Boolean {
        if (providerId == "hyper") { startHyperSignIn(); return true }
        val p = AccountProvider.byId(providerId) ?: return false
        startProviderSignIn(p)
        return true
    }

    fun closeProviderSignIn() {
        _providerSignIn.value?.cancel()
        _providerSignIn.value = null
    }

    fun retryAgent() {
        val ws = openSession() ?: return
        viewModelScope.launch { ws.retryAgentInit() }
    }

    override fun onCleared() { _chat.value?.stop(); _hyperSignIn.value?.cancel(); _providerSignIn.value?.cancel() }
}
