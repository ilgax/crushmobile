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
import java.io.IOException
import java.util.UUID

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
 * 5. [close] calls `DELETE /v1/clients/{client_id}`.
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
    private val connectTimeoutMs: Long = 30_000,
    private val backoffMs: (attempt: Int) -> Long = { n -> minOf(500L shl minOf(n, 5), 10_000L) },
) {
    public enum class State { Idle, Connecting, Connected, Reconnecting, Closed }

    private val _events = MutableSharedFlow<CrushEvent>(replay = 0, extraBufferCapacity = 1024)
    public val events: SharedFlow<CrushEvent> = _events.asSharedFlow()

    private val _workspace = MutableStateFlow<Workspace?>(null)

    /** The current workspace; its id changes when the server restarted and it was re-opened. */
    public val workspace: StateFlow<Workspace?> = _workspace.asStateFlow()

    private val _state = MutableStateFlow(State.Idle)
    public val state: StateFlow<State> = _state.asStateFlow()

    private val workspaceLock = Mutex()
    private var job: Job? = null
    @Volatile private var currentSessionId: String? = null
    @Volatile private var needsReconnectedSignal = false
    @Volatile private var everConnected = false
    @Volatile private var attempt = 0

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

    private suspend fun runLoop(firstAttach: CompletableDeferred<Unit>) {
        attempt = 0
        while (scope.isActive) {
            try {
                val ws = ensureWorkspace()
                eventSource.stream(ws.id, clientId, onConnected = {
                    scope.launch { onAttached(firstAttach) }
                }).collect { _events.emit(it) }
                // Stream ended without error (server closed it, e.g. we fell behind): reconnect.
                needsReconnectedSignal = true
                _state.value = State.Reconnecting
                delay(backoffMs(attempt++))
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceNotFoundException) {
                // Workspace gone: forget it so the next round POSTs a fresh one.
                workspaceLock.withLock { _workspace.value = null }
                needsReconnectedSignal = true
                _state.value = if (everConnected) State.Reconnecting else State.Connecting
                delay(backoffMs(0))
            } catch (e: CrushApiException) {
                if (e.status == 400 && !everConnected) {
                    firstAttach.completeExceptionally(e) // malformed client id etc.: retrying cannot help
                    _state.value = State.Closed
                    return
                }
                needsReconnectedSignal = true
                _state.value = if (everConnected) State.Reconnecting else State.Connecting
                delay(backoffMs(attempt++))
            } catch (e: IOException) {
                needsReconnectedSignal = true
                _state.value = if (everConnected) State.Reconnecting else State.Connecting
                delay(backoffMs(attempt++))
            }
        }
    }

    private suspend fun onAttached(firstAttach: CompletableDeferred<Unit>) {
        val wasConnected = everConnected
        everConnected = true
        attempt = 0
        _state.value = State.Connected
        if (!wasConnected) {
            firstAttach.complete(Unit)
            return
        }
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
