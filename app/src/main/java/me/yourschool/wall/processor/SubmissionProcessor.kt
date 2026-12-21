package me.yourschool.wall.processor

import android.app.Application
import android.graphics.BitmapFactory
import me.yourschool.wall.compliance.ComplianceGate
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.entry.HookEntry
import me.yourschool.wall.image.ImageRenderer
import me.yourschool.wall.image.Watermark
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission
import me.yourschool.wall.qzone.HighwayImageUploader
import me.yourschool.wall.qzone.PublishResult
import me.yourschool.wall.qzone.QzonePublish
import me.yourschool.wall.qzone.QzonePublishReflection
import me.yourschool.wall.status.StatusStore
import me.yourschool.wall.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * Publish pipeline for submissions captured from QQ private chat.
 * inbox -> compliance -> render+watermark -> publish to Qzone -> mark state.
 *
 * No external HTTP: the queue is the module-hosted InboxProvider, read via InboxClient.
 */
sealed class WorkOutcome {
    object Nothing : WorkOutcome()
    data class Published(val serial: String, val tid: String) : WorkOutcome()
    data class Failed(val attempts: Int, val reason: String) : WorkOutcome()
    object CookieExpired : WorkOutcome()
}

class SubmissionProcessor(
    private val app: Application,
    private val store: StatusStore
) {

    private val renderer = ImageRenderer(app)
    private val template: String = runCatching {
        app.assets.open("template_default.html").reader(Charsets.UTF_8).readText()
    }.getOrDefault("<div>{{content}}</div><div>{{serial}}</div>")

    private val publishCgi: QzonePublish? by lazy {
        runCatching { QzonePublish(app) }.getOrNull()?.takeIf { it.isInit }
    }
    private val publishNative: QzonePublishReflection? by lazy {
        runCatching { QzonePublishReflection(app) }.getOrNull()?.takeIf { it.isInit }
    }

    private val archiveDir: File by lazy { File(app.filesDir, "wall_archive").apply { mkdirs() } }
    private val imageDir: File by lazy { File(app.filesDir, "wall_images").apply { mkdirs() } }

    fun tryResumeIfCookieValid(): Boolean = HookEntry.cookieManager.refreshCookies()

    fun processOne(): WorkOutcome {
        // Manual requests: operator "发布" from QQ-chat command OR the UI (via provider).
        val manualId = ManualPublish.poll()
            ?: InboxClient.takePublishRequests(app).firstOrNull()
        val target: Submission? = manualId?.let { id ->
            InboxClient.listAll(app).firstOrNull { it.id == id }
        } ?: InboxClient.listPending(app).firstOrNull()

        if (target == null) return WorkOutcome.Nothing
        // Skip non-pending rows unless explicitly requested
        if (target.state != Submission.State.PENDING) {
            if (manualId == null) return WorkOutcome.Nothing
            InboxClient.setState(app, target.id, Submission.State.PENDING)
        }

        return publish(app, target, store, renderer, template, publishCgi, publishNative, archiveDir, imageDir)
    }

    companion object {
        /** Publish one known submission; reusable by the UI-driven manual path too. */
        fun publish(
            app: Application,
            s: Submission,
            store: StatusStore,
            renderer: ImageRenderer,
            template: String,
            publishCgi: QzonePublish?,
            publishNative: QzonePublishReflection?,
            archiveDir: File,
            imageDir: File
        ): WorkOutcome {
            val serial = s.serial.ifBlank {
                SerialNumber2.generate(s.category, store.allSerials())
            }
            val localImages = s.imagePaths.mapNotNull { ensureLocal(app, it, imageDir) }

            // Compliance
            val bitmapForReview = localImages.firstOrNull()?.let { BitmapFactory.decodeFile(it) }
            val deny = ComplianceGate.allow(
                content = s.content,
                submitterKey = s.senderUin.ifBlank { s.senderName },
                bitmap = bitmapForReview,
                path = localImages.firstOrNull()?.let(::File)
            )
            if (deny != null) {
                InboxClient.setState(app, s.id, Submission.State.REJECTED)
                store.upsert(entry(s, serial, Submission.State.REJECTED))
                Log.w("[Processor] Rejected $serial: $deny")
                return WorkOutcome.Failed(1, deny)
            }

            // Render card + watermark
            val vars = mapOf(
                "title" to WallConfig.watermarkText,
                "category" to s.category,
                "time" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                    .format(java.util.Date(s.submittedAtMs)),
                "content" to s.content + "\n\n【单号 $serial】",
                "serial" to serial
            )
            val card = renderer.render(template, vars)
                ?: run { InboxClient.setState(app, s.id, Submission.State.FAILED); return WorkOutcome.Failed(1, "render failed") }
            val cardPath = HighwayImageUploader.saveBitmapForUpload(
                Watermark.apply(card, WallConfig.watermarkText, serial), imageDir, "card_$serial")

            val finalImages = mutableListOf(cardPath)
            for (p in localImages) {
                val src = BitmapFactory.decodeFile(p) ?: continue
                val wm = Watermark.apply(src, WallConfig.watermarkText, serial)
                finalImages.add(HighwayImageUploader.saveBitmapForUpload(wm, archiveDir, "img_$serial"))
            }

            val nativeTid = publishNative?.publishWithImagesNative(s.content, finalImages, WallConfig.ugcRight)
            val result: PublishResult? = nativeTid?.let { PublishResult.Success(it) }
                ?: publishCgi?.publishWithImages(s.content, finalImages, WallConfig.ugcRight)
                ?: if (finalImages.size == 1) publishCgi?.publishText(s.content, WallConfig.ugcRight) else null

            if (result == null) {
                InboxClient.setState(app, s.id, Submission.State.FAILED)
                return WorkOutcome.Failed(1, "no publish path available")
            }

            return when (result) {
                is PublishResult.Success -> {
                    InboxClient.setState(app, s.id, Submission.State.PUBLISHED)
                    store.upsert(entry(s, serial, Submission.State.PUBLISHED, result.tid, finalImages.first()))
                    Log.i("[Processor] ✓ Published $serial tid=${result.tid}")
                    me.yourschool.wall.hook.CommandChannel.sendPrivate(
                        app, s.senderUin.toLongOrNull() ?: 0L, "你的投稿已发布，单号 $serial")
                    WorkOutcome.Published(serial, result.tid)
                }
                is PublishResult.CookieExpired -> WorkOutcome.CookieExpired
                is PublishResult.Error -> {
                    InboxClient.setState(app, s.id, Submission.State.FAILED)
                    WorkOutcome.Failed(1, "publish error code=${result.code} ${result.message}")
                }
            }
        }

        private fun entry(
            s: Submission, serial: String, st: Submission.State,
            tid: String = "", img: String = ""
        ) = StatusStore.Entry(
            serial = serial, submissionId = s.id, submitter = s.senderName.ifBlank { s.senderUin },
            studentIdHash = s.senderUin, category = s.category, contentHash = sha1(s.content),
            originalImages = s.imagePaths,
            state = when (st) {
                Submission.State.PUBLISHED -> StatusStore.State.PUBLISHED
                Submission.State.REJECTED -> StatusStore.State.REJECTED
                Submission.State.FAILED -> StatusStore.State.FAILED
                Submission.State.PENDING -> StatusStore.State.PENDING
            },
            tid = tid, publishedImagePath = img
        )

        private fun ensureLocal(app: Application, path: String, dir: File): String? {
            val f = File(path)
            return if (f.exists()) path else null
        }

        private fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    // thin alias so companion can build serials without importing the data class
    private object SerialNumber2 {
        fun generate(category: String, existing: Set<String>): String =
            me.yourschool.wall.status.SerialNumber.generate(category, existing).full
    }
}
