package dev.ilgax.crushmobile.data

import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.TextContent
import dev.ilgax.crushmobile.domain.chat.PendingAttachment
import dev.ilgax.crushmobile.domain.offline.AttachmentMissingException
import dev.ilgax.crushmobile.domain.offline.Draft
import dev.ilgax.crushmobile.domain.offline.DraftKey
import dev.ilgax.crushmobile.domain.offline.TranscriptSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FileOutboxStoreTest {
    @TempDir lateinit var dir: File

    @Test fun `items keep their order and survive a restart with their attachments`() = runBlocking {
        val a = FileOutboxStore(dir)
        a.add("c", "/w", "s1", "first", listOf(PendingAttachment(1, "a.txt", "text/plain", byteArrayOf(1, 2, 3))), false, "id1")
        a.add("c", "/w", "s1", "second", emptyList(), true, "id2")
        val b = FileOutboxStore(dir) // a new process
        assertEquals(listOf("id1", "id2"), b.items.value.map { it.id })
        assertEquals(true, b.items.value[1].hidden)
        val atts = b.readAttachments(b.items.value[0])
        assertEquals("a.txt", atts.single().name)
        assertArrayEquals(byteArrayOf(1, 2, 3), atts.single().bytes)
    }

    @Test fun `remove deletes the item and its files, failed state persists, retry clears it`() = runBlocking {
        val s = FileOutboxStore(dir)
        s.add("c", "/w", "s", "x", listOf(PendingAttachment(1, "a", "text/plain", byteArrayOf(9))), false, "i")
        assertEquals(1, File(dir, "blobs").listFiles()!!.size)
        s.markFailed("i", "nope")
        assertEquals("nope", FileOutboxStore(dir).items.value.single().error)
        s.retry("i")
        assertNull(FileOutboxStore(dir).items.value.single().error)
        s.remove("i")
        assertTrue(FileOutboxStore(dir).items.value.isEmpty())
        assertEquals(0, File(dir, "blobs").listFiles()!!.size)
    }

    @Test fun `a missing attachment file is reported`(): Unit = runBlocking {
        val s = FileOutboxStore(dir)
        val item = s.add("c", "/w", "s", "x", listOf(PendingAttachment(1, "a", "text/plain", byteArrayOf(9))), false, "i")
        File(dir, "blobs").listFiles()!!.forEach { it.delete() }
        assertThrows(AttachmentMissingException::class.java) { runBlocking { s.readAttachments(item) } }
    }

    @Test fun `adding the same id twice keeps one item`() = runBlocking {
        val s = FileOutboxStore(dir)
        s.add("c", "/w", "s", "x", emptyList(), false, "i")
        s.add("c", "/w", "s", "x", emptyList(), false, "i")
        assertEquals(1, s.items.value.size)
    }

    @Test fun `a corrupt file starts empty`() {
        File(dir, "outbox.json").writeText("{ not json")
        assertTrue(FileOutboxStore(dir).items.value.isEmpty())
    }
}

class FileDraftStoreTest {
    @TempDir lateinit var dir: File
    private fun store() = FileDraftStore(File(dir, "drafts"), File(dir, "cache"))
    private val key = DraftKey("c", "/w", "s1")

    @Test fun `text and attachments come back after a restart`() = runBlocking {
        store().save(key, Draft("hello", listOf(PendingAttachment(5, "p.png", "image/png", byteArrayOf(1, 2)))))
        val d = store().load(key)!!
        assertEquals("hello", d.text)
        assertEquals("p.png", d.attachments.single().name)
        assertArrayEquals(byteArrayOf(1, 2), d.attachments.single().bytes)
    }

    @Test fun `drafts are per connection, workspace and session, and a new session has its own`() = runBlocking {
        val s = store()
        s.save(key, Draft("a", emptyList()))
        s.save(key.copy(sessionId = "s2"), Draft("b", emptyList()))
        s.save(key.copy(sessionId = null), Draft("new", emptyList()))
        s.save(key.copy(workspace = "/x"), Draft("c", emptyList()))
        s.save(key.copy(connectionId = "d"), Draft("d", emptyList()))
        assertEquals(listOf("a", "b", "new", "c", "d"), listOf(key, key.copy(sessionId = "s2"), key.copy(sessionId = null), key.copy(workspace = "/x"), key.copy(connectionId = "d")).map { s.load(it)!!.text })
        assertEquals("new", DraftKey("c", "/w", null).sessionKey.let { if (it == "new") "new" else it })
    }

    @Test fun `clearing deletes the draft and its attachment files`() = runBlocking {
        val s = store()
        s.save(key, Draft("t", listOf(PendingAttachment(1, "a", "text/plain", byteArrayOf(7)))))
        assertEquals(1, File(dir, "cache").listFiles()!!.size)
        s.clear(key)
        assertNull(s.load(key))
        assertEquals(0, File(dir, "cache").listFiles()!!.size)
    }

