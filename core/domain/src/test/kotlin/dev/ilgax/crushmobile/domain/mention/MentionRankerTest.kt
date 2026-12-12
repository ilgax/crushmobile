package dev.ilgax.crushmobile.domain.mention

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MentionRankerTest {
    private val golden = Golden.load("fuzzy").jsonObject
    private val paths = golden["paths"]!!.jsonArray.map { it.jsonPrimitive.content }
    private val results = golden["results"]!!.jsonArray.map { it.jsonObject }

    @Test
    fun `fuzzy scores and order are sahilm fuzzy's`() {
        assertTrue(results.size > 70)
        for (r in results) {
            val q = r["query"]!!.jsonPrimitive.content
            val want = r["fuzzy"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content to it.jsonObject["score"]!!.jsonPrimitive.int }
            val got = GoFuzzy.find(q, paths).map { paths[it.index] to it.score }
            assertEquals(want, got, "query \"$q\"")
        }
    }

    @Test
    fun `the tiers keep the fuzzy order inside each tier`() {
        for (r in results) {
            val q = r["query"]!!.jsonPrimitive.content
            assertEquals(r["ranked"]!!.jsonArray.map { it.jsonPrimitive.content }, MentionRanker.rank(paths, q), "query \"$q\"")
        }
    }

    @Test
    fun `an empty query keeps every file in its order`() {
        assertEquals(paths, MentionRanker.rank(paths, ""))
    }

    @Test
    fun `tiers are the exact name or stem, a name prefix, a path segment, the rest`() {
        val files = listOf("a/zmain.go", "main/other.go", "main.go.bak", "main.go", "src/Main", "x/y/main.kt")
        // all match "main" fuzzily; the order is by tier: exact name or stem, name prefix, path segment, rest
        assertEquals(listOf("main.go", "src/Main", "x/y/main.kt", "main.go.bak", "main/other.go", "a/zmain.go"), MentionRanker.rank(files, "main").let { it })
    }
}
