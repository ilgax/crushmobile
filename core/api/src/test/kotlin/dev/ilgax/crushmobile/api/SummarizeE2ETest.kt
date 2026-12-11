package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.ContentPart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Summarize with instructions, preview, accept, discard and undo against a real crush server whose only provider is the
 * in-process mock. The mock answers the checkpoint request with its fixed text ("Mock title"), so what these tests pin is
 * the wire behaviour: what the server stores, what it sends to the model, and which errors it answers.
 */
class SummarizeE2ETest {
    private var server: TestCrushServer? = null
    private var llm: MockLlm? = null
    private val scope = testScope()

    @AfterEach
    fun tearDown() {
        scope.cancel(); llm?.close(); server?.close()
    }

    private class Env(val s: TestCrushServer, val llm: MockLlm, val api: CrushApi, val conn: WorkspaceConnection, val ws: String, val sid: String)

    private fun setup(): Env {
        val s = TestCrushServer.create().also { server = it }
        val m = MockLlm { _, _ -> MockLlm.Reply.Text("Reply " + "lorem ipsum ".repeat(120)) }.also { llm = it }
        s.writeCrushrc(
            """
            provider add mock --type completions --base-url "${m.baseUrl}" --api-key dummy
            model add mock/mock-model --name "Mock Model" --context-window 8000 --default-max-tokens 1000
            model large mock/mock-model
            model small mock/mock-model
            """.trimIndent() + "\n",
        )
        s.start()
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val ws = runBlocking { conn.open() }
        val session = runBlocking { api.createSession(ws.id, "summarize") }
        runBlocking { conn.setCurrentSession(session.id) }
        return Env(s, m, api, conn, ws.id, session.id)
    }

    /** A long conversation, so the server finds something older than its kept tail to replace. */
    private fun Env.talk(turns: Int = 5) = runBlocking {
        val probe = EventProbe(conn, scope)
        repeat(turns) { i ->
            api.sendPrompt(ws, sid, "run-$i", "question $i " + "dolor sit amet ".repeat(120))
            probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-$i" } }
        }
    }

    private fun Env.messages() = runBlocking { api.listMessages(ws, sid) }
    private fun Env.session() = runBlocking { api.getSession(ws, sid) }
    private fun Env.checkpoints() = messages().filter { it.isSummaryMessage == true }

    @Test
    fun `preview then discard leaves the session untouched`() = runBlocking {
        val e = setup(); e.talk()
        val before = e.session()
        assertEquals("", before.summaryMessageId)

        val p = e.api.previewSummarize(e.ws, e.sid)
        assertFalse(p.isEmpty, "server log:\n${e.s.log()}")
        assertTrue(p.replaced > 0 && p.promptTokens >= 0)
        assertTrue(p.text.isNotBlank())
        // a preview writes the checkpoint row but the session does not adopt it
        assertEquals("", e.session().summaryMessageId)
        assertTrue(e.checkpoints().any { it.id == p.checkpointId })

        e.api.discardSummarizePreview(e.ws, e.sid, p.checkpointId)
        assertEquals("", e.session().summaryMessageId)
        assertTrue(e.checkpoints().none { it.id == p.checkpointId }, "discarded checkpoint still listed")
        e.conn.close()
    }

    @Test
    fun `preview then accept adopts exactly that checkpoint and undo restores the session`() = runBlocking {
        val e = setup(); e.talk()
        val p = e.api.previewSummarize(e.ws, e.sid)
        assertFalse(p.isEmpty, "server log:\n${e.s.log()}")

        e.api.acceptSummarizePreview(e.ws, e.sid, p)
        assertEquals(p.checkpointId, e.session().summaryMessageId)

        // a checkpoint that is in use cannot be discarded afterwards
        assertThrows<CrushApiException> { runBlocking { e.api.discardSummarizePreview(e.ws, e.sid, p.checkpointId) } }

        e.api.undoSummarize(e.ws, e.sid)
        assertEquals("", e.session().summaryMessageId)
        assertTrue(e.checkpoints().none { it.id == p.checkpointId })
        // nothing left to undo: the server says so
        val err = assertThrows<CrushApiException> { runBlocking { e.api.undoSummarize(e.ws, e.sid) } }
        assertTrue(err.message!!.contains("no compaction to undo"), err.message)
        e.conn.close()
    }

    @Test
    fun `instructions reach the model for a direct summarize and for a preview`() = runBlocking {
        val e = setup(); e.talk()
        val titles = e.llm.plainRequests.size

        e.api.summarizeSession(e.ws, e.sid, "FOCUS-ON-THE-FAILING-TESTS")
        assertTrue(e.session().summaryMessageId.isNotBlank(), "server log:\n${e.s.log()}")
        val sent = e.llm.plainRequests.drop(titles).map { it.toString() }
        assertTrue(sent.any { "FOCUS-ON-THE-FAILING-TESTS" in it }, "no checkpoint request carried the instructions")

        e.api.undoSummarize(e.ws, e.sid)
        val before = e.llm.plainRequests.size
        val p = e.api.previewSummarize(e.ws, e.sid, "PREVIEW-EMPHASIS-42")
        assertFalse(p.isEmpty)
        assertTrue(e.llm.plainRequests.drop(before).any { "PREVIEW-EMPHASIS-42" in it.toString() })
        e.api.discardSummarizePreview(e.ws, e.sid, p.checkpointId)

        // without instructions the default summarization carries none of them
        val plainBefore = e.llm.plainRequests.size
        e.api.summarizeSession(e.ws, e.sid)
        assertTrue(e.llm.plainRequests.drop(plainBefore).none { "FOCUS-ON-THE-FAILING-TESTS" in it.toString() })
        e.conn.close()
    }

    @Test
    fun `a session with nothing worth summarizing previews as empty`() = runBlocking {
        val e = setup()
        assertTrue(e.api.previewSummarize(e.ws, e.sid).isEmpty)
        val err = assertThrows<CrushApiException> { runBlocking { e.api.undoSummarize(e.ws, e.sid) } }
        assertTrue(err.message!!.contains("no compaction to undo"))
        // accepting an empty preview is a client error, not a crash
        assertThrows<CrushApiException> { runBlocking { e.api.acceptSummarizePreview(e.ws, e.sid, e.api.previewSummarize(e.ws, e.sid)) } }
        e.conn.close()
    }

    @Test
    fun `a summarize notification pair frames the compaction`() = runBlocking {
        val e = setup(); e.talk()
        val probe = EventProbe(e.conn, scope)
        e.api.summarizeSession(e.ws, e.sid, "x")
        val first = probe.await { (it as? CrushEvent.AgentNotice)?.takeIf { n -> n.event.type == "summarize" && n.event.done != true } }
        assertTrue(first.event.progress!!.startsWith("Compacting"), first.event.progress)
        assertEquals(e.sid, first.event.sessionId)
        val last = probe.await { (it as? CrushEvent.AgentNotice)?.takeIf { n -> n.event.type == "summarize" && n.event.done == true } }
        assertTrue(!last.event.progress.isNullOrBlank())
        e.conn.close()
    }
}
