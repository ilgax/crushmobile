package dev.ilgax.crushmobile.feature.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.ilgax.crushmobile.domain.connection.ServerConnection
import dev.ilgax.crushmobile.domain.connection.TerminalCommand
import dev.ilgax.crushmobile.transport.SshTransport
import dev.ilgax.crushmobile.ui.components.EmptyState
import dev.ilgax.crushmobile.ui.theme.crush
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Terminal tab (D19): Crush's own TUI over an SSH PTY, rendered by the Termux terminal view.
 *
 * `TerminalSession` and `TerminalView` are final and tied to a local process, so the bridge is:
 * the session runs an inert local `cat` on a raw pty that copies everything the view writes
 * (keys, pastes, emulator replies) into a FIFO; [TerminalLink] forwards that FIFO to the SSH
 * channel and appends the channel's output to the emulator directly.
 */
@Composable
fun TerminalScreen(connection: ServerConnection, cwd: String?) {
    val ctx = LocalContext.current
    val link = remember(connection, cwd) { TerminalLink(ctx, connection, cwd) }
    DisposableEffect(link) { onDispose { link.close() } }
    val c = MaterialTheme.crush
    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding()) {
        AndroidView(
            factory = { link.createView(c.palette.fgBase.toInt(), c.palette.bgBase.toInt(), c.palette.primary.toInt()) },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        if (link.ended != null) {
            Text(
                link.ended!!, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(12.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
        ExtraKeys(link)
    }
}

@Composable
private fun ExtraKeys(link: TerminalLink) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Key("Esc") { link.sendText("\u001b") }
        Key("Tab") { link.sendText("\t") }
        FilterChip(link.ctrl, { link.ctrl = !link.ctrl }, { Text("Ctrl") })
        Key("←") { link.sendKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        Key("↓") { link.sendKey(KeyEvent.KEYCODE_DPAD_DOWN) }
        Key("↑") { link.sendKey(KeyEvent.KEYCODE_DPAD_UP) }
        Key("→") { link.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        Key("|") { link.sendText("|") }
        Key("/") { link.sendText("/") }
    }
}

@Composable
private fun Key(label: String, onClick: () -> Unit) {
    androidx.compose.material3.AssistChip(
        onClick, { Text(label, style = dev.ilgax.crushmobile.ui.theme.MonoLabel.copy(letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified)) },
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    )
}

/** One terminal: the SSH PTY channel, the local pty session and the glue between them. */
internal class TerminalLink(
    private val ctx: Context,
    private val connection: ServerConnection,
    private val cwd: String?,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var exec: SshTransport.Exec? = null
    private var view: TerminalView? = null
    private var fifo: File? = null
    private var session: TerminalSession? = null
    private val pending = ArrayDeque<ByteArray>()
    private var lastCols = 80
    private var lastRows = 24
    private var colors: Triple<Int, Int, Int> = Triple(0, 0, 0)

    /** Sticky Ctrl from the extra-keys row; applies to the next key typed on the keyboard. */
    var ctrl by mutableStateOf(false)

    /** Set when the remote side ended or failed, to show a notice. */
    var ended by mutableStateOf<String?>(null)

    /**
     * Builds the terminal view. Every step is guarded: a failure (missing native library, no FIFO,
     * a view call that throws) shows up in [ended] and the tab stays alive instead of crashing the app.
     */
    fun createView(fg: Int, bg: Int, cursor: Int): View = try {
        build(fg, bg, cursor)
    } catch (t: Throwable) {
        if (t is VirtualMachineError) throw t
        close()
        ended = "The terminal could not start: ${t.javaClass.simpleName}: ${t.message ?: "no details"}"
        View(ctx)
    }

    private fun build(fg: Int, bg: Int, cursor: Int): TerminalView {
        colors = Triple(fg, bg, cursor)
        // Loads libtermux.so up front so a missing or incompatible library is reported here.
        try {
            System.loadLibrary("termux")
        } catch (e: UnsatisfiedLinkError) {
            throw IllegalStateException("the native terminal library cannot be loaded on this device (${e.message})", e)
        }
        val v = TerminalView(ctx, null)
        view = v
        v.setTerminalViewClient(ViewClient(v))
        // setTextSize creates the renderer; TerminalView.setTypeface dereferences it, so it must not come first.
        v.setTextSize((14 * ctx.resources.displayMetrics.scaledDensity).toInt())
        v.isFocusable = true
        v.isFocusableInTouchMode = true
        val f = File(ctx.cacheDir, "term-${ids.incrementAndGet()}.fifo").also { fifo = it }
        f.delete()
        Os.mkfifo(f.path, 384) // 0600
        val s = TerminalSession(
            "/system/bin/sh", ctx.filesDir.path,
            arrayOf("sh", "-c", TerminalCommand.localInputBridge(f.path)),
            arrayOf("TERM=xterm-256color", "PATH=/system/bin:/system/xbin:/vendor/bin", "HOME=${ctx.filesDir.path}"), null, SessionClient(),
        )
        session = s
        v.attachSession(s)
        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> onLaidOut() }
        thread(name = "term-connect", isDaemon = true) { runSsh() }
        thread(name = "term-input", isDaemon = true) { pumpInput(f) }
        return v
    }

    private fun onLaidOut() {
        val e = view?.mEmulator ?: return
        applyColors()
        flushPending()
        if (e.mColumns != lastCols || e.mRows != lastRows) {
            lastCols = e.mColumns; lastRows = e.mRows
            exec?.let { x -> thread(isDaemon = true) { runCatching { x.resize(lastCols, lastRows) } } }
        }
    }

    private fun applyColors() {
        val cur = view?.mEmulator?.mColors?.mCurrentColors ?: return
        cur[256] = colors.first; cur[257] = colors.second; cur[258] = colors.third
    }

    private fun runSsh() {
        try {
            val x = connection.transport.openExec(
                TerminalCommand.build(connection.profile, cwd), pty = true, cols = lastCols, rows = lastRows,
            )
            if (closed) { x.close(); return }
            exec = x
            main.post { onLaidOut() }
            thread(name = "term-resize", isDaemon = true) {
                // size may have been settled before the channel opened
                runCatching { x.resize(lastCols, lastRows) }
            }
            val buf = ByteArray(8192)
            while (!closed) {
                val n = x.stdout.read(buf)
                if (n < 0) break
                val chunk = buf.copyOf(n)
                main.post { append(chunk) }
            }
            val code = x.waitForExit(2000)
            end(if (code == null || code == 0) "Session ended." else "Session ended (exit $code).")
        } catch (e: Throwable) {
            // also an InterruptedException or an Error out of JSch while the screen closes: never leave the thread uncaught
            if (!closed) end("Terminal failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun end(msg: String) = main.post { if (!closed) ended = msg }

    private fun append(b: ByteArray) {
        val e = view?.mEmulator
        if (e == null) { pending.addLast(b); return }
        e.append(b, b.size)
        view?.onScreenUpdated()
    }

    private fun flushPending() {
        while (pending.isNotEmpty()) append(pending.removeFirst())
    }

    private fun pumpInput(f: File) {
        try {
            FileInputStream(f).use { input ->
                val buf = ByteArray(4096)
                while (!closed) {
                    val n = input.read(buf)
                    if (n < 0) break
                    val out = exec?.stdin ?: continue
                    synchronized(this) { out.write(buf, 0, n); out.flush() }
                }
            }
        } catch (_: IOException) {
        } catch (e: Throwable) {
            if (!closed) end("Terminal input stopped: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun sendText(s: String) {
        val out = exec?.stdin ?: return
        thread(isDaemon = true) { try { synchronized(this) { out.write(s.toByteArray()); out.flush() } } catch (_: Exception) {} } // closing the channel may fail any way: never throw out of the thread
    }

    fun sendKey(keyCode: Int) {
        val app = view?.mEmulator?.isCursorKeysApplicationMode ?: false
        KeyHandler.getCode(keyCode, 0, app, false)?.let(::sendText)
    }

    fun close() {
        closed = true
        runCatching { exec?.close() }
        runCatching { session?.finishIfRunning() }
        fifo?.let { f -> thread(isDaemon = true) { f.delete() } }
    }

    private inner class SessionClient : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) { view?.onScreenUpdated() }
        override fun onTitleChanged(changedSession: TerminalSession) {}
        override fun onSessionFinished(finishedSession: TerminalSession) {}
        override fun onCopyTextToClipboard(s: TerminalSession, text: String) {
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("terminal", text))
        }
        override fun onPasteTextFromClipboard(s: TerminalSession?) {
            val t = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
            if (!t.isNullOrEmpty()) s?.emulator?.paste(t)
        }
        override fun onBell(s: TerminalSession) {}
        override fun onColorsChanged(s: TerminalSession) { view?.onScreenUpdated() }
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }

    private inner class ViewClient(private val v: TerminalView) : TerminalViewClient {
        override fun onScale(scale: Float) = 1f
        override fun onSingleTapUp(e: MotionEvent?) {
            v.requestFocus()
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, 0)
        }
        override fun shouldBackButtonBeMappedToEscape() = false
        override fun shouldEnforceCharBasedInput() = true
        override fun shouldUseCtrlSpaceWorkaround() = false
        override fun isTerminalViewSelected() = true
        override fun copyModeChanged(copyMode: Boolean) {}
        override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?) = false
        override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean { ctrl = false; return false }
        override fun onLongPress(event: MotionEvent?) = false
        override fun readControlKey() = ctrl
        override fun readAltKey() = false
        override fun readShiftKey() = false
        override fun readFnKey() = false
        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean { ctrl = false; return false }
        override fun onEmulatorSet() { applyColors(); flushPending() }
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }

    private companion object { val ids = AtomicInteger() }
}
