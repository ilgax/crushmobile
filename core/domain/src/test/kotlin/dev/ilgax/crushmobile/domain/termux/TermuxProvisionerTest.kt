package dev.ilgax.crushmobile.domain.termux

import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.transport.InMemoryKnownHostsStore
import dev.ilgax.crushmobile.transport.SshIdentity
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TermuxProvisionerTest {
    private val key = object : AppKey {
        override fun identity() = SshIdentity { }
        override fun publicKeyOpenSsh() = "ecdsa-sha2-nistp256 AAAA app"
        override fun fingerprint() = "SHA256:x"
        override fun regenerate() {}
    }

    private val probeOut = "user=u0_a42\narch=aarch64\nsshd=0\ncurl=0\ncrush=\nsshd_running=0\n"
    private val hostKeyLine = "hostkey=ecdsa-sha2-nistp256 " + java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))

    /** Answers by script content; records what ran. */
    private class FakeRunner(val answers: (String) -> TermuxResult) : TermuxRunner {
        val ran = mutableListOf<String>()
        override suspend fun run(script: String, timeoutMs: Long): TermuxResult { ran += script; return answers(script) }
    }

    private fun ok(out: String = "") = TermuxResult(0, out, "")

    private fun runner(failOn: ((String) -> Boolean)? = null, probe: String = probeOut) = FakeRunner { s ->
        when {
            failOn?.invoke(s) == true -> TermuxResult(3, "", "Checksum mismatch for crush")
            s == TermuxScripts.probe -> ok(probe)
            s.contains("ssh-keygen") -> ok("$hostKeyLine\nssh config ok\n")
            else -> ok()
        }
    }

    @Test
    fun `runs every step in order and returns the local profile`() = runBlocking {
        val known = InMemoryKnownHostsStore()
        val r = runner()
        var checked: ConnectionProfile? = null
        val p = TermuxProvisioner(r, key, known, { checked = it })
        val profile = p.run()
        assertNotNull(profile)
        assertEquals("u0_a42", profile!!.user); assertEquals(8122, profile.port); assertEquals("127.0.0.1", profile.host)
        assertEquals(profile, checked)
        assertEquals(5, r.ran.size)
        assertTrue(r.ran[2].contains(key.publicKeyOpenSsh()))
        assertTrue(p.state.value.steps.values.all { it is StepStatus.Done })
        // the freshly generated sshd host key is trusted up front
        assertEquals(1, known.lookup("[127.0.0.1]:8122").size)
    }

    @Test
    fun `publishes the crush download progress while installing and clears it after`() = runBlocking {
        val seen = mutableListOf<Float?>()
        lateinit var p: TermuxProvisioner
        val r = FakeRunner { s ->
            when {
                s == TermuxScripts.probe -> ok(probeOut)
                s.contains("ssh-keygen") -> ok("$hostKeyLine\nssh config ok\n")
                s == TermuxScripts.downloadProgress -> ok("total=200\ngot=50\n")
                s.contains("checksums.txt") -> { Thread.sleep(0); ok() }
                else -> ok()
            }
        }
        val slow = object : TermuxRunner {
            override suspend fun run(script: String, timeoutMs: Long): TermuxResult {
                if (script.contains("checksums.txt")) {
                    kotlinx.coroutines.delay(2_000)
                    seen += p.state.value.crushDownload
                }
                return r.run(script, timeoutMs)
            }
        }
        p = TermuxProvisioner(slow, key, InMemoryKnownHostsStore(), { })
        assertNotNull(p.run())
        assertEquals(listOf<Float?>(0.25f), seen)
        assertNull(p.state.value.crushDownload)
    }

    @Test
    fun `skips installs that are already done`() = runBlocking {
        val r = runner(probe = "user=u\narch=aarch64\nsshd=1\ncurl=1\ncrush=crush version 1.0.0\nsshd_running=1\n")
        val p = TermuxProvisioner(r, key, InMemoryKnownHostsStore(), { })
        assertNotNull(p.run())
        assertTrue(p.state.value.steps[OnboardingStep.Packages] is StepStatus.Skipped)
        assertTrue(p.state.value.steps[OnboardingStep.Crush] is StepStatus.Skipped)
        assertEquals(3, r.ran.size)
    }

    @Test
    fun `a checksum failure stops the run with a clear message`() = runBlocking {
        val r = runner(failOn = { it.contains("checksums.txt") })
        val p = TermuxProvisioner(r, key, InMemoryKnownHostsStore(), { error("must not connect") })
        assertNull(p.run())
        val f = p.state.value.steps[OnboardingStep.Crush] as StepStatus.Failed
        assertTrue(f.message.startsWith("Checksum verification failed"), f.message)
        assertTrue(f.log.contains("Checksum mismatch"))
        assertTrue(p.state.value.steps[OnboardingStep.Services] is StepStatus.Pending)
        assertTrue(p.state.value.failed)
    }

    @Test
    fun `termux not reachable is reported on the first step`() = runBlocking {
        val p = TermuxProvisioner(FakeRunner { throw TermuxUnavailableException("RUN_COMMAND permission denied") }, key, InMemoryKnownHostsStore(), { })
        assertNull(p.run())
        assertEquals("RUN_COMMAND permission denied", (p.state.value.steps[OnboardingStep.Detect] as StepStatus.Failed).message)
    }

    @Test
    fun `non arm64 devices are refused`() = runBlocking {
        val p = TermuxProvisioner(runner(probe = "user=u\narch=x86_64\n"), key, InMemoryKnownHostsStore(), { })
        assertNull(p.run())
        assertTrue((p.state.value.steps[OnboardingStep.Detect] as StepStatus.Failed).message.contains("arm64"))
    }

    @Test
    fun `ssh connect failure is surfaced on the connect step`() = runBlocking {
        val p = TermuxProvisioner(runner(), key, InMemoryKnownHostsStore(), { throw java.io.IOException("Connection refused") })
        assertNull(p.run())
        assertEquals("Connection refused", (p.state.value.steps[OnboardingStep.Connect] as StepStatus.Failed).message)
    }

    @Test
    fun `a new binary restarts the running server`() = runBlocking {
        val r = runner(probe = "user=u\narch=aarch64\nsshd=1\ncurl=1\ncrush=crush version v0.105.0\nsshd_running=1\nserver=v0.105.0\n")
        val p = TermuxProvisioner(r, key, InMemoryKnownHostsStore(), { })
        assertNotNull(p.run())
        assertTrue(r.ran.contains(TermuxScripts.restartServer))
    }

    @Test
    fun `a stale running server is restarted although the binary is current`() = runBlocking {
        val r = runner(probe = "user=u\narch=aarch64\nsshd=1\ncurl=1\ncrush=crush version v${TermuxScripts.CRUSH_VERSION}\nsshd_running=1\nserver=v0.105.0\n")
        val p = TermuxProvisioner(r, key, InMemoryKnownHostsStore(), { })
        assertNotNull(p.run())
        assertTrue(p.state.value.steps[OnboardingStep.Crush] is StepStatus.Skipped)
        assertTrue(r.ran.contains(TermuxScripts.restartServer))
    }

    @Test
    fun `a current server is only started`() = runBlocking {
        val r = runner(probe = "user=u\narch=aarch64\nsshd=1\ncurl=1\ncrush=crush version v${TermuxScripts.CRUSH_VERSION}\nsshd_running=1\nserver=v${TermuxScripts.CRUSH_VERSION}\n")
        assertNotNull(TermuxProvisioner(r, key, InMemoryKnownHostsStore(), { }).run())
        assertTrue(r.ran.contains(TermuxScripts.startServices))
        assertTrue(!r.ran.contains(TermuxScripts.restartServer))
    }
}
