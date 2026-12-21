package me.yourschool.wall.hook

import android.app.Application
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission
import me.yourschool.wall.util.Log
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

/**
 * Receives QQ PRIVATE messages (someone DMs the wall account) and enqueues them as
 * submissions — the in-app replacement for an external HTTP source.
 *
 * === Symbols VERIFIED against QQ NT 9.3.95 (jadx + dex string analysis) ===
 *   com.tencent.qqnt.kernel.api.IKernelService             getMsgService()
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService   addMsgListener(IKernelMsgListener)
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener
 *       -> onRecvMsg(ArrayList<Message>)   // real incoming-message callback (9.3.95)
 *       -> onContactUnreadCntUpdate / onNtMsgSyncStart / onNtMsgSyncEnd / onMsgBoxChanged / onLineDev
 *   Message: getChatType():int  getSenderUin():long  getSenderUid():String  getElements():List
 *
 * Service acquisition (verified call-sites in 9.3.95):
 *   MobileQQ.getRuntime()/peekAppRuntime()
 *     .getRuntimeService(IKernelService.class, "")  .getMsgService()
 *
 * Callback dispatch is name-agnostic: ANY listener method whose argument is a List
 * of message-like objects is processed, so it survives obfuscation/version drift.
 * Every step is recorded in [IntakeDiag] and surfaced in the Inbox UI header so a
 * silent "no reaction" is self-explanatory.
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
            IntakeDiag.lastDrop = "intake_enabled=false（设置里已关闭）"
            throw RuntimeException("投稿接收已在设置中关闭 (intake_enabled=false)")
        }
        val cl = app.classLoader
        selfUin = resolveSelfUin(cl)
        IntakeDiag.selfUin = selfUin

        msgService = acquireMsgService(cl)
            ?: run {
                IntakeDiag.lastDrop = "拿不到 IKernelMsgService（getMsgService 链失败）"
                throw RuntimeException("IMsgService unavailable - confirm KernelService entry on device (jadx)")
            }
        IntakeDiag.serviceClass = msgService!!.javaClass.name

        val listenerClass = runCatching {
            Class.forName("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener", true, cl)
        }.getOrNull() ?: run {
            IntakeDiag.lastDrop = "IKernelMsgListener 类找不到（版本漂移）"
            throw RuntimeException("IKernelMsgListener not found - version drift")
        }

        val surface = listenerClass.methods.joinToString(", ") { m ->
            m.name + "(" + m.parameterTypes.joinToString(",") { it.simpleName } + ")"
        }
        Log.i("[$name] IKernelMsgListener surface: $surface")
        IntakeDiag.surface = surface

        val addMethod = msgService!!.javaClass.methods.firstOrNull {
            (it.name == "addMsgListener" || it.name == "addKernelMsgListener") && it.parameterCount == 1
        } ?: run {
            IntakeDiag.lastDrop = "MsgService 上没有 addMsgListener/addKernelMsgListener"
            throw RuntimeException("addMsgListener() not found on MsgService")
        }

        listenerProxy = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass), Handler())
        addMethod.invoke(msgService, listenerProxy)
        MsgIntakeHolder.msgService = msgService
        IntakeDiag.registered = true
        IntakeDiag.lastDrop = ""

        Log.i("[$name] registered ${addMethod.name}; selfUin=$selfUin intake enabled")
        pushDiag()
    }

    private var lastDiagPush = 0L
    private fun pushDiag() {
        val now = System.currentTimeMillis()
        if (now - lastDiagPush < 400) return  // throttle IPC
        lastDiagPush = now
        runCatching { InboxClient.pushDiag(app, IntakeDiag.summary()) }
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

        // C) global kernel singleton fallback (older builds)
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
                    IntakeDiag.callbacks.incrementAndGet()
                    IntakeDiag.lastMethod = method.name
                    IntakeDiag.lastAt = System.currentTimeMillis()
                    val list = args?.firstOrNull { it is List<*> } as? List<*>
                        ?: run { pushDiag(); return null }
                    IntakeDiag.lastListSize = list.size
                    for (m in list) parseAndEnqueue(m)
                    pushDiag()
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

            val chatType = asInt(get("getChatType")) ?: 0
            IntakeDiag.lastChatType = chatType
            if (chatType != CHAT_TYPE_C2C) {
                IntakeDiag.lastDrop = "非私聊 chatType=$chatType（只收 C2C=1）"
                return
            }

            val senderUin = asLong(get("getSenderUin")) ?: 0L
            IntakeDiag.lastSender = senderUin.toString()
            if (selfUin != 0L && senderUin == selfUin) {
                IntakeDiag.lastDrop = "是自己发的（self=$selfUin），忽略"
                return
            }

            if (!WallConfig.intakeAllowStranger) {
                if (isFriend(senderUin, get("getSenderUid") as? String).not()) {
                    IntakeDiag.lastDrop = "非好友且未开『允许陌生人』 sender=$senderUin"
                    Log.d("[$name] ignored non-friend $senderUin (allowStranger=false)")
                    return
                }
            }

            val elements = get("getElements") as? List<*> ?: run {
                IntakeDiag.lastDrop = "getElements() 不是 List（字段形状变了）"
                return
            }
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
                pics.isEmpty()) {
                IntakeDiag.lastDrop = "缺少关键词前缀『${WallConfig.intakeKeyword}』"
                return
            }

            if (content.isEmpty() && pics.isEmpty()) {
                IntakeDiag.lastDrop = "空内容且无图"
                return
            }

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
                IntakeDiag.enqueued.incrementAndGet()
                IntakeDiag.lastDrop = ""
                replyText(senderUin, "已收到投稿（${sub.category}），我们会尽快处理。")
            } else {
                IntakeDiag.lastDrop = "InboxClient.enqueue 失败（provider 不通？）"
            }
        }.onFailure {
            IntakeDiag.lastDrop = "解析异常 ${it.javaClass.simpleName}: ${it.message}"
            Log.w("[$name] parse failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    // ── type-agnostic coercion (getSenderUin may be long/int/String across builds) ──
    private fun asLong(v: Any?): Long? = when (v) {
        is Long -> v
        is Int -> v.toLong()
        is Number -> v.toLong()
        is String -> v.toLongOrNull()
        else -> null
    }
    private fun asInt(v: Any?): Int? = when (v) {
        is Int -> v
        is Long -> v.toInt()
        is Number -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }

    /**
     * OPTIMISTIC friend check: only return false when we are CERTAIN it is a stranger.
     * If the buddy API shape can't be resolved on this build we ALLOW the message —
     * silently dropping every submission (the old behaviour) is far worse than letting
     * a stranger through when the gate is off.
     */
    private fun isFriend(uin: Long, uid: String?): Boolean {
        return runCatching {
            val cl = app.classLoader
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl)
                .getMethod("api", Class::class.java)
            val buddyCls = Class.forName("com.tencent.qqnt.kernel.api.IBuddyService", true, cl)
            val svc = api.invoke(null, buddyCls) ?: return true
            // isBuddyExist(List<String> uids) is the NT-kernel shape; needs the uid string.
            val m = svc.javaClass.methods.firstOrNull {
                it.name == "isBuddyExist" && it.parameterCount == 1 && it.parameterTypes[0] == List::class.java
            } ?: return true // unknown shape -> optimistic allow
            val probe = uid?.let { listOf(it) } ?: return true
            val r = m.invoke(svc, probe)
            when (r) {
                is Boolean -> r
                is List<*> -> r.firstOrNull() as? Boolean ?: true
                null -> true
                else -> true
            }
        }.getOrDefault(true) // any failure -> optimistic allow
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

