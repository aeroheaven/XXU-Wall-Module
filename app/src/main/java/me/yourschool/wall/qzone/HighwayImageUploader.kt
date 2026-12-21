package me.yourschool.wall.qzone

import android.graphics.Bitmap
import me.yourschool.wall.entry.HookEntry
import me.yourschool.wall.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * M3 fallback: Highway-based image upload via OIDB 0x11C4 / NTV2RichMediaReq.
 *
 * Use this ONLY when both:
 *   - QzonePublishReflection (com.qzone.reborn.*) init failed, AND
 *   - Web CGI upload (QzonePublish.uploadImage) is blocked.
 *
 * ⚠ High complexity, depends on QQ kernel native interface (NT kernel).
 *   Reference: NapCat napcat-core/packet/transformer/highway (Image upload .ts files)
 *   (TS → Kotlin translation not attempted; we keep this as a stub that
 *    gracefully fails and asks the operator to use CGI / reflection path.)
 *
 * TODO(highway):
 *   1. Reflect com.tencent.qqnt.kernel.nativeinterface.MsgService
 *   2. Build NTV2RichMediaReq with appType=1, sendType=1, upload=file_info
 *   3. Invoke sendFile (appId 1600001604, cmd=PicUp.DataUp)
 *   4. Wait for callback → extract url + width + height
 */
object HighwayImageUploader {

    private const val TAG = "HighwayUploader"
    private val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    /** Persist a bitmap to local disk. Returns absolute file path. */
    fun saveBitmapForUpload(bitmap: Bitmap, dir: File, baseName: String = "wall"): String {
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "${baseName}_${fmt.format(Date())}.png")
        FileOutputStream(file).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        Log.d("[$TAG] Saved image: ${file.absolutePath} (${file.length()} bytes)")
        return file.absolutePath
    }

    fun upload(bitmap: Bitmap): UploadResult? {
        Log.w("[$TAG] Highway path not implemented - falling back to CGI / reflection path. " +
              "Ensure at least one of those works.")
        return null
    }

    data class UploadResult(val url: String, val width: Int, val height: Int, val md5: String)
}
