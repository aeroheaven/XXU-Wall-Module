package me.yourschool.wall.hook

import android.app.Application
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission
import me.yourschool.wall.util.Log
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger

/**
 * Receives QQ PRIVATE messages (someone DMs the wall account) and enqueues them as
 * submissions — the in-app replacement for an external HTTP source.
 *
 * === Symbols VERIFIED against QQ NT 9.3.95 (jadx of classes.dex/classes3.dex) ===
 *   com.tencent.qqnt.kernel.api.IKernelService            getMsgService()
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService  addMsgListener(IKernelMsgListener)
 *   com.tencent.qqnt.kernel.nativeinterface.IKernelMsgListener
 *       onRecvMsg(ArrayList<MsgRecord>)   // the real incoming-message callback
 *   com.tencent.qqnt.kernel.nativeinterface.MsgRecord
 *       getChatType():int  getSenderUin():long  getSenderUid():String
 *       getPeerUid():String  getElements():ArrayList<MsgElement>  getMsgId():long
 *   com.tencent.qqnt.kernel.nativeinterface.MsgElement
 *       getElementType():int  getTextElement():TextElement  getPicElement():PicElement
 *   com.tencent.qqnt.kernel.nativeinterface.TextElement
 *       getContent():String          // <-- the text (there is NO getText())
 *   com.tencent.qqnt.kernel.nativeinterface.PicElement
 *       getSourcePath():String  getOriginImageUrl():String  getThumbPath():HashMap<Int,String>
 *
 * Acquisition: MobileQQ.getRuntime()/peekAppRuntime()
 *   .getRuntimeService(IKernelService.class, "").getMsgService()
 *
 * Live diagnostics are recorded in [IntakeDiag] and recent MsgRecords are kept in a
 * small ring buffer ([captured]) so the HTTP debug server can deep-dump their shape.
 */
class MsgIntake(app: Application) : BaseFunction(app) {

    override val name = "MsgIntake"

    private var msgService: Any? = null
    private var listenerProxy: Any? = null
    @Volatile private var selfUin: Long = 0L
    @Volatile private var registeredAtMs: Long = 0L

    /** Ring buffer of recent message records (raw object + parsed summary) for /raw. */
    private val captured = ConcurrentLinkedDeque<Captured>()
    private val capMax = 25

    companion object {
        private const val CHAT_TYPE_C2C = 1        // 1 = C2C (private) in NT kernel
        private const val HISTORY_SKEW_MS = 60_000L // ignore messages older than (listener start - this)
        private val CMD_DONE = setOf("发布", "发", "publish", "go")
        private val CMD_CANCEL = setOf("取消", "cancel", "重写")
    }

    data class Captured(
        val method: String,
        val chatType: Int,
        val senderUin: Long,
        val senderUid: String,
        val peerUid: String,
        val text: String,
        val pics: List<String>,
        val drop: String,
        val enqueued: Boolean,
        val atMs: Long,
        val raw: Any?
    )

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
        MsgIntakeHolder.intake = this
        registeredAtMs = System.currentTimeMillis()
        IntakeDiag.registered = true
        IntakeDiag.lastDrop = ""

