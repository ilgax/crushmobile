package dev.ilgax.crushmobile.domain.session

import dev.ilgax.crushmobile.api.model.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The dot a session row shows (D59). Declared in the order of precedence: needs you, then working, then unread. */
public enum class SessionDot { NeedsYou, Working, Unread }

/** Where the device remembers, per connection and workspace, the `updated_at` of each session when it was last on screen. */
public interface SeenStore {
    public suspend fun load(connectionId: String, workspace: String): Map<String, Long>
    public suspend fun save(connectionId: String, workspace: String, seen: Map<String, Long>)
}

/**
 * What is known of the sessions of one workspace (D59). The server only sends permission and question prompts for the
 * session a client views, and its session events carry no busy flag, so [busy] comes from the session list and message
 * events, [needs] from the prompts seen while a session was on screen, and [seen] from this device.
 */
public data class SessionStatus(
    val busy: Set<String> = emptySet(),
    /** Pending prompt keys per session. */
    val needs: Map<String, Set<String>> = emptyMap(),
    /** `updated_at` of each known top-level session. */
    val updated: Map<String, Long> = emptyMap(),
    /** `updated_at` of each session as of the last time it was on screen. */
    val seen: Map<String, Long> = emptyMap(),
    val viewing: String? = null,
    /** A GPG or SSH prompt is open; it belongs to the workspace, so it counts for the session on screen. */
    val credential: Boolean = false,
) {
    public fun dot(id: String): SessionDot? = when {
        needs[id].orEmpty().isNotEmpty() || (credential && id == viewing) -> SessionDot.NeedsYou
        id in busy -> SessionDot.Working
        id != viewing && seen[id]?.let { (updated[id] ?: 0L) > it } == true -> SessionDot.Unread
        else -> null
    }

    /** The dot of every session that has one. */
    public val dots: Map<String, SessionDot>
        get() = (updated.keys + busy + needs.keys + listOfNotNull(viewing)).mapNotNull { id -> dot(id)?.let { id to it } }.toMap()

    /** For the menu button: needs-you if another session needs you, else unread if another is unread, else none. */
    public val others: SessionDot?
        get() {
            val d = dots.filterKeys { it != viewing }.values
            return when {
                SessionDot.NeedsYou in d -> SessionDot.NeedsYou
                SessionDot.Unread in d -> SessionDot.Unread
                else -> null
            }
        }
}

/** Keeps [SessionStatus] up to date from what the workspace connection reports; [onSeen] gets the seen map whenever it changes. */
public class SessionStatusTracker(private val onSeen: (Map<String, Long>) -> Unit = {}) {
    private val _state = MutableStateFlow(SessionStatus())
    public val state: StateFlow<SessionStatus> = _state.asStateFlow()

    private fun change(f: (SessionStatus) -> SessionStatus) {
        var before: Map<String, Long> = emptyMap()
        var after: Map<String, Long> = emptyMap()
        _state.update { s ->
            before = s.seen
            f(s).settle().also { after = it.seen }
        }
        if (after != before) onSeen(after)
    }

    /** The session on screen counts as seen as of its latest update. */
    private fun SessionStatus.settle(): SessionStatus {
        val v = viewing ?: return this
        val u = updated[v] ?: return this
        return if (seen[v] == u) this else copy(seen = seen + (v to u))
    }

    /** Loads what the device stored; anything already seen in this run stays. */
    public fun loadSeen(stored: Map<String, Long>) = change { it.copy(seen = stored + it.seen) }

    /** [id] is now on screen (null: none); its prompts are asked for again by the server. */
    public fun view(id: String?) = change { s ->
        if (id == null) s.copy(viewing = null) else s.copy(viewing = id, needs = s.needs - id)
    }

    /** The whole top-level session list from the server: its busy flags are the truth. */
    public fun replace(sessions: List<Session>) = change { s ->
        val ids = sessions.map { it.id }.toSet()
        s.copy(
            updated = sessions.associate { it.id to it.updatedAt },
            busy = sessions.filter { it.isBusy }.map { it.id }.toSet(),
            needs = s.needs.filterKeys { it in ids },
            seen = s.seen.filterKeys { it in ids },
        )
    }

    /** A session event; its busy flag is not on the wire, so only the time is taken. */
    public fun changed(session: Session, deleted: Boolean) = change { s ->
        if (deleted) {
            s.copy(
                updated = s.updated - session.id, busy = s.busy - session.id, needs = s.needs - session.id, seen = s.seen - session.id,
                viewing = s.viewing?.takeIf { it != session.id },
            )
        } else s.copy(updated = s.updated + (session.id to session.updatedAt))
    }

    /** Activity in a known session (a reply being written) means a run is going. */
    public fun running(id: String) = change { s -> if (id in s.updated && id !in s.busy) s.copy(busy = s.busy + id) else s }

    /** A run ended: nothing is busy or pending for the session any more (queued prompts are found by the next refresh). */
    public fun runCompleted(id: String) = change { s -> s.copy(busy = s.busy - id, needs = s.needs - id) }

    /** A prompt [key] of [id] opened or closed. */
    public fun need(id: String, key: String, pending: Boolean) = change { s ->
        if (id !in s.updated) return@change s
        val keys = s.needs[id].orEmpty().let { if (pending) it + key else it - key }
        s.copy(needs = if (keys.isEmpty()) s.needs - id else s.needs + (id to keys))
    }

    /** The stream was re-established: the server re-delivers prompts for the session on screen only. */
    public fun clearNeeds() = change { it.copy(needs = emptyMap()) }

    public fun credential(open: Boolean) = change { it.copy(credential = open) }
}
