package dev.imadedis.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import dev.imadedis.i18n.tr
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/**
 * A game's PDF manual (scraped from ScreenScraper or added in IMadeDis Web), a page at a time,
 * drawn by Android's own PdfRenderer. Left/right turn pages (L1/R1 jump five), A toggles between
 * the whole page and page width (then up/down scroll), B closes. Scans often put two pages side
 * by side on one PDF page; zoomed in, such a spread shows one half at a time at the screen's
 * width, and left/right step through the halves before turning the page.
 */
class ManualView(ctx: Context, font: Typeface) : FrameLayout(ctx) {

    var onClosed: () -> Unit = {}

    private var pdf: PdfRenderer? = null
    private var fd: ParcelFileDescriptor? = null
    private var page = 0
    private var wide = false
    /** Zoomed in on a spread: 0 = its left half, 1 = its right half. */
    private var half = 0

    private val image = ImageView(ctx).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
    private val scroll = ScrollView(ctx).apply { isFillViewport = true; addView(image) }
    private val status = TextView(ctx).apply {
        setTextColor(Color.argb(200, 255, 255, 255)); textSize = 14f; typeface = font
        setShadowLayer(4f, 0f, 1f, Color.BLACK); gravity = Gravity.CENTER
        setBackgroundColor(Color.argb(190, 0, 0, 0)); setPadding(0, 6, 0, 6)
    }

    val showing get() = visibility == View.VISIBLE

    init {
        visibility = View.GONE
        setBackgroundColor(Color.rgb(18, 18, 20))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        isClickable = true
        setOnClickListener { step(1) }
    }

    /** False when the file can't be opened as a PDF. */
    fun open(file: File): Boolean {
        close(notify = false)
        return try {
            fd = ParcelFileDescriptor.open(file.toJava(), ParcelFileDescriptor.MODE_READ_ONLY)
            pdf = PdfRenderer(fd!!)
            page = 0; wide = false; half = 0
            visibility = View.VISIBLE
            bringToFront()
            draw()
            true
        } catch (_: Exception) { close(notify = false); false }
    }

    private fun draw() {
        val r = pdf ?: return
        val p = r.openPage(page)
        // render at about the screen's size (width when zoomed to page width)
        val sw = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val sh = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val halves = wide && spread(p.width, p.height)
        val shownW = if (halves) p.width / 2f else p.width.toFloat()
        val k = if (wide) sw / shownW else minOf(sw.toFloat() / p.width, sh.toFloat() / p.height)
        val bmp = Bitmap.createBitmap((shownW * k).toInt().coerceAtLeast(1), (p.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val m = android.graphics.Matrix().apply { postScale(k, k); if (halves) postTranslate(-half * shownW * k, 0f) }
        p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        p.close()
        if (!halves) half = 0
        image.setImageBitmap(bmp)
        // whole page: the image is the screen's size and fits the page in; page width: as tall as the page, scrolled
        image.layoutParams = if (wide) LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            else LayoutParams(LayoutParams.MATCH_PARENT, sh)
        image.adjustViewBounds = wide
        scroll.scrollTo(0, 0)
        status.text = tr("manual.status", "page" to page + 1, "pages" to r.pageCount) + "      " + tr("manual.hint")
    }

    /** Two pages side by side on one (clearly wider than tall, unlike a single manual page). */
    private fun spread(w: Int, h: Int) = w > h * 1.15f

    private fun isSpread(i: Int): Boolean = pdf?.let { r -> r.openPage(i).use { spread(it.width, it.height) } } ?: false

    private fun turn(d: Int) {
        val r = pdf ?: return
        val n = (page + d).coerceIn(0, r.pageCount - 1)
        if (n != page) { page = n; half = 0; draw() }
    }

    /** Left/right: through a zoomed spread's halves, then on to the next or previous page. */
    private fun step(d: Int) {
        val r = pdf ?: return
        if (wide && isSpread(page)) {
            val h = half + d
            if (h in 0..1) { half = h; draw(); return }
        }
        val n = (page + d).coerceIn(0, r.pageCount - 1)
        if (n == page) return
        page = n
        half = if (d < 0 && wide && isSpread(n)) 1 else 0 // going back lands on the end of the spread
        draw()
    }

    fun close(notify: Boolean = true) {
        try { pdf?.close() } catch (_: Exception) {}
        try { fd?.close() } catch (_: Exception) {}
        pdf = null; fd = null
        image.setImageBitmap(null)
        val was = showing
        visibility = View.GONE
        if (notify && was) onClosed()
    }

    fun key(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> step(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> step(1)
            KeyEvent.KEYCODE_BUTTON_L1 -> turn(-5)
            KeyEvent.KEYCODE_BUTTON_R1 -> turn(5)
            KeyEvent.KEYCODE_DPAD_UP -> scroll.smoothScrollBy(0, -height / 3)
            KeyEvent.KEYCODE_DPAD_DOWN -> scroll.smoothScrollBy(0, height / 3)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (e.repeatCount == 0) { wide = !wide; draw() }
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> if (e.repeatCount == 0) close()
        }
        return true
    }
}
