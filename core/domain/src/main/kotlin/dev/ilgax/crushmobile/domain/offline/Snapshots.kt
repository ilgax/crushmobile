package dev.ilgax.crushmobile.domain.offline

import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A transcript as the chat shows it: the messages and the sub-agent transcripts hanging off them. */
@Serializable
public data class TranscriptSnapshot(
    val sessionId: String,
    val messages: List<Message> = emptyList(),
    val nested: Map<String, List<Message>> = emptyMap(),
    val savedAt: Long = 0L,
)

/** Last-known data for showing something before (or without) a connection (D58). */
public interface SnapshotStore {
    public suspend fun loadSessions(connectionId: String, workspace: String): List<Session>?
    public suspend fun saveSessions(connectionId: String, workspace: String, sessions: List<Session>)

    /** Reading counts as opening: the transcript becomes the most recently used one of the connection. */
    public suspend fun loadTranscript(connectionId: String, workspace: String, sessionId: String): TranscriptSnapshot?

    /** Saves [snapshot]; transcripts beyond [SnapshotLru.LIMIT] per connection (least recently opened) are evicted. */
    public suspend fun saveTranscript(connectionId: String, workspace: String, snapshot: TranscriptSnapshot)

    public suspend fun clearAll()
}

/** One transcript file in a connection's index. */
@Serializable
public data class LruEntry(val workspace: String, val sessionId: String, val file: String, val openedAt: Long)

/** Pure least-recently-opened bookkeeping for the transcripts of one connection. */
public object SnapshotLru {
    public const val LIMIT: Int = 20

    /** [entries] with [entry] opened now (first), the rest by recency, and the entries that no longer fit. */
    public fun touch(entries: List<LruEntry>, entry: LruEntry, limit: Int = LIMIT): Pair<List<LruEntry>, List<LruEntry>> {
        val rest = entries.filterNot { it.workspace == entry.workspace && it.sessionId == entry.sessionId }.sortedByDescending { it.openedAt }
        val ordered = listOf(entry) + rest
        return ordered.take(limit) to ordered.drop(limit)
    }
}

/** Runs the latest submitted block [delayMs] after the last submission; used so streaming does not write on every token. */
public class Debouncer(private val scope: CoroutineScope, private val delayMs: Long) {
    private var job: Job? = null

    public fun submit(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch { delay(delayMs); block() }
    }
}
