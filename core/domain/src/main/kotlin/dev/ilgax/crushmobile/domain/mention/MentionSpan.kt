package dev.ilgax.crushmobile.domain.mention

/** The text and cursor of the message box, without the UI type. */
public class BoxText(public val text: String, public val cursor: Int)

/**
 * The `@` file mention as the TUI's message box does it (`ui.go`: the `@` trigger, `completionsSpan`,
 * `syncCompletionsToCursor`, `insertCompletionText`), on a text and a cursor. Pure, so it is unit-tested.
 */
public object MentionSpan {
    /** What the open popup should do after an edit or a cursor move. */
    public sealed interface Sync {
        /** The cursor left the `@word`, or the `@` is gone. */
        public data object Close : Sync

        /** Still inside the word: filter by [query] (the text after the `@`). */
        public data class Query(val query: String) : Sync
    }

    /**
     * The index of the `@` that [new] has typed over [old], or null. The TUI opens the popup for the `@` key at offset 0 or
     * after whitespace (space, tab, newline, carriage return); here that is one `@` inserted at the cursor, nothing else changed.
     */
    public fun typedAt(old: BoxText, new: BoxText): Int? {
        val at = new.cursor - 1
        if (at < 0 || at >= new.text.length || new.text[at] != '@') return null
        if (new.text.length != old.text.length + 1) return null
        if (new.text.removeRange(at, at + 1) != old.text) return null
        return if (at == 0 || isWhitespace(new.text[at - 1])) at else null
    }

    /** `isWhitespace`: the four ASCII whitespace bytes the TUI checks before the `@`. */
    private fun isWhitespace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r'

    /** `completionsSpan`: the `@word` that opened the popup, from its `@` to the next whitespace; null once the `@` is gone. */
    public fun span(text: String, start: Int): IntRange? {
        if (start < 0 || start >= text.length || text[start] != '@') return null
        var end = text.length
        for (i in start until text.length) if (goIsSpace(text[i])) { end = i; break }
        return start until end
    }

    /** `syncCompletionsToCursor`. */
    public fun sync(box: BoxText, start: Int): Sync {
        val s = span(box.text, start) ?: return Sync.Close
        val end = s.last + 1
        if (box.cursor <= start || box.cursor > end) return Sync.Close
        return Sync.Query(box.text.substring(start + 1, end))
    }

    /**
     * `insertCompletionText`: replaces the `@word` with [insert] and a space (not doubled when one follows), the cursor after it.
     * Null when the `@word` is gone.
     */
    public fun insert(text: String, start: Int, insert: String): BoxText? {
        val s = span(text, start) ?: return null
        var rest = text.substring(s.last + 1)
        if (!rest.startsWith(" ")) rest = " $rest"
        return BoxText(text.substring(0, start) + insert + rest, start + insert.length + 1)
    }
}
