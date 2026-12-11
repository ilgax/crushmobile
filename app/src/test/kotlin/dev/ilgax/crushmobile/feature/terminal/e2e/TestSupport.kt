package dev.ilgax.crushmobile.feature.terminal.e2e

import dev.ilgax.crushmobile.api.*

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Collects [conn]'s events into a channel so tests can wait for specific ones. */
class EventProbe(conn: WorkspaceConnection, scope: CoroutineScope) {
    val channel: Channel<CrushEvent> = Channel(Channel.UNLIMITED)
    val seen = java.util.concurrent.CopyOnWriteArrayList<CrushEvent>()

    init {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            conn.events.collect { seen.add(it); channel.send(it) }
        }
    }

    /** Waits (default 60 s) for the first event matching [pred], discarding earlier ones. */
    suspend fun <T : CrushEvent> await(timeoutMs: Long = 60_000, pred: (CrushEvent) -> T?): T =
        try {
            withTimeout(timeoutMs) {
                while (true) { pred(channel.receive())?.let { return@withTimeout it } }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("timed out waiting for event; saw: ${seen.map { it::class.simpleName }}")
        }
}

