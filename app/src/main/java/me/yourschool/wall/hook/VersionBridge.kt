package me.yourschool.wall.hook

import me.yourschool.wall.util.Log

/**
 * Version boundary constants for NTQQ compatibility.
 * Pattern inspired by XAutoDaily's newTicketVersion approach.
 *
 * Known boundaries:
 *   - 9.1.55: getSuperKey() removed from TicketManager
 *   - 9.1.25+: NTQQ architecture (Qt-based)
 *
 * When a new QQ version breaks reflection, add a new boundary here
 * and a corresponding fallback path in CookieManager.
 */
object VersionBridge {

    /** Minimum supported NTQQ version */
    const val MIN_SUPPORTED = "9.1.25"

    /** Version where getSuperKey was removed */
    const val SUPER_KEY_CUT = "9.1.55"

    /** Detected QQ version string from PackageManager or BuildConfig */
    var detectedVersion: String = ""

    /** Whether we are on >= SUPER_KEY_CUT */
    var isPostSuperKeyCut: Boolean = false
        private set

    /**
     * Parse and compare version. Returns true if [current] >= [boundary].
     * Simple lexicographic dot-segment comparison.
     */
    fun isAtLeast(current: String, boundary: String): Boolean {
        val a = current.split(".").map { it.toIntOrNull() ?: 0 }
        val b = boundary.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val ai = a.getOrElse(i) { 0 }
            val bi = b.getOrElse(i) { 0 }
            if (ai > bi) return true
            if (ai < bi) return false
        }
        return true // equal
    }

    /**
     * Detect QQ version from the loaded package context.
     * Called once during hook entry.
     */
    fun detect(context: android.content.Context) {
        detectedVersion = try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            pkg.versionName ?: ""
        } catch (e: Exception) {
            Log.w("[VersionBridge] cannot detect QQ version: ${e.message}")
            ""
        }
        isPostSuperKeyCut = if (detectedVersion.isNotEmpty()) {
            isAtLeast(detectedVersion, SUPER_KEY_CUT)
        } else {
            // default to new path (safer: try getSuperKey first, fallback anyway)
            false
        }
        Log.i("[VersionBridge] QQ version=$detectedVersion, postSuperKeyCut=$isPostSuperKeyCut")
    }
}
