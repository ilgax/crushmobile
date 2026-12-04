package dev.ilgax.crushmobile.domain.profile

/** Short names for folder rows in the drawer (D47): the last path segment, with just enough parent to tell equal names apart. */
public object FolderLabels {
    /** One label per distinct path of [paths]. */
    public fun of(paths: List<String>): Map<String, String> {
        val segs = paths.distinct().associateWith { p -> p.trim().trimEnd('/').split('/').filter { it.isNotEmpty() } }
        fun label(p: String, depth: Int): String {
            val s = segs.getValue(p)
            if (s.isEmpty()) return "/"
            return s.takeLast(depth.coerceAtMost(s.size)).joinToString("/")
        }
        val depth = segs.keys.associateWith { 1 }.toMutableMap()
        while (true) {
            val clash = segs.keys.groupBy { label(it, depth.getValue(it)) }.values
                .filter { g -> g.size > 1 && g.any { depth.getValue(it) < segs.getValue(it).size } }
            if (clash.isEmpty()) break
            clash.flatten().forEach { if (depth.getValue(it) < segs.getValue(it).size) depth[it] = depth.getValue(it) + 1 }
        }
        return segs.keys.associateWith { label(it, depth.getValue(it)) }
    }
}
