package me.yourschool.wall.util

import android.util.Log as AndroidLog

/**
 * Centralized logging tag for the module.
 * Filter with: adb logcat -s XXUWall
 */
object Log {
    private const val TAG = "XXUWall"

    fun d(msg: String) = AndroidLog.d(TAG, msg)
    fun i(msg: String) = AndroidLog.i(TAG, msg)
    fun w(msg: String) = AndroidLog.w(TAG, msg)
    fun e(msg: String, t: Throwable? = null) {
        if (t != null) AndroidLog.e(TAG, msg, t) else AndroidLog.e(TAG, msg)
    }
}
