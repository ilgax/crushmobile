package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.text
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * Full agent turns against a real crush server whose only provider is an
 * in-process OpenAI-compatible mock (`type completions`, see Crush's
 * docs/config/README.md).
 */
class MockLlmE2ETest {
    private var server: TestCrushServer? = null
    private var llm: MockLlm? = null
    private val scope = testScope()

    @AfterEach
    fun tearDown() {
        scope.cancel(); llm?.close(); server?.close()
    }

    private fun setup(script: (kotlinx.serialization.json.JsonObject, Int) -> MockLlm.Reply): Pair<TestCrushServer, MockLlm> {
        val s = TestCrushServer.create().also { server = it }
        val m = MockLlm(script).also { llm = it }
        s.writeCrushrc(
            """
            provider add mock --type completions --base-url "${m.baseUrl}" --api-key dummy
            model add mock/mock-model --name "Mock Model" --context-window 8000 --default-max-tokens 1000
            model large mock/mock-model
            model small mock/mock-model
            """.trimIndent() + "\n",
        )
        s.start()
        return s to m
    }

    @Test
    fun `prompt streams assistant text and completes with the matching run id`() = runBlocking {
        val (s, _) = setup { _, _ -> MockLlm.Reply.Text("Hello from mock") }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        assertTrue(api.getAgent(ws.id).isReady, "agent not ready; server log:\n${s.log()}")

        val session = api.createSession(ws.id, "e2e")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, runId = "run-text-1", prompt = "say hi")

        val done = probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-text-1" } }
        assertEquals(session.id, done.run.sessionId)
        assertEquals("Hello from mock", done.run.text)
        assertTrue(done.run.error.isNullOrEmpty())

        // Observed on v0.104.0: the final assistant `message` update can arrive *after*
        // run_complete (docs say before), so wait for it rather than assume ordering.
        fun assistantWithText() = probe.seen.filterIsInstance<CrushEvent.MessageChanged>()
            .map { it.message }.filter { it.role == "assistant" && it.text.isNotEmpty() }
        val deadline = System.currentTimeMillis() + 10_000
        while (assistantWithText().isEmpty() && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(50)
        val assistant = assistantWithText()
        assertTrue(assistant.isNotEmpty(), "no assistant message event with text")
        assertEquals("Hello from mock", assistant.last().text)
        assertEquals(done.run.messageId, assistant.last().id)

        val stored = api.listMessages(ws.id, session.id)
        assertEquals(listOf("user", "assistant"), stored.map { it.role })
        assertEquals("Hello from mock", stored.last().text)
        conn.close()
    }

    @Test
    fun `bash tool call raises a permission request that can be granted`() = runBlocking {
        val (s, _) = setup { body, _ ->
            if (hasRole(body, "tool")) MockLlm.Reply.Text("Tool finished")
            else MockLlm.Reply.ToolCall(
                "bash",
                """{"command":"echo mock-tool-ran > tool-out.txt","description":"write marker"}""",
            )
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "perm")
        conn.setCurrentSession(session.id) // permission prompts are routed to the viewed session
        api.sendPrompt(ws.id, session.id, runId = "run-tool-1", prompt = "write the marker file")

        val req = probe.await { it as? CrushEvent.PermissionRequested }.request
        assertEquals("bash", req.toolName)
        assertEquals(session.id, req.sessionId)
        assertEquals("execute", req.action)
        assertTrue(req.params!!.jsonObject["command"]!!.jsonPrimitive.content.contains("tool-out.txt"))
        assertTrue(!Files.exists(s.project.resolve("tool-out.txt")), "tool ran before permission was granted")

        assertTrue(api.grantPermission(ws.id, req, PermissionAction.ALLOW))

        val note = probe.await { it as? CrushEvent.PermissionNotified }.notification
        assertTrue(note.granted)
        val done = probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-tool-1" } }
        assertTrue(done.run.error.isNullOrEmpty(), "run error: ${done.run.error}")
        assertEquals("Tool finished", done.run.text)
        assertEquals("mock-tool-ran", Files.readString(s.project.resolve("tool-out.txt")).trim())

        val stored = api.listMessages(ws.id, session.id)
        val results = stored.flatMap { m -> m.parts.filterIsInstance<ContentPart.ToolResultPart>() }
        assertEquals(1, results.size)
        assertTrue(!results.single().value.isError)
        conn.close()
    }

    @Test
    fun `denied permission does not run the tool`() = runBlocking {
        val (s, _) = setup { body, _ ->
            if (hasRole(body, "tool")) MockLlm.Reply.Text("Understood")
            else MockLlm.Reply.ToolCall("bash", """{"command":"echo nope > denied-out.txt","description":"write"}""")
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "deny")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, "run-deny-1", "do it")
        val req = probe.await { it as? CrushEvent.PermissionRequested }.request
        assertTrue(api.grantPermission(ws.id, req, PermissionAction.DENY))
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-deny-1" } }
        assertTrue(!Files.exists(s.project.resolve("denied-out.txt")))
        conn.close()
    }
}
