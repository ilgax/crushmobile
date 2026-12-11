package dev.ilgax.crushmobile.feature.terminal

import android.graphics.Canvas
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.view.TerminalRenderer
import com.termux.terminal.TerminalSessionClient
import dev.ilgax.crushmobile.domain.terminal.MouseButton
import dev.ilgax.crushmobile.domain.terminal.MouseKind
import dev.ilgax.crushmobile.domain.terminal.ScreenCursor
import dev.ilgax.crushmobile.domain.terminal.ScreenSink
import dev.ilgax.crushmobile.domain.terminal.TerminalMouseEvent
import dev.ilgax.crushmobile.domain.terminal.TerminalScreen
import dev.ilgax.crushmobile.domain.terminal.TerminalScreenFactory

/** Creates the emulated screens of the agent's terminals on Termux's `terminal-emulator` (D66). */
class TermuxScreenFactory : TerminalScreenFactory {
    override fun create(cols: Int, rows: Int, scrollbackRows: Int, sink: ScreenSink): TerminalScreen =
        TermuxTerminalScreen(cols, rows, scrollbackRows, sink)
}

/**
 * One [TerminalScreen] on a headless Termux [TerminalEmulator]: the agent reads its text, the panel paints it with
 * [TerminalRenderer]. Everything touching the emulator holds [lock] (it is not thread safe); the emulator itself is
 * plain Java and needs no native library.
 */
class TermuxTerminalScreen(cols: Int, rows: Int, scrollbackRows: Int, private val sink: ScreenSink) : TerminalScreen {
    private val lock = Any()
    @Volatile private var titleValue: String? = null

    /** Set by the view that paints this screen; called after every change, on any thread. */
    @Volatile var onChanged: (() -> Unit)? = null

    private val out = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) { sink.write(data.copyOfRange(offset, offset + count)) }
        override fun titleChanged(oldTitle: String?, newTitle: String?) { titleValue = newTitle?.takeIf { it.isNotBlank() } }
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() { sink.bell() }
        override fun onColorsChanged() { onChanged?.invoke() }
    }

    private val emulator = TerminalEmulator(out, cols, rows, 10, 20, scrollbackRows, NoClient)

    override val cols: Int get() = synchronized(lock) { emulator.mColumns }
    override val rows: Int get() = synchronized(lock) { emulator.mRows }

    override fun feed(data: ByteArray, length: Int) {
        synchronized(lock) { emulator.append(data, length) }
        onChanged?.invoke()
    }

    override fun resize(cols: Int, rows: Int) {
        synchronized(lock) { if (cols != emulator.mColumns || rows != emulator.mRows) emulator.resize(cols, rows, 10, 20) }
        onChanged?.invoke()
    }

    private fun trim(text: String): String = text.lines().joinToString("\n") { it.trimEnd() }.trimEnd('\n')

    override fun screenText(): String = synchronized(lock) {
        trim(emulator.screen.getSelectedText(0, 0, emulator.mColumns - 1, emulator.mRows - 1, false, false))
    }

    override fun scrollbackText(): String = synchronized(lock) {
        val n = emulator.screen.activeTranscriptRows
        if (n == 0) "" else trim(emulator.screen.getSelectedText(0, -n, emulator.mColumns - 1, -1, false, false))
    }

    override fun cursor(): ScreenCursor = synchronized(lock) {
        ScreenCursor(emulator.cursorCol, emulator.cursorRow, !emulator.shouldCursorBeVisible())
    }

    override val inAltScreen: Boolean get() = synchronized(lock) { emulator.isAlternateBufferActive }
    override val title: String? get() = titleValue
    override val cursorKeysApplication: Boolean get() = synchronized(lock) { emulator.isCursorKeysApplicationMode }

    override fun paste(text: String) { synchronized(lock) { emulator.paste(text) } }

    override fun sendMouse(event: TerminalMouseEvent) {
        synchronized(lock) {
            if (!emulator.isMouseTrackingActive) return
            val col = event.x + 1
            val row = event.y + 1
            val base = when (event.button) {
                MouseButton.Left -> 0
                MouseButton.Middle -> 1
                MouseButton.Right -> 2
                MouseButton.WheelUp -> 64
                MouseButton.WheelDown -> 65
                MouseButton.None -> 3
                else -> return
            }
            when (event.kind) {
                MouseKind.Click -> emulator.sendMouseEvent(base, col, row, true)
                MouseKind.Release -> emulator.sendMouseEvent(base, col, row, false)
                MouseKind.Wheel -> emulator.sendMouseEvent(base, col, row, true)
                MouseKind.Motion -> emulator.sendMouseEvent(32 + base, col, row, true)
            }
        }
    }

    // ---- painting (main thread) ----

    /** Rows of scrollback available to scroll back through. */
    fun transcriptRows(): Int = synchronized(lock) { emulator.screen.activeTranscriptRows }

    /** Paints with [topRow] 0 for the live screen, negative into the scrollback. */
    fun render(renderer: TerminalRenderer, canvas: Canvas, topRow: Int) {
        synchronized(lock) { renderer.render(emulator, canvas, topRow, -1, -1, -1, -1) }
    }

    /** The theme's foreground, background and cursor colours (ARGB). */
    fun setColors(fg: Int, bg: Int, cursor: Int) {
        synchronized(lock) {
            val cur = emulator.mColors.mCurrentColors
            cur[256] = fg; cur[257] = bg; cur[258] = cursor
        }
    }

    private object NoClient : TerminalSessionClient {
        override fun onTextChanged(changedSession: com.termux.terminal.TerminalSession) {}
        override fun onTitleChanged(changedSession: com.termux.terminal.TerminalSession) {}
        override fun onSessionFinished(finishedSession: com.termux.terminal.TerminalSession) {}
        override fun onCopyTextToClipboard(session: com.termux.terminal.TerminalSession, text: String) {}
        override fun onPasteTextFromClipboard(session: com.termux.terminal.TerminalSession?) {}
        override fun onBell(session: com.termux.terminal.TerminalSession) {}
        override fun onColorsChanged(session: com.termux.terminal.TerminalSession) {}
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
}
