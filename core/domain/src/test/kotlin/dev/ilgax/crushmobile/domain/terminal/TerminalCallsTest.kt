package dev.ilgax.crushmobile.domain.terminal

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TerminalCallsTest {
    private fun enc(name: String, app: Boolean = false) = String(TerminalKey.encode(TerminalKey.parse(name).getOrThrow(), app), Charsets.ISO_8859_1)

    @Test fun metadataUsesCrushsFieldNamesAndOmitsEmpties() {
        assertEquals("""{"action":"read","session_id":"001"}""", TerminalResponseMetadata("read", "001").toJson())
        assertEquals(
            """{"action":"kill","session_id":"00A","command":"vim","working_dir":"/w","exited":true,"exit_code":137,"user_controlled":true}""",
            TerminalResponseMetadata("kill", "00A", "vim", "/w", true, 137, true).toJson(),
        )
    }

    @Test fun metadataParsesWhatCrushWrites() {
        val m = TerminalResponseMetadata.parse("""{"action":"start","session_id":"001","command":"ls","extra":1}""")!!
        assertEquals("001", m.sessionId)
        assertNull(TerminalResponseMetadata.parse(""))
        assertNull(TerminalResponseMetadata.parse("not json"))
    }

    @Test fun permissionParamsParse() {
        val p = TerminalPermission.parse(buildJsonObject { put("description", "run tests"); put("command", "go test"); put("working_dir", "/w") })!!
        assertEquals(TerminalPermission("run tests", "go test", "/w"), p)
        assertNull(TerminalPermission.parse(buildJsonObject { }))
        assertNull(TerminalPermission.parse(JsonPrimitive("x")))
    }

    @Test fun keyNamesParseWithCrushsMessages() {
        assertEquals("empty key", TerminalKey.parse(" ").exceptionOrNull()!!.message)
        assertEquals("unknown modifier \"foo\" in key \"foo+a\"", TerminalKey.parse("foo+a").exceptionOrNull()!!.message)
        assertEquals("\"ctrl\" is a modifier, not a key", TerminalKey.parse("ctrl").exceptionOrNull()!!.message)
        assertEquals("unknown key \"nope\"", TerminalKey.parse("nope").exceptionOrNull()!!.message)
    }

    @Test fun keysEncodeAsXterm() {
        assertEquals("\r", enc("enter"))
        assertEquals("\t", enc("tab"))
        assertEquals("\u001b[Z", enc("shift+tab"))
        assertEquals("\u0003", enc("ctrl+c"))
        assertEquals("\u001b[A", enc("up"))
        assertEquals("\u001bOA", enc("up", app = true))
        assertEquals("\u001b[1;5C", enc("ctrl+right"))
        assertEquals("\u001b[5~", enc("pageup"))
        assertEquals("\u001bOP", enc("f1"))
        assertEquals("\u001bx", enc("alt+x"))
        assertEquals("\u001b[3~", enc("delete"))
        assertArrayEquals(byteArrayOf(0x7f), TerminalKey.encode(TerminalKey.parse("backspace").getOrThrow(), false))
    }

    @Test fun mouseValidation() {
        fun m(a: String, b: String) = TerminalMouseEvent.from(TerminalMouse(a, b, 5, 7))
        assertEquals(TerminalMouseEvent(MouseKind.Click, MouseButton.Right, 4, 6), m("click", "right").getOrThrow())
        assertEquals("mouse action is required (click, release, wheel, or motion)", m("", "left").exceptionOrNull()!!.message)
        assertEquals("unknown mouse button \"x\"", m("click", "x").exceptionOrNull()!!.message)
        assertEquals("wheel needs a wheel button (wheelup or wheeldown), got \"left\"", m("wheel", "left").exceptionOrNull()!!.message)
    }

    @Test fun oscSevenSurvivesChunking() {
        var dir: String? = null
        val s = OscScanner { dir = it }
        "abc\u001b]7;file://h/ho".toByteArray().let { s.scan(it, it.size) }
        "me/x\u001b\\".toByteArray().let { s.scan(it, it.size) }
        assertEquals("/home/x", dir)
    }

    @Test fun goDurationFormatsLikeGo() {
        assertEquals("5m0s", goDuration(300_000))
        assertEquals("30s", goDuration(30_000))
        assertEquals("1.5s", goDuration(1500))
        assertEquals("250ms", goDuration(250))
        assertEquals("1h2m3s", goDuration(3_723_000))
    }

    @Test fun cardDetailMirrorsTheTui() {
        fun d(action: String, p: TerminalParams, m: TerminalResponseMetadata? = null) = TerminalCardText.detail(m, p.copy(action = action))
        assertEquals("run make", d("start", TerminalParams(command = "make")))
        assertEquals("read screen", d("read", TerminalParams()))
        assertEquals("exited with code 2", d("read", TerminalParams(), TerminalResponseMetadata("read", "001", exited = true, exitCode = 2)))
        assertEquals("send \"ls\\n\"", d("write", TerminalParams(text = "ls\n")))
        assertEquals("send enter, ctrl+c", d("write", TerminalParams(keys = listOf("enter", "ctrl+c"))))
        assertEquals("terminate session", d("kill", TerminalParams()))
        assertEquals("hand to user: log in", d("handover", TerminalParams(description = "log in")))
        assertEquals("take the keyboard", d("take", TerminalParams()))
        assertTrue(!TerminalCardText.showsBody("read") && TerminalCardText.showsBody("start"))
    }
}
