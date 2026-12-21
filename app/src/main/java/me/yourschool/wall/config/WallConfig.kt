package me.yourschool.wall.config

import android.content.Context
import com.tencent.mmkv.MMKV

/**
 * Module configuration stored in MMKV.
 * All values have safe defaults so the module works without a settings UI initially.
 */
object WallConfig {

    private const val MMKV_ID = "xxu_wall_config"
    private var kv: MMKV? = null

    // ─── Keys ────────────────────────────────────────────────────────
    private const val KEY_SOURCE_API_URL = "source_api_url"
    private const val KEY_PUBLISH_INTERVAL_MIN = "publish_interval_min"
    private const val KEY_PUBLISH_INTERVAL_MAX = "publish_interval_max"
    private const val KEY_DAILY_LIMIT = "daily_limit"
    private const val KEY_UGC_RIGHT = "ugc_right"
    private const val KEY_WATERMARK_TEXT = "watermark_text"
    private const val KEY_WATERMARK_LOGO_PATH = "watermark_logo_path"

    // ─── Defaults ────────────────────────────────────────────────────
    var sourceApiUrl: String = ""
        set(v) { field = v; kv?.encode(KEY_SOURCE_API_URL, v) }

    var publishIntervalMinSec: Int = 40
        set(v) { field = v; kv?.encode(KEY_PUBLISH_INTERVAL_MIN, v) }

    var publishIntervalMaxSec: Int = 120
        set(v) { field = v; kv?.encode(KEY_PUBLISH_INTERVAL_MAX, v) }

    var dailyLimit: Int = 50
        set(v) { field = v; kv?.encode(KEY_DAILY_LIMIT, v) }

    /**
     * UGC privacy level:
     *   1=all, 4=friends, 16=partial visible, 64=self only, 128=partial hidden
     */
    var ugcRight: Int = 1
        set(v) { field = v; kv?.encode(KEY_UGC_RIGHT, v) }

    var watermarkText: String = "XX大学万能墙"
        set(v) { field = v; kv?.encode(KEY_WATERMARK_TEXT, v) }

    fun init(context: Context) {
        try {
            MMKV.initialize(context)
            kv = MMKV.mmkvWithID(MMKV_ID)
            loadAll()
        } catch (e: Exception) {
            // MMKV init failure is not fatal for M1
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
    }
}
