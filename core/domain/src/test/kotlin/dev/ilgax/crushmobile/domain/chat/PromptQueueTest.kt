package dev.ilgax.crushmobile.domain.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromptQueueTest {
    @Test
    fun `a prompt sent behind a busy turn shows at once and is dropped when the fetch reports it`() {
        val (q, id) = PromptQueue().added("second")
        assertEquals(listOf("second"), q.items)
        assertEquals(1, q.shown)
        assertFalse(q.serverQueued, "a pending prompt is not on the server yet")
        val settled = q.settled(id)
        assertEquals(1, settled.shown, "it keeps showing until a fetch")
        val fetched = settled.withFetched(listOf("second"))
        assertEquals(listOf("second"), fetched.items)
        assertEquals(1, fetched.shown, "counted once, not as fetched and pending")
        assertTrue(fetched.serverQueued)
    }

    @Test
    fun `a settled prompt the server never queued disappears on the next fetch`() {
        val (q, id) = PromptQueue().added("ran at once")
        assertEquals(0, q.settled(id).withFetched(emptyList()).shown)
    }

    @Test
    fun `an unsettled prompt survives a fetch that does not report it yet`() {
        val (q, _) = PromptQueue(fetched = listOf("a")).added("b")
        assertEquals(listOf("a", "b"), q.withFetched(listOf("a")).items)
    }

    @Test
    fun `equal prompts match one to one`() {
        val (q1, i1) = PromptQueue().added("same")
        val (q2, i2) = q1.added("same")
        val r = q2.settled(i1).settled(i2).withFetched(listOf("same"))
        assertEquals(1, r.shown, "one fetched, the other settled and dropped")
    }

    @Test
    fun `clearing the server side keeps unsettled submissions only`() {
        val (q, _) = PromptQueue(fetched = listOf("a", "b")).added("c")
        val cleared = q.clearedServer()
        assertFalse(cleared.serverQueued)
        assertEquals(listOf("c"), cleared.items)
        assertEquals(0, cleared.reset().shown)
    }
}
