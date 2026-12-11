package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.model.AgentEvent
import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.Finish
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.TextContent
import dev.ilgax.crushmobile.api.model.ToolCall
import dev.ilgax.crushmobile.api.model.ToolResult
import dev.ilgax.crushmobile.domain.workspace.DefaultMode
import dev.ilgax.crushmobile.domain.workspace.ModeAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** D63: plan markers, tool outcomes, completion timestamps, compaction notifications and the default mode. */
class Phase4Test {
    private val start = PlanMarkers.START
    private val ready = PlanMarkers.READY

    // ---- plan markers (ports of internal/plan/markers_test.go) ----

    @Test fun `ready marker counts alone on a line, with spaces or inline backticks`() {
        assertTrue(PlanMarkers.readyPresent("plan\n$ready"))
        assertTrue(PlanMarkers.readyPresent("plan\n  $ready  \ntrailing note"))
        assertTrue(PlanMarkers.readyPresent("plan\n`$ready`"))
        assertFalse(PlanMarkers.readyPresent("plan without marker"))
        assertFalse(PlanMarkers.readyPresent("I will end with $ready when done."))
        assertFalse(PlanMarkers.readyPresent(null))
    }

    @Test fun `start marker counts alone on a line and the ready marker does not satisfy it`() {
        assertTrue(PlanMarkers.startPresent("$start\nplan"))
        assertTrue(PlanMarkers.startPresent("note\n  $start  \nplan"))
        assertTrue(PlanMarkers.startPresent("`$start`\nplan"))
        assertFalse(PlanMarkers.startPresent("It begins with $start on its own line."))
        assertFalse(PlanMarkers.startPresent("plan\n$ready"))
    }

    @Test fun `strip removes markers and keeps prose mentions`() {
        assertEquals("plan", PlanMarkers.strip("plan\n$ready"))
        assertEquals("plan\nnote", PlanMarkers.strip("plan\n  $ready  \nnote"))
        val prose = "I will end with $ready when done."
        assertEquals(prose, PlanMarkers.strip(prose))
        assertEquals("no marker here", PlanMarkers.strip("no marker here"))
        assertEquals("plan", PlanMarkers.strip("plan\n`$ready`"))
        assertEquals("plan", PlanMarkers.strip("$start\nplan\n$ready"))
        assertEquals("half a plan", PlanMarkers.strip("$start\nhalf a plan"))
        val startProse = "The plan begins with $start."
        assertEquals(startProse, PlanMarkers.strip(startProse))
    }

    @Test fun `strip removes a fence wrapping only the marker but keeps real code blocks`() {
        assertEquals("plan", PlanMarkers.strip("plan\n```\n$ready\n```"))
        assertEquals("plan\n```go\nfmt.Println(1)\n```", PlanMarkers.strip("plan\n```go\nfmt.Println(1)\n```\n$ready"))
        // a tagged fence wrapping only the marker goes too; an info string with a space is not a fence line at all
        assertEquals("plan", PlanMarkers.strip("plan\n```md\n$ready\n```"))
        assertEquals("plan\n```a b\n```", PlanMarkers.strip("plan\n```a b\n$ready\n```"))
    }

    @Test fun `a plan reply becomes a card without markers, open while streaming and ready once marked`() {
        fun item(vararg parts: ContentPart) = ChatItems.build(listOf(msg("a", "assistant", 1, *parts))).single() as ChatItem.Assistant
        val streaming = item(text("$start\n# Plan\n- step"))
        assertEquals(Block.Plan("# Plan\n- step", ready = false), streaming.blocks.single())
        val done = item(text("$start\n# Plan\n- step\n$ready"), ContentPart.FinishPart(Finish(reason = "end_turn", time = 5)))
        assertEquals(Block.Plan("# Plan\n- step", ready = true), done.blocks.single())
        // an exploratory plan-mode reply is plain text, and the marker never shows even when the start one is missing
        assertEquals(Block.Text("looking around"), item(text("looking around")).blocks.single())
        // a finished reply with only a start marker is text, not an open card that never closes
        assertEquals(Block.Text("half"), item(text("$start\nhalf"), ContentPart.FinishPart(Finish(reason = "canceled"))).blocks.single())
    }

    // ---- tool outcomes ----

