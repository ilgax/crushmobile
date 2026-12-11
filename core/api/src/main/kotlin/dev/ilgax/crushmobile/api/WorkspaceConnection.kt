package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.Workspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.util.UUID

/** What [WorkspaceConnection] does about `POST /v1/workspaces/{id}/agent/init`. */
public enum class AgentInit {
    /** Init the agent as an interactive (TUI-like) client. */
    Interactive,

    /** Init as a non-interactive (`crush run`-like) client. */
    NonInteractive,

    /** Never init; the caller does it. */
    None,
}

/**
 * Implements the client lifecycle of docs/server/API.md for one workspace:
 *
 * 1. one random [clientId] per instance (never reused after [close]);
 * 2. `POST /v1/workspaces` then open the event stream right away (the server
 *    drops clients that do not attach within 30 s);
 * 3. on any stream drop, reconnect with exponential backoff, re-report the
 *    current session (which makes the server re-deliver pending prompts) and
 *    emit [CrushEvent.Reconnected] so the UI refetches (no server-side replay);
 * 4. `404` means the workspace is gone (server restarted, grace period over):
 *    POST it again and swap to the new id ([workspace] changes);
 * 5. [close] calls `DELETE /v1/clients/{client_id}`;
 * 6. in the pinned tag the server no longer builds the agent when a workspace opens, so
 *    (per [agentInit]) the agent is initialised once the stream is attached, after a
 *    re-open, and after a reconnect that finds `is_ready=false`. `POST .../agent/init`
 *    is idempotent server-side (an existing agent is kept, only its models/tools are
 *    refreshed), but we skip it when `GET .../agent` already says ready.
 *
 * [events] is hot with no replay: collect it before calling [open] if the first
 * events matter.
 */
