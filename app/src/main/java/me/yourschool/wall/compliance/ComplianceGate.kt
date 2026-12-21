package me.yourschool.wall.compliance

import android.graphics.Bitmap
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.util.Log
import java.io.File

/**
 * Compliance pre-publish gate. NO external HTTP — every check is local in-process.
 *
 * Gates:
 *   1. sensitive words — text vs. loaded word list (from a local file path).
 *   2. cooldown        — per-submitter, WallConfig.cooldownSec.
 *   3. image review    — a locally-registered [LocalImageChecker] (NSFW/violence/QR/OCR).
 *        If no checker is registered, behavior = fail-closed by default (block image
 *        posts) unless an operator opts in to auto-pass. Text-only posts skip this.
 *
 * Identity/student-ID binding is intentionally NOT enforced (operator requirement).
 */
object ComplianceGate {

    /** Operator-registered local model backend (e.g. bundled classifier). */
    fun interface LocalImageChecker {
        /** null = pass; non-null = short reason for block */
        fun check(bitmap: Bitmap, path: File): String?
    }

    @Volatile var localChecker: LocalImageChecker? = null

    /** When true, image posts pass even without a checker (not recommended). */
    @Volatile var autoPassImagesWithoutChecker: Boolean = false

    private val sensitiveWords = mutableSetOf<String>()
    private val lastSubmit = mutableMapOf<String, Long>()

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

    fun checkCooldown(submitterKey: String): String? {
        val cd = WallConfig.cooldownSec * 1000L
        val last = lastSubmit[submitterKey] ?: 0L
        val now = System.currentTimeMillis()
        if (now - last < cd) return "冷却中，请稍候(${WallConfig.cooldownSec}s)"
        lastSubmit[submitterKey] = now
        return null
    }

    /** Local-only image review. */
    fun reviewImage(bitmap: Bitmap, path: File): String? {
        val checker = localChecker
        return when {
            checker != null -> checker.check(bitmap, path)
            autoPassImagesWithoutChecker -> {
                Log.w("[Compliance] no local checker; auto-pass enabled")
                null
            }
            else -> "未配置本地图像审核器(fail-closed)"
        }
    }

    /** All-in-one entry. Returns null if allowed, else a reason. */
    fun allow(content: String, submitterKey: String, bitmap: Bitmap?, path: File?): String? {
        checkText(content)?.let { return it }
        checkCooldown(submitterKey)?.let { return it }
        if (bitmap != null && path != null) reviewImage(bitmap, path)?.let { return it }
        return null
    }
}
