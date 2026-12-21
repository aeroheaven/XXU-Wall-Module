package me.yourschool.wall.config

import android.content.Context
import com.tencent.mmkv.MMKV
import me.yourschool.wall.util.Log

/**
 * Module configuration.
 *
 * Two backends, chosen by which process we are in:
 *
 *  - MODULE process (packageName == me.yourschool.wall): the Settings UI lives
 *    here. Values are persisted to this app's private MMKV, and also served to
 *    other processes through [ConfigProvider].
 *
 *  - INJECTED process (com.tencent.mobileqq): QQ runs under a different UID and
 *    CANNOT read this app's private MMKV directory. So we READ config via the
 *    cross-process ContentProvider (content://me.yourschool.wall.config/prefs).
 *    Writes are not expected from inside QQ (the UI does that).
 *
 * All values have safe defaults so the module still runs if config is never set.
 */
object WallConfig {

    const val MODULE_PACKAGE = "me.yourschool.wall"

    // ─── Keys (shared with ConfigProvider) ───────────────────────────
    const val KEY_SOURCE_API_URL = "source_api_url"
    const val KEY_PUBLISH_INTERVAL_MIN = "publish_interval_min"
    const val KEY_PUBLISH_INTERVAL_MAX = "publish_interval_max"
    const val KEY_DAILY_LIMIT = "daily_limit"
    const val KEY_UGC_RIGHT = "ugc_right"
    const val KEY_WATERMARK_TEXT = "watermark_text"
    const val KEY_SENSITIVE_WORDS_PATH = "sensitive_words_path"
    const val KEY_AUTO_PUBLISH = "auto_publish"

    // Review backend + related settings
    const val KEY_REVIEW_API_URL = "review_api_url"
    const val KEY_REVIEW_MODE = "review_mode"           // off | local | remote | both
    const val KEY_REVIEW_FAIL_OPEN = "review_fail_open"  // true=allow when backend down
    const val KEY_REVIEW_TIMEOUT_SEC = "review_timeout_sec"
    const val KEY_COOLDOWN_SEC = "cooldown_sec"
    const val KEY_POLL_INTERVAL_SEC = "poll_interval_sec"
    const val KEY_ARCHIVE_RETENTION_DAYS = "archive_retention_days"

    val ALL_KEYS = listOf(
        KEY_SOURCE_API_URL, KEY_PUBLISH_INTERVAL_MIN, KEY_PUBLISH_INTERVAL_MAX,
        KEY_DAILY_LIMIT, KEY_UGC_RIGHT, KEY_WATERMARK_TEXT,
        KEY_SENSITIVE_WORDS_PATH, KEY_AUTO_PUBLISH,
        KEY_REVIEW_API_URL, KEY_REVIEW_MODE, KEY_REVIEW_FAIL_OPEN,
        KEY_REVIEW_TIMEOUT_SEC, KEY_COOLDOWN_SEC, KEY_POLL_INTERVAL_SEC,
        KEY_ARCHIVE_RETENTION_DAYS
    )

    private const val MMKV_ID = "xxu_wall_config"
    private var kv: MMKV? = null

    // ─── In-memory view (read by scheduler / processor) ──────────────
    @Volatile var sourceApiUrl: String = ""
    @Volatile var publishIntervalMinSec: Int = 40
    @Volatile var publishIntervalMaxSec: Int = 120
    @Volatile var dailyLimit: Int = 50
    @Volatile var ugcRight: Int = 1
    @Volatile var watermarkText: String = "XX大学万能墙"
    @Volatile var sensitiveWordsPath: String = ""
    @Volatile var autoPublish: Boolean = true

    // Review backend + related
    @Volatile var reviewApiUrl: String = ""
    /** off | local | remote | both */
    @Volatile var reviewMode: String = "both"
    /** if true, allow content when the review backend is unreachable; default false (fail-closed) */
    @Volatile var reviewFailOpen: Boolean = false
    @Volatile var reviewTimeoutSec: Int = 15
    @Volatile var cooldownSec: Int = 60
    @Volatile var pollIntervalSec: Int = 120
    @Volatile var archiveRetentionDays: Int = 180

