package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.api.AgentInit
import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushEvents
import dev.ilgax.crushmobile.api.NetworkAction
import dev.ilgax.crushmobile.api.CrushVersion
import dev.ilgax.crushmobile.api.NetworkMonitor
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.domain.offline.DraftStore
import dev.ilgax.crushmobile.domain.offline.OutboxStore
import dev.ilgax.crushmobile.domain.offline.SnapshotStore
import dev.ilgax.crushmobile.domain.session.SeenStore
import dev.ilgax.crushmobile.domain.workspace.OfflineBinding
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import dev.ilgax.crushmobile.api.model.VersionInfo
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.AuthKind
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.ProfileKind
import dev.ilgax.crushmobile.domain.termux.TermuxScripts
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import dev.ilgax.crushmobile.transport.FileKeyIdentity
import dev.ilgax.crushmobile.transport.HostKeyPrompt
import dev.ilgax.crushmobile.transport.KnownHostsStore
import dev.ilgax.crushmobile.transport.PasswordProvider
import dev.ilgax.crushmobile.transport.SshAuthFailedException
import dev.ilgax.crushmobile.transport.SshConfig
import dev.ilgax.crushmobile.transport.SshIdentity
import dev.ilgax.crushmobile.transport.SshTransport
import dev.ilgax.crushmobile.transport.TofuHostKeyVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException

/** Where a [ServerConnection] is on its way up. */
public sealed interface ConnectionState {
    public data object Disconnected : ConnectionState
    public data class Connecting(val step: String) : ConnectionState
    public data class Connected(val version: VersionInfo?, val versionWarning: String?) : ConnectionState
    public data class Failed(val failure: ConnectionFailure) : ConnectionState
}

/** Everything a [ServerConnection] needs from the outside; the app supplies the Android-backed ones. */
public class ConnectionDeps(
    public val secrets: SecretStore,
    public val appKey: AppKey,
    public val knownHosts: KnownHostsStore,
    public val prompter: UserPrompter,
    /** Extra environment for a server the connection starts (tests only). */
    public val serverEnv: Map<String, String> = emptyMap(),
    public val hostKeyPromptTimeoutMs: Long = 120_000,
    /** The device's network (D58): offline pauses reconnecting, a change reconnects at once. */
    public val network: NetworkMonitor = NetworkMonitor.None,
    public val outbox: OutboxStore? = null,
    public val drafts: DraftStore? = null,
    public val snapshots: SnapshotStore? = null,
    public val seen: SeenStore? = null,
)

/**
 * One saved server, connected: an SSH session carrying HTTP to the server's unix socket (and
 * exec/PTY channels), the Crush API on top, and the workspaces opened through it. [connect]
 * starts `crush server` over SSH when none is running (R-A, D28).
 */
