package me.yourschool.wall.qzone

import android.app.Application
import me.yourschool.wall.entry.HookEntry
import me.yourschool.wall.hook.BaseFunction
import me.yourschool.wall.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * M2+ : Qzone publish via Web CGI.
 *
 * Flow:
 *   1. Refresh cookies → get p_skey
 *   2. Compute g_tk = hash33(p_skey)
 *   3. POST to cgi_feed_publish with content / richval / ugc_right
 *   4. Parse response: ret=0 → tid (success), ret≠0 → handle error
 *
 * ⚠ CGI endpoint and field names derived from NapCat qzone.ts.
 *   Real-device packet capture recommended to confirm exact parameter set.
 *   Version-sensitive: may require adaptation for QQ 9.2.x+
 */
class QzonePublish(app: Application) : BaseFunction(app) {

    override val name = "QzonePublish"

    init { startInit() }

    companion object {
        // Primary endpoint for publishing feed
        // ⚠ VERIFY: capture h5.qzone.qq.com requests when manually posting via mobile browser
        private const val CGI_PUBLISH_URL =
            "https://h5.qzone.qq.com/webapp/ifamsqz/feed_publish"

        // Alternate: older CGI path (may still work on some versions)
        private const val CGI_PUBLISH_ALT =
            "https://c.qzone.qq.com/wzry/qzone_lim/ccgi_sqq_asyn_publish?g_tk={g_tk}"

        // Upload image endpoint
        // ⚠ VERIFY: field names "pic", "upload" from NapCat
        private const val UPLOAD_IMAGE_URL =
            "https://h5.qzone.qq.com/webapp/apps/qqmusicUpload/upload?g_tk={g_tk}"

        // Qzone upload via photo (alternative)
        private const val PHOTO_UPLOAD_URL =
            "https://h5.qzone.qq.com/cgi-bin/cgilist/photo_upload"

        // User agent mimicking mobile QQ browser
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/107.0.5304.141 " +
            "Mobile Safari/537.36 MQQBrowser/13.5 QQ/9.1.25.4800"
    }

    override fun init() {
        // No special init needed for CGI approach
        // Verify we have working cookies
        if (!HookEntry.cookieManager.isInit) {
            throw RuntimeException("CookieManager not initialized")
        }
        Log.i("[QzonePublish] Ready")
    }

    /**
     * Publish a text-only Qzone feed.
     * @param content The text content
     * @param ugcRight Privacy: 1=all, 4=friends, 16=partial, 64=self only
     * @return PublishResult with tid on success
     */
    fun publishText(content: String, ugcRight: Int = 1): PublishResult {
        val cookies = HookEntry.cookieManager
        if (!cookies.refreshCookies()) {
            return PublishResult.Error(-1, "Cookie refresh failed")
        }

        val pSkey = cookies.pSkey
        if (pSkey.isEmpty()) {
            return PublishResult.Error(-1, "p_skey is empty")
        }

        val gTk = HashUtils.generateGTk(pSkey)
        val cookieHeader = cookies.buildCookieHeader()

        return runCatching {
            val body = buildString {
                append("g_tk=").append(gTk)
                append("&format=json")
                append("&inCharset=utf-8")
                append("&outCharset=utf-8")
                append("&notice=0")
                append("&platform=h5")
                append("&needgcode=0")
                append("&_w=%s".format(cookies.uin))
                append("&source_from=39")
                append("&is_retail=1")
                append("&ctrl=31")
                append("&privacy=%d".format(ugcRight))
                append("&rt=0.011")
                append("&version=15093")
                append("&clientuin=")
                append("&key=%s".format(pSkey))
                append("&sign=")
                append("&content=").append(URLEncoder.encode(content, "UTF-8"))
                append("&richval=")
                append("&target_uins=")
            }

            val response = httpPost(
                url = CGI_PUBLISH_URL + "?g_tk=$gTk",
                body = body,
                cookies = cookieHeader,
                referer = "https://qi.qzone.qq.com/h5v1/feed/index.html"
            )

            parsePublishResponse(response)
        }.getOrElse { e ->
            Log.e("[QzonePublish] publishText failed", e)
            PublishResult.Error(-2, e.message ?: "Network error")
        }
    }

