package dev.ilgax.crushmobile.api

import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** Phase 3 routes (D54) against a real crush server and the mock LLM: modes, plan mode, project init, skills and MCP prompts. */
class Phase3E2ETest {
    private var server: TestCrushServer? = null
    private var llm: MockLlm? = null
    private val scope = testScope()

    @AfterEach
    fun tearDown() {
        scope.cancel(); llm?.close(); server?.close()
    }

    private fun setup(
        beforeStart: (TestCrushServer) -> Unit = {},
        script: (kotlinx.serialization.json.JsonObject, Int) -> MockLlm.Reply,
    ): Pair<TestCrushServer, MockLlm> {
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
        beforeStart(s)
        s.start()
        return s to m
    }

    private fun conn(s: TestCrushServer) = WorkspaceConnection(s.api(), s.events(), s.project.toString(), scope, permissionMode = "normal")

    @Test
    fun `switching the permission mode is announced as permission_mode_changed`() = runBlocking {
        val (s, _) = setup { _, _ -> MockLlm.Reply.Text("ok") }
        val api = s.api()
        val c = conn(s)
        val probe = EventProbe(c, scope)
        val ws = c.open()
        for (mode in listOf("yolo", "sysadmin", "normal")) {
            api.setPermissionMode(ws.id, mode)
            val e = probe.await { (it as? CrushEvent.PermissionModeChanged)?.takeIf { e -> e.event.mode == mode } }
            assertEquals(mode, e.event.mode)
        }
        c.close()
    }

    @Test
    fun `plan mode runs the planning agent and its plan carries the ready marker`() = runBlocking {
        val marker = "<!-- CRUSH_PLAN_READY -->"
        val (s, m) = setup { _, idx -> if (idx == 0) MockLlm.Reply.Text("1. Do the thing\n$marker") else MockLlm.Reply.Text("Implemented") }
        val api = s.api()
        val c = conn(s)
        val probe = EventProbe(c, scope)
        val ws = c.open()
        assertEquals("coder", api.getAgent(ws.id).mainAgent)

        api.setMainAgent(ws.id, "plan")
        api.updateAgent(ws.id)
        assertEquals("plan", api.getAgent(ws.id).mainAgent)

        val session = api.createSession(ws.id, "plan")
        c.setCurrentSession(session.id)
        api.sendPrompt(ws.id, session.id, "run-plan-1", "plan a change")
        val plan = probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-plan-1" } }
        assertTrue(plan.run.text.orEmpty().lines().any { it.trim() == marker }, "plan text: ${plan.run.text}")

        // The handoff: back to the coder, then the hidden "Implement the plan." message.
        api.setMainAgent(ws.id, "coder")
        api.updateAgent(ws.id)
        assertEquals("coder", api.getAgent(ws.id).mainAgent)
        api.sendPrompt(ws.id, session.id, "run-plan-2", "Implement the plan.", hidden = true)
        val done = probe.await { (it as? CrushEvent.RunCompleted)?.takeIf { e -> e.run.runId == "run-plan-2" } }
        assertEquals("Implemented", done.run.text)
        assertTrue(m.agentRequests.last().toString().contains("Implement the plan."))
        c.close()
    }

    @Test
    fun `a fresh project needs init, the init prompt is served, and marking it clears the need`() = runBlocking {
        val (s, _) = setup { _, _ -> MockLlm.Reply.Text("ok") }
        val api = s.api()
        val c = conn(s)
        val ws = c.open()
        // An empty folder is not offered an init; one with files is.
        assertEquals(false, api.projectNeedsInit(ws.id))
        Files.writeString(s.project.resolve("main.go"), "package main\n")
        assertTrue(api.projectNeedsInit(ws.id))
        assertTrue(api.projectInitPrompt(ws.id).contains("AGENTS.md"), "init prompt names the context file")
        api.markProjectInitialized(ws.id)
        assertEquals(false, api.projectNeedsInit(ws.id))
        c.close()
    }

    @Test
    fun `user-invocable skills are listed and their body can be read`() = runBlocking {
        val (s, _) = setup(beforeStart = { srv ->
            val dir = Files.createDirectories(srv.home.resolve(".agents/skills/demo-skill"))
            Files.writeString(
                dir.resolve("SKILL.md"),
                "---\nname: demo-skill\ndescription: Does a demo\nuser-invocable: true\n---\nStep one: say hi.\n",
            )
        }) { _, _ -> MockLlm.Reply.Text("ok") }
        val api = s.api()
        val c = conn(s)
        val ws = c.open()
        api.initAgent(ws.id)
        val skill = api.listSkills(ws.id).firstOrNull { it.name == "demo-skill" }
        assertTrue(skill != null, "skills: ${api.listSkills(ws.id).map { it.name }}")
        assertTrue(skill!!.userInvocable)
        val read = api.readSkill(ws.id, skill.id)
        // The body comes base64 encoded (a Go byte slice).
        val body = String(java.util.Base64.getDecoder().decode(read.content))
        assertTrue(body.contains("Step one: say hi."), "content: $body")
        assertEquals("demo-skill", read.result.name)
        c.close()
    }

