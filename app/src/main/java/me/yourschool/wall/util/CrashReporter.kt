package me.yourschool.wall.util

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Makes the module resilient to its own UI crashes:
 *  - a global handler persists the full stack to a readable file + logcat;
 *  - activities that fail to build their Material UI fall back to a plain
 *    system-widget error screen showing the stack, so the app ALWAYS opens.
 */
object CrashReporter {

    private const val TAG = "XXUWall"
    private const val FILE = "wall_crash.txt"
    @Volatile var lastCrash: Throwable? = null

    fun install(app: Context) {
        val def = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            lastCrash = e
            val msg = stack(t, e)
            android.util.Log.e(TAG, msg)
            runCatching { writeFile(app, msg) }
            def?.uncaughtException(t, e)
        }
    }

    private fun stack(thread: Thread, e: Throwable): String {
        val sb = StringBuilder()
        sb.append("=== ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            .append(" thread=").append(thread.name).append(" ===\n")
        sb.append(e.javaClass.name).append(": ").append(e.message).append("\n")
        e.stackTrace.take(40).forEach { sb.append("\tat ").append(it).append("\n") }
        var c = e.cause
        while (c != null) {
            sb.append("Caused by: ").append(c.javaClass.name).append(": ").append(c.message).append("\n")
            c.stackTrace.take(20).forEach { sb.append("\tat ").append(it).append("\n") }
            c = c.cause
        }
        return sb.toString()
    }

    private fun writeFile(context: Context, text: String) {
        val dir = context.getExternalFilesDir(null)
            ?: File(context.filesDir, "crash").apply { mkdirs() }
        File(dir, FILE).writeText(text)
    }

    /** Fallback screen: plain widgets only (no Material), so it renders even if
     *  the Material theme/inflation is what failed. */
    fun showFallback(activity: Activity, e: Throwable) {
        lastCrash = e
        val tv = android.widget.TextView(activity).apply {
            setPadding(40, 60, 40, 40)
            setTextColor(Color.BLACK)
            setTextSize(13f)
            text = "模块启动出错，已退回诊断页。\n\n" +
                "如反复出现，请把下面内容发我：\n\n" + stack(Thread.currentThread(), e) +
                "\n(同样写在 Android/data/me.yourschool.wall/files/$FILE)"
        }
        activity.setContentView(ScrollView(activity).apply { addView(tv) })
    }
}
