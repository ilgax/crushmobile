package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.api.model.Message
import dev.ilgax.crushmobile.api.model.text
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlinx.serialization.SerializationException

/**
 * Payloads follow internal/server/events.go `wrapEvent` + internal/proto. The
 * session / message / run_complete / agent_event lines were captured from a
 * live server (see MockLlmE2ETest); the rest are built from the Go
 * struct definitions.
 */
class CrushEventDecoderTest {
    private fun ev(outer: String, action: String, payload: String) =
        """{"type":"$outer","payload":{"type":"$action","payload":$payload}}"""

    private inline fun <reified T : CrushEvent> decode(s: String): T {
        val e = CrushEventDecoder.decode(s)
        assertTrue(e is T, "expected ${T::class.simpleName} but was $e")
        return e as T
    }

    @Test
    fun session() {
        val e = decode<CrushEvent.SessionChanged>(
            ev("session", "created", """{"id":"bdc714a6","parent_session_id":"","title":"Fix the flaky test","message_count":0,"prompt_tokens":0,"completion_tokens":0,"summary_message_id":"","cost":0,"created_at":1794904807,"updated_at":1794904807,"is_busy":false,"attached_clients":0}"""),
        )
        assertEquals(EventAction.Created, e.action)
        assertEquals("Fix the flaky test", e.session.title)
        assertEquals(1794904807L, e.session.createdAt)
        assertFalse(e.session.isBusy)
    }

    @Test
    fun `session with todos and unknown future fields`() {
        val e = decode<CrushEvent.SessionChanged>(
            ev("session", "updated", """{"id":"s","title":"t","cost":0.25,"todos":[{"content":"a","status":"pending","active_form":"doing a"}],"brand_new_field":{"x":1}}"""),
        )
        assertEquals(EventAction.Updated, e.action)
        assertEquals(0.25, e.session.cost)
        assertEquals("doing a", e.session.todos.single().activeForm)
    }

    @Test
    fun `message with all part kinds`() {
        val parts = """[
          {"type":"reasoning","data":{"thinking":"hmm","signature":"sig","started_at":1,"finished_at":2}},
          {"type":"text","data":{"text":"Hello from mock"}},
          {"type":"image_url","data":{"url":"http://x/y.png","detail":"low"}},
          {"type":"binary","data":{"Path":"a.bin","MIMEType":"application/octet-stream","Data":"AAEC"}},
          {"type":"tool_call","data":{"id":"call_1","name":"bash","input":"{\"command\":\"ls\"}","finished":true,"started_at_ms":5}},
          {"type":"tool_result","data":{"tool_call_id":"call_1","name":"bash","content":"ok","metadata":"{}","is_error":false,"finished_at_ms":9}},
          {"type":"finish","data":{"reason":"end_turn","time":1796316690}},
          {"type":"shell_command","data":{"command":"ls","output":"a\n","exit_code":0}},
          {"type":"sub_agent_report","data":{"label":"x","output":"done","model":"p/m"}},
          {"type":"from_the_future","data":{"z":1}}
        ]"""
        val e = decode<CrushEvent.MessageChanged>(
            ev("message", "updated", """{"parts":$parts,"id":"59ba","role":"assistant","session_id":"8190","model":"mock-model","model_name":"Mock Model","provider":"mock","created_at":1796316690,"updated_at":1796316690}"""),
        )
        val m = e.message
        assertEquals("assistant", m.role)
        assertEquals("Mock Model", m.modelName)
        assertEquals(10, m.parts.size)
        assertEquals("hmm", (m.parts[0] as ContentPart.Reasoning).value.thinking)
        assertEquals("Hello from mock", m.text)
        assertEquals("low", (m.parts[2] as ContentPart.ImageUrl).value.detail)
        assertEquals("a.bin", (m.parts[3] as ContentPart.Binary).value.path)
        assertEquals("AAEC", (m.parts[3] as ContentPart.Binary).value.data)
        assertEquals("bash", (m.parts[4] as ContentPart.ToolCallPart).value.name)
        assertTrue((m.parts[4] as ContentPart.ToolCallPart).value.finished == true)
        assertEquals("ok", (m.parts[5] as ContentPart.ToolResultPart).value.content)
        assertEquals("end_turn", (m.parts[6] as ContentPart.FinishPart).value.reason)
        assertEquals("a\n", (m.parts[7] as ContentPart.Shell).value.output)
        assertEquals("done", (m.parts[8] as ContentPart.SubAgent).value.output)
        val unknown = m.parts[9] as ContentPart.Unknown
        assertEquals("from_the_future", unknown.type)
    }

