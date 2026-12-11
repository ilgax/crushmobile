package dev.ilgax.crushmobile.session

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** When the app comes back to the foreground, every live connection gets a quick liveness check (reconnects on failure). */
@Singleton
class AppForeground @Inject constructor(
    private val connections: Connections,
    @dev.ilgax.crushmobile.di.AppScope private val scope: CoroutineScope,
) {
    fun install() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                connections.connections.value.values.forEach { it.setFocused(false) }
            }

            override fun onStart(owner: LifecycleOwner) {
                connections.connections.value.values.forEach { it.setFocused(true) }
                connections.connections.value.values.forEach { c -> scope.launch { runCatching { c.checkAlive() } } }
            }
        })
    }
}