public class ServerConnection(
    public val profile: ConnectionProfile,
    private val deps: ConnectionDeps,
    private val scope: CoroutineScope,
) : Closeable {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    public val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private var transportOrNull: SshTransport? = null
    private var apiOrNull: CrushApi? = null
    private var eventsOrNull: CrushEvents? = null
    private val workspaces = mutableListOf<WorkspaceSession>()

    private val _reconnecting = MutableStateFlow<Set<String>>(emptySet())

    /** True while an open workspace has lost its event stream and is trying to get it back. */
    public val reconnecting: StateFlow<Boolean> = MutableStateFlow(false).also { out ->
        scope.launch { _reconnecting.collect { out.value = it.isNotEmpty() } }
    }.asStateFlow()

    @Volatile private var lastDropNanos = 0L

    /** Drops the SSH session once per network change however many workspaces notice it (their sockets are dead). */
    private fun dropSessionForNetworkChange() {
        synchronized(this) {
            val now = System.nanoTime()
            if (now - lastDropNanos < 3_000_000_000L) return
            lastDropNanos = now
        }
        transportOrNull?.dropSession()
    }

    /**
     * Quick liveness check for when the app returns to the foreground: a `health` call that must answer in a few seconds.
     * When it does not, the SSH session is dropped and every workspace reconnects at once.
     */
    public suspend fun checkAlive(timeoutMs: Long = 4_000) {
        if (_state.value !is ConnectionState.Connected) return
        val api = apiOrNull ?: return
        val ok = try {
            withTimeoutOrNull(timeoutMs) { api.health(); true } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            false
        }
        if (ok) return
        withContext(Dispatchers.IO) { transportOrNull?.dropSession() }
        synchronized(workspaces) { workspaces.toList() }.forEach { it.connection.forceReconnect() }
    }

    /** Absolute socket path on the server once connected. */
    @Volatile public var socketPath: String? = null
        private set

    public val transport: SshTransport get() = checkNotNull(transportOrNull) { "not connected" }
    public val api: CrushApi get() = checkNotNull(apiOrNull) { "not connected" }

    /**
     * Connects (a no-op when already connected). Failures end in [ConnectionState.Failed]
     * and are also thrown as [ConnectionFailureException].
     */
    public suspend fun connect() {
        if (_state.value is ConnectionState.Connected) return
        _state.value = ConnectionState.Connecting("Connecting to ${profile.host}")
        try {
            withContext(Dispatchers.IO) { doConnect() }
        } catch (e: CancellationException) {
            teardown()
            _state.value = ConnectionState.Disconnected
            throw e
        } catch (e: Throwable) {
            teardown()
            val f = ConnectionFailure.from(e)
            _state.value = ConnectionState.Failed(f)
            throw ConnectionFailureException(f, e)
        }
    }

    private suspend fun doConnect() {
        var rememberedUsed = false
        var attempt = 0
        while (true) {
            val newPassword = arrayOfNulls<CharArray>(1)
            val t = buildTransport(newPassword) { rememberedUsed = true }
            try {
                _state.value = ConnectionState.Connecting("Logging in as ${profile.user}")
                val launcher = CrushServerLauncher(t, profile.socketPath, profile.crushCommand, deps.serverEnv) {
                    _state.value = ConnectionState.Connecting(it)
                }
                val socket = launcher.resolveSocket()
                t.remoteSocketPath = socket // known only after login: it may start with ~
                // The SSH session is up now: a password the user asked us to keep was accepted.
                newPassword[0]?.let { pw -> deps.secrets.savePassword(profile.id, pw) }
                val api = CrushApi(t.okHttpClient())
                _state.value = ConnectionState.Connecting("Looking for the Crush server")
                launcher.ensureStarted(socket, { lastHealthError }) { isUp(api) }
                val version = api.version()
                transportOrNull = t; apiOrNull = api; eventsOrNull = CrushEvents(t.okHttpClient()); socketPath = socket
                _state.value = ConnectionState.Connected(version, versionWarning(version))
                return
            } catch (e: Throwable) {
                runCatching { t.close() }
                // A stored password that no longer works: forget it and ask again, once.
                if (e is SshAuthFailedException && rememberedUsed && attempt++ == 0) {
                    deps.secrets.forgetPassword(profile.id)
                    rememberedUsed = false
                    continue
                }
                throw e
            } finally {
                newPassword[0]?.fill('\u0000')
            }
        }
    }

    @Volatile private var lastHealthError: String? = null

    private suspend fun isUp(api: CrushApi): Boolean {
        repeat(2) { i ->
            try { api.health(); return true } catch (e: IOException) {
                lastHealthError = e.message ?: e.javaClass.simpleName
                if (i == 0) kotlinx.coroutines.delay(500)
            }
        }
        return false
    }

    private suspend fun buildTransport(newPassword: Array<CharArray?>, onRemembered: () -> Unit): SshTransport {
        val cfg = SshConfig(profile.host, profile.port, profile.user, remoteSocketPath = "/nonexistent")
        val verifier = TofuHostKeyVerifier(
            deps.knownHosts,
            HostKeyPrompt { host, port, type, fp ->
                // Called on the connecting (IO) thread; fail closed when nobody answers.
                runBlocking {
                    withTimeoutOrNull(deps.hostKeyPromptTimeoutMs) { deps.prompter.confirmHostKey(profile.name, host, port, type, fp) } ?: false
                }
            },
        )
        val identity: SshIdentity? = when (profile.auth) {
            AuthKind.AppKey -> deps.appKey.identity()
            AuthKind.ImportedKey -> {
                val k = deps.secrets.loadImportedKey(profile.id) ?: throw SshAuthFailedException("No private key is stored for ${profile.name}. Import one in the connection settings.")
                FileKeyIdentity(profile.id, k.privateKey, k.passphrase)
            }
            AuthKind.Password -> null
        }
        val remembered = if (profile.auth == AuthKind.Password) deps.secrets.loadPassword(profile.id) else null
        val passwords = if (profile.auth != AuthKind.Password) null else PasswordProvider { host, user ->
            if (remembered != null) {
                onRemembered()
                return@PasswordProvider remembered.copyOf()
            }
            val answer = runBlocking { deps.prompter.askPassword(profile.name, host, user, retry = false) } ?: return@PasswordProvider null
            if (answer.remember) newPassword[0] = answer.password.copyOf()
            answer.password
        }
        return SshTransport(cfg, identity, verifier, passwords)
    }

    private fun versionWarning(v: VersionInfo): String? {
        if (v.version.removePrefix("v") == PINNED_CRUSH_VERSION.removePrefix("v")) return null
        return "The server runs Crush ${v.version.ifBlank { "(unknown)" }}, this app is built for $PINNED_CRUSH_VERSION. Things may not work."
    }

    /** Opens the workspace at [path] (a path on the server) and waits for its event stream. */
    public suspend fun openWorkspace(path: String, permissionMode: String? = null): WorkspaceSession {
        val conn = WorkspaceConnection(
            api, checkNotNull(eventsOrNull) { "not connected" }, path, scope,
            permissionMode = permissionMode, agentInit = AgentInit.Interactive,
            network = deps.network,
            onNetworkAction = { if (it == NetworkAction.DropAndReconnect) withContext(Dispatchers.IO) { dropSessionForNetworkChange() } },
        )
        val socket = checkNotNull(socketPath) { "not connected" }
        val session = WorkspaceSession(conn, api, scope, files = { ws ->
            val launcher = CrushServerLauncher(transport, profile.socketPath, profile.crushCommand, deps.serverEnv)
            SshConfigFileSource(transport, launcher, socket) { ws.workspace.value?.dataDir to ws.path }
        }, commandFiles = { ws ->
            val launcher = CrushServerLauncher(transport, profile.socketPath, profile.crushCommand, deps.serverEnv)
            SshCommandFileSource(launcher, socket) { ws.workspace.value?.dataDir to ws.path }
        }, offline = OfflineBinding(profile.id, deps.outbox, deps.drafts, deps.snapshots, deps.seen))
        // Subscribe to events before the stream attaches: the flow has no replay.
        session.start()
        try {
            conn.open()
        } catch (e: Throwable) {
            session.stop()
            throw e
        }
        session.afterOpen()
        synchronized(workspaces) { workspaces += session }
        // Track "reconnecting" for the connection indicator until the workspace is closed.
        scope.launch {
            conn.state.takeWhile { it != WorkspaceConnection.State.Closed }.collect { st ->
                _reconnecting.update { if (st == WorkspaceConnection.State.Reconnecting) it + path else it - path }
            }
            _reconnecting.update { it - path }
        }
        return session
    }

    private suspend fun teardown() = withContext(NonCancellable + Dispatchers.IO) {
        val ws = synchronized(workspaces) { workspaces.toList().also { workspaces.clear() } }
        ws.forEach { runCatching { it.close() } }
        runCatching { transportOrNull?.close() }
        transportOrNull = null; apiOrNull = null; eventsOrNull = null; socketPath = null
    }

    /** The paths of the workspaces opened through this connection, in opening order. */
    public fun openPaths(): List<String> = synchronized(workspaces) { workspaces.map { it.path } }

    /**
     * Restarts `crush server` for this connection (D45): closes the open workspaces (running sessions are
     * interrupted), stops the server and starts a fresh one over the same SSH session. On the phone's own
     * Termux the app's `server.pid` logic is used, elsewhere the launcher's /proc scan finds the server by
     * its socket. Returns the paths that were open so the caller can reopen them.
     */
    public suspend fun restartServer(): List<String> = withContext(Dispatchers.IO) {
        val socket = checkNotNull(socketPath) { "not connected" }
        val t = transport
        val paths = openPaths()
        val ws = synchronized(workspaces) { workspaces.toList().also { workspaces.clear() } }
        ws.forEach { runCatching { it.close() } }
        val launcher = CrushServerLauncher(t, profile.socketPath, profile.crushCommand, deps.serverEnv) // quiet: the state stays Connected for the screens
        try {
            if (profile.kind == ProfileKind.LocalTermux) {
                val r = t.run("sh -c " + shellQuote(TermuxScripts.restartServer), 60_000)
                if (!r.ok) throw ServerStartException("Cannot restart Crush: " + r.stderr.trim().ifBlank { "exit ${r.exit}" })
            } else {
                launcher.stopServer(socket)
            }
            launcher.ensureStarted(socket, { lastHealthError }) { isUp(api) }
            val version = api.version()
            _state.value = ConnectionState.Connected(version, versionWarning(version))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val f = ConnectionFailure.from(e)
            _state.value = ConnectionState.Failed(f)
            throw ConnectionFailureException(f, e)
        }
        paths
    }

    /** A folder on the server: its absolute path and whether it exists. */
    public class FolderInfo(public val absolute: String, public val exists: Boolean)

    /** Expands `~` forms on the server (the API wants absolute paths) and checks that the folder exists. */
    public suspend fun inspectFolder(path: String): FolderInfo {
        val p = path.trim()
        val r = transport.run("sh -c " + shellQuote(FolderPaths.inspectScript(p)), 15_000)
        val lines = r.stdout.lines().filter { it.isNotBlank() }
        if (!r.ok || lines.size < 2) throw IOException("Cannot look at $p on the server: " + r.stderr.trim().ifBlank { "exit ${r.exit}" })
        return FolderInfo(lines[0], lines[1].trim() == "1")
    }

    /** `mkdir -p` of [absolute] on the server. */
    public suspend fun createFolder(absolute: String) {
        val r = transport.run("sh -c " + shellQuote(FolderPaths.createScript(absolute)), 15_000)
        if (!r.ok) throw IOException("Cannot create $absolute: " + r.stderr.trim().ifBlank { "exit ${r.exit}" })
    }

    /** Closes workspaces and the SSH session. */
    public suspend fun disconnect() {
        teardown()
        _state.value = ConnectionState.Disconnected
    }

    /** Non-suspending best-effort close (SSH teardown is blocking I/O, so it runs on its own thread). */
    override fun close() {
        Thread { runCatching { runBlocking { disconnect() } } }.apply { isDaemon = true }.start()
    }

    public companion object {
        /** The Crush release this app is built and tested against (D16). */
        public const val PINNED_CRUSH_VERSION: String = "v${CrushVersion.VERSION}"
    }
}

/** Thrown by [ServerConnection.connect] after publishing [ConnectionState.Failed]. */
public class ConnectionFailureException(public val failure: ConnectionFailure, cause: Throwable) :
    IOException(failure.title + ": " + failure.detail, cause)
