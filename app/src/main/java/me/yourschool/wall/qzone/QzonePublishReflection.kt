package me.yourschool.wall.qzone

import android.app.Application
import me.yourschool.wall.hook.BaseFunction
import me.yourschool.wall.util.Log

/**
 * M3 primary path: Reflect com.qzone.reborn.* ViewModel to let the
 * QQ client itself upload images and publish the feed.
 *
 * Rationale:
 *   - The Web CGI path (QzonePublish.kt) may be blocked by g_code / risk
 *     control on some accounts. Letting the native client perform the upload
 *     uses already-authenticated internal channels (highway / sso).
 *   - Borrowed pattern from XAutoDaily QZIntimateSpaceManager: locate the
 *     ViewModel, reflect its publish method, adjust parameter order per version.
 *
 * ⚠ All class/method names below MUST be verified on target device with jadx:
 *   - Search: "PublishFeedViewModel", "publishFeeds", "FeedPublishTask"
 *   - Package prefix candidates:
 *       com.qzone.reborn.feeds.publish
 *       com.qzone.reborn.feeds.model
 *       com.tencent.qzone.publish
 *   - Confirm on NTQQ 9.1.25 → 9.2.x, capture param signature order.
 *
 * On failure the whole init throws → isInit=false → caller falls back to CGI path.
 */
class QzonePublishReflection(app: Application) : BaseFunction(app) {

    override val name = "QzonePublishReflection"

    // Reflected handle
    private var publishViewModelClass: Class<*>? = null
    private var publishViewModelInstance: Any? = null

    init { startInit() }

    override fun init() {
        val classLoader = app.classLoader

        // Step 1: Locate the publish ViewModel class
        // ⚠ VERIFY via jadx: search for "publishFeeds" method inside com.qzone.reborn
        val candidateClasses = listOf(
            "com.qzone.reborn.feeds.publish.PublishFeedViewModel",
            "com.qzone.reborn.feeds.model.PublishFeedViewModel",
            "com.qzone.reborn.publish.PublishViewModel",
            "com.tencent.qzone.feeds.PublishFeedViewModel",
        )

        publishViewModelClass = candidateClasses.firstNotNullOfOrNull { name ->
            runCatching { Class.forName(name, true, classLoader) }.getOrNull()
        } ?: throw RuntimeException("Cannot find publish ViewModel class - verify with jadx")

        Log.i("[$name] Found class: ${publishViewModelClass?.name}")

        // Step 2: Obtain a live instance.
        // ViewModels are typically scoped to a Fragment/Activity, so getting one
        // requires walking the active activity graph. Two strategies:
        //
        //   a) If the class has a static singleton → use it directly.
        //   b) Otherwise, capture it when a Qzone feed screen is created,
        //      OR construct via reflection (some ViewModels have no-arg ctors
        //      after Qzone's DI refactor).
        //
        // ⚠ On first release, this path is OPTIONAL; if instance cannot be
        //   obtained at init time, throw → fall back to CGI (QzonePublish.kt).

        publishViewModelInstance = acquireViewModelInstance()
            ?: throw RuntimeException(
                "Publish ViewModel instance not available; " +
                "open Qzone once to warm up, then restart module. Falling back to CGI."
            )

        Log.i("[$name] Instance acquired successfully")
    }

    /**
     * Attempt to publish with images using the native client.
     *
     * Expected reflected signature (⚠ VERIFY per version):
     *   publishFeeds(String text, List<ImageInfo> images, int privacy,
     *                String atUins, Callback callback)
     *
     * ImageInfo is likely:
     *   com.qzone.reborn.feeds.model.FeedImageInfo(String localPath, ...)
     *
     * @return tid on success, null on failure / reflection unavailable.
     */
    fun publishWithImagesNative(
        content: String,
        imagePaths: List<String>,
        ugcRight: Int = 1
    ): String? {
        if (!isInit) return null

        val vm = publishViewModelInstance ?: return null
        val classLoader = app.classLoader

        return runCatching {
            // Build the ImageInfo list
            val imageInfoClass = findClass(classLoader, listOf(
                "com.qzone.reborn.feeds.model.FeedImageInfo",
                "com.qzone.reborn.feeds.publish.FeedImageInfo",
                "com.qzone.reborn.feeds.PublishImageInfo",
            )) ?: return@runCatching null

            val images = ArrayList<Any>()
            for (path in imagePaths) {
                // Constructor signature varies. Try common orders:
                // (String localPath), (String, int, int), (int, String)
                val instance = instantiateImageInfo(imageInfoClass, path) ?: continue
                images.add(instance)
            }
            if (images.isEmpty() && imagePaths.isNotEmpty()) return@runCatching null

            // Find the publish method
            // ⚠ VERIFY: name may be "publishFeeds", "doPublish", "publish"
            val publishMethod = vm.javaClass.methods.firstOrNull { m ->
                m.name.equals("publishFeeds", true) || m.name.equals("publish", true)
            } ?: return@runCatching null

            // Adapt to discovered parameter layout
            val args = adaptParameters(publishMethod, content, images, ugcRight)
                ?: return@runCatching null

            val latch = java.util.concurrent.CountDownLatch(1)
            var result: String? = null

            // Find and create the callback proxy if a callback param exists
            val callbackParam = publishMethod.parameterTypes.firstOrNull { it.isInterface }
            if (callbackParam != null) {
                val callbackProxy = createPublishCallback(callbackParam, latch) { tid ->
                    result = tid
                }
                // Inject callback at the correct index
                val finalArgs = args.toMutableList()
                val cbIndex = publishMethod.parameterTypes.indexOfFirst { it == callbackParam }
                if (cbIndex >= 0 && cbIndex < finalArgs.size) {
                    finalArgs[cbIndex] = callbackProxy
                } else {
                    finalArgs.add(callbackProxy)
                }
                publishMethod.invoke(vm, *finalArgs.toTypedArray())
                latch.await(20, java.util.concurrent.TimeUnit.SECONDS)
            } else {
                publishMethod.invoke(vm, *args)
            }

            Log.i("[$name] Native publish result tid=$result")
            result
        }.getOrElse { e ->
            Log.e("[$name] native publish failed", e)
            null
        }
    }

