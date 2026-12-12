package dev.ilgax.crushmobile.domain.offline

import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where a draft lives: one per connection, workspace and session; a session that does not exist yet uses "new". */
public data class DraftKey(val connectionId: String, val workspace: String, val sessionId: String?) {
    public val sessionKey: String get() = sessionId ?: NEW

    public companion object { public const val NEW: String = "new" }
}

/** What the composer holds: the text and the files waiting to go out with it. */
public class Draft(public val text: String, public val attachments: List<PendingAttachment>) {
    public val isEmpty: Boolean get() = text.isEmpty() && attachments.isEmpty()
}

/** Persistent composer drafts (D58). Saving an empty draft clears it. */
public interface DraftStore {
    public suspend fun load(key: DraftKey): Draft?
    public suspend fun save(key: DraftKey, draft: Draft)
    public suspend fun clear(key: DraftKey)
    public suspend fun clearAll()
}

/**
 * The drafts of one session. Writes run one after another in the order they were asked for (a save never overtakes the
 * clear that follows it), so the composer can call them from the UI thread without waiting.
 */
public class SessionDrafts(private val store: DraftStore, private val key: DraftKey, private val scope: CoroutineScope) {
    public suspend fun load(): Draft? = runCatching { store.load(key) }.getOrNull()

    public fun save(text: String, attachments: List<PendingAttachment>) {
        val d = Draft(text, attachments)
        enqueue { store.save(key, d) }
    }

    public fun clear() { enqueue { store.clear(key) } }

    // UNDISPATCHED: the lock is requested in call order; the mutex then serves waiters first come, first served.
    private fun enqueue(op: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { writes.withLock { runCatching { op() } } }
    }

    private companion object { val writes = Mutex() }
}

/** On-disk form of a [Draft] (the bytes are in files named by [DraftAttachment.blob]). */
@kotlinx.serialization.Serializable
public class DraftFile(public val text: String, public val attachments: List<DraftAttachment> = emptyList())

@kotlinx.serialization.Serializable
public class DraftAttachment(public val name: String, public val mimeType: String, public val blob: String, public val path: String? = null)
