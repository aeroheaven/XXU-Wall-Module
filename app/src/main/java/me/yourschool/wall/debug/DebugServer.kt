package me.yourschool.wall.debug

import android.app.Application
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.entry.HookEntry
import me.yourschool.wall.hook.IntakeDiag
import me.yourschool.wall.hook.MsgIntakeHolder
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission
import me.yourschool.wall.qzone.PublishResult
import me.yourschool.wall.qzone.QzonePublish
import me.yourschool.wall.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * HTTP debug server running INSIDE the injected QQ process. Binds 0.0.0.0:<WallConfig.debugPort>
 * so it is reachable both on-device (127.0.0.1) and over the LAN (device IP) for remote
 * debugging. Turn debug_enabled off when not needed — it is exposed on the local network.
 *
 * Endpoints (all GET):
 *   /                 help
 *   /status           JSON overview of module/cookie/intake
 *   /diag             IntakeDiag summary (plain text)
 *   /raw              recent captured MsgRecords (parsed summary)
 *   /msg?i=0          deep reflection dump of captured[i].raw (all getters)
 *   /elements?i=0     dump each MsgElement of captured[i] (text/pic extraction)
 *   /cookie           cookie state (uin, p_skey/pt_key lengths)
 *   /cookie/refresh   force refreshCookies(), report result
 *   /inbox            list submissions (JSON)
 *   /publish?text=..  publish a plain-text Qzone test post
 *   /publish?id=<sid> publish a stored submission (text + local images)
 *
 * This is a DEVELOPMENT aid; disable via debug_enabled=false in Settings.
 */
object DebugServer {

    @Volatile private var started = false
    private lateinit var appRef: Application

    fun start(app: Application) {
        if (started || !WallConfig.debugEnabled) return
        started = true
        appRef = app
        val port = WallConfig.debugPort
        Thread({
            runCatching {
                // Bind wildcard so it is reachable via the device LAN IP (e.g.
                // http://192.168.0.250:port) for remote debugging. NOTE: this exposes
                // the debug endpoint on the local network — turn debug_enabled off when done.
                val addr = InetAddress.getByName("0.0.0.0")
                ServerSocket(port, 16, addr).use { server ->
                    Log.i("[DebugServer] listening on 0.0.0.0:$port (LAN + loopback)")
                    while (!server.isClosed) {
                        val sock = runCatching { server.accept() }.getOrNull() ?: continue
                        Thread { handle(sock) }.also { it.isDaemon = true }.start()
                    }
                }
            }.onFailure { Log.w("[DebugServer] failed to start on $port: ${it.message}") }
        }, "xxu-debug").also { it.isDaemon = true }.start()
    }

