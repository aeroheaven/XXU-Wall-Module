package me.yourschool.wall.util

import android.app.Application
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XposedBridge

/**
 * Toast utility that works inside injected process.
 * Falls back to XposedBridge.log if no application context available.
 */
object Toast {
    private var handler: Handler? = null

    fun show(app: Application?, text: String) {
        if (app != null) {
            try {
                if (handler == null) handler = Handler(Looper.getMainLooper())
                handler?.post {
                    android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_SHORT).show()
                }
                return
            } catch (_: Exception) {}
        }
        // fallback
        XposedBridge.log("[XXUWall Toast] $text")
    }
}
