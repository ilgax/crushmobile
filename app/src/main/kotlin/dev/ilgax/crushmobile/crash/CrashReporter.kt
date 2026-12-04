package dev.ilgax.crushmobile.crash

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local crash reports (D35): an uncaught exception is written to a file in the app's private
 * storage (nothing is sent anywhere); the next launch offers it to copy or share.
 */
object CrashReporter {
    private const val FILE = "last-crash.txt"
    private const val MAX_CHARS = 64 * 1024

    /** Text of a report: build info, then the stack trace. Pure, so it is unit-tested. */
    fun format(t: Throwable, thread: String, info: Map<String, String>, now: Long): String {
        val trace = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()
        val head = info.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(now))
        return "Crush Mobile crash report\n$time\nthread: $thread\n$head\n\n$trace".take(MAX_CHARS)
    }

    fun write(dir: File, report: String) {
        dir.mkdirs()
        File(dir, FILE).writeText(report)
    }

    fun read(dir: File): String? = File(dir, FILE).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }

    fun clear(dir: File) { File(dir, FILE).delete() }

    private fun dir(ctx: Context) = File(ctx.filesDir, "crash")

    /** Last crash waiting to be shown, or null. */
    fun pending(ctx: Context): String? = runCatching { read(dir(ctx)) }.getOrNull()

    fun dismiss(ctx: Context) { runCatching { clear(dir(ctx)) } }

    /** Installs the handler; the previous one (system crash dialog, process kill) still runs after ours. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            runCatching {
                val pkg = app.packageManager.getPackageInfo(app.packageName, 0)
                val info = linkedMapOf(
                    "app" to "${pkg.versionName} (${pkg.longVersionCode})",
                    "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                    "android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                    "abis" to Build.SUPPORTED_ABIS.joinToString(),
                )
                write(dir(app), format(t, thread.name, info, System.currentTimeMillis()))
            }
            previous?.uncaughtException(thread, t)
        }
    }
}
