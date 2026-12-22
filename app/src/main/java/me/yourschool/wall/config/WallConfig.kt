package me.yourschool.wall.config

import android.content.Context
import com.tencent.mmkv.MMKV
import me.yourschool.wall.util.Log

/**
 * Module configuration. NO external HTTP endpoints — everything (投稿接收 / 审核 /
 * 发布) happens inside the injected QQ process. The Settings UI writes this app's
 * private MMKV; the injected QQ process reads the same values back through the
 * cross-process [me.yourschool.wall.config.ConfigProvider] (different UID).
 */
object WallConfig {

    const val MODULE_PACKAGE = "me.yourschool.wall"

    // ─── Keys ────────────────────────────────────────────────────────
    const val KEY_AUTO_PUBLISH = "auto_publish"
    const val KEY_PUBLISH_INTERVAL_MIN = "publish_interval_min"
    const val KEY_PUBLISH_INTERVAL_MAX = "publish_interval_max"
    const val KEY_DAILY_LIMIT = "daily_limit"
    const val KEY_COOLDOWN_SEC = "cooldown_sec"
    const val KEY_UGC_RIGHT = "ugc_right"
    const val KEY_WATERMARK_TEXT = "watermark_text"
    const val KEY_SENSITIVE_WORDS_PATH = "sensitive_words_path"
    const val KEY_ARCHIVE_RETENTION_DAYS = "archive_retention_days"

    // QQ private-chat intake
    const val KEY_INTAKE_ENABLED = "intake_enabled"
    const val KEY_INTAKE_ALLOW_STRANGER = "intake_allow_stranger"
    const val KEY_INTAKE_CATEGORY = "intake_default_category"
    const val KEY_INTAKE_KEYWORD = "intake_keyword"   // optional prefix trigger e.g. "投稿"

    // Local HTTP debug endpoint (bound to 127.0.0.1 only). For development/diagnostics.
    const val KEY_DEBUG_ENABLED = "debug_enabled"
    const val KEY_DEBUG_PORT = "debug_port"

    val ALL_KEYS = listOf(
        KEY_AUTO_PUBLISH, KEY_PUBLISH_INTERVAL_MIN, KEY_PUBLISH_INTERVAL_MAX,
        KEY_DAILY_LIMIT, KEY_COOLDOWN_SEC, KEY_UGC_RIGHT, KEY_WATERMARK_TEXT,
        KEY_SENSITIVE_WORDS_PATH, KEY_ARCHIVE_RETENTION_DAYS,
        KEY_INTAKE_ENABLED, KEY_INTAKE_ALLOW_STRANGER, KEY_INTAKE_CATEGORY, KEY_INTAKE_KEYWORD,
        KEY_DEBUG_ENABLED, KEY_DEBUG_PORT
    )

    private const val MMKV_ID = "xxu_wall_config"
    private var kv: MMKV? = null

    // ─── In-memory view ──────────────────────────────────────────────
    @Volatile var autoPublish: Boolean = false
    @Volatile var publishIntervalMinSec: Int = 40
    @Volatile var publishIntervalMaxSec: Int = 120
    @Volatile var dailyLimit: Int = 50
    @Volatile var cooldownSec: Int = 60
    @Volatile var ugcRight: Int = 1
    @Volatile var watermarkText: String = "XX大学万能墙"
    @Volatile var sensitiveWordsPath: String = ""
    @Volatile var archiveRetentionDays: Int = 180

    @Volatile var intakeEnabled: Boolean = true
    @Volatile var intakeAllowStranger: Boolean = false
    @Volatile var intakeDefaultCategory: String = "树洞"
    @Volatile var intakeKeyword: String = ""

