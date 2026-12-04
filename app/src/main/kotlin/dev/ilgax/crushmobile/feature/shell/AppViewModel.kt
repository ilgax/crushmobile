package dev.ilgax.crushmobile.feature.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.ilgax.crushmobile.domain.chat.ChatController
import dev.ilgax.crushmobile.domain.connection.ConnectionFailure
import dev.ilgax.crushmobile.domain.connection.ConnectionFailureException
import dev.ilgax.crushmobile.domain.connection.ConnectionState
import dev.ilgax.crushmobile.domain.connection.ServerConnection
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.FolderDefaults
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.ilgax.crushmobile.domain.hyper.HyperAuthClient
import dev.ilgax.crushmobile.domain.hyper.HyperSignIn
import okhttp3.OkHttpClient
import java.util.UUID
import javax.inject.Inject

/** Which full screen is showing; [Main] is the chat/terminal area. */
sealed interface Screen {
    data object Main : Screen
    data object Settings : Screen
    data class EditConnection(val profileId: String?) : Screen
    data object TermuxSetup : Screen
}

enum class Tab { Chat, Terminal }

/** State of the workspace the user picked on the selected connection. */
sealed interface WorkspaceUi {
    val path: String
    data class Opening(override val path: String) : WorkspaceUi
    data class Open(override val path: String, val session: WorkspaceSession) : WorkspaceUi
    data class Failed(override val path: String, val message: String) : WorkspaceUi
}

/** Navigation and selection state of the whole app: connection -> workspace -> session (D27). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AppViewModel @Inject constructor(
    private val repo: ProfileRepository,
    private val secrets: SecretStore,
    private val connections: Connections,
    private val keeper: TermuxSetupKeeper,
    private val folderSettings: FolderSettings,
    private val knownHosts: KnownHostsStore,
    val prompts: PromptBridge,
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

    private var connectJob: Job? = null
    private var workspaceJob: Job? = null
    private var chatJob: Job? = null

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
        workspaceJob?.cancel(); chatJob?.cancel()
        _chat.value?.stop()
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
        ws.sessions.value.firstOrNull()?.let { selectSession(it.id) }
    }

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

    fun newSession() {
        val ws = openSession() ?: return
        viewModelScope.launch {
            try { selectSession(ws.createSession().id) } catch (_: Exception) { /* shown by the next refresh */ }
        }
    }

    fun deleteSession(id: String) {
        val ws = openSession() ?: return
        viewModelScope.launch {
            runCatching { ws.deleteSession(id) }
            if (_sessionId.value == id) {
                chatJob?.cancel(); _chat.value?.stop(); _chat.value = null; _sessionId.value = null
                ws.sessions.value.firstOrNull()?.let { selectSession(it.id) }
            }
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

    fun retryAgent() {
        val ws = openSession() ?: return
        viewModelScope.launch { ws.retryAgentInit() }
    }

    override fun onCleared() { _chat.value?.stop(); _hyperSignIn.value?.cancel() }
}
