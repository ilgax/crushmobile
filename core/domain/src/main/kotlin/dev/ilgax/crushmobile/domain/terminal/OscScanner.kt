package dev.ilgax.crushmobile.domain.terminal

/**
 * Finds the working directory a program reports with OSC 7 (`ESC ] 7 ; file://host/path BEL`) in the output stream.
 * Termux's emulator ignores OSC 7, so the session watches the bytes itself; state is kept across chunks.
 */
internal class OscScanner(private val onDirectory: (String) -> Unit) {
    private enum class State { Ground, Esc, Osc, OscEsc }

    private var state = State.Ground
    private val buf = StringBuilder()

    fun scan(data: ByteArray, length: Int) {
        for (i in 0 until length) {
            val b = data[i].toInt() and 0xff
            when (state) {
                State.Ground -> if (b == 0x1b) state = State.Esc
                State.Esc -> state = when (b) {
                    ']'.code -> { buf.setLength(0); State.Osc }
                    0x1b -> State.Esc
                    else -> State.Ground
                }
                State.Osc -> when (b) {
                    0x07 -> finish()
                    0x1b -> state = State.OscEsc
                    else -> if (buf.length < MAX) buf.append(b.toChar()) else state = State.Ground
                }
                State.OscEsc -> if (b == '\\'.code) finish() else { state = State.Ground; if (b == ']'.code) { buf.setLength(0); state = State.Osc } }
            }
        }
    }

    private fun finish() {
        state = State.Ground
        val s = buf.toString()
        if (!s.startsWith("7;")) return
        directory(s.substring(2))?.let(onDirectory)
    }

    companion object {
        private const val MAX = 4096

        /** `file://host/some%20path` becomes `/some path`; a plain absolute path is taken as it is. */
        fun directory(url: String): String? {
            val path = when {
                url.startsWith("file://") -> url.removePrefix("file://").let { rest -> rest.indexOf('/').let { if (it < 0) return null else rest.substring(it) } }
                url.startsWith("/") -> url
                else -> return null
            }
            return runCatching { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path).takeIf { it.isNotEmpty() }
        }
    }
}
