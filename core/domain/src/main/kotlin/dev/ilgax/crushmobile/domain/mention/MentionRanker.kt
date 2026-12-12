package dev.ilgax.crushmobile.domain.mention

/**
 * Port of `github.com/sahilm/fuzzy` v0.1.3 `FindFrom`, the matcher behind Crush's file completions. It works on UTF-8 bytes like
 * the Go original: the leading-character penalty and the length penalty count bytes, not characters.
 */
internal object GoFuzzy {
    class Match(val index: Int, val score: Int)

    private const val FIRST_CHAR_BONUS = 10
    private const val FOLLOWING_SEPARATOR_BONUS = 20
    private const val CAMEL_CASE_BONUS = 20
    private const val ADJACENT_BONUS = 5
    private const val LEADING_PENALTY = -5
    private const val MAX_LEADING_PENALTY = -15
    private const val SEPARATORS = "/-_ .\\"

    /** The items that match [pattern], best first; equal scores keep their order (`sort.Stable`). Empty pattern: nothing. */
    fun find(pattern: String, data: List<String>): List<Match> {
        if (pattern.isEmpty()) return emptyList()
        val runes = pattern.codePoints().toArray()
        val matches = ArrayList<Match>()
        for ((index, str) in data.withIndex()) {
            val all = str.toByteArray()
            val nul = all.indexOf(0)
            val s = if (nul >= 0) all.copyOfRange(0, nul) else all
            score(runes, s, index)?.let { matches += it }
        }
        return matches.sortedByDescending { it.score }
    }

    private fun score(runes: IntArray, s: ByteArray, index: Int): Match? {
        var total = 0
        var matchedCount = 0
        var lastMatch = -1
        var patternIndex = 0
        var bestScore = -1
        var matchedIndex = -1
        var currAdjacent = 0
        var last = 0
        var lastIndex = 0
        var next = decodeRune(s, 0)
        var j = 0
        while (j < s.size) {
            val candidate = next.value
            val candidateSize = next.size
            if (patternIndex < runes.size && equalFold(candidate, runes[patternIndex])) {
                var score = 0
                if (j == 0) score += FIRST_CHAR_BONUS
                if (Character.isLowerCase(last) && Character.isUpperCase(candidate)) score += CAMEL_CASE_BONUS
                if (j != 0 && SEPARATORS.indexOf(last.toChar()) >= 0 && last < 0x10000) score += FOLLOWING_SEPARATOR_BONUS
                if (matchedCount > 0) {
                    val bonus = if (lastMatch == lastIndex) currAdjacent * 2 + ADJACENT_BONUS else 0
                    score += bonus
                    currAdjacent += bonus
                }
                if (score > bestScore) { bestScore = score; matchedIndex = j }
            }
            val nextp = if (patternIndex < runes.size - 1) runes[patternIndex + 1] else 0
            next = if (j + candidateSize < s.size) decodeRune(s, j + candidateSize) else Rune(0, 0)
            if (equalFold(nextp, next.value) || next.value == 0) {
                if (matchedIndex > -1) {
                    if (matchedCount == 0) bestScore += maxOf(matchedIndex * LEADING_PENALTY, MAX_LEADING_PENALTY)
                    total += bestScore
                    lastMatch = matchedIndex
                    matchedCount++
                    bestScore = -1
                    patternIndex++
                    matchedIndex = -1
                }
            }
            lastIndex = j
            last = candidate
            j += candidateSize
        }
        total += matchedCount - s.size
        return if (matchedCount == runes.size) Match(index, total) else null
    }

    /** `strings.EqualFold` for two runes (simple case folding). */
    private fun equalFold(a: Int, b: Int): Boolean =
        a == b || Character.toLowerCase(a) == Character.toLowerCase(b) || Character.toUpperCase(a) == Character.toUpperCase(b)
}

/**
 * The order of the `@` file list (`ui/completions`): fuzzy matches on the displayed path, then a stable sort into tiers:
 * the exact file name or its stem, a name that starts with the query, a path segment equal to the query, the rest. All
 * case-insensitive; inside a tier the fuzzy order stays.
 */
public object MentionRanker {
    private const val EXACT_NAME = 0
    private const val PREFIX_NAME = 1
    private const val PATH_SEGMENT = 2
    private const val FALLBACK = 3

    /** [paths] when [query] is empty, else the matching ones in rank order. */
    public fun rank(paths: List<String>, query: String): List<String> {
        if (query.isEmpty()) return paths
        val queryLower = goTrimSpace(query).lowercase()
        return GoFuzzy.find(query, paths).map { paths[it.index] to tier(paths[it.index], queryLower) }
            .sortedBy { it.second }.map { it.first }
    }

    internal fun tier(path: String, queryLower: String): Int {
        if (queryLower.isEmpty()) return FALLBACK
        val pathLower = path.lowercase()
        val baseLower = base(pathLower.replace('\\', '/'))
        val stemLower = baseLower.removeSuffix(ext(baseLower))
        return when {
            baseLower == queryLower || stemLower == queryLower -> EXACT_NAME
            baseLower.startsWith(queryLower) -> PREFIX_NAME
            hasPathSegment(pathLower, queryLower) -> PATH_SEGMENT
            else -> FALLBACK
        }
    }

    /** `filepath.Base`. */
    private fun base(p: String): String {
        if (p.isEmpty()) return "."
        val t = p.trimEnd('/')
        if (t.isEmpty()) return "/"
        return t.substringAfterLast('/')
    }

    /** `filepath.Ext`: from the last dot of the last element. */
    private fun ext(p: String): String {
        for (i in p.indices.reversed()) {
            if (p[i] == '/') break
            if (p[i] == '.') return p.substring(i)
        }
        return ""
    }

    private fun hasPathSegment(pathLower: String, queryLower: String): Boolean {
        if (queryLower.isEmpty()) return false
        return pathLower.split('/', '\\').any { it == queryLower }
    }
}
