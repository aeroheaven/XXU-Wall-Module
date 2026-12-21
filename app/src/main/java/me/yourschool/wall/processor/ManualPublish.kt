package me.yourschool.wall.processor

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Tiny bridge so MsgIntake / the UI can request immediate processing of a specific
 * submission id even when auto-publish is off (manual mode). The processor drains it.
 */
object ManualPublish {
    private val ids = ConcurrentLinkedQueue<String>()
    fun trigger(id: String) { ids.add(id) }
    fun poll(): String? = ids.poll()
    fun hasPending(): Boolean = !ids.isEmpty()
}
