package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.SelectedModel
import dev.ilgax.crushmobile.api.model.text
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
            model add mock/mock-model-2 --name "Mock Model 2" --context-window 8000 --default-max-tokens 1000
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

        // Observed on the pinned tag: the final assistant `message` update can arrive *after*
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

        // The server also announces a notification for the request itself (granted=false); wait for the grant.
        val note = probe.await { (it as? CrushEvent.PermissionNotified)?.takeIf { e -> e.notification.granted } }.notification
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

    @Test
    fun `session model pin applies to the next turn only for that session`() = runBlocking {
        val models = java.util.Collections.synchronizedList(mutableListOf<String>())
        val (s, _) = setup { body, _ ->
            models += body["model"]!!.jsonPrimitive.content
            MockLlm.Reply.Text("ok")
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal", agentInit = AgentInit.None)
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        assertTrue(!api.getAgent(ws.id).isReady, "the pinned Crush builds the agent only on POST /agent/init")
        assertThrows<CrushApiException> { runBlocking { api.setSessionModel(ws.id, "x", SelectedModel("mock-model", "mock")) } }
        api.initAgent(ws.id)
        val session = api.createSession(ws.id, "pin")
        val other = api.createSession(ws.id, "other")

        // A fresh session runs on the default and reports no running jobs.
        assertEquals(0, api.runningJobs(ws.id, session.id))
        api.setSessionModel(ws.id, session.id, SelectedModel(model = "mock-model-2", provider = "mock"))

        fun modelOf(info: kotlinx.serialization.json.JsonElement?) = info!!.jsonObject["model"]!!.jsonPrimitive.content
        assertEquals("mock-model-2", modelOf(api.getAgentSession(ws.id, session.id).modelCfg))
        assertEquals("mock-model", modelOf(api.getAgentSession(ws.id, other.id).modelCfg))
        assertEquals("mock-model", modelOf(api.getAgent(ws.id).modelCfg)) // workspace default unchanged

        api.sendPrompt(ws.id, session.id, "run-pin-1", "hi")
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-pin-1" } }
        api.sendPrompt(ws.id, other.id, "run-pin-2", "hi")
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-pin-2" } }
        assertEquals("mock-model-2", models.first(), "requests: $models")
        assertEquals("mock-model", models.last(), "requests: $models")

        // An unbuildable selection is rejected and leaves the pin alone.
        val bad = assertThrows<CrushApiException> {
            runBlocking { api.setSessionModel(ws.id, session.id, SelectedModel(model = "nope", provider = "nope")) }
        }
        assertTrue(bad.status >= 400, "status ${bad.status}")
        assertEquals("mock-model-2", modelOf(api.getAgentSession(ws.id, session.id).modelCfg))
        conn.close()
    }

    @Test
    fun `session settings routes rename, note and auto-approve work against v0105`() = runBlocking {
        val (s, _) = setup { _, _ -> MockLlm.Reply.Text("ok") }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal", agentInit = AgentInit.None)
        val ws = conn.open()
        api.initAgent(ws.id)
        val session = api.createSession(ws.id, "before")
        assertEquals("after", api.renameSession(ws.id, session.id, "after").title)
        assertEquals("after", api.getSession(ws.id, session.id).title)
        api.addSessionNote(ws.id, session.id, "remember this")
        api.autoApproveSession(ws.id, session.id)
        conn.close()
    }

    @Test
    fun `a prompt sent while a run is active is queued, listed and can be cleared`() = runBlocking {
        val (s, m) = setup { _, idx -> if (idx == 0) { Thread.sleep(2500); MockLlm.Reply.Text("first") } else MockLlm.Reply.Text("later") }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "queue")
        conn.setCurrentSession(session.id)
        assertEquals(emptyList<String>(), api.queuedPrompts(ws.id, session.id))

        api.sendPrompt(ws.id, session.id, "run-q-1", "first prompt")
        val until = System.currentTimeMillis() + 10_000
        while (!api.getAgentSession(ws.id, session.id).isBusy && System.currentTimeMillis() < until) kotlinx.coroutines.delay(50)
        api.sendPrompt(ws.id, session.id, "run-q-2", "second prompt")
        val deadline = System.currentTimeMillis() + 10_000
        while (api.queuedPrompts(ws.id, session.id).isEmpty() && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(50)
        assertEquals(listOf("second prompt"), api.queuedPrompts(ws.id, session.id))
        assertEquals(1, api.queuedPromptCount(ws.id, session.id))

        api.clearPromptQueue(ws.id, session.id)
        assertEquals(emptyList<String>(), api.queuedPrompts(ws.id, session.id))
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-q-1" } }
        kotlinx.coroutines.delay(500)
        assertEquals(1, m.agentRequests.size, "the cleared prompt never ran")

        // The history route lists what the user sent in this session.
        val hist = api.sessionUserMessages(ws.id, session.id)
        assertTrue(hist.isNotEmpty())
        assertTrue(api.allUserMessages(ws.id).isNotEmpty())
        conn.close()
    }

    /** Turn one: a slow first step ending in an `ls` call, then a second step (the one a folded prompt joins), then any later turn. */
    private fun twoStepScript(body: kotlinx.serialization.json.JsonObject, idx: Int): MockLlm.Reply = when (idx) {
        0 -> { Thread.sleep(2500); MockLlm.Reply.ToolCall("ls", """{"path":"."}""", id = "call_ls_steer") }
        1 -> MockLlm.Reply.Text("first turn done")
        else -> MockLlm.Reply.Text("second turn done")
    }

    private suspend fun waitBusy(api: CrushApi, wsId: String, sid: String) {
        val until = System.currentTimeMillis() + 10_000
        while (!api.getAgentSession(wsId, sid).isBusy && System.currentTimeMillis() < until) kotlinx.coroutines.delay(50)
    }

    @Test
    fun `a prompt without run id sent mid-turn is folded into the running turn (D67)`() = runBlocking {
        val (s, m) = setup(::twoStepScript)
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "steer")
        conn.setCurrentSession(session.id)

        api.sendPrompt(ws.id, session.id, "run-steer-1", "first prompt")
        waitBusy(api, ws.id, session.id)
        api.sendPrompt(ws.id, session.id, null, "please also mention steering")

        val done = probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-steer-1" } }
        assertEquals("first turn done", done.run.text)
        kotlinx.coroutines.delay(1500)

        // One turn, two model steps; the follow-up reached the model in the second one, framed as mid-turn input.
        assertEquals(1, probe.seen.filterIsInstance<CrushEvent.RunCompleted>().count { it.run.sessionId == session.id })
        assertEquals(2, m.agentRequests.size, "the folded prompt did not start another turn")
        assertTrue(!m.agentRequests[0].toString().contains("please also mention steering"))
        assertTrue(m.agentRequests[1].toString().contains("please also mention steering"))
        assertTrue(m.agentRequests[1].toString().contains("while you were working"))
        assertEquals(emptyList<String>(), api.queuedPrompts(ws.id, session.id))

        // The chat shows the user's own words: the model-only note is stored apart from the text.
        val users = api.listMessages(ws.id, session.id).filter { it.role == "user" }
        assertEquals(listOf("first prompt", "please also mention steering"), users.map { it.text })
        conn.close()
    }

    @Test
    fun `a prompt with a run id sent mid-turn still runs as its own turn`() = runBlocking {
        val (s, m) = setup(::twoStepScript)
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "queue-run-id")
        conn.setCurrentSession(session.id)

        api.sendPrompt(ws.id, session.id, "run-own-1", "first prompt")
        waitBusy(api, ws.id, session.id)
        api.sendPrompt(ws.id, session.id, "run-own-2", "queued prompt")

        val second = probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-own-2" } }
        val completed = probe.seen.filterIsInstance<CrushEvent.RunCompleted>()
        // The server may publish the first turn's run_complete after the queued turn's (it owes it when the recursive run returns).
        assertEquals(setOf("run-own-1", "run-own-2"), completed.map { it.run.runId }.toSet(), "each prompt has its own run_complete")
        assertEquals(2, completed.size)
        val first = completed.first { it.run.runId == "run-own-1" }
        assertEquals("first turn done", first.run.text)
        assertEquals("second turn done", second.run.text)
        assertEquals(3, m.agentRequests.size)
        assertTrue(!m.agentRequests[1].toString().contains("queued prompt"), "not folded into the first turn")
        assertTrue(m.agentRequests[2].toString().contains("queued prompt"))
        assertTrue(!m.agentRequests[2].toString().contains("while you were working"))
        conn.close()
    }

    @Test
    fun `the todos tool fills the session's todo list`() = runBlocking {
        val (s, _) = setup { body, _ ->
            if (hasRole(body, "tool")) MockLlm.Reply.Text("planned")
            else MockLlm.Reply.ToolCall(
                "todos",
                """{"todos":[{"content":"Write","status":"completed","active_form":"Writing"},{"content":"Test","status":"in_progress","active_form":"Testing"},{"content":"Ship","status":"pending","active_form":"Shipping"}]}""",
            )
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "yolo")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "todos")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, "run-todo-1", "plan it")
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-todo-1" } }
        val todos = api.getSession(ws.id, session.id).todos
        assertEquals(listOf("completed", "in_progress", "pending"), todos.map { it.status })
        assertEquals("Testing", todos[1].activeForm)
        val live = probe.seen.filterIsInstance<CrushEvent.SessionChanged>().lastOrNull { it.session.todos.isNotEmpty() }
        assertTrue(live != null, "the todos arrive on session events")
        conn.close()
    }

    @Test
    fun `question answers carry notes and the fill-in text to the model`() = runBlocking {
        val seenResults = java.util.concurrent.CopyOnWriteArrayList<String>()
        val (s, _) = setup { body, _ ->
            if (hasRole(body, "tool")) {
                seenResults += body.toString()
                MockLlm.Reply.Text("thanks")
            } else MockLlm.Reply.ToolCall(
                "question",
                """{"questions":[{"id":"q1","type":"single_choice","label":"Colour","question":"Which colour?","description":"Pick one.","choices":[{"id":"red","label":"Red","description":"warm"},{"id":"blue","label":"Blue"}]}]}""",
            )
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "yolo")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "ask")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, "run-ask-1", "ask me")
        val req = probe.await { it as? CrushEvent.QuestionBatchRequested }.request
        val q = req.questions.single()
        assertEquals("Colour", q.label)
        assertEquals("warm", q.choices.first().description)
        assertTrue(api.answerQuestions(ws.id, dev.ilgax.crushmobile.api.model.QuestionAnswer(req.id, listOf(
            dev.ilgax.crushmobile.api.model.QuestionResponse(
                requestId = q.id, selectedIds = emptyList(), fillInText = "teal please", notes = mapOf("_question" to "mind the contrast"),
            ),
        ))))
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-ask-1" } }
        val result = seenResults.joinToString()
        assertTrue("teal please" in result, "fill-in text reached the model: $result")
        assertTrue("mind the contrast" in result, "note reached the model: $result")
        conn.close()
    }

    @Test
    fun `attachments reach the model and are stored with the user message`() = runBlocking {
        val (s, m) = setup { _, _ -> MockLlm.Reply.Text("seen") }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "att")
        conn.setCurrentSession(session.id)
        val b64 = java.util.Base64.getEncoder()
        val note = dev.ilgax.crushmobile.api.model.Attachment(
            filePath = "paste_1.txt", fileName = "paste_1.txt", mimeType = "text/plain; charset=utf-8",
            content = b64.encodeToString("secret-attachment-text".toByteArray()),
        )
        val png = dev.ilgax.crushmobile.api.model.Attachment(
            filePath = "pic.png", fileName = "pic.png", mimeType = "image/png", content = b64.encodeToString(byteArrayOf(1, 2, 3, 4)),
        )
        api.sendPrompt(ws.id, session.id, "run-att-1", "look at these", listOf(note, png))
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-att-1" } }
        assertTrue(m.agentRequests.first().toString().contains("secret-attachment-text"), "the text attachment is in the model request")
        val user = api.listMessages(ws.id, session.id).first { it.role == "user" }
        val bins = user.parts.filterIsInstance<ContentPart.Binary>().map { it.value }
        assertEquals(listOf("paste_1.txt", "pic.png"), bins.map { it.path })
        assertEquals(b64.encodeToString(byteArrayOf(1, 2, 3, 4)), bins[1].data)
        conn.close()
    }

    @Test
    fun `a written file shows up in the session history and file events`() = runBlocking {
        val target = java.io.File(java.nio.file.Files.createTempDirectory("proj").toFile(), "x.txt")
        val (s, _) = setup { body, _ ->
            if (hasRole(body, "tool")) MockLlm.Reply.Text("written")
            else MockLlm.Reply.ToolCall("write", """{"file_path":"${s0(target)}","content":"one\ntwo\n"}""")
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "yolo")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "files")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, "run-file-1", "write it")
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-file-1" } }
        val deadline = System.currentTimeMillis() + 10_000
        while (probe.seen.none { it is CrushEvent.FileChanged } && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(50)
        assertTrue(probe.seen.any { it is CrushEvent.FileChanged }, "a file event arrived")
        val history = api.sessionHistory(ws.id, session.id)
        assertTrue(history.any { it.path.endsWith("x.txt") }, "history lists the file: $history")
        conn.close()
    }

    @Test
    fun `a dispatched sub-agent runs in a child session whose messages stream and which reports back`() = runBlocking {
        val (s, _) = setup { body, _ ->
            val text = body.toString()
            when {
                // the parent, first turn: dispatch a sub-agent
                !hasRole(body, "tool") && !text.contains("inspect the folder") ->
                    MockLlm.Reply.ToolCall("agent_dispatch", """{"prompt":"inspect the folder","label":"scan"}""", id = "call_agent_1")
                // the sub-agent, first turn: list the folder
                !hasRole(body, "tool") -> MockLlm.Reply.ToolCall("ls", """{"path":"."}""", id = "call_ls_1")
                // the sub-agent after its tool result
                text.contains("call_ls_1") && !text.contains("call_agent_1") -> MockLlm.Reply.Text("the folder is fine")
                else -> MockLlm.Reply.Text("noted")
            }
        }
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "yolo")
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val session = api.createSession(ws.id, "agents")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, "run-sub-1", "go")
        probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-sub-1" } }
        val parent = api.listMessages(ws.id, session.id)
        val assistant = parent.first { m -> m.parts.any { it is ContentPart.ToolCallPart && it.value.name == "agent_dispatch" } }
        val childId = assistant.id + "$$" + "call_agent_1"
        val deadline = System.currentTimeMillis() + 20_000
        var child = emptyList<dev.ilgax.crushmobile.api.model.Message>()
        while (System.currentTimeMillis() < deadline) {
            child = api.listMessages(ws.id, childId)
            val reported = api.listMessages(ws.id, session.id).any { m -> m.parts.any { it is ContentPart.SubAgent } }
            if (child.any { m -> m.parts.any { it is ContentPart.ToolCallPart && it.value.name == "ls" } } && reported) break
            kotlinx.coroutines.delay(200)
        }
        assertTrue(child.any { m -> m.parts.any { it is ContentPart.ToolCallPart && it.value.name == "ls" } }, "the child session has the ls call: $child")
        val report = api.listMessages(ws.id, session.id).flatMap { it.parts }.filterIsInstance<ContentPart.SubAgent>().first().value
        assertTrue(report.label.endsWith("scan"), "the report names the sub-agent: ${report.label}")
        assertTrue(probe.seen.filterIsInstance<CrushEvent.MessageChanged>().any { it.message.sessionId == childId }, "child messages arrive as events")
        conn.close()
    }

    private fun s0(f: java.io.File) = f.absolutePath.replace("\\", "\\\\")
}
