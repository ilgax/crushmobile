package dev.ilgax.crushmobile.domain.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SessionFormatTest {
    @Test fun `tokens are shortened like the sidebar`() {
        assertEquals("950", SessionFormat.tokens(950))
        assertEquals("12.3K", SessionFormat.tokens(12_300))
        assertEquals("12K", SessionFormat.tokens(12_000))
        assertEquals("1.5M", SessionFormat.tokens(1_500_000))
        assertEquals("2M", SessionFormat.tokens(2_000_000))
    }

    @Test fun `cost has two decimals`() {
        assertEquals("$0.00", SessionFormat.cost(0.0))
        assertEquals("$1.24", SessionFormat.cost(1.236))
    }
}
