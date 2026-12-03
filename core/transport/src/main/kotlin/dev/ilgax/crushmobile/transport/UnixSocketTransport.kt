package dev.ilgax.crushmobile.transport

import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Path

/**
 * Talks to a Crush server on a local unix socket (`crush server --host unix://<path>`).
 * JVM only (Java 16+ `UnixDomainSocketAddress`); used by tests. On Android the
 * app reaches Crush through [SshTransport].
 */
public class UnixSocketTransport(private val socketPath: Path) : CrushTransport {
    public constructor(path: String) : this(Path.of(path))

    private val client: OkHttpClient = tunnelledClient(StreamSocketFactory(::open))

    private fun open(): OpenedStreams {
        val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            ch.connect(UnixDomainSocketAddress.of(socketPath))
        } catch (e: IOException) {
            quietly { ch.close() }
            throw e
        }
        // Not Channels.newInputStream: that serialises reads and writes on the
        // channel's blocking lock. SocketChannel has independent read/write locks.
        val input = object : InputStream() {
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                return ch.read(ByteBuffer.wrap(b, off, len))
            }
            override fun close() = ch.close()
        }
        val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                val buf = ByteBuffer.wrap(b, off, len)
                while (buf.hasRemaining()) ch.write(buf)
            }
        }
        return OpenedStreams(input, output) { ch.close() }
    }

    override fun okHttpClient(): OkHttpClient = client

    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
