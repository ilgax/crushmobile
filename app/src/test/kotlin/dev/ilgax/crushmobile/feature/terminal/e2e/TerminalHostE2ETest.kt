package dev.ilgax.crushmobile.feature.terminal.e2e

import dev.ilgax.crushmobile.api.CrushEvent
import dev.ilgax.crushmobile.api.PermissionAction
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.TerminalResult
import dev.ilgax.crushmobile.domain.terminal.SshTerminalLauncher
import dev.ilgax.crushmobile.domain.terminal.TerminalCallResult
import dev.ilgax.crushmobile.domain.terminal.TerminalHost
import dev.ilgax.crushmobile.feature.terminal.TermuxScreenFactory
import dev.ilgax.crushmobile.transport.KnownHostsVerifier
import dev.ilgax.crushmobile.transport.SshTransport
import dev.ilgax.crushmobile.transport.SshdHarness
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The agent's terminal tool against a real `crush server` (v1.0.0): a mock LLM calls the tool, the server forwards each
 * call as a `terminal_call` event to this client (opened with `terminal_host=1`), the host runs it on a PTY over a real
 * sshd with Termux's emulator holding the screen, and the answers go back through `terminal/result`.
 */
class TerminalHostE2ETest {
    private var server: TestCrushServer? = null
    private var llm: MockLlm? = null
    private var sshd: SshdHarness? = null
    private var transport: SshTransport? = null
    private val scope = testScope()

    @AfterEach
    fun tearDown() {
        scope.cancel(); runCatching { transport?.close() }; runCatching { sshd?.close() }; llm?.close(); server?.close()
    }

    @Test
    fun `the agent starts, reads, writes to and kills a terminal that runs on this device`() = runBlocking {
        val calls = listOf(
            """{"action":"start","command":"printf 'ready\n'; read line; echo got:${'$'}line; sleep 300","wait":false,"description":"interactive demo"}""",
            """{"action":"read","wait_for":"ready","wait_seconds":30}""",
            """{"action":"write","text":"hello","keys":["enter"]}""",
            """{"action":"read","wait_for":"got:hello","wait_seconds":30,"include_scrollback":true}""",
            """{"action":"kill"}""",
        )
        val s = TestCrushServer.create().also { server = it }
        val m = MockLlm { _, i -> if (i < calls.size) MockLlm.Reply.ToolCall("terminal", calls[i], id = "call_term_$i") else MockLlm.Reply.Text("all done") }
            .also { llm = it }
        s.writeCrushrc(
            """
            provider add mock --type completions --base-url "${m.baseUrl}" --api-key dummy
            model add mock/mock-model --name "Mock Model" --context-window 8000 --default-max-tokens 1000
            model large mock/mock-model
            model small mock/mock-model
            """.trimIndent() + "\n",
        )
        s.start()

        val sh = SshdHarness.startOrSkip().also { sshd = it }
        val t = SshTransport(sh.config(), sh.identity(), KnownHostsVerifier(sh.knownHostsLine)).also { transport = it }
        val host = TerminalHost(SshTerminalLauncher(t), TermuxScreenFactory(), scope, workingDir = { s.project.toString() })

        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, permissionMode = "normal", hostTerminals = { true })
        val seen = java.util.concurrent.CopyOnWriteArrayList<CrushEvent>()
        val terminalCalls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val permissions = java.util.concurrent.CopyOnWriteArrayList<dev.ilgax.crushmobile.api.model.PermissionRequest>()
        lateinit var wsId: String
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            conn.events.collect { e ->
                seen += e
                when (e) {
                    is CrushEvent.TerminalCallRequested -> {
                        terminalCalls += e.call.op
                        host.handle(e.call) { id, r: TerminalCallResult ->
                            api.answerTerminal(wsId, conn.clientId, TerminalResult(id, r.content, r.metadata, r.isError.takeIf { it }))
                        }
                    }
                    is CrushEvent.PermissionRequested -> {
                        permissions += e.request
                        scope.launch { api.grantPermission(wsId, e.request, PermissionAction.ALLOW) }
                    }
                    else -> Unit
                }
            }
        }
        val ws = conn.open()
        wsId = ws.id
        val session = api.createSession(ws.id, "terminal")
        conn.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, runId = "run-term-1", prompt = "drive a terminal")

        val deadline = System.currentTimeMillis() + 90_000
        var done: CrushEvent.RunCompleted? = null
        while (done == null && System.currentTimeMillis() < deadline) {
            done = seen.filterIsInstance<CrushEvent.RunCompleted>().firstOrNull { it.run.runId == "run-term-1" }
            if (done == null) Thread.sleep(100)
        }
        assertTrue(done != null, "run did not complete; ops=$terminalCalls\nserver log:\n${s.log()}")
        assertTrue(done!!.run.error.isNullOrEmpty(), "run error: ${done.run.error}")
        assertEquals("all done", done.run.text)

        val results = api.listMessages(ws.id, session.id)
            .flatMap { it.parts }.filterIsInstance<ContentPart.ToolResultPart>().map { it.value }
            .filter { it.name == "terminal" }
        assertEquals(5, results.size, results.joinToString("\n---\n") { it.content })
        assertFalse(results.any { it.isError }, results.joinToString("\n---\n") { it.content })

        val (start, read1, write, read2, kill) = results
        fun meta(r: dev.ilgax.crushmobile.api.model.ToolResult) = Json.parseToJsonElement(r.metadata).jsonObject
        assertTrue("Terminal session 001 started" in start.content, start.content)
        assertEquals("start", meta(start)["action"]!!.jsonPrimitive.content)
        assertEquals("001", meta(start)["session_id"]!!.jsonPrimitive.content)
        assertTrue("\"ready\" is on the screen." in read1.content, read1.content)
        assertTrue("Session 001: running. You hold the keyboard." in read1.content, read1.content)
        assertTrue("<screen>\nready" in read1.content.replace("\r", ""), read1.content)
        assertTrue("Screen is 80 columns by 24 rows" in read1.content, read1.content)
        assertTrue("Sent 5 bytes and 1 keystrokes to terminal session 001" in write.content, write.content)
        assertTrue("\"got:hello\" is on the screen." in read2.content, read2.content)
        assertTrue(Regex("<screen>[\\s\\S]*got:hello[\\s\\S]*</screen>").containsMatchIn(read2.content), read2.content)
        assertTrue(kill.content.startsWith("Session terminated."), kill.content)
        assertTrue("<transcript>" in kill.content && "got:hello" in kill.content, kill.content)
        assertEquals(true, meta(kill)["exited"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(listOf("start", "read", "write", "read", "kill"), terminalCalls.filter { it != "inspect" })
        assertTrue(permissions.any { it.toolName == "terminal" }, "no terminal permission request seen: ${permissions.map { it.toolName }}")
        assertTrue(host.sessions.value.single().exited)
        conn.close()
    }
}
