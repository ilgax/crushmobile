package dev.ilgax.crushmobile.domain.mention

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoMatchTest {
    @Test
    fun `answers like filepath Match, errors included`() {
        val cases = Golden.load("match") as JsonArray
        assertTrue(cases.size > 500)
        for (c in cases.map { it as JsonObject }) {
            val p = c["p"]!!.jsonPrimitive.content
            val n = c["n"]!!.jsonPrimitive.content
            val want = c["m"].let { if (it == null || it is JsonNull) null else it.jsonPrimitive.boolean }
            assertEquals(want, GoMatch.match(p, n), "Match(${'"'}$p${'"'}, ${'"'}$n${'"'})")
        }
    }

    @Test
    fun `decodes UTF-8 as Go does`() {
        assertEquals(0x65E5, decodeRune("日".toByteArray(), 0).value)
        assertEquals(3, decodeRune("日".toByteArray(), 0).size)
        val bad = decodeRune(byteArrayOf(0xC0.toByte(), 0x80.toByte()), 0)
        assertEquals(Rune.ERROR, bad.value)
        assertEquals(1, bad.size)
        assertEquals(Rune.ERROR, decodeRune(byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()), 0).value) // a surrogate
        assertEquals(0, decodeRune(ByteArray(0), 0).size)
    }
}
