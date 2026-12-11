package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.model.BinaryContent
import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.File
import dev.ilgax.crushmobile.api.model.Finish
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.SubAgentReport
import dev.ilgax.crushmobile.api.model.TextContent
import dev.ilgax.crushmobile.api.model.ToolCall
import dev.ilgax.crushmobile.api.model.ToolResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Phase2Test {
    private fun att(name: String, mime: String, size: Int = 10) = PendingAttachment(1, name, mime, ByteArray(size))
    private val vision = ModelInfo("m", "p", vision = true, maxAttachments = 2)

    private fun msg(id: String, role: String, at: Long, vararg parts: ContentPart, session: String = "s1", model: String = "") =
        Message(id = id, role = role, sessionId = session, parts = parts.toList(), createdAt = at, updatedAt = at, model = model)

    // ---- attachments ------------------------------------------------------

    @Test fun `a paste turns into a file past ten lines or a thousand bytes in one line`() {
        assertTrue(!AttachmentRules.pasteBecomesFile((1..10).joinToString("\n") { "x" }))
        assertTrue(AttachmentRules.pasteBecomesFile((1..11).joinToString("\n") { "x" }))
        assertTrue(!AttachmentRules.pasteBecomesFile("a".repeat(1000)))
        assertTrue(AttachmentRules.pasteBecomesFile("a".repeat(1001)))
    }

    @Test fun `paste names count up from the highest existing one`() {
        assertEquals("paste_1.txt", AttachmentRules.nextPasteName(emptyList(), "txt"))
        assertEquals("paste_4.png", AttachmentRules.nextPasteName(listOf("paste_1.txt", "a.kt", "paste_3.txt"), "png"))
    }

    @Test fun `attachments are refused for size, missing vision and the model's limit`() {
        assertEquals("File too large, max 5MB", AttachmentRules.refusal(att("a.txt", "text/plain", 5 * 1024 * 1024 + 1), emptyList(), vision))
        assertNotNull(AttachmentRules.refusal(att("a.png", "image/png"), emptyList(), ModelInfo("m", "p")))
        assertNotNull(AttachmentRules.refusal(att("a.png", "image/png"), emptyList(), null))
        assertNull(AttachmentRules.refusal(att("a.png", "image/png"), emptyList(), vision))
        assertNull(AttachmentRules.refusal(att("a.txt", "text/plain"), List(1) { att("b", "text/plain") }, vision))
        assertTrue(AttachmentRules.refusal(att("a.txt", "text/plain"), List(2) { att("b", "text/plain") }, vision)!!.contains("at most 2"))
        assertNull(AttachmentRules.refusal(att("a.txt", "text/plain"), List(50) { att("b", "text/plain") }, ModelInfo("m", null)))
    }

    @Test fun `a prompt needs text or a text attachment, and goes out base64 as name and path`() {
        assertTrue(!AttachmentRules.canSend("  ", listOf(att("a.png", "image/png"))))
        assertTrue(AttachmentRules.canSend("  ", listOf(att("paste_1.txt", "text/plain"))))
        assertTrue(AttachmentRules.canSend("hi", emptyList()))
        val w = PendingAttachment(1, "n.txt", "text/plain", "hi".toByteArray()).toWire()
        assertEquals("aGk=", w.content); assertEquals("n.txt", w.fileName); assertEquals("n.txt", w.filePath)
    }

    // ---- chat items -------------------------------------------------------

    @Test fun `user images become thumbnails data and the footer shows model and seconds`() {
        val items = ChatItems.build(listOf(
            msg("u", "user", 100, ContentPart.Text(TextContent("look")), ContentPart.Binary(BinaryContent("a.png", "image/png", "QUJD"))),
            msg("a", "assistant", 101, ContentPart.Text(TextContent("ok")), ContentPart.FinishPart(Finish(reason = "end_turn", time = 107)), model = "gpt"),
        ))
        val u = items[0] as ChatItem.User
        assertEquals("QUJD", u.images.single().data)
        val a = items[1] as ChatItem.Assistant
        assertEquals(ReplyFooter("gpt", null, 7, finishedAtSec = 107), a.footer)
    }

    @Test fun `refusals and truncations get a notice with the TUI's text and a tool-use turn gets no footer`() {
        val r = ChatItems.build(listOf(msg("a", "assistant", 1, ContentPart.FinishPart(Finish(reason = "content_filter")))))
        assertEquals("REFUSED", (r.single() as ChatItem.Assistant).notice!!.tag)
        val t = ChatItems.build(listOf(msg("a", "assistant", 1, ContentPart.Text(TextContent("cut")), ContentPart.FinishPart(Finish(reason = "max_tokens")))))
        val ta = t.single() as ChatItem.Assistant
        assertEquals("TRUNCATED", ta.notice!!.tag); assertNotNull(ta.footer)
        val u = ChatItems.build(listOf(msg("a", "assistant", 1, ContentPart.Text(TextContent("x")), ContentPart.FinishPart(Finish(reason = "tool_use")))))
        assertNull((u.single() as ChatItem.Assistant).footer)
    }

    @Test fun `a sub-agent call shows the tools of its child session and reports become items`() {
        val call = ContentPart.ToolCallPart(ToolCall(id = "c1", name = "agent", input = """{"prompt":"go"}""", finished = true))
        val parent = msg("m1", "assistant", 1, call)
        val childCall = ContentPart.ToolCallPart(ToolCall(id = "t9", name = "ls", input = """{"path":"."}""", finished = true))
        val child = msg("k1", "assistant", 2, childCall, session = "m1\$\$c1")
        val items = ChatItems.build(listOf(parent), nested = mapOf("m1\$\$c1" to listOf(child)))
        val tool = ((items.single() as ChatItem.Assistant).blocks.single() as Block.Tool).tool
        assertEquals("m1\$\$c1", tool.childSessionId)
        assertEquals(listOf("ls"), tool.nested.map { it.name })

        val rep = ChatItems.build(listOf(msg("r", "user", 3, ContentPart.SubAgent(SubAgentReport(label = "x", output = "done", job = "j1")))))
        val r = rep.single() as ChatItem.Report
        assertTrue(r.job); assertEquals("done", r.output)
    }

    @Test fun `a dispatch runs until its report lands`() {
        val d = ContentPart.ToolCallPart(ToolCall(id = "c1", name = "agent_dispatch", input = """{"prompt":"p","label":"scan"}""", finished = true))
        val msgs = listOf(msg("a", "assistant", 1, d))
        assertTrue(ChatItems.dispatches(msgs).single().running)
        val done = msgs + msg("r", "user", 2, ContentPart.SubAgent(SubAgentReport(label = "scan", output = "ok")))
        assertTrue(!ChatItems.dispatches(done).single().running)
        val failed = msgs + msg("t", "tool", 2, ContentPart.ToolResultPart(ToolResult(toolCallId = "c1", content = "no", isError = true)))
        assertTrue(ChatItems.dispatches(failed).isEmpty())
    }

    @Test fun `the server's name for a sub-agent matches its report`() {
        val d = ContentPart.ToolCallPart(ToolCall(id = "c1", name = "agent_dispatch", input = """{"prompt":"p","label":"scan"}""", finished = true))
        val res = ContentPart.ToolResultPart(ToolResult(toolCallId = "c1", content = "started", metadata = """{"label":"pepper-scan"}"""))
        val msgs = listOf(msg("a", "assistant", 1, d), msg("t", "tool", 2, res))
        assertEquals("pepper-scan", ChatItems.dispatches(msgs).single().label)
        assertTrue(ChatItems.dispatches(msgs).single().running)
        val done = msgs + msg("r", "user", 3, ContentPart.SubAgent(SubAgentReport(label = "pepper-scan", output = "ok")))
        assertTrue(!ChatItems.dispatches(done).single().running)
        assertEquals("a\$\$c1", ChatItems.dispatches(msgs).single().childSessionId)
    }

    // ---- reducer ----------------------------------------------------------

    @Test fun `child session messages are kept only below a message we show and files fold by id`() {
        var s = ChatState("s1", messages = listOf(msg("m1", "assistant", 1)))
        val kid = msg("k", "assistant", 2, session = "m1\$\$c1")
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Created, kid))
        assertEquals(1, s.nested["m1\$\$c1"]!!.size)
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Created, msg("z", "assistant", 2, session = "nope\$\$c1")))
        assertTrue("nope\$\$c1" !in s.nested)
        // a grandchild hangs off the child's message
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Created, msg("g", "assistant", 3, session = "k\$\$c2")))
        assertTrue("k\$\$c2" in s.nested)

        s = ChatReducer.reduce(s, CrushEvent.FileChanged(EventAction.Created, File(id = "f1", sessionId = "s1", path = "/a", content = "x", version = 0)))
        s = ChatReducer.reduce(s, CrushEvent.FileChanged(EventAction.Updated, File(id = "f2", sessionId = "s1", path = "/a", content = "y", version = 1)))
        s = ChatReducer.reduce(s, CrushEvent.FileChanged(EventAction.Updated, File(id = "f3", sessionId = "other", path = "/a", content = "z", version = 2)))
        assertEquals(2, s.files.size)
    }

    // ---- modified files ---------------------------------------------------

    @Test fun `changed files compare first and latest version, skip unchanged and sort newest first`() {
        val v = listOf(
            File(id = "1", path = "/p/a.kt", content = "one\ntwo", version = 0, updatedAt = 10),
            File(id = "2", path = "/p/a.kt", content = "one\nTWO\nthree", version = 2, updatedAt = 30),
            File(id = "3", path = "/p/a.kt", content = "mid", version = 1, updatedAt = 20),
            File(id = "4", path = "/p/same.kt", content = "k", version = 0, updatedAt = 40),
            File(id = "5", path = "/p/same.kt", content = "k", version = 1, updatedAt = 41),
            File(id = "6", path = "/p/new.kt", content = "", version = 0, updatedAt = 5),
            File(id = "7", path = "/p/new.kt", content = "x\ny", version = 1, updatedAt = 50),
        )
        val c = SessionFiles.changed(v)
        assertEquals(listOf("/p/new.kt", "/p/a.kt"), c.map { it.path })
        assertEquals(2, c[0].additions); assertEquals(0, c[0].removals)
        assertEquals(2, c[1].additions); assertEquals(1, c[1].removals)
        assertEquals("a.kt", SessionFiles.pretty("/p/a.kt", "/p"))
        assertEquals("/q/a.kt", SessionFiles.pretty("/q/a.kt", "/p"))
    }
}