    /**
     * Publish with image(s). richval contains image metadata JSON.
     *
     * Image flow:
     *   1. Upload image → get URL + metadata (name, w, h, size)
     *   2. Build richval JSON array
     *   3. Publish with content + richval
     *
     * @param content Text
     * @param imagePaths Local file paths to images
     * @param ugcRight Privacy level
     */
    fun publishWithImages(
        content: String,
        imagePaths: List<String>,
        ugcRight: Int = 1
    ): PublishResult {
        val cookies = HookEntry.cookieManager
        if (!cookies.refreshCookies()) {
            return PublishResult.Error(-1, "Cookie refresh failed")
        }

        val pSkey = cookies.pSkey
        val gTk = HashUtils.generateGTk(pSkey)
        val cookieHeader = cookies.buildCookieHeader()

        // Upload images
        val richVals = mutableListOf<JSONObject>()
        for (path in imagePaths) {
            val uploadResult = uploadImage(path, gTk, cookieHeader, pSkey)
            if (uploadResult == null) {
                return PublishResult.Error(-3, "Image upload failed: $path")
            }
            richVals.add(uploadResult)
        }

        val richvalJson = "[" + richVals.joinToString(",") + "]"

        return runCatching {
            val body = buildString {
                append("g_tk=").append(gTk)
                append("&format=json")
                append("&inCharset=utf-8")
                append("&outCharset=utf-8")
                append("&notice=0")
                append("&platform=h5")
                append("&needgcode=0")
                append("&_w=%s".format(cookies.uin))
                append("&source_from=39")
                append("&is_retail=1")
                append("&ctrl=31")
                append("&privacy=%d".format(ugcRight))
                append("&rt=0.011")
                append("&version=15093")
                append("&clientuin=")
                append("&key=").append(pSkey)
                append("&sign=")
                append("&content=").append(URLEncoder.encode(content, "UTF-8"))
                append("&richval=").append(URLEncoder.encode(richvalJson, "UTF-8"))
                append("&target_uins=")
            }

            val response = httpPost(
                url = CGI_PUBLISH_URL + "?g_tk=$gTk",
                body = body,
                cookies = cookieHeader,
                referer = "https://qi.qzone.qq.com/h5v1/feed/index.html"
            )

            parsePublishResponse(response)
        }.getOrElse { e ->
            Log.e("[QzonePublish] publishWithImages failed", e)
            PublishResult.Error(-2, e.message ?: "Network error")
        }
    }

