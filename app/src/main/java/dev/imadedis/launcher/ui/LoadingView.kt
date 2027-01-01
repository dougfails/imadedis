package dev.imadedis.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import dev.imadedis.launcher.LoadingScreen
import kotlin.math.min

/**
 * The loading screen over the shelf while the library loads: the wordmark ("IMadeDis" /
 * "YouMadeDis") or the user's picture on the boot logo's near-black, with a turning ring below.
 * [LoadingScreen] decides what it shows. Fades out when the shelf is ready.
 */
class LoadingView(ctx: Context, font: Typeface) : View(ctx) {
    private var word: String? = null
    private var picture: Bitmap? = null
    private var shownAt = 0L
    /** Set when the shelf is ready: fading out from this time; 0 = not fading. */
    private var hideAt = 0L
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = LoadingScreen.INK; textAlign = Paint.Align.CENTER }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = LoadingScreen.INK }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = LoadingScreen.INK }
    private val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    init { visibility = GONE }

    val showing get() = visibility == VISIBLE && hideAt == 0L

    fun show() {
        if (showing) return
        hideAt = 0L; alpha = 1f
        shownAt = SystemClock.uptimeMillis()
        visibility = VISIBLE
        invalidate()
    }

    /** What to show (worked out off the main thread); the wordmark fades in if it came late. */
    fun set(word: String?, picture: Bitmap?) {
        this.word = word; this.picture = picture
        invalidate()
    }

    fun hide() {
        if (visibility != VISIBLE || hideAt != 0L) return
        hideAt = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val w = width.toFloat(); val h = height.toFloat()
        if (hideAt != 0L) {
            val t = (now - hideAt) / FADE_MS.toFloat()
            if (t >= 1f) { visibility = GONE; hideAt = 0L; picture = null; return }
            alpha = 1f - t
        }
        c.drawColor(LoadingScreen.BACKGROUND)
        val pic = picture
        if (pic != null) { // fitted whole, centred
            val k = min(w / pic.width, h / pic.height)
            val pw = pic.width * k; val ph = pic.height * k
            dst.set((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2)
            c.drawBitmap(pic, null, dst, imgPaint)
        } else word?.let { wd ->
            wordPaint.textSize = h * 0.15f // as the boot logo (72 px on 480)
            c.drawText(wd, w / 2, h / 2 - (wordPaint.ascent() + wordPaint.descent()) / 2, wordPaint)
        }
        // the ring: shows after a moment, so a quick load is only the wordmark
        val since = now - shownAt
        if (since > RING_AFTER_MS) {
            val a = ((since - RING_AFTER_MS) / 300f).coerceAtMost(1f)
            val r = h * 0.03f
            val cy = if (pic != null) h * 0.92f else h * 0.74f
            ring.strokeWidth = h * 0.007f; track.strokeWidth = ring.strokeWidth
            dst.set(w / 2 - r, cy - r, w / 2 + r, cy + r)
            track.alpha = (40 * a).toInt(); c.drawOval(dst, track)
            ring.alpha = (220 * a).toInt()
            val turn = (now % 1100L) / 1100f * 360f
            c.drawArc(dst, turn, 100f, false, ring)
        }
        postInvalidateOnAnimation()
    }

    companion object {
        private const val FADE_MS = 250L
        private const val RING_AFTER_MS = 400L
    }
}
