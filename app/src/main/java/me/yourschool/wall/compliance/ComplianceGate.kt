package me.yourschool.wall.compliance

import android.graphics.Bitmap
import android.util.Base64
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Compliance pre-publish gate (safety red line). Every submission MUST pass here.
 *
 * Gates (all config-driven from WallConfig, editable in the module Settings UI):
 *   1. sensitive words  - text vs. loaded word list.
 *   2. cooldown         - per-submitter, WallConfig.cooldownSec.
 *   3. image review     - mode = off | local | remote | both.
 *        remote: POST {"image": base64} to WallConfig.reviewApiUrl,
 *                expect {"ok":true} or {"ok":false,"reason":"..."}.
 *        local : an operator-registered [LocalImageChecker] (NSFW/violence/QR/OCR).
 *      When a required backend is unavailable, behavior is set by reviewFailOpen
 *      (default false = fail-CLOSED, i.e. block, for safety).
 *
 * Identity/student-ID binding is intentionally NOT enforced (operator requirement).
 */
object ComplianceGate {

    /** Operator-injected local model backend (e.g. a bundled/loaded classifier). */
    fun interface LocalImageChecker {
        /** null = pass; non-null = short reason for block */
        fun check(bitmap: Bitmap, path: File): String?
    }

    @Volatile var localChecker: LocalImageChecker? = null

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

    /** Decide image review outcome per configured mode. */
    fun reviewImage(bitmap: Bitmap, path: File): String? {
        val mode = WallConfig.reviewMode.lowercase()
        if (mode == "off") return null

        val needRemote = mode == "remote" || mode == "both"
        val needLocal = mode == "local" || mode == "both"
        var sawBackend = false

        if (needLocal) {
            val checker = localChecker
            if (checker != null) {
                sawBackend = true
                checker.check(bitmap, path)?.let { return it }
            } else if (mode == "local") {
                return if (WallConfig.reviewFailOpen) null
                else "本地审核器未配置(fail-closed)"
            }
        }

        if (needRemote) {
            if (WallConfig.reviewApiUrl.isBlank()) {
                if (mode == "remote") {
                    return if (WallConfig.reviewFailOpen) null
                    else "审核接口未配置(fail-closed)"
                }
            } else {
                sawBackend = true
                val r = requestRemoteReview(bitmap)
                if (r == null) {
                    return if (WallConfig.reviewFailOpen) null
                    else "审核后端不可达(fail-closed)"
                }
                if (r.first) return null else return r.second
            }
        }

        if (!sawBackend) {
            return if (WallConfig.reviewFailOpen) null else "无可用审核后端(fail-closed)"
        }
        return null
    }

    /** null=unreachable, Pair(true,_)=pass, Pair(false,reason)=block */
    private fun requestRemoteReview(bitmap: Bitmap): Pair<Boolean, String>? {
        return try {
            val bytes = ByteArrayOutputStream().apply {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, this)
            }.toByteArray()
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val body = JSONObject().apply { put("image", b64) }.toString()

            val conn = URL(WallConfig.reviewApiUrl).openConnection() as HttpURLConnection
            conn.apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = WallConfig.reviewTimeoutSec * 1000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val stream = if (conn.responseCode >= 400) conn.errorStream else conn.inputStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, "UTF-8")).use { r -> r.readText() }
            } ?: return null
            if (text.isBlank()) return null

            val json = JSONObject(text)
            val ok = json.optBoolean("ok", json.optInt("ret", 1) == 0)
            val reason = json.optString("reason", json.optString("label", "审核拒绝"))
            Pair(ok, reason)
        } catch (e: Exception) {
            Log.e("[Compliance] remote review error", e)
            null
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
