package dev.ilgax.crushmobile.domain.chat

/** One row of a rendered diff. */
public data class DiffLine(
    val kind: Kind,
    val text: String,
    val oldNo: Int? = null,
    val newNo: Int? = null,
) {
    public enum class Kind { Context, Added, Removed, Hunk }
}

/** A diff ready to render, with its +/- counts. */
public data class Diff(val lines: List<DiffLine>, val additions: Int, val removals: Int) {
    val isEmpty: Boolean get() = additions == 0 && removals == 0
}

/** Small line-based diff for the edit cards (not a general-purpose diff tool). */
public object DiffEngine {
    private const val MAX_CELLS = 4_000_000L

    /** Line diff of [old] -> [new] with [context] unchanged lines around each change. */
    public fun diff(old: String, new: String, context: Int = 3): Diff {
        val a = lines(old)
        val b = lines(new)
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val ma = a.subList(start, endA)
        val mb = b.subList(start, endB)
        val ops = ArrayList<Op>(a.size + b.size)
        for (i in 0 until start) ops += Op(DiffLine.Kind.Context, a[i], i + 1, i + 1)
        lcsOps(ma, mb, start, ops)
        for (k in 0 until a.size - endA) ops += Op(DiffLine.Kind.Context, a[endA + k], endA + k + 1, endB + k + 1)
        return collapse(ops, context)
    }

    /** Parses a unified diff (`@@`, `+`, `-`, ` ` lines; `---`/`+++` headers are skipped). */
    public fun parseUnified(text: String): Diff {
        val out = ArrayList<DiffLine>()
        var add = 0
        var rem = 0
        var o = 0
        var n = 0
        val hunk = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")
        for (raw in text.lines()) {
            val m = hunk.find(raw)
            when {
                m != null -> {
                    o = m.groupValues[1].toInt(); n = m.groupValues[2].toInt()
                    out += DiffLine(DiffLine.Kind.Hunk, raw)
                }
                raw.startsWith("+++") || raw.startsWith("---") || raw.startsWith("diff ") || raw.startsWith("index ") -> {}
                raw.startsWith("+") -> { out += DiffLine(DiffLine.Kind.Added, raw.substring(1), null, n++); add++ }
                raw.startsWith("-") -> { out += DiffLine(DiffLine.Kind.Removed, raw.substring(1), o++, null); rem++ }
                raw.startsWith(" ") -> { out += DiffLine(DiffLine.Kind.Context, raw.substring(1), o++, n++) }
            }
        }
        return Diff(out, add, rem)
    }

    private class Op(val kind: DiffLine.Kind, val text: String, val oldNo: Int?, val newNo: Int?)

    private fun lines(s: String): List<String> = if (s.isEmpty()) emptyList() else s.removeSuffix("\n").split("\n")

    private fun lcsOps(a: List<String>, b: List<String>, offset: Int, out: MutableList<Op>) {
        if (a.isEmpty() && b.isEmpty()) return
        if (a.size.toLong() * b.size > MAX_CELLS) { // too big for the table: show it as one replaced block
            a.forEachIndexed { i, s -> out += Op(DiffLine.Kind.Removed, s, offset + i + 1, null) }
            b.forEachIndexed { i, s -> out += Op(DiffLine.Kind.Added, s, null, offset + i + 1) }
            return
        }
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.size - 1 downTo 0) for (j in b.size - 1 downTo 0) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            when {
                i < a.size && j < b.size && a[i] == b[j] -> { out += Op(DiffLine.Kind.Context, a[i], offset + i + 1, offset + j + 1); i++; j++ }
                i < a.size && (j == b.size || dp[i + 1][j] >= dp[i][j + 1]) -> { out += Op(DiffLine.Kind.Removed, a[i], offset + i + 1, null); i++ }
                else -> { out += Op(DiffLine.Kind.Added, b[j], null, offset + j + 1); j++ }
            }
        }
    }

    private fun collapse(ops: List<Op>, context: Int): Diff {
        val keep = BooleanArray(ops.size)
        ops.forEachIndexed { i, op ->
            if (op.kind != DiffLine.Kind.Context) for (k in maxOf(0, i - context)..minOf(ops.size - 1, i + context)) keep[k] = true
        }
        val out = ArrayList<DiffLine>()
        var gap = false
        var add = 0
        var rem = 0
        ops.forEachIndexed { i, op ->
            if (!keep[i]) { gap = out.isNotEmpty(); return@forEachIndexed }
            if (gap) { out += DiffLine(DiffLine.Kind.Hunk, "..."); gap = false }
            when (op.kind) {
                DiffLine.Kind.Added -> add++
                DiffLine.Kind.Removed -> rem++
                else -> {}
            }
            out += DiffLine(op.kind, op.text, op.oldNo, op.newNo)
        }
        return Diff(out, add, rem)
    }
}
