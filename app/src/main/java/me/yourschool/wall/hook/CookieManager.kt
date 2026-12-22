package me.yourschool.wall.hook

import android.app.Application
import me.yourschool.wall.util.Log
import org.json.JSONObject
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Extracts Qzone cookies (p_skey, pt_key) from the running QQ process.
 *
 * === VERIFIED against QQ NT 9.3.95 (static jadx analysis, 2026-12) ===
 *
 * Modern (9.1.55 .. 9.3.x) canonical path is the QRoute service:
 *   com.tencent.mobileqq.pskey.api.IPskeyManager   @Service(needUin=false, process={"all"})
 *     void getPskey(String[] domains, ek2.a callback)     // async
 *     Map<String,String> getPskeySync(String[] domains)   // private sync, reflective-callable
 *     void getUskey(String[] domains, ek2.a callback)
 *   callback interface (obfuscated "ek2.a"):
 *     void onSuccess(HashMap<String,String>)   // domain -> p_skey
 *     void onFail(String)
 *   uin source: mqq.app.AppRuntime.getCurrentAccountUin()
 *
 * Because the callback type name (ek2.a) is obfuscated and shifts per build,
 * we DO NOT hardcode it: we read IPskeyManager.getDeclaredMethod("getPskey")
 * and take parameter[1] as the callback interface, then Proxy-implement it.
 *
 * Legacy path (mqq.manager.TicketManager.getSuperKey) is kept as fallback only;
 * the string still exists in 9.3.95 but its return shape is unconfirmed.
 *
 * NEVER rely on WebView.CookieManager as primary (user may not have opened Qzone);
 * kept as last-resort fallback with an explicit warning log.
 */
class CookieManager(app: Application) : BaseFunction(app) {

    override val name = "CookieManager"

    @Volatile var pSkey: String = ""
        private set
    @Volatile var ptKey: String = ""
        private set
    @Volatile var uin: String = ""
        private set

    // Resolved at init (kept so refresh is cheap)
    private var pskeyService: Any? = null          // IPskeyManager instance
    private var getPskeyMethod: Method? = null     // getPskey(String[], cb)
    private var getPskeySyncMethod: Method? = null // getPskeySync(String[])
    private var callbackInterface: Class<*>? = null

    companion object {
        private const val QZONE_DOMAIN = "qzone.qq.com"
        private const val TIMEOUT_SECONDS = 8L
        private const val IPSKEY_MANAGER = "com.tencent.mobileqq.pskey.api.IPskeyManager"
        private const val QROUTE = "com.tencent.mobileqq.qroute.QRoute"
    }

    override fun init() {
        VersionBridge.detect(app)
        val cl = app.classLoader

        // Do NOT hard-fail if the UIN isn't ready yet: right after QQ starts,
        // AppRuntime.getCurrentAccountUin() can briefly return "". Failing here
        // permanently disables cookie/publish even though the runtime becomes
        // available moments later. Resolve lazily on demand instead.
        uin = resolveUin(cl)
        if (uin.isEmpty()) {
            Log.w("[$name] UIN not ready at init; will retry lazily on refreshCookies()")
        } else {
            Log.i("[$name] uin=$uin")
        }

        resolvePskeyService(cl)   // soft: if it fails we still fall back on-demand
    }

    /** Ensure the current UIN is known; re-resolve if QQ runtime was late. */
    private fun ensureUin(): Boolean {
        if (uin.isNotEmpty()) return true
        uin = resolveUin(app.classLoader)
        if (uin.isNotEmpty()) Log.i("[$name] uin resolved lazly=$uin")
        return uin.isNotEmpty()
    }

    fun refreshCookies(): Boolean {
        if (!isInit) return false
        if (!ensureUin()) {
            Log.w("[$name] refreshCookies skipped: UIN still unavailable (QQ not logged in yet?)")
            return false
        }
        if (resolvePskeyService(app.classLoader) && fetchViaPskeyService()) {
            Log.d("[$name] p_skey via IPskeyManager (QRoute)")
            return true
        }
        if (fetchViaLegacySuperKey()) {
            Log.d("[$name] p_skey via legacy TicketManager.getSuperKey")
            return true
        }
        if (fetchViaSystemCookieLastResort()) {
            Log.w("[$name] p_skey via system WebView cookies (LAST RESORT, may be absent)")
            return true
        }
        Log.e("[$name] all cookie paths failed")
        return false
    }

