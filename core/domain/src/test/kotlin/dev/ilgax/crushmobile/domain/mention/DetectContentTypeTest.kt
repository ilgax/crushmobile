package dev.ilgax.crushmobile.domain.mention

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DetectContentTypeTest {
    @Test
    fun `answers like http DetectContentType`() {
        val cases = Golden.load("sniff") as JsonArray
        assertTrue(cases.size > 400)
        val seen = HashSet<String>()
        for (c in cases.map { it.jsonObject }) {
            val hex = c["hex"]!!.jsonPrimitive.content
            val want = c["mime"]!!.jsonPrimitive.content
            seen += want
            assertEquals(want, DetectContentType.of(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()), "bytes $hex")
        }
        // the recorded cases reach most of the table
        assertTrue(seen.containsAll(listOf("image/png", "image/jpeg", "text/html; charset=utf-8", "text/plain; charset=utf-8", "application/octet-stream", "video/mp4", "application/zip")), "$seen")
    }

    @Test
    fun `looks at the first 512 bytes only`() {
        assertEquals("text/plain; charset=utf-8", DetectContentType.of(ByteArray(512) { 'a'.code.toByte() } + byteArrayOf(0)))
        assertEquals("application/octet-stream", DetectContentType.of(ByteArray(511) { 'a'.code.toByte() } + byteArrayOf(0)))
        assertEquals("text/plain; charset=utf-8", DetectContentType.of(ByteArray(0)))
    }
}
