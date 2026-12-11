package dev.ilgax.crushmobile.domain.termux

import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.transport.KnownHostsStore
import dev.ilgax.crushmobile.transport.StoredHostKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.util.Base64

/** Result of one script run in Termux. */
public class TermuxResult(public val exitCode: Int, public val stdout: String, public val stderr: String)

/** The script could not be run at all: Termux missing, permission denied, or no answer in time. */
public class TermuxUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Runs a shell script in Termux (through its RUN_COMMAND intent in the app). */
public interface TermuxRunner {
    /** @throws TermuxUnavailableException when the script could not be started or no result came back */
    public suspend fun run(script: String, timeoutMs: Long): TermuxResult
}

public enum class OnboardingStep(public val title: String) {
    Detect("Check Termux"),
    Packages("Install OpenSSH and tools"),
    SshConfig("Set up the app's own sshd"),
    Crush("Install Crush ${TermuxScripts.CRUSH_VERSION}"),
    Services("Start sshd and the Crush server"),
    Connect("Connect over SSH"),
}

public sealed interface StepStatus {
    public data object Pending : StepStatus
    public data object Running : StepStatus
    public data class Done(val detail: String? = null) : StepStatus
    public data class Skipped(val reason: String) : StepStatus
    /** [message] is a one-line cause, [log] the full output for a details view. */
    public data class Failed(val message: String, val log: String) : StepStatus
}

public data class OnboardingState(
    val steps: Map<OnboardingStep, StepStatus> = OnboardingStep.entries.associateWith { StepStatus.Pending },
    val running: Boolean = false,
    val profile: ConnectionProfile? = null,
    /** Fraction (0..1) of the Crush archive downloaded while that step runs; null when unknown. */
    val crushDownload: Float? = null,
) {
    val failed: Boolean get() = steps.values.any { it is StepStatus.Failed }
    val done: Boolean get() = profile != null
}

/**
 * Sets up the local Termux target (L2): installs OpenSSH, writes a separate sshd config that
 * trusts only the app key, installs and verifies the pinned Crush, starts everything, then
 * proves the SSH link works. Every step is idempotent, so a failed run is simply repeated.
 */
