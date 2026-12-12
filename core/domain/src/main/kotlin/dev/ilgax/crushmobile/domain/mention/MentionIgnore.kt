package dev.ilgax.crushmobile.domain.mention

/** The ignore files of one directory of the walk: `.gitignore` then `.crushignore`, each as its lines (null when absent). */
internal class DirIgnoreFiles(val gitignore: List<String>?, val crushignore: List<String>?)

/**
 * The ignore rules of Crush's directory lister (`internal/fsext/ls.go`, v1.0.0): a fixed set of directory names that are never
 * entered, then the common patterns, git's global excludes file, `~/.config/crush/ignore` and every `.gitignore` and `.crushignore`
 * from the root down to the entry's directory, the nearest one deciding. Paths are relative to the root, `/`-separated.
 */
internal class MentionIgnore(
    gitGlobal: List<String>?,
    crushGlobal: List<String>?,
    /** The ignore files found in the tree, by directory (`""` is the root, `a/b` below it). */
    private val dirFiles: Map<String, DirIgnoreFiles>,
) {
    private val globalPatterns: List<GitIgnorePattern> =
        COMMON_PATTERNS + parse(gitGlobal, emptyList()) + parse(crushGlobal, emptyList())

    private val dirPatterns = HashMap<String, List<GitIgnorePattern>>()
    private val matchers = HashMap<String, GitIgnoreMatcher>()

    private fun parse(lines: List<String>?, domain: List<String>) = lines?.let { GitIgnorePattern.parseLines(it, domain) }.orEmpty()

    private fun patternsOf(dir: String): List<GitIgnorePattern> = dirPatterns.getOrPut(dir) {
        val files = dirFiles[dir] ?: return@getOrPut emptyList()
        val domain = components(dir)
        parse(files.gitignore, domain) + parse(files.crushignore, domain)
    }

    /** `getCombinedMatcher`: the patterns from the root down to [dir]. */
    private fun matcherOf(dir: String): GitIgnoreMatcher = matchers.getOrPut(dir) {
        val all = ArrayList(globalPatterns)
        all += patternsOf("")
        var cur = ""
        for (part in components(dir)) {
            cur = if (cur.isEmpty()) part else "$cur/$part"
            all += patternsOf(cur)
        }
        GitIgnoreMatcher(all)
    }

    /** `shouldIgnore` for the entry [path] (relative to the root, never the root itself). */
    fun shouldIgnore(path: String, isDir: Boolean): Boolean {
        val parts = components(path)
        if (parts.isEmpty()) return false
        if (isDir && parts.last() in FAST_IGNORE_DIRS) return true
        val parent = path.substringBeforeLast('/', "")
        return matcherOf(parent).match(parts, isDir)
    }

    companion object {
        /** `fastIgnoreDirs`: directory names that are never entered. */
        val FAST_IGNORE_DIRS: Set<String> = setOf(
            ".git", ".svn", ".hg", ".bzr", ".vscode", ".idea", "node_modules", "__pycache__", ".pytest_cache", ".cache", ".tmp",
            ".Trash", ".Spotlight-V100", ".fseventsd", ".crush", "OrbStack", ".local", ".share",
        )

        /** `commonIgnorePatterns`, in the order of the source. */
        val COMMON_LINES: List<String> = listOf(
            "*.swp", "*.swo", "*~", ".DS_Store", "Thumbs.db",
            "target", "build", "dist", "out", "bin", "obj", "*.o", "*.so", "*.dylib", "*.dll", "*.exe",
            "*.log", "*.tmp", "*.temp",
            "*.pyc", "*.pyo", "vendor", "Cargo.lock", "package-lock.json", "yarn.lock", "pnpm-lock.yaml",
        )

        private val COMMON_PATTERNS: List<GitIgnorePattern> = GitIgnorePattern.parseLines(COMMON_LINES, emptyList())

        /** `pathToComponents`. */
        fun components(path: String): List<String> = if (path.isEmpty() || path == ".") emptyList() else path.split("/")
    }
}

/** One entry the remote `find` reported: a path relative to the workspace (`a/b`) and whether it is a directory. */
internal class ListedEntry(val path: String, val isDir: Boolean)

/** What `ListDirectory(".", nil, depth, limit)` and the completions' `loadFiles` do with the walk, applied to the entries of `find`. */
internal object MentionListing {
    /** Keeps what is not ignored, never enters an ignored directory, and is [full] at [limit] entries (0 = no limit). Feed it in walk order. */
    class Collector(private val ignore: MentionIgnore, private val limit: Int) {
        private val found = ArrayList<ListedEntry>()
        private var skip: String? = null

        /** True when the limit is reached: the walk can stop. */
        val full: Boolean get() = limit > 0 && found.size >= limit

        fun add(e: ListedEntry) {
            skip?.let { if (e.path.startsWith("$it/")) return }
            if (ignore.shouldIgnore(e.path, e.isDir)) {
                if (e.isDir) skip = e.path
                return
            }
            found += e
        }

        /** `slices.Sort` of the walk's paths (a directory ends in `/` while sorting), then `ToSlash(Clean(...))`: no slash left. */
        fun result(): List<String> =
            found.map { if (it.isDir) it.path + "/" else it.path }.sortedWith(CodePointOrder).map { it.trimEnd('/') }
    }

    /** Go's string order: by UTF-8 bytes, which is by code point. */
    object CodePointOrder : Comparator<String> {
        override fun compare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val x = a.codePointAt(i)
                val y = b.codePointAt(j)
                if (x != y) return x.compareTo(y)
                i += Character.charCount(x)
                j += Character.charCount(y)
            }
            return (a.length - i).compareTo(b.length - j)
        }
    }
}
