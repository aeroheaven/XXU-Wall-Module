package me.yourschool.wall.config

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.tencent.mmkv.MMKV
import me.yourschool.wall.util.Log

/**
 * Cross-process config store, authority "me.yourschool.wall.config".
 *
 * Runs in the MODULE process. Exposes the MMKV-backed settings as a flat
 * (key,value) table at uri .../prefs so the injected QQ process (different UID,
 * unable to read this app's private MMKV files) can query them via ContentResolver.
 *
 * Query:  content://me.yourschool.wall.config/prefs  → columns: key TEXT, value TEXT
 * Write: not used from outside; the Settings UI writes MMKV directly in-process.
 */
class ConfigProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        // Ensure MMKV is initialized for provider-side reads even if App didn't run.
        context?.let { runCatching { MMKV.initialize(it) } }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val cursor = MatrixCursor(arrayOf("key", "value"))
        val mmkv = MMKV.mmkvWithID(MMKV_ID)
        for (key in WallConfig.ALL_KEYS) {
            val value = when (key) {
                WallConfig.KEY_WATERMARK_TEXT -> mmkv.decodeString(key, "XX大学万能墙")
                WallConfig.KEY_SENSITIVE_WORDS_PATH -> mmkv.decodeString(key, "")
                WallConfig.KEY_INTAKE_CATEGORY -> mmkv.decodeString(key, "树洞")
                WallConfig.KEY_INTAKE_KEYWORD -> mmkv.decodeString(key, "")
                WallConfig.KEY_PUBLISH_INTERVAL_MIN -> mmkv.decodeInt(key, 40).toString()
                WallConfig.KEY_PUBLISH_INTERVAL_MAX -> mmkv.decodeInt(key, 120).toString()
                WallConfig.KEY_DAILY_LIMIT -> mmkv.decodeInt(key, 50).toString()
                WallConfig.KEY_COOLDOWN_SEC -> mmkv.decodeInt(key, 60).toString()
                WallConfig.KEY_UGC_RIGHT -> mmkv.decodeInt(key, 1).toString()
                WallConfig.KEY_ARCHIVE_RETENTION_DAYS -> mmkv.decodeInt(key, 180).toString()
                WallConfig.KEY_AUTO_PUBLISH -> mmkv.decodeBool(key, false).toString()
                WallConfig.KEY_INTAKE_ENABLED -> mmkv.decodeBool(key, true).toString()
                WallConfig.KEY_INTAKE_ALLOW_STRANGER -> mmkv.decodeBool(key, false).toString()
                WallConfig.KEY_DEBUG_ENABLED -> mmkv.decodeBool(key, true).toString()
                WallConfig.KEY_DEBUG_PORT -> mmkv.decodeInt(key, 47823).toString()
                else -> ""
            } ?: ""
            cursor.addRow(arrayOf(key, value))
        }
        return cursor
    }

    // Minimal write support (unused by default but keeps the contract valid).
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, s: String?, sa: Array<out String?>?): Int = 0
    override fun delete(uri: Uri, s: String?, sa: Array<out String?>?): Int = 0
    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/vnd.me.yourschool.wall.config"

    companion object {
        private const val MMKV_ID = "xxu_wall_config"
    }
}
