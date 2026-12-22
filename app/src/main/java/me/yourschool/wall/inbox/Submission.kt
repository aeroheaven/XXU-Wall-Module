package me.yourschool.wall.inbox

import org.json.JSONArray
import org.json.JSONObject

/**
 * A single wall submission captured locally (from a QQ private chat).
 * No network source — it is created in-process by MsgIntake.
 *
 * A submission maps 1:1 to one private-chat conversation (one "投稿窗口").
 */
data class Submission(
    val id: String,                       // internal id (senderUin + ts)
    val category: String,                 // 表白/失物/树洞/... -> serial prefix
    val content: String,                  // text body
    val imagePaths: List<String>,         // local image file paths (may be empty)
    val senderUin: String,                // who submitted (QQ uin)
    val senderName: String,               // display handle (remark/nick)
    val submittedAtMs: Long,
    val msgId: Long = 0L,                 // NT kernel MsgRecord.msgId (for recall/delete + dedup)
    var serial: String = "",              // assigned on enqueue: 类别+日期+流水
    var state: State = State.PENDING
) {
    enum class State { PENDING, PUBLISHED, REJECTED, FAILED }

    fun toJson() = JSONObject().apply {
        put("id", id); put("category", category); put("content", content)
        put("images", JSONArray(imagePaths)); put("sender_uin", senderUin)
        put("sender_name", senderName); put("submitted_at", submittedAtMs)
        put("msg_id", msgId)
        put("serial", serial); put("state", state.name)
    }

    companion object {
        fun fromJson(o: JSONObject) = Submission(
            id = o.getString("id"),
            category = o.optString("category", "树洞"),
            content = o.optString("content", ""),
            imagePaths = o.optJSONArray("images")?.let {
                (0 until it.length()).map(it::getString)
            } ?: emptyList(),
            senderUin = o.optString("sender_uin"),
            senderName = o.optString("sender_name"),
            submittedAtMs = o.optLong("submitted_at", System.currentTimeMillis()),
            msgId = o.optLong("msg_id", 0L),
            serial = o.optString("serial"),
            state = runCatching { State.valueOf(o.optString("state", "PENDING")) }
                .getOrDefault(State.PENDING)
        )
    }
}
