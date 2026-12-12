package dev.ilgax.crushmobile.domain.mention

/** The outcome of one pattern (go-git `gitignore.MatchResult`). */
internal enum class IgnoreMatch { NoMatch, Exclude, Include }

/**
 * Port of go-git's `plumbing/format/gitignore` (v5.19.3): one pattern, with the path components of the directory its file
 * lives in as [domain]. The semantics are go-git's, not git's: a pattern without `/` matches any path component, a pattern with
 * one is matched from the start of the path, `**` is only understood as a whole component, and a leading `\ ` keeps trailing space.
 */
internal class GitIgnorePattern private constructor(
    private val domain: List<String>,
    private val pattern: List<String>,
    private val inclusion: Boolean,
    private val dirOnly: Boolean,
    private val isGlob: Boolean,
) {
    fun match(path: List<String>, isDir: Boolean): IgnoreMatch {
        if (path.size <= domain.size) return IgnoreMatch.NoMatch
        for ((i, e) in domain.withIndex()) if (path[i] != e) return IgnoreMatch.NoMatch
        val rest = path.subList(domain.size, path.size)
        if (isGlob && !globMatch(rest, isDir)) return IgnoreMatch.NoMatch
        if (!isGlob && !simpleNameMatch(rest, isDir)) return IgnoreMatch.NoMatch
        return if (inclusion) IgnoreMatch.Include else IgnoreMatch.Exclude
    }

    private fun simpleNameMatch(path: List<String>, isDir: Boolean): Boolean {
        for ((i, name) in path.withIndex()) {
            val m = GoMatch.match(pattern[0], name) ?: return false
            if (!m) continue
            if (dirOnly && !isDir && i == path.size - 1) return false
            return true
        }
        return false
    }

    private fun globMatch(pathIn: List<String>, isDir: Boolean): Boolean {
        var path = pathIn
        var matched = false
        var canTraverse = false
        for ((i, p) in pattern.withIndex()) {
            if (p.isEmpty()) { canTraverse = false; continue }
            if (p == "**") {
                if (i == pattern.size - 1) break
                canTraverse = true
                continue
            }
            if (p.contains("**")) return false
            if (path.isEmpty()) return false
            if (canTraverse) {
                canTraverse = false
                while (path.isNotEmpty()) {
                    val e = path[0]
                    path = path.subList(1, path.size)
                    val m = GoMatch.match(p, e) ?: return false
                    if (m) { matched = true; break }
                    else if (path.isEmpty()) matched = false
                }
            } else {
                if (GoMatch.match(p, path[0]) != true) return false
                matched = true
                path = path.subList(1, path.size)
            }
        }
        if (matched && dirOnly && !isDir && path.isEmpty()) matched = false
        return matched
    }

    companion object {
        /** `gitignore.ParsePattern`. */
        fun parse(line: String, domain: List<String>): GitIgnorePattern {
            var p = line
            var inclusion = false
            if (p.startsWith("!")) { inclusion = true; p = p.substring(1) }
            if (!p.endsWith("\\ ")) p = p.trimEnd(' ')
            var dirOnly = false
            if (p.endsWith("/")) { dirOnly = true; p = p.substring(0, p.length - 1) }
            val isGlob = p.contains('/')
            return GitIgnorePattern(domain.toList(), p.split("/"), inclusion, dirOnly, isGlob)
        }

        /** Crush's `parsePatterns`: trims each line and drops blank lines and `#` comments. */
        fun parseLines(lines: List<String>, domain: List<String>): List<GitIgnorePattern> =
            lines.map { goTrimSpace(it) }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { parse(it, domain) }
    }
}

/** `gitignore.NewMatcher`: the last pattern that matches decides. */
internal class GitIgnoreMatcher(private val patterns: List<GitIgnorePattern>) {
    fun match(path: List<String>, isDir: Boolean): Boolean {
        for (i in patterns.indices.reversed()) {
            val m = patterns[i].match(path, isDir)
            if (m != IgnoreMatch.NoMatch) return m == IgnoreMatch.Exclude
        }
        return false
    }
}

/** Go's `unicode.IsSpace`. */
internal fun goIsSpace(c: Char): Boolean = when (c) {
    '\t', '\n', '\u000B', '\u000C', '\r', ' ', '\u0085', ' ', ' ', ' ', ' ', ' ', ' ', '　' -> true
    else -> c in ' '..' '
}

/** Go's `strings.TrimSpace`. */
internal fun goTrimSpace(s: String): String {
    var a = 0
    var b = s.length
    while (a < b && goIsSpace(s[a])) a++
    while (b > a && goIsSpace(s[b - 1])) b--
    return s.substring(a, b)
}
