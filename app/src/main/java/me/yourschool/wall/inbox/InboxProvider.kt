package me.yourschool.wall.inbox

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import me.yourschool.wall.util.Log

/**
 * Inbox store hosted by the MODULE app so the injected QQ process (different UID)
 * can enqueue/read submissions across process via ContentResolver.
 *
 * authority: me.yourschool.wall.inbox
 *  - insert(uri, cv)            -> enqueue a submission
 *  - query(.../inbox)           -> all submissions (columns below)
 *  - call(method, arg, extras):
 *       "list_pending"  -> Bundle{ json = <array of pending> }
 *       "list_all"      -> Bundle{ json = <array of all> }
 *       "set_state"     (arg=id, extras.state) -> Bundle{ ok }
 *       "remove"        (arg=id)               -> Bundle{ ok }
 *       "count_pending"                          -> Bundle{ n }
 */
class InboxProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        context?.let { me.yourschool.wall.inbox.Inbox.init(it) }
        return true
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val v = values ?: return null
        val images = (v.getAsString("images") ?: "").split("|").filter { it.isNotBlank() }
        val sub = Submission(
            id = v.getAsString("id") ?: return null,
            category = v.getAsString("category") ?: "树洞",
            content = v.getAsString("content") ?: "",
            imagePaths = images,
            senderUin = v.getAsString("sender_uin") ?: "",
            senderName = v.getAsString("sender_name") ?: "",
            submittedAtMs = v.getAsLong("submitted_at") ?: System.currentTimeMillis(),
            msgId = v.getAsLong("msg_id") ?: 0L
        )
        Inbox.add(sub)
        return Uri.withAppendedPath(BASE_URI, sub.id)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor {
        val cols = arrayOf("id", "category", "content", "images", "sender_uin",
            "sender_name", "submitted_at", "msg_id", "serial", "state")
        val c = MatrixCursor(cols)
        for (s in Inbox.all()) {
            c.addRow(arrayOf(s.id, s.category, s.content, s.imagePaths.joinToString("|"),
                s.senderUin, s.senderName, s.submittedAtMs, s.msgId, s.serial, s.state.name))
        }
        return c
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        when (method) {
            "list_pending" -> out.putString("json", serialize(Inbox.pending()))
            "list_all" -> out.putString("json", serialize(Inbox.all()))
            "set_state" -> {
                val st = extras?.getString("state")
                if (arg != null && st != null) Inbox.setState(arg, Submission.State.valueOf(st))
                out.putBoolean("ok", true)
            }
            "remove" -> { arg?.let { Inbox.remove(it) }; out.putBoolean("ok", true) }
            "remove_by_msgids" -> {
                val ids = (extras?.getString("ids") ?: "")
                    .split(",").mapNotNull { it.trim().toLongOrNull() }
                out.putInt("removed", Inbox.removeByMsgIds(ids))
            }
            "has_msgid" -> out.putBoolean("has", Inbox.hasMsgId((arg ?: "0").toLongOrNull() ?: 0L))
            "count_pending" -> out.putInt("n", Inbox.countPending())
            "publish_now" -> { arg?.let { publishQueue.add(it) }; out.putBoolean("ok", true) }
            "drain_publish" -> {
                val list = ArrayList(publishQueue); publishQueue.clear()
                out.putStringArrayList("ids", list)
            }
            "set_diag" -> { diagText = arg ?: ""; out.putBoolean("ok", true) }
            "get_diag" -> out.putString("diag", diagText ?: "")
            else -> out.putBoolean("ok", false)
        }
        return out
    }

    // UI -> QQ process manual publish commands
    private val publishQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()

    // QQ process -> UI live intake diagnostics (pushed via call("set_diag", text))
    @Volatile var diagText: String? = null

    private fun serialize(list: List<Submission>): String {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    override fun update(uri: Uri, v: ContentValues?, s: String?, sa: Array<out String?>?): Int = 0
    override fun delete(uri: Uri, s: String?, sa: Array<out String?>?): Int = 0
    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/vnd.me.yourschool.wall.inbox"

    companion object {
        const val AUTHORITY = "me.yourschool.wall.inbox"
        val BASE_URI: Uri = Uri.parse("content://$AUTHORITY/inbox")
        private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(AUTHORITY, "inbox", 1)
            addURI(AUTHORITY, "inbox/#", 2)
        }
    }
}
