package dev.ilgax.crushmobile.api

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Talks to a real crush v0.104.0 over a unix socket (skipped without CRUSH_BIN). */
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

    @Test
    fun `version and health`() = runBlocking {
        val s = newServer()
        val api = s.api()
        assertEquals("v0.104.0", api.version().version)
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
        ).execute().use { api.mapError(it.code, it.body.string()) }
        assertEquals(404, raw.status)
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
}
