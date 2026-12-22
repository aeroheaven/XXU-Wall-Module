package me.yourschool.wall.image

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import me.yourschool.wall.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * M4: Render an HTML template into a PNG via off-screen WebView.
 *
 * ⚠ WebView must be created on the main thread. We use CountDownLatch
 *   to convert back to synchronous use inside a worker thread.
 */
class ImageRenderer(private val app: Application) {

    companion object {
        private const val WIDTH_PX = 1080
        private const val TIMEOUT_SECONDS = 10L
    }

    fun render(template: String, variables: Map<String, String>): Bitmap? {
        val html = applyTemplate(template, variables)
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null

        // CRITICAL: never block the main thread. We create the WebView on main
        // (required), kick off the load, and capture the bitmap inside
        // onPageFinished (also on main) WITHOUT waiting there. The worker thread
        // awaits the latch. Blocking main here would ANR QQ (onPageFinished can
        // only be dispatched on a non-blocked main thread).
        val handler = Handler(Looper.getMainLooper())
        handler.post {
            try {
                val webView = WebView(app)
                webView.setBackgroundColor(0xFFFFFFFF.toInt())
                webView.measure(
                    View.MeasureSpec.makeMeasureSpec(WIDTH_PX, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                webView.layout(0, 0, WIDTH_PX, Math.max(1, webView.measuredHeight))
                webView.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        try {
                            val density = app.resources.displayMetrics.density
                            val w = if (webView.width > 0) webView.width else WIDTH_PX
                            val h = Math.max((webView.contentHeight * density).toInt(), 100)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            webView.draw(Canvas(bmp))
                            bitmap = bmp
                        } catch (e: Exception) {
                            Log.e("[ImageRenderer] capture failed", e)
                        } finally {
                            runCatching { webView.destroy() }
                            latch.countDown()
                        }
                    }
                }
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            } catch (e: Exception) {
                Log.e("[ImageRenderer] render failed", e)
                latch.countDown()
            }
        }

        // Wait on the WORKER thread, not main.
        latch.await(TIMEOUT_SECONDS + 5, TimeUnit.SECONDS)
        return bitmap
    }

    private fun applyTemplate(template: String, vars: Map<String, String>): String {
        var result = template
        for ((k, v) in vars) {
            result = result.replace("{{$k}}", escapeHtml(v))
        }
        return result
    }

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("\n", "<br/>")
}