    /**
     * Upload a single image to Qzone.
     * Returns a richval JSON object with image metadata.
     *
     * ⚠ UPLOAD IMAGE FORMAT: multipart/form-data
     *   Field names vary by version. Primary: "pic" (file), "watermark", "album_id"
     *   Alternative: "upload" for the file field
     *   NapCat uses: POST with FormData { file: base64Data, ... }
     *
     * @return JSONObject with keys: {"name":"...","url":"...","w":...,"h":...,"size":...}
     *   or null on failure
     */
    private fun uploadImage(
        filePath: String,
        gTk: String,
        cookieHeader: String,
        pSkey: String
    ): JSONObject? {
        return runCatching {
            val file = java.io.File(filePath)
            if (!file.exists()) {
                Log.e("[QzonePublish] Image not found: $filePath")
                return null
            }

            val boundary = "----WallBoundary${System.currentTimeMillis()}"

            val conn = URL(PHOTO_UPLOAD_URL.replace("{g_tk}", gTk)).openConnection() as HttpURLConnection
            conn.apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Cookie", cookieHeader)
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Referer", "https://upload.qzone.qq.com/")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                connectTimeout = 15000
                readTimeout = 30000
            }

            conn.outputStream.use { os ->
                val writer = OutputStreamWriter(os, "UTF-8")

                // Form fields
                writer.write("--$boundary\r\n")
                writer.write("Content-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\n")
                writer.write("Content-Type: image/png\r\n\r\n")
                writer.flush()

                // File binary
                os.write(file.readBytes())
                os.write("\r\n".toByteArray())

                // Additional form fields (⚠ VERIFY which are required)
                writer.write("--$boundary\r\n")
                writer.write("Content-Disposition: form-data; name=\"album\"\r\n\r\n-3\r\n")
                writer.write("--$boundary--\r\n")
                writer.flush()
            }

            val responseCode = conn.responseCode
            val response = readResponse(conn)
            Log.d("[QzonePublish] Upload response ($responseCode): ${response.take(200)}")

            // Parse upload response
            // Expected format varies; NapCat gets back: {"ret":0,"url":"https://...","name":"...","width":...,"height":...}
            val json = JSONObject(response)
            if (json.optInt("ret", -1) != 0 && json.optString("msg", "").isEmpty()) {
                Log.e("[QzonePublish] Upload returned non-zero: $response")
                return null
            }

            // Build richval entry
            // ⚠ VERIFY exact structure from packet capture
            JSONObject().apply {
                put("name", json.optString("name", file.name))
                put("url", json.optString("url", json.optString("pic_url", "")))
                put("w", json.optInt("width", 0))
                put("h", json.optInt("height", 0))
                put("size", file.length())
                // Some versions need "md5":
                // put("md5", json.optString("md5", ""))
            }
        }.getOrElse { e ->
            Log.e("[QzonePublish] uploadImage error", e)
            null
        }
    }

    /**
     * Delete a published feed by tid.
     * ⚠ VERIFY endpoint and parameter names.
     */
    fun deleteFeed(tid: String): Boolean {
        val cookies = HookEntry.cookieManager
        val gTk = HashUtils.generateGTk(cookies.pSkey)
        val cookieHeader = cookies.buildCookieHeader()

        return runCatching {
            val body = "g_tk=$gTk&format=json&uin=${cookies.uin}&tid=$tid&rt=.761"
            val response = httpPost(
                url = "https://h5.qzone.qq.com/webapp/ifamsqz/feed_delete?g_tk=$gTk",
                body = body,
                cookies = cookieHeader,
                referer = "https://qi.qzone.qq.com/h5v1/feed/index.html"
            )
            val json = JSONObject(response)
            json.optInt("ret", -1) == 0 || json.optString("code") == "A0001"
        }.getOrDefault(false)
    }

    // ─── Helpers ──────────────────────────────────────────────────────────

    private fun httpPost(
        url: String,
        body: String,
        cookies: String,
        referer: String
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Cookie", cookies)
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", referer)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connectTimeout = 10000
            readTimeout = 15000
        }

        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

        return readResponse(conn)
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode >= 400) conn.errorStream else conn.inputStream
        return BufferedReader(InputStreamReader(stream, "UTF-8")).use { it.readText() }
    }

    private fun parsePublishResponse(response: String): PublishResult {
        return runCatching {
            val json = JSONObject(response)
            val ret = json.optInt("ret", json.optInt("code2", -1))

            if (ret == 0 || ret == 1) {
                val data = json.optJSONObject("data") ?: json
                val tid = data.optString("tid",
                    data.optString("hook_key",
                        data.optString("feed_id", "")))
                Log.i("[QzonePublish] ✓ Published tid=$tid")
                PublishResult.Success(tid)
            } else {
                val msg = json.optString("msg",
                    json.optString("message", "ret=$ret"))
                Log.w("[QzonePublish] ✗ Publish failed: $msg (ret=$ret)")
                // p_skey expired detection
                if (ret == -3 || msg.contains("check", true) || msg.contains("login", true)) {
                    PublishResult.CookieExpired(ret, msg)
                } else {
                    PublishResult.Error(ret, msg)
                }
            }
        }.getOrElse {
            // Response may not be JSON (HTML error page, etc.)
            Log.e("[QzonePublish] Cannot parse response: ${response.take(300)}")
            PublishResult.Error(-99, "Invalid response format")
        }
    }
}

/**
 * Result sealed class for publish operations.
 */
sealed class PublishResult {
    data class Success(val tid: String) : PublishResult()
    data class Error(val code: Int, val message: String) : PublishResult()
    /** p_skey likely expired; caller should prompt user to open Qzone then retry */
    data class CookieExpired(val code: Int, val message: String) : PublishResult()
}
