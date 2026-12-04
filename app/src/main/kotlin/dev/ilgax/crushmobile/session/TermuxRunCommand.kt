package dev.ilgax.crushmobile.session

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.ilgax.crushmobile.domain.termux.TermuxResult
import dev.ilgax.crushmobile.domain.termux.TermuxRunner
import dev.ilgax.crushmobile.domain.termux.TermuxScripts
import dev.ilgax.crushmobile.domain.termux.TermuxUnavailableException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** What the app can tell about Termux without running anything. */
data class TermuxStatus(val installed: Boolean, val versionName: String?, val installer: String?, val permissionGranted: Boolean) {
    /** Termux from Google Play is not a supported target (D9); F-Droid and GitHub builds are. */
    val fromPlayStore: Boolean get() = installer == "com.android.vending"
}

/**
 * Runs scripts in Termux via its `RUN_COMMAND` intent (needs the `com.termux.permission.RUN_COMMAND`
 * permission and `allow-external-apps=true` in Termux). Results come back through a PendingIntent
 * that Termux fills with the exit code and output ([TermuxResultReceiver]).
 */
@Singleton
class TermuxRunCommand @Inject constructor(@ApplicationContext private val ctx: Context) : TermuxRunner {
    private val ids = AtomicInteger(1)

    fun status(): TermuxStatus {
        val pm = ctx.packageManager
        val info = try {
            if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(TermuxScripts.TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getPackageInfo(TermuxScripts.TERMUX_PACKAGE, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val installer = info?.let {
            runCatching {
                if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(TermuxScripts.TERMUX_PACKAGE).installingPackageName
                else @Suppress("DEPRECATION") pm.getInstallerPackageName(TermuxScripts.TERMUX_PACKAGE)
            }.getOrNull()
        }
        val granted = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        return TermuxStatus(info != null, info?.versionName, installer, granted)
    }

    override suspend fun run(script: String, timeoutMs: Long): TermuxResult {
        val st = status()
        if (!st.installed) throw TermuxUnavailableException("Termux is not installed.")
        if (!st.permissionGranted) throw TermuxUnavailableException("This app does not have the Termux permission (com.termux.permission.RUN_COMMAND).")
        val id = ids.getAndIncrement()
        val result = CompletableDeferred<TermuxResult>()
        pending[id] = result
        try {
            val callback = Intent(ctx, TermuxResultReceiver::class.java).setAction(ACTION_RESULT).putExtra(EXTRA_ID, id)
            val pi = PendingIntent.getBroadcast(ctx, id, callback, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            val intent = Intent("com.termux.RUN_COMMAND")
                .setClassName(TermuxScripts.TERMUX_PACKAGE, "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", TermuxScripts.TERMUX_BASH)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", script))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", TermuxScripts.TERMUX_HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
            try {
                ctx.startForegroundService(intent)
            } catch (e: SecurityException) {
                throw TermuxUnavailableException("Termux refused the command. Set allow-external-apps=true in ~/.termux/termux.properties and grant the Termux permission.", e)
            } catch (e: IllegalStateException) {
                throw TermuxUnavailableException("Android would not let this app start Termux's command service in the background: ${e.message}", e)
            }
            return withTimeoutOrNull(timeoutMs) { result.await() }
                ?: throw TermuxUnavailableException(
                    "Termux did not answer within ${timeoutMs / 1000}s. Check that allow-external-apps=true is set in " +
                        "~/.termux/termux.properties, that Termux has been opened once, and that battery optimisation " +
                        "is not stopping it.",
                )
        } finally {
            pending.remove(id)
        }
    }

    companion object {
        const val PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val ACTION_RESULT = "dev.ilgax.crushmobile.TERMUX_RESULT"
        const val EXTRA_ID = "id"
        internal val pending = ConcurrentHashMap<Int, CompletableDeferred<TermuxResult>>()
    }
}

/** Receives the PendingIntent Termux fires when a RUN_COMMAND script ends. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(TermuxRunCommand.EXTRA_ID, -1)
        val waiting = TermuxRunCommand.pending[id] ?: return
        val b = intent.getBundleExtra("result")
        if (b == null) {
            waiting.completeExceptionally(TermuxUnavailableException("Termux returned no result."))
            return
        }
        val err = b.getInt("err", 0)
        if (err != 0 && b.getInt("exitCode", -1) < 0) {
            waiting.completeExceptionally(TermuxUnavailableException("Termux could not run the command: ${b.getString("errmsg") ?: "error $err"}"))
            return
        }
        waiting.complete(TermuxResult(b.getInt("exitCode", -1), b.getString("stdout").orEmpty(), b.getString("stderr").orEmpty()))
    }
}