        Log.i("[$name] registered ${addMethod.name}; selfUin=$selfUin intake enabled")
        pushDiag()
    }

    // ── service acquisition (verified 9.3.95 call-sites) ──
    private fun acquireMsgService(cl: ClassLoader): Any? {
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
        runCatching {
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl)
                .getMethod("api", Class::class.java)
            val kernelCls = Class.forName("com.tencent.qqnt.kernel.api.IKernelService", true, cl)
            val kernel = api.invoke(null, kernelCls) ?: return@runCatching
            val ms = callGetMsgService(kernel)
            if (ms != null) return ms
        }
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

    // ── listener dispatch ──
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
                    val nm = method.name
                    if (nm.contains("Recall", true) || nm.contains("Delete", true) || nm.contains("Revoke", true)) {
                        handleRecallDelete(args)
                        pushDiag()
                        return null
                    }
                    val list = args?.firstOrNull { it is List<*> } as? List<*>
                        ?: run { pushDiag(); return null }
                    // Only treat as messages if it is onRecvMsg, or the list elements
                    // actually look like MsgRecord (have getElements()). This avoids
                    // mis-parsing onInputStatusPush / onMsgBoxChanged etc.
                    val first = list.firstOrNull()
                    val looksLikeMsg = nm == "onRecvMsg" ||
                        (first != null && first.javaClass.methods.any {
                            it.name == "getElements" && it.parameterCount == 0
                        })
                    if (!looksLikeMsg) { pushDiag(); return null }
                    IntakeDiag.recvCallbacks.incrementAndGet()
                    IntakeDiag.lastListSize = list.size
                    for (m in list) parseAndEnqueue(m, nm)
                    pushDiag()
                }
            }
            return null
        }
    }

    /** Recall / delete: drop matching submissions so deleted content isn't kept. */
    private fun handleRecallDelete(args: Array<Any?>?) {
        val ids = ArrayList<Long>()
        args?.forEach { a ->
            if (a is List<*>) for (e in a) when (e) {
                is Long -> ids.add(e)
                is Number -> ids.add(e.toLong())
                null -> {}
                else -> runCatching {
                    (e.javaClass.getMethod("getMsgId").invoke(e) as? Long)?.let { ids.add(it) }
                }
            }
        }
        if (ids.isEmpty()) return
        val removed = InboxClient.removeByMsgIds(app, ids)
        if (removed > 0) IntakeDiag.lastDrop = "撤回/删除 msgId=$ids → 撤稿 $removed 条"
    }

    private fun parseAndEnqueue(msgObj: Any?, method: String) {
        if (msgObj == null || !WallConfig.intakeEnabled) return
        var drop = ""
        var enq = false
        var text = ""
        var pics = emptyList<String>()
        var chatType = -1
        var senderUin = 0L
        var senderUid = ""
        var peerUid = ""
        runCatching {
            val mc = msgObj.javaClass
            fun get(name: String): Any? = runCatching { mc.getMethod(name).invoke(msgObj) }.getOrNull()

            chatType = asInt(get("getChatType")) ?: -1
            IntakeDiag.lastChatType = chatType
            senderUin = asLong(get("getSenderUin")) ?: 0L
            senderUid = get("getSenderUid") as? String ?: ""
            peerUid = get("getPeerUid") as? String ?: ""
            IntakeDiag.lastSender = senderUin.toString()

            val msgId = asLong(get("getMsgId")) ?: 0L
            val rawTime = asLong(get("getMsgTime")) ?: 0L
            // NT kernel msgTime is in seconds; normalize to ms (tolerate ms too).
            val msgMs = if (rawTime > 1_000_000_000_000L) rawTime else rawTime * 1000L

            if (chatType != CHAT_TYPE_C2C) { drop = "非私聊 chatType=$chatType"; return@runCatching }
            if (selfUin != 0L && senderUin == selfUin) { drop = "自己发的(self=$selfUin)"; return@runCatching }

            // Ignore history replayed during startup sync: only accept messages that
            // were sent at/after the listener registered (minus a small skew). This is
            // why old / already-deleted messages used to flood the inbox.
            if (registeredAtMs > 0 && msgMs > 0 && msgMs < registeredAtMs - HISTORY_SKEW_MS) {
                drop = "历史消息(早于监听，跳过)"; return@runCatching
            }
            // Dedup by NT msgId so a message replayed twice isn't enqueued twice.
            if (msgId != 0L && InboxClient.hasMsgId(app, msgId)) {
                drop = "重复 msgId=$msgId"; return@runCatching
            }

            if (!WallConfig.intakeAllowStranger && !isFriend(senderUin, senderUid)) {
                drop = "非好友且未开允许陌生人 sender=$senderUin"; return@runCatching
            }

            val elements = get("getElements") as? List<*>
                ?: run { drop = "getElements 不是 List"; return@runCatching }
            val sb = StringBuilder()
            val pl = ArrayList<String>()
            for (el in elements) {
                if (el == null) continue
                elemText(el)?.let { sb.append(it) }
                elemPic(el)?.let { pl.add(it) }
            }
            text = sb.toString().trim()
            pics = pl

            val low = text.lowercase()
            if (low in CMD_DONE.map { it.lowercase() }) { markPublishNow(senderUin); drop = "命令:立即发布"; return@runCatching }
            if (low in CMD_CANCEL.map { it.lowercase() }) { cancelLatest(senderUin); drop = "命令:取消"; return@runCatching }

            if (WallConfig.intakeKeyword.isNotBlank() &&
                !text.startsWith(WallConfig.intakeKeyword, ignoreCase = true) && pics.isEmpty()) {
                drop = "缺少关键词前缀『${WallConfig.intakeKeyword}』"; return@runCatching
            }
            if (text.isEmpty() && pics.isEmpty()) { drop = "空内容且无图"; return@runCatching }

            val content = text.removePrefix(WallConfig.intakeKeyword).trim()
            val sub = Submission(
                id = "${senderUin}_${System.currentTimeMillis()}",
                category = WallConfig.intakeDefaultCategory,
                content = content,
                imagePaths = pics,
                senderUin = senderUin.toString(),
                senderName = senderUid.ifBlank { senderUin.toString() },
                submittedAtMs = System.currentTimeMillis(),
                msgId = msgId
            )
            if (InboxClient.enqueue(app, sub)) {
                enq = true
                IntakeDiag.enqueued.incrementAndGet()
                replyText(senderUin, "已收到投稿（${sub.category}），我们会尽快处理。")
            } else drop = "InboxClient.enqueue 失败"
        }.onFailure { drop = "解析异常 ${it.javaClass.simpleName}: ${it.message}" }

        IntakeDiag.lastDrop = drop
        captured.addFirst(Captured(method, chatType, senderUin, senderUid, peerUid, text, pics, drop, enq, System.currentTimeMillis(), msgObj))
        while (captured.size > capMax) captured.pollLast()
    }

    // ── element extraction (VERIFIED getters) ──
    private fun elemText(el: Any): String? {
        val te = runCatching { el.javaClass.getMethod("getTextElement").invoke(el) }.getOrNull() ?: return null
        val c = te.javaClass
        for (n in arrayOf("getContent", "getText")) {
            val v = runCatching { c.getMethod(n).invoke(te) as? String }.getOrNull()
            if (!v.isNullOrEmpty()) return v
        }
        return null
    }

    private fun elemPic(el: Any): String? {
        val pe = runCatching { el.javaClass.getMethod("getPicElement").invoke(el) }.getOrNull() ?: return null
        val c = pe.javaClass
        for (n in arrayOf("getSourcePath", "getFilePath")) {
            val v = runCatching { c.getMethod(n).invoke(pe) as? String }.getOrNull()
            if (!v.isNullOrBlank()) return v
        }
        runCatching {
            val m = c.getMethod("getThumbPath").invoke(pe) as? Map<*, *>
            (m?.values?.firstOrNull { it is String && (it as String).isNotBlank() } as? String)?.let { return it }
        }
        val u = runCatching { c.getMethod("getOriginImageUrl").invoke(pe) as? String }.getOrNull()
        if (!u.isNullOrBlank()) return "URL:$u"
        return null
    }

    // ── type-agnostic coercion ──
    private fun asLong(v: Any?): Long? = when (v) {
        is Long -> v; is Int -> v.toLong(); is Number -> v.toLong()
        is String -> v.toLongOrNull(); else -> null
    }
    private fun asInt(v: Any?): Int? = when (v) {
        is Int -> v; is Long -> v.toInt(); is Number -> v.toInt()
        is String -> v.toIntOrNull(); else -> null
    }

    /** OPTIMISTIC: only block when a stranger is CONFIRMED; unknown shape -> allow. */
    private fun isFriend(uin: Long, uid: String?): Boolean {
        return runCatching {
            val cl = app.classLoader
            val api = Class.forName("com.tencent.mobileqq.qroute.QRoute", true, cl)
                .getMethod("api", Class::class.java)
            val buddyCls = Class.forName("com.tencent.qqnt.kernel.api.IBuddyService", true, cl)
            val svc = api.invoke(null, buddyCls) ?: return true
            val m = svc.javaClass.methods.firstOrNull {
                it.name == "isBuddyExist" && it.parameterCount == 1 && it.parameterTypes[0] == List::class.java
            } ?: return true
            val probe = uid?.let { listOf(it) } ?: return true
            when (val r = m.invoke(svc, probe)) {
                is Boolean -> r
                is List<*> -> r.firstOrNull() as? Boolean ?: true
                else -> true
            }
        }.getOrDefault(true)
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

    /** Snapshot of recent captures for the debug endpoint. */
    fun recentCaptured(): List<Captured> = captured.toList()

    private var lastDiagPush = 0L
    private fun pushDiag() {
        val now = System.currentTimeMillis()
        if (now - lastDiagPush < 400) return
        lastDiagPush = now
        runCatching { InboxClient.pushDiag(app, IntakeDiag.summary()) }
    }

    init { startInit() }
}

/** Live intake diagnostics (QQ process), surfaced via InboxProvider + HTTP debug. */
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
    val recvCallbacks = AtomicInteger(0)
    val enqueued = AtomicInteger(0)

    fun summary(): String = buildString {
        appendLine("监听注册: " + if (registered) "✓" else "✗")
        if (serviceClass.isNotEmpty()) appendLine("MsgService: $serviceClass")
        appendLine("selfUin: $selfUin")
        appendLine("收到回调: ${callbacks.get()} 次（其中 onRecvMsg ${recvCallbacks.get()}）/ 入队: ${enqueued.get()} 条")
        if (lastMethod.isNotEmpty()) appendLine("最后回调: $lastMethod (list=$lastListSize, chatType=$lastChatType, sender=$lastSender)")
        if (lastDrop.isNotEmpty()) appendLine("最后丢弃原因: $lastDrop")
    }
}
