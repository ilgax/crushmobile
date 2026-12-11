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
public data class SetupPlan(val apply: Boolean, val reinstallCrush: Boolean, val restartServer: Boolean = false)

/** What the Termux Crush needs to match the app's pinned version (D65). */
public enum class CrushUpdateAction {
    UpToDate,

    /** The installed binary is current but the running `crush server` is an older one. */
    RestartOnly,

    /** Install the pinned release, then restart the server. */
    Update,
}

/** Pure decisions about the Termux Crush version (D65). */
public object TermuxCrushUpdate {
    /** True when [text] (`crush --version` output or the API's version) names the pinned version. */
    public fun matches(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        return Regex("(?<![0-9.])v?" + Regex.escape(TermuxScripts.CRUSH_VERSION) + "(?![0-9A-Za-z_-]|\\.[0-9])").containsMatchIn(text)
    }

    /**
     * [installed] is the binary's `--version` (null when none), [running] the version of the live server
     * (null when no server answers: nothing to restart).
     */
    public fun plan(installed: String?, running: String?): CrushUpdateAction = when {
        !matches(installed) -> CrushUpdateAction.Update
        running != null && !matches(running) -> CrushUpdateAction.RestartOnly
        else -> CrushUpdateAction.UpToDate
    }

    /** Why an update must wait, or null when it may go ahead. A restart stops running turns. */
    public fun refusal(workingSessions: Int): String? =
        if (workingSessions > 0) "A session is still working. Update when it has finished: the restart would stop it." else null
}

/** When the app re-applies its Termux setup by itself (D34). Pure, so it is unit-tested. */
public object TermuxSetupPolicy {
    /** Changes with the app build, the setup scripts or the pinned Crush: any of them needs a re-apply. */
    public fun key(appVersionCode: Long): String = "$appVersionCode:${TermuxScripts.SETUP_VERSION}:${TermuxScripts.CRUSH_VERSION}"

    public fun plan(probe: TermuxProbe, storedKey: String?, currentKey: String, force: Boolean = false): SetupPlan {
        val reinstall = !TermuxCrushUpdate.matches(probe.crushVersion)
        // A new binary does not replace the server that is already running, so restart it too (D65).
        val restart = reinstall || (probe.serverVersion != null && !TermuxCrushUpdate.matches(probe.serverVersion))
        val apply = force || restart || probe.setupVersion != TermuxScripts.SETUP_VERSION || storedKey != currentKey
        return SetupPlan(apply, reinstall, restart)
    }
}

/**
 * Keeps the app's Termux setup current: re-runs only the config and service steps (and the Crush
 * install when the pinned version differs, followed by a server restart), never the package install. Does nothing when the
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
        // restartServer ends with startServices; it also replaces a server still running the old binary (D65).
        step("services", if (plan.restartServer) TermuxScripts.restartServer else TermuxScripts.startServices, 120_000)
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
