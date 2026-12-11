package dev.ilgax.crushmobile.domain.offline

import dev.ilgax.crushmobile.api.ConflictException
import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

private class MemOutbox : OutboxStore {
    val state = MutableStateFlow<List<OutboxItem>>(emptyList())
    override val items: StateFlow<List<OutboxItem>> = state
    override suspend fun add(c: String, w: String, s: String, p: String, a: List<PendingAttachment>, h: Boolean, id: String): OutboxItem =
        OutboxItem(id, c, w, s, p, emptyList(), h).also { state.value += it }
    override suspend fun remove(id: String) { state.value = state.value.filterNot { it.id == id } }
    override suspend fun markFailed(id: String, error: String) { state.value = state.value.map { if (it.id == id) it.copy(error = error) else it } }
    override suspend fun retry(id: String) { state.value = state.value.map { if (it.id == id) it.copy(error = null) else it } }
    override suspend fun bindNew(c: String, w: String, s: String) {
        state.value = state.value.map { if (it.connectionId == c && it.workspace == w && it.sessionId == ChatOutbox.NEW) it.copy(sessionId = s) else it }
    }
    override suspend fun readAttachments(item: OutboxItem): List<PendingAttachment> = emptyList()
}

class OutboxFlusherTest {
    private suspend fun MemOutbox.fill(vararg ids: Pair<String, String>) = ids.forEach { (id, sid) -> add("c", "/w", sid, "text $id", emptyList(), false, id) }

    @Test
    fun `sends in order, one at a time, and removes only after acceptance`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "s", "2" to "s", "3" to "t")
        val sent = mutableListOf<String>()
        val r = OutboxFlusher(box).flush("c", "/w", { true }) { item, _ ->
            // still stored while the send runs: nothing is removed before the server accepted it
            assertTrue(box.items.value.any { it.id == item.id })
            sent += item.id
        }
        assertEquals(OutboxFlusher.Outcome.Done, r)
        assertEquals(listOf("1", "2", "3"), sent)
        assertTrue(box.items.value.isEmpty())
    }

    @Test
    fun `a transport error stops the flush and keeps the item and the rest`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "s", "2" to "s")
        val r = OutboxFlusher(box).flush("c", "/w", { true }) { _, _ -> throw IOException("down") }
        assertEquals(OutboxFlusher.Outcome.Retry, r)
        assertEquals(listOf("1", "2"), box.items.value.map { it.id })
        assertTrue(box.items.value.none { it.failed })
    }

    @Test
    fun `a conflict is not the prompt's fault`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "s")
        val r = OutboxFlusher(box).flush("c", "/w", { true }) { _, _ -> throw ConflictException("no stream yet") }
        assertEquals(OutboxFlusher.Outcome.Retry, r)
        assertTrue(box.items.value.none { it.failed })
    }

    @Test
    fun `a refusal marks the item failed, blocks its session and lets others go`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "s", "2" to "s", "3" to "t")
        val sent = mutableListOf<String>()
        val r = OutboxFlusher(box).flush("c", "/w", { true }) { item, _ ->
            if (item.id == "1") throw CrushApiException(400, "bad prompt")
            sent += item.id
        }
        assertEquals(OutboxFlusher.Outcome.Done, r)
        assertEquals(listOf("3"), sent)
        assertEquals(listOf("1", "2"), box.items.value.map { it.id })
        assertTrue(box.items.value[0].failed)
        assertTrue(!box.items.value[1].failed)
    }

    @Test
    fun `first messages of a new session share one session made by the flush (D71)`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to ChatOutbox.NEW, "2" to ChatOutbox.NEW, "3" to "t")
        var made = 0
        val sent = mutableListOf<Pair<String, String>>()
        val r = OutboxFlusher(box).flush("c", "/w", { it == "t" }, create = { "n${++made}" }) { item, _ -> sent += item.id to item.sessionId }
        assertEquals(OutboxFlusher.Outcome.Done, r)
        assertEquals(1, made)
        assertEquals(listOf("1" to "n1", "2" to "n1", "3" to "t"), sent)
        assertTrue(box.items.value.isEmpty())
    }

    @Test
    fun `a send dropped after the session was made retries into the same session (D71)`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to ChatOutbox.NEW, "2" to ChatOutbox.NEW)
        var made = 0
        val r = OutboxFlusher(box).flush("c", "/w", { true }, create = { "n${++made}" }) { _, _ -> throw IOException("dropped") }
        assertEquals(OutboxFlusher.Outcome.Retry, r)
        assertEquals(listOf("n1", "n1"), box.items.value.map { it.sessionId }, "rebound durably before the send")
        val sent = mutableListOf<Pair<String, String>>()
        // a fresh flusher (e.g. after a restart) must not create again
        val r2 = OutboxFlusher(box).flush("c", "/w", { it == "n1" }, create = { "n${++made}" }) { i, _ -> sent += i.id to i.sessionId }
        assertEquals(OutboxFlusher.Outcome.Done, r2)
        assertEquals(1, made)
        assertEquals(listOf("1" to "n1", "2" to "n1"), sent)
    }

    @Test
    fun `a session that cannot be made keeps the first message for a retry`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to ChatOutbox.NEW)
        val r = OutboxFlusher(box).flush("c", "/w", { true }, create = { throw IOException("down") }) { _, _ -> error("not sent") }
        assertEquals(OutboxFlusher.Outcome.Retry, r)
        assertEquals(listOf("1"), box.items.value.map { it.id })
        assertTrue(box.items.value.none { it.failed })
        val r2 = OutboxFlusher(box).flush("c", "/w", { true }, create = { throw CrushApiException(400, "no") }) { _, _ -> error("not sent") }
        assertEquals(OutboxFlusher.Outcome.Done, r2)
        assertTrue(box.items.value.single().failed)
    }

    @Test
    fun `retry puts a failed item back in line`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "s")
        val f = OutboxFlusher(box)
        f.flush("c", "/w", { true }) { _, _ -> throw CrushApiException(500, "boom") }
        assertTrue(box.items.value.single().failed)
        box.retry("1")
        val sent = mutableListOf<String>()
        f.flush("c", "/w", { true }) { i, _ -> sent += i.id }
        assertEquals(listOf("1"), sent)
        assertTrue(box.items.value.isEmpty())
    }

    @Test
    fun `an item of a session that is gone fails without a send`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "gone")
        var called = false
        OutboxFlusher(box).flush("c", "/w", { false }) { _, _ -> called = true }
        assertTrue(!called)
        assertEquals("The session no longer exists", box.items.value.single().error)
    }

    @Test
    fun `only the workspace asked for is flushed`() = runBlocking {
        val box = MemOutbox(); box.fill("1" to "s")
        box.add("c", "/other", "s", "x", emptyList(), false, "2")
        val sent = mutableListOf<String>()
        OutboxFlusher(box).flush("c", "/w", { true }) { i, _ -> sent += i.id }
        assertEquals(listOf("1"), sent)
        assertEquals(listOf("2"), box.items.value.map { it.id })
    }
}

