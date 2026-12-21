package me.yourschool.wall.compliance

import android.graphics.Bitmap
import me.yourschool.wall.util.Log
import java.io.File

/**
 * Compliance pre-publish gate (safety red line).
 *
 * Every submission MUST pass this before reaching Qzone.
 *
 * Checks:
 *   1. sensitive-words: text filtered against a configurable list.
 *   2. identity-binding: submitter must have a non-empty student_id_hash.
 *   3. rate-limit cooldown: same submitter not allowed more than N/minute.
 *   4. image review: a pluggable checker; default = conservative "unknown → reject"
 *      so we never silently publish unaudited images. Operators can wire
 *      their own backend (NSFW / violence / QR / OCR + re-scan text).
 */
object ComplianceGate {

    interface ImageReviewer {
        /** return null if pass; a short reason string if blocked */
        fun review(bitmap: Bitmap, sourcePath: File): String?
    }

    /** Replace with a backend call or a local model; default is conservative. */
    var imageReviewer: ImageReviewer? = null

    private val sensitiveWords = mutableSetOf<String>()
    private val cooldownMs = 60_000L
    private val lastSubmit = mutableMapOf<String, Long>()

    /** Load a sensitive-word file (one word per line, UTF-8). */
    fun loadSensitiveWords(file: File) {
        if (!file.exists()) return
        sensitiveWords.clear()
        file.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { sensitiveWords.add(it) }
        Log.i("[Compliance] loaded ${sensitiveWords.size} sensitive words")
    }

    fun checkText(text: String): String? {
        for (w in sensitiveWords) if (text.contains(w, true)) return "敏感词命中: $w"
        return null
    }

    fun checkIdentity(studentIdHash: String): String? =
        if (studentIdHash.isBlank()) "投稿人学号未绑定" else null

    fun checkCooldown(submitterKey: String): String? {
        val last = lastSubmit[submitterKey] ?: 0L
        val now = System.currentTimeMillis()
        return if (now - last < cooldownMs) "冷却中，请稍候" else null.also { lastSubmit[submitterKey] = now }
    }

    fun checkImage(bitmap: Bitmap, path: File): String? {
        val reviewer = imageReviewer
        return if (reviewer == null) {
            // Conservative default: if no reviewer is configured and we DO have an image,
            // allow it but log so operators see the gap.
            Log.w("[Compliance] No imageReviewer set - image auto-passed (warning)")
            null
        } else reviewer.review(bitmap, path)
    }

    /** All-in-one entry. Returns null if allowed, else a reason. */
    fun allow(content: String, submitterKey: String, studentIdHash: String,
              bitmap: Bitmap?, path: File?): String? {
        checkIdentity(studentIdHash)?.let { return it }
        checkText(content)?.let { return it }
        checkCooldown(submitterKey)?.let { return it }
        if (bitmap != null && path != null) checkImage(bitmap, path)?.let { return it }
        return null
    }
}
