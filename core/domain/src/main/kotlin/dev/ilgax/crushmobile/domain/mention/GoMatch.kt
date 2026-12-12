package dev.ilgax.crushmobile.domain.mention

/** A rune and the bytes it took, as Go's `utf8.DecodeRune`: an invalid encoding is U+FFFD of width 1. */
internal class Rune(val value: Int, val size: Int) {
    companion object { const val ERROR = 0xFFFD }
}

/** Go's `utf8.DecodeRuneInString` on bytes (the Crush libraries work on bytes, so the ports do too). */
internal fun decodeRune(b: ByteArray, at: Int): Rune {
    val n = b.size - at
    if (n <= 0) return Rune(Rune.ERROR, 0)
    val b0 = b[at].toInt() and 0xFF
    if (b0 < 0x80) return Rune(b0, 1)
    fun cont(i: Int, lo: Int = 0x80, hi: Int = 0xBF): Int? {
        if (i >= n) return null
        val c = b[at + i].toInt() and 0xFF
        return if (c in lo..hi) c and 0x3F else null
    }
    val bad = Rune(Rune.ERROR, 1)
    return when (b0) {
        in 0xC2..0xDF -> { val c1 = cont(1) ?: return bad; Rune(((b0 and 0x1F) shl 6) or c1, 2) }
        in 0xE0..0xEF -> {
            val lo = if (b0 == 0xE0) 0xA0 else 0x80
            val hi = if (b0 == 0xED) 0x9F else 0xBF
            val c1 = cont(1, lo, hi) ?: return bad
            val c2 = cont(2) ?: return bad
            Rune(((b0 and 0x0F) shl 12) or (c1 shl 6) or c2, 3)
        }
        in 0xF0..0xF4 -> {
            val lo = if (b0 == 0xF0) 0x90 else 0x80
            val hi = if (b0 == 0xF4) 0x8F else 0xBF
            val c1 = cont(1, lo, hi) ?: return bad
            val c2 = cont(2) ?: return bad
            val c3 = cont(3) ?: return bad
            Rune(((b0 and 0x07) shl 18) or (c1 shl 12) or (c2 shl 6) or c3, 4)
        }
        else -> bad
    }
}

/**
 * Port of Go's `path/filepath.Match` on Unix (the shell file name pattern the gitignore library matches names with):
 * `*`, `?`, `[a-z]`, `[^a-z]` and `\` escapes; `*` and `?` never match `/`. The result is null for Go's `ErrBadPattern`.
 */
internal object GoMatch {
    private const val SEP = '/'.code
    private const val STAR = '*'.code
    private const val BACKSLASH = '\\'.code
    private const val LBRACKET = '['.code
    private const val RBRACKET = ']'.code
    private const val DASH = '-'.code
    private const val CARET = '^'.code
    private const val QUESTION = '?'.code

    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF
    private fun ByteArray.drop1() = copyOfRange(1, size)

    fun match(pattern: String, name: String): Boolean? = match(pattern.toByteArray(), name.toByteArray())

    fun match(pattern: ByteArray, name: ByteArray): Boolean? {
        var pat = pattern
        var nm = name
        outer@ while (pat.isNotEmpty()) {
            val scan = scanChunk(pat)
            pat = scan.rest
            if (scan.star && scan.chunk.isEmpty()) return nm.none { it.toInt() == SEP }
            val r = matchChunk(scan.chunk, nm)
            if (r.ok && (r.rest.isEmpty() || pat.isNotEmpty())) { nm = r.rest; continue }
            if (r.err) return null
            if (scan.star) {
                var i = 0
                while (i < nm.size && nm.u(i) != SEP) {
                    val t = matchChunk(scan.chunk, nm.copyOfRange(i + 1, nm.size))
                    if (t.ok) {
                        if (pat.isEmpty() && t.rest.isNotEmpty()) { i++; continue }
                        nm = t.rest
                        continue@outer
                    }
                    if (t.err) return null
                    i++
                }
            }
            return false
        }
        return nm.isEmpty()
    }

