package dev.ilgax.crushmobile.domain.mention

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MentionSpanTest {
    private fun b(t: String, c: Int = t.length) = BoxText(t, c)

    @Test
    fun `an at sign at the start or after whitespace opens`() {
        assertEquals(0, MentionSpan.typedAt(b(""), b("@")))
        assertEquals(4, MentionSpan.typedAt(b("see "), b("see @")))
        assertEquals(4, MentionSpan.typedAt(b("see\n"), b("see\n@", 5)))
        assertEquals(2, MentionSpan.typedAt(b("a\t"), b("a\t@", 3)))
    }

    @Test
    fun `an at sign inside a word, a paste or another key does not`() {
        assertNull(MentionSpan.typedAt(b("me"), b("me@")))
        assertNull(MentionSpan.typedAt(b(""), b("@a")))
        assertNull(MentionSpan.typedAt(b(""), b("a")))
        assertNull(MentionSpan.typedAt(b("x"), b("@y", 1)))
    }

    @Test
    fun `the span runs to the next whitespace`() {
        assertEquals(2..4, MentionSpan.span("a @bc d", 2))
        assertEquals(0..2, MentionSpan.span("@ab", 0))
        assertNull(MentionSpan.span("a bc", 2))
        assertNull(MentionSpan.span("@", 3))
    }

    @Test
    fun `sync follows the cursor`() {
        assertEquals(MentionSpan.Sync.Query(""), MentionSpan.sync(b("@", 1), 0))
        assertEquals(MentionSpan.Sync.Query("ab"), MentionSpan.sync(b("@ab", 3), 0))
        assertEquals(MentionSpan.Sync.Query("ab"), MentionSpan.sync(b("x @ab y", 5), 2))
        assertEquals(MentionSpan.Sync.Close, MentionSpan.sync(b("@ab", 0), 0)) // before the @
        assertEquals(MentionSpan.Sync.Close, MentionSpan.sync(b("@ab c", 5), 0)) // past the word
        assertEquals(MentionSpan.Sync.Close, MentionSpan.sync(b("ab", 2), 0)) // the @ is gone
    }

    @Test
    fun `insert replaces the word and adds one space`() {
        val r = MentionSpan.insert("see @sr now", 4, "src/a.kt")!!
        assertEquals("see src/a.kt now", r.text)
        assertEquals(4 + "src/a.kt".length + 1, r.cursor)
        val end = MentionSpan.insert("@x", 0, "a b")!!
        assertEquals("a b ", end.text)
        assertEquals(4, end.cursor)
        assertNull(MentionSpan.insert("none", 0, "x"))
    }
}
