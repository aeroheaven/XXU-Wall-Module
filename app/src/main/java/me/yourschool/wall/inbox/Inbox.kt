package me.yourschool.wall.inbox

import android.content.Context
import com.tencent.mmkv.MMKV
import me.yourschool.wall.status.SerialNumber
import me.yourschool.wall.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-process + persisted inbox of submissions awaiting operator decision / publish.
 * Fed by MsgIntake (QQ private chat), drained by SubmissionProcessor.
 *
 * Stored in this app's private MMKV. NOTE: the injected QQ process cannot share
 * the module's MMKV across UID; therefore the LIVE queue lives in the QQ process
 * (where MsgIntake runs) and is mirrored to a QQ-readable MMKV via a file-mode that
 * both processes reach through the same absolute path passed to [init]. For the MVP,
 * MsgIntake runs inside QQ, so the queue is QQ-process-owned and the UI reads it back
 * through [me.yourschool.wall.inbox.InboxMirror] (ContentProvider) — see that file.
 */
object Inbox {

    private const val TAG = "Inbox"
    private const val MMKV_ID = "xxu_wall_inbox"
    private const val KEY_ITEMS = "items"

    private var kv: MMKV? = null
    private val lock = Any()
    private val mem = LinkedHashMap<String, Submission>() // id -> sub, insertion order

    /** Call in whichever process owns the queue (QQ process from MsgIntake,
     *  or module process from the UI). */
    fun init(context: Context) {
        try {
            com.tencent.mmkv.MMKV.initialize(context)
            kv = MMKV.mmkvWithID(MMKV_ID, Context.MODE_PRIVATE)
            synchronized(lock) {
                if (mem.isEmpty()) reloadFromDisk()
            }
        } catch (e: Exception) {
            Log.w("[$TAG] init failed: ${e.message}")
        }
    }

    private fun reloadFromDisk() {
        val raw = kv?.decodeString(KEY_ITEMS) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = Submission.fromJson(arr.getJSONObject(i))
                mem[s.id] = s
            }
        }
    }

    private fun persist() {
        val arr = JSONArray()
        mem.values.forEach { arr.put(it.toJson()) }
        kv?.encode(KEY_ITEMS, arr.toString())
    }

    /** Enqueue a new submission, assigning a serial number (deduped across all).
     *  Skips duplicates that share the same NT msgId (e.g. history replayed on sync). */
    fun add(sub: Submission): Submission {
        synchronized(lock) {
            if (sub.msgId != 0L && mem.values.any { it.msgId == sub.msgId }) {
                Log.d("[$TAG] skip duplicate msgId=${sub.msgId}")
                return mem.values.first { it.msgId == sub.msgId }
            }
            val usedSerials = mem.values.mapNotNull { it.serial.ifBlank { null } }.toSet()
            if (sub.serial.isBlank()) {
                sub.serial = SerialNumber.generate(sub.category, usedSerials).full
            }
            mem[sub.id] = sub
            persist()
        }
        Log.i("[$TAG] +${sub.serial} from ${sub.senderName.ifBlank { sub.senderUin }}")
        return sub
    }

    /** Remove submissions whose msgId is in [ids] (recall / delete). Returns count removed. */
    fun removeByMsgIds(ids: Collection<Long>): Int {
        if (ids.isEmpty()) return 0
        val set = ids.toHashSet()
        var n = 0
        synchronized(lock) {
            val it = mem.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.value.msgId != 0L && set.contains(e.value.msgId)) { it.remove(); n++ }
            }
            if (n > 0) persist()
        }
        if (n > 0) Log.i("[$TAG] removed $n submission(s) by msgId (recall/delete)")
        return n
    }

    fun hasMsgId(id: Long): Boolean =
        id != 0L && synchronized(lock) { mem.values.any { it.msgId == id } }

    fun pending(): List<Submission> =
        synchronized(lock) { mem.values.filter { it.state == Submission.State.PENDING } }

    fun all(): List<Submission> = synchronized(lock) { mem.values.toList() }

    fun get(id: String): Submission? = synchronized(lock) { mem[id] }

    fun update(sub: Submission) {
        synchronized(lock) { mem[sub.id] = sub; persist() }
    }

    fun setState(id: String, state: Submission.State) {
        synchronized(lock) { mem[id]?.let { it.state = state; persist() } }
    }

    fun remove(id: String) {
        synchronized(lock) { mem.remove(id); persist() }
    }

    fun countPending(): Int = pending().size
}
