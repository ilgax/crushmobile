package dev.ilgax.crushmobile.data

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FileSeenStoreTest {
    @TempDir lateinit var dir: File

    @Test fun `seen times are kept per connection and workspace and survive a restart`() = runBlocking {
        val a = FileSeenStore(dir)
        a.save("c1", "/w", mapOf("s1" to 5L, "s2" to 9L))
        a.save("c1", "/other", mapOf("s1" to 1L))
        val b = FileSeenStore(dir)
        assertEquals(mapOf("s1" to 5L, "s2" to 9L), b.load("c1", "/w"))
        assertEquals(mapOf("s1" to 1L), b.load("c1", "/other"))
        assertEquals(emptyMap<String, Long>(), b.load("c2", "/w"))
    }

    @Test fun `a damaged file reads as nothing seen`() = runBlocking {
        val s = FileSeenStore(dir)
        s.save("c", "/w", mapOf("s" to 1L))
        dir.listFiles()!!.single { it.name.endsWith(".json") }.writeText("{nope")
        assertEquals(emptyMap<String, Long>(), s.load("c", "/w"))
    }
}
