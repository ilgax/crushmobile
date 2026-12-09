package dev.ilgax.crushmobile.api

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Talks to a real crush over a unix socket (skipped without CRUSH_BIN). */
class CrushIntegrationTest {
    private var server: TestCrushServer? = null
    private val scope = testScope()

    @AfterEach
    fun tearDown() {
        scope.cancel()
        server?.close()
    }

    private fun newServer(clientSpawned: Boolean = false) =
        TestCrushServer.create().also { server = it; it.start(clientSpawned) }

    /** A server whose config has a (never contacted) provider: the agent cannot be built without one. */
    private fun newServerWithProvider() = TestCrushServer.create().also {
        server = it
        it.writeCrushrc(
            """
            provider add mock --type completions --base-url "http://127.0.0.1:1/v1" --api-key dummy
            model add mock/mock-model --name "Mock Model" --context-window 8000 --default-max-tokens 1000
            model large mock/mock-model
            model small mock/mock-model
            """.trimIndent() + "\n",
        )
        it.start()
    }

    @Test
    fun `version and health`() = runBlocking {
        val s = newServer()
        val api = s.api()
        assertEquals("v${CrushVersion.VERSION}", api.version().version)
        api.health()
    }

    @Test
    fun `error bodies map to typed exceptions`() = runBlocking {
        val api = newServer().api()
        val ex = assertThrows<WorkspaceNotFoundException> { runBlocking { api.getWorkspace("does-not-exist") } }
        assertEquals(404, ex.status)
        assertTrue(ex.message!!.contains("workspace not found"), ex.message)
        // 404 with a plain-text body (unknown path) is passed through, not a JSON error.
        val raw = server!!.transport().okHttpClient().newCall(
            okhttp3.Request.Builder().url("http://crush/v1/nope").build(),
        ).execute().use { api.mapError(null, it.code, it.body.string()) }
        assertEquals(404, raw.status)
        assertTrue(raw is NotFoundException, "plain-text 404 is not a workspace 404: $raw")
        // The same plain-text body on a workspace route is still not "workspace not found".
        assertTrue(api.mapError(Route.GET_WORKSPACE, 404, "404 page not found") is NotFoundException)
        // A 404 with the workspace message on a non-workspace route is not a workspace 404 either.
        assertTrue(api.mapError(Route.HEALTH, 404, """{"message":"workspace not found"}""") is NotFoundException)
        // 409: no event stream attached yet.
        val ws = api.createWorkspace(server!!.project.toString(), java.util.UUID.randomUUID().toString())
        val cid = java.util.UUID.randomUUID().toString()
        assertThrows<ConflictException> { runBlocking { api.setCurrentSession(ws.id, cid, "") } }
        // 400: malformed client id.
        val bad = assertThrows<CrushApiException> { runBlocking { api.createWorkspace(server!!.project.toString(), "not-a-uuid") } }
        assertTrue(bad.status in 400..500, "status ${bad.status}")
    }

    @Test
    fun `workspace lifecycle - sessions and events over unix socket`() = runBlocking {
        val s = newServer(clientSpawned = true) // auto-close only applies to client-spawned servers
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope)
        val probe = EventProbe(conn, scope)

        val ws = conn.open()
        assertEquals(s.project.toString(), ws.path)
        assertEquals("normal", ws.permissionMode)
        assertEquals(ws.id, api.getWorkspace(ws.id).id)

        val created = api.createSession(ws.id, "first session")
        val ev = probe.await { (it as? CrushEvent.SessionChanged)?.takeIf { e -> e.session.id == created.id } }
        assertEquals(EventAction.Created, ev.action)
        assertEquals("first session", ev.session.title)

        assertTrue(api.listSessions(ws.id).any { it.id == created.id })
        assertEquals(created.id, api.getSession(ws.id, created.id).id)
        assertEquals(emptyList<Any>(), api.listMessages(ws.id, created.id))
        api.getAgent(ws.id) // no provider configured here, so is_ready may be false

        conn.setCurrentSession(created.id)
        probe.await { (it as? CrushEvent.ClientSessionChanged)?.takeIf { e -> e.clientSession.sessionId == created.id } }

