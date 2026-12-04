package dev.ilgax.crushmobile.session

import dev.ilgax.crushmobile.di.AppScope
import dev.ilgax.crushmobile.domain.connection.ConnectionDeps
import dev.ilgax.crushmobile.domain.connection.ServerConnection
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.workspace.WorkspaceSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-wide owner of the live [ServerConnection]s and their open workspaces, so a screen
 * rotation or navigating away does not drop the SSH session or the running chat.
 */
@Singleton
class Connections @Inject constructor(
    private val deps: ConnectionDeps,
    @AppScope private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    private val _connections = MutableStateFlow<Map<String, ServerConnection>>(emptyMap())
    val connections: StateFlow<Map<String, ServerConnection>> = _connections.asStateFlow()

    private val workspaces = HashMap<Pair<String, String>, WorkspaceSession>()

    /** The connection for [profile]; replaced (and the old one closed) when the profile's settings changed. */
    suspend fun connectionFor(profile: ConnectionProfile): ServerConnection = lock.withLock {
        val existing = _connections.value[profile.id]
        if (existing != null && sameTarget(existing.profile, profile)) return existing
        existing?.let { dropLocked(it) }
        ServerConnection(profile, deps, scope).also { c -> _connections.update { it + (profile.id to c) } }
    }

    fun existing(profileId: String): ServerConnection? = _connections.value[profileId]

    /** Returns the open workspace or opens it on the (connected) [connection]. */
    suspend fun workspace(connection: ServerConnection, path: String): WorkspaceSession {
        val key = connection.profile.id to path
        synchronized(workspaces) { workspaces[key] }?.let { return it }
        val ws = connection.openWorkspace(path)
        synchronized(workspaces) { workspaces[key] = ws }
        return ws
    }

    /** Restarts the server of [connection] (D45); its cached workspaces are closed. Returns the paths that were open. */
    suspend fun restartServer(connection: ServerConnection): List<String> {
        val paths = connection.restartServer()
        synchronized(workspaces) { workspaces.keys.removeAll { it.first == connection.profile.id } }
        return paths
    }

    /** Any workspace already open on [profileId] (settings screens need some workspace for the API calls). */
    fun anyWorkspace(profileId: String): WorkspaceSession? =
        synchronized(workspaces) { workspaces.entries.firstOrNull { it.key.first == profileId }?.value }

    suspend fun closeWorkspace(profileId: String, path: String) {
        synchronized(workspaces) { workspaces.remove(profileId to path) }?.close()
    }

    suspend fun disconnect(profileId: String) = lock.withLock {
        _connections.value[profileId]?.let { dropLocked(it) }
    }

    private suspend fun dropLocked(c: ServerConnection) {
        synchronized(workspaces) { workspaces.keys.removeAll { it.first == c.profile.id } }
        _connections.update { it - c.profile.id }
        c.disconnect()
    }

    private fun sameTarget(a: ConnectionProfile, b: ConnectionProfile) =
        a.host == b.host && a.port == b.port && a.user == b.user && a.auth == b.auth &&
            a.socketPath == b.socketPath && a.crushCommand == b.crushCommand
}