class SnapshotLruTest {
    private fun e(s: String, t: Long) = LruEntry("/w", s, "f$s", t)

    @Test
    fun `keeps the most recently opened and evicts the rest`() {
        var entries = emptyList<LruEntry>()
        val evicted = mutableListOf<LruEntry>()
        for (i in 1..25) {
            val (k, ev) = SnapshotLru.touch(entries, e("s$i", i.toLong()))
            entries = k; evicted += ev
        }
        assertEquals(20, entries.size)
        assertEquals((6..25).map { "s$it" }.reversed(), entries.map { it.sessionId })
        assertEquals((1..5).map { "s$it" }, evicted.map { it.sessionId })
    }

    @Test
    fun `opening an old transcript again protects it`() {
        var entries = (1..20).map { e("s$it", it.toLong()) }.reversed()
        entries = SnapshotLru.touch(entries, e("s1", 100)).first
        val (kept, evicted) = SnapshotLru.touch(entries, e("new", 101))
        assertTrue(kept.any { it.sessionId == "s1" })
        assertEquals(listOf("s2"), evicted.map { it.sessionId })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `debouncer runs only the last submission`() = runTest {
        val d = Debouncer(this, 500)
        val ran = mutableListOf<Int>()
        d.submit { ran += 1 }
        advanceTimeBy(300)
        d.submit { ran += 2 }
        advanceTimeBy(300)
        assertTrue(ran.isEmpty(), "still waiting: the first was replaced")
        advanceTimeBy(300)
        runCurrent()
        assertEquals(listOf(2), ran)
    }
}
