package dev.ilgax.crushmobile.domain.session

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.api.model.Session
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class SessionSummaryTest {
    @Test fun `undo applies when the session points at a checkpoint, as the server decides`() {
        assertFalse(SessionSummary.canUndo(null))
        assertFalse(SessionSummary.canUndo(Session(id = "s", summaryMessageId = "")))
        assertTrue(SessionSummary.canUndo(Session(id = "s", summaryMessageId = "m1")))
    }

    @Test fun `busy answer becomes the app's message and other errors keep the server's text`() {
        val busy = CrushApiException(500, CrushApi.SESSION_BUSY)
        assertTrue(SessionSummary.isBusy(busy))
        assertEquals(SessionSummary.BUSY, SessionSummary.errorText(busy))
        val nothing = CrushApiException(500, "this session has no compaction to undo")
        assertFalse(SessionSummary.isBusy(nothing))
        assertEquals("this session has no compaction to undo", SessionSummary.errorText(nothing))
        assertEquals("timeout", SessionSummary.errorText(IOException("timeout")))
    }
}
