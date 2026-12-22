package me.yourschool.wall.inbox

import android.content.ContentValues
import android.content.Context
import android.os.Bundle
import me.yourschool.wall.util.Log
import org.json.JSONArray

/**
 * QQ-process side handle to the module-hosted [InboxProvider].
 * MsgIntake enqueues here; SubmissionProcessor drains + updates state here.
 * (The module's own UI reads Inbox directly, same process as the provider.)
 */
object InboxClient {

    private const val TAG = "InboxClient"
    private const val AUTHORITY = "me.yourschool.wall.inbox"
    private val URI = android.net.Uri.parse("content://$AUTHORITY/inbox")

    fun enqueue(context: Context, sub: Submission): Boolean = runCatching {
        val cv = ContentValues().apply {
            put("id", sub.id)
            put("category", sub.category)
            put("content", sub.content)
            put("images", sub.imagePaths.joinToString("|"))
            put("sender_uin", sub.senderUin)
            put("sender_name", sub.senderName)
            put("submitted_at", sub.submittedAtMs)
            put("msg_id", sub.msgId)
        }
        context.contentResolver.insert(URI, cv) != null
    }.getOrElse { Log.e("[$TAG] enqueue failed", it); false }

    /** QQ process removes submissions whose NT msgId was recalled/deleted. */
    fun removeByMsgIds(context: Context, ids: Collection<Long>): Int = runCatching {
        val ex = Bundle().apply { putString("ids", ids.joinToString(",")) }
        context.contentResolver.call(URI, "remove_by_msgids", null, ex)?.getInt("removed", 0) ?: 0
    }.getOrDefault(0)

    fun hasMsgId(context: Context, msgId: Long): Boolean = runCatching {
        context.contentResolver.call(URI, "has_msgid", msgId.toString(), null)
            ?.getBoolean("has", false) ?: false
    }.getOrDefault(false)

    fun listPending(context: Context): List<Submission> {
        val b = runCatching {
            context.contentResolver.call(URI, "list_pending", null, null)
        }.getOrNull() ?: Bundle()
        return parse(b.getString("json"))
    }

    fun listAll(context: Context): List<Submission> {
        val b = runCatching {
            context.contentResolver.call(URI, "list_all", null, null)
        }.getOrNull() ?: Bundle()
        return parse(b.getString("json"))
    }

    fun setState(context: Context, id: String, state: Submission.State) {
        runCatching {
            val ex = Bundle().apply { putString("state", state.name) }
            context.contentResolver.call(URI, "set_state", id, ex)
        }.onFailure { Log.w("[$TAG] setState failed: ${it.message}") }
    }

    fun countPending(context: Context): Int = runCatching {
        context.contentResolver.call(URI, "count_pending", null, null)?.getInt("n", 0) ?: 0
    }.getOrDefault(0)

    /** UI (module process) requests the QQ process to publish this submission now. */
    fun publishNow(context: Context, id: String) {
        runCatching { context.contentResolver.call(URI, "publish_now", id, null) }
            .onFailure { Log.w("[$TAG] publishNow failed: ${it.message}") }
    }

    /** QQ process drains pending manual-publish ids. */
    fun takePublishRequests(context: Context): List<String> = runCatching {
        context.contentResolver.call(URI, "drain_publish", null, null)
            ?.getStringArrayList("ids") ?: arrayListOf()
    }.getOrDefault(arrayListOf())

    /** QQ process pushes live intake diagnostics to the module UI. */
    fun pushDiag(context: Context, text: String) {
        runCatching { context.contentResolver.call(URI, "set_diag", text, null) }
    }

    /** Module UI reads the last-known intake diagnostics. */
    fun readDiag(context: Context): String = runCatching {
        context.contentResolver.call(URI, "get_diag", null, null)?.getString("diag") ?: ""
    }.getOrDefault("")

    private fun parse(json: String?): List<Submission> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { Submission.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }
}
