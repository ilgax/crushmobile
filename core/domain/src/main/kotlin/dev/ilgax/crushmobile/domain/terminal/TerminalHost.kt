package dev.ilgax.crushmobile.domain.terminal

import dev.ilgax.crushmobile.api.CrushJson
import dev.ilgax.crushmobile.api.model.TerminalCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** `tools.BashNoOutput`: what an empty screen or transcript reads as. */
internal const val NO_OUTPUT = "no output"

/** `terminalUnavailableMessage`; the app answers it when a terminal cannot be started at all. */
public const val TERMINAL_UNAVAILABLE: String =
    "the terminal tool is unavailable in this environment: no terminal is attached. Run the command with bash instead, or ask the user to run it themselves"

/** Something the user should hear about a terminal: it opened for them, or the agent handed it over. */
public data class TerminalNotice(val sessionId: String, val chat: String, val message: String)

/**
 * The half of Crush's terminal tool that runs where the PTYs live (`tools.ExecTerminal` and `terminalHost` of v1.0.0, D66).
 * The agent's half inside `crush server` validated the call and got the user's permission; what arrives here is an op
 * (start, read, write, paste, kill, handover, take, inspect) with the tool's parameters, run against the sessions of
 * this host and answered with the text and metadata the agent reads. Sessions are PTYs on the machine the app's SSH
 * connection leads to; their screens are emulated by [screens].
 *
 * Like Crush's manager only one command runs at a time per host; finished sessions stay readable for a while. Every
 * session belongs to the chat session whose agent started it, and another chat sees nothing of it.
 */