    fun buildCookieHeader(): String {
        ensureUin()
        val parts = mutableListOf<String>()
        if (pSkey.isNotEmpty()) parts.add("p_skey=$pSkey")
        if (ptKey.isNotEmpty()) parts.add("pt_key=$ptKey")
        parts.add("uin=o$uin")
        parts.add("pt2gguin=o$uin")
        parts.add("s_key=@")
        return parts.joinToString("; ")
    }

    // ─── Service resolution ────────────────────────────────────────────

    /** Deep diagnostic of the p_skey acquisition chain, for the HTTP debug /pskey. */
    fun diagnose(): String {
        val cl = app.classLoader
        val o = JSONObject()
        o.put("uin", uin)
        val mgrCls = runCatching { Class.forName(IPSKEY_MANAGER, true, cl) }.getOrNull()
        o.put("ipskeyClassFound", mgrCls != null)
        o.put("hasGetPskey", mgrCls?.methods?.any { it.name == "getPskey" && it.parameterCount == 2 })
        o.put("hasGetPskeySync", mgrCls?.methods?.any { it.name == "getPskeySync" })

        // Path-by-path acquisition report.
        val paths = JSONObject()
        runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = runCatching { mobileQQ.getMethod("getMobileQQ").invoke(null) }.getOrNull()
            val runtime = inst?.let {
                runCatching { it.javaClass.getMethod("getRuntime").invoke(it) }.getOrNull()
                    ?: runCatching { it.javaClass.getMethod("peekAppRuntime").invoke(it) }.getOrNull()
            }
            paths.put("runtime", runtime?.javaClass?.name ?: "null")
            val m = runtime?.javaClass?.methods?.firstOrNull {
                it.name == "getRuntimeService" && it.parameterCount == 2 && it.parameterTypes[0] == Class::class.java
            }
            paths.put("hasGetRuntimeService", m != null)
            if (m != null && mgrCls != null) {
                val r = runCatching { m.invoke(runtime, mgrCls, "") }
                paths.put("getRuntimeService_ok", r.getOrNull() != null)
                paths.put("getRuntimeService_err", r.exceptionOrNull()?.let { rootCause(it) } ?: JSONObject.NULL)
            }
        }.onFailure { paths.put("runtime_probe_err", rootCause(it)) }
        runCatching {
            val api = Class.forName(QROUTE, true, cl).getMethod("api", Class::class.java)
            val r = runCatching { api.invoke(null, mgrCls) }
            paths.put("qroute_ok", r.getOrNull() != null)
            paths.put("qroute_err", r.exceptionOrNull()?.let { rootCause(it) } ?: JSONObject.NULL)
        }.onFailure { paths.put("qroute_probe_err", rootCause(it)) }
        o.put("paths", paths)

