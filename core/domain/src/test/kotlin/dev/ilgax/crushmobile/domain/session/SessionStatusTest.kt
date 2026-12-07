package dev.ilgax.crushmobile.domain.session

import dev.ilgax.crushmobile.api.model.Session
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SessionStatusTest {
    private fun s(id: String, at: Long = 10, busy: Boolean = false) = Session(id = id, updatedAt = at, isBusy = busy)

    private fun tracker(vararg sessions: Session, saved: MutableList<Map<String, Long>> = mutableListOf()) =
        SessionStatusTracker { saved += it }.also { it.replace(sessions.toList()) }

    private fun SessionStatusTracker.dot(id: String) = state.value.dot(id)

    @Test fun noDotByDefault() {
        val t = tracker(s("a"))
        assertNull(t.dot("a"))
        assertNull(t.state.value.others)
    }

    @Test fun workingFromListAndEvents() {
        val t = tracker(s("a", busy = true), s("b"))
        assertEquals(SessionDot.Working, t.dot("a"))
        t.running("b")
        assertEquals(SessionDot.Working, t.dot("b"))
        t.runCompleted("a")
        assertNull(t.dot("a"))
        t.running("unknown")
        assertNull(t.dot("unknown"))
    }

    @Test fun precedenceNeedsThenWorkingThenUnread() {
        val t = tracker(s("a", at = 10))
        t.view("a")
        t.view(null)
        t.changed(s("a", at = 20), deleted = false)
        assertEquals(SessionDot.Unread, t.dot("a"))
        t.running("a")
        assertEquals(SessionDot.Working, t.dot("a"))
        t.need("a", "p1", true)
        assertEquals(SessionDot.NeedsYou, t.dot("a"))
        t.need("a", "p1", false)
        assertEquals(SessionDot.Working, t.dot("a"))
    }

    @Test fun unreadNeedsABaselineAndClearsWhenViewed() {
        val saved = mutableListOf<Map<String, Long>>()
        val t = tracker(s("a", at = 10), saved = saved)
        t.changed(s("a", at = 20), deleted = false)
        assertNull(t.dot("a")) // never opened on this device
        t.view("a")
        assertEquals(mapOf("a" to 20L), saved.last())
        t.view(null)
        assertNull(t.dot("a"))
        t.changed(s("a", at = 30), deleted = false)
        assertEquals(SessionDot.Unread, t.dot("a"))
        t.view("a")
        assertNull(t.dot("a"))
        assertEquals(mapOf("a" to 30L), saved.last())
    }

    @Test fun updatesWhileViewedDoNotMakeItUnread() {
        val t = tracker(s("a", at = 10))
        t.view("a")
        t.changed(s("a", at = 40), deleted = false)
        t.view("b")
        assertNull(t.dot("a"))
    }

    @Test fun storedSeenSurvivesARestart() {
        val t = SessionStatusTracker()
        t.loadSeen(mapOf("a" to 10L))
        t.replace(listOf(s("a", at = 25), s("b", at = 5)))
        assertEquals(SessionDot.Unread, t.dot("a"))
        assertNull(t.dot("b"))
    }

    @Test fun othersLooksAtOtherSessionsOnly() {
        val t = tracker(s("a", at = 10), s("b", at = 10), s("c", at = 10))
        t.loadSeen(mapOf("a" to 10L, "b" to 10L, "c" to 10L))
        t.view("a")
        t.need("a", "p", true)
        assertNull(t.state.value.others) // the session on screen does not count
        t.changed(s("b", at = 11), deleted = false)
        assertEquals(SessionDot.Unread, t.state.value.others)
        t.need("c", "q", true)
        assertEquals(SessionDot.NeedsYou, t.state.value.others)
        t.need("c", "q", false)
        assertEquals(SessionDot.Unread, t.state.value.others)
    }

    @Test fun workingAloneDoesNotShowOnTheButton() {
        val t = tracker(s("a"), s("b", busy = true))
        t.view("a")
        assertNull(t.state.value.others)
    }

    @Test fun credentialPromptCountsForTheSessionOnScreen() {
        val t = tracker(s("a"), s("b"))
        t.view("a")
        t.credential(true)
        assertEquals(SessionDot.NeedsYou, t.dot("a"))
        assertNull(t.dot("b"))
        t.credential(false)
        assertNull(t.dot("a"))
    }

    @Test fun runCompletedAndReconnectClearPrompts() {
        val t = tracker(s("a"), s("b"))
        t.need("a", "p", true); t.need("b", "q", true)
        t.runCompleted("a")
        assertNull(t.dot("a"))
        assertEquals(SessionDot.NeedsYou, t.dot("b"))
        t.clearNeeds()
        assertNull(t.dot("b"))
    }

    @Test fun openingASessionDropsItsStalePrompts() {
        val t = tracker(s("a"))
        t.need("a", "p", true)
        t.view("a") // the server asks again for what is still pending
        assertNull(t.dot("a"))
        t.need("a", "p", true)
        assertEquals(SessionDot.NeedsYou, t.dot("a"))
    }

    @Test fun deletedAndGoneSessionsAreForgotten() {
        val saved = mutableListOf<Map<String, Long>>()
        val t = tracker(s("a"), s("b"), saved = saved)
        t.loadSeen(mapOf("a" to 10L, "b" to 10L))
        t.changed(s("a"), deleted = true)
        t.replace(listOf(s("b")))
        assertEquals(mapOf("b" to 10L), t.state.value.seen)
    }
}
