package me.yourschool.wall.util

import me.yourschool.wall.entry.HookEntry
import me.yourschool.wall.qzone.QzonePublish
import me.yourschool.wall.status.SerialNumber
import me.yourschool.wall.status.StatusStore

/**
 * Operator utilities triggered manually (e.g. via a debug activity or
 * a `adb shell am broadcast` receiver that future work may add).
 *
 * Currently only programmatic entry points are exposed; wiring a
 * UI / broadcast receiver is left to the deployment step so the module
 * itself stays passive and auditable.
 */
object ManualConsole {

    fun listAll(): List<StatusStore.Entry> =
        HookEntry.statusStore?.allEntries().orEmpty()

    fun findBySerial(serial: String): StatusStore.Entry? =
        HookEntry.statusStore?.get(serial)

    /** Recall a previously published post. Returns true on success. */
    fun recall(serial: String, app: android.app.Application): Boolean {
        val store = HookEntry.statusStore ?: return false
        val entry = store.get(serial) ?: return false
        if (entry.state != StatusStore.State.PUBLISHED) return false

        val publish = runCatching { QzonePublish(app) }.getOrNull() ?: return false
        val ok = entry.tid.isNotBlank() && publish.deleteFeed(entry.tid)
        if (ok) {
            store.setState(serial, StatusStore.State.REJECTED)
            Log.i("[ManualConsole] Recalled $serial")
        }
        return ok
    }

    /** Force the processor to re-queue a FAILED entry next tick. */
    fun retry(serial: String) {
        val store = HookEntry.statusStore ?: return
        val e = store.get(serial) ?: return
        if (e.state == StatusStore.State.FAILED) {
            store.setState(serial, StatusStore.State.PENDING)
        }
    }
}
