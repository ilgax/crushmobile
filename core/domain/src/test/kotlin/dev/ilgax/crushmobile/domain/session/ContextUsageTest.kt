package dev.ilgax.crushmobile.domain.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ContextUsageTest {
    @Test
    fun `percent is prompt plus completion over the window, cut to a whole number`() {
        assertEquals(42, ContextUsage.percent(40_000, 2_600, 100_000)) // 42.6 -> 42, like Go's int()
        assertEquals(0, ContextUsage.percent(0, 0, 200_000))
        assertEquals(100, ContextUsage.percent(150_000, 50_000, 200_000))
        assertEquals(120, ContextUsage.percent(200_000, 40_000, 200_000), "it is not capped")
    }

    @Test
    fun `an unknown window gives no percentage`() {
        assertNull(ContextUsage.percent(10, 10, null))
        assertNull(ContextUsage.percent(10, 10, 0))
    }

    @Test
    fun `levels switch at 80 and 95`() {
        assertEquals(ContextLevel.Normal, ContextUsage.level(79))
        assertEquals(ContextLevel.Warning, ContextUsage.level(80))
        assertEquals(ContextLevel.Warning, ContextUsage.level(94))
        assertEquals(ContextLevel.Critical, ContextUsage.level(95))
    }

    @Test
    fun `estimated usage is prefixed like in the TUI`() {
        assertEquals("42%", ContextUsage.label(42, false))
        assertEquals("~42%", ContextUsage.label(42, true))
    }
}
