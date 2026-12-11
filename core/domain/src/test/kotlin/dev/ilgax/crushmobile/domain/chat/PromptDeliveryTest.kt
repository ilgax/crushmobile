package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.domain.offline.ChatOutbox
import dev.ilgax.crushmobile.domain.offline.OutboxFlusher
import dev.ilgax.crushmobile.domain.offline.OutboxItem
import dev.ilgax.crushmobile.domain.offline.OutboxStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

private class Mem : OutboxStore {
    val state = MutableStateFlow<List<OutboxItem>>(emptyList())
    override val items: StateFlow<List<OutboxItem>> = state
    override suspend fun add(c: String, w: String, s: String, p: String, a: List<PendingAttachment>, h: Boolean, id: String): OutboxItem =
        OutboxItem(id, c, w, s, p, emptyList(), h).also { state.value += it }
    override suspend fun remove(id: String) { state.value = state.value.filterNot { it.id == id } }
    override suspend fun markFailed(id: String, error: String) { state.value = state.value.map { if (it.id == id) it.copy(error = error) else it } }
    override suspend fun retry(id: String) { state.value = state.value.map { if (it.id == id) it.copy(error = null) else it } }
    override suspend fun bindNew(connectionId: String, workspace: String, sessionId: String) {}
    override suspend fun readAttachments(item: OutboxItem): List<PendingAttachment> = emptyList()
}

class PromptDeliveryTest {
    @Test
    fun `steers only when busy, set to steer and not hidden`() {
        assertTrue(PromptDelivery.steers(BusyPromptMode.Steer, busy = true, hidden = false))
        assertFalse(PromptDelivery.steers(BusyPromptMode.Steer, busy = false, hidden = false))
        assertFalse(PromptDelivery.steers(BusyPromptMode.Steer, busy = true, hidden = true))
        assertFalse(PromptDelivery.steers(BusyPromptMode.Queue, busy = true, hidden = false))
        assertFalse(PromptDelivery.steers(BusyPromptMode.Queue, busy = false, hidden = false))
    }

    @Test
    fun `a steered prompt is posted without run id, accepted, and never reaches the outbox`() = runBlocking {
        val box = ChatOutbox(Mem(), "c", "/w")
        val posted = mutableListOf<String?>()
        val r = PromptDelivery.deliver(true, "rid", true, { posted += it }, { box.add("s", "t", emptyList(), false, "rid") })
        assertEquals(PromptDelivery.Result.Accepted, r)
        assertEquals(listOf<String?>(null), posted)
        assertFalse(box.hasItems("s"))
    }

    @Test
    fun `a queued prompt keeps its run id`() = runBlocking {
        val posted = mutableListOf<String?>()
        val r = PromptDelivery.deliver(false, "rid", true, { posted += it }, { error("no refile") })
        assertEquals(PromptDelivery.Result.Accepted, r)
        assertEquals(listOf<String?>("rid"), posted)
    }

    @Test
    fun `a transport error refiles a steered prompt once with its run id and the flusher sends it`() = runBlocking {
        val store = Mem()
        val box = ChatOutbox(store, "c", "/w")
        val r = PromptDelivery.deliver(true, "rid", true, { throw IOException("down") }, { box.add("s", "t", emptyList(), false, "rid") })
        assertEquals(PromptDelivery.Result.Filed, r)
        assertEquals(listOf("rid"), box.items("s").map { it.id })

        val sent = mutableListOf<String>()
        val out = OutboxFlusher(store).flush("c", "/w", { true }) { item, _ -> sent += item.id }
        assertEquals(OutboxFlusher.Outcome.Done, out)
        assertEquals(listOf("rid"), sent)
        assertFalse(box.hasItems("s"))
    }

    @Test
    fun `a refusal is not refiled and a missing outbox loses the prompt with a message`() = runBlocking {
        val refused = PromptDelivery.deliver(true, "rid", true, { throw CrushApiException(400, "bad") }, { error("no refile") })
        assertTrue(refused is PromptDelivery.Result.Refused)
        val lost = PromptDelivery.deliver(false, "rid", false, { throw IOException("down") }, { error("no refile") })
        assertTrue(lost is PromptDelivery.Result.Lost)
    }
}
