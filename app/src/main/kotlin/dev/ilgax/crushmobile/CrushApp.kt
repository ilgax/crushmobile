package dev.ilgax.crushmobile

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import dev.ilgax.crushmobile.crash.CrashReporter

@HiltAndroidApp
class CrushApp : Application() {
    @javax.inject.Inject lateinit var foreground: dev.ilgax.crushmobile.session.AppForeground

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        foreground.install()
    }
}
