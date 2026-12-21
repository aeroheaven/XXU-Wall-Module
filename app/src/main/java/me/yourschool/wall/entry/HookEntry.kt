package me.yourschool.wall.entry

import android.app.Application
import android.content.Context
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.hook.CookieManager
import me.yourschool.wall.poller.PollScheduler
import me.yourschool.wall.processor.SubmissionProcessor
import me.yourschool.wall.source.HttpSource
import me.yourschool.wall.status.StatusStore
import me.yourschool.wall.util.Log

/**
 * Xposed module entry point.
 * Loaded by LSPosed / LSPatch when com.tencent.mobileqq is started.
 *
 * Timing strategy:
 *   We hook Application.onCreate() to ensure QQ internal services are
 *   initialized before we attempt reflection. Hooking too early (at
 *   handleLoadPackage) means MobileQQ.sMobileQQ is still null.
 */
class HookEntry : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PACKAGE = "com.tencent.mobileqq"

        // Global references (initialized once per process)
        @Volatile lateinit var cookieManager: CookieManager
            private set
        @Volatile var statusStore: StatusStore? = null
            private set
        @Volatile var scheduler: PollScheduler? = null
            private set

        @Volatile var isReady: Boolean = false
            private set
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (lpparam.processName.contains(":")) return // skip sub-processes

        Log.i("=== XXU Wall Module loaded into ${lpparam.processName} ===")

        // Hook Application.onCreate to delay our init until QQ services are ready
        try {
            val appClass = lpparam.classLoader.loadClass("com.tencent.mobileqq.startup.app.QQApplication")
            // Fallback: try the base class
            val target = try {
                appClass.getDeclaredMethod("onCreate")
            } catch (_: NoSuchMethodException) {
                // QQ might use a different Application subclass
                lpparam.classLoader.loadClass("android.app.Application")
                    .getDeclaredMethod("onCreate")
            }

            de.robv.android.xposed.XposedHelpers.findAndHookMethod(
                "android.app.Application",
                lpparam.classLoader,
                "onCreate",
                object : de.robv.android.xposed.XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        // Only run once, and only for the main QQ Application
                        if (isReady) return
                        if (param.thisObject !is Application) return
                        val app = param.thisObject as Application
                        // Delay slightly to let QQ's internal init complete
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            initializeModule(app)
                        }, 3000)
                    }
                }
            )
        } catch (e: Exception) {
            Log.e("Failed to hook Application.onCreate, trying direct init", e)
            // Direct initialization attempt (may work if process is warm)
            try {
                val app = de.robv.android.xposed.XposedHelpers.callStaticMethod(
                    lpparam.classLoader.loadClass("mqq.app.MobileQQ"),
                    "getMobileQQ"
                ) as? Application
                if (app != null) {
                    initializeModule(app)
                }
            } catch (_: Exception) {
                Log.e("Cannot obtain Application context - module will not function")
            }
        }
    }

    private fun initializeModule(app: Application) {
        Log.i("[Init] Starting module initialization...")

        runCatching {
            WallConfig.init(app)
            // Load the sensitive-word list if the operator configured a path.
            if (WallConfig.sensitiveWordsPath.isNotBlank()) {
                runCatching {
                    me.yourschool.wall.compliance.ComplianceGate.loadSensitiveWords(
                        java.io.File(WallConfig.sensitiveWordsPath)
                    )
                }.onFailure { Log.w("[Init] sensitive word load failed: ${it.message}") }
            }

            // Initialize cookie manager (depends on TicketManager being ready)
            cookieManager = CookieManager(app)

            if (cookieManager.isInit) {
                val ok = cookieManager.refreshCookies()
                if (ok) {
                    Log.i("[Init] ✓ Cookies obtained: p_skey=${cookieManager.pSkey.take(8)}..., uin=${cookieManager.uin}")
                } else {
                    Log.w("[Init] Cookie refresh failed at init - will retry on first operation")
                }
                isReady = true

                // M5/M6 wiring
                statusStore = StatusStore(app)
                val processor = SubmissionProcessor(app, HttpSource(), statusStore!!)
                scheduler = PollScheduler(app, processor).also { it.start() }
                Log.i("[Init] Module fully online. scheduler running.")
            }
        }.onFailure { e ->
            Log.e("[Init] Module initialization failed", e)
        }
    }
}
