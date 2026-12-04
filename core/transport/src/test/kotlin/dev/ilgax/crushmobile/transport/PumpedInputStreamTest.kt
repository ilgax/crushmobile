package dev.ilgax.crushmobile.transport

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * Closing the stream interrupts its pump thread. Nothing the pump does after that may escape as an uncaught
 * exception (on the phone that kills the app): the crash was `queue.put` throwing InterruptedException.
 */
class PumpedInputStreamTest {
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private var previous: Thread.UncaughtExceptionHandler? = null

    @BeforeEach
    fun hook() {
        previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, t -> uncaught += t }
    }

    @AfterEach
    fun unhook() { Thread.setDefaultUncaughtExceptionHandler(previous) }

    /** Blocks in read until closed, then fails like a closed socket does, while the pump's interrupt flag is already set. */
    private class FailsOnClose : InputStream() {
        val entered = CountDownLatch(1)
        private val closedLatch = CountDownLatch(1)
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            entered.countDown()
            while (true) {
                try { closedLatch.await() } catch (_: InterruptedException) { /* keep the interrupt flag set below */ Thread.currentThread().interrupt() }
                if (closedLatch.count == 0L) throw IOException("Socket closed")
            }
        }
        override fun close() { closedLatch.countDown() }
    }

    /** A blocking source that honours interrupts (like a queue take). */
    private class InterruptibleSource : InputStream() {
        val entered = CountDownLatch(1)
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int { entered.countDown(); Thread.sleep(60_000); return -1 }
    }

    private fun pumps() = Thread.getAllStackTraces().keys.filter { it.name == "crush-stream-pump" && it.isAlive }

    private fun awaitPumpsGone() {
        val end = System.currentTimeMillis() + 5_000
        while (pumps().isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(pumps().isEmpty(), "pump threads still alive: ${pumps()}")
    }

    @Test
    fun `closing while the pump is blocked in read never throws out of the pump thread`() {
        repeat(300) {
            val src = FailsOnClose()
            val s = PumpedInputStream(src) { 0 }
            src.entered.await()
            s.close()
        }
        awaitPumpsGone()
        assertEquals(emptyList<Throwable>(), uncaught.toList())
    }

    @Test
    fun `an interrupt-aware source ends quietly too`() {
        repeat(100) {
            val src = InterruptibleSource()
            val s = PumpedInputStream(src) { 0 }
            src.entered.await()
            s.close()
        }
        awaitPumpsGone()
        assertEquals(emptyList<Throwable>(), uncaught.toList())
    }

    @Test
    fun `a read after close fails cleanly and a failure without close is reported to the reader`() {
        val src = FailsOnClose()
        val s = PumpedInputStream(src) { 2_000 }
        src.entered.await()
        src.close() // the source dies on its own, the stream is not closed
        val e = runCatching { s.read(ByteArray(4), 0, 4) }.exceptionOrNull()
        assertTrue(e is IOException, "got $e")
        s.close()
        awaitPumpsGone()
        assertEquals(emptyList<Throwable>(), uncaught.toList())
    }
}
