package dev.ilgax.crushmobile.feature.terminal

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.KeyHandler
import com.termux.view.TerminalRenderer
import dev.ilgax.crushmobile.domain.terminal.MouseButton
import dev.ilgax.crushmobile.domain.terminal.MouseKind
import dev.ilgax.crushmobile.domain.terminal.TerminalMouseEvent
import dev.ilgax.crushmobile.domain.terminal.TerminalSession

/**
 * Paints one agent terminal ([TerminalSession.screen] is a [TermuxTerminalScreen]) with Termux's renderer and, while the
 * user holds the keyboard, sends what they type to it (D66). Termux's own `TerminalView` is final and bound to a local
 * process, so this is a small view of its own: a monospace grid, drag to scroll back, tap to type (or click, for
 * programs with mouse tracking), long press to paste.
 */
class HostTerminalView(ctx: Context) : View(ctx) {
    private var session: TerminalSession? = null
    private var screen: TermuxTerminalScreen? = null
    private var renderer = TerminalRenderer((14 * ctx.resources.displayMetrics.scaledDensity).toInt(), Typeface.MONOSPACE)
    private var topRow = 0
    private var scrollRemainder = 0f
    private var composing = ""

    /** Whether the user can type (they hold the keyboard); set by the panel. */
    var inputEnabled = false

    /** The sticky Ctrl and Alt of the extra-keys row, read for the next key and released by [consumeMods]. */
    var ctrl: () -> Boolean = { false }
    var alt: () -> Boolean = { false }
    var consumeMods: () -> Unit = {}

    fun colors(fg: Int, bg: Int, cursor: Int) {
        colorSet = Triple(fg, bg, cursor)
        screen?.setColors(fg, bg, cursor)
    }
    private var colorSet = Triple(0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt())

    fun bind(s: TerminalSession) {
        if (session === s) return
        screen?.onChanged = null
        session = s
        val sc = s.screen as? TermuxTerminalScreen
        screen = sc
        topRow = 0
        sc?.let { it.setColors(colorSet.first, colorSet.second, colorSet.third); it.onChanged = { postInvalidateOnAnimation() } }
        reportSize(width, height)
        invalidate()
    }

    fun unbind() {
        screen?.onChanged = null
        screen = null
        session = null
    }

    /** Repaint after a change that does not come through the screen (the exit, a handover). */
    fun refresh() { postInvalidateOnAnimation() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { reportSize(w, h) }

    private fun reportSize(w: Int, h: Int) {
        val s = session ?: return
        val fw = renderer.fontWidth
        val lh = renderer.fontLineSpacing
        if (w <= 0 || h <= 0 || fw <= 0f || lh <= 0) return
        val cols = (w / fw).toInt().coerceAtLeast(1)
        val rows = (h / lh).coerceAtLeast(1)
        val full = (resources.displayMetrics.heightPixels / lh).coerceAtLeast(rows)
        s.setView(cols, rows, full)
    }

    override fun onDraw(canvas: Canvas) {
        val sc = screen ?: run { canvas.drawColor(colorSet.second); return }
        topRow = topRow.coerceIn(-sc.transcriptRows(), 0)
        sc.render(renderer, canvas, topRow)
    }

    // ---- touch ----

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (inputEnabled) {
                requestFocus()
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this@HostTerminalView, 0)
                if (topRow == 0) click(e)
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            scrollRemainder += dy
            val lh = renderer.fontLineSpacing.toFloat()
            val lines = (scrollRemainder / lh).toInt()
            if (lines != 0) {
                scrollRemainder -= lines * lh
                topRow -= lines // dragging down (dy < 0) goes back in history
                invalidate()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!inputEnabled) return
            val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!clip.isNullOrEmpty()) session?.pasteFromUser(clip)
        }
    })

    private fun click(e: MotionEvent) {
        val x = (e.x / renderer.fontWidth).toInt()
        val y = (e.y / renderer.fontLineSpacing).toInt()
        session?.mouseFromUser(TerminalMouseEvent(MouseKind.Click, MouseButton.Left, x, y))
        session?.mouseFromUser(TerminalMouseEvent(MouseKind.Release, MouseButton.Left, x, y))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event) || super.onTouchEvent(event)

    // ---- keyboard ----

    override fun onCheckIsTextEditor() = inputEnabled

    override fun onCreateInputConnection(attrs: EditorInfo): InputConnection {
        attrs.inputType = InputType.TYPE_NULL
        attrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean { composing = ""; typeText(text.toString()); return true }
            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean { composing = text.toString(); return true }
            override fun finishComposingText(): Boolean { if (composing.isNotEmpty()) typeText(composing); composing = ""; return true }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (composing.isNotEmpty()) { composing = ""; return true }
                repeat(beforeLength.coerceAtLeast(1)) { send(byteArrayOf(0x7f)) }
                return true
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) key(event)
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = if (inputEnabled && key(event)) true else super.onKeyDown(keyCode, event)

    private fun send(b: ByteArray) {
        topRow = 0
        session?.typeFromUser(b)
    }

    private fun typeText(text: String) {
        if (text.isEmpty()) return
        val ctrlOn = ctrl() || false
        val altOn = alt()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            var s = String(Character.toChars(cp))
            if (ctrlOn) s = controlOf(cp)?.toString() ?: s
            if (altOn) s = "\u001b$s"
            sb.append(s)
        }
        consumeMods()
        send(sb.toString().toByteArray())
    }

    private fun controlOf(cp: Int): Char? = when (cp) {
        in 'a'.code..'z'.code -> (cp - 'a'.code + 1).toChar()
        in 'A'.code..'Z'.code -> (cp - 'A'.code + 1).toChar()
        '['.code -> '\u001b'
        '\\'.code -> '\u001c'
        ']'.code -> '\u001d'
        '^'.code -> '\u001e'
        '_'.code -> '\u001f'
        ' '.code, '@'.code -> '\u0000'
        else -> null
    }

    private fun key(e: KeyEvent): Boolean {
        if (!inputEnabled) return false
        val hwCtrl = e.isCtrlPressed || ctrl()
        val hwAlt = e.isAltPressed || alt()
        val mods = (if (hwCtrl) KeyHandler.KEYMOD_CTRL else 0) or (if (hwAlt) KeyHandler.KEYMOD_ALT else 0) or (if (e.isShiftPressed) KeyHandler.KEYMOD_SHIFT else 0)
        val app = session?.screen?.cursorKeysApplication ?: false
        val named = when (e.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007f"
            KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_INSERT,
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> KeyHandler.getCode(e.keyCode, mods, app, false)
            else -> null
        }
        if (named != null) { consumeMods(); send(named.toByteArray()); return true }
        if (e.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || e.keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT ||
            e.keyCode == KeyEvent.KEYCODE_CTRL_LEFT || e.keyCode == KeyEvent.KEYCODE_CTRL_RIGHT ||
            e.keyCode == KeyEvent.KEYCODE_ALT_LEFT || e.keyCode == KeyEvent.KEYCODE_ALT_RIGHT
        ) return true
        val cp = e.getUnicodeChar(e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        if (cp <= 0) return false
        var s = String(Character.toChars(cp))
        if (hwCtrl) s = controlOf(cp)?.toString() ?: s
        if (hwAlt) s = "\u001b$s"
        consumeMods()
        send(s.toByteArray())
        return true
    }
}
