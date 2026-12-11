package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelDirectStreamLocal
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Connection settings for [SshTransport]. */
public data class SshConfig(
    val host: String,
    val port: Int = 22,
    val user: String,
    /** Path of the crush server's unix socket on the remote host. */
    val remoteSocketPath: String,
    val connectTimeoutMs: Int = 15_000,
    /** SSH-level keepalive; detects a dead session and drops it so the next use reconnects. */
    val keepAliveIntervalMs: Int = 15_000,
    val keepAliveMaxMissed: Int = 3,
)

/**
 * Reaches a remote Crush server through one shared SSH session. Every OkHttp
 * connection opens its own `direct-streamlocal@openssh.com` channel to
 * [SshConfig.remoteSocketPath] and is wrapped as a [java.net.Socket] by
 * [StreamSocket]. There is never a local TCP listener.
 *
 * The session is created lazily and recreated if it drops (keepalive failure,
 * network change). Blocking JSch calls happen on the caller's thread (OkHttp
 * dispatcher threads, or the caller of [openExec]).
 */
public class SshTransport(
    private val config: SshConfig,
    private val identity: SshIdentity?,
    private val hostKeyVerifier: HostKeyVerifier,
    /**
     * Fallback login when there is no [identity] or the key is not accepted. The key,
     * when present, is always tried first.
     */
    private val passwordProvider: PasswordProvider? = null,
) : CrushTransport {
    init {
        require(identity != null || passwordProvider != null) { "SshTransport needs an identity, a password provider, or both" }
    }

    /**
     * The server's socket on the remote host. Starts as [SshConfig.remoteSocketPath]; callers that
     * only learn the absolute path after logging in (`~` expansion) set it before the first request.
     */
    @Volatile public var remoteSocketPath: String = config.remoteSocketPath

    private val lock = Any()
    private var session: Session? = null
    @Volatile private var closed = false

    private val client: OkHttpClient = tunnelledClient(StreamSocketFactory(::openStreamLocal))

    override fun okHttpClient(): OkHttpClient = client

    /** Returns a connected session, (re)connecting when needed. */
    private fun ensureSession(): Session = synchronized(lock) {
        if (closed) throw IOException("SshTransport is closed")
        session?.takeIf { it.isConnected }?.let { return it }
        quietly { session?.disconnect() }
        JschConfig.ensureInstalled()
        val jsch = JSch()
        identity?.register(jsch)
        val repo = VerifierRepository(hostKeyVerifier)
        jsch.hostKeyRepository = repo
        val s = jsch.getSession(config.user, config.host, config.port)
        s.setConfig("StrictHostKeyChecking", "yes")
        s.setConfig(
            "PreferredAuthentications",
            if (passwordProvider != null) "publickey,keyboard-interactive,password" else "publickey",
        )
        val ui = passwordProvider?.let { PasswordUserInfo(config.host, config.user, it) }
        if (ui != null) s.userInfo = ui
        s.setDaemonThread(true)
        s.serverAliveInterval = config.keepAliveIntervalMs
        s.serverAliveCountMax = config.keepAliveMaxMissed
        try {
            s.connect(config.connectTimeoutMs)
        } catch (e: JSchException) {
            repo.failure?.let { throw it } // HostKeyChangedException etc., not JSch's generic message
            if (ui?.cancelled == true) throw SshAuthCancelledException("SSH login to ${config.user}@${config.host} cancelled")
            if (e.message?.startsWith("Auth") == true) {
                throw SshAuthFailedException("SSH authentication to ${config.user}@${config.host}:${config.port} failed: ${e.message}")
            }
            throw IOException("SSH connect to ${config.host}:${config.port} failed: ${e.message}", e)
        } finally {
            ui?.wipe()
        }
        session = s
        s
    }

    private fun invalidate(s: Session) = synchronized(lock) {
        if (session === s) session = null
        quietly { s.disconnect() }
    }

    /** Opens a channel on the shared session, reconnecting once if the session had died. */
    private fun <T> withSession(block: (Session) -> T): T {
        var attempt = 0
        while (true) {
            val s = ensureSession()
            try {
                return block(s)
            } catch (e: JSchException) {
                invalidate(s)
                if (++attempt >= 2 || closed) throw IOException("SSH channel failed: ${e.message}", e)
            } catch (e: IOException) {
                if (!s.isConnected) invalidate(s)
                if (++attempt >= 2 || closed || s.isConnected) throw e
            }
        }
    }

    private fun openStreamLocal(): OpenedStreams = withSession { s ->
        val ch = s.openChannel("direct-streamlocal@openssh.com") as ChannelDirectStreamLocal
        ch.socketPath = remoteSocketPath
        val input = ch.inputStream     // must be taken before connect()
        val output = ch.outputStream
        try {
            ch.connect(config.connectTimeoutMs)
        } catch (e: JSchException) {
            quietly { ch.disconnect() }
            throw e
        }
        OpenedStreams(input, output) { ch.disconnect() }
    }

    /** Streams of a remote command; closing it disconnects the channel. */
    public class Exec internal constructor(private val channel: ChannelExec) : AutoCloseable {
        public val stdout: InputStream = channel.inputStream
        public val stderr: InputStream = channel.extInputStream
        public val stdin: OutputStream = channel.outputStream

        internal fun start(timeout: Int) = channel.connect(timeout)

        /** Blocks until the command ends or [timeoutMs] elapses; returns the exit status or null on timeout. */
        public fun waitForExit(timeoutMs: Long = Long.MAX_VALUE): Int? {
            val deadline = if (timeoutMs == Long.MAX_VALUE) Long.MAX_VALUE else System.currentTimeMillis() + timeoutMs
            while (!channel.isClosed) {
                if (System.currentTimeMillis() >= deadline) return null
                Thread.sleep(20)
            }
            return channel.exitStatus
        }

        public val isClosed: Boolean get() = channel.isClosed
        public fun resize(cols: Int, rows: Int) { channel.setPtySize(cols, rows, 0, 0) }
        override fun close() { channel.disconnect() }
    }

    /**
     * Runs [command] on the remote host. With [pty] a pseudo-terminal is
     * allocated (stderr is then merged into stdout by the server), as needed
     * for the terminal tab. Caller must [Exec.close] it.
     */
    public fun openExec(command: String, pty: Boolean = false, cols: Int = 80, rows: Int = 24, ptyType: String? = null): Exec = withSession { s ->
        val ch = s.openChannel("exec") as ChannelExec
        ch.setCommand(command)
        if (pty) { ch.setPty(true); ptyType?.let { ch.setPtyType(it) }; ch.setPtySize(cols, rows, 0, 0) }
        val exec = Exec(ch)
        try {
            exec.start(config.connectTimeoutMs)
        } catch (e: JSchException) {
            quietly { ch.disconnect() }
            throw e
        }
        exec
    }

    /** SFTP stub: a connected [ChannelSftp] on the shared session. Caller must disconnect it. */
    public fun openSftp(): ChannelSftp = withSession { s ->
        val ch: Channel = s.openChannel("sftp")
        ch.connect(config.connectTimeoutMs)
        ch as ChannelSftp
    }

    /** True while the shared SSH session is up (it is created lazily). */
    public val isSessionConnected: Boolean get() = synchronized(lock) { session?.isConnected == true }

    /** Drops the shared session (as if the network died); the next use reconnects. */
    public fun dropSession() { synchronized(lock) { session?.let { invalidate(it) } } }

    override fun close() {
        closed = true
        synchronized(lock) { session?.let { quietly { it.disconnect() } }; session = null }
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
