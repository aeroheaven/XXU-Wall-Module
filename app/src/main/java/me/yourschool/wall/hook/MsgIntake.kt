package me.yourschool.wall.hook

import android.app.Application
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission
import me.yourschool.wall.util.Log
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Receives QQ PRIVATE messages (someone DMs the wall account) and enqueues them as
 * submissions — the in-app replacement for an external HTTP source.
 *
 * === Symbols VERIFIED against QQ NT 9.3.95 (jadx + dex string analysis) ===
 *   com.tencent.qqnt.kernel.api.IKernelService             getMsgService()
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService   addMsgListener(IKernelMsgListener)
 *                                                            removeMsgListener(...)
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener
 *   com.tencent.qqnt.kernel.nativeinterface.Message        getSenderUin/getPeerUin/getElements/getChatType
 *   com.tencent.qqnt.kernel.nativeinterface.MsgElement      getElementType/getTextElement/getPicElement
 *
 * Service acquisition (verified call-sites in 9.3.95):
 *   MobileQQ.sMobileQQ / getMobileQQ() → .getRuntimeService(IKernelService.class, "") → .getMsgService()
 *
 * The listener callback names are NOT hard-coded: we enumerate IKernelMsgListener's
 * methods at runtime and dispatch ANY callback that carries a List of Message-like
 * objects. This survives obfuscation and version drift.
 */
class MsgIntake(app: Application) : BaseFunction(app) {

    override val name = "MsgIntake"

    private var msgService: Any? = null
    private var listenerProxy: Any? = null
    @Volatile private var selfUin: Long = 0L

    companion object {
        private const val CHAT_TYPE_C2C = 1        // 1 = C2C (private) in NT kernel
        private val CMD_DONE = setOf("发布", "发", "publish", "go")
        private val CMD_CANCEL = setOf("取消", "cancel", "重写")
    }