    @Test
    fun `an MCP server's prompts are listed and rendered with their arguments`() = runBlocking {
        val (s, _) = setup(beforeStart = { srv ->
            val script = srv.root.resolve("mcp_server.py")
            Files.writeString(script, MCP_SERVER)
            Files.writeString(
                srv.project.resolve(".crush.json"),
                """{"mcp":{"demo":{"type":"stdio","command":"python3","args":["$script"]}}}""",
            )
        }) { _, _ -> MockLlm.Reply.Text("ok") }
        val api = s.api()
        val c = conn(s)
        val ws = c.open()
        api.initAgent(ws.id)
        val deadline = System.currentTimeMillis() + 30_000
        var prompts = api.mcpPrompts(ws.id)
        while (prompts.isEmpty() && System.currentTimeMillis() < deadline) { kotlinx.coroutines.delay(250); prompts = api.mcpPrompts(ws.id) }
        assertTrue(prompts.isNotEmpty(), "no prompts; states ${api.mcpStates(ws.id)}; server log:\n${s.log()}")
        val p = prompts.first { it.promptId == "greet" }
        assertEquals("demo", p.clientId)
        assertEquals(listOf("who"), p.arguments.map { it.id })
        assertEquals(true, p.arguments.single().required)
        assertTrue(api.mcpGetPrompt(ws.id, p.clientId, p.promptId, mapOf("who" to "Ada")).contains("Hello Ada"))
        c.close()
    }

    @Test
    fun `repository toggles round trip for an MCP server and a skill`() = runBlocking {
        val (s, _) = setup(beforeStart = { srv ->
            val script = srv.root.resolve("mcp_server.py")
            Files.writeString(script, MCP_SERVER)
            Files.writeString(srv.project.resolve(".crush.json"), """{"mcp":{"demo":{"type":"stdio","command":"python3","args":["$script"]}}}""")
            val dir = Files.createDirectories(srv.home.resolve(".agents/skills/demo-skill"))
            Files.writeString(dir.resolve("SKILL.md"), "---\nname: demo-skill\ndescription: Does a demo\n---\nBody.\n")
        }) { _, _ -> MockLlm.Reply.Text("ok") }
        val api = s.api()
        val c = conn(s)
        val ws = c.open()
        api.initAgent(ws.id)
        suspend fun state(want: String) {
            val deadline = System.currentTimeMillis() + 30_000
            while (api.mcpStates(ws.id)["demo"]?.state != want && System.currentTimeMillis() < deadline) kotlinx.coroutines.delay(250)
            assertEquals(want, api.mcpStates(ws.id)["demo"]?.state, "server log:\n${s.log()}")
        }
        state("connected")

        // Local MCP off: the override is stored and the running client stops; on again records the enabled override.
        api.setMcpDisabled(ws.id, "demo", true)
        assertEquals(listOf("demo"), api.mcpDisabled(ws.id))
        assertEquals(emptyList<String>(), api.mcpEnabled(ws.id))
        state("disabled")
        api.setMcpDisabled(ws.id, "demo", false)
        assertEquals(emptyList<String>(), api.mcpDisabled(ws.id))
        assertEquals(listOf("demo"), api.mcpEnabled(ws.id))
        state("connected")

        // The config flag (Global) is a separate store; the repo override keeps the running client up.
        api.setMcpConfigDisabled(ws.id, "demo", true)
        state("connected")
        assertEquals(emptyList<String>(), api.mcpDisabled(ws.id))

        // Skills: a local disable is an override; enabling a config-disabled one records an enabled override.
        api.setSkillDisabled(ws.id, "demo-skill", true)
        assertEquals(listOf("demo-skill"), api.skillsDisabled(ws.id))
        api.setSkillDisabled(ws.id, "demo-skill", false)
        assertEquals(emptyList<String>(), api.skillsDisabled(ws.id))
        assertEquals(emptyList<String>(), api.skillsEnabled(ws.id))
        api.setSkillConfigDisabled(ws.id, "demo-skill", true)
        api.setSkillDisabled(ws.id, "demo-skill", false)
        assertEquals(listOf("demo-skill"), api.skillsEnabled(ws.id))
        c.close()
    }

    private companion object {
        /** A minimal stdio MCP server: one prompt, `greet`, taking a required `who`. */
        val MCP_SERVER = """
            import sys, json
            def send(m):
                sys.stdout.write(json.dumps(m) + "\n"); sys.stdout.flush()
            for line in sys.stdin:
                line = line.strip()
                if not line: continue
                m = json.loads(line)
                i = m.get("id"); meth = m.get("method")
                if i is None: continue
                if meth == "initialize":
                    res = {"protocolVersion": m["params"]["protocolVersion"], "capabilities": {"prompts": {}}, "serverInfo": {"name": "demo", "version": "1"}}
                elif meth == "prompts/list":
                    res = {"prompts": [{"name": "greet", "description": "Greets someone", "arguments": [{"name": "who", "description": "Who to greet", "required": True}]}]}
                elif meth == "prompts/get":
                    res = {"messages": [{"role": "user", "content": {"type": "text", "text": "Hello " + m["params"]["arguments"]["who"]}}]}
                elif meth == "tools/list":
                    res = {"tools": []}
                elif meth == "resources/list":
                    res = {"resources": []}
                elif meth == "ping":
                    res = {}
                else:
                    send({"jsonrpc": "2.0", "id": i, "error": {"code": -32601, "message": "no"}}); continue
                send({"jsonrpc": "2.0", "id": i, "result": res})
        """.trimIndent() + "\n"
    }
}