    @Volatile var debugEnabled: Boolean = true
    @Volatile var debugPort: Int = 47823

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (appCtx.packageName == MODULE_PACKAGE) initLocal(appCtx) else loadFromProvider(appCtx)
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
        autoPublish = k.decodeBool(KEY_AUTO_PUBLISH, false)
        publishIntervalMinSec = k.decodeInt(KEY_PUBLISH_INTERVAL_MIN, 40)
        publishIntervalMaxSec = k.decodeInt(KEY_PUBLISH_INTERVAL_MAX, 120)
        dailyLimit = k.decodeInt(KEY_DAILY_LIMIT, 50)
        cooldownSec = k.decodeInt(KEY_COOLDOWN_SEC, 60)
        ugcRight = k.decodeInt(KEY_UGC_RIGHT, 1)
        watermarkText = k.decodeString(KEY_WATERMARK_TEXT, "XX大学万能墙") ?: "XX大学万能墙"
        sensitiveWordsPath = k.decodeString(KEY_SENSITIVE_WORDS_PATH, "") ?: ""
        archiveRetentionDays = k.decodeInt(KEY_ARCHIVE_RETENTION_DAYS, 180)
        intakeEnabled = k.decodeBool(KEY_INTAKE_ENABLED, true)
        intakeAllowStranger = k.decodeBool(KEY_INTAKE_ALLOW_STRANGER, false)
        intakeDefaultCategory = k.decodeString(KEY_INTAKE_CATEGORY, "树洞") ?: "树洞"
        intakeKeyword = k.decodeString(KEY_INTAKE_KEYWORD, "") ?: ""
        debugEnabled = k.decodeBool(KEY_DEBUG_ENABLED, true)
        debugPort = k.decodeInt(KEY_DEBUG_PORT, 47823)
    }

    fun save(key: String, value: Any?) {
        val k = kv ?: return.also { Log.w("[WallConfig] save() outside module process") }
        when (value) {
            is Int -> k.encode(key, value)
            is Boolean -> k.encode(key, value)
            is String -> k.encode(key, value)
            null -> k.removeValueForKey(key)
        }
        apply(key, value)
    }

    private fun apply(key: String, v: Any?) = when (key) {
        KEY_AUTO_PUBLISH -> autoPublish = (v as? Boolean) ?: false
        KEY_PUBLISH_INTERVAL_MIN -> publishIntervalMinSec = (v as? Int) ?: 40
        KEY_PUBLISH_INTERVAL_MAX -> publishIntervalMaxSec = (v as? Int) ?: 120
        KEY_DAILY_LIMIT -> dailyLimit = (v as? Int) ?: 50
        KEY_COOLDOWN_SEC -> cooldownSec = (v as? Int) ?: 60
        KEY_UGC_RIGHT -> ugcRight = (v as? Int) ?: 1
        KEY_WATERMARK_TEXT -> watermarkText = v as? String ?: "XX大学万能墙"
        KEY_SENSITIVE_WORDS_PATH -> sensitiveWordsPath = v as? String ?: ""
        KEY_ARCHIVE_RETENTION_DAYS -> archiveRetentionDays = (v as? Int) ?: 180
        KEY_INTAKE_ENABLED -> intakeEnabled = (v as? Boolean) ?: true
        KEY_INTAKE_ALLOW_STRANGER -> intakeAllowStranger = (v as? Boolean) ?: false
        KEY_INTAKE_CATEGORY -> intakeDefaultCategory = v as? String ?: "树洞"
        KEY_INTAKE_KEYWORD -> intakeKeyword = v as? String ?: ""
        KEY_DEBUG_ENABLED -> debugEnabled = (v as? Boolean) ?: true
        KEY_DEBUG_PORT -> debugPort = (v as? Int) ?: 47823
        else -> {}
    }

    private fun b(raw: String, def: Boolean) = raw == "1" || raw.equals("true", true) || (raw.isEmpty() && def)

    // ─── INJECTED side (via ContentProvider) ─────────────────────────
    private fun loadFromProvider(context: Context) {
        try {
            val uri = android.net.Uri.parse("content://me.yourschool.wall.config/prefs")
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val ki = c.getColumnIndex("key"); val vi = c.getColumnIndex("value")
                if (ki < 0 || vi < 0) return@use
                while (c.moveToNext()) {
                    val key = c.getString(ki) ?: continue
                    val raw = c.getString(vi) ?: ""
                    when (key) {
                        KEY_AUTO_PUBLISH -> autoPublish = b(raw, false)
                        KEY_PUBLISH_INTERVAL_MIN -> publishIntervalMinSec = raw.toIntOrNull() ?: 40
                        KEY_PUBLISH_INTERVAL_MAX -> publishIntervalMaxSec = raw.toIntOrNull() ?: 120
                        KEY_DAILY_LIMIT -> dailyLimit = raw.toIntOrNull() ?: 50
                        KEY_COOLDOWN_SEC -> cooldownSec = raw.toIntOrNull() ?: 60
                        KEY_UGC_RIGHT -> ugcRight = raw.toIntOrNull() ?: 1
                        KEY_WATERMARK_TEXT -> if (raw.isNotEmpty()) watermarkText = raw
                        KEY_SENSITIVE_WORDS_PATH -> sensitiveWordsPath = raw
                        KEY_ARCHIVE_RETENTION_DAYS -> archiveRetentionDays = raw.toIntOrNull() ?: 180
                        KEY_INTAKE_ENABLED -> intakeEnabled = b(raw, true)
                        KEY_INTAKE_ALLOW_STRANGER -> intakeAllowStranger = b(raw, false)
                        KEY_INTAKE_CATEGORY -> if (raw.isNotEmpty()) intakeDefaultCategory = raw
                        KEY_INTAKE_KEYWORD -> intakeKeyword = raw
                        KEY_DEBUG_ENABLED -> debugEnabled = b(raw, true)
                        KEY_DEBUG_PORT -> debugPort = raw.toIntOrNull() ?: 47823
                    }
                }
            }
            Log.i("[WallConfig] loaded config via ContentProvider")
        } catch (e: Exception) {
            Log.w("[WallConfig] provider read failed, using defaults: ${e.message}")
        }
    }
}
