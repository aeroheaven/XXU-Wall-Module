package me.yourschool.wall.processor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import me.yourschool.wall.compliance.ComplianceGate
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.entry.HookEntry
import me.yourschool.wall.image.ImageRenderer
import me.yourschool.wall.image.Watermark
import me.yourschool.wall.qzone.HighwayImageUploader
import me.yourschool.wall.qzone.PublishResult
import me.yourschool.wall.qzone.QzonePublish
import me.yourschool.wall.qzone.QzonePublishReflection
import me.yourschool.wall.source.SourceApi
import me.yourschool.wall.source.Submission
import me.yourschool.wall.status.SerialNumber
import me.yourschool.wall.status.StatusStore
import me.yourschool.wall.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Single-submission pipeline: source → compliance → render → upload → publish → store.
 */
sealed class WorkOutcome {
    object Nothing : WorkOutcome()
    data class Published(val serial: String, val tid: String) : WorkOutcome()
    data class Failed(val attempts: Int, val reason: String) : WorkOutcome()
    object CookieExpired : WorkOutcome()
}

class SubmissionProcessor(
    private val app: Application,
    private val source: SourceApi,
    private val store: StatusStore
) {

    private val queue = ConcurrentLinkedQueue<PendingWork>()
    @Volatile private var attempts = 0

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

    private val archiveDir: File by lazy {
        File(app.filesDir, "wall_archive").apply { mkdirs() }
    }
    private val imageDir: File by lazy {
        File(app.filesDir, "wall_images").apply { mkdirs() }
    }

    fun refreshPendingFromSource() {
        val pending = source.fetchPending(limit = 20)
        val known = store.allSerials()
        for (s in pending) {
            // Skip if already in ledger (state == PUBLISHED/REJECTED handled at fetch time server-side,
            // but double-check locally to be safe)
            val existing = store.allEntries().firstOrNull { it.submissionId == s.id }
            if (existing != null && existing.state != StatusStore.State.FAILED) continue
            val serial = existing?.serial ?: s.deriveSerial(known).full
            queue.add(PendingWork(s, serial))
        }
        Log.d("[Processor] queue size=${queue.size}")
    }

    fun tryResumeIfCookieValid(): Boolean = HookEntry.cookieManager.refreshCookies()

    fun processOne(): WorkOutcome {
        val work = queue.poll() ?: return WorkOutcome.Nothing
        val s = work.submission

        // Download any remote images
        val localImages = s.imagePaths.mapNotNull { ensureLocal(it) }

        // 1. Compliance (text + identity + cooldown + image review)
        val bitmapForReview: Bitmap? = localImages.firstOrNull()?.let {
            BitmapFactory.decodeFile(it)
        }
        val deny = ComplianceGate.allow(
            content = s.content,
            submitterKey = s.submitter.ifBlank { s.studentIdHash },
            studentIdHash = s.studentIdHash,
            bitmap = bitmapForReview,
            path = localImages.firstOrNull()?.let(::File)
        )
        if (deny != null) {
            Log.w("[Processor] Rejected ${work.serial}: $deny")
            store.upsert(newEntry(work, StatusStore.State.REJECTED))
            source.markRejected(s.id, deny)
            return WorkOutcome.Failed(++attempts, deny)
        }

        // 2. Compose rendered image (wall card with watermark)
        val vars = mapOf(
            "title" to "${WallConfig.watermarkText}",
            "category" to s.category,
            "time" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date(s.submittedAtMs)),
            "content" to s.content + "\n\n【单号 ${work.serial}】",
            "serial" to work.serial
        )
        val card = renderer.render(template, vars)
            ?: return fail(work, "render failed")

        val cardWatermarked = Watermark.apply(card, WallConfig.watermarkText, work.serial)
        val cardPath = HighwayImageUploader.saveBitmapForUpload(cardWatermarked, imageDir, "card_${work.serial}")

        // Final images for the post: card + (optional) original images watermarked
        val finalImages = mutableListOf(cardPath)
        for (p in localImages) {
            val src = BitmapFactory.decodeFile(p) ?: continue
            val wm = Watermark.apply(src, WallConfig.watermarkText, work.serial)
            val archived = HighwayImageUploader.saveBitmapForUpload(wm, archiveDir, "img_${work.serial}")
            finalImages.add(archived)
        }

        // 3. Publish: prefer native reflection, fall back to CGI
        val nativeTid = publishNative?.publishWithImagesNative(s.content, finalImages, WallConfig.ugcRight)
        val result: PublishResult? = if (nativeTid != null)
            PublishResult.Success(nativeTid)
        else publishCgi?.publishWithImages(s.content, finalImages, WallConfig.ugcRight)
            ?: run {
                if (finalImages.size == 1) // text only fallback
                    publishCgi?.publishText(s.content, WallConfig.ugcRight)
                else null
            }

        if (result == null) return fail(work, "no publish path available")

        return when (result) {
            is PublishResult.Success -> {
                attempts = 0
                store.upsert(newEntry(work, StatusStore.State.PUBLISHED, result.tid, finalImages.first()))
                source.markDone(s.id, result.tid, finalImages.first())
                Log.i("[Processor] ✓ Published ${work.serial} tid=${result.tid}")
                WorkOutcome.Published(work.serial, result.tid)
            }
            is PublishResult.CookieExpired -> WorkOutcome.CookieExpired
            is PublishResult.Error -> fail(work, "publish error code=${result.code} ${result.message}")
        }
    }

    private fun fail(work: PendingWork, reason: String): WorkOutcome {
        store.upsert(newEntry(work, StatusStore.State.FAILED))
        attempts++
        return WorkOutcome.Failed(attempts, reason)
    }

    private fun newEntry(
        work: PendingWork,
        state: StatusStore.State,
        tid: String = "",
        publishedImagePath: String = ""
    ): StatusStore.Entry = StatusStore.Entry(
        serial = work.serial,
        submissionId = work.submission.id,
        submitter = work.submission.submitter,
        studentIdHash = work.submission.studentIdHash,
        category = work.submission.category,
        contentHash = sha1(work.submission.content),
        originalImages = work.submission.imagePaths,
        state = state,
        tid = tid,
        publishedImagePath = publishedImagePath
    )

    private fun ensureLocal(pathOrUrl: String): String? {
        if (!pathOrUrl.startsWith("http", true)) return pathOrUrl
        return runCatching {
            val url = java.net.URL(pathOrUrl)
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 10000; conn.readTimeout = 30000
            val out = File(imageDir, "src_${System.currentTimeMillis()}_${
                sha1(pathOrUrl).take(8)}.img")
            out.outputStream().use { conn.inputStream.copyTo(it) }
            out.absolutePath
        }.onFailure { Log.e("[Processor] download failed: $pathOrUrl", it) }.getOrNull()
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private data class PendingWork(val submission: Submission, val serial: String)
}
