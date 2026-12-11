package dev.ilgax.crushmobile.domain.terminal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Who holds a terminal and whether it ended. [owner] is the chat session whose agent may drive it; [agentDriven] says
 * whether the agent (true) or the user holds the keyboard. [rev] changes at every handover.
 */
public data class TerminalControl(val owner: String, val agentDriven: Boolean, val rev: Int = 0, val exited: Boolean = false)

/**
 * One command on a PTY, mirroring Crush's `shell.InteractiveSession` (D66): the process, its emulated screen, the
 * keyboard holder, the exit status and the scrollback transcript. The app's panel paints [screen] and sends the user's
 * input here; the terminal tool reads and drives it through [TerminalHost].
 */
public class TerminalSession internal constructor(
    public val id: String,
    public val command: String,
    private val startDir: String,
    owner: String,
    agentDriven: Boolean,
    private val process: TerminalProcess,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    screens: TerminalScreenFactory,
    cols: Int,
    rows: Int,
    scrollbackRows: Int,
    private val inputWriteTimeoutMs: Long = 2_000L,
) {
    private val _state = MutableStateFlow(TerminalControl(owner, agentDriven))

    /** Keyboard holder and exit, as one value so a waiter sees both. */
    public val state: StateFlow<TerminalControl> = _state.asStateFlow()

    private val _changes = MutableStateFlow(0L)

    /** Counts everything a panel must repaint for: output, a resize, a handover, the exit. */
    public val changes: StateFlow<Long> = _changes.asStateFlow()

    private val inputCh = Channel<ByteArray>(INPUT_QUEUE)
    @Volatile private var cwd: String? = null
    @Volatile private var killed = false
    @Volatile private var exitCodeValue = 0
    @Volatile private var bellAt = 0L
    @Volatile private var viewCols = 0
    @Volatile private var viewRows = 0
    @Volatile private var ghostRows = 0
    private val scanner = OscScanner { cwd = it }

    /** When the command ended (the host's clock), 0 while it runs; finished sessions age out of the host by it. */
    @Volatile internal var completedAt: Long = 0L

    /** The emulated screen; the panel paints it. */
    public val screen: TerminalScreen = screens.create(cols, rows, scrollbackRows, object : ScreenSink {
        override fun write(bytes: ByteArray) { inputCh.trySend(bytes) }
        override fun bell() { bellAt = now(); bump() }
    })

    init {
        scope.launch {
            for (chunk in inputCh) {
                try { process.write(chunk) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* a dead channel ends the output too */ }
            }
        }
        scope.launch {
            try {
                process.output.collect { chunk ->
                    scanner.scan(chunk, chunk.size)
                    screen.feed(chunk, chunk.size)
                    bump()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // the connection failed: treated as the end of the command
            }
            finish()
        }
    }

    private suspend fun finish() {
        val code = withTimeoutOrNull(EXIT_WAIT_MS) { runCatching { process.exitStatus() }.getOrNull() }
        // A command that died by a signal or a lost connection has no status: 137 after our own kill, else 1 (Go's fallback).
        exitCodeValue = code?.takeIf { it >= 0 } ?: if (killed) 137 else 1
        completedAt = now()
        _state.update { it.copy(exited = true) }
        bump()
        inputCh.close()
        runCatching { process.close() }
    }

    private fun bump() { _changes.update { it + 1 } }

    public val owner: String get() = _state.value.owner
    public val agentDriven: Boolean get() = _state.value.agentDriven
    public val exited: Boolean get() = _state.value.exited

    /** The command's exit status; 0 while it runs. */
    public val exitCode: Int get() = if (exited) exitCodeValue else 0

    /** The directory the program last reported (OSC 7), else the one it started in. */
    public val workingDir: String get() = cwd ?: startDir
    public val title: String? get() = screen.title?.takeIf { it.isNotEmpty() }
    public val size: Pair<Int, Int> get() = screen.cols to screen.rows
    public val inAltScreen: Boolean get() = screen.inAltScreen

    /** When the program last rang the bell (the host's clock), 0 never. */
    public val lastBellMs: Long get() = bellAt

    public fun screenText(): String = screen.screenText()
    public fun scrollbackText(): String = screen.scrollbackText()

    /** Everything that scrolled off, then the visible screen (`CaptureText`): what a reader who never saw it needs. */
    public fun captureText(): String {
        val sb = screen.scrollbackText()
        val scr = screen.screenText()
        return (if (sb.isEmpty()) scr else "$sb\n$scr").trimEnd(' ', '\n')
    }

    // ---- keyboard ----

    /** Gives the keyboard to the user; the owner keeps the session and gets the keyboard back when the user hands it over. */
    public fun handToUser() { control { it.copy(agentDriven = false) } }

    /** Gives the session and the keyboard to the agent of the chat session [chat]. */
    public fun handToAgent(chat: String) { control { it.copy(owner = chat, agentDriven = true) } }

    private fun control(apply: (TerminalControl) -> TerminalControl) {
        var changed = false
        _state.update { old ->
            val n = apply(old)
            changed = n.owner != old.owner || n.agentDriven != old.agentDriven
            if (changed) n.copy(rev = old.rev + 1) else old
        }
        if (changed) { applySize(); bump() }
    }

    // ---- size ----

    /**
     * The view's size: [cols] by [rows] is the panel (or the fullscreen view) the user types in; [fullRows] the rows of the
     * whole window. A session the user holds runs at the panel's size so what they type lands where they see it; one the
     * agent holds runs at the window's height (Crush's "ghost fullscreen") while the panel shows the top slice.
     */
    public fun setView(cols: Int, rows: Int, fullRows: Int) {
        viewCols = cols; viewRows = rows; ghostRows = fullRows
        applySize()
    }

    private fun applySize() {
        if (viewCols <= 0 || exited) return
        resize(viewCols, if (agentDriven) ghostRows else viewRows)
    }

    public fun resize(cols: Int, rows: Int) {
        val c = maxOf(cols, MIN_COLS)
        val r = maxOf(rows, MIN_ROWS)
        if (c == screen.cols && r == screen.rows) return
        screen.resize(c, r)
        process.resize(c, r)
        bump()
    }

    // ---- input ----

    /** Raw bytes to the program. @throws IOException when the session ended or the program stopped reading. */
    public suspend fun write(data: ByteArray) {
        if (exited) throw IOException("interactive session: session is closed")
        val ok = try {
            withTimeoutOrNull(inputWriteTimeoutMs) { inputCh.send(data); true }
        } catch (_: ClosedSendChannelException) {
            throw IOException("interactive session: session is closed")
        }
        if (ok != true) throw IOException("interactive session: the child is not reading input")
    }

    public suspend fun sendKey(key: TerminalKey) { write(TerminalKey.encode(key, screen.cursorKeysApplication)) }

    public fun sendMouse(event: TerminalMouseEvent) { screen.sendMouse(event) }

    /** A paste, in bracketed-paste markers when the program enabled them. */
    public suspend fun paste(text: String) {
        if (exited) throw IOException("interactive session: session is closed")
        screen.paste(text)
    }

    /** The user's typing from the panel: dropped when the queue is full instead of blocking the UI. */
    public fun typeFromUser(data: ByteArray) {
        if (agentDriven || exited) return
        inputCh.trySend(data)
    }

    /** The user pastes (long press or the extra keys): refused while the agent holds the keyboard. */
    public fun pasteFromUser(text: String) {
        if (agentDriven || exited) return
        screen.paste(text)
    }

    /** The user's touch on the panel, passed to programs that enabled mouse tracking. */
    public fun mouseFromUser(event: TerminalMouseEvent) {
        if (agentDriven || exited) return
        screen.sendMouse(event)
    }

    // ---- end ----

    /** Terminates the command and its descendants. */
    public fun kill() {
        if (exited) return
        killed = true
        process.kill()
    }

    public suspend fun awaitExit() { _state.first { it.exited } }

    internal companion object {
        const val INPUT_QUEUE = 128
        const val EXIT_WAIT_MS = 2_000L
    }
}
