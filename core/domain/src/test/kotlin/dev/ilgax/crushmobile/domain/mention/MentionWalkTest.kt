package dev.ilgax.crushmobile.domain.mention

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The ignore rules and the listing against what Crush v1.0.0's `fsext.ListDirectory` printed for the same trees (negation, `**`,
 * directory-only and anchored patterns, nested and `.crushignore` files, the global files, depth). `find` is simulated here;
 * [dev.ilgax.crushmobile.domain.connection.MentionSshE2ETest] runs the real script on the same data.
 */
class MentionWalkTest {
    /** A tree the way `find -L . -mindepth 1` reports it: depth first, never entering a fast-ignored directory. */
    private fun find(files: Map<String, String>, dirs: List<String>, depth: Int): List<ListedEntry> {
        val dirSet = sortedSetOf<String>()
        for (d in dirs) { var cur = ""; for (p in d.split("/")) { cur = if (cur.isEmpty()) p else "$cur/$p"; dirSet += cur } }
        for (f in files.keys) { var cur = ""; for (p in f.split("/").dropLast(1)) { cur = if (cur.isEmpty()) p else "$cur/$p"; dirSet += cur } }
        val out = ArrayList<ListedEntry>()
        fun walk(dir: String, level: Int) {
            if (depth > 0 && level > depth) return
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            val kids = (dirSet.filter { it.startsWith(prefix) && !it.removePrefix(prefix).contains('/') }.map { it to true } +
                files.keys.filter { it.startsWith(prefix) && !it.removePrefix(prefix).contains('/') }.map { it to false }).sortedBy { it.first }
            for ((path, isDir) in kids) {
                if (isDir && path.substringAfterLast('/') in MentionIgnore.FAST_IGNORE_DIRS) continue
                out += ListedEntry(path, isDir)
                if (isDir) walk(path, level + 1)
            }
        }
        walk("", 1)
        return out
    }

    private fun ignoreFiles(files: Map<String, String>, entries: List<ListedEntry>): Map<String, DirIgnoreFiles> {
        val listed = entries.map { it.path }.toSet()
        val byDir = HashMap<String, Pair<List<String>?, List<String>?>>()
        for ((path, content) in files) {
            val name = path.substringAfterLast('/')
            if ((name != ".gitignore" && name != ".crushignore") || path !in listed) continue
            val dir = path.substringBeforeLast('/', "")
            val cur = byDir[dir] ?: (null to null)
            val lines = content.split("\n")
            byDir[dir] = if (name == ".gitignore") lines to cur.second else cur.first to lines
        }
        return byDir.mapValues { DirIgnoreFiles(it.value.first, it.value.second) }
    }

    @Test
    fun `lists the same files as Crush does`() {
        val groups = Golden.load("walk") as JsonArray
        var checked = 0
        for (g in groups.map { it.jsonObject }) {
            val home = g["homeFiles"]!!.jsonObject
            fun global(key: String) = g[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.let { home[it]!!.jsonPrimitive.content.split("\n") }
            val gitGlobal = global("gitGlobalFile")
            val crushGlobal = global("crushGlobalFile")
            for (sc in g["scenarios"]!!.jsonArray.map { it.jsonObject }) {
                if (sc["symlinks"]!!.jsonObject.isNotEmpty()) continue // only a real find follows links; the SSH test does
                val files = sc["files"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
                val dirs = sc["dirs"]!!.jsonArray.map { it.jsonPrimitive.content }
                val entries = find(files, dirs, sc["depth"]!!.jsonPrimitive.int)
                val collector = MentionListing.Collector(MentionIgnore(gitGlobal, crushGlobal, ignoreFiles(files, entries)), 0)
                entries.forEach(collector::add)
                val want = sc["expect"]!!.jsonArray.map { it.jsonPrimitive.content }
                assertEquals(want, collector.result(), "${g["name"]!!.jsonPrimitive.content} / ${sc["name"]!!.jsonPrimitive.content}")
                checked++
            }
        }
        assertTrue(checked >= 40, "checked $checked scenarios")
    }

    @Test
    fun `stops at the limit and sorts what it kept`() {
        val ignore = MentionIgnore(null, null, emptyMap())
        val c = MentionListing.Collector(ignore, 3)
        for ((p, d) in listOf("z" to false, "m" to true, "a" to false, "b" to false)) { if (!c.full) c.add(ListedEntry(p, d)) }
        assertTrue(c.full)
        assertEquals(listOf("a", "m", "z"), c.result())
    }

    @Test
    fun `sorts a directory with its slash before the slash is dropped`() {
        // "a/" sorts after "a-b" and "a.txt" ('/' is above '-' and '.'), as the TUI's sort of the raw walk does.
        val c = MentionListing.Collector(MentionIgnore(null, null, emptyMap()), 0)
        c.add(ListedEntry("a", true)); c.add(ListedEntry("a.txt", false)); c.add(ListedEntry("a-b", false)); c.add(ListedEntry("a/x", false))
        assertEquals(listOf("a-b", "a.txt", "a", "a/x"), c.result())
    }

    @Test
    fun `sorts by code point like Go strings`() {
        // U+FF5E (BMP, above the surrogates) against U+1F600 (supplementary): Go orders by UTF-8, so the BMP one is first.
        assertTrue(MentionListing.CodePointOrder.compare("～", "😀") < 0)
        assertTrue("～" > "😀", "UTF-16 order differs, which is why the comparator exists")
    }

    @Test
    fun `an ignored directory hides everything below it`() {
        val ignore = MentionIgnore(null, null, mapOf("" to DirIgnoreFiles(listOf("gen/", "!gen/keep"), null)))
        val c = MentionListing.Collector(ignore, 0)
        listOf("gen" to true, "gen/keep" to false, "src" to true, "src/gen" to true, "src/gen/x" to false, "src/a" to false).forEach { c.add(ListedEntry(it.first, it.second)) }
        assertEquals(listOf("src", "src/a"), c.result())
    }
}
