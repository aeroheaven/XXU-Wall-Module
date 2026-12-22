package me.yourschool.wall.hook

import android.app.Application
import me.yourschool.wall.util.Log

/**
 * Sends a plain-text C2C message back to a submitter, using the NT kernel IMsgService
 * (same service MsgIntake registered on). Fully reflective and failure-tolerant:
 * if the build's Message/Elem shape differs, it logs and no-ops instead of crashing.
 *
 * VERIFIED surface (9.3.95): IMsgService.sendMsg(String peerUid, Message msg, cb).
 * ⚠ Message/MsgElement/TextElement constructors + peerUid type confirm on device.
 */
object CommandChannel {

    private const val TAG = "CommandChannel"

    fun sendPrivate(app: Application, peerUin: Long, text: String) {
        if (peerUin <= 0L || text.isBlank()) return
        runCatching {
            val svc = MsgIntakeHolder.msgService ?: run {
                Log.d("[$TAG] msgService not ready; skip reply")
                return
            }
            val cl = app.classLoader
            val ni = "com.tencent.qqnt.kernel.nativeinterface."

            // Build: TextElement -> MsgElement(elementType=1, textElement) -> Message(elements, chatType=1)
            val textCls = Class.forName(ni + "TextElement", true, cl)
            val textEl = textCls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            runCatching { textCls.getMethod("setText", String::class.java).invoke(textEl, text) }

            val elCls = Class.forName(ni + "MsgElement", true, cl)
            val el = elCls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            runCatching { elCls.getMethod("setElementType", Int::class.javaPrimitiveType).invoke(el, 1) }
            runCatching { elCls.getMethod("setTextElement", textCls).invoke(el, textEl) }

            val msgCls = Class.forName(ni + "Message", true, cl)
            val msg = msgCls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            runCatching { msgCls.getMethod("setChatType", Int::class.javaPrimitiveType).invoke(msg, 1) }
            runCatching { msgCls.getMethod("setElements", List::class.java).invoke(msg, listOf(el)) }

            val sendMsg = svc.javaClass.methods.firstOrNull {
                it.name == "sendMsg" && it.parameterCount == 3
            } ?: run { Log.w("[$TAG] sendMsg(peerUid,msg,cb) not found"); return }

            // peerUid is usually the UIN string; some builds use a numeric uid.
            val peer = peerUin.toString()
            sendMsg.invoke(svc, peer, msg, null)
            Log.i("[$TAG] replied to $peerUin: $text")
        }.onFailure { Log.w("[$TAG] send failed (non-fatal): ${it.javaClass.simpleName} ${it.message}") }
    }
}

/** Holds the MsgService instance so other components (CommandChannel) can reuse it. */
object MsgIntakeHolder {
    @Volatile var msgService: Any? = null
    @Volatile var intake: MsgIntake? = null
}
