package me.yourschool.wall.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * M4: Watermark renderer.
 *
 * Strategy (anti-crop):
 *   - Bottom-right corner: primary "墙标识 + 单号" (high contrast)
 *   - Diagonal tiled background: light, sparse "XXU" watermark
 *   - Center: one medium-opacity serial number stamp
 */
object Watermark {

    /**
     * Apply a combined watermark to [src]. Returns a NEW mutable bitmap.
     */
    fun apply(src: Bitmap, label: String, serial: String): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)

        drawDiagonalTiled(canvas, out.width, out.height, label)
        drawCenterStamp(canvas, out.width, out.height, serial)
        drawCornerTag(canvas, out.width, out.height, "$label  $serial")

        return out
    }

    private fun drawDiagonalTiled(canvas: Canvas, w: Int, h: Int, text: String) {
        val paint = Paint().apply {
            color = Color.argb(28, 128, 128, 128)
            textSize = 40f
            typeface = Typeface.DEFAULT
            isAntiAlias = true
        }
        canvas.save()
        canvas.rotate(-30f, w / 2f, h / 2f)
        var y = -h
        while (y < h * 2) {
            var x = -w
            while (x < w * 2) {
                canvas.drawText(text, x.toFloat(), y.toFloat(), paint)
                x += 350
            }
            y += 180
        }
        canvas.restore()
    }

    private fun drawCenterStamp(canvas: Canvas, w: Int, h: Int, serial: String) {
        val paint = Paint().apply {
            color = Color.argb(70, 0, 0, 0)
            textSize = 80f
            typeface = Typeface.DEFAULT_BOLD
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(serial, w / 2f, h / 2f, paint)
    }

    private fun drawCornerTag(canvas: Canvas, w: Int, h: Int, text: String) {
        val paint = Paint().apply {
            color = Color.argb(200, 0, 0, 0)
            textSize = 42f
            typeface = Typeface.DEFAULT
            isAntiAlias = true
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(text, (w - 24).toFloat(), (h - 24).toFloat(), paint)
    }
}