    @Test
    fun `message parts round trip`() {
        val raw = """{"parts":[{"type":"text","data":{"text":"hi"}},{"type":"x","data":{"a":1}}],"id":"1","role":"user","session_id":"s","model":"","provider":"","created_at":0,"updated_at":0}"""
        val m = CrushJson.decodeFromString(Message.serializer(), raw)
        val again = CrushJson.decodeFromString(Message.serializer(), CrushJson.encodeToString(Message.serializer(), m))
        assertEquals(m, again)
    }

    @Test
    fun `message created with empty parts`() {
        val e = decode<CrushEvent.MessageChanged>(
            ev("message", "created", """{"parts":[],"id":"59","role":"assistant","session_id":"81","model":"mock-model","model_name":"Mock Model","provider":"mock","created_at":1,"updated_at":1}"""),
        )
        assertEquals(EventAction.Created, e.action)
        assertTrue(e.message.parts.isEmpty())
    }

    @Test
    fun runComplete() {
        val e = decode<CrushEvent.RunCompleted>(
            ev("run_complete", "updated", """{"session_id":"8190","run_id":"r1","message_id":"59ba","text":"Hello from mock"}"""),
        )
        assertEquals("r1", e.run.runId)
        assertEquals("Hello from mock", e.run.text)
        assertNull(e.run.error)
        assertTrue(e.run.cancelled != true)
        val failed = decode<CrushEvent.RunCompleted>(
            ev("run_complete", "updated", """{"session_id":"s","run_id":"r2","message_id":"m","error":"boom","cancelled":true}"""),
        )
        assertEquals("boom", failed.run.error)
        assertTrue(failed.run.cancelled == true)
    }

    @Test
    fun agentEvent() {
        val e = decode<CrushEvent.AgentNotice>(
            ev("agent_event", "created", """{"type":"agent_finished","message":{"parts":[],"id":"","role":"","session_id":"","model":"","provider":"","created_at":0,"updated_at":0},"session_id":"8190","session_title":"Hello from mock"}"""),
        )
        assertEquals("agent_finished", e.event.type)
        assertEquals("Hello from mock", e.event.sessionTitle)
        val err = decode<CrushEvent.AgentNotice>(
            ev("agent_event", "created", """{"type":"error","message":{"parts":[]},"error":"provider down","run_id":"r1","provider_id":"mock"}"""),
        )
        assertEquals("provider down", err.event.error)
        assertEquals("r1", err.event.runId)
    }

    @Test
    fun reAuthenticateNotification() {
        // internal/server/events.go: a notify.Notification becomes an agent_event whose type is "re_authenticate".
        val e = decode<CrushEvent.AgentNotice>(
            ev("agent_event", "created", """{"type":"re_authenticate","message":{"parts":[]},"provider_id":"openai"}"""),
        )
        assertEquals("re_authenticate", e.event.type)
        assertEquals("openai", e.event.providerId)
    }

    @Test
    fun permissionRequest() {
        val e = decode<CrushEvent.PermissionRequested>(
            ev("permission_request", "created", """{"id":"b8a6","session_id":"bdc7","tool_call_id":"call_8f2b1c","tool_name":"bash","description":"Execute command: go test ./...","action":"execute","params":{"description":"Run the tests","command":"go test ./...","working_dir":"/home/me/src/app","run_in_background":false,"auto_background_after":0},"path":"/home/me/src/app","danger":"deletes files"}"""),
        )
        assertEquals("bash", e.request.toolName)
        assertEquals("deletes files", e.request.danger)
        assertEquals("go test ./...", e.request.params!!.jsonObject["command"]!!.jsonPrimitive.content)
        // The grant body echoes the whole request including params.
        val body = CrushJson.encodeToString(
            dev.ilgax.crushmobile.api.model.PermissionGrant.serializer(),
            dev.ilgax.crushmobile.api.model.PermissionGrant(e.request, "allow"),
        )
        val sent = CrushJson.parseToJsonElement(body).jsonObject
        assertEquals("allow", sent["action"]!!.jsonPrimitive.content)
        assertEquals("go test ./...", sent["permission"]!!.jsonObject["params"]!!.jsonObject["command"]!!.jsonPrimitive.content)
    }

