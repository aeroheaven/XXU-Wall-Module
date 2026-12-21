package me.yourschool.wall

import android.app.Application
import android.util.Log
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.util.CrashReporter

/**
 * Module's own Application (runs ONLY in the me.yourschool.wall process).
 * Initialization here must NEVER throw — a storage/native failure falling back to
 * defaults is acceptable, but crashing here means the app "won't open" at all.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            CrashReporter.install(this)
            WallConfig.init(this)
        } catch (t: Throwable) {
            Log.w("XXUWall", "App init degraded: ${t.javaClass.simpleName} ${t.message}")
        }
    }
}