        // Now actually acquire via the multi-path helper and try the async getPskey.
        val svc = mgrCls?.let { acquirePskeyManager(cl, it) }
        o.put("acquiredSvc", svc?.javaClass?.name ?: "null")
        val before = pSkey.length
        val ok = resolvePskeyService(cl) && fetchViaPskeyService()
        o.put("asyncOk", ok)
        o.put("callbackIface", callbackInterface?.name ?: JSONObject.NULL)
        o.put("pSkeyLenBefore", before)
        o.put("pSkeyLenAfter", pSkey.length)
        return o.toString(2)
    }

    private fun rootCause(t: Throwable?): String {
        var cur = t
        var depth = 0
        val sb = StringBuilder()
        while (cur != null && depth < 5) {
            sb.append(cur.javaClass.name).append(": ").append(cur.message)
            cur = cur.cause
            if (cur != null) sb.append("  <-  ")
            depth++
        }
        return sb.toString()
    }

    private fun resolvePskeyService(cl: ClassLoader): Boolean {
        if (pskeyService != null && getPskeyMethod != null) return true
        return runCatching {
            val mgrClass = Class.forName(IPSKEY_MANAGER, true, cl)

            // IPskeyManager extends mqq.app.api.IRuntimeService, so the canonical
            // accessor is AppRuntime.getRuntimeService(...); QRoute.api(...) is the
            // fallback. Try both and keep whichever yields an instance.
            val svc = acquirePskeyManager(cl, mgrClass) ?: return@runCatching false

            // Discover the callback interface dynamically from getPskey(String[], cb)
            val getPskey = mgrClass.methods.firstOrNull { m ->
                m.name == "getPskey" &&
                    m.parameterCount == 2 &&
                    m.parameterTypes[0] == Array<String>::class.java &&
                    m.parameterTypes[1].isInterface
            } ?: return@runCatching false

            getPskeySyncMethod = mgrClass.methods.firstOrNull {
                it.name == "getPskeySync" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Array<String>::class.java
            }
            getPskeySyncMethod?.isAccessible = true

            callbackInterface = getPskey.parameterTypes[1]
            getPskeyMethod = getPskey
            pskeyService = svc
            Log.i("[$name] IPskeyManager resolved (${svc.javaClass.name}), callback=${callbackInterface?.name}")
            true
        }.getOrElse {
            Log.w("[$name] IPskeyManager unavailable: ${it.message}")
            false
        }
    }

    /** Try every known way to obtain the live IPskeyManager instance. */
    private fun acquirePskeyManager(cl: ClassLoader, mgrClass: Class<*>): Any? {
        // 1) AppRuntime.getRuntimeService(IPskeyManager, "" | "all")
        runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = runCatching { mobileQQ.getMethod("getMobileQQ").invoke(null) }.getOrNull()
                ?: runCatching {
                    mobileQQ.getDeclaredField("sMobileQQ").apply { isAccessible = true }.get(null)
                }.getOrNull()
            val runtime = inst?.let {
                runCatching { it.javaClass.getMethod("getRuntime").invoke(it) }.getOrNull()
                    ?: runCatching { it.javaClass.getMethod("peekAppRuntime").invoke(it) }.getOrNull()
            }
            if (runtime != null) {
                val m = runtime.javaClass.methods.firstOrNull {
                    it.name == "getRuntimeService" && it.parameterCount == 2 &&
                        it.parameterTypes[0] == Class::class.java
                }
                if (m != null) for (proc in arrayOf("", "all")) {
                    val r = runCatching { m.invoke(runtime, mgrClass, proc) }.getOrNull()
                    if (r != null) return r
                }
            }
        }
        // 2) QRoute.api(IPskeyManager)
        runCatching {
            val qroute = Class.forName(QROUTE, true, cl)
            val apiMethod = qroute.methods.firstOrNull {
                it.name == "api" && it.parameterCount == 1 && it.parameterTypes[0] == Class::class.java
            }
            val r = apiMethod?.invoke(null, mgrClass)
            if (r != null) return r
        }
        return null
    }

    private fun fetchViaPskeyService(): Boolean {
        val svc = pskeyService ?: return false
        val cbClass = callbackInterface ?: return false

        // Prefer the private-but-simple sync getter if present.
        getPskeySyncMethod?.let { sync ->
            runCatching {
                @Suppress("UNCHECKED_CAST")
                val map = sync.invoke(svc, arrayOf(QZONE_DOMAIN)) as? Map<String, String>
                val ps = map?.get(QZONE_DOMAIN).orEmpty()
                if (ps.isNotEmpty()) { pSkey = ps; return true }
            }
        }

        // Async: implement callback via Proxy + CountDownLatch.
        return runCatching {
            val method = getPskeyMethod ?: return@runCatching false
            val latch = CountDownLatch(1)
            var ok = false

            val handler = InvocationHandler { _: Any, m: Method, args: Array<Any?>? ->
                when {
                    m.returnType == Void.TYPE && args != null && args.size == 1 && args[0] is Map<*, *> -> {
                        // onSuccess(HashMap<String,String>)
                        @Suppress("UNCHECKED_CAST")
                        val map = args[0] as Map<String, String>
                        val ps = map[QZONE_DOMAIN].orEmpty()
                        if (ps.isNotEmpty()) { pSkey = ps; ok = true }
                        latch.countDown()
                    }
                    m.name == "onFail" || (args?.getOrNull(0) is String && m.parameterCount == 1 && m.returnType == Void.TYPE) -> {
                        Log.w("[$name] getPskey onFail: ${args?.get(0)}")
                        latch.countDown()
                    }
                    m.name == "toString" -> return@InvocationHandler "PskeyCb"
                    m.name == "hashCode" -> return@InvocationHandler 0
                    m.name == "equals" -> return@InvocationHandler false
                }
                null
            }
            val proxy = Proxy.newProxyInstance(cbClass.classLoader, arrayOf(cbClass), handler)
            method.invoke(svc, arrayOf(QZONE_DOMAIN), proxy)
            latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            ok
        }.getOrElse {
            Log.d("[$name] pskey service async failed: ${it.message}")
            false
        }
    }

    private fun fetchViaLegacySuperKey(): Boolean {
        return runCatching {
            val cl = app.classLoader
            val tmClass = Class.forName("mqq.manager.TicketManager", true, cl)
            val instance = staticTicketInstance(tmClass) ?: return@runCatching false
            val m = tmClass.methods.firstOrNull {
                it.name == "getSuperKey" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
            } ?: return@runCatching false
            val res = m.invoke(instance, QZONE_DOMAIN) ?: return@runCatching false
            // SuperKey object: try pskey-ish fields/methods across versions
            pSkey = extractString(res, "getPskey", "pskey", "p_skey", "sptKey2").orEmpty()
            ptKey = extractString(res, "getPtKey", "sptKey", "pt_key").orEmpty()
            pSkey.isNotEmpty()
        }.getOrElse {
            Log.d("[$name] legacy getSuperKey unavailable: ${it.message}")
            false
        }
    }

    private fun staticTicketInstance(tmClass: Class<*>): Any? {
        // TicketManager singleton via MobileQQ manager locator (shape varies; best-effort)
        return runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, tmClass.classLoader)
            val inst = mobileQQ.getMethod("getMobileQQ").invoke(null)
            val mgr = inst.javaClass.getMethod("getMqqManager").invoke(inst)
            val getter = mgr.javaClass.methods.firstOrNull {
                it.name.equals("getTicketManager", true) && it.parameterCount == 0
            }
            getter?.invoke(mgr)
        }.getOrNull()
    }

    private fun fetchViaSystemCookieLastResort(): Boolean {
        return runCatching {
            val raw = android.webkit.CookieManager.getInstance()
                .getCookie("https://qzone.qq.com") ?: return@runCatching false
            val map = raw.split(";").associate { p ->
                val kv = p.trim().split("=", limit = 2)
                if (kv.size == 2) kv[0] to kv[1] else kv[0] to ""
            }
            pSkey = map["p_skey"] ?: ""
            ptKey = map["pt_key"] ?: ""
            pSkey.isNotEmpty()
        }.getOrDefault(false)
    }

    // ─── helpers ───────────────────────────────────────────────────────

    private fun resolveUin(cl: ClassLoader): String {
        // VERIFIED: mqq.app.AppRuntime.getCurrentAccountUin()
        runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = mobileQQ.getMethod("getMobileQQ").invoke(null)
            val runtime = inst.javaClass.getMethod("getRuntime").invoke(inst)
            val m = runtime.javaClass.getMethod("getCurrentAccountUin")
            (m.invoke(runtime) as? String)?.let { if (it.isNotEmpty()) return it }
        }
        // Fallbacks used by older builds
        runCatching {
            val runtimeClass = Class.forName("mqq.app.AppRuntime", true, cl)
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = mobileQQ.getMethod("getMobileQQ").invoke(null)
            val runtime = inst.javaClass.getMethod("getRuntime").invoke(inst)
            val m = runtimeClass.getMethod("getCurrentUin")
            (m.invoke(runtime)?.toString() ?: "").also { if (it.isNotEmpty()) return it }
        }
        return ""
    }

    private fun extractString(obj: Any, vararg names: String): String? {
        val c = obj.javaClass
        for (n in names) {
            runCatching {
                val m = c.getMethod(n)
                val v = m.invoke(obj)
                if (v is String && v.isNotEmpty()) return v
                if (v is ByteArray) { val s = String(v); if (s.isNotEmpty()) return s }
            }
            runCatching {
                val f = c.getDeclaredField(n); f.isAccessible = true
                val v = f.get(obj)
                if (v is String && v.isNotEmpty()) return v
            }
        }
        return null
    }

    init { startInit() }
}