    @Test
    fun `permission request with string params (mcp tool)`() {
        val e = decode<CrushEvent.PermissionRequested>(
            ev("permission_request", "created", """{"id":"1","session_id":"s","tool_call_id":"c","tool_name":"mcp_x_y","description":"d","action":"execute","params":"{\"a\":1}","path":""}"""),
        )
        assertEquals("{\"a\":1}", e.request.params!!.jsonPrimitive.content)
    }

    @Test
    fun permissionNotificationAndMode() {
        val n = decode<CrushEvent.PermissionNotified>(
            ev("permission_notification", "updated", """{"session_id":"s","tool_call_id":"c","granted":true,"denied":false,"cancelled":false}"""),
        )
        assertTrue(n.notification.granted)
        val m = decode<CrushEvent.PermissionModeChanged>(ev("permission_mode_changed", "updated", """{"mode":"yolo"}"""))
        assertEquals("yolo", m.event.mode)
    }

    @Test
    fun questions() {
        val q = decode<CrushEvent.QuestionBatchRequested>(
            ev("question_batch_request", "created", """{"id":"9b2f","session_id":"bdc7","tool_call_id":"call_51d0ae","questions":[{"id":"q1","type":"single_choice","question":"Which database should the tests use?","choices":[{"id":"sqlite","label":"SQLite"},{"id":"postgres","label":"PostgreSQL","description":"slow"}]},{"id":"q2","type":"yes_no","question":"Sure?"}],"confirm_title":"Confirm"}"""),
        )
        assertEquals(2, q.request.questions.size)
        assertEquals("single_choice", q.request.questions[0].type)
        assertEquals("PostgreSQL", q.request.questions[0].choices[1].label)
        assertTrue(q.request.questions[1].choices.isEmpty())
        val n = decode<CrushEvent.QuestionBatchNotified>(ev("question_batch_notification", "deleted", """{"batch_id":"9b2f","session_id":"bdc7"}"""))
        assertEquals("9b2f", n.notification.batchId)
        assertEquals(EventAction.Deleted, n.action)
    }

    @Test
    fun pinentryAndSsh() {
        val p = decode<CrushEvent.PinentryPromptRequested>(
            ev("pinentry_prompt_request", "created", """{"id":"p1","prompt":"Passphrase:","key":{"key_id":"ABCD","holder":"Me"},"kind":"passphrase","retry_count":1,"error":"bad"}"""),
        )
        assertEquals("ABCD", p.request.key?.keyId)
        assertEquals("passphrase", p.request.kind)
        assertEquals(1L, p.request.retryCount)
        val pn = decode<CrushEvent.PinentryPromptNotified>(ev("pinentry_prompt_notification", "deleted", """{"request_id":"p1"}"""))
        assertEquals("p1", pn.notification.requestId)
        val s = decode<CrushEvent.SshPromptRequested>(
            ev("ssh_prompt_request", "created", """{"id":"s1","prompt":"Password:","kind":"password","title":"SSH","message":"host x"}"""),
        )
        assertEquals("password", s.request.kind)
        val sn = decode<CrushEvent.SshPromptNotified>(ev("ssh_prompt_notification", "deleted", """{"request_id":"s1"}"""))
        assertEquals("s1", sn.notification.requestId)
    }

    @Test
    fun fileAndToolProgress() {
        val f = decode<CrushEvent.FileChanged>(
            ev("file", "created", """{"id":"f1","session_id":"s","path":"/a/b.go","content":"package b","version":2,"created_at":1,"updated_at":2}"""),
        )
        assertEquals("/a/b.go", f.file.path)
        assertEquals(2L, f.file.version)
        val t = decode<CrushEvent.ToolProgressed>(
            ev("tool_progress", "updated", """{"session_id":"s","tool_call_id":"call_1","shell_id":"001","output":"line1\n"}"""),
        )
        assertEquals("line1\n", t.progress.output)
        assertEquals("001", t.progress.shellId)
    }

