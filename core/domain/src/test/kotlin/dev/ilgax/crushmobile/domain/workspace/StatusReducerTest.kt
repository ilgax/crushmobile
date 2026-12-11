package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.CrushEventDecoder
import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.model.LSPClientInfo
import dev.ilgax.crushmobile.api.model.LSPDiagnosticCounts
import dev.ilgax.crushmobile.api.model.MCPClientInfo
import dev.ilgax.crushmobile.api.model.SkillInfo
import dev.ilgax.crushmobile.api.model.SkillState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class StatusReducerTest {
    private fun lsp(json: String) = (CrushEventDecoder.decode(json) as CrushEvent.LspChanged)
    private fun mcp(json: String) = (CrushEventDecoder.decode(json) as CrushEvent.McpChanged)

    @Test fun `lsp states are the wire integers`() {
        assertEquals(LspState.Ready, LspState.parse(JsonPrimitive(2)))
        assertEquals(LspState.Disabled, LspState.parse(JsonPrimitive(5)))
        assertEquals(LspState.Error, LspState.parse(JsonPrimitive("error")))
        assertEquals(LspState.Unknown, LspState.parse(JsonPrimitive(9)))
        assertEquals(LspState.Unknown, LspState.parse(null))
    }

    @Test fun `the list is sorted by name and counts are joined by name`() {
        val l = StatusReducer.lsps(
            mapOf("b" to LSPClientInfo(name = "b", state = JsonPrimitive(2), diagnosticCount = 3), "a" to LSPClientInfo(name = "a", state = JsonPrimitive(1))),
            mapOf("b" to LSPDiagnosticCounts(error = 2, warning = 1)),
        )
        assertEquals(listOf("a", "b"), l.map { it.name })
        assertEquals(LspState.Starting, l[0].state)
        assertEquals(2, l[1].counts?.error)
        assertEquals(3, l.sumOf { it.diagnosticCount })
    }

    @Test fun `an lsp event updates one server, keeps its severity counts, and deleted removes it`() {
        val start = StatusReducer.lsps(
            mapOf("gopls" to LSPClientInfo(name = "gopls", state = JsonPrimitive(2), diagnosticCount = 1)), mapOf("gopls" to LSPDiagnosticCounts(error = 1)),
        )
        val e = lsp("""{"type":"lsp_event","payload":{"type":"updated","payload":{"type":"diagnostics_changed","name":"gopls","state":2,"diagnostic_count":4}}}""")
        val after = StatusReducer.applyLsp(start, e.action, e.event)
        assertEquals(4, after.single().diagnosticCount)
        assertEquals(1, after.single().counts?.error)
        val added = StatusReducer.applyLsp(after, EventAction.Created, lsp("""{"type":"lsp_event","payload":{"type":"created","payload":{"type":"state_changed","name":"ts","state":3,"error":"boom"}}}""").event)
        assertEquals(listOf("gopls", "ts"), added.map { it.name })
        assertEquals(LspState.Error, added[1].state); assertEquals("boom", added[1].error)
        assertEquals(listOf("ts"), StatusReducer.applyLsp(added, EventAction.Deleted, lsp("""{"type":"lsp_event","payload":{"type":"deleted","payload":{"type":"state_changed","name":"gopls"}}}""").event).map { it.name })
    }

    @Test fun `the header count is the diagnostics of every server`() {
        val s = WorkspaceStatus(lsps = listOf(LspStatus("a", LspState.Ready, diagnosticCount = 2), LspStatus("b", LspState.Ready, diagnosticCount = 5)))
        assertEquals(7, s.lspErrorCount)
        assertEquals(0, WorkspaceStatus().lspErrorCount)
    }

    @Test fun `an mcp state change shows at once and list changes only move the counts`() {
        val cur = listOf(MCPClientInfo(name = "fs", state = "starting"))
        val up = mcp("""{"type":"mcp_event","payload":{"type":"updated","payload":{"type":"state_changed","name":"fs","state":"connected","tool_count":4}}}""")
        val a = StatusReducer.applyMcp(cur, up.action, up.event)
        assertEquals("connected", a.single().state); assertEquals(4L, a.single().toolCount)
        val tools = mcp("""{"type":"mcp_event","payload":{"type":"updated","payload":{"type":"tools_list_changed","name":"fs","tool_count":6}}}""")
        val b = StatusReducer.applyMcp(a, tools.action, tools.event)
        assertEquals("connected", b.single().state); assertEquals(6L, b.single().toolCount)
        val chan = mcp("""{"type":"mcp_event","payload":{"type":"updated","payload":{"type":"channel_message","name":"fs","channel_message":"hi"}}}""")
        assertEquals(b, StatusReducer.applyMcp(b, chan.action, chan.event))
        val err = mcp("""{"type":"mcp_event","payload":{"type":"updated","payload":{"type":"state_changed","name":"fs","state":"error","error":"exit 1"}}}""")
        assertEquals("exit 1", StatusReducer.applyMcp(b, err.action, err.event).single().error)
    }

    @Test fun `skills are the loaded ones plus failed discoveries named by folder`() {
        val ev = CrushEventDecoder.decode(
            """{"type":"skills_event","payload":{"type":"updated","payload":{"states":[{"name":"ok","path":"/s/ok/SKILL.md","state":0},{"name":"","path":"/s/bad/SKILL.md","state":1,"error":"no frontmatter"}]}}}""",
        ) as CrushEvent.SkillsChanged
        val l = StatusReducer.skills(listOf(SkillInfo(id = "z", name = "zeta"), SkillInfo(id = "ok", name = "ok")), ev.event.states)
        assertEquals(listOf(SkillStatus("ok"), SkillStatus("zeta"), SkillStatus("bad", failed = true)), l)
        assertEquals(emptyList<SkillStatus>(), StatusReducer.skills(emptyList(), emptyList()))
        assertEquals(listOf(SkillStatus("x", true)), StatusReducer.skills(emptyList(), listOf(SkillState(name = "x", state = 1))))
    }

    @Test fun `the branch poll slows down in the background`() {
        assertEquals(5_000, GitBranchPoll.delayMs(true))
        assertEquals(30_000, GitBranchPoll.delayMs(false))
    }

    @Test fun `a burst of requests runs the read at most twice and never in parallel`() = runBlocking {
        val runs = AtomicInteger(); val live = AtomicInteger(); var overlap = false
        val gate = CompletableDeferred<Unit>()
        val c = Coalesced(CoroutineScope(Dispatchers.Default)) {
            if (live.incrementAndGet() > 1) overlap = true
            if (runs.incrementAndGet() == 1) gate.await()
            live.decrementAndGet()
        }
        c.request(); delay(100); repeat(10) { c.request() }
        gate.complete(Unit); delay(300)
        assertEquals(2, runs.get()); assertTrue(!overlap)
        c.request(); delay(200)
        assertEquals(3, runs.get())
    }
}
