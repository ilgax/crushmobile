package dev.ilgax.crushmobile.domain.oauth

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

internal class LoopbackRequest(val method: String, val path: String, val query: Map<String, String>)

internal class LoopbackResponse(val status: Int, val headers: Map<String, String> = emptyMap(), val body: String = "")

/**
 * The tiny HTTP listener behind the browser flows (Go's `http.Server` on `127.0.0.1`): one short
 * request per connection, answered and closed. It runs only while a sign-in is active.
 */
internal class LoopbackServer private constructor(
    private val socket: ServerSocket,
    private val handler: (LoopbackRequest) -> LoopbackResponse,
) : Closeable {
    val port: Int get() = socket.localPort

    @Volatile private var closed = false

    private fun serve() {
        thread(isDaemon = true, name = "oauth-loopback-${socket.localPort}") {
            while (!closed) {
                val client = try { socket.accept() } catch (e: IOException) { return@thread }
                // A browser may hold a connection open without sending; never let it stall the next one.
                thread(isDaemon = true, name = "oauth-loopback-conn") { handle(client) }
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { c ->
            try {
                c.soTimeout = 10_000
                val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestLine = input.readLine() ?: return
                // Headers are not needed; drain them so the browser sees a clean close.
                while (true) { val l = input.readLine() ?: break; if (l.isEmpty()) break }
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val target = parts[1]
                val path = target.substringBefore('?')
                val response = handler(LoopbackRequest(parts[0], path, parseQuery(target.substringAfter('?', ""))))
                val body = response.body.toByteArray(Charsets.UTF_8)
                val head = buildString {
                    append("HTTP/1.1 ${response.status} ${reason(response.status)}\r\n")
                    append("Content-Length: ${body.size}\r\nConnection: close\r\n")
                    response.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                    append("\r\n")
                }
                c.getOutputStream().apply { write(head.toByteArray(Charsets.ISO_8859_1)); write(body); flush() }
            } catch (_: IOException) {
                // The browser went away; nothing left to tell it.
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    companion object {
        /** Binds the first of [ports] that is free on 127.0.0.1 (0 asks the OS for one), like `listenCallback`. */
        fun bind(ports: List<Int>, handler: (LoopbackRequest) -> LoopbackResponse): LoopbackServer {
            var last: IOException? = null
            for (port in ports) {
                try {
                    val s = ServerSocket()
                    s.reuseAddress = true
                    try { s.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)) } catch (e: IOException) { s.close(); throw e }
                    return LoopbackServer(s, handler).also { it.serve() }
                } catch (e: IOException) {
                    last = e
                }
            }
            throw OAuthException("open OAuth callback port: ${last?.message}", last)
        }

        fun parseQuery(q: String): Map<String, String> =
            if (q.isEmpty()) emptyMap() else q.split('&').filter { it.isNotEmpty() }.associate {
                val k = it.substringBefore('=')
                val v = it.substringAfter('=', "")
                URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
            }

        private fun reason(status: Int) = when (status) { 200 -> "OK"; 204 -> "No Content"; 404 -> "Not Found"; else -> "OK" }
    }
}