    @Test
    fun lspAndMcp() {
        val l = decode<CrushEvent.LspChanged>(
            ev("lsp_event", "updated", """{"type":"diagnostics_changed","name":"gopls","state":2,"diagnostic_count":3}"""),
        )
        assertEquals("gopls", l.event.name)
        assertEquals(3L, l.event.diagnosticCount)
        val lErr = decode<CrushEvent.LspChanged>(
            ev("lsp_event", "updated", """{"type":"state_changed","name":"gopls","state":3,"error":"crashed"}"""),
        )
        assertEquals("crashed", lErr.event.error)
        // MCPState is text-marshaled: "connected", not a number.
        val m = decode<CrushEvent.McpChanged>(
            ev("mcp_event", "updated", """{"type":"state_changed","name":"github","state":"connected","tool_count":12}"""),
        )
        assertEquals("connected", m.event.state)
        assertEquals(12L, m.event.toolCount)
        val mc = decode<CrushEvent.McpChanged>(
            ev("mcp_event", "updated", """{"type":"channel_message","name":"chat","state":"connected","channel_message":"<channel>hi</channel>"}"""),
        )
        assertEquals("<channel>hi</channel>", mc.event.channelMessage)
    }

    @Test
    fun terminalCallCarriesTheOpAndTheToolsParams() {
        val e = decode<CrushEvent.TerminalCallRequested>(
            ev("terminal_call", "created", """{"id":"call1","client_id":"c1","session_id":"s1","tool_call_id":"tc1","op":"start","params":{"action":"start","command":"ls","wait":false}}"""),
        )
        assertEquals("call1", e.call.id)
        assertEquals("c1", e.call.clientId)
        assertEquals("s1", e.call.sessionId)
        assertEquals("start", e.call.op)
        assertEquals("ls", e.call.params!!.jsonObject["command"]!!.jsonPrimitive.content)
        val cancel = decode<CrushEvent.TerminalCallRequested>(ev("terminal_call", "created", """{"id":"call1","op":"cancel"}"""))
        assertEquals("cancel", cancel.call.op)
    }

    @Test
    fun skillsConfigClientSessionThemeUpdate() {
        val sk = decode<CrushEvent.SkillsChanged>(
            ev("skills_event", "updated", """{"states":[{"name":"jq","path":"crush://skills/jq/SKILL.md","state":0},{"name":"bad","path":"/x","state":1,"error":"parse"}]}"""),
        )
        assertEquals(2, sk.event.states.size)
        assertEquals("parse", sk.event.states[1].error)
        val cc = decode<CrushEvent.ConfigChangedEvent>(ev("config_changed", "updated", """{"workspace_id":"w1"}"""))
        assertEquals("w1", cc.event.workspaceId)
        val cs = decode<CrushEvent.ClientSessionChanged>(ev("client_session", "updated", """{"client_id":"c1","session_id":"s1"}"""))
        assertEquals("c1", cs.clientSession.clientId)
        val th = decode<CrushEvent.HostThemeChanged>(
            ev("host_theme", "updated", """{"workspace_id":"w1","theme":{"name":"Tokyo Night","base":"charmtone-panther","palette":{"primary":"#7aa2f7"},"transparent":true}}"""),
        )
        assertEquals("Tokyo Night", th.state.theme?.name)
        assertEquals("#7aa2f7", th.state.theme?.palette?.get("primary"))
        val cleared = decode<CrushEvent.HostThemeChanged>(ev("host_theme", "deleted", """{"workspace_id":"w1","theme":null}"""))
        assertNull(cleared.state.theme)
        assertEquals(EventAction.Deleted, cleared.action)
        val up = decode<CrushEvent.UpdateAvailableEvent>(
            ev("update_available", "updated", """{"current_version":"v0.105.0","latest_version":"v0.106.0","is_development":false}"""),
        )
        assertEquals("v0.106.0", up.update.latestVersion)
    }

    @Test
    fun unknownAndMalformed() {
        val u = decode<CrushEvent.Unknown>(ev("brand_new_event", "created", """{"a":1}"""))
        assertEquals("brand_new_event", u.type)
        // Known type whose payload no longer matches falls back to Unknown instead of failing the stream.
        val bad = decode<CrushEvent.Unknown>(ev("session", "created", """{"id":["not","a","string"]}"""))
        assertEquals("session", bad.type)
        // No inner envelope.
        assertTrue(CrushEventDecoder.decode("""{"type":"session","payload":"x"}""") is CrushEvent.Unknown)
        assertThrows<SerializationException> { CrushEventDecoder.decode("""{"payload":{}}""") }
        assertThrows<SerializationException> { CrushEventDecoder.decode("not json") }
        assertNotNull(EventAction.Created)
    }
}
