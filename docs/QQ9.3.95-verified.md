# Verified against QQ NT 9.3.95 (static jadx analysis)

Source APK: `QQ_9.3.95.apk` — 43 dex (`classes.dex`..`classes43.dex`), universal,
native `lib/x86_64`. Analysis method: dex string-pool existence grep + targeted
jadx `--single-dex` decompile (full multi-dex decompile OOMs on a 43-dex NTQQ).

## Cookie / p_skey path (M1) — CONFIRMED

Real service (QRoute), package `com.tencent.mobileqq.pskey.api.IPskeyManager`:

```java
@com.tencent.mobileqq.qroute.annotation.Service(needUin = false, process = {"all"})
public interface IPskeyManager
        extends mqq.app.api.IRuntimeService, mqq.manager.TicketManager$IPskeyManager {

    void getPskey(String[] domains, ek2.a callback);          // async
    void getUskey(String[] domains, ek2.a callback);
    void replacePskey(String[] domains, ek2.a callback);
    void clearLocalPskey(String[] domains);
    void registerPskeyListener(ek2.b listener);               // ek2.b: void onPskeyChanged()
    // + private Map<String,pskey.a> getPskeySync(String[] domains)
}
```

Callback `ek2.a` (obfuscated, name SHIFTS per build — discover dynamically):

```java
public interface ek2.a {
    void onSuccess(java.util.HashMap<String,String> result);  // domain -> value
    void onFail(String msg);
}
```

pskey bean `com.tencent.mobileqq.pskey.a`:
- `.b()` -> **p_skey string** (for type==0 / pskey)
- `.c()` -> uskey/sign string
- `.a()` -> validity int (0 = invalid)

UIN: `mqq.app.AppRuntime.getCurrentAccountUin()` (older builds: `getCurrentUin()`).
QRoute entry: `com.tencent.mobileqq.qroute.QRoute.api(Class)`.

`mqq.manager.TicketManager` still present; `getSuperKey` string still present
(classes5/8) but the modern, reliable path is the QRoute IPskeyManager above.

**Module now uses**: QRoute.api(IPskeyManager) -> getPskey(String[]{"qzone.qq.com"},
dynamicProxy(ek2.a)) -> onSuccess map -> p_skey. The callback interface is resolved at
runtime from `getPskey`'s 2nd parameter type, so it survives the `ek2.a` rename.

## M3 Qzone reflection — PARTIAL

- `com.qzone.reborn.*` publish machinery EXISTS and is heavily obfuscated
  (`a`/`b`/`c` inner classes). Real types seen:
  `com/qzone/reborn/albumx/common/viewmodel/CommonPublishQueueViewModel`,
  `com/qzone/reborn/albumx/qzonex/smartpick/publish/QZSmartPickPublishBridge`,
  `com/qzone/reborn/event/QzoneFeedPublishEvent`.
- Method names `publishFeeds` (classes20), `sendFeeds` (classes30), `publishFeed`
  (classes11) exist, but the exact owning ViewModel + param order still requires
  targeted decompile of classes20/30 — NOT confirmed yet.
- Consequence: `QzonePublishReflection` candidate FQNs are **wrong** for 9.3.95.
  The **CGI path (`QzonePublish.kt`) is the realistic primary for image posts**;
  reflection kept as best-effort with graceful degradation.

## Highway image upload (M3 fallback) — NAME NOT FOUND

`NTV2RichMediaReq`, `SendMessageToMsgService`, `0x11C4` string markers were **absent**.
`RichMedia`/`msgService`/`PicUp` exist but the exact 9.3.95 kernel req types differ.
=> `HighwayImageUploader` remains a documented stub; not relied upon.

## CGI publish (M2) — NOT verifiable statically

`h5.qzone.qq.com/webapp/.../feed_publish` is a server endpoint; fields must be
confirmed by an HTTPS packet capture from a real login (out of scope for offline
analysis). `hash33`/g_tk algorithm is correct (matches public references).

## Kernel message listener (private-chat 投稿 intake) — CONFIRMED (corrected)

The first implementation used the WRONG names (`kernel/api/IMsgService`,
`addKernelListener`) which do not exist in 9.3.95 — that produced the
`IMsgService unavailable` toast on device. Correct chain (dex string scan +
jadx of classes3/classes4):

```
MobileQQ.sMobileQQ (or .getMobileQQ()).peekAppRuntime()/getRuntime()
  .getRuntimeService(com.tencent.qqnt.kernel.api.IKernelService.class, "")   // or "all"
  .getMsgService()                       -> com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService
  .addMsgListener(IKernelMsgListener)    -> void      // 9.3.95
  .addKernelMsgListener(IKernelMsgListener) -> long   // also present (returns listener id)
  .removeMsgListener(IKernelMsgListener)
```

Seen live at `com.tencent.mobileqq.notification.modularize.QzoneNTPushCenter`
and `com.tencent.qqnt.chats.utils.b` (ChatsInitHelper). The obfuscated
`IKernelMsgListener` callback method names are NOT hard-coded by the module:
it dumps the interface method surface into logcat (`XXUWall: IKernelMsgListener
surface: ...`) and dispatches any callback whose argument is a `List<Message>`.

## Action items for next real-device pass

1. Packet-capture one image post from mobile browser Qzone to lock CGI field names.
2. jadx classes20/30 to pin the publish ViewModel FQN + `publishFeeds` signature.
3. Confirm `getPskeySync` returns domain->p_skey map directly (lets us skip Proxy).
4. Device logcat check of the dumped `IKernelMsgListener surface:` line to see the
   real callback names in the running build.