    /** Call from any process. Picks the right backend automatically. */
    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (appCtx.packageName == MODULE_PACKAGE) {
            initLocal(appCtx)      // module UI / provider side → MMKV
        } else {
            loadFromProvider(appCtx) // injected QQ side → ContentProvider
        }
    }

    // ─── MODULE side ─────────────────────────────────────────────────
    private fun initLocal(context: Context) {
        try {
            MMKV.initialize(context)
            kv = MMKV.mmkvWithID(MMKV_ID)
            loadAll()
        } catch (e: Exception) {
            Log.w("[WallConfig] MMKV init failed: ${e.message}")
        }
    }

    private fun loadAll() {
        val k = kv ?: return
        sourceApiUrl = k.decodeString(KEY_SOURCE_API_URL, "") ?: ""
        publishIntervalMinSec = k.decodeInt(KEY_PUBLISH_INTERVAL_MIN, 40)
        publishIntervalMaxSec = k.decodeInt(KEY_PUBLISH_INTERVAL_MAX, 120)
        dailyLimit = k.decodeInt(KEY_DAILY_LIMIT, 50)
        ugcRight = k.decodeInt(KEY_UGC_RIGHT, 1)
        watermarkText = k.decodeString(KEY_WATERMARK_TEXT, "XX大学万能墙") ?: "XX大学万能墙"
        sensitiveWordsPath = k.decodeString(KEY_SENSITIVE_WORDS_PATH, "") ?: ""
        autoPublish = k.decodeBool(KEY_AUTO_PUBLISH, true)
        reviewApiUrl = k.decodeString(KEY_REVIEW_API_URL, "") ?: ""
        reviewMode = k.decodeString(KEY_REVIEW_MODE, "both") ?: "both"
        reviewFailOpen = k.decodeBool(KEY_REVIEW_FAIL_OPEN, false)
        reviewTimeoutSec = k.decodeInt(KEY_REVIEW_TIMEOUT_SEC, 15)
        cooldownSec = k.decodeInt(KEY_COOLDOWN_SEC, 60)
        pollIntervalSec = k.decodeInt(KEY_POLL_INTERVAL_SEC, 120)
        archiveRetentionDays = k.decodeInt(KEY_ARCHIVE_RETENTION_DAYS, 180)
    }

    /** Persist one field (module process only). */
    fun save(key: String, value: Any?) {
        val k = kv ?: return.also { Log.w("[WallConfig] save() called outside module process") }
        when (value) {
            is Int -> k.encode(key, value)
            is Boolean -> k.encode(key, value)
            is String -> k.encode(key, value)
            null -> k.removeValueForKey(key)
        }
        applyKey(key, value) // refresh in-memory immediately
    }

    private fun applyKey(key: String, value: Any?) {
        when (key) {
            KEY_SOURCE_API_URL -> sourceApiUrl = value as? String ?: ""
            KEY_PUBLISH_INTERVAL_MIN -> publishIntervalMinSec = (value as? Int) ?: 40
            KEY_PUBLISH_INTERVAL_MAX -> publishIntervalMaxSec = (value as? Int) ?: 120
            KEY_DAILY_LIMIT -> dailyLimit = (value as? Int) ?: 50
            KEY_UGC_RIGHT -> ugcRight = (value as? Int) ?: 1
            KEY_WATERMARK_TEXT -> watermarkText = value as? String ?: "XX大学万能墙"
            KEY_SENSITIVE_WORDS_PATH -> sensitiveWordsPath = value as? String ?: ""
            KEY_AUTO_PUBLISH -> autoPublish = (value as? Boolean) ?: true
            KEY_REVIEW_API_URL -> reviewApiUrl = value as? String ?: ""
            KEY_REVIEW_MODE -> reviewMode = value as? String ?: "both"
            KEY_REVIEW_FAIL_OPEN -> reviewFailOpen = (value as? Boolean) ?: false
            KEY_REVIEW_TIMEOUT_SEC -> reviewTimeoutSec = (value as? Int) ?: 15
            KEY_COOLDOWN_SEC -> cooldownSec = (value as? Int) ?: 60
            KEY_POLL_INTERVAL_SEC -> pollIntervalSec = (value as? Int) ?: 120
            KEY_ARCHIVE_RETENTION_DAYS -> archiveRetentionDays = (value as? Int) ?: 180
        }
    }

    // ─── INJECTED side ───────────────────────────────────────────────
    private fun loadFromProvider(context: Context) {
        try {
            val uri = android.net.Uri.parse("content://me.yourschool.wall.config/prefs")
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val ki = c.getColumnIndex("key")
                val vi = c.getColumnIndex("value")
                if (ki < 0 || vi < 0) return@use
                while (c.moveToNext()) {
                    val key = c.getString(ki) ?: continue
                    applyProviderValue(key, c.getString(vi) ?: "")
                }
            }
            Log.i("[WallConfig] loaded config via ContentProvider")
        } catch (e: Exception) {
            Log.w("[WallConfig] provider read failed, using defaults: ${e.message}")
        }
    }

    private fun applyProviderValue(key: String, raw: String) {
        try {
            when (key) {
                KEY_SOURCE_API_URL -> sourceApiUrl = raw
                KEY_PUBLISH_INTERVAL_MIN -> publishIntervalMinSec = raw.toIntOrNull() ?: 40
                KEY_PUBLISH_INTERVAL_MAX -> publishIntervalMaxSec = raw.toIntOrNull() ?: 120
                KEY_DAILY_LIMIT -> dailyLimit = raw.toIntOrNull() ?: 50
                KEY_UGC_RIGHT -> ugcRight = raw.toIntOrNull() ?: 1
                KEY_WATERMARK_TEXT -> if (raw.isNotEmpty()) watermarkText = raw
                KEY_SENSITIVE_WORDS_PATH -> sensitiveWordsPath = raw
                KEY_AUTO_PUBLISH -> autoPublish = raw == "1" || raw.equals("true", true)
                KEY_REVIEW_API_URL -> reviewApiUrl = raw
                KEY_REVIEW_MODE -> if (raw.isNotEmpty()) reviewMode = raw
                KEY_REVIEW_FAIL_OPEN -> reviewFailOpen = raw == "1" || raw.equals("true", true)
                KEY_REVIEW_TIMEOUT_SEC -> reviewTimeoutSec = raw.toIntOrNull() ?: 15
                KEY_COOLDOWN_SEC -> cooldownSec = raw.toIntOrNull() ?: 60
                KEY_POLL_INTERVAL_SEC -> pollIntervalSec = raw.toIntOrNull() ?: 120
                KEY_ARCHIVE_RETENTION_DAYS -> archiveRetentionDays = raw.toIntOrNull() ?: 180
            }
        } catch (_: Exception) {}
    }
}