    @Test fun `saving an empty draft clears it`() = runBlocking {
        val s = store()
        s.save(key, Draft("t", emptyList()))
        s.save(key, Draft("", emptyList()))
        assertNull(s.load(key))
    }

    @Test fun `a removed attachment loses its file on the next save and unchanged ones are kept`() = runBlocking {
        val s = store()
        val a = PendingAttachment(1, "a", "text/plain", byteArrayOf(1)); val b = PendingAttachment(2, "b", "text/plain", byteArrayOf(2))
        s.save(key, Draft("t", listOf(a, b)))
        s.save(key, Draft("t2", listOf(b)))
        assertEquals(1, File(dir, "cache").listFiles()!!.size)
        assertEquals(listOf("b"), s.load(key)!!.attachments.map { it.name })
    }

    @Test fun `files the system cleared leave the text`() = runBlocking {
        val s = store()
        s.save(key, Draft("keep", listOf(PendingAttachment(1, "a", "text/plain", byteArrayOf(1)))))
        File(dir, "cache").listFiles()!!.forEach { it.delete() }
        val d = s.load(key)!!
        assertEquals("keep", d.text)
        assertTrue(d.attachments.isEmpty())
    }

    @Test fun `clearAll removes every draft`() = runBlocking {
        val s = store()
        s.save(key, Draft("a", emptyList())); s.save(key.copy(sessionId = null), Draft("b", emptyList()))
        s.clearAll()
        assertNull(s.load(key)); assertNull(s.load(key.copy(sessionId = null)))
    }
}

class FileSnapshotStoreTest {
    @TempDir lateinit var dir: File

    private fun msg(id: String, text: String) = Message(
        id = id, role = "user", sessionId = "s", parts = listOf(ContentPart.Text(TextContent(text))), createdAt = 1, updatedAt = 1,
    )

    @Test fun `sessions and a transcript round-trip after a restart`() = runBlocking {
        val a = FileSnapshotStore(dir)
        a.saveSessions("c", "/w", listOf(Session(id = "s", title = "Hello", updatedAt = 5)))
        a.saveTranscript("c", "/w", TranscriptSnapshot("s", listOf(msg("m1", "hi")), mapOf("m1\$\$t" to listOf(msg("n1", "sub"))), 9))
        val b = FileSnapshotStore(dir)
        assertEquals("Hello", b.loadSessions("c", "/w")!!.single().title)
        val t = b.loadTranscript("c", "/w", "s")!!
        assertEquals("m1", t.messages.single().id)
        assertEquals("hi", ((t.messages.single().parts.single() as ContentPart.Text).value.text))
        assertEquals(1, t.nested.size)
        assertNull(b.loadSessions("c", "/other"))
        assertNull(b.loadSessions("d", "/w"))
        assertNull(b.loadTranscript("c", "/w", "nope"))
    }

    @Test fun `only the 20 most recently opened transcripts of a connection are kept`() = runBlocking {
        var now = 0L
        val s = FileSnapshotStore(dir, clock = { ++now })
        for (i in 1..22) s.saveTranscript("c", "/w", TranscriptSnapshot("s$i", listOf(msg("m", "t$i"))))
        s.saveTranscript("other", "/w", TranscriptSnapshot("o1", emptyList()))
        assertNull(s.loadTranscript("c", "/w", "s1"))
        assertNull(s.loadTranscript("c", "/w", "s2"))
        assertNotNull(s.loadTranscript("c", "/w", "s3"))
        assertNotNull(s.loadTranscript("c", "/w", "s22"))
        assertNotNull(s.loadTranscript("other", "/w", "o1"), "another connection is not evicted")
    }

    @Test fun `opening a transcript protects it from eviction`() = runBlocking {
        var now = 0L
        val s = FileSnapshotStore(dir, clock = { ++now })
        for (i in 1..20) s.saveTranscript("c", "/w", TranscriptSnapshot("s$i"))
        assertNotNull(s.loadTranscript("c", "/w", "s1")) // now the most recent
        s.saveTranscript("c", "/w", TranscriptSnapshot("s21"))
        assertNotNull(s.loadTranscript("c", "/w", "s1"))
        assertNull(s.loadTranscript("c", "/w", "s2"))
    }

    @Test fun `evicted transcripts leave no file behind`() = runBlocking {
        var now = 0L
        val s = FileSnapshotStore(dir, limit = 2, clock = { ++now })
        for (i in 1..5) s.saveTranscript("c", "/w", TranscriptSnapshot("s$i"))
        val files = dir.walkTopDown().filter { it.isFile && it.name.startsWith("t-") }.toList()
        assertEquals(2, files.size)
    }

    @Test fun `clearAll empties everything`() = runBlocking {
        val s = FileSnapshotStore(dir)
        s.saveSessions("c", "/w", listOf(Session(id = "s")))
        s.saveTranscript("c", "/w", TranscriptSnapshot("s"))
        s.clearAll()
        assertNull(s.loadSessions("c", "/w")); assertNull(s.loadTranscript("c", "/w", "s"))
        assertFalse(dir.exists() && dir.walkTopDown().any { it.isFile })
    }
}
