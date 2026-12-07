package dev.ilgax.crushmobile.session

import android.net.ConnectivityManager
import android.net.Network
import dev.ilgax.crushmobile.api.NetworkMonitor
import dev.ilgax.crushmobile.api.NetworkStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn

/** The default network from [ConnectivityManager.registerDefaultNetworkCallback]; the id changes when the default network does. */
class AndroidNetworkMonitor(private val cm: ConnectivityManager, scope: CoroutineScope) : NetworkMonitor {
    private fun current(): NetworkStatus {
        val n = cm.activeNetwork
        return if (n != null) NetworkStatus(true, n.networkHandle.toString()) else NetworkStatus(false, null)
    }

    private val raw: Flow<NetworkStatus> = callbackFlow {
        var last: Long? = current().takeIf { it.available }?.networkId?.toLong()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                last = network.networkHandle
                trySend(NetworkStatus(true, network.networkHandle.toString()))
            }
            override fun onLost(network: Network) {
                // A callback for a network that is no longer the default is not an outage.
                if (last == network.networkHandle) { last = null; trySend(NetworkStatus(false, null)) }
            }
        }
        cm.registerDefaultNetworkCallback(cb)
        trySend(current())
        awaitClose { cm.unregisterNetworkCallback(cb) }
    }.distinctUntilChanged()

    /** Shared so that every workspace and the UI see the same values; always holds the latest. */
    private val shared = raw.stateIn(scope, SharingStarted.Eagerly, current())

    override val status: Flow<NetworkStatus> = shared
}
