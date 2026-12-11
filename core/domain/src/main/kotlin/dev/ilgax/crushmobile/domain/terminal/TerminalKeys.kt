package dev.ilgax.crushmobile.domain.terminal

/** A key press as the terminal tool names it ("enter", "ctrl+c", "alt+enter", "shift+tab", "f5", "a"). */
public class TerminalKey internal constructor(internal val code: Code, internal val mods: Int) {
    internal sealed interface Code {
        data class Named(val name: String) : Code
        data class Char(val cp: Int) : Code
    }

    public companion object {
        public const val SHIFT: Int = 1
        public const val ALT: Int = 2
        public const val CTRL: Int = 4
        public const val META: Int = 8
        public const val HYPER: Int = 16

        private val NAMED = setOf(
            "enter", "tab", "esc", "backspace", "delete", "insert", "up", "down", "left", "right", "home", "end",
            "pageup", "pagedown", "space", "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12",
        )
        private val ALIASES = mapOf("return" to "enter", "escape" to "esc", "pgup" to "pageup", "pgdown" to "pagedown")
        private val MODIFIERS = mapOf(
            "ctrl" to CTRL, "control" to CTRL, "alt" to ALT, "option" to ALT, "shift" to SHIFT,
            "meta" to META, "super" to META, "win" to META, "windows" to META, "cmd" to META, "command" to META, "hyper" to HYPER,
        )

        /** `shell.ParseKey`; the messages are Crush's, since the agent reads them. */
        public fun parse(input: String): Result<TerminalKey> {
            val name = input.trim()
            if (name.isEmpty()) return Result.failure(IllegalArgumentException("empty key"))
            val parts = name.split("+")
            var mods = 0
            for (part in parts.dropLast(1)) {
                mods = mods or (MODIFIERS[part.lowercase()] ?: return Result.failure(IllegalArgumentException("unknown modifier \"$part\" in key \"$name\"")))
            }
            val key = parts.last()
            val lower = key.lowercase()
            val named = ALIASES[lower] ?: lower
            if (named in NAMED) return Result.success(TerminalKey(Code.Named(named), mods))
            if (parts.size == 1 && lower in MODIFIERS) return Result.failure(IllegalArgumentException("\"$name\" is a modifier, not a key"))
            if (key.codePointCount(0, key.length) == 1) return Result.success(TerminalKey(Code.Char(key.codePointAt(0)), mods))
            return Result.failure(IllegalArgumentException("unknown key \"$name\""))
        }

        /** The 1 + bitmask parameter xterm puts in modified key sequences (shift 1, alt 2, ctrl 4, meta 8). */
        private fun param(mods: Int): Int = 1 + (mods and 15)

        private val FINALS = mapOf("up" to 'A', "down" to 'B', "right" to 'C', "left" to 'D', "home" to 'H', "end" to 'F')
        private val TILDES = mapOf(
            "insert" to 2, "delete" to 3, "pageup" to 5, "pagedown" to 6,
            "f5" to 15, "f6" to 17, "f7" to 18, "f8" to 19, "f9" to 20, "f10" to 21, "f11" to 23, "f12" to 24,
        )
        private val SS3 = mapOf("f1" to 'P', "f2" to 'Q', "f3" to 'R', "f4" to 'S')

        /**
         * Bytes for [key] in the modes the program enabled (the emulator encodes keys the same way): [cursorKeysApplication]
         * is DECCKM, which makes unmodified arrows and home/end `ESC O x` instead of `ESC [ x`.
         */
        public fun encode(key: TerminalKey, cursorKeysApplication: Boolean): ByteArray {
            val m = key.mods
            val esc = "\u001b"
            val mp = m and (SHIFT or ALT or CTRL or META)
            val s: String = when (val c = key.code) {
                is Code.Named -> {
                    val n = c.name
                    when {
                        n == "enter" -> alt("\r", m)
                        n == "tab" -> if (m and SHIFT != 0) "$esc[Z" else alt("\t", m)
                        n == "esc" -> alt(esc, m)
                        n == "backspace" -> alt(if (m and CTRL != 0) "\u0008" else "\u007f", m)
                        n == "space" -> alt(if (m and CTRL != 0) "\u0000" else " ", m)
                        n in FINALS ->
                            if (mp == 0) (if (cursorKeysApplication) "${esc}O${FINALS[n]}" else "$esc[${FINALS[n]}")
                            else "$esc[1;${param(mp)}${FINALS[n]}"
                        n in TILDES -> if (mp == 0) "$esc[${TILDES[n]}~" else "$esc[${TILDES[n]};${param(mp)}~"
                        n in SS3 -> if (mp == 0) "${esc}O${SS3[n]}" else "$esc[1;${param(mp)}${SS3[n]}"
                        else -> ""
                    }
                }
                is Code.Char -> {
                    var cp = c.cp
                    if (m and SHIFT != 0 && cp in 'a'.code..'z'.code) cp -= 32
                    val ch = String(Character.toChars(cp))
                    if (m and CTRL != 0) {
                        val ctl = when (cp) {
                            in 'a'.code..'z'.code -> cp - 'a'.code + 1
                            in 'A'.code..'Z'.code -> cp - 'A'.code + 1
                            '@'.code, ' '.code, '2'.code -> 0
                            '['.code, '3'.code -> 0x1b
                            '\\'.code, '4'.code -> 0x1c
                            ']'.code, '5'.code -> 0x1d
                            '^'.code, '6'.code -> 0x1e
                            '_'.code, '7'.code -> 0x1f
                            '?'.code -> 0x7f
                            else -> -1
                        }
                        alt(if (ctl >= 0) ctl.toChar().toString() else ch, m)
                    } else alt(ch, m)
                }
            }
            return s.toByteArray(Charsets.UTF_8)
        }

        private fun alt(s: String, mods: Int): String = if (mods and (ALT or META) != 0) "\u001b$s" else s
    }
}

