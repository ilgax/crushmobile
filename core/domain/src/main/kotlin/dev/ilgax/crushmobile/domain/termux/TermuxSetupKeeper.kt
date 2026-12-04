package dev.ilgax.crushmobile.domain.termux

import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.transport.KnownHostsStore
import java.io.IOException

/** What the app last applied inside Termux, remembered on the phone (SharedPreferences in the app). */
public interface SetupStamp {
    public fun load(): String?
    public fun save(key: String)
}

/** What a [TermuxSetupKeeper] run has to do. */
public data class SetupPlan(val apply: Boolean, val reinstallCrush: Boolean)

/** When the app re-applies its Termux setup by itself (D34). Pure, so it is unit-tested. */
public object TermuxSetupPolicy {
    /** Changes with the app build, the setup scripts or the pinned Crush: any of them needs a re-apply. */
    public fun key(appVersionCode: Long): String = "$appVersionCode:${TermuxScripts.SETUP_VERSION}:${TermuxScripts.CRUSH_VERSION}"

    public fun plan(probe: TermuxProbe, storedKey: String?, currentKey: String, force: Boolean = false): SetupPlan {
        val reinstall = probe.crushVersion?.contains(TermuxScripts.CRUSH_VERSION) != true
        val apply = force || reinstall || probe.setupVersion != TermuxScripts.SETUP_VERSION || storedKey != currentKey
        return SetupPlan(apply, reinstall)
    }
}

/**
 * Keeps the app's Termux setup current: re-runs only the config and service steps (and the Crush
 * install when the pinned version differs), never the package install. Does nothing when the
 * remembered key matches, so a normal connect costs no RUN_COMMAND round trip.
 */
public class TermuxSetupKeeper(
    private val runner: TermuxRunner,
    private val appKey: AppKey,
    private val knownHosts: KnownHostsStore,
    private val stamp: SetupStamp,
    private val appVersionCode: Long,
    private val installTimeoutMs: Long = 15 * 60_000,
    private val sshPort: Int = ConnectionProfile.TERMUX_PORT,
) {
    /** Applies the setup when it is out of date. [onApply] is called once, right before real work starts. */
    public suspend fun ensureCurrent(onApply: () -> Unit = {}): Boolean {
        val key = TermuxSetupPolicy.key(appVersionCode)
        if (stamp.load() == key) return false
        return run(force = false, onApply)
    }

    /** Recovery after a failed connect: re-applies the config and services whatever the stamps say. */
    public suspend fun reapply(onApply: () -> Unit = {}): Boolean = run(force = true, onApply)

    private suspend fun run(force: Boolean, onApply: () -> Unit): Boolean {
        val key = TermuxSetupPolicy.key(appVersionCode)
        val probe = TermuxScripts.parseProbe(step("probe", TermuxScripts.probe, 60_000).stdout)
        if (!probe.sshdInstalled) throw IOException("OpenSSH is not installed in Termux: run the Termux setup.")
        val plan = TermuxSetupPolicy.plan(probe, stamp.load(), key, force)
        if (!plan.apply) { stamp.save(key); return false }
        onApply()
        if (plan.reinstallCrush) step("crush install", TermuxScripts.installCrush(), installTimeoutMs)
        val cfg = step("sshd config", TermuxScripts.writeSshConfig(appKey.publicKeyOpenSsh(), sshPort), 60_000)
        TermuxScripts.parseHostKey(cfg.stdout)?.let { k ->
            val spec = "[127.0.0.1]:$sshPort"
            if (knownHosts.lookup(spec).none { it.blob.contentEquals(k.blob) }) knownHosts.add(spec, k)
        }
        step("services", TermuxScripts.startServices, 120_000)
        stamp.save(key)
        return true
    }

    private suspend fun step(what: String, script: String, timeoutMs: Long): TermuxResult {
        val r = runner.run(script, timeoutMs)
        if (r.exitCode != 0) {
            val last = r.stderr.ifBlank { r.stdout }.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            throw IOException("Updating the Termux setup failed at $what (exit ${r.exitCode})" + (last?.let { ": $it" } ?: ""))
        }
        return r
    }
}