    // ─── Internals ─────────────────────────────────────────────────────

    private fun acquireViewModelInstance(): Any? {
        val vmClass = publishViewModelClass ?: return null

        // Strategy 1: static INSTANCE field (Kotlin object)
        runCatching {
            val f = vmClass.getDeclaredField("INSTANCE")
            f.isAccessible = true
            return f.get(null)
        }

        // Strategy 2: no-arg constructor
        runCatching {
            val ctor = vmClass.getDeclaredConstructor()
            ctor.isAccessible = true
            return ctor.newInstance()
        }

        // Strategy 3: singleton accessor method
        val singletonNames = listOf("getInstance", "instance", "get", "getInstance")
        for (name in singletonNames) {
            runCatching {
                val m = vmClass.getDeclaredMethod(name)
                m.isAccessible = true
                if (java.lang.reflect.Modifier.isStatic(m.modifiers)) {
                    return m.invoke(null)
                }
            }
        }

        return null // require caller to fall back
    }

    private fun instantiateImageInfo(clazz: Class<*>, path: String): Any? {
        for (ctor in clazz.declaredConstructors) {
            val params = ctor.parameterTypes
            val built: Array<Any?> = when {
                params.size == 1 && params[0] == String::class.java -> arrayOf(path)
                params.size == 2 && params[0] == String::class.java -> arrayOf(path, defaultValue(params[1]))
                params.size >= 3 && params[0] == String::class.java ->
                    arrayOf(path, defaultValue(params[1]), defaultValue(params[2]))
                params.size >= 3 && params[1] == String::class.java ->
                    arrayOf(defaultValue(params[0]), path, defaultValue(params[2]))
                else -> continue
            }
            runCatching {
                ctor.isAccessible = true
                return ctor.newInstance(*built)
            }
        }
        return null
    }

    /** Build a type-appropriate default for a reflected constructor parameter. */
    private fun defaultValue(t: Class<*>): Any? = when (t) {
        java.lang.Integer.TYPE, Int::class.java -> 0
        java.lang.Long.TYPE, Long::class.java -> 0L
        java.lang.Boolean.TYPE, Boolean::class.java -> false
        java.lang.Float.TYPE, Float::class.java -> 0f
        java.lang.Double.TYPE, Double::class.java -> 0.0
        String::class.java -> ""
        else -> null
    }

    private fun adaptParameters(
        method: java.lang.reflect.Method,
        content: String,
        images: ArrayList<Any>,
        ugcRight: Int
    ): Array<Any?>? {
        val types = method.parameterTypes
        val args = arrayOfNulls<Any?>(types.size)
        var contentSet = false; var imagesSet = false; var intSet = false

        for (i in types.indices) {
            val t = types[i]
            when {
                t == String::class.java && !contentSet && !method.name.contains("delete", true) -> {
                    args[i] = content; contentSet = true
                }
                t == List::class.java || t.isArray -> {
                    args[i] = images; imagesSet = true
                }
                (t == Int::class.java || t == java.lang.Integer.TYPE) && !intSet -> {
                    args[i] = ugcRight; intSet = true
                }
                t.isInterface -> {
                    // left for callback injection later
                }
                else -> args[i] = null
            }
        }
        return args
    }

    private fun createPublishCallback(
        iface: Class<*>,
        latch: java.util.concurrent.CountDownLatch,
        onTid: (String) -> Unit
    ): Any = java.lang.reflect.Proxy.newProxyInstance(
        iface.classLoader,
        arrayOf(iface),
        java.lang.reflect.InvocationHandler { _, m, a ->
            when (m.name.lowercase()) {
                "onsuccess", "onresult", "onpublish", "oncomplete" -> {
                    a?.filterIsInstance<String>()?.firstOrNull {
                        it.length in 4..64 && it.all { c -> c.isLetterOrDigit() }
                    }?.let(onTid)
                    latch.countDown()
                }
                "onerror", "onfail" -> latch.countDown()
                "toString" -> return@InvocationHandler "PublishCallbackProxy"
                "hashCode" -> return@InvocationHandler 0
                "equals" -> return@InvocationHandler false
            }
            null
        }
    )

    private fun findClass(cl: ClassLoader, names: List<String>): Class<*>? {
        for (n in names) {
            runCatching { return Class.forName(n, true, cl) }
        }
        return null
    }
}
