package dev.ilgax.crushmobile.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectGateTest {
    private fun up(id: String) = NetworkStatus(true, id)
    private val down = NetworkStatus(false, null)

    @Test
    fun `policy ignores the first status and a repeat`() {
        val p = NetworkReconnectPolicy()
        assertEquals(NetworkAction.None, p.onStatus(up("a")))
        assertEquals(NetworkAction.None, p.onStatus(up("a")))
    }

    @Test
    fun `policy drops the session when the network changes`() {
        val p = NetworkReconnectPolicy()
        p.onStatus(up("wifi"))
        assertEquals(NetworkAction.DropAndReconnect, p.onStatus(up("mobile")))
    }

    @Test
    fun `policy pauses offline and reconnects when it returns`() {
        val p = NetworkReconnectPolicy()
        p.onStatus(up("wifi"))
        assertEquals(NetworkAction.None, p.onStatus(down))
        assertEquals(NetworkAction.Reconnect, p.onStatus(up("wifi")), "same network: the session may still be good")
    }

    @Test
    fun `policy drops the session when a different network follows an outage`() {
        val p = NetworkReconnectPolicy()
        p.onStatus(up("wifi"))
        p.onStatus(down)
        assertEquals(NetworkAction.DropAndReconnect, p.onStatus(up("mobile")))
    }

    @Test
    fun `backoff waits the policy delay and counts attempts`() = runTest {
        val gate = ReconnectGate({ n -> 100L * (n + 1) })
        var t = currentTime
        gate.backoff(); assertEquals(100, currentTime - t)
        t = currentTime
        gate.backoff(); assertEquals(200, currentTime - t)
        gate.reset()
        t = currentTime
        gate.backoff(); assertEquals(100, currentTime - t)
    }

    @Test
    fun `offline pauses attempts without burning the backoff`() = runTest {
        val net = MutableSharedFlow<NetworkStatus>()
        val gate = ReconnectGate({ n -> 100L * (n + 1) })
        val obs = launch { gate.observe(net) }
        runCurrent()
        net.emit(up("wifi")); net.emit(down)
        runCurrent()
        assertFalse(gate.online.value)
        var done = false
        val waiter = launch { gate.backoff(); done = true }
        advanceTimeBy(60_000)
        assertFalse(done, "no attempt while offline")
        net.emit(up("wifi"))
        advanceTimeBy(1)
        assertTrue(done, "back online: the attempt happens at once, not after the backoff")
        waiter.cancel(); obs.cancel()
    }

    @Test
    fun `a network change calls the hook before kicking and resets the backoff`() = runTest {
        val net = MutableSharedFlow<NetworkStatus>()
        val actions = mutableListOf<NetworkAction>()
        val gate = ReconnectGate({ 10_000L }, { actions += it })
        val obs = launch { gate.observe(net) }
        runCurrent()
        net.emit(up("wifi"))
        runCurrent()
        var done = false
        val waiter = launch { gate.backoff(); done = true }
        advanceTimeBy(1_000)
        assertFalse(done)
        net.emit(up("mobile"))
        advanceTimeBy(1)
        assertTrue(done, "reconnects now, not after 10 s")
        assertEquals(listOf(NetworkAction.DropAndReconnect), actions)
        waiter.cancel(); obs.cancel()
    }

    @Test
    fun `kick wakes an active stream watcher`() = runTest {
        val gate = ReconnectGate({ 10_000L })
        var woke = false
        val w = launch { gate.awaitKick(); woke = true }
        advanceTimeBy(100)
        assertFalse(woke)
        gate.kick()
        advanceTimeBy(1)
        assertTrue(woke)
        w.cancel()
    }
}
