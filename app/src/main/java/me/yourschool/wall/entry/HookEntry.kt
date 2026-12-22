package me.yourschool.wall.entry

import android.app.Application
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.hook.CookieManager
import me.yourschool.wall.hook.MsgIntake
import me.yourschool.wall.inbox.Inbox
import me.yourschool.wall.poller.PollScheduler
import me.yourschool.wall.processor.SubmissionProcessor
import me.yourschool.wall.status.StatusStore
import me.yourschool.wall.util.Log

/**
 * Xposed module entry point, loaded into com.tencent.mobileqq by LSPosed/LSPatch.
 *
 * Runtime order (all inside the QQ process, graceful-degrade on each step):
 *   1. WallConfig   ← read settings from module-hosted ContentProvider
 *   2. Inbox        ← local submission queue (QQ-process owned + mirrored via provider)
 *   3. CookieManager← p_skey via QRoute IPskeyManager
 *   4. MsgIntake    ← receive QQ private-chat 投稿, enqueue into Inbox
 *   5. Scheduler    ← drains Inbox → Qzone publish (auto or manual)
 */
class HookEntry : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PACKAGE = "com.tencent.mobileqq"

        @Volatile lateinit var cookieManager: CookieManager
            private set
        @Volatile var msgIntake: MsgIntake? = null
            private set
        @Volatile var statusStore: StatusStore? = null
            private set
        @Volatile var processor: SubmissionProcessor? = null
            private set
        @Volatile var scheduler: PollScheduler? = null
            private set

        @Volatile var isReady: Boolean = false
            private set
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (lpparam.processName.contains(":")) return // main process only

        Log.i("=== XXU Wall Module loaded into ${lpparam.processName} ===")

        try {
            de.robv.android.xposed.XposedHelpers.findAndHookMethod(
                "android.app.Application",
                lpparam.classLoader,
                "onCreate",
                object : de.robv.android.xposed.XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (isReady) return
                        val app = param.thisObject as? Application ?: return
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            initializeModule(app)
                        }, 3000)
                    }
                }
            )
        } catch (e: Exception) {
            Log.e("Failed to hook Application.onCreate, trying direct init", e)
            runCatching {
                val app = de.robv.android.xposed.XposedHelpers.callStaticMethod(
                    lpparam.classLoader.loadClass("mqq.app.MobileQQ"), "getMobileQQ"
                ) as? Application
                app?.let { initializeModule(it) }
            }.onFailure { Log.e("Cannot obtain Application context - module inactive", it) }
        }
    }

    private fun initializeModule(app: Application) {
        Log.i("[Init] Starting module initialization...")
        runCatching {
            WallConfig.init(app)
            Inbox.init(app)

            if (WallConfig.sensitiveWordsPath.isNotBlank()) {
                runCatching {
                    me.yourschool.wall.compliance.ComplianceGate.loadSensitiveWords(
                        java.io.File(WallConfig.sensitiveWordsPath)
                    )
                }.onFailure { Log.w("[Init] sensitive word load failed: ${it.message}") }
            }

            // Cookie (needed to publish) — failure here is not fatal for intake.
            cookieManager = CookieManager(app)

            // Private-chat intake (the 投稿 entry). Independent of cookie success.
            if (WallConfig.intakeEnabled) {
                msgIntake = runCatching { MsgIntake(app) }
                    .onFailure { Log.w("[Init] MsgIntake unavailable: ${it.message}") }
                    .getOrNull()
            }

            statusStore = StatusStore(app)
            val proc = SubmissionProcessor(app, statusStore!!)
            processor = proc

            // Loopback HTTP debug endpoint (dev aid; gated by debug_enabled).
            runCatching { me.yourschool.wall.debug.DebugServer.start(app) }
                .onFailure { Log.w("[Init] debug server start failed: ${it.message}") }

            isReady = cookieManager.isInit
            if (cookieManager.isInit) {
                cookieManager.refreshCookies()
                scheduler = PollScheduler(app, proc).also { it.start() }
                Log.i("[Init] ✓ Module online. intake=${msgIntake?.isInit == true} cookie=ok scheduler=running")
            } else {
                Log.w("[Init] Module partially online (cookie pending). Intake active: ${msgIntake?.isInit == true}")
            }
        }.onFailure { e ->
            Log.e("[Init] Module initialization failed", e)
        }
    }
}
