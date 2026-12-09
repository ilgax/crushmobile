package dev.ilgax.crushmobile.api

import dev.ilgax.crushmobile.transport.KnownHostsVerifier
import dev.ilgax.crushmobile.transport.SshTransport
import dev.ilgax.crushmobile.transport.SshdHarness
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The same API flow as CrushIntegrationTest, but through an SSH
 * direct-streamlocal channel to a real sshd, i.e. exactly the production path
 * (no local TCP port-forward). Skipped without CRUSH_BIN or sshd.
 */
class SshE2ETest {
    private var crush: TestCrushServer? = null
    private var sshd: SshdHarness? = null
    private var ssh: SshTransport? = null
    private val scope = testScope()

    @AfterEach
    fun tearDown() {
        scope.cancel(); ssh?.close(); sshd?.close(); crush?.close()
    }

    private fun setup(): SshTransport {
        val c = TestCrushServer.create().also { crush = it; it.start() }
        val d = SshdHarness.startOrSkip().also { sshd = it }
        return SshTransport(
            d.config(remoteSocketPath = c.socket.toString()),
            d.identity(),
            KnownHostsVerifier(d.knownHostsLine),
        ).also { ssh = it }
    }

    @Test
    fun `api and event stream through an ssh tunnel`() = runBlocking {
        val t = setup()
        val api = CrushApi(t.okHttpClient())
        assertEquals("v${CrushVersion.VERSION}", api.version().version)
        api.health()

        val conn = WorkspaceConnection(api, CrushEvents(t.okHttpClient()), crush!!.project.toString(), scope)
        val probe = EventProbe(conn, scope)
        val ws = conn.open()
        val created = api.createSession(ws.id, "over ssh")
        val ev = probe.await { (it as? CrushEvent.SessionChanged)?.takeIf { e -> e.session.id == created.id } }
        assertEquals(EventAction.Created, ev.action)
        assertTrue(api.listSessions(ws.id).any { it.id == created.id })
        conn.setCurrentSession(created.id)
        conn.close()
        assertTrue(t.isSessionConnected, "ssh session should stay up for further use")
    }

    @Test
    fun `exec on the ssh session sees the crush socket`() {
        val t = setup()
        t.openExec("test -S ${crush!!.socket} && echo socket-present").use { e ->
            assertEquals("socket-present", e.stdout.readBytes().decodeToString().trim())
            assertEquals(0, e.waitForExit(10_000))
        }
        t.openExec("cat; echo done", pty = false).use { e ->
            e.stdin.write("ping\n".toByteArray()); e.stdin.close()
            assertEquals("ping\ndone\n", e.stdout.readBytes().decodeToString())
        }
    }
}