public class TermuxProvisioner(
    private val runner: TermuxRunner,
    private val appKey: AppKey,
    private val knownHosts: KnownHostsStore,
    /** Connects to the finished profile over SSH like any remote; throws on failure. */
    private val connectCheck: suspend (ConnectionProfile) -> Unit,
    private val installTimeoutMs: Long = 15 * 60_000,
) {
    private val _state = MutableStateFlow(OnboardingState())
    public val state: StateFlow<OnboardingState> = _state.asStateFlow()

    /** Runs every step in order, stopping at the first failure. Returns the profile on success. */
    public suspend fun run(): ConnectionProfile? {
        _state.value = OnboardingState(running = true)
        try {
            val probe = step(OnboardingStep.Detect) {
                val r = runner.run(TermuxScripts.probe, 60_000)
                if (r.exitCode != 0) fail("The probe failed", r)
                val p = TermuxScripts.parseProbe(r.stdout)
                if (p.user.isBlank()) fail("Termux did not report its user name", r)
                if (!p.archSupported) throw StepError("Crush's Android release is arm64 only; this device reports ${p.arch}.", r.stdout)
                p to "Termux user ${p.user}"
            } ?: return null

            if (probe.sshdInstalled && probe.curlInstalled) {
                skip(OnboardingStep.Packages, "OpenSSH and curl are already installed")
            } else {
                step(OnboardingStep.Packages) {
                    val r = runner.run(TermuxScripts.installPackages, installTimeoutMs)
                    if (r.exitCode != 0) fail("Installing packages failed (exit ${r.exitCode})", r)
                    Unit to null
                } ?: return null
            }

            var hostKey: StoredHostKey? = null
            step(OnboardingStep.SshConfig) {
                val r = runner.run(TermuxScripts.writeSshConfig(appKey.publicKeyOpenSsh()), 60_000)
                if (r.exitCode != 0) fail("Writing the sshd configuration failed", r)
                hostKey = TermuxScripts.parseHostKey(r.stdout)
                Unit to "port ${ConnectionProfile.TERMUX_PORT}, key-only, 127.0.0.1"
            } ?: return null
            // The key was just generated on this phone through the user's own Termux: trust it up front.
            hostKey?.let { knownHosts.add("[127.0.0.1]:${ConnectionProfile.TERMUX_PORT}", it) }

            val installNeeded = !TermuxCrushUpdate.matches(probe.crushVersion)
            if (!installNeeded) {
                skip(OnboardingStep.Crush, "Crush ${TermuxScripts.CRUSH_VERSION} is already installed")
            } else {
                step(OnboardingStep.Crush) {
                    val r = coroutineScope {
                        val poller = launch { pollDownload() }
                        try { runner.run(TermuxScripts.installCrush(), installTimeoutMs) } finally {
                            poller.cancel()
                            _state.update { it.copy(crushDownload = null) }
                        }
                    }
                    if (r.exitCode == 3) fail("Checksum verification failed. The download was NOT installed", r)
                    if (r.exitCode != 0) fail("Installing Crush failed (exit ${r.exitCode})", r)
                    Unit to "checksum verified"
                } ?: return null
            }

            // A freshly installed binary does not replace the server already running the old one (D65).
            val restart = installNeeded || (probe.serverVersion != null && !TermuxCrushUpdate.matches(probe.serverVersion))
            step(OnboardingStep.Services) {
                val r = runner.run(if (restart) TermuxScripts.restartServer else TermuxScripts.startServices, 120_000)
                if (r.exitCode != 0) fail("Starting the services failed (exit ${r.exitCode})", r)
                Unit to null
            } ?: return null

            val profile = ConnectionProfile.termux(user = probe.user, crushCommand = TermuxScripts.CRUSH_COMMAND)
            step(OnboardingStep.Connect) {
                connectCheck(profile)
                Unit to "connected as ${probe.user}"
            } ?: return null
            _state.update { it.copy(profile = profile) }
            return profile
        } finally {
            _state.update { it.copy(running = false) }
        }
    }

    /** Publishes the Crush download fraction until cancelled; a failed poll is ignored. */
    private suspend fun pollDownload() {
        while (true) {
            delay(POLL_MS)
            val p = try {
                TermuxScripts.parseDownloadProgress(runner.run(TermuxScripts.downloadProgress, 5_000).stdout)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            _state.update { it.copy(crushDownload = p) }
        }
    }

    private class StepError(val msg: String, val log: String) : Exception(msg)

    private fun fail(message: String, r: TermuxResult): Nothing =
        throw StepError(detailOf(message, r), listOf(r.stdout, r.stderr).filter { it.isNotBlank() }.joinToString("\n"))

    private fun detailOf(message: String, r: TermuxResult): String {
        val last = (r.stderr.ifBlank { r.stdout }).lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        return if (last == null) message else "$message: $last"
    }

    private fun skip(step: OnboardingStep, why: String) = _state.update { it.copy(steps = it.steps + (step to StepStatus.Skipped(why))) }

    /** Runs one step, publishing its status. Returns null after a failure (already published). */
    private suspend fun <T> step(step: OnboardingStep, block: suspend () -> Pair<T, String?>): T? {
        _state.update { it.copy(steps = it.steps + (step to StepStatus.Running)) }
        return try {
            val (value, detail) = block()
            _state.update { it.copy(steps = it.steps + (step to StepStatus.Done(detail))) }
            value
        } catch (e: CancellationException) {
            throw e
        } catch (e: StepError) {
            _state.update { it.copy(steps = it.steps + (step to StepStatus.Failed(e.msg, e.log))) }
            null
        } catch (e: Exception) {
            _state.update { it.copy(steps = it.steps + (step to StepStatus.Failed(e.message ?: e.javaClass.simpleName, e.stackTraceToString().lineSequence().take(8).joinToString("\n")))) }
            null
        }
    }

    private companion object {
        const val POLL_MS = 800L
    }
}
