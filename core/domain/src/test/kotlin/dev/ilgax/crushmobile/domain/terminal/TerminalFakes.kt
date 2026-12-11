package dev.ilgax.crushmobile.domain.terminal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.CopyOnWriteArrayList

/** A screen that keeps everything fed as text (no escape handling): enough to test the host's logic. */
class FakeScreen(override var cols: Int, override var rows: Int, private val sink: ScreenSink) : TerminalScreen {
    private val buf = StringBuilder()
    var scrollback = ""
    var cursor = ScreenCursor(0, 0, false)
    override var inAltScreen = false
    override var title: String? = null
    override var cursorKeysApplication = false
    val pastes = ArrayList<String>()
    val mice = ArrayList<TerminalMouseEvent>()

    override fun feed(data: ByteArray, length: Int) { buf.append(String(data, 0, length)) }
    override fun resize(cols: Int, rows: Int) { this.cols = cols; this.rows = rows }
    override fun screenText(): String = buf.toString().lines().joinToString("\n") { it.trimEnd() }.trimEnd('\n')
    override fun scrollbackText(): String = scrollback
    override fun cursor(): ScreenCursor = cursor
    override fun paste(text: String) { pastes += text; sink.write(("[paste]" + text).toByteArray()) }
    override fun sendMouse(event: TerminalMouseEvent) { mice += event }
    fun ring() = sink.bell()
}

class FakeScreens : TerminalScreenFactory {
    val screens = ArrayList<FakeScreen>()
    override fun create(cols: Int, rows: Int, scrollbackRows: Int, sink: ScreenSink): TerminalScreen = FakeScreen(cols, rows, sink).also { screens += it }
}

class FakeProcess : TerminalProcess {
    private val out = Channel<ByteArray>(Channel.UNLIMITED)
    private val status = CompletableDeferred<Int?>()
    val written = CopyOnWriteArrayList<ByteArray>()
    val resizes = CopyOnWriteArrayList<Pair<Int, Int>>()
    @Volatile var killed = false

    override val output: Flow<ByteArray> = out.receiveAsFlow()
    override suspend fun write(data: ByteArray) { written += data }
    override fun resize(cols: Int, rows: Int) { resizes += cols to rows }
    override fun kill() { killed = true; exit(null) }
    override suspend fun exitStatus(): Int? = status.await()
    override fun close() {}

    fun print(text: String) { out.trySend(text.toByteArray()) }
    fun exit(code: Int?) { status.complete(code); out.close() }
    fun input(): String = written.joinToString("") { String(it) }
}

class FakeLauncher : TerminalLauncher {
    val started = CopyOnWriteArrayList<StartedCall>()
    val processes = CopyOnWriteArrayList<FakeProcess>()
    var failWith: Exception? = null

    data class StartedCall(val command: String, val dir: String, val cols: Int, val rows: Int)

    override suspend fun start(command: String, workingDir: String, cols: Int, rows: Int): TerminalProcess {
        failWith?.let { throw it }
        started += StartedCall(command, workingDir, cols, rows)
        return FakeProcess().also { processes += it }
    }
}
