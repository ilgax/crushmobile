package dev.ilgax.crushmobile.transport

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import kotlin.concurrent.thread

class UnixSocketTransportTest {
    @Test
    fun `get and post over a unix socket with keep-alive`() {
        val dir = Files.createTempDirectory("unix-test")
        val path = dir.resolve("s.sock")
        val srv = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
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
                                val head = acc.substring(0, acc.indexOf("\r\n\r\n"))
                                val cl = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                                val total = head.length + 4 + cl
                                if (acc.length < total) break
                                val body = acc.substring(head.length + 4, total)
                                acc.delete(0, total)
                                val out = head.lineSequence().first() + "|" + body
                                ch.write(ByteBuffer.wrap("HTTP/1.1 200 OK\r\nContent-Length: ${out.length}\r\n\r\n$out".toByteArray()))
                            }
                        }
                    }
                }
            }
        }
        UnixSocketTransport(path).use { t ->
            val c = t.okHttpClient()
            c.newCall(Request.Builder().url("$TRANSPORT_BASE_URL/v1/health").build()).execute().use {
                assertEquals("GET /v1/health HTTP/1.1|", it.body.string())
            }
            val post = Request.Builder().url("$TRANSPORT_BASE_URL/v1/x")
                .post("{\"a\":1}".toRequestBody("application/json".toMediaType())).build()
            repeat(2) {
                c.newCall(post).execute().use { assertEquals("POST /v1/x HTTP/1.1|{\"a\":1}", it.body.string()) }
            }
        }
        srv.close()
        dir.toFile().deleteRecursively()
    }
}