        conn.close()
        // Releasing the last client closes the workspace.
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            try { api.getWorkspace(ws.id) } catch (_: WorkspaceNotFoundException) { break }
            check(System.currentTimeMillis() < deadline) { "workspace still open after client delete" }
            kotlinx.coroutines.delay(100)
        }
        // The retired client id is rejected afterwards.
        assertThrows<ConflictException> { runBlocking { api.createWorkspace(s.project.toString(), conn.clientId) } }
        Unit // JUnit ignores non-void test methods
    }

    @Test
    fun `reconnects and re-opens the workspace after the server restarts`() = runBlocking {
        val s = newServer()
        val conn = WorkspaceConnection(
            s.api(), s.events(), s.project.toString(), scope,
            backoffMs = { 200L },
        )
        val probe = EventProbe(conn, scope)
        val first = conn.open()
        val session = s.api().createSession(first.id, "survives restart")

        s.kill()
        s.start() // same HOME => sessions persist on disk; new server => new workspace id

        probe.await(60_000) { it as? CrushEvent.Reconnected }
        val second = conn.workspace.value!!
        assertNotEquals(first.id, second.id)
        assertTrue(s.api().listSessions(second.id).any { it.id == session.id })
        conn.close()
    }

    @Test
    fun `running jobs and lsp diagnostic counts on a fresh workspace`() = runBlocking {
        val s = newServer()
        val api = s.api()
        val ws = api.createWorkspace(s.project.toString(), java.util.UUID.randomUUID().toString())
        val session = api.createSession(ws.id, "jobs")
        // the pinned Crush answers a bare JSON number (not a list): 0 background shells.
        assertEquals(0, api.runningJobs(ws.id, session.id))
        // An LSP that is not configured/started is a 404 "LSP client not found": a NotFoundException,
        // not a workspace 404.
        val ex = assertThrows<NotFoundException> { runBlocking { api.lspDiagnosticCounts(ws.id, "gopls") } }
        assertEquals(404, ex.status)
        assertEquals(Route.LSP_DIAGNOSTIC_COUNTS, ex.route)
        assertTrue(ex.message!!.contains("LSP client not found"), ex.message)
        // Unknown workspace is also 404.
        assertThrows<WorkspaceNotFoundException> { runBlocking { api.runningJobs("does-not-exist", session.id) } }
    }

    @Test
    fun `open inits the agent and agentInit None leaves it alone`() = runBlocking {
        val s = newServerWithProvider()
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope)
        val ws = conn.open()
        assertTrue(api.getAgent(ws.id).isReady, "agent not ready after open(); server log:\n${s.log()}")
        conn.close()

        server?.close()
        val s2 = newServerWithProvider()
        val conn2 = WorkspaceConnection(s2.api(), s2.events(), s2.project.toString(), scope, agentInit = AgentInit.None)
        val ws2 = conn2.open()
        assertTrue(!s2.api().getAgent(ws2.id).isReady)
        conn2.close()
    }

    @Test
    fun `re-open after the workspace is gone re-inits the agent`() = runBlocking {
        val s = newServerWithProvider()
        val conn = WorkspaceConnection(s.api(), s.events(), s.project.toString(), scope, backoffMs = { 200L })
        val probe = EventProbe(conn, scope)
        val first = conn.open()
        assertTrue(s.api().getAgent(first.id).isReady)

        s.kill()
        s.start()

        probe.await(60_000) { it as? CrushEvent.Reconnected }
        val second = conn.workspace.value!!
        assertNotEquals(first.id, second.id)
        assertTrue(s.api().getAgent(second.id).isReady, "agent not re-initialised; server log:\n${s.log()}")
        conn.close()
    }

    @Test
    fun `unknown session is not a workspace 404`() = runBlocking {
        val s = newServer()
        val api = s.api()
        val ws = api.createWorkspace(s.project.toString(), java.util.UUID.randomUUID().toString())
        // the pinned Crush answers an unknown session with 500 {"message":"sql: no rows in result set"}
        // (handleError has no mapping for it), so there is no 404 to type; it must at least not be
        // mistaken for a missing workspace.
        val ex = assertThrows<CrushApiException> { runBlocking { api.getSession(ws.id, "nope") } }
        assertEquals(500, ex.status)
        assertTrue(ex !is WorkspaceNotFoundException && ex !is NotFoundException, "$ex")
        assertTrue(ex.message!!.contains("no rows"), ex.message)
    }

    @Test
    fun `reconnect does not re-open the workspace on non-workspace 404s`() = runBlocking {
        val s = newServerWithProvider()
        val api = s.api()
        val conn = WorkspaceConnection(api, s.events(), s.project.toString(), scope, backoffMs = { 100L })
        val ws = conn.open()
        // withWorkspace re-opens only on WorkspaceNotFoundException: a NotFoundException passes through.
        assertThrows<NotFoundException> {
            runBlocking { conn.withWorkspace { api.lspDiagnosticCounts(it, "gopls") } }
        }
        assertEquals(ws.id, conn.workspace.value!!.id)
        assertEquals(WorkspaceConnection.State.Connected, conn.state.value)
        // ... while a real workspace 404 does re-open (server restarted: the old id is unknown).
        s.kill()
        s.start()
        val deadline = System.currentTimeMillis() + 60_000
        while (conn.workspace.value?.id.let { it == null || it == ws.id }) {
            check(System.currentTimeMillis() < deadline) { "workspace not re-opened" }
            kotlinx.coroutines.delay(100)
        }
        conn.close()
    }
}