public class WorkspaceConnection(
    private val api: CrushApi,
    private val eventSource: CrushEvents,
    public val path: String,
    private val scope: CoroutineScope,
    public val clientId: String = UUID.randomUUID().toString(),
    private val permissionMode: String? = null,
    private val agentInit: AgentInit = AgentInit.Interactive,
    private val connectTimeoutMs: Long = 30_000,
    private val backoffMs: (attempt: Int) -> Long = { n -> minOf(500L shl minOf(n, 5), 10_000L) },
    /** The device's network: offline pauses reconnecting, a return or change reconnects at once. */
    private val network: NetworkMonitor = NetworkMonitor.None,
    /** Called before a network-triggered reconnect; the owner drops its SSH session on [NetworkAction.DropAndReconnect]. */
    private val onNetworkAction: suspend (NetworkAction) -> Unit = {},
    /** Asked at every (re)connect of the event stream: true opens it with `terminal_host=1` so the agent's terminals run on this client (D66). */
    private val hostTerminals: () -> Boolean = { false },
) {
    public enum class State { Idle, Connecting, Connected, Reconnecting, Closed }

    private val _events = MutableSharedFlow<CrushEvent>(replay = 0, extraBufferCapacity = 1024)
    public val events: SharedFlow<CrushEvent> = _events.asSharedFlow()

    private val _workspace = MutableStateFlow<Workspace?>(null)

    /** The current workspace; its id changes when the server restarted and it was re-opened. */
    public val workspace: StateFlow<Workspace?> = _workspace.asStateFlow()

    private val _state = MutableStateFlow(State.Idle)
    public val state: StateFlow<State> = _state.asStateFlow()

    private val _agentInitError = MutableStateFlow<IOException?>(null)

    /** The last automatic agent-init failure (null after a success or when [agentInit] is None). */
    public val agentInitError: StateFlow<IOException?> = _agentInitError.asStateFlow()

    private val gate = ReconnectGate(backoffMs) { onNetworkAction(it) }
    private var networkJob: Job? = null

    /** False while the device has no network (reconnecting is paused). */
    public val online: StateFlow<Boolean> get() = gate.online

    /** Reconnects now (backoff reset), e.g. after a failed liveness check or a dropped SSH session. */
    public fun forceReconnect() { gate.kick() }

    /** Cheap liveness check: a `health` call that must answer within [timeoutMs]; on failure a reconnect starts at once. */
    public suspend fun checkAlive(timeoutMs: Long = 3_000): Boolean {
        if (_state.value == State.Idle || _state.value == State.Closed) return true
        val ok = try {
            withTimeoutOrNull(timeoutMs) { api.health(); true } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            false
        }
        if (!ok) forceReconnect()
        return ok
    }

    private val workspaceLock = Mutex()
    private var job: Job? = null
    @Volatile private var currentSessionId: String? = null
    @Volatile private var needsReconnectedSignal = false
    @Volatile private var everConnected = false

    public val workspaceId: String
        get() = checkNotNull(_workspace.value) { "WorkspaceConnection is not open" }.id

    /**
     * Opens the workspace and returns once the event stream is attached.
     * @throws IOException if the stream does not attach within the connect timeout.
     */
    public suspend fun open(): Workspace {
        check(job == null && _state.value == State.Idle) { "already opened" }
        _state.value = State.Connecting
        val ws = try {
            ensureWorkspace(force = true)
        } catch (e: Throwable) {
            _state.value = State.Idle
            throw e
        }
        val firstAttach = CompletableDeferred<Unit>()
        networkJob = scope.launch { gate.observe(network.status) }
        job = scope.launch { runLoop(firstAttach) }
        try {
            withTimeout(connectTimeoutMs) { firstAttach.await() }
        } catch (e: TimeoutCancellationException) {
            abort()
            throw IOException("event stream did not attach within ${connectTimeoutMs}ms")
        } catch (e: Throwable) {
            abort()
            throw e
        }
        tryEnsureAgent(workspaceId)
        return _workspace.value ?: ws
    }

    /**
     * Runs [block] with the current workspace id. If the server answers 404 (the
     * workspace is gone) the workspace is re-opened once and [block] retried with the new id.
     */
    public suspend fun <T> withWorkspace(block: suspend (workspaceId: String) -> T): T {
        val id = workspaceId
        return try {
            block(id)
        } catch (e: WorkspaceNotFoundException) {
            val fresh = ensureWorkspace(force = true, staleId = id)
            if (fresh.id != id) tryEnsureAgent(fresh.id)
            block(fresh.id)
        }
    }

    /**
     * Tell the server which session this client views (empty = none). Remembered
     * and re-reported after every reconnect, which re-delivers pending prompts.
     */
    public suspend fun setCurrentSession(sessionId: String) {
        currentSessionId = sessionId
        withWorkspace { api.setCurrentSession(it, clientId, sessionId) }
    }

    /** Stops the stream and retires the client (`DELETE /v1/clients/{id}`). Idempotent. */
    public suspend fun close() {
        if (_state.value == State.Closed) return
        _state.value = State.Closed
        withContext(NonCancellable) {
            job?.cancelAndJoin()
            job = null
            networkJob?.cancelAndJoin()
            networkJob = null
            try {
                api.deleteClient(clientId)
            } catch (_: IOException) {
                // Server unreachable: it forgets us after its 10 s detach grace anyway.
            }
        }
    }

    private suspend fun abort() {
        withContext(NonCancellable) {
            job?.cancelAndJoin()
            job = null
            networkJob?.cancelAndJoin()
            networkJob = null
            _state.value = State.Idle
            try { api.deleteClient(clientId) } catch (_: IOException) { }
        }
    }

    /** POSTs the workspace when we have none (or [force]); [staleId] avoids double re-opens by racing callers. */
    private suspend fun ensureWorkspace(force: Boolean = false, staleId: String? = null): Workspace =
        workspaceLock.withLock {
            val cur = _workspace.value
            if (cur != null && !force) return cur
            if (cur != null && staleId != null && cur.id != staleId) return cur // someone already swapped it
            val ws = api.createWorkspace(path = path, clientId = clientId, permissionMode = permissionMode)
            _workspace.value = ws
            ws
        }

    /**
     * Agent init is best effort: without a configured provider the server answers 500
     * ("coder agent configuration is missing") and the workspace is still usable (the
     * caller configures a provider, then calls [CrushApi.initAgent] itself). The failure
     * is published in [agentInitError]; a later reconnect retries.
     */
    private suspend fun tryEnsureAgent(id: String) {
        try {
            ensureAgent(id)
            _agentInitError.value = null
        } catch (e: IOException) {
            _agentInitError.value = e
        }
    }

    /** Inits the agent unless [agentInit] is [AgentInit.None] or the server reports it ready. */
    private suspend fun ensureAgent(id: String) {
        if (agentInit == AgentInit.None) return
        if (api.getAgent(id).isReady) return
        api.initAgent(id, interactive = agentInit == AgentInit.Interactive)
    }

    private suspend fun runLoop(firstAttach: CompletableDeferred<Unit>) {
        while (scope.isActive) {
            try {
                val ws = ensureWorkspace()
                gate.clearKick()
                var kicked = false
                coroutineScope {
                    val stream = launch {
                        eventSource.stream(ws.id, clientId, hostTerminals = hostTerminals(), onConnected = {
                            scope.launch { onAttached(firstAttach) }
                        }).collect { _events.emit(it) }
                    }
                    // A network change or a failed liveness check ends a stream that may be dead without knowing it.
                    val watcher = launch { gate.awaitKick(); kicked = true; stream.cancel() }
                    stream.join()
                    watcher.cancel()
                }
                // Stream ended (server closed it, we fell behind, or we were kicked): reconnect.
                needsReconnectedSignal = true
                _state.value = State.Reconnecting
                if (kicked) gate.reset() else gate.backoff()
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceNotFoundException) {
                // Workspace gone: forget it so the next round POSTs a fresh one.
                workspaceLock.withLock { _workspace.value = null }
                needsReconnectedSignal = true
                _state.value = if (everConnected) State.Reconnecting else State.Connecting
                gate.reset()
                delay(backoffMs(0))
            } catch (e: CrushApiException) {
                if (e.status == 400 && !everConnected) {
                    firstAttach.completeExceptionally(e) // malformed client id etc.: retrying cannot help
                    _state.value = State.Closed
                    return
                }
                needsReconnectedSignal = true
                _state.value = if (everConnected) State.Reconnecting else State.Connecting
                gate.backoff()
            } catch (e: IOException) {
                needsReconnectedSignal = true
                _state.value = if (everConnected) State.Reconnecting else State.Connecting
                gate.backoff()
            }
        }
    }

    private suspend fun onAttached(firstAttach: CompletableDeferred<Unit>) {
        val wasConnected = everConnected
        everConnected = true
        gate.reset()
        _state.value = State.Connected
        if (!wasConnected) {
            firstAttach.complete(Unit)
            return
        }
        // A re-opened workspace (server restart) has no agent yet; a failure here is retried on the next reconnect.
        tryEnsureAgent(workspaceId)
        // Re-report the current session so the server re-delivers pending prompts.
        currentSessionId?.let { sid ->
            try { api.setCurrentSession(workspaceId, clientId, sid) } catch (_: IOException) { }
        }
        if (needsReconnectedSignal) {
            needsReconnectedSignal = false
            _events.emit(CrushEvent.Reconnected)
        }
    }
}
