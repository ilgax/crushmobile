package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.transport.TRANSPORT_HOST
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HostConstantsTest {
    /** The Android network security config permits cleartext for this one name (app/res/xml). */
    @Test fun apiAndTransportAgreeOnTheHost() {
        assertEquals("crush", API_HOST)
        assertEquals(TRANSPORT_HOST, API_HOST)
    }
}