    @Test fun `typed outcome wins and older messages fall back to the TUI's text match`() {
        assertEquals(ToolOutcome.Denied, ToolOutcome.of(ToolResult(outcome = "denied", isError = true)))
        assertEquals(ToolOutcome.Cancelled, ToolOutcome.of(ToolResult(outcome = "cancelled", isError = true)))
        assertEquals(ToolOutcome.Interrupted, ToolOutcome.of(ToolResult(outcome = "interrupted", isError = true)))
        assertEquals(ToolOutcome.Denied, ToolOutcome.of(ToolResult(content = "User denied permission to run it", isError = true)))
        assertEquals(ToolOutcome.Cancelled, ToolOutcome.of(ToolResult(content = "user cancelled the call", isError = true)))
        assertEquals(ToolOutcome.Interrupted, ToolOutcome.of(ToolResult(content = "Tool call was interrupted and did not produce a result.", isError = true)))
        assertNull(ToolOutcome.of(ToolResult(content = "file not found", isError = true)))
        assertNull(ToolOutcome.of(ToolResult(outcome = "something-new", content = "boom", isError = true)))
        assertNull(ToolOutcome.of(null))
        assertEquals("Permission denied.", ToolOutcome.Denied.text)
        assertEquals("Cancelled.", ToolOutcome.Cancelled.text)
        assertEquals("Tool call interrupted.", ToolOutcome.Interrupted.text)
    }

    @Test fun `a denied call is a warning, not a failure, and a real error stays one`() {
        fun tool(res: ToolResult): ToolItem {
            val call = ToolCall(id = "t1", name = "bash", input = "{}", finished = true)
            val items = ChatItems.build(listOf(
                msg("a", "assistant", 1, ContentPart.ToolCallPart(call)),
                msg("t", "tool", 2, ContentPart.ToolResultPart(res.copy(toolCallId = "t1"))),
            ))
            return ((items.single() as ChatItem.Assistant).blocks.single() as Block.Tool).tool
        }
        val denied = tool(ToolResult(content = "User denied permission", isError = true, outcome = "denied"))
        assertEquals(ToolStatus.Warned, denied.status); assertEquals(ToolOutcome.Denied, denied.outcome); assertFalse(denied.isError)
        val failed = tool(ToolResult(content = "exit 1", isError = true))
        assertEquals(ToolStatus.Failed, failed.status); assertNull(failed.outcome); assertTrue(failed.isError)
        assertEquals(ToolStatus.Done, tool(ToolResult(content = "ok")).status)
    }

    // ---- completion timestamps ----

    private val utc: ZoneId = ZoneOffset.UTC
    private fun at(iso: String) = Instant.parse(iso)

    @Test fun `timestamp is the time alone today, with the date on another day and the year in another year`() {
        val now = at("2026-12-11T15:00:00Z")
        fun f(iso: String, h24: Boolean) = ReplyTimestamps.format(at(iso).epochSecond, now, utc, h24)
        assertEquals("14:05", f("2026-12-11T14:05:09Z", true))
        assertEquals("2:05 PM", f("2026-12-11T14:05:09Z", false))
        assertEquals("12:00 AM", f("2026-12-11T00:00:00Z", false))
        assertEquals("Dec 3 09:30", f("2026-12-03T09:30:00Z", true))
        assertEquals("Dec 3 9:30 AM", f("2026-12-03T09:30:00Z", false))
        assertEquals("Jan 2, 2026 23:59".replace("2026", "2025"), f("2025-01-02T23:59:00Z", true))
        // the same day number in another month is another day
        assertEquals("Nov 11 08:00", f("2026-11-11T08:00:00Z", true))
    }

    @Test fun `timestamp uses the zone of the device`() {
        val now = at("2026-12-11T15:00:00Z")
        assertEquals("15:05", ReplyTimestamps.format(at("2026-12-11T14:05:00Z").epochSecond, now, ZoneId.of("Europe/Paris"), true))
    }

    @Test fun `timestamps are off only when options tui timestamps says off`() {
        fun cfg(s: String) = CrushJson.parseToJsonElement(s)
        assertTrue(ReplyTimestamps.enabled(null))
        assertTrue(ReplyTimestamps.enabled(cfg("""{"options":{}}""")))
        assertTrue(ReplyTimestamps.enabled(cfg("""{"options":{"tui":{"timestamps":"12h"}}}""")))
        assertTrue(ReplyTimestamps.enabled(cfg("""{"options":{"tui":{"timestamps":"24h"}}}""")))
        assertFalse(ReplyTimestamps.enabled(cfg("""{"options":{"tui":{"timestamps":"off"}}}""")))
    }

