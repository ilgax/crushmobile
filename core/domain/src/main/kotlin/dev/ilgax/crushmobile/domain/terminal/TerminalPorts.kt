package dev.ilgax.crushmobile.domain.terminal

import kotlinx.coroutines.flow.Flow

/** Where the cursor is, 0-based, and whether the program hid it. */
public data class ScreenCursor(val x: Int, val y: Int, val hidden: Boolean)

/** What a screen reports out of band. Everything the emulator wants to say to the program goes through [write]. */
public interface ScreenSink {
    /** Bytes for the program's input: key and mouse encodings, pastes, device status replies. */
    public fun write(bytes: ByteArray)

    /** The program rang the terminal bell. */
    public fun bell()
}

/**
 * The emulated screen of one terminal (Termux's `terminal-emulator` in the app, a fake in tests). Output bytes go in
 * with [feed]; what the agent and the user see comes out as text or is painted by the view. Implementations are safe
 * for one writer thread and any number of readers.
 */
public interface TerminalScreen {
    public val cols: Int
    public val rows: Int
    public fun feed(data: ByteArray, length: Int)
    public fun resize(cols: Int, rows: Int)

    /** The visible screen, one line per row, trailing blanks of every line and trailing blank lines removed. */
    public fun screenText(): String

    /** What scrolled off the top, oldest first, trimmed like [screenText]. */
    public fun scrollbackText(): String
    public fun cursor(): ScreenCursor

    /** The program switched to the alternate screen: a full-screen TUI is drawing. */
    public val inAltScreen: Boolean

    /** The title the program set, if any. */
    public val title: String?

    /** DECCKM: arrows and home/end use `ESC O x` instead of `ESC [ x`. */
    public val cursorKeysApplication: Boolean

    /** A paste: wrapped in bracketed-paste markers when the program asked for them. The bytes go to [ScreenSink.write]. */
    public fun paste(text: String)

    /** A mouse event, 0-based cells. Programs that never enabled mouse tracking get nothing. */
    public fun sendMouse(event: TerminalMouseEvent)
}

public fun interface TerminalScreenFactory {
    public fun create(cols: Int, rows: Int, scrollbackRows: Int, sink: ScreenSink): TerminalScreen
}

/** A running command on a PTY (an SSH exec channel with a pty in the app). */
public interface TerminalProcess {
    /** What the command printed (stdout and stderr share the PTY); completes at end of output. */
    public val output: Flow<ByteArray>
    public suspend fun write(data: ByteArray)
    public fun resize(cols: Int, rows: Int)

    /** Kills the command and its whole process group (SIGKILL). */
    public fun kill()

    /** Awaits the command's exit status; null when it cannot be known (a signal, a lost connection). */
    public suspend fun exitStatus(): Int?

    /** Releases the channel. The command is not killed by this. */
    public fun close()
}

public fun interface TerminalLauncher {
    /** Starts [command] (the user's shell runs it; empty starts an interactive shell) in [workingDir]. */
    public suspend fun start(command: String, workingDir: String, cols: Int, rows: Int): TerminalProcess
}

/** The tool's timings, as Crush has them; tests shorten them. */
public data class TerminalLimits(
    /** `TerminalMaxReadWait` and `TerminalStartWait`. */
    val maxReadWaitMs: Long = 5 * 60_000L,
    val startWaitMs: Long = 5 * 60_000L,
    /** `terminalKillWait`: how long a kill waits for the process to be reaped. */
    val killWaitMs: Long = 5_000L,
    /** `defaultTerminalWriteSettle` and its cap. */
    val writeSettleMs: Long = 250L,
    val writeSettleMaxMs: Long = 10_000L,
    val waitForPollMs: Long = 50L,
    val waitForDefaultMs: Long = 30_000L,
    /** How long a ring of the bell is still reported. */
    val bellReportMs: Long = 10_000L,
    /** The emulated size before a view attaches (`DefaultInteractiveCols/Rows`). */
    val defaultCols: Int = 80,
    val defaultRows: Int = 24,
    val scrollbackRows: Int = 2000,
    /** Minutes a finished session stays readable, and how many finished ones are kept. */
    val retainMinutes: Long = 8 * 60L,
    val maxSessions: Int = 50,
)

public const val MIN_COLS: Int = 20
public const val MIN_ROWS: Int = 5
