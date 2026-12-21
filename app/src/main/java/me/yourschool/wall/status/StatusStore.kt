package me.yourschool.wall.status

import android.content.Context
import com.tencent.mmkv.MMKV
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * M5: Local persistent ledger. Maps serial ↔ submission ↔ state.
 *
 * Retention: kept for at least 6 months (per compliance). We never auto-purge
 * items younger than 180 days; older items can be cleaned by config.
 */
class StatusStore(context: Context) {

    enum class State { PENDING, PUBLISHED, REJECTED, FAILED }

    data class Entry(
        val serial: String,
        val submissionId: String,
        val submitter: String,
        val studentIdHash: String,
        val category: String,
        val contentHash: String,
        val originalImages: List<String>,
        val state: State,
        val tid: String = "",
        val publishedImagePath: String = "",
        val createdAtMs: Long = System.currentTimeMillis(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    private val kv: MMKV = MMKV.mmkvWithID("xxu_wall_ledger")
    private val indexFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    fun upsert(entry: Entry) {
        kv.encode(key(entry.serial), toJson(entry).toString())
        val set = getSerials() + entry.serial
        kv.encode(SERIALS_KEY, set)
    }

    fun get(serial: String): Entry? {
        val s = kv.decodeString(key(serial)) ?: return null
        return fromJson(JSONObject(s))
    }

    fun allSerials(): Set<String> =
        kv.decodeStringSet(SERIALS_KEY, emptySet()) ?: emptySet()

    fun allEntries(): List<Entry> = allSerials().mapNotNull { get(it) }

    fun setState(serial: String, state: State, tid: String = "", imagePath: String = "") {
        val cur = get(serial) ?: return
        upsert(cur.copy(state = state, tid = tid.ifEmpty { cur.tid },
                       publishedImagePath = imagePath.ifEmpty { cur.publishedImagePath },
                       updatedAtMs = System.currentTimeMillis()))
    }

    /** Delete a record locally AND remove the related Qzone feed (caller's job). */
    fun remove(serial: String) {
        kv.removeValueForKey(key(serial))
        kv.encode(SERIALS_KEY, getSerials() - serial)
    }

    /** Purge entries older than [days]. Disabled by default; call manually. */
    fun purgeOlderThan(days: Int) {
        val cut = System.currentTimeMillis() - days * 86400_000L
        for (e in allEntries()) if (e.updatedAtMs < cut) remove(e.serial)
    }

    private fun key(serial: String) = "entry:$serial"
    private fun getSerials(): Set<String> = allSerials()

    private fun toJson(e: Entry) = JSONObject().apply {
        put("serial", e.serial); put("submission_id", e.submissionId)
        put("submitter", e.submitter); put("student_id_hash", e.studentIdHash)
        put("category", e.category); put("content_hash", e.contentHash)
        put("original_images", org.json.JSONArray(e.originalImages))
        put("state", e.state.name); put("tid", e.tid)
        put("published_image_path", e.publishedImagePath)
        put("created_at", e.createdAtMs); put("updated_at", e.updatedAtMs)
    }

    private fun fromJson(o: JSONObject) = Entry(
        serial = o.getString("serial"),
        submissionId = o.optString("submission_id"),
        submitter = o.optString("submitter"),
        studentIdHash = o.optString("student_id_hash"),
        category = o.optString("category"),
        contentHash = o.optString("content_hash"),
        originalImages = o.optJSONArray("original_images")?.let {
            (0 until it.length()).map(it::getString)
        } ?: emptyList(),
        state = State.valueOf(o.optString("state", "PENDING")),
        tid = o.optString("tid"),
        publishedImagePath = o.optString("published_image_path"),
        createdAtMs = o.optLong("created_at"),
        updatedAtMs = o.optLong("updated_at")
    )

    companion object {
        private const val SERIALS_KEY = "serials"
    }
}
