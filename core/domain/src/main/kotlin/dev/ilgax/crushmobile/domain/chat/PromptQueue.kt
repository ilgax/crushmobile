package dev.ilgax.crushmobile.domain.chat

/**
 * What the queue pill shows (D52): the last prompt list fetched from the server plus prompts sent behind a
 * busy turn that no fetch has reported yet. Mirrors the TUI's `promptQueue` (`internal/ui/model/prompt_queue.go`):
 * equal-text prompts match one to one, so a pending prompt repeating one already queued may briefly under-count.
 */
public data class PromptQueue(
    val fetched: List<String> = emptyList(),
    val pending: List<Pending> = emptyList(),
    val nextId: Long = 0,
) {
    /** A prompt we sent that the server's queue may not hold yet; [settled] once the send call finished. */
    public data class Pending(val id: Long, val prompt: String, val settled: Boolean = false)

    /** The fetched queue followed by the unreported pending prompts. */
    public val items: List<String> get() = fetched + pending.map { it.prompt }

    /** The number the pill shows. */
    public val shown: Int get() = fetched.size + pending.size

    /** True when the server queue holds prompts; pending ones do not count, there is nothing to clear for them yet. */
    public val serverQueued: Boolean get() = fetched.isNotEmpty()

    /** Stores a fetched queue; settled pending prompts and any the fetch reports are dropped (the server owns them now). */
    public fun withFetched(list: List<String>): PromptQueue {
        val unmatched = HashMap<String, Int>()
        list.forEach { unmatched.merge(it, 1, Int::plus) }
        val kept = pending.filterNot { p ->
            val n = unmatched[p.prompt] ?: 0
            if (n > 0) { unmatched[p.prompt] = n - 1; true } else p.settled
        }
        return copy(fetched = list, pending = kept)
    }

    /** Empties the server side (after a clear) together with settled submissions. */
    public fun clearedServer(): PromptQueue = withFetched(emptyList())

    /** Records a prompt sent behind a busy turn; returns the new queue and the id to [settle] it with. */
    public fun added(prompt: String): Pair<PromptQueue, Long> {
        val id = nextId + 1
        return copy(pending = pending + Pending(id, prompt), nextId = id) to id
    }

    /** Marks a submission finished; it stays shown until a fetch reports it (or not). */
    public fun settled(id: Long): PromptQueue = copy(pending = pending.map { if (it.id == id) it.copy(settled = true) else it })

    public fun reset(): PromptQueue = copy(fetched = emptyList(), pending = emptyList())
}
