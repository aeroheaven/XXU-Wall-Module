package me.yourschool.wall.source

import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Default HTTP implementation of SourceApi.
 *
 * Server contract (minimal):
 *   GET  {base}/api/pending?limit=N →
 *     { "items": [ { "id":"...", "category":"...", "content":"...",
 *                    "images":["url1","url2"], "submitter":"...",
 *                    "student_id_hash":"...", "submitted_at":123 } ] }
 *
 *   POST {base}/api/done  { "id":"...", "tid":"...", "image_path":"..." }
 *   POST {base}/api/reject{ "id":"...", "reason":"..." }
 *
 * If WallConfig.sourceApiUrl is empty → all methods return empty / false.
 */
class HttpSource : SourceApi {

    companion object { private const val TAG = "HttpSource" }

    override fun fetchPending(limit: Int): List<Submission> {
        val base = WallConfig.sourceApiUrl
        if (base.isBlank()) return emptyList()

        return runCatching {
            val json = request("GET", "$base/api/pending?limit=$limit", null)
            val items = JSONArray(json.optString("items", "[]"))
            (0 until items.length()).map { i ->
                val o = items.getJSONObject(i)
                val imgs = o.optJSONArray("images") ?: JSONArray()
                Submission(
                    id = o.getString("id"),
                    category = o.optString("category", "general"),
                    content = o.optString("content", ""),
                    imagePaths = (0 until imgs.length()).map { imgs.getString(it) },
                    submitter = o.optString("submitter", ""),
                    studentIdHash = o.optString("student_id_hash", ""),
                    submittedAtMs = o.optLong("submitted_at", System.currentTimeMillis())
                )
            }
        }.getOrElse { e ->
            Log.e("[$TAG] fetchPending failed", e)
            emptyList()
        }
    }

    override fun markDone(id: String, tid: String, publishedImagePath: String): Boolean {
        val base = WallConfig.sourceApiUrl
        if (base.isBlank()) return true
        return runCatching {
            val body = JSONObject().apply {
                put("id", id); put("tid", tid); put("image_path", publishedImagePath)
            }
            val json = request("POST", "$base/api/done", body.toString())
            json.optInt("ok", json.optInt("ret", -1)) == 0 || json.optBoolean("ok", false)
        }.getOrElse { e -> Log.e("[$TAG] markDone failed", e); false }
    }

    override fun markRejected(id: String, reason: String): Boolean {
        val base = WallConfig.sourceApiUrl
        if (base.isBlank()) return true
        return runCatching {
            val body = JSONObject().apply { put("id", id); put("reason", reason) }
            val json = request("POST", "$base/api/reject", body.toString())
            json.optInt("ok", json.optInt("ret", -1)) == 0 || json.optBoolean("ok", false)
        }.getOrElse { e -> Log.e("[$TAG] markRejected failed", e); false }
    }

    private fun request(method: String, urlStr: String, body: String?): JSONObject {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        conn.setRequestProperty("Accept", "application/json")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body) }
        }
        val stream = if (conn.responseCode >= 400) conn.errorStream else conn.inputStream
        val text = stream?.let { BufferedReader(InputStreamReader(it, "UTF-8")).use { r -> r.readText() } } ?: "{}"
        return JSONObject(text)
    }
}
