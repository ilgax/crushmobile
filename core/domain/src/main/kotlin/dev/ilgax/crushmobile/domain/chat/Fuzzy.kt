package dev.ilgax.crushmobile.domain.chat

/**
 * The fuzzy filter behind Crush's pickers (`list.FilterableList`, a fuzzy match on each item's filter text): the query's
 * characters must appear in the text in order, case-insensitively. Better matches come first (consecutive runs, a match
 * at the start or after a separator, a shorter text); equal scores keep their order. An empty query keeps everything.
 */
public object Fuzzy {
    /** The score of [query] against [text], or null when it does not match. */
    public fun score(query: String, text: String): Int? {
        if (query.isEmpty()) return 0
        val q = query.lowercase()
        val t = text.lowercase()
        var ti = 0
        var score = 0
        var run = 0
        var prev = -2
        for (c in q) {
            val at = t.indexOf(c, ti)
            if (at < 0) return null
            run = if (at == prev + 1) run + 1 else 0
            score += 1 + run * 5
            if (at == 0 || !t[at - 1].isLetterOrDigit()) score += 10
            score -= (at - ti).coerceAtMost(8)
            prev = at
            ti = at + 1
        }
        return score * 4 - t.length.coerceAtMost(40) / 8
    }

    public fun <T> filter(items: List<T>, query: String, text: (T) -> String): List<T> {
        val q = query.trim()
        if (q.isEmpty()) return items
        return items.mapIndexedNotNull { i, item -> score(q, text(item))?.let { Triple(it, i, item) } }
            .sortedWith(compareByDescending<Triple<Int, Int, T>> { it.first }.thenBy { it.second })
            .map { it.third }
    }
}