/**
 * Live intake diagnostics, written from the QQ process and read by the Inbox UI
 * (same-process when opened from QQ; otherwise shows last-known values). This turns
 * a silent "没反应" into a concrete reason on screen.
 */
object IntakeDiag {
    @Volatile var registered: Boolean = false
    @Volatile var serviceClass: String = ""
    @Volatile var surface: String = ""
    @Volatile var selfUin: Long = 0L
    @Volatile var lastMethod: String = ""
    @Volatile var lastChatType: Int = -1
    @Volatile var lastSender: String = ""
    @Volatile var lastListSize: Int = -1
    @Volatile var lastAt: Long = 0L
    @Volatile var lastDrop: String = ""
    val callbacks = AtomicInteger(0)
    val enqueued = AtomicInteger(0)

    fun summary(): String = buildString {
        appendLine("监听注册: " + if (registered) "✓" else "✗")
        if (serviceClass.isNotEmpty()) appendLine("MsgService: $serviceClass")
        appendLine("selfUin: $selfUin")
        appendLine("收到回调: ${callbacks.get()} 次 / 入队: ${enqueued.get()} 条")
        if (lastMethod.isNotEmpty()) appendLine("最后回调: $lastMethod (list=$lastListSize, chatType=$lastChatType, sender=$lastSender)")
        if (lastDrop.isNotEmpty()) appendLine("最后丢弃原因: $lastDrop")
    }
}