    @Test fun `footer line reads like the TUI's`() {
        val f = ReplyFooter("Mock", "mock", 12, finishedAtSec = 1)
        assertEquals("Mock · via mock · in 12s • 14:05", f.line("14:05"))
        assertEquals("Mock · via mock · in 12s", f.line(null))
        assertEquals("Mock", ReplyFooter("Mock", null, null).line(""))
        assertEquals("5s", ReplyFooter.duration(5_000)); assertEquals("2m 3s", ReplyFooter.duration(123_000))
    }

    // ---- compaction notifications ----

    private fun summarize(session: String, progress: String?, done: Boolean) =
        CrushEvent.AgentNotice(EventAction.Created, AgentEvent(type = "summarize", sessionId = session, progress = progress, done = done))

    @Test fun `summarize notifications show progress until done`() {
        var s = ChatState("s1")
        s = ChatReducer.reduce(s, summarize("s1", "Compacting · 12 Messages", false))
        assertEquals("Compacting · 12 Messages", s.compaction)
        s = ChatReducer.reduce(s, summarize("s1", "Compacting · 12 Messages · 40%", false))
        assertEquals("Compacting · 12 Messages · 40%", s.compaction)
        // another session's pair never touches this one
        assertEquals(s, ChatReducer.reduce(s, summarize("other", "Compacting", false)))
        val closing = summarize("s1", "Compacted 12 messages", true)
        assertEquals("Compacted 12 messages", ChatReducer.compactionOutcome(closing, "s1"))
        assertNull(ChatReducer.compactionOutcome(closing, "other"))
        assertNull(ChatReducer.compactionOutcome(summarize("s1", "Compacting", false), "s1"))
        assertNull(ChatReducer.compactionOutcome(summarize("s1", "", true), "s1"))
        s = ChatReducer.reduce(s, closing)
        assertNull(s.compaction)
    }

    @Test fun `a reconnect drops a progress line whose closing notification was lost`() {
        val s = ChatReducer.reduce(ChatState("s1"), summarize("s1", "Compacting", false))
        assertNull(ChatReducer.reduce(s, CrushEvent.Reconnected).compaction)
    }

    @Test fun `an error notice still works next to summarize`() {
        val e = CrushEvent.AgentNotice(EventAction.Created, AgentEvent(type = "error", error = "boom", message = Message(sessionId = "s1")))
        assertEquals("boom", ChatReducer.reduce(ChatState("s1"), e).error)
    }

    // ---- default mode ----

    @Test fun `default mode is read from the config and written as the config's own words`() {
        fun cfg(mode: String?) = CrushJson.parseToJsonElement(if (mode == null) """{"options":{}}""" else """{"options":{"default_mode":"$mode"}}""")
        assertEquals(ModeAction.Code, DefaultMode.of(null))
        assertEquals(ModeAction.Code, DefaultMode.of(cfg(null)))
        assertEquals(ModeAction.Code, DefaultMode.of(cfg("normal")))
        assertEquals(ModeAction.Plan, DefaultMode.of(cfg("plan")))
        assertEquals(ModeAction.Yolo, DefaultMode.of(cfg("yolo")))
        assertEquals(ModeAction.Sysadmin, DefaultMode.of(cfg("sysadmin")))
        assertEquals(listOf("normal", "plan", "yolo", "sysadmin"), ModeAction.entries.map(DefaultMode::wire))
        ModeAction.entries.forEach { assertEquals(it, DefaultMode.of(cfg(DefaultMode.wire(it)))) }
    }

    @Test fun `only a new sysadmin default needs the second confirmation, and a project override is reported`() {
        assertTrue(DefaultMode.needsConfirm(ModeAction.Sysadmin, ModeAction.Code))
        assertFalse(DefaultMode.needsConfirm(ModeAction.Sysadmin, ModeAction.Sysadmin))
        assertFalse(DefaultMode.needsConfirm(ModeAction.Yolo, ModeAction.Code))
        assertEquals("Crush now starts in Yolo mode", DefaultMode.notice(ModeAction.Yolo, ModeAction.Yolo))
        assertEquals("Saved, but this project's config starts Crush in Plan mode", DefaultMode.notice(ModeAction.Yolo, ModeAction.Plan))
    }

    // ---- helpers ----

    private fun text(s: String) = ContentPart.Text(TextContent(s))
    private fun msg(id: String, role: String, at: Long, vararg parts: ContentPart) =
        Message(id = id, role = role, sessionId = "s1", parts = parts.toList(), createdAt = at, updatedAt = at)
}
