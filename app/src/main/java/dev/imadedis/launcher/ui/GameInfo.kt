package dev.imadedis.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.imadedis.i18n.tr
import dev.imadedis.library.Game
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/**
 * A game's details in a panel on the right of the screen, beside its cart (the shelf moves the
 * cart to the left, turned over when it has a board): the name on top, then a picture (front and
 * back of the box, 3D box, title screen, screenshots, fan art; left/right steps through them)
 * next to the facts, and below them what the scraper or the user wrote (up/down scrolls). A opens
 * the manual when there is one; B closes. Drawn in the Start Menu's colours.
 */
class GameInfo(ctx: Context, private val font: Typeface) : FrameLayout(ctx) {

    interface Listener {
        fun onInfoManual(g: Game, pdf: File)
        fun onInfoClosed()
    }

    var listener: Listener? = null
    /** Decodes a picture at most this many pixels on its long side (ArtCache.file). */
    var loadPicture: (File) -> Bitmap? = { null }

    private var game: Game? = null
    private var pictures: List<Pair<String, File>> = emptyList()
    private var at = 0

    private val image = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true }
    private val caption = label(14f)
    private val title = label(26f, bold = true)
    private val facts = label(16f)
    private val desc = label(16f)
    private val hint = label(14f).apply { gravity = Gravity.CENTER }
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = true }
    private val outer = LinearLayout(ctx)

    val showing get() = visibility == View.VISIBLE

    init {
        visibility = View.GONE
        title.maxLines = 2; title.ellipsize = android.text.TextUtils.TruncateAt.END
        // picture (with its caption) beside the facts
        val pic = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(image, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(caption, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pic, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.46f).apply { rightMargin = dp(16) })
            addView(facts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.54f))
        }
        scroll.addView(desc)
        outer.apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(20), dp(10))
            addView(title, lp())
            addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.46f).apply { topMargin = dp(10) })
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.54f).apply { topMargin = dp(12) })
            addView(hint, lp(top = 6))
        }
        // the right 58% of the screen; the cart stands on the shelf to the left of it
        addView(outer, LayoutParams(0, LayoutParams.MATCH_PARENT, Gravity.END).apply { setMargins(dp(12), dp(16), dp(16), dp(16)) })
        isClickable = true
        setOnClickListener { close() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        (outer.layoutParams as LayoutParams).width = (w * 0.58f).toInt() - dp(28)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Colours from the Start Menu theme. */
    fun theme(t: ShelfView.MenuTheme) {
        outer.background = GradientDrawable().apply { setColor((t.panel and 0x00FFFFFF) or 0xF0000000.toInt()); cornerRadius = dp(14).toFloat() }
        for (v in listOf(title, facts, desc)) v.setTextColor(t.text)
        for (v in listOf(caption, hint)) v.setTextColor(t.dim)
    }

    fun show(g: Game, pics: List<Pair<String, File>>, factLines: List<String>, description: String?, manual: File?, fallback: Bitmap?) {
        game = g; pictures = pics; at = 0; this.manual = manual; this.fallback = fallback
        title.text = g.name
        facts.text = factLines.joinToString("\n")
        desc.text = description?.trim()?.ifEmpty { null } ?: tr("info.no_details")
        hint.text = listOfNotNull(
            if (pics.size > 1) tr("info.hint_pictures") else null,
            tr("info.hint_scroll"),
            if (manual != null) tr("info.hint_manual") else null,
            tr("info.hint_back"),
        ).joinToString("      ")
        scroll.scrollTo(0, 0)
        picture()
        visibility = View.VISIBLE
        bringToFront()
    }

    private var manual: File? = null
    private var fallback: Bitmap? = null

    private fun picture() {
        val p = pictures.getOrNull(at)
        if (p == null) { image.setImageBitmap(fallback); caption.text = ""; return }
        image.setImageBitmap(null)
        val f = p.second
        Thread {
            val b = try { loadPicture(f) } catch (_: Exception) { null }
            post { if (pictures.getOrNull(at)?.second == f) image.setImageBitmap(b ?: fallback) }
        }.start()
        caption.text = if (pictures.size > 1) "${tr("media.${p.first}")}  ${at + 1}/${pictures.size}" else tr("media.${p.first}")
    }

    fun close() {
        visibility = View.GONE
        image.setImageBitmap(null)
        listener?.onInfoClosed()
    }

    /** Controller keys while showing. */
    fun key(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BUTTON_L1 -> if (pictures.size > 1) { at = (at - 1 + pictures.size) % pictures.size; picture() }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_R1 -> if (pictures.size > 1) { at = (at + 1) % pictures.size; picture() }
            KeyEvent.KEYCODE_DPAD_UP -> scroll.smoothScrollBy(0, -dp(90))
            KeyEvent.KEYCODE_DPAD_DOWN -> scroll.smoothScrollBy(0, dp(90))
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                if (e.repeatCount == 0) { val g = game; val m = manual; if (g != null && m != null) listener?.onInfoManual(g, m) }
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_X ->
                if (e.repeatCount == 0) close()
        }
        return true
    }

    private fun label(sp: Float, bold: Boolean = false) = TextView(context).apply {
        textSize = sp; typeface = if (bold) Typeface.create(font, Typeface.BOLD) else font
        setLineSpacing(0f, 1.15f)
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