/** The mouse events of the tool, validated as `terminalMouseEvent` does (messages included). */
public enum class MouseKind { Click, Release, Wheel, Motion }

public enum class MouseButton { None, Left, Middle, Right, WheelUp, WheelDown, WheelLeft, WheelRight }

/** A mouse event with 0-based cell coordinates, ready for the emulator. */
public data class TerminalMouseEvent(val kind: MouseKind, val button: MouseButton, val x: Int, val y: Int) {
    public companion object {
        public fun from(m: TerminalMouse): Result<TerminalMouseEvent> {
            val button = when (m.button.lowercase()) {
                "" -> MouseButton.None
                "left" -> MouseButton.Left
                "middle" -> MouseButton.Middle
                "right" -> MouseButton.Right
                "wheelup", "wheel-up", "scrollup" -> MouseButton.WheelUp
                "wheeldown", "wheel-down", "scrolldown" -> MouseButton.WheelDown
                "wheelleft" -> MouseButton.WheelLeft
                "wheelright" -> MouseButton.WheelRight
                else -> return Result.failure(IllegalArgumentException("unknown mouse button \"${m.button}\""))
            }
            val x = maxOf(m.x - 1, 0)
            val y = maxOf(m.y - 1, 0)
            fun fail(msg: String) = Result.failure<TerminalMouseEvent>(IllegalArgumentException(msg))
            return when (m.action.lowercase()) {
                "click" -> if (button == MouseButton.None) fail("mouse button is required for a click") else Result.success(TerminalMouseEvent(MouseKind.Click, button, x, y))
                "release" -> if (button == MouseButton.None) fail("mouse button is required for a release") else Result.success(TerminalMouseEvent(MouseKind.Release, button, x, y))
                "wheel" ->
                    if (button !in setOf(MouseButton.WheelUp, MouseButton.WheelDown, MouseButton.WheelLeft, MouseButton.WheelRight)) {
                        fail("wheel needs a wheel button (wheelup or wheeldown), got \"${m.button}\"")
                    } else Result.success(TerminalMouseEvent(MouseKind.Wheel, button, x, y))
                "motion" -> Result.success(TerminalMouseEvent(MouseKind.Motion, button, x, y))
                "" -> fail("mouse action is required (click, release, wheel, or motion)")
                else -> fail("unknown mouse action \"${m.action}\"")
            }
        }
    }
}