public class TerminalHost(
    private val launcher: TerminalLauncher,
    private val screens: TerminalScreenFactory,
    private val scope: CoroutineScope,
    /** The folder new sessions start in unless the call names one: the workspace path. */
    private val workingDir: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
    public val limits: TerminalLimits = TerminalLimits(),
) {
    private val startLock = Mutex()
    private val registry = Any()
    private val byId = LinkedHashMap<String, TerminalSession>()
    private var counter = 0L

    private val _sessions = MutableStateFlow<List<TerminalSession>>(emptyList())

    /** Every session still known (running, or finished and not yet aged out), oldest first; the panel lists them. */
    public val sessions: StateFlow<List<TerminalSession>> = _sessions.asStateFlow()

    private val _notices = MutableSharedFlow<TerminalNotice>(extraBufferCapacity = 16)

    /** A session opened for the user to act in, or handed over to them. */
    public val notices: SharedFlow<TerminalNotice> = _notices.asSharedFlow()

    private val calls = HashMap<String, Job>()

    // ---- calls from the server ----

    /**
     * Runs a `terminal_call` event: an op the agent asked for, answered through [answer] with the call's id (the REST
     * `terminal/result`). An op `cancel` withdraws the call with that id: its work stops and nothing is answered.
     */
    public fun handle(call: TerminalCall, answer: suspend (callId: String, result: TerminalCallResult) -> Unit) {
        if (call.op == TerminalOp.CANCEL) {
            synchronized(calls) { calls.remove(call.id) }?.cancel()
            return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                exec(call.sessionId, call.toolCallId, call.op, call.params)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error(e.message ?: e.javaClass.simpleName)
            } finally {
                synchronized(calls) { calls.remove(call.id) }
            }
            answer(call.id, result)
        }
        synchronized(calls) { calls[call.id] = job }
        job.start()
    }

    /** Ends every running command and forgets the sessions (the workspace closed or the connection went away). */
    public fun killAll() {
        val all = synchronized(registry) { byId.values.toList().also { byId.clear() } }
        _sessions.value = emptyList()
        synchronized(calls) { calls.values.toList().also { calls.clear() } }.forEach { it.cancel() }
        all.forEach { it.kill() }
    }

    // ---- what the panel does ----

    /** The user closes a terminal (`ctrl+q`): kills the command. A finished one is dropped. */
    public fun close(session: TerminalSession) {
        if (session.exited) {
            synchronized(registry) { byId.remove(session.id) }
            publish()
        } else {
            session.kill()
        }
    }

    /** `ctrl+t` on a terminal the agent started: moves the keyboard between the user and the agent. */
    public fun handKeyboard(session: TerminalSession, toAgent: Boolean) {
        if (session.exited || session.owner.isEmpty()) return
        if (toAgent) session.handToAgent(session.owner) else session.handToUser()
    }

    private fun publish() {
        _sessions.value = synchronized(registry) { byId.values.sortedBy { it.id.toLong(16) } }
    }

    // ---- ExecTerminal ----

    /** `tools.ExecTerminal`. [chat] is the chat session of the call. */
    public suspend fun exec(chat: String, toolCallId: String, op: String, rawParams: JsonElement?): TerminalCallResult {
        val params = try {
            if (rawParams == null) TerminalParams() else CrushJson.decodeFromJsonElement(TerminalParams.serializer(), rawParams)
        } catch (e: Exception) {
            return error("invalid terminal parameters: ${e.message}")
        }
        return when (op) {
            TerminalOp.INSPECT -> inspect(chat, params)
            TerminalOp.START -> start(chat, params)
            TerminalOp.READ -> read(chat, params)
            TerminalOp.WRITE -> write(chat, params)
            TerminalOp.PASTE -> paste(chat, params)
            TerminalOp.KILL -> kill(chat, params)
            TerminalOp.HANDOVER -> handover(chat, params)
            TerminalOp.TAKE -> take(chat, params)
            else -> error("unknown terminal operation \"$op\"")
        }
    }

    private fun error(content: String) = TerminalCallResult(content, isError = true)

    private fun result(content: String, meta: TerminalResponseMetadata) = TerminalCallResult(content, meta.toJson())

    private fun agentControls(s: TerminalSession, chat: String) = s.owner == chat && s.agentDriven

    private fun keyboardHolder(s: TerminalSession, chat: String) =
        if (agentControls(s, chat)) "You hold the keyboard." else "The user holds the keyboard; ask for it with take before typing."

    private fun startWaits(p: TerminalParams) = p.wait != false

    /** `inspect`: describes a session the agent wants to type into, which needs the keyboard, or to take, which needs the user to hold it. */
    private fun inspect(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, p.action != TerminalOp.TAKE).getOrElse { return error(it.message.orEmpty()) }
        return result(
            "",
            TerminalResponseMetadata(
                TerminalOp.INSPECT, s.id, s.command, s.workingDir, s.exited, s.exitCode, userControlled = !agentControls(s, chat),
            ),
        )
    }

    // ---- start ----

    private suspend fun start(chat: String, p: TerminalParams): TerminalCallResult {
        val dir = p.workingDir.ifEmpty { workingDir() }
        val agentDriven = !startWaits(p)
        val session = startLock.withLock {
            cleanup()
            synchronized(registry) { byId.values.firstOrNull { !it.exited } }?.let { active ->
                if (active.owner.isNotEmpty() && active.owner != chat) {
                    return error("a terminal from another chat is already running, and only one can run at a time. You cannot see or end it; ask the user to close it from its panel, or use the bash tool instead")
                }
                return error(
                    "an interactive session is already running: ${active.id}. If you hold its keyboard, drive it with read/write or end it with kill first; " +
                        "if the user holds it, wait for them (read with wait_seconds) or ask for the keyboard with take",
                )
            }
            if (dir.isEmpty()) return error("could not start terminal session: interactive session: working directory is required")
            val process = try {
                launcher.start(p.command, dir, limits.defaultCols, limits.defaultRows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return error("could not start terminal session: ${e.message ?: e.javaClass.simpleName}")
            }
            val id = synchronized(registry) { "%03X".format(++counter) }
            TerminalSession(
                id, p.command, dir, chat, agentDriven, process, scope, now, screens,
                limits.defaultCols, limits.defaultRows, limits.scrollbackRows,
            ).also { s ->
                synchronized(registry) { byId[id] = s }
                publish()
            }
        }
        _notices.tryEmit(
            TerminalNotice(
                session.id, chat,
                if (agentDriven) "The agent is working in a terminal you can watch" else "The agent opened a terminal for you to act in",
            ),
        )
        val meta = TerminalResponseMetadata(TerminalOp.START, session.id, p.command)
        if (!agentDriven) return waitForUser(session, chat, meta)
        val example = "\"y\\\\r\""
        return result(
            "Terminal session ${session.id} started with command: ${p.command}\n\n" +
                "The terminal is open on the user's screen in read-only mode: they can watch but not type into it.\n\n" +
                "Next steps: read to see the current screen (set wait_seconds to block until it exits instead of polling), " +
                "write to send keystrokes (for example $example to answer a prompt), handover when the user must type (a password, a choice only they can make), " +
                "and kill to end the session.\n\n" +
                "The session keeps running until the command exits or it is killed.",
            meta,
        )
    }

    /** Drops finished sessions past the retention time or the cap (`cleanupLocked`). */
    private fun cleanup() {
        val changed = synchronized(registry) {
            var removed = false
            val ageLimit = limits.retainMinutes * 60_000L
            byId.values.toList().forEach { s ->
                if (s.exited && s.completedAt > 0 && now() - s.completedAt > ageLimit) { byId.remove(s.id); removed = true }
            }
            while (byId.size > limits.maxSessions) {
                val oldest = byId.values.filter { it.exited }.minByOrNull { it.id.toLong(16) } ?: break
                byId.remove(oldest.id); removed = true
            }
            removed
        }
        if (changed) publish()
    }

    /**
     * Pauses the agent while the user works in the terminal. Returns once the command exits, the user hands the keyboard
     * to the agent or closes the terminal (which kills it), the wait budget elapses, or the call is cancelled.
     */
    private suspend fun waitForUser(s: TerminalSession, chat: String, meta0: TerminalResponseMetadata): TerminalCallResult {
        withTimeoutOrNull(limits.startWaitMs) { s.state.first { it.exited || (it.owner == chat && it.agentDriven) } }
        var meta = meta0.copy(exited = s.exited, exitCode = s.exitCode)
        val output = when {
            s.exited -> {
                val transcript = s.captureText().ifEmpty { NO_OUTPUT }
                "Terminal session ${s.id} finished (command: ${s.command}, exit code ${s.exitCode}).\n\n<transcript>\n$transcript\n</transcript>"
            }
            agentControls(s, chat) ->
                "The user handed you the keyboard of terminal session ${s.id} (command: ${s.command}): drive it with write or paste, hand it back with handover, or end it with kill.\n\n" +
                    "<screen>\n${screenText(s)}\n</screen>\n\n${geometry(s)}"
            else -> {
                // The wait budget elapsed with the user still working: hand control back with the current screen.
                meta = meta.copy(userControlled = true)
                "Terminal session ${s.id} (command: ${s.command}) is still running after ${goDuration(limits.startWaitMs)}; the user may still be working in it.\n\n" +
                    "Keep waiting with read (wait_seconds), or ask the user for the keyboard with take. The session ends when the command exits or it is killed.\n\n" +
                    "<screen>\n${screenText(s)}\n</screen>"
            }
        }
        return result(output, meta)
    }

    private fun screenText(s: TerminalSession) = s.screenText().ifEmpty { NO_OUTPUT }

    // ---- handover and take ----

    private suspend fun handover(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, true).getOrElse { return error(it.message.orEmpty()) }
        if (s.exited) return error("session ${s.id} has already exited; there is nothing to hand over")
        s.handToUser()
        _notices.tryEmit(TerminalNotice(s.id, chat, p.description.ifEmpty { "The agent handed you the terminal" }))
        val meta = TerminalResponseMetadata(TerminalOp.HANDOVER, s.id, s.command)
        if (startWaits(p)) return waitForUser(s, chat, meta)
        return result(
            "The user now holds the keyboard of terminal session ${s.id}; you cannot type into it until they hand it back or you take it with take. " +
                "Read it to follow along: wait_seconds blocks until the keyboard changes hands or the command exits.",
            meta.copy(userControlled = true),
        )
    }

    private fun take(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, false).getOrElse { return error(it.message.orEmpty()) }
        if (s.exited) return error("session ${s.id} has already exited; there is nothing to take")
        s.handToAgent(chat)
        return result(
            "You now hold the keyboard of terminal session ${s.id}; the user watches a read-only view. Drive it with write or paste, hand it back with handover, or end it with kill.\n\n" +
                "<screen>\n${screenText(s)}\n</screen>\n\n${geometry(s)}",
            TerminalResponseMetadata(TerminalOp.TAKE, s.id, s.command),
        )
    }

    // ---- read ----

    /** How long a read may block, capped before it is multiplied so a huge wait_seconds cannot overflow (`readWait`). */
    private fun readWait(p: TerminalParams): Long {
        if (p.waitFor.isNotEmpty() && p.waitSeconds <= 0) return limits.waitForDefaultMs
        val limit = (limits.maxReadWaitMs / 1000).toInt()
        return minOf(maxOf(p.waitSeconds, 0), limit) * 1000L
    }

    /** Blocks until [text] is on the screen, the session exits, the keyboard changes hands, or [wait] elapses. */
    private suspend fun waitForText(s: TerminalSession, text: String, wait: Long): Boolean {
        val rev = s.state.value.rev
        return withTimeoutOrNull(wait) {
            while (true) {
                if (s.screenText().contains(text)) return@withTimeoutOrNull true
                val st = s.state.value
                if (st.exited || st.rev != rev) return@withTimeoutOrNull s.screenText().contains(text)
                delay(limits.waitForPollMs)
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
    }

    private suspend fun read(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, false).getOrElse { return error(it.message.orEmpty()) }
        var waitNote = ""
        val wait = readWait(p)
        if (p.waitFor.isNotEmpty()) {
            val found = waitForText(s, p.waitFor, wait)
            waitNote = if (found) "${quote(p.waitFor)} is on the screen." else "${quote(p.waitFor)} did not show up on the screen."
        } else if (wait > 0 && !s.exited) {
            val rev = s.state.value.rev
            withTimeoutOrNull(wait) { s.state.first { it.exited || it.rev != rev } }
        }
        val parts = ArrayList<String>()
        if (p.includeScrollback) s.scrollbackText().takeIf { it.isNotEmpty() }?.let { parts += "<scrollback>\n$it\n</scrollback>" }
        parts += "<screen>\n${screenText(s)}\n</screen>"
        var status = "Session ${s.id}: ${sessionStatus(s)}."
        if (!s.exited) status += " " + keyboardHolder(s, chat)
        if (waitNote.isNotEmpty()) status = "$waitNote $status"
        parts += status
        parts += geometry(s)
        return result(
            parts.joinToString("\n\n"),
            TerminalResponseMetadata(
                TerminalOp.READ, s.id, s.command, exited = s.exited, exitCode = s.exitCode,
                userControlled = !s.exited && !agentControls(s, chat),
            ),
        )
    }

    private fun sessionStatus(s: TerminalSession): String =
        if (!s.exited) "running" else if (s.exitCode != 0) "exited (exit code ${s.exitCode})" else "exited"

    /** What an agent needs between keystrokes: logical size, cursor (even hidden), reported directory, full-screen TUI, a bell. */
    private fun geometry(s: TerminalSession): String {
        val (cols, rows) = s.size
        var g = "Screen is $cols columns by $rows rows"
        val c = s.screen.cursor()
        if (c.x >= 0) {
            g += ". Cursor at row ${c.y + 1}, column ${c.x + 1}" + if (c.hidden) " (the program hid its cursor)" else ""
        }
        s.workingDir.takeIf { it.isNotEmpty() }?.let { g += ". Working dir: $it" }
        if (s.inAltScreen) g += ". The program is drawing a full-screen TUI (alternate screen)"
        val bell = s.lastBellMs
        if (bell > 0 && now() - bell < limits.bellReportMs) g += ". The program rang the terminal bell just now"
        return g
    }

    // ---- write, paste, kill ----

    private suspend fun write(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, true).getOrElse { return error(it.message.orEmpty()) }
        if (s.exited) return error("session ${s.id} has already exited; nothing was sent")
        if (p.text.isNotEmpty()) {
            try { s.write(p.text.toByteArray()) } catch (e: java.io.IOException) { return error("could not write to session ${s.id}: ${e.message}") }
        }
        for (name in p.keys) {
            val key = TerminalKey.parse(name).getOrElse { return error(it.message.orEmpty()) }
            try { s.sendKey(key) } catch (e: java.io.IOException) { return error(e.message.orEmpty()) }
        }
        p.mouse?.let { m ->
            val event = TerminalMouseEvent.from(m).getOrElse { return error(it.message.orEmpty()) }
            s.sendMouse(event)
        }
        val sent = "Sent ${p.text.toByteArray().size} bytes and ${p.keys.size} keystrokes to terminal session ${s.id}"
        return writeResult(s, TerminalOp.WRITE, sent, p)
    }

    private suspend fun paste(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, true).getOrElse { return error(it.message.orEmpty()) }
        if (s.exited) return error("session ${s.id} has already exited; nothing was pasted")
        try { s.paste(p.text) } catch (e: java.io.IOException) { return error("could not paste to session ${s.id}: ${e.message}") }
        return writeResult(s, TerminalOp.PASTE, "Pasted ${p.text.toByteArray().size} characters into terminal session ${s.id}", p)
    }

    private suspend fun writeResult(s: TerminalSession, action: String, sent: String, p: TerminalParams): TerminalCallResult {
        val settle = if (p.settleMs > 0) minOf(p.settleMs.toLong(), limits.writeSettleMaxMs) else limits.writeSettleMs
        delay(settle)
        return result(
            "$sent. Session: ${sessionStatus(s)}.\n\n<screen>\n${screenText(s)}\n</screen>\n\n${geometry(s)}",
            TerminalResponseMetadata(action, s.id, s.command, exited = s.exited, exitCode = s.exitCode),
        )
    }

    private suspend fun kill(chat: String, p: TerminalParams): TerminalCallResult {
        val s = resolve(chat, p.sessionId, true).getOrElse { return error(it.message.orEmpty()) }
        val wasRunning = !s.exited
        s.kill()
        if (wasRunning) withTimeoutOrNull(limits.killWaitMs) { s.awaitExit() }
        val output = s.captureText().ifEmpty { NO_OUTPUT }
        var status = if (wasRunning) "Session terminated." else "The session had already exited."
        if (s.exitCode != 0) status += " Exit code ${s.exitCode}."
        return result(
            "$status\n\n<transcript>\n$output\n</transcript>",
            TerminalResponseMetadata(TerminalOp.KILL, s.id, s.command, exited = true, exitCode = s.exitCode),
        )
    }

    // ---- lookup ----

    /**
     * The session [id] names, or the running one (else the newest) when [id] is empty. Sessions another chat started are
     * invisible. With [mustControl] the agent must hold the keyboard: a finished session no longer needs it.
     */
    private fun resolve(chat: String, id: String, mustControl: Boolean): Result<TerminalSession> {
        fun visible(s: TerminalSession) = s.owner.isEmpty() || s.owner == chat
        val all = synchronized(registry) { byId.values.toList() }
        val session = if (id.isEmpty()) {
            all.filter(::visible).fold<TerminalSession, TerminalSession?>(null) { best, s ->
                when {
                    best == null -> s
                    !s.exited && best.exited -> s
                    s.exited == best.exited && s.id.toLong(16) > best.id.toLong(16) -> s
                    else -> best
                }
            } ?: return Result.failure(IllegalStateException("no terminal session is running"))
        } else {
            all.firstOrNull { it.id == id }?.takeIf(::visible) ?: return Result.failure(IllegalStateException("terminal session not found: $id"))
        }
        if (mustControl && !session.exited && !agentControls(session, chat)) {
            return Result.failure(
                IllegalStateException(
                    if (session.owner.isEmpty()) {
                        "terminal session ${session.id} belongs to the user; you can read it, but to type into it or kill it, ask for the keyboard with action take"
                    } else {
                        "the user holds the keyboard of terminal session ${session.id}; wait for them to hand it back (read with wait_seconds) or ask for it with action take"
                    },
                ),
            )
        }
        return Result.success(session)
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/** Go's `time.Duration.String()` for a whole number of milliseconds: `5m0s`, `30s`, `1.5s`, `250ms`. */
internal fun goDuration(ms: Long): String {
    if (ms < 1000) return "${ms}ms"
    val h = ms / 3_600_000
    val m = (ms / 60_000) % 60
    val s = (ms % 60_000) / 1000.0
    val sec = if (s == s.toLong().toDouble()) s.toLong().toString() else s.toString().trimEnd('0')
    return when {
        h > 0 -> "${h}h${m}m${sec}s"
        m > 0 -> "${m}m${sec}s"
        else -> "${sec}s"
    }
}