    private fun handle(sock: Socket) {
        runCatching {
            sock.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val reqLine = reader.readLine() ?: return
                // drain headers
                while (true) { val l = reader.readLine() ?: break; if (l.isEmpty()) break }
                val parts = reqLine.split(" ")
                val target = parts.getOrNull(1) ?: "/"
                val path = target.substringBefore("?")
                val query = parseQuery(target.substringAfter("?", ""))
                val (body, ctype) = route(path, query)
                writeResponse(s.getOutputStream(), 200, body, ctype)
            }
        }.onFailure { Log.d("[DebugServer] handle error: ${it.message}") }
    }

    private fun route(path: String, q: Map<String, String>): Pair<String, String> = when (path) {
        "/" -> help() to "text/plain; charset=utf-8"
        "/status" -> status() to "application/json; charset=utf-8"
        "/diag" -> (if (::appRef.isInitialized) IntakeDiag.summary() else "intake not loaded in this process") to "text/plain; charset=utf-8"
        "/raw" -> raw() to "application/json; charset=utf-8"
        "/msg" -> msg(q["i"]?.toIntOrNull() ?: 0) to "application/json; charset=utf-8"
        "/elements" -> elements(q["i"]?.toIntOrNull() ?: 0) to "application/json; charset=utf-8"
        "/cookie" -> cookie() to "application/json; charset=utf-8"
        "/cookie/refresh" -> cookieRefresh() to "application/json; charset=utf-8"
        "/pskey" -> cookieDiagnose() to "application/json; charset=utf-8"
        "/inbox" -> inbox() to "application/json; charset=utf-8"
        "/publish" -> publish(q) to "application/json; charset=utf-8"
        else -> """{"error":"unknown path","path":"$path"}""" to "application/json; charset=utf-8"
    }

    private fun help(): String = buildString {
        appendLine("XXU Wall debug (loopback only). Endpoints:")
        appendLine("  /status /diag /raw /msg?i=0 /elements?i=0")
        appendLine("  /cookie /cookie/refresh /inbox")
        appendLine("  /publish?text=hello   /publish?id=<submissionId>")
    }

    private fun status(): String = JSONObject().apply {
        put("version", BuildInfo.versionName)
        put("isReady", HookEntry.isReady)
        put("cookieInit", runCatching { HookEntry.cookieManager.isInit }.getOrDefault(false))
        put("cookieUin", runCatching { HookEntry.cookieManager.uin }.getOrDefault(""))
        put("pSkeyLen", runCatching { HookEntry.cookieManager.pSkey.length }.getOrDefault(0))
        put("ptKeyLen", runCatching { HookEntry.cookieManager.ptKey.length }.getOrDefault(0))
        put("intakeInit", MsgIntakeHolder.intake?.isInit == true)
        put("intakeRegistered", IntakeDiag.registered)
        put("callbacks", IntakeDiag.callbacks.get())
        put("recvCallbacks", IntakeDiag.recvCallbacks.get())
        put("enqueued", IntakeDiag.enqueued.get())
        put("selfUin", IntakeDiag.selfUin)
        put("lastMethod", IntakeDiag.lastMethod)
        put("lastDrop", IntakeDiag.lastDrop)
        put("config", JSONObject().apply {
            put("intakeEnabled", WallConfig.intakeEnabled)
            put("intakeAllowStranger", WallConfig.intakeAllowStranger)
            put("intakeKeyword", WallConfig.intakeKeyword)
            put("autoPublish", WallConfig.autoPublish)
        })
    }.toString()

    private fun raw(): String {
        val arr = JSONArray()
        MsgIntakeHolder.intake?.recentCaptured()?.forEach { c ->
            arr.put(JSONObject().apply {
                put("method", c.method)
                put("chatType", c.chatType)
                put("senderUin", c.senderUin.toString())
                put("senderUid", c.senderUid)
                put("peerUid", c.peerUid)
                put("text", c.text)
                put("pics", JSONArray(c.pics))
                put("drop", c.drop)
                put("enqueued", c.enqueued)
                put("atMs", c.atMs)
            })
        }
        return arr.toString(2)
    }

    private fun msg(i: Int): String {
        val c = MsgIntakeHolder.intake?.recentCaptured()?.getOrNull(i)
            ?: return """{"error":"no captured record at index $i"}"""
        val obj = c.raw ?: return """{"error":"raw object released"}"""
        val dump = JSONObject()
        for (m in obj.javaClass.methods.sortedBy { it.name }) {
            if (m.parameterCount != 0) continue
            if (!m.name.startsWith("get") && !m.name.startsWith("is")) continue
            val v = runCatching { m.invoke(obj) }.getOrNull() ?: continue
            dump.put(m.name, brief(v))
        }
        return JSONObject().apply {
            put("class", obj.javaClass.name)
            put("summary", JSONObject().apply {
                put("method", c.method); put("chatType", c.chatType)
                put("senderUin", c.senderUin.toString()); put("drop", c.drop)
            })
            put("getters", dump)
        }.toString(2)
    }

    private fun elements(i: Int): String {
        val c = MsgIntakeHolder.intake?.recentCaptured()?.getOrNull(i)
            ?: return """{"error":"no captured record at index $i"}"""
        val obj = c.raw ?: return """{"error":"raw object released"}"""
        val list = runCatching { obj.javaClass.getMethod("getElements").invoke(obj) as? List<*> }
            .getOrNull() ?: return """{"error":"getElements() unavailable"}"""
        val arr = JSONArray()
        list.forEach { el ->
            if (el == null) return@forEach
            val e = JSONObject()
            e.put("class", el.javaClass.simpleName)
            e.put("elementType", runCatching { el.javaClass.getMethod("getElementType").invoke(el) }.getOrNull())
            // text
            val te = runCatching { el.javaClass.getMethod("getTextElement").invoke(el) }.getOrNull()
            if (te != null) {
                e.put("textElement", te.javaClass.simpleName)
                e.put("getContent", runCatching { te.javaClass.getMethod("getContent").invoke(te) as? String }.getOrNull())
            }
            // pic
            val pe = runCatching { el.javaClass.getMethod("getPicElement").invoke(el) }.getOrNull()
            if (pe != null) {
                e.put("picElement", pe.javaClass.simpleName)
                e.put("getSourcePath", runCatching { pe.javaClass.getMethod("getSourcePath").invoke(pe) as? String }.getOrNull())
                e.put("getOriginImageUrl", runCatching { pe.javaClass.getMethod("getOriginImageUrl").invoke(pe) as? String }.getOrNull())
                e.put("getThumbPath", runCatching { pe.javaClass.getMethod("getThumbPath").invoke(pe)?.toString() }.getOrNull())
            }
            arr.put(e)
        }
        return JSONObject().apply { put("count", list.size); put("elements", arr) }.toString(2)
    }

    private fun cookie(): String = JSONObject().apply {
        put("init", runCatching { HookEntry.cookieManager.isInit }.getOrDefault(false))
        put("uin", runCatching { HookEntry.cookieManager.uin }.getOrDefault(""))
        put("pSkeyLen", runCatching { HookEntry.cookieManager.pSkey.length }.getOrDefault(0))
        put("ptKeyLen", runCatching { HookEntry.cookieManager.ptKey.length }.getOrDefault(0))
        put("header", runCatching { HookEntry.cookieManager.buildCookieHeader() }.getOrDefault(""))
    }.toString(2)

    private fun cookieRefresh(): String {
        val ok = runCatching { HookEntry.cookieManager.refreshCookies() }.getOrDefault(false)
        return JSONObject().apply {
            put("refreshed", ok)
            put("uin", runCatching { HookEntry.cookieManager.uin }.getOrDefault(""))
            put("pSkeyLen", runCatching { HookEntry.cookieManager.pSkey.length }.getOrDefault(0))
            put("ptKeyLen", runCatching { HookEntry.cookieManager.ptKey.length }.getOrDefault(0))
        }.toString()
    }

    private fun cookieDiagnose(): String = runCatching {
        HookEntry.cookieManager.diagnose()
    }.getOrElse { """{"error":"${it.javaClass.simpleName}: ${it.message}"}""" }

    private fun inbox(): String {
        val arr = JSONArray()
        runCatching { InboxClient.listAll(appRef) }.getOrDefault(emptyList()).forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("category", s.category); put("content", s.content)
                put("senderUin", s.senderUin); put("senderName", s.senderName)
                put("serial", s.serial); put("state", s.state.name)
                put("images", JSONArray(s.imagePaths))
                put("submittedAtMs", s.submittedAtMs)
            })
        }
        return arr.toString(2)
    }

    private fun publish(q: Map<String, String>): String {
        val pub = runCatching { QzonePublish(appRef) }.getOrNull()
            ?: return """{"error":"QzonePublish init failed"}"""
        if (!pub.isInit) return """{"error":"QzonePublish not initialized (isInit=false)"}"""

        val text = q["text"]
        val sid = q["id"]
        val result = if (!text.isNullOrBlank()) {
            pub.publishText(text, WallConfig.ugcRight)
        } else if (!sid.isNullOrBlank()) {
            val sub = runCatching { InboxClient.listAll(appRef).firstOrNull { it.id == sid } }.getOrNull()
                ?: return """{"error":"submission not found: $sid"}"""
            val local = sub.imagePaths.filterNot { it.startsWith("URL:") }
            pub.publishWithImages(sub.content, local, WallConfig.ugcRight)
        } else {
            return """{"error":"need ?text=... or ?id=<submissionId>"}"""
        }
        return when (result) {
            is PublishResult.Success -> JSONObject().apply {
                put("ok", true); put("tid", result.tid)
            }.toString()
            is PublishResult.Error -> JSONObject().apply {
                put("ok", false); put("code", result.code); put("message", result.message)
            }.toString()
            is PublishResult.CookieExpired -> JSONObject().apply {
                put("ok", false); put("code", result.code)
                put("message", "CookieExpired: ${result.message}")
            }.toString()
            else -> """{"ok":false,"message":"unknown result"}"""
        }
    }

    // ── helpers ──
    private fun brief(v: Any): String = when (v) {
        is String -> if (v.length > 160) v.substring(0, 160) + "…" else v
        is Number, is Boolean -> v.toString()
        is List<*> -> "List(size=${v.size})"
        is Map<*, *> -> "Map(size=${v.size})"
        else -> v.javaClass.simpleName
    }

    private fun parseQuery(s: String): Map<String, String> {
        if (s.isBlank()) return emptyMap()
        return s.split("&").mapNotNull {
            val kv = it.split("=", limit = 2)
            if (kv.size == 2) URLDecoder.decode(kv[0], "UTF-8") to URLDecoder.decode(kv[1], "UTF-8")
            else if (kv.size == 1) URLDecoder.decode(kv[0], "UTF-8") to ""
            else null
        }.toMap()
    }

    private fun writeResponse(out: OutputStream, code: Int, body: String, ctype: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\n" +
            "Content-Type: $ctype\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }
}
