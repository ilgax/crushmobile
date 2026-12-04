package dev.ilgax.crushmobile.transport

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Streams produced when a [StreamSocket] "connects". */
public class OpenedStreams(
    public val input: InputStream,
    public val output: OutputStream,
    /** Releases the underlying channel; called once from [StreamSocket.close]. */
    public val closer: () -> Unit,
)

/**
 * A [Socket] whose bytes flow over arbitrary streams (a unix-domain channel or
 * an SSH channel) instead of a TCP connection. The address passed to
 * [connect] is ignored: [opener] decides where the bytes go. This is what lets
 * OkHttp talk over an SSH tunnel without any local port-forward.
 *
 * Read timeouts ([setSoTimeout]) are honoured because OkHttp's connection
 * health check relies on them.
 */
public class StreamSocket(private val opener: () -> OpenedStreams) : Socket() {
    private val lock = Any()
    private var opened: OpenedStreams? = null
    private var pumped: PumpedInputStream? = null
    @Volatile private var closed = false
    @Volatile private var inShut = false
    @Volatile private var outShut = false
    @Volatile private var timeoutMs = 0

    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        synchronized(lock) {
            if (closed) throw SocketException("Socket is closed")
            if (opened != null) throw SocketException("already connected")
            val o = opener()
            opened = o
            pumped = PumpedInputStream(o.input) { timeoutMs }
        }
    }

    private fun streams(): OpenedStreams =
        synchronized(lock) { opened ?: throw SocketException("Socket is not connected") }

    override fun getInputStream(): InputStream {
        if (closed) throw SocketException("Socket is closed")
        streams()
        return pumped!!
    }

    override fun getOutputStream(): OutputStream {
        if (closed) throw SocketException("Socket is closed")
        return streams().output
    }

    override fun close() {
        val o: OpenedStreams?
        synchronized(lock) {
            if (closed) return
            closed = true
            o = opened
        }
        quietly { pumped?.close() }
        quietly { o?.output?.close() }
        quietly { o?.closer?.invoke() }
    }

    override fun shutdownInput() { inShut = true }
    override fun shutdownOutput() { outShut = true; quietly { opened?.output?.flush() } }
    override fun isInputShutdown(): Boolean = inShut || closed
    override fun isOutputShutdown(): Boolean = outShut || closed
    override fun isClosed(): Boolean = closed
    override fun isConnected(): Boolean = opened != null
    override fun isBound(): Boolean = opened != null

    override fun setSoTimeout(timeout: Int) { timeoutMs = timeout }
    override fun getSoTimeout(): Int = timeoutMs
    override fun setTcpNoDelay(on: Boolean) {}
    override fun getTcpNoDelay(): Boolean = true
    override fun setKeepAlive(on: Boolean) {}
    override fun getKeepAlive(): Boolean = false
    override fun setReuseAddress(on: Boolean) {}
    override fun setSendBufferSize(size: Int) {}
    override fun setReceiveBufferSize(size: Int) {}
    override fun getInetAddress(): InetAddress = FixedPeer.address
    override fun getPort(): Int = FixedPeer.PORT
    override fun getRemoteSocketAddress(): SocketAddress = InetSocketAddress(FixedPeer.address, FixedPeer.PORT)
    override fun getLocalAddress(): InetAddress = FixedPeer.address
    override fun getLocalPort(): Int = 0
    override fun getLocalSocketAddress(): SocketAddress = InetSocketAddress(FixedPeer.address, 0)

    private object FixedPeer {
        const val PORT = 80
        val address: InetAddress = InetAddress.getByAddress(TRANSPORT_HOST, byteArrayOf(0, 0, 0, 0))
    }
}

/** [SocketFactory] that yields unconnected [StreamSocket]s (the only overload OkHttp uses). */
internal class StreamSocketFactory(private val opener: () -> OpenedStreams) : SocketFactory() {
    override fun createSocket(): Socket = StreamSocket(opener)
    override fun createSocket(host: String?, port: Int): Socket = unsupported()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = unsupported()
    override fun createSocket(host: InetAddress?, port: Int): Socket = unsupported()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = unsupported()
    private fun unsupported(): Nothing = throw UnsupportedOperationException("only the unconnected createSocket() is supported")
}

/**
 * Reads [source] on a daemon pump thread so reads can honour a timeout and
 * report EOF exactly. Neither SocketChannel streams nor JSch channel pipes
 * support SO_TIMEOUT.
 */
internal class PumpedInputStream(
    private val source: InputStream,
    private val timeoutMs: () -> Int,
) : InputStream() {
    private sealed interface Item
    private class Data(val bytes: ByteArray) : Item
    private data object Eof : Item
    private class Failure(val error: IOException) : Item

    private val queue = LinkedBlockingQueue<Item>()
    private var current: ByteArray? = null
    private var pos = 0
    private var terminal: Item? = null
    @Volatile private var closed = false
    // The queue is unbounded: offer never blocks and never throws InterruptedException, so close() interrupting
    // this thread cannot make the cleanup below fail. Nothing escapes the Runnable (it would kill the app).
    private val thread = Thread({
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = source.read(buf)
                if (n < 0) { queue.offer(Eof); return@Thread }
                if (n > 0) queue.offer(Data(buf.copyOf(n)))
            }
        } catch (e: InterruptedException) {
            queue.offer(if (closed) Eof else Failure(InterruptedIOException("Stream pump interrupted")))
        } catch (e: IOException) {
            queue.offer(if (closed) Eof else Failure(e))
        } catch (e: Throwable) {
            queue.offer(if (closed) Eof else Failure(IOException(e)))
        }
    }, "crush-stream-pump").apply { isDaemon = true; start() }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    @Synchronized
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (closed) throw SocketException("Socket closed")
        while (true) {
            val cur = current
            if (cur != null && pos < cur.size) {
                val n = minOf(len, cur.size - pos)
                System.arraycopy(cur, pos, b, off, n)
                pos += n
                return n
            }
            current = null
            terminal?.let { return finish(it) }
            val t = timeoutMs()
            val item = if (t > 0) queue.poll(t.toLong(), TimeUnit.MILLISECONDS)
                ?: throw SocketTimeoutException("Read timed out")
            else queue.take()
            when (item) {
                is Data -> { current = item.bytes; pos = 0 }
                else -> { terminal = item; return finish(item) }
            }
        }
    }

    private fun finish(item: Item): Int = when (item) {
        is Failure -> throw item.error
        else -> -1
    }

    override fun available(): Int = current?.let { it.size - pos } ?: 0

    override fun close() {
        closed = true
        quietly { source.close() }
        thread.interrupt()
        queue.offer(Eof)
    }
}

/** Runs [block], swallowing any failure (best-effort cleanup). */
internal inline fun quietly(block: () -> Unit) {
    try { block() } catch (_: Throwable) { }
}