    override fun init() {
        if (!WallConfig.intakeEnabled) {
            throw RuntimeException("投稿接收已在设置中关闭 (intake_enabled=false)")
        }
        val cl = app.classLoader
        selfUin = resolveSelfUin(cl)

        msgService = acquireMsgService(cl)
            ?: throw RuntimeException("IMsgService unavailable - confirm KernelService entry on device (jadx)")

        val listenerClass = runCatching {
            Class.forName("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener", true, cl)
        }.getOrNull() ?: throw RuntimeException("IKernelMsgListener not found - version drift")

        // Runtime introspection: dump the listener surface so we can log odd builds.
        val surface = listenerClass.methods.joinToString(", ") { m ->
            m.name + "(" + m.parameterTypes.joinToString(",") { it.simpleName } + ")"
        }
        Log.i("[$name] IKernelMsgListener surface: $surface")

        // Listen method: NT 9.3.95 uses addMsgListener; some builds addKernelMsgListener.
        val addMethod = msgService!!.javaClass.methods.firstOrNull {
            (it.name == "addMsgListener" || it.name == "addKernelMsgListener") && it.parameterCount == 1
        } ?: throw RuntimeException("addMsgListener() not found on MsgService")

        listenerProxy = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass), Handler())
        addMethod.invoke(msgService, listenerProxy)
        MsgIntakeHolder.msgService = msgService

        Log.i("[$name] registered ${addMethod.name}; selfUin=$selfUin intake enabled")
    }

    // ── service acquisition (verified 9.3.95 call-sites) ──
    private fun acquireMsgService(cl: ClassLoader): Any? {
        // A) MobileQQ → AppRuntime.getRuntimeService(IKernelService.class, "") → getMsgService()
        runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = runCatching { mobileQQ.getMethod("getMobileQQ").invoke(null) }
                .getOrNull() ?: runCatching {
                    val f = mobileQQ.getDeclaredField("sMobileQQ").apply { isAccessible = true }
                    f.get(null)
                }.getOrNull() ?: return@runCatching

            val runtime = runCatching { inst.javaClass.getMethod("getRuntime").invoke(inst) }
                .recoverCatching { inst.javaClass.getMethod("peekAppRuntime").invoke(inst) }
                .getOrNull() ?: return@runCatching

            val kernel = invokeGetRuntimeService(runtime, cl) ?: return@runCatching
            val ms = callGetMsgService(kernel)
            if (ms != null) return ms
        }

        // B) QRoute.api(IKernelService) → getMsgService()
        runCatching {
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl)
                .getMethod("api", Class::class.java)
            val kernelCls = Class.forName("com.tencent.qqnt.kernel.api.IKernelService", true, cl)
            val kernel = api.invoke(null, kernelCls) ?: return@runCatching
            val ms = callGetMsgService(kernel)
            if (ms != null) return ms
        }

        // C) global kernel singleton fallback (older builds): QRoute.api(IMsgService-like)
        runCatching {
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl)
                .getMethod("api", Class::class.java)
            for (candidate in listOf(
                "com.tencent.qqnt.kernel.api.IKernelService",
                "com.tencent.qqnt.kernel.api.impl.KernelServiceImpl"
            )) {
                val c = runCatching { Class.forName(candidate, true, cl) }.getOrNull() ?: continue
                val inst = runCatching { api.invoke(null, c) }.getOrNull() ?: continue
                val ms = callGetMsgService(inst)
                if (ms != null) return ms
            }
        }

        return null
    }

    /** runtime.getRuntimeService(IKernelService.class, "") / "all" */
    private fun invokeGetRuntimeService(runtime: Any, cl: ClassLoader): Any? {
        val kernelCls = runCatching {
            Class.forName("com.tencent.qqnt.kernel.api.IKernelService", true, cl)
        }.getOrNull() ?: return null

        val m = runtime.javaClass.methods.firstOrNull {
            it.name == "getRuntimeService" && it.parameterCount == 2 &&
                it.parameterTypes[0].isAssignableFrom(kernelCls)
        } ?: runCatching {
            runtime.javaClass.getMethod("getRuntimeService", Class::class.java, String::class.java)
        }.getOrNull() ?: return null

        for (process in arrayOf("", "all")) {
            val r = runCatching { m.invoke(runtime, kernelCls, process) }.getOrNull()
            if (r != null) return r
        }
        return null
    }

    private fun callGetMsgService(kernel: Any): Any? {
        val gs = kernel.javaClass.methods.firstOrNull {
            (it.name == "getMsgService" || it.name == "getKernelMsgService") && it.parameterCount == 0
        } ?: return null
        val ms = runCatching { gs.invoke(kernel) }.getOrNull() ?: return null
        if (ms.javaClass.methods.any { it.name == "addMsgListener" || it.name == "addKernelMsgListener" }) return ms
        return null
    }

    private fun resolveSelfUin(cl: ClassLoader): Long {
        return runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = runCatching { mobileQQ.getMethod("getMobileQQ").invoke(null) }.getOrNull() ?: return@runCatching 0L
            val runtime = runCatching { inst.javaClass.getMethod("getRuntime").invoke(inst) }
                .recoverCatching { inst.javaClass.getMethod("peekAppRuntime").invoke(inst) }.getOrNull() ?: return@runCatching 0L
            val m = runtime.javaClass.getMethod("getCurrentAccountUin")
            (m.invoke(runtime) as? String)?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
    }

    // ── listener dispatch (name-agnostic) ──
    private inner class Handler : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            when {
                method.name == "toString" -> return "MsgIntakeListener"
                method.name == "hashCode" -> return System.identityHashCode(proxy)
                method.name == "equals" -> return proxy === (args?.getOrNull(0))
                else -> {
                    val list = args?.firstOrNull { it is List<*> } as? List<*> ?: return null
                    for (m in list) parseAndEnqueue(m)
                }
            }
            return null
        }
    }

    private fun parseAndEnqueue(msgObj: Any?) {
        if (msgObj == null || !WallConfig.intakeEnabled) return
        runCatching {
            val mc = msgObj.javaClass
            fun get(name: String): Any? = runCatching {
                mc.getMethod(name).invoke(msgObj)
            }.getOrNull()

            val chatType = (get("getChatType") as? Int) ?: 0
            if (chatType != CHAT_TYPE_C2C) return  // private only

            val senderUin = (get("getSenderUin") as? Long) ?: 0L
            if (selfUin != 0L && senderUin == selfUin) return  // ignore our own sends

            if (!WallConfig.intakeAllowStranger) {
                if (!isFriend(senderUin)) {
                    Log.d("[$name] ignored non-friend $senderUin (allowStranger=false)")
                    return
                }
            }

            val elements = get("getElements") as? List<*> ?: return
            val sb = StringBuilder()
            val pics = ArrayList<String>()
            for (el in elements) {
                if (el == null) continue
                val ec = el.javaClass
                val text = runCatching {
                    val te = ec.getMethod("getTextElement").invoke(el)
                    te?.javaClass?.getMethod("getText")?.invoke(te) as? String
                }.getOrNull()
                if (!text.isNullOrBlank()) sb.append(text)

                runCatching {
                    val pe = ec.getMethod("getPicElement").invoke(el)
                    if (pe != null) {
                        val path = pe.javaClass.getMethod("getFilePath").invoke(pe) as? String
                        if (!path.isNullOrBlank()) pics.add(path)
                    }
                }
            }

            val content = sb.toString().trim()
            val low = content.lowercase()

            if (low in CMD_DONE.map { it.lowercase() }) { markPublishNow(senderUin); return }
            if (low in CMD_CANCEL.map { it.lowercase() }) { cancelLatest(senderUin); return }

            if (WallConfig.intakeKeyword.isNotBlank() &&
                !content.startsWith(WallConfig.intakeKeyword, ignoreCase = true) &&
                pics.isEmpty()) return

            if (content.isEmpty() && pics.isEmpty()) return

            val id = "${senderUin}_${System.currentTimeMillis()}"
            val sub = Submission(
                id = id,
                category = WallConfig.intakeDefaultCategory,
                content = content.removePrefix(WallConfig.intakeKeyword).trim(),
                imagePaths = pics,
                senderUin = senderUin.toString(),
                senderName = (get("getSenderName") as? String) ?: senderUin.toString(),
                submittedAtMs = System.currentTimeMillis()
            )
            if (InboxClient.enqueue(app, sub)) {
                replyText(senderUin, "已收到投稿（${sub.category}），我们会尽快处理。")
            }
        }.onFailure { Log.w("[$name] parse failed: ${it.javaClass.simpleName} ${it.message}") }
    }

    private fun isFriend(uin: Long): Boolean {
        return runCatching {
            val cl = app.classLoader
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl).getMethod("api", Class::class.java)
            val buddySvc = Class.forName("com.tencent.qqnt.kernel.api.IBuddyService", true, cl)
            val svc = api.invoke(null, buddySvc) ?: return false
            val m = svc.javaClass.methods.firstOrNull { it.name == "getBuddyInfo" || it.name == "isBuddyExist" } ?: return false
            val r = if (m.parameterCount == 1) m.invoke(svc, uin) else m.invoke(svc)
            r != null && r.toString() != "false" && !r.toString().contains("size=0")
        }.getOrDefault(false)
    }

    private fun replyText(uin: Long, text: String) { CommandChannel.sendPrivate(app, uin, text) }
    private fun markPublishNow(uin: Long) {
        val pending = InboxClient.listPending(app).lastOrNull { it.senderUin == uin.toString() }
        pending?.let { me.yourschool.wall.processor.ManualPublish.trigger(it.id) }
    }
    private fun cancelLatest(uin: Long) {
        InboxClient.listPending(app).lastOrNull { it.senderUin == uin.toString() }
            ?.let { InboxClient.setState(app, it.id, Submission.State.REJECTED) }
    }

    init { startInit() }
}
