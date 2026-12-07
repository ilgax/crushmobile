package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.Finish
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.PermissionNotification
import dev.ilgax.crushmobile.api.model.PermissionRequest
import dev.ilgax.crushmobile.api.model.ReasoningContent
import dev.ilgax.crushmobile.api.model.RunComplete
import dev.ilgax.crushmobile.api.model.Session
import dev.ilgax.crushmobile.api.model.TextContent
import dev.ilgax.crushmobile.api.model.ToolCall
import dev.ilgax.crushmobile.api.model.ToolProgress
import dev.ilgax.crushmobile.api.model.ToolResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatReducerTest {
    private val s0 = ChatState("s1")

    private fun msg(id: String, role: String, at: Long, vararg parts: ContentPart, session: String = "s1") =
        Message(id = id, role = role, sessionId = session, parts = parts.toList(), createdAt = at, updatedAt = at)

    private fun text(t: String) = ContentPart.Text(TextContent(t))

    @Test
    fun `message updates replace by id and never append text`() {
        var s = ChatReducer.reduce(s0, CrushEvent.MessageChanged(EventAction.Created, msg("a", "assistant", 2, text("Hel"))))
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Updated, msg("a", "assistant", 2, text("Hello"))))
        assertEquals(1, s.messages.size)
        assertEquals("Hello", ((s.messages[0].parts[0]) as ContentPart.Text).value.text)
    }

    @Test
    fun `messages stay ordered by creation time and other sessions are ignored`() {
        var s = ChatReducer.reduce(s0, CrushEvent.MessageChanged(EventAction.Created, msg("b", "assistant", 5)))
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Created, msg("a", "user", 1)))
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Created, msg("x", "user", 3, session = "other")))
        assertEquals(listOf("a", "b"), s.messages.map { it.id })
        s = ChatReducer.reduce(s, CrushEvent.MessageChanged(EventAction.Deleted, msg("a", "user", 1)))
        assertEquals(listOf("b"), s.messages.map { it.id })
    }

    @Test
    fun `tool progress is a snapshot and run completion clears busy and live output`() {
        var s = s0.copy(busy = true)
        s = ChatReducer.reduce(s, CrushEvent.ToolProgressed(EventAction.Updated, ToolProgress("s1", "t1", output = "one")))
        s = ChatReducer.reduce(s, CrushEvent.ToolProgressed(EventAction.Updated, ToolProgress("s1", "t1", output = "one\ntwo")))
        assertEquals("one\ntwo", s.toolOutput["t1"])
        s = ChatReducer.reduce(s, CrushEvent.RunCompleted(RunComplete(sessionId = "s1", error = "boom")))
        assertFalse(s.busy); assertEquals("boom", s.error); assertTrue(s.toolOutput.isEmpty())
    }

    @Test
    fun `permission requests queue and resolve by tool call`() {
        val r1 = PermissionRequest(id = "p1", sessionId = "s1", toolCallId = "t1", toolName = "bash")
        val r2 = PermissionRequest(id = "p2", sessionId = "s1", toolCallId = "t2", toolName = "edit")
        var s = ChatReducer.reduce(s0, CrushEvent.PermissionRequested(EventAction.Created, r1))
        s = ChatReducer.reduce(s, CrushEvent.PermissionRequested(EventAction.Created, r2))
        s = ChatReducer.reduce(s, CrushEvent.PermissionRequested(EventAction.Created, r1)) // re-delivered after reconnect
        assertEquals(listOf("p2", "p1"), s.permissions.map { it.id }.sortedDescending())
        assertEquals(2, s.permissions.size)
        s = ChatReducer.reduce(s, CrushEvent.PermissionNotified(EventAction.Updated, PermissionNotification("s1", "t1", granted = true)))
        assertEquals(listOf("p2"), s.permissions.map { it.id })
    }

    @Test
    fun `session event updates busy flag`() {
        val s = ChatReducer.reduce(s0, CrushEvent.SessionChanged(EventAction.Updated, Session(id = "s1", isBusy = true)))
        assertTrue(s.busy); assertEquals("s1", s.session?.id)
        assertEquals(s0, ChatReducer.reduce(s0, CrushEvent.SessionChanged(EventAction.Updated, Session(id = "other", isBusy = true))))
    }

    @Test
    fun `a session event without the busy flag keeps a running session busy`() {
        val busy = s0.copy(busy = true)
        val s = ChatReducer.reduce(busy, CrushEvent.SessionChanged(EventAction.Updated, Session(id = "s1", title = "renamed")))
        assertTrue(s.busy); assertEquals("renamed", s.session?.title)
    }

    @Test
    fun `items pair tool calls with their results and hide tool messages`() {
        val call = ToolCall(id = "t1", name = "bash", input = """{"command":"ls -la","description":"List files"}""", finished = true)
        val msgs = listOf(
            msg("u", "user", 1, text("hi")),
            msg("a", "assistant", 2, ContentPart.Reasoning(ReasoningContent("thinking", startedAt = 10, finishedAt = 12)), ContentPart.ToolCallPart(call), text("done")),
            msg("t", "tool", 3, ContentPart.ToolResultPart(ToolResult(toolCallId = "t1", name = "bash", content = "a.txt"))),
        )
        val items = ChatItems.build(msgs)
        assertEquals(2, items.size)
        val a = items[1] as ChatItem.Assistant
        assertTrue(a.streaming)
        val reasoning = a.blocks[0] as Block.Reasoning
        assertTrue(reasoning.finished); assertEquals(2000L, reasoning.durationMs)
        val tool = (a.blocks[1] as Block.Tool).tool
        assertEquals(ToolStatus.Done, tool.status); assertEquals("List files", tool.summary); assertEquals("a.txt", tool.output)
    }

    @Test
    fun `tool status follows permission, streaming and finish reason`() {
        fun status(call: ToolCall, perms: List<PermissionRequest> = emptyList(), finish: Finish? = null): ToolStatus {
            val parts = listOfNotNull(ContentPart.ToolCallPart(call), finish?.let { ContentPart.FinishPart(it) })
            val items = ChatItems.build(listOf(msg("a", "assistant", 1, *parts.toTypedArray())), permissions = perms)
            return ((items.single() as ChatItem.Assistant).blocks.single() as Block.Tool).tool.status
        }
        assertEquals(ToolStatus.Streaming, status(ToolCall(id = "t", name = "bash", input = "{")))
        assertEquals(ToolStatus.Running, status(ToolCall(id = "t", name = "bash", input = "{}", finished = true)))
        assertEquals(
            ToolStatus.AwaitingPermission,
            status(ToolCall(id = "t", name = "bash", input = "{}", finished = true), listOf(PermissionRequest(id = "p", toolCallId = "t"))),
        )
        assertEquals(ToolStatus.Cancelled, status(ToolCall(id = "t", name = "bash", input = "{}", finished = true), finish = Finish(reason = "canceled")))
    }

    @Test
    fun `edit card shows a diff from the result metadata`() {
        val call = ToolCall(id = "t1", name = "edit", input = """{"file_path":"/p/a.kt","old_string":"x","new_string":"y"}""", finished = true)
        val res = ToolResult(toolCallId = "t1", name = "edit", content = "ok", metadata = """{"additions":1,"removals":1,"old_content":"a\nx\n","new_content":"a\ny\n"}""")
        val items = ChatItems.build(listOf(
            msg("a", "assistant", 1, ContentPart.ToolCallPart(call)),
            msg("t", "tool", 2, ContentPart.ToolResultPart(res)),
        ))
        val tool = ((items.single() as ChatItem.Assistant).blocks.single() as Block.Tool).tool
        assertEquals("/p/a.kt", tool.summary); assertEquals("/p/a.kt", tool.file)
        assertEquals(1, tool.diff!!.additions); assertEquals(1, tool.diff!!.removals)
    }

    @Test
    fun `failed run is reported on the assistant item`() {
        val items = ChatItems.build(listOf(msg("a", "assistant", 1, text("partial"), ContentPart.FinishPart(Finish(reason = "error", message = "rate limited")))))
        val a = items.single() as ChatItem.Assistant
        assertFalse(a.streaming); assertEquals("Failed: rate limited", a.problem)
        assertNull(ChatItems.build(listOf(msg("a", "assistant", 1, text("ok"), ContentPart.FinishPart(Finish(reason = "end_turn")))))
            .filterIsInstance<ChatItem.Assistant>().single().problem)
    }
}
