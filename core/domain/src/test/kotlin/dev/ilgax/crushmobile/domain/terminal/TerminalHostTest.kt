package dev.ilgax.crushmobile.domain.terminal

import dev.ilgax.crushmobile.api.model.TerminalCall
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TerminalHostTest {
    private val chat = "chat-1"

    private class Rig(scope: TestScope, limits: TerminalLimits) {
        val launcher = FakeLauncher()
        val screens = FakeScreens()
        val host = TerminalHost(launcher, screens, scope.backgroundScope, workingDir = { "/work" }, now = { scope.currentTime }, limits = limits)
    }

    private fun TestScope.rig(limits: TerminalLimits = TerminalLimits()) = Rig(this, limits)

    private fun params(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(build)

    private suspend fun Rig.exec(op: String, chatId: String = chat, p: JsonObject? = null) = host.exec(chatId, "tc", op, p)

    private fun meta(r: TerminalCallResult) = Json.parseToJsonElement(r.metadata!!).jsonObject

    // ---- start ----

    @Test fun startWithoutWaitingLetsTheAgentDrive() = runTest {
        val r = rig()
        val res = r.exec("start", p = params { put("action", "start"); put("command", "echo hi"); put("wait", false) })
        assertFalse(res.isError)
        assertTrue("Terminal session 001 started with command: echo hi" in res.content, res.content)
        assertTrue("read-only mode" in res.content)
        assertEquals(listOf(FakeLauncher.StartedCall("echo hi", "/work", 80, 24)), r.launcher.started)
        val s = r.host.sessions.value.single()
        assertTrue(s.agentDriven)
        assertEquals(chat, s.owner)
        assertEquals("""{"action":"start","session_id":"001","command":"echo hi"}""", res.metadata)
    }

    @Test fun startUsesTheCallsWorkingDir() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "ls"); put("working_dir", "/srv/app"); put("wait", false) })
        assertEquals("/srv/app", r.launcher.started.single().dir)
    }

    @Test fun startWaitsForTheUserUntilTheCommandExits() = runTest {
        val r = rig()
        val call = async { r.exec("start", p = params { put("command", "make") }) }
        runCurrent()
        assertFalse(call.isCompleted)
        assertFalse(r.host.sessions.value.single().agentDriven)
        r.launcher.processes.single().print("building\r\n")
        r.launcher.processes.single().exit(3)
        val res = call.await()
        assertTrue("finished (command: make, exit code 3)" in res.content, res.content)
        assertTrue("<transcript>\nbuilding\n</transcript>" in res.content, res.content)
        val m = meta(res)
        assertEquals(true, m["exited"]!!.jsonPrimitive.boolean)
        assertEquals(3, m["exit_code"]!!.jsonPrimitive.int)
    }

    @Test fun startReturnsWhenTheUserHandsTheKeyboardToTheAgent() = runTest {
        val r = rig()
        val call = async { r.exec("start", p = params { put("command", "sudo -v") }) }
        runCurrent()
        val s = r.host.sessions.value.single()
        r.launcher.processes.single().print("done\r\n")
        runCurrent()
        r.host.handKeyboard(s, toAgent = true)
        val res = call.await()
        assertTrue("The user handed you the keyboard of terminal session 001" in res.content, res.content)
        assertTrue("<screen>\ndone\n</screen>" in res.content)
        assertTrue("Screen is 80 columns by 24 rows" in res.content)
    }

    @Test fun startGivesTheUserFiveMinutesThenReportsBack() = runTest {
        val r = rig()
        val call = async { r.exec("start", p = params { put("command", "vim") }) }
        runCurrent()
        advanceTimeBy(5 * 60_000L - 1)
        assertFalse(call.isCompleted)
        advanceTimeBy(2)
        val res = call.await()
        assertTrue("is still running after 5m0s" in res.content, res.content)
        assertEquals(true, meta(res)["user_controlled"]!!.jsonPrimitive.boolean)
    }

    @Test fun onlyOneTerminalRunsAtATime() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        val again = r.exec("start", p = params { put("command", "b"); put("wait", false) })
        assertTrue(again.isError)
        assertTrue("an interactive session is already running: 001" in again.content, again.content)
        val other = r.exec("start", "chat-2", params { put("command", "b"); put("wait", false) })
        assertTrue("from another chat" in other.content, other.content)
    }

    @Test fun aFinishedSessionMakesRoomForTheNextWithTheNextId() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.launcher.processes[0].exit(0)
        runCurrent()
        val res = r.exec("start", p = params { put("command", "b"); put("wait", false) })
        assertFalse(res.isError, res.content)
        assertEquals("002", meta(res)["session_id"]!!.jsonPrimitive.content)
        assertEquals(listOf("001", "002"), r.host.sessions.value.map { it.id })
    }

    @Test fun startFailureIsAnError() = runTest {
        val r = rig()
        r.launcher.failWith = java.io.IOException("no channel")
        val res = r.exec("start", p = params { put("command", "a"); put("wait", false) })
        assertTrue(res.isError)
        assertEquals("could not start terminal session: no channel", res.content)
    }

    // ---- ownership ----

    @Test fun theAgentCannotTypeWhileTheUserHoldsTheKeyboard() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.host.handKeyboard(r.host.sessions.value.single(), toAgent = false)
        val res = r.exec("write", p = params { put("text", "x") })
        assertTrue(res.isError)
        assertTrue("the user holds the keyboard of terminal session 001" in res.content, res.content)
        assertTrue(r.exec("kill").isError)
        assertFalse(r.exec("read").isError)
    }

    @Test fun takeGivesTheAgentTheKeyboardBack() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.host.handKeyboard(r.host.sessions.value.single(), toAgent = false)
        val res = r.exec("take")
        assertTrue("You now hold the keyboard of terminal session 001" in res.content, res.content)
        assertTrue(r.host.sessions.value.single().agentDriven)
        assertFalse(r.exec("write", p = params { put("text", "x") }).isError)
    }

    @Test fun handoverGivesTheUserTheKeyboardAndWaits() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "login"); put("wait", false) })
        val call = async { r.exec("handover", p = params { put("description", "enter the password") }) }
        runCurrent()
        val s = r.host.sessions.value.single()
        assertFalse(s.agentDriven)
        r.host.handKeyboard(s, toAgent = true)
        assertTrue("handed you the keyboard" in call.await().content)
    }

    @Test fun handoverWithoutWaitingReturnsAtOnce() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "login"); put("wait", false) })
        val res = r.exec("handover", p = params { put("wait", false) })
        assertTrue("The user now holds the keyboard" in res.content)
        assertEquals(true, meta(res)["user_controlled"]!!.jsonPrimitive.boolean)
    }

    @Test fun anotherChatCannotSeeTheSession() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        val res = r.exec("read", "chat-2", params { put("session_id", "001") })
        assertEquals("terminal session not found: 001", res.content)
        assertEquals("no terminal session is running", r.exec("read", "chat-2").content)
    }

    @Test fun inspectDescribesTheSession() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        val m = meta(r.exec("inspect", p = params { put("action", "write") }))
        assertEquals("001", m["session_id"]!!.jsonPrimitive.content)
        assertEquals("a", m["command"]!!.jsonPrimitive.content)
        assertNull(m["user_controlled"])
    }

    // ---- write and paste ----

    @Test fun writeSendsTextAndKeysThenSettles() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        val before = currentTime
        val call = async {
            r.exec("write", p = params { put("text", "ls"); putJsonArray("keys") { add(JsonPrimitive("enter")); add(JsonPrimitive("ctrl+c")) } })
        }
        runCurrent()
        assertFalse(call.isCompleted)
        r.launcher.processes.single().print("file1\r\n")
        advanceTimeBy(250)
        val res = call.await()
        assertEquals(250, currentTime - before)
        assertEquals("ls\r\u0003", r.launcher.processes.single().input())
        assertTrue(res.content.startsWith("Sent 2 bytes and 2 keystrokes to terminal session 001. Session: running."), res.content)
        assertTrue("<screen>\nfile1\n</screen>" in res.content)
        assertEquals("write", meta(res)["action"]!!.jsonPrimitive.content)
    }

    @Test fun settleMsIsCapped() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        val before = currentTime
        r.exec("write", p = params { put("text", "x"); put("settle_ms", 60_000) })
        assertEquals(10_000, currentTime - before)
    }

    @Test fun anUnknownKeyIsRejectedWithCrushsMessage() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        val res = r.exec("write", p = params { putJsonArray("keys") { add(JsonPrimitive("bogus")) } })
        assertTrue(res.isError)
        assertEquals("unknown key \"bogus\"", res.content)
    }

    @Test fun writeToAnExitedSessionFails() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.launcher.processes.single().exit(0)
        runCurrent()
        val res = r.exec("write", p = params { put("text", "x") })
        assertEquals("session 001 has already exited; nothing was sent", res.content)
    }

    @Test fun pasteGoesThroughTheScreen() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        val res = r.exec("paste", p = params { put("text", "hello") })
        runCurrent()
        assertEquals(listOf("hello"), r.screens.screens.single().pastes)
        assertEquals("[paste]hello", r.launcher.processes.single().input())
        assertTrue(res.content.startsWith("Pasted 5 characters into terminal session 001."), res.content)
    }

    @Test fun mouseEventsAreValidatedAndPassedOn() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        r.exec("write", p = params { put("mouse", buildJsonObject { put("action", "click"); put("button", "left"); put("x", 3); put("y", 2) }) })
        assertEquals(listOf(TerminalMouseEvent(MouseKind.Click, MouseButton.Left, 2, 1)), r.screens.screens.single().mice)
        val bad = r.exec("write", p = params { put("mouse", buildJsonObject { put("action", "click"); put("x", 1); put("y", 1) }) })
        assertEquals("mouse button is required for a click", bad.content)
    }

    // ---- read ----

    @Test fun readShowsScreenStatusAndGeometry() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "top"); put("wait", false) })
        val screen = r.screens.screens.single()
        screen.cursor = ScreenCursor(4, 2, true)
        screen.inAltScreen = true
        r.launcher.processes.single().print("hello  \r\nworld")
        runCurrent()
        val res = r.exec("read")
        assertEquals(
            "<screen>\nhello\r\nworld\n</screen>".replace("\r", ""),
            res.content.substringBefore("</screen>").plus("</screen>").replace("\r", ""),
        )
        assertTrue("Session 001: running. You hold the keyboard." in res.content)
        assertTrue(
            "Screen is 80 columns by 24 rows. Cursor at row 3, column 5 (the program hid its cursor). Working dir: /work. " +
                "The program is drawing a full-screen TUI (alternate screen)" in res.content,
            res.content,
        )
        assertEquals("""{"action":"read","session_id":"001","command":"top"}""", res.metadata)
    }

    @Test fun readReportsAnExitAndScrollback() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "false"); put("wait", false) })
        r.screens.screens.single().scrollback = "old line"
        r.launcher.processes.single().exit(1)
        runCurrent()
        val res = r.exec("read", p = params { put("include_scrollback", true) })
        assertTrue("<scrollback>\nold line\n</scrollback>" in res.content)
        assertTrue("Session 001: exited (exit code 1)." in res.content, res.content)
        assertEquals("""{"action":"read","session_id":"001","command":"false","exited":true,"exit_code":1}""", res.metadata)
    }

    @Test fun readReportsTheBellForTenSeconds() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        advanceTimeBy(1_000)
        r.screens.screens.single().ring()
        assertTrue("rang the terminal bell just now" in r.exec("read").content)
        advanceTimeBy(10_001)
        assertFalse("bell" in r.exec("read").content)
    }

    @Test fun readWithWaitSecondsBlocksUntilExit() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sleep"); put("wait", false) })
        val call = async { r.exec("read", p = params { put("wait_seconds", 20) }) }
        runCurrent()
        advanceTimeBy(5000)
        assertFalse(call.isCompleted)
        r.launcher.processes.single().exit(0)
        val res = call.await()
        assertEquals(5000, currentTime)
        assertTrue("Session 001: exited." in res.content)
    }

    @Test fun readWaitSecondsIsCappedAtFiveMinutes() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sleep"); put("wait", false) })
        val call = async { r.exec("read", p = params { put("wait_seconds", Int.MAX_VALUE) }) }
        advanceTimeBy(300_001)
        runCurrent()
        assertTrue(call.isCompleted)
        assertTrue("Session 001: running." in call.await().content)
    }

    @Test fun waitForFindsTextThatAppearsLater() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "install"); put("wait", false) })
        val call = async { r.exec("read", p = params { put("wait_for", "Proceed?"); put("wait_seconds", 30) }) }
        runCurrent()
        delay(1000)
        r.launcher.processes.single().print("Proceed? [y/N]")
        val res = call.await()
        assertTrue(res.content.contains("\"Proceed?\" is on the screen. Session 001: running."), res.content)
        assertTrue(currentTime in 1000..1100, "polled every 50ms, took $currentTime")
    }

    @Test fun waitForTimesOutAndDefaultsToThirtySeconds() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "install"); put("wait", false) })
        val call = async { r.exec("read", p = params { put("wait_for", "never") }) }
        advanceTimeBy(29_900)
        runCurrent()
        assertFalse(call.isCompleted)
        advanceTimeBy(200)
        runCurrent()
        assertTrue("\"never\" did not show up on the screen." in call.await().content)
    }

    @Test fun waitForStopsWhenTheCommandExits() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "x"); put("wait", false) })
        val call = async { r.exec("read", p = params { put("wait_for", "zzz"); put("wait_seconds", 100) }) }
        runCurrent()
        advanceTimeBy(500)
        r.launcher.processes.single().exit(0)
        val res = call.await()
        assertTrue("did not show up" in res.content)
        assertTrue(currentTime < 1000)
    }

    // ---- kill ----

    @Test fun killReturnsTheTranscriptAndAKillExitCode() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "tail -f log"); put("wait", false) })
        r.launcher.processes.single().print("line 1\r\n")
        runCurrent()
        val res = r.exec("kill")
        assertTrue(r.launcher.processes.single().killed)
        assertEquals("Session terminated. Exit code 137.\n\n<transcript>\nline 1\n</transcript>", res.content.replace("\r", ""))
        assertEquals("""{"action":"kill","session_id":"001","command":"tail -f log","exited":true,"exit_code":137}""", res.metadata)
        assertTrue(r.host.sessions.value.single().exited)
    }

    @Test fun killingAFinishedSessionSaysSo() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.launcher.processes.single().exit(0)
        runCurrent()
        val res = r.exec("kill")
        assertTrue(res.content.startsWith("The session had already exited."), res.content)
        assertTrue("<transcript>\nno output\n</transcript>" in res.content)
    }

    @Test fun anExitCodeFromTheShellIsKept() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.launcher.processes.single().exit(130)
        runCurrent()
        assertEquals(130, r.host.sessions.value.single().exitCode)
    }

    @Test fun aLostConnectionCountsAsExitOne() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.launcher.processes.single().exit(null)
        runCurrent()
        assertEquals(1, r.host.sessions.value.single().exitCode)
    }

    // ---- calls from the server ----

    private fun call(id: String, op: String, p: JsonObject? = null) = TerminalCall(id = id, clientId = "c", sessionId = chat, toolCallId = "t$id", op = op, params = p)

    @Test fun handleAnswersWithTheCallId() = runTest {
        val r = rig()
        val answers = ArrayList<Pair<String, TerminalCallResult>>()
        r.host.handle(call("call-1", "start", params { put("command", "a"); put("wait", false) })) { id, res -> answers += id to res }
        runCurrent()
        assertEquals("call-1", answers.single().first)
        assertTrue("started" in answers.single().second.content)
    }

    @Test fun cancelWithdrawsAnInFlightCallWithoutAnAnswer() = runTest {
        val r = rig()
        val answers = ArrayList<String>()
        r.host.handle(call("call-1", "start", params { put("command", "a") })) { id, _ -> answers += id }
        runCurrent()
        assertTrue(answers.isEmpty())
        r.host.handle(call("call-1", "cancel", null)) { id, _ -> answers += id }
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertTrue(answers.isEmpty())
        assertFalse(r.host.sessions.value.single().exited)
    }

    @Test fun anUnknownOpIsAnErrorResult() = runTest {
        val r = rig()
        val res = r.exec("frobnicate")
        assertTrue(res.isError)
        assertEquals("unknown terminal operation \"frobnicate\"", res.content)
    }

    @Test fun killAllEndsEveryRunningCommand() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        r.host.killAll()
        assertTrue(r.launcher.processes.single().killed)
        assertTrue(r.host.sessions.value.isEmpty())
    }

    // ---- the panel's side ----

    @Test fun closingARunningTerminalKillsItAndAFinishedOneIsDropped() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        val s = r.host.sessions.value.single()
        r.host.close(s)
        runCurrent()
        assertTrue(r.launcher.processes.single().killed)
        assertTrue(s.exited)
        r.host.close(s)
        assertTrue(r.host.sessions.value.isEmpty())
    }

    @Test fun userTypingGoesToTheProgramOnlyWhenTheUserHoldsTheKeyboard() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        val s = r.host.sessions.value.single()
        s.typeFromUser("nope".toByteArray())
        runCurrent()
        assertEquals("", r.launcher.processes.single().input())
        r.host.handKeyboard(s, toAgent = false)
        s.typeFromUser("yes".toByteArray())
        runCurrent()
        assertEquals("yes", r.launcher.processes.single().input())
    }

    @Test fun theSizeFollowsTheKeyboardHolder() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        val s = r.host.sessions.value.single()
        s.setView(60, 12, 50)
        assertEquals(60 to 50, s.size) // the agent holds it: ghost fullscreen
        r.host.handKeyboard(s, toAgent = false)
        assertEquals(60 to 12, s.size)
        assertTrue(r.launcher.processes.single().resizes.containsAll(listOf(60 to 50, 60 to 12)))
    }

    @Test fun workingDirFollowsOsc7() = runTest {
        val r = rig()
        r.exec("start", p = params { put("command", "sh"); put("wait", false) })
        r.launcher.processes.single().print("\u001b]7;file://host/home/me/my%20proj\u0007")
        runCurrent()
        assertEquals("/home/me/my proj", r.host.sessions.value.single().workingDir)
    }

    @Test fun finishedSessionsAgeOut() = runTest {
        val r = rig(TerminalLimits(retainMinutes = 1))
        r.exec("start", p = params { put("command", "a"); put("wait", false) })
        advanceTimeBy(1_000)
        r.launcher.processes.single().exit(0)
        runCurrent()
        advanceTimeBy(61_000)
        r.exec("start", p = params { put("command", "b"); put("wait", false) })
        assertEquals(listOf("002"), r.host.sessions.value.map { it.id })
        assertNotNull(r.host.sessions.value.single())
    }
}