    private class Scan(val star: Boolean, val chunk: ByteArray, val rest: ByteArray)

    private fun scanChunk(patternIn: ByteArray): Scan {
        var start = 0
        var star = false
        while (start < patternIn.size && patternIn.u(start) == STAR) { start++; star = true }
        val pattern = patternIn.copyOfRange(start, patternIn.size)
        var inrange = false
        var i = 0
        scan@ while (i < pattern.size) {
            when (pattern.u(i)) {
                BACKSLASH -> if (i + 1 < pattern.size) i++
                LBRACKET -> inrange = true
                RBRACKET -> inrange = false
                STAR -> if (!inrange) break@scan
            }
            i++
        }
        return Scan(star, pattern.copyOfRange(0, i), pattern.copyOfRange(i, pattern.size))
    }

    private class Chunk(val rest: ByteArray, val ok: Boolean, val err: Boolean)

    private fun matchChunk(chunkIn: ByteArray, sIn: ByteArray): Chunk {
        var chunk = chunkIn
        var s = sIn
        var failed = false
        while (chunk.isNotEmpty()) {
            if (!failed && s.isEmpty()) failed = true
            when (chunk.u(0)) {
                LBRACKET -> {
                    var r = 0
                    if (!failed) {
                        val d = decodeRune(s, 0)
                        r = d.value
                        s = s.copyOfRange(d.size, s.size)
                    }
                    chunk = chunk.drop1()
                    var negated = false
                    if (chunk.isNotEmpty() && chunk.u(0) == CARET) { negated = true; chunk = chunk.drop1() }
                    var matched = false
                    var nrange = 0
                    while (true) {
                        if (chunk.isNotEmpty() && chunk.u(0) == RBRACKET && nrange > 0) { chunk = chunk.drop1(); break }
                        val lo = getEsc(chunk) ?: return BAD
                        chunk = lo.rest
                        var hi = lo.rune
                        if (chunk.u(0) == DASH) {
                            val h = getEsc(chunk.drop1()) ?: return BAD
                            hi = h.rune
                            chunk = h.rest
                        }
                        if (lo.rune <= r && r <= hi) matched = true
                        nrange++
                    }
                    if (matched == negated) failed = true
                }
                QUESTION -> {
                    if (!failed) {
                        if (s.u(0) == SEP) failed = true
                        s = s.copyOfRange(decodeRune(s, 0).size, s.size)
                    }
                    chunk = chunk.drop1()
                }
                else -> {
                    if (chunk.u(0) == BACKSLASH) {
                        chunk = chunk.drop1()
                        if (chunk.isEmpty()) return BAD
                    }
                    if (!failed) {
                        if (chunk.u(0) != s.u(0)) failed = true
                        s = s.drop1()
                    }
                    chunk = chunk.drop1()
                }
            }
        }
        return if (failed) NO else Chunk(s, ok = true, err = false)
    }

    private val BAD = Chunk(ByteArray(0), ok = false, err = true)
    private val NO = Chunk(ByteArray(0), ok = false, err = false)

    private class Esc(val rune: Int, val rest: ByteArray)

    /** A possibly escaped character of a character class; null for `ErrBadPattern`. */
    private fun getEsc(chunk: ByteArray): Esc? {
        if (chunk.isEmpty() || chunk.u(0) == DASH || chunk.u(0) == RBRACKET) return null
        var c = chunk
        if (c.u(0) == BACKSLASH) {
            c = c.drop1()
            if (c.isEmpty()) return null
        }
        val d = decodeRune(c, 0)
        if (d.value == Rune.ERROR && d.size == 1) return null
        val rest = c.copyOfRange(d.size, c.size)
        if (rest.isEmpty()) return null
        return Esc(d.value, rest)
    }
}
