package dev.ilgax.crushmobile.domain.termux

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TermuxSetupPolicyTest {
    private fun probe(setup: Int? = TermuxScripts.SETUP_VERSION, crush: String? = "crush version v${TermuxScripts.CRUSH_VERSION}") =
        TermuxProbe("u0_a1", "aarch64", sshdInstalled = true, curlInstalled = true, crushVersion = crush, sshdRunning = true, setupVersion = setup)

    private val key = TermuxSetupPolicy.key(5)

    @Test fun `current setup and matching stamp do nothing`() {
        assertEquals(SetupPlan(apply = false, reinstallCrush = false), TermuxSetupPolicy.plan(probe(), key, key))
    }

    @Test fun `a missing or older stamp in Termux re-applies config and services only`() {
        assertEquals(SetupPlan(true, false), TermuxSetupPolicy.plan(probe(setup = null), key, key))
        assertEquals(SetupPlan(true, false), TermuxSetupPolicy.plan(probe(setup = TermuxScripts.SETUP_VERSION - 1), key, key))
    }

    @Test fun `a new app version re-applies`() {
        assertTrue(TermuxSetupPolicy.plan(probe(), TermuxSetupPolicy.key(4), key).apply)
        assertTrue(TermuxSetupPolicy.plan(probe(), null, key).apply)
    }

    @Test fun `a different or missing crush also reinstalls it`() {
        assertTrue(TermuxSetupPolicy.plan(probe(crush = "crush version v0.99.0"), key, key).reinstallCrush)
        assertTrue(TermuxSetupPolicy.plan(probe(crush = null), key, key).reinstallCrush)
        assertFalse(TermuxSetupPolicy.plan(probe(), key, key).reinstallCrush)
    }

    @Test fun `force re-applies without reinstalling`() {
        assertEquals(SetupPlan(true, false), TermuxSetupPolicy.plan(probe(), key, key, force = true))
    }

    @Test fun `the key changes with the app, the setup and the pinned crush`() {
        assertTrue(TermuxSetupPolicy.key(1) != TermuxSetupPolicy.key(2))
        assertTrue(key.contains(":${TermuxScripts.SETUP_VERSION}:${TermuxScripts.CRUSH_VERSION}"))
    }

    @Test fun `the probe reports the setup stamp`() {
        assertEquals(3, TermuxScripts.parseProbe("user=u\narch=aarch64\nsetup=3\n").setupVersion)
        assertEquals(null, TermuxScripts.parseProbe("user=u\nsetup=\n").setupVersion)
    }
}
