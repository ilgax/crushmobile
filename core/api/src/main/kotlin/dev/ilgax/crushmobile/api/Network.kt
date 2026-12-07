package dev.ilgax.crushmobile.api

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The device's default network: whether there is one and which one ([networkId] changes on Wi-Fi to mobile and back). */
public data class NetworkStatus(val available: Boolean, val networkId: String?)

/** Source of [NetworkStatus] (ConnectivityManager in the app). */
public interface NetworkMonitor {
    public val status: Flow<NetworkStatus>

    public companion object {
        /** For tests and platforms without a monitor: never reports anything, so the network is assumed fine. */
        public val None: NetworkMonitor = object : NetworkMonitor { override val status: Flow<NetworkStatus> = emptyFlow() }
    }
}

/** What a network change asks of the connection. */
public enum class NetworkAction {
    /** Nothing to do (first sight, still offline, same network). */
    None,

    /** Reconnect now; the SSH session is still good. */
    Reconnect,

    /** The default network changed: drop the SSH session (its sockets are dead), then reconnect now. */
    DropAndReconnect,
}

/** Pure decision of what a stream of [NetworkStatus] values means. */
public class NetworkReconnectPolicy {
    private var lastAvailable: Boolean? = null
    private var lastId: String? = null

    public fun onStatus(s: NetworkStatus): NetworkAction {
        val wasAvailable = lastAvailable
        val prevId = lastId
        lastAvailable = s.available
        if (!s.available) return NetworkAction.None // pause; the last id is kept to compare when it is back
        lastId = s.networkId
        if (wasAvailable == null) return NetworkAction.None
        val changed = prevId != null && s.networkId != prevId
        return when {
            changed -> NetworkAction.DropAndReconnect
            !wasAvailable -> NetworkAction.Reconnect
            else -> NetworkAction.None
        }
    }
}

/**
 * Paces reconnect attempts: backoff between tries, no tries (and no backoff burned) while offline, and an
 * immediate retry with a reset backoff when the network returns or changes, or when [kick]ed.
 */
public class ReconnectGate(
    private val backoffMs: (attempt: Int) -> Long,
    private val onNetworkAction: suspend (NetworkAction) -> Unit = {},
) {
    private val policy = NetworkReconnectPolicy()
    private val _online = MutableStateFlow(true)

    /** False while the default network is gone. */
    public val online: StateFlow<Boolean> = _online.asStateFlow()

    private val kicks = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var attempt = 0

    /** Follows [network] until cancelled. */
    public suspend fun observe(network: Flow<NetworkStatus>) {
        network.collect { s ->
            _online.value = s.available
            val action = policy.onStatus(s)
            if (action != NetworkAction.None) {
                onNetworkAction(action)
                kick()
            }
        }
    }

    /** Retry now: resets the backoff and wakes [backoff] or the active stream. */
    public fun kick() {
        attempt = 0
        kicks.trySend(Unit)
    }

    /** Forgets a kick nobody consumed (call before a fresh attempt). */
    public fun clearKick() { kicks.tryReceive() }

    /** Suspends until a [kick]. */
    public suspend fun awaitKick() { kicks.receive() }

    /** The attempt succeeded: the next failure starts from the shortest delay. */
    public fun reset() { attempt = 0 }

    /** Waits before the next attempt: first for the network, then the backoff (cut short by a [kick]). */
    public suspend fun backoff() {
        _online.first { it }
        val d = backoffMs(attempt++)
        withTimeoutOrNull(d) { kicks.receive() }
    }
}
