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
 * === Symbols VERIFIED against QQ NT 9.3.95 (static jadx analysis) ===
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener   (listener iface)
 *   ...nativeinterface.IMsgService / api.IMsgService             addKernelListener(...)
 *   ...nativeinterface.Message   getSenderUin / getPeerUin / getElements / getChatType
 *   ...nativeinterface.MsgElement getElementType/getTextElement/getPicElement
 *   ...nativeinterface.TextElement getText()
 *   ...nativeinterface.PicElement getFilePath()/getPicUrl()
 *
 * Service acquisition differs across NT builds; we try several accessors and, if none
 * work, set isInit=false and log guidance to re-locate via jadx — never crash QQ.
 * ⚠ The exact KernelService entry still needs on-device confirmation (search jadx:
 *   "getKernelService", "KernelServiceImpl", class "com.tencent.qqnt.kernel.api.impl.*").
 */
class MsgIntake(app: Application) : BaseFunction(app) {

    override val name = "MsgIntake"

    private var msgService: Any? = null
    private var listenerProxy: Any? = null
    @Volatile private var selfUin: Long = 0L

    companion object {
        private const val CHAT_TYPE_C2C = 1        // 1 = C2C (private) in NT kernel
        // self-reply keywords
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

        // Discover the listener interface + register a dynamic Proxy.
        val listenerClass = runCatching {
            Class.forName("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener", true, cl)
        }.getOrNull() ?: throw RuntimeException("IKernelMsgListener not found - version drift")

        val addMethod = msgService!!.javaClass.methods.firstOrNull {
            it.name == "addKernelListener" && it.parameterCount == 1
        } ?: throw RuntimeException("addKernelListener() not found on MsgService")

        listenerProxy = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass), Handler())
        addMethod.invoke(msgService, listenerProxy)
        MsgIntakeHolder.msgService = msgService

        Log.i("[$name] registered IKernelMsgListener; selfUin=$selfUin intake enabled")
    }

    // ── service acquisition (multi-candidate, obfuscation/版本 tolerant) ──
    private fun acquireMsgService(cl: ClassLoader): Any? {
        // A) QRoute.api(IKernelService or Kernel) — many NT builds expose kernel via QRoute
        runCatching {
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl)
                .getMethod("api", Class::class.java)
            for (svc in listOf(
                "com.tencent.qqnt.kernel.api.IKernelService",
                "com.tencent.qqnt.kernel.api.IKernelMsgService",
                "com.tencent.qqnt.kernel.nativeinterface.IMsgService"
            )) {
                val inst = runCatching { api.invoke(null, Class.forName(svc, true, cl)) }.getOrNull()
                    ?: continue
                if (inst.javaClass.methods.any { it.name == "addKernelListener" }) return inst
                // else it might be a kernel service that returns msgService
                val gs = inst.javaClass.methods.firstOrNull { it.name == "getMsgService" && it.parameterCount == 0 }
                val ms = runCatching { gs?.invoke(inst) }.getOrNull()
                if (ms != null && ms.javaClass.methods.any { it.name == "addKernelListener" }) return ms
            }
        }

        // B) KernelService impl singleton: getMsgService()
        runCatching {
            val kernelImpl = Class.forName("com.tencent.qqnt.kernel.api.impl.KernelService", true, cl)
            val inst = staticInstance(kernelImpl) ?: return@runCatching
            val gs = kernelImpl.methods.firstOrNull { it.name == "getMsgService" && it.parameterCount == 0 }
            val ms = gs?.invoke(inst)
            if (ms != null) return ms
        }

        // C) runtime -> kernel bridge (AppRuntime.getKernel() style)
        runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = mobileQQ.getMethod("getMobileQQ").invoke(null)
            val runtime = inst.javaClass.getMethod("getRuntime").invoke(inst)
            val getKernel = runtime.javaClass.methods.firstOrNull {
                it.name.contains("Kernel", true) && it.parameterCount == 0
            }
            val kernel = getKernel?.invoke(runtime) ?: return@runCatching
            val gs = kernel.javaClass.methods.firstOrNull { it.name == "getMsgService" && it.parameterCount == 0 }
            val ms = gs?.invoke(kernel)
            if (ms != null) return ms
        }

        return null
    }

    private fun staticInstance(c: Class<*>): Any? {
        runCatching { val f = c.getDeclaredField("INSTANCE"); f.isAccessible = true; return f.get(null) }
        runCatching {
            val m = c.methods.firstOrNull { it.name == "getInstance" && it.parameterCount == 0 && java.lang.reflect.Modifier.isStatic(it.modifiers) }
            return m?.invoke(null)
        }
        return null
    }

    private fun resolveSelfUin(cl: ClassLoader): Long {
        return runCatching {
            val mobileQQ = Class.forName("mqq.app.MobileQQ", true, cl)
            val inst = mobileQQ.getMethod("getMobileQQ").invoke(null)
            val runtime = inst.javaClass.getMethod("getRuntime").invoke(inst)
            val m = runtime.javaClass.getMethod("getCurrentAccountUin")
            (m.invoke(runtime) as? String)?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
    }

    // ── listener dispatch ──
    private inner class Handler : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            when {
                method.name == "toString" -> return "MsgIntakeListener"
                method.name == "hashCode" -> return System.identityHashCode(proxy)
                method.name == "equals" -> return proxy === (args?.getOrNull(0))

                // onReceiveMessage(List<Message>) and onReceivePassiveMessage(List<Message>)
                method.name.contains("ReceiveMessage", true) ||
                    method.name.contains("Passive", true) -> {
                    val list = args?.firstOrNull() as? List<*> ?: return null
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

            // friends-only gate
            if (!WallConfig.intakeAllowStranger) {
                if (!isFriend(senderUin)) {
                    Log.d("[$name] ignored non-friend $senderUin (allowStranger=false)")
                    return
                }
            }

            // parse elements -> text + pics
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

            // operator commands inside an existing thread
            if (low in CMD_DONE.map { it.lowercase() }) { markPublishNow(senderUin); return }
            if (low in CMD_CANCEL.map { it.lowercase() }) { cancelLatest(senderUin); return }

            // keyword gate (optional trigger prefix)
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
        // best-effort; conservative false if we can't resolve -> only if stranger blocked
        return runCatching {
            val cl = app.classLoader
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl).getMethod("api", Class::class.java)
            val buddySvc = Class.forName("com.tencent.qqnt.kernel.api.IBuddyService", true, cl)
            val svc = api.invoke(null, buddySvc) ?: return false
            val m = svc.javaClass.methods.firstOrNull { it.name == "getBuddyInfo" || it.name == "isBuddyExist" } ?: return false
            // heuristic presence check
            val r = if (m.parameterCount == 1) m.invoke(svc, uin) else m.invoke(svc)
            r != null && r.toString() != "false" && !r.toString().contains("size=0")
        }.getOrDefault(false)
    }

    // These need sendMsg; provided by CommandChannel if initialized, else no-op.
    private fun replyText(uin: Long, text: String) { CommandChannel.sendPrivate(app, uin, text) }
    private fun markPublishNow(uin: Long) {
        val pending = InboxClient.listPending(app).lastOrNull { it.senderUin == uin.toString() }
        pending?.let { me.yourschool.wall.processor.ManualPublish.trigger(it.id) }
    }
    private fun cancelLatest(uin: Long) {
        InboxClient.listPending(app).lastOrNull { it.senderUin == uin.toString() }
            ?.let { InboxClient.setState(app, it.id, Submission.State.REJECTED) }
    }
}
