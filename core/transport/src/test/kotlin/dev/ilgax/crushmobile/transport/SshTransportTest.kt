package dev.ilgax.crushmobile.transport

import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.net.StandardProtocolFamily
import kotlin.concurrent.thread

/** SSH transport against a real sshd and a tiny HTTP responder on a unix socket. */
class SshTransportTest {
    private var sshd: SshdHarness? = null
    private var transport: SshTransport? = null
    private var server: ServerSocketChannel? = null
    private var dir: Path? = null

    @AfterEach
    fun tearDown() {
        transport?.close(); sshd?.close(); server?.close(); dir?.toFile()?.deleteRecursively()
    }

    /** Minimal HTTP/1.1 server answering every request with its request line as body. */
    private fun startHttpOnUnix(): Path {
        val d = Files.createTempDirectory("sock-test").also { dir = it }
        val path = d.resolve("s.sock")
        val srv = ServerSocketChannel.open(StandardProtocolFamily.UNIX).also { server = it }
        srv.bind(UnixDomainSocketAddress.of(path))
        thread(isDaemon = true) {
            while (srv.isOpen) {
                val ch = try { srv.accept() } catch (_: IOException) { return@thread }
                thread(isDaemon = true) {
                    ch.use {
                        val acc = StringBuilder()
                        val buf = ByteBuffer.allocate(4096)
                        while (true) {
                            buf.clear()
                            if (ch.read(buf) < 0) return@thread
                            acc.append(String(buf.array(), 0, buf.position()))
                            while (acc.contains("\r\n\r\n")) {
                                val end = acc.indexOf("\r\n\r\n") + 4
                                val reqLine = acc.substring(0, acc.indexOf("\r\n"))
                                acc.delete(0, end)
                                val body = "echo:$reqLine"
                                val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body"
                                ch.write(ByteBuffer.wrap(resp.toByteArray()))
                            }
                        }
                    }
                }
            }
        }
        return path
    }

    private fun get(t: CrushTransport, p: String): Response =
        t.okHttpClient().newCall(Request.Builder().url("$TRANSPORT_BASE_URL$p").build()).execute()

    @Test
    fun `http over direct-streamlocal channels`() {
        val sock = startHttpOnUnix()
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val t = SshTransport(s.config(sock.toString()), s.identity(), KnownHostsVerifier(s.knownHostsLine)).also { transport = it }
        repeat(3) { i ->
            get(t, "/v1/x$i").use { assertEquals("echo:GET /v1/x$i HTTP/1.1", it.body.string()) }
        }
    }

    @Test
    fun `exec with and without pty`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val t = SshTransport(s.config(), s.identity(), AcceptAnyHostKeyVerifier).also { transport = it }
        t.openExec("echo hello; echo oops 1>&2; exit 3").use { e ->
            assertEquals("hello\n", e.stdout.readBytes().decodeToString())
            assertEquals("oops\n", e.stderr.readBytes().decodeToString())
            assertEquals(3, e.waitForExit(10_000))
        }
        t.openExec("tty", pty = true).use { e ->
            val out = e.stdout.readBytes().decodeToString()
            assertTrue(out.startsWith("/dev/"), out)
            assertEquals(0, e.waitForExit(10_000))
        }
    }

    @Test
    fun `strict known hosts rejects unknown and changed keys`() {
        val s = SshdHarness.startOrSkip().also { sshd = it }
        for (known in listOf("", "[127.0.0.1]:${s.port} ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl")) {
            val t = SshTransport(s.config(), s.identity(), KnownHostsVerifier(known))
            try {
                val ex = assertThrows<IOException> { t.openExec("true") }
                assertNotNull(ex.message)
            } finally { t.close() }
        }
    }

    @Test
    fun `reconnects after the ssh session drops`() {
        val sock = startHttpOnUnix()
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val t = SshTransport(s.config(sock.toString()), s.identity(), AcceptAnyHostKeyVerifier).also { transport = it }
        get(t, "/a").use { assertEquals("echo:GET /a HTTP/1.1", it.body.string()) }
        assertTrue(t.isSessionConnected)
        t.okHttpClient().connectionPool.evictAll()
        t.dropSession()
        assertFalse(t.isSessionConnected)
        get(t, "/b").use { assertEquals("echo:GET /b HTTP/1.1", it.body.string()) }
        assertTrue(t.isSessionConnected)
    }
}
