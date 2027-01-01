package dev.imadedis.launcher.ui

import dev.imadedis.i18n.locale
import dev.imadedis.i18n.tr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The Slot shelf: wallpaper, a row of carts/discs resting above the leather slot, the selected
 * one larger in the middle, and its title on top. Geometry follows the slot-es-de theme
 * (carousel item 0.33 x 0.44 of the screen, focused scale 1.28, 2.5 items across, carts'
 * bottoms at 0.76 of the height, slot 0.125 high at the bottom).
 */
class ShelfView(context: Context, private val font: Typeface) : View(context) {
    companion object {
        /** Items stand here (share of the height) above the slot, or lower when there is no slot. */
        const val SHELF_LINE = 0.76f
        const val SHELF_LINE_NO_SLOT = 0.93f
        const val FLIP_MS = 320L
        const val TEAR_MS = 480L
        const val TEAR_STRIPS = 20
        // Fragile's insert/eject timing (app.rs): the cart seats at 0.45 s, the game starts at 0.73 s
        const val INSERT_MS = 730L
        const val SEATED_MS = 450L
        const val EJECT_MS = 450L
        // with the easing, the cart looks seated (97% in) at 85% of SEATED_MS: the click goes there
        const val LOOKS_SEATED_MS = SEATED_MS * 85 / 100
        // Fragile's wipe: hold B 500 ms, then a 380 ms sweep of light
        const val WIPE_HOLD_MS = 500L
        const val WIPE_SHINE_MS = 380L
    }


    class Item(
        val title: String,
        val subtitle: String?,
        val favorite: Boolean = false,
        val completed: Boolean = false,
        /** A disc: spins as it goes into the slot. */
        val round: Boolean = false,
        /** In a jewel case: the picture is the case canvas, drawn bigger so the disc in it keeps its size. */
        val cased: Boolean = false,
        /** Draws the item: cached bitmap or null while loading. */
        val art: () -> Bitmap?,
    )

    interface Listener {
        fun onActivate(index: Int)
        fun onBack()
        fun onSelectionChanged(index: Int) {}
        fun onMenu() {}
        fun onJump(direction: Int) {}
        /** Up (+1) / down (-1) on the shelf: next / previous letter. */
        fun onLetter(direction: Int)
        /** Start held + up (+1) / down (-1): screen brightness. */
        fun onBrightness(direction: Int)
        /** Y / long-press. No default on purpose: the activity must implement it (it was lost once). */
        fun onFavorite(index: Int)
        /** X on an item (per-game emulator picker). */
        fun onOptions(index: Int) {}
        fun onMenuPick(menu: Menu, index: Int) {}
        /** Start on an item (games: open the cart's back); Select always goes to onMenu. */
        fun onStartButton(index: Int) = onMenu()
        /** Start: the main menu. */
        fun onStartMenu() = onMenu()
        /** Select: whatever the user mapped it to. */
        fun onSelectButton(index: Int) = onMenu()
        /** A menu was closed or replaced (`menu` already holds what replaced it, if anything). */
        fun onMenuGone(old: Menu) {}
        /** A value row in a menu changed (its valueIndex is already updated). */
        fun onMenuValue(menu: Menu, index: Int) {}
        /** Whether holding B would wipe this item (it has dust or wear). */
        fun canWipe(index: Int) = false
        /** B held long enough: wipe it. */
        fun onWipe(index: Int) {}
    }

    // ---- insert into / eject from the slot
    private class Seat(val index: Int, val start: Long, val inserting: Boolean, val atSeat: (() -> Unit)?, val done: (() -> Unit)?) {
        var seatedFired = false; var doneFired = false
    }
    private var seat: Seat? = null

    /** Sink the cart into the slot; `seated` fires `leadMs` before it seats (for the click), `done` at the end. */
    fun insert(index: Int, leadMs: Long, seated: () -> Unit, done: () -> Unit) {
        seat = Seat(index, SystemClock.uptimeMillis() - 0, true, seated, done).also { it.seatedFired = false }
        insertLead = leadMs
        invalidate()
    }
    private var insertLead = 0L

    /** Bring the selected cart back up out of the slot, starting `delayMs` from now (so it moves with the eject click). */
    fun eject(index: Int, delayMs: Long = 0) { seat = Seat(index, SystemClock.uptimeMillis() + delayMs, false, null, null); invalidate() }

    /** 0 = on the shelf, 1 = seated in the slot. */
    private fun seatDepth(i: Int, now: Long): Float {
        val st = seat ?: return 0f
        if (st.index != i) return 0f
        val t = now - st.start
        fun ease(x: Float) = x * x * x * (x * (x * 6f - 15f) + 10f)
        if (st.inserting) {
            if (!st.seatedFired && t >= LOOKS_SEATED_MS - insertLead) { st.seatedFired = true; st.atSeat?.invoke() }
            if (!st.doneFired && t >= INSERT_MS) { st.doneFired = true; st.done?.invoke() }
            return ease((t.toFloat() / SEATED_MS).coerceIn(0f, 1f))
        }
        val e = 1f - ease((t.toFloat() / EJECT_MS).coerceIn(0f, 1f))
        if (t >= EJECT_MS) seat = null
        return e
    }
    private fun seatAnimating(now: Long) = seat?.let { if (it.inserting) now - it.start < INSERT_MS else now - it.start < EJECT_MS } ?: false

    // ---- the wipe: a sweep of light across the cart after it is cleaned
    private var shineIndex = -1
    private var shineStart = 0L
    fun shine(index: Int) { shineIndex = index; shineStart = SystemClock.uptimeMillis(); invalidate() }
    private val shinePaint = Paint()
    private var wipeHold: Runnable? = null

    // ---- the opened back (Start): the selected cart flips over to show its board
    private var backIndex = -1
    private var backArt: (() -> Bitmap?)? = null
    private var flipStart = 0L
    private var flipOpening = true
    val backOpen get() = backIndex >= 0 && flipOpening

    fun openBack(index: Int, board: () -> Bitmap?) {
        backIndex = index; backArt = board; flipOpening = true; flipStart = SystemClock.uptimeMillis(); invalidate()
    }

    fun closeBack() {
        if (backIndex < 0 || !flipOpening) return
        flipOpening = false; flipStart = SystemClock.uptimeMillis(); invalidate()
    }

    // ---- game info beside the cart: the selected cart moves to the left, the rest fade away
    private var asideOn = false
    private var asideStart = 0L

    /** Make room for the game info panel on the right (or give it back). */
    fun aside(on: Boolean) {
        if (asideOn == on) return
        asideOn = on; asideStart = SystemClock.uptimeMillis(); invalidate()
    }

    /** 0 = the shelf as usual, 1 = the selected cart on the left, alone. */
    private fun asideAmount(now: Long): Float {
        if (asideStart == 0L) return 0f
        val x = ((now - asideStart).toFloat() / FLIP_MS).coerceIn(0f, 1f)
        val e = x * x * (3f - 2f * x)
        return if (asideOn) e else 1f - e
    }

    // ---- the film tear-off (Fragile: 480 ms, 20 strips per half, jagged seam from the game's seed)
    private class Tear(val index: Int, val bare: Bitmap, val film: Bitmap, val seed: Long, val start: Long, val done: () -> Unit)
    private var tear: Tear? = null
    /** After a tear the cart stays bare until the shelf is rebuilt. */
    private var bareIndex = -1
    private var bareArt: Bitmap? = null

    fun startTear(index: Int, bare: Bitmap, film: Bitmap, seed: Long, done: () -> Unit) {
        tear = Tear(index, bare, film, seed, SystemClock.uptimeMillis(), done)
        bareIndex = index; bareArt = bare
        invalidate()
    }
    val tearing get() = tear != null

    /**
     * A menu row. With `values` it is a setting: left/right (or A, or a tap) steps through them
     * and the row shows "< value >"; the listener hears onMenuValue.
     */
    class MenuItem(val text: String, val note: String?, val checked: Boolean, val enabled: Boolean = true,
                   val values: List<String>? = null, var valueIndex: Int = 0, val id: String = "") {
        val shownNote: String? get() = values?.let { "<   ${it.getOrElse(valueIndex) { "" }}   >" } ?: note
    }
    /** `image` (e.g. a QR code) is shown square on the right of the panel. */
    /** `back`: where B goes (the menu this one was opened from); null closes. */
    class Menu(val title: String, val items: List<MenuItem>, val footer: String?, var index: Int, val tag: String = "",
               val image: Bitmap? = null, val back: (() -> Unit)? = null)

    /** The slot along the bottom (null = the theme's leather slot from [Chrome]). */
    var bezel: SlotBezel? = null
        set(v) { field = v; invalidate() }
    private val slotBackArt get() = bezel.let { if (it != null) it.back else chrome?.slotBack }
    private val slotFrontArt get() = bezel.let { if (it != null) it.front else chrome?.slotFront }
    private val mouthShare get() = bezel?.mouth ?: (44f / 58f)

    /** No slot: nothing to stand on, so carts and consoles sit lower (and more wallpaper shows). */
    private val noSlot get() = bezel.let { it != null && it.back == null && it.front == null }
    /** Where items stand, as a share of the height; eases toward its target when the slot changes. */
    private var shelfLine = SHELF_LINE
    private fun stepShelfLine(): Boolean {
        val target = if (noSlot) SHELF_LINE_NO_SLOT else SHELF_LINE
        if (abs(target - shelfLine) < 0.001f) { shelfLine = target; return false }
        shelfLine += (target - shelfLine) * 0.22f
        return true
    }

    /** A list panel over the shelf (the emulator picker); takes all input while shown. */
    var menu: Menu? = null
        set(v) { val old = field; field = v; invalidate(); if (old != null && old !== v) listener?.onMenuGone(old) }
    private val menuRect = RectF()
    private var menuRowTop = 0f
    private var menuRowH = 1f
    private var menuFirst = 0
    private var menuRows = 0

    var listener: Listener? = null
    var items: List<Item> = emptyList(); private set
    var selected = 0; private set
    private var pos = 0f
    private var lastFrame = 0L

    var wallpaper: Bitmap? = null
        set(v) { field = v; invalidate() }
    var chrome: Chrome? = null
        set(v) { field = v; invalidate() }
    /** Big centred text (loading, empty, no access). */
    var notice: String? = null
        set(v) { field = v; invalidate() }
    private var toast: String? = null
    private var toastUntil = 0L

    /** Fixed pictures from the theme. */
    class Chrome(val slotBack: Bitmap?, val slotFront: Bitmap?, val scrim: Bitmap?, val favorite: Bitmap?, val completed: Bitmap?)

    private val ink = Color.rgb(0xf6, 0xf4, 0xef)
    private val inkDim = Color.rgb(0xb9, 0xb4, 0xa8)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font; color = ink; textAlign = Paint.Align.CENTER; setShadowLayer(6f, 0f, 2f, 0xC0000000.toInt())
    }
    private val subPaint = TextPaint(titlePaint).apply { color = inkDim }
    private val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val toastBg = Paint().apply { color = 0xD0201814.toInt() }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x50000000 }
    private val src = Rect()
    private val dst = RectF()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /**
     * How the items are laid out (Start Menu > Display > Systems / Games shown as): the shelf, a
     * grid of carts, or a vertical list of names beside the selected cart. The grid and list have
     * no slot: starting a game shrinks the cart away instead, on the same timing and click.
     */
    enum class Layout { SHELF, GRID, LIST }
    var layout = Layout.SHELF
        set(v) { if (field != v) { field = v; gridScroll = -1f; listScroll = -1f; invalidate() } }
    private val slotted get() = layout == Layout.SHELF
    /** Grid: first visible row (animated); list: the row at the middle (animated). -1 = jump there. */
    private var gridScroll = -1f
    private var listScroll = -1f
    /** Where each item was drawn in the grid / list this frame (for taps). */
    private val hitRects = ArrayList<Pair<Int, RectF>>()

    /** Wrap around at the ends (the shelf loops) instead of stopping. Needs 3+ items. */
    var wrap = false
        set(v) { field = v; invalidate() }
    private val looping get() = wrap && items.size >= 3
    /** Where the shelf is heading, in "virtual" item positions: with wrap it can go past the ends. */
    private var target = 0f

    private fun ring(k: Int): Int { val n = items.size; return ((k % n) + n) % n }

    fun setItems(newItems: List<Item>, select: Int) {
        backIndex = -1; bareIndex = -1; bareArt = null; tear = null; shineIndex = -1
        if (seat?.inserting == true) seat = null
        items = newItems
        selected = select.coerceIn(0, max(0, newItems.size - 1))
        pos = selected.toFloat(); target = pos
        invalidate()
    }

    /** Jump to an item (no wrap-around travel). */
    fun select(index: Int, animate: Boolean = true) {
        if (items.isEmpty()) return
        selectBy(index.coerceIn(0, items.size - 1) - selected, animate)
    }

    /** Move by `d` items: stops at the ends, or loops when [wrap] is on. */
    fun selectBy(d: Int, animate: Boolean = true) {
        if (items.isEmpty() || d == 0) return
        val newSel = if (looping) ring(selected + d) else (selected + d).coerceIn(0, items.size - 1)
        val moved = if (looping) d else newSel - selected
        if (moved == 0) return
        if (backIndex >= 0) { backIndex = -1 }
        target += moved
        selected = newSel
        if (!animate) pos = target
        listener?.onSelectionChanged(newSel)
        invalidate()
    }

    fun toast(text: String, ms: Long = 4000) {
        toast = text; toastUntil = SystemClock.uptimeMillis() + ms
        invalidate()
        postDelayed({ invalidate() }, ms + 50)
    }

    // ------------------------------------------------------------------ drawing
    /** Told when a frame starts and how far from the selection the item whose art is asked for is (load order). */
    var artFrame: (() -> Unit)? = null
    var artHint: ((Float) -> Unit)? = null

    private var paintLocale: String? = null

    override fun onDraw(c: Canvas) {
        // the shapes of shared Chinese/Japanese characters follow the chosen language
        if (paintLocale != dev.imadedis.i18n.Tr.lang) {
            paintLocale = dev.imadedis.i18n.Tr.lang
            val l = dev.imadedis.i18n.Tr.locale
            for (p in listOf(titlePaint, subPaint, menuText, menuNote)) p.textLocale = l
        }
        val w = width.toFloat(); val h = height.toFloat()
        artFrame?.invoke()
        animateStep()
        if (stepShelfLine()) postInvalidateOnAnimation()

        // wallpaper, centre-cropped (never stretched)
        val wp = wallpaper
        if (wp != null) {
            val k = max(w / wp.width, h / wp.height)
            val sw = w / k; val sh = h / k
            src.set(((wp.width - sw) / 2).roundToInt(), ((wp.height - sh) / 2).roundToInt(),
                ((wp.width + sw) / 2).roundToInt(), ((wp.height + sh) / 2).roundToInt())
            dst.set(0f, 0f, w, h)
            c.drawBitmap(wp, src, dst, imgPaint)
        } else c.drawColor(Color.rgb(0x2b, 0x1a, 0x12))

        val ch = chrome
        ch?.scrim?.let { dst.set(0f, 0f, w, h * 0.26f); c.drawBitmap(it, null, dst, imgPaint) }
        val slotTop = h * (1 - 0.125f)
        if (slotted) slotBackArt?.let { dst.set(0f, slotTop, w, h); c.drawBitmap(it, null, dst, imgPaint) }

        hitRects.clear()
        if (items.isNotEmpty() && layout == Layout.GRID) drawGrid(c, w, h)
        if (items.isNotEmpty() && layout == Layout.LIST) drawList(c, w, h)
        // carts: far ones first so the focused one is drawn on top
        if (items.isNotEmpty() && slotted) {
            val spacing = w / 2.5f
            val reach = (w / 2 / spacing).toInt() + 2
            // k is a position on the shelf; with wrap it maps onto the items as a loop
            val first = if (looping) floor(pos).toInt() - reach else max(0, floor(pos).toInt() - reach)
            val last = if (looping) floor(pos).toInt() + reach + 1 else min(items.size - 1, floor(pos).toInt() + reach + 1)
            val order = (first..last).sortedByDescending { abs(it - pos) }
            // ask for the pictures nearest first, so the selected cart is loaded first
            if (artHint != null) for (k in order.asReversed()) {
                artHint?.invoke(abs(k - pos)); items[if (looping) ring(k) else k].art()
            }
            artHint?.invoke(0f)
            for (k in order) drawItem(c, k, if (looping) ring(k) else k, w, h, spacing)
        }

        if (slotted) slotFrontArt?.let { dst.set(0f, slotTop, w, h); c.drawBitmap(it, null, dst, imgPaint) }

        // title + subtitle of the selected item (the info panel shows them when it is open; the list shows its own)
        val titleAlpha = if (layout == Layout.LIST) 0 else ((1f - asideAmount(SystemClock.uptimeMillis())) * 255).roundToInt()
        items.getOrNull(selected)?.takeIf { titleAlpha > 0 }?.let { it ->
            titlePaint.alpha = titleAlpha; subPaint.alpha = titleAlpha
            titlePaint.textSize = h * 0.055f
            val t = TextUtils.ellipsize(it.title, titlePaint, w * 0.64f, TextUtils.TruncateAt.END)
            c.drawText(t, 0, t.length, w / 2, h * 0.08f + titlePaint.textSize * 0.35f, titlePaint)
            it.subtitle?.let { s ->
                subPaint.textSize = h * 0.033f
                c.drawText(s, w / 2, h * 0.155f + subPaint.textSize * 0.35f, subPaint)
            }
            var bx = w * 0.02f
            val bs = h * 0.11f
            // favourites carry a heart sticker on the cart itself (ShelfLook), not a corner badge
            if (it.completed && titleAlpha == 255) ch?.completed?.let { b -> dst.set(bx, h * 0.02f, bx + bs, h * 0.02f + bs); c.drawBitmap(b, null, dst, imgPaint) }
            titlePaint.alpha = 255; subPaint.alpha = 255
        }

        notice?.let { n ->
            val lines = n.split('\n')
            if (items.isEmpty()) {
                titlePaint.textSize = h * 0.045f
                var y = h * 0.42f
                for (line in lines) { c.drawText(line, w / 2, y, titlePaint); y += titlePaint.textSize * 1.3f }
            } else { // carts on the shelf: a smaller note in a box over the bottom, clear of them
                titlePaint.textSize = h * 0.03f
                val lh = titlePaint.textSize * 1.3f
                val bw = (lines.maxOf { titlePaint.measureText(it) } + h * 0.06f).coerceAtMost(w * 0.96f)
                val top = h * 0.985f - lines.size * lh - h * 0.03f
                c.drawRoundRect(RectF((w - bw) / 2, top, (w + bw) / 2, h * 0.985f), h * 0.015f, h * 0.015f, toastBg)
                var y = top + h * 0.015f + titlePaint.textSize
                for (line in lines) { c.drawText(line, w / 2, y, titlePaint); y += lh }
            }
        }

        menu?.let { drawMenu(c, it, w, h) }

        val tt = toast
        if (tt != null && SystemClock.uptimeMillis() < toastUntil) {
            subPaint.textSize = h * 0.032f
            subPaint.color = menuTheme.text
            val tw = min(w * 0.9f, subPaint.measureText(tt) + h * 0.06f)
            val text = TextUtils.ellipsize(tt, subPaint, tw - h * 0.06f, TextUtils.TruncateAt.END)
            dst.set((w - tw) / 2, h * 0.79f, (w + tw) / 2, h * 0.79f + h * 0.065f)
            c.drawRoundRect(dst, h * 0.015f, h * 0.015f, toastBg)
            c.drawText(text, 0, text.length, w / 2, dst.centerY() + subPaint.textSize * 0.35f, subPaint)
            subPaint.color = inkDim
        }

        val flipping = backIndex >= 0 && SystemClock.uptimeMillis() - flipStart < FLIP_MS
        val nowA = SystemClock.uptimeMillis()
        val shining = shineIndex >= 0 && nowA - shineStart < WIPE_SHINE_MS
        val asideMoving = asideStart != 0L && nowA - asideStart < FLIP_MS
        if (tear != null || flipping || shining || asideMoving || seatAnimating(nowA)) postInvalidateOnAnimation()
        if (abs(pos - target) > 0.001f) postInvalidateOnAnimation() else lastFrame = 0L
    }

    /**
     * Menu colours (Display > Menu colours). Every text/background pair is at least 4.5:1
     * (WCAG AA); "on" rows get a check mark, not just a colour.
     */
    data class MenuTheme(val id: String, val panel: Int, val row: Int, val text: Int, val dim: Int,
                         val sel: Int, val selDim: Int, val mark: Int) {
        val label: String get() = tr("theme.$id")

        companion object {
            private fun c(hex: Long) = (0xFF000000 or hex).toInt()
            val ALL = listOf(
                MenuTheme("default", c(0x201814), c(0x5A4636), c(0xF6F4EF), c(0xB9B4A8), c(0xFFFFFF), c(0xE2DCD0), c(0x8FD16A)),
                MenuTheme("contrast", c(0x000000), c(0xFFD400), c(0xFFFFFF), c(0xD6D6D6), c(0x000000), c(0x1A1A1A), c(0xFFD400)),
                MenuTheme("light", c(0xF4EFE4), c(0xD6C6A8), c(0x1A1410), c(0x4E4439), c(0x1A1410), c(0x3A3028), c(0x1E6B2E)),
                MenuTheme("blue", c(0x0E1A2E), c(0x2F5A9A), c(0xF2F6FC), c(0xB8C6DC), c(0xFFFFFF), c(0xE3EAF6), c(0x7FC4FF)),
                MenuTheme("purple", c(0x1E1230), c(0x6A3FA0), c(0xF7F2FF), c(0xC9B8E2), c(0xFFFFFF), c(0xEBE2FA), c(0xD7B8FF)),
            )
            fun byId(id: String?) = ALL.firstOrNull { it.id == id } ?: ALL[0]
        }
    }

    var menuTheme: MenuTheme = MenuTheme.ALL[0]
        set(v) {
            field = v
            panelPaint.color = (v.panel and 0x00FFFFFF) or 0xF0000000.toInt()
            rowSelPaint.color = v.row
            toastBg.color = (v.panel and 0x00FFFFFF) or 0xE0000000.toInt()
            invalidate()
        }
    /** Bigger menu text and rows (Display > Text size). */
    var largeText = false
        set(v) { field = v; invalidate() }
    private val markPath = android.graphics.Path()
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    private val dimPaint = Paint().apply { color = 0x99000000.toInt() }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF0201814.toInt() }
    private val rowSelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A4636.toInt() }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x8f, 0xd1, 0x6a) }
    private val menuText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = ink }
    private val menuNote = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = inkDim; textAlign = Paint.Align.RIGHT }

    private fun drawMenu(c: Canvas, m: Menu, w: Float, h: Float) {
        c.drawRect(0f, 0f, w, h, dimPaint)
        val th = menuTheme
        val k = if (largeText) 1.2f else 1f
        val rowH = h * 0.072f * k
        val maxRows = if (largeText) 7 else 8
        val rows = min(maxRows, m.items.size)
        val pad = h * 0.03f
        val titleH = h * 0.09f * k
        val img = m.image
        val imgSize = if (img != null) min(h * 0.46f, rows * rowH) else 0f
        val pw = if (img != null) min(w * 0.94f, h * 1.2f * k + imgSize + pad) else min(w * (if (largeText) 0.86f else 0.7f), h * 1.2f * k)
        // the footer wraps (long notes, longer languages), up to four lines
        menuNote.textSize = h * 0.028f * k
        val foot = m.footer?.let { f ->
            android.text.StaticLayout.Builder.obtain(f, 0, f.length, menuNote, max(1, (pw - pad * 2).toInt()))
                .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setMaxLines(4)
                .setEllipsize(TextUtils.TruncateAt.END).build()
        }
        val footH = if (foot != null) foot.height + h * 0.03f * k else 0f
        val ph = titleH + max(rows * rowH, imgSize) + footH + pad
        menuRect.set((w - pw) / 2, (h - ph) / 2, (w + pw) / 2, (h + ph) / 2)
        c.drawRoundRect(menuRect, h * 0.02f, h * 0.02f, panelPaint)
        menuText.textSize = h * 0.042f * k
        menuText.color = th.text
        menuText.textAlign = Paint.Align.CENTER
        val title = TextUtils.ellipsize(m.title, menuText, pw - pad * 2, TextUtils.TruncateAt.END)
        c.drawText(title, 0, title.length, w / 2, menuRect.top + titleH * 0.68f, menuText)
        menuText.textAlign = Paint.Align.LEFT
        // keep the highlighted row visible
        if (m.index < menuFirst) menuFirst = m.index
        if (m.index >= menuFirst + rows) menuFirst = m.index - rows + 1
        menuFirst = menuFirst.coerceIn(0, max(0, m.items.size - rows))
        menuRowTop = menuRect.top + titleH; menuRowH = rowH; menuRows = rows
        menuText.textSize = h * 0.036f * k
        menuNote.textSize = h * 0.028f * k
        for (r in 0 until rows) {
            val i = menuFirst + r
            val it = m.items[i]
            val top = menuRowTop + r * rowH
            val rowRight = menuRect.right - (if (img != null) imgSize + pad * 1.6f else 0f)
            if (i == m.index) { dst.set(menuRect.left + pad / 2, top, rowRight - pad / 2, top + rowH); c.drawRoundRect(dst, h * 0.012f, h * 0.012f, rowSelPaint) }
            val cy = top + rowH / 2
            val selRow = i == m.index
            if (it.checked) { // a check mark: shape as well as colour
                val mx = menuRect.left + pad * 1.3f; val ms = h * 0.013f * k
                markPath.reset(); markPath.moveTo(mx - ms, cy); markPath.lineTo(mx - ms * 0.3f, cy + ms * 0.75f); markPath.lineTo(mx + ms, cy - ms * 0.8f)
                markPaint.color = if (selRow) th.sel else th.mark; markPaint.strokeWidth = ms * 0.45f
                c.drawPath(markPath, markPaint)
            }
            val strong = if (selRow) th.sel else th.text; val soft = if (selRow) th.selDim else th.dim
            menuText.color = if (it.enabled) strong else soft
            val note = it.shownNote
            menuNote.color = if (it.values != null) strong else soft
            val noteW = note?.let { n -> menuNote.measureText(n) + pad } ?: 0f
            val text = TextUtils.ellipsize(it.text, menuText, (rowRight - menuRect.left) - pad * 3.5f - noteW, TextUtils.TruncateAt.END)
            c.drawText(text, 0, text.length, menuRect.left + pad * 2.4f, cy + menuText.textSize * 0.35f, menuText)
            note?.let { n -> c.drawText(n, rowRight - pad, cy + menuNote.textSize * 0.35f, menuNote) }
        }
        menuNote.color = th.dim
        menuText.color = th.text
        if (img != null) {
            val l = menuRect.right - pad - imgSize; val t = menuRect.top + titleH
            dst.set(l - pad * 0.3f, t - pad * 0.3f, l + imgSize + pad * 0.3f, t + imgSize + pad * 0.3f)
            c.drawRoundRect(dst, h * 0.01f, h * 0.01f, Paint().apply { color = Color.WHITE })
            dst.set(l, t, l + imgSize, t + imgSize)
            c.drawBitmap(img, null, dst, Paint().apply { isFilterBitmap = false; isAntiAlias = false }) // keep QR modules sharp
        }
        foot?.let { f ->
            menuNote.textAlign = Paint.Align.LEFT // the layout centres each line itself
            c.save(); c.translate(menuRect.left + pad, menuRect.bottom - pad / 2 - f.height - h * 0.01f * k)
            f.draw(c); c.restore()
            menuNote.textAlign = Paint.Align.RIGHT
        }
        if (m.items.size > rows) { // scroll hint
            menuNote.textAlign = Paint.Align.RIGHT
            c.drawText("${m.index + 1}/${m.items.size}", menuRect.right - pad, menuRect.top + titleH * 0.68f, menuNote)
        }
    }

    private fun drawItem(c: Canvas, k: Int, i: Int, w: Float, h: Float, spacing: Float) {
        val off = k - pos
        val now0 = SystemClock.uptimeMillis()
        val a = asideAmount(now0)
        val isSel = i == selected && abs(off) < 0.5f
        if (a >= 1f && !isSel) return
        var cx = w / 2 + off * spacing
        val focus = max(0f, 1f - abs(off))
        var scale = 1f + 0.28f * focus
        // the info panel takes the right 58%: the selected cart goes to the middle of what is left
        if (isSel && a > 0f) { cx += (w * 0.215f - cx) * a; scale *= 1f - 0.18f * a }
        val fade = if (!isSel && a > 0f) ((1f - a) * 255).roundToInt() else 255
        artHint?.invoke(abs(off))
        drawCart(c, i, cx, h * shelfLine, w * 0.33f * scale, h * 0.44f * scale, fade, w, h)
        artHint?.invoke(0f)
    }

    /**
     * One cart (or disc) standing at (cx, bottom) in a boxW x boxH box: flip to its back, jewel
     * case sizing, insert/eject (into the slot on the shelf; shrinking away in the grid and list),
     * disc spin, wipe shine and the film tear-off. `fade` < 255 draws it faded, nothing else.
     */
    private fun drawCart(c: Canvas, i: Int, cx: Float, bottom: Float, boxW: Float, boxH: Float, fade: Int, w: Float, h: Float) {
        val now = SystemClock.uptimeMillis()
        val pic = items[i].art()
        var b = (if (i == bareIndex) bareArt else null) ?: pic ?: return
        var flipX = 1f
        var onBack = false
        if (i == backIndex) {
            val p = ((now - flipStart).toFloat() / FLIP_MS).coerceIn(0f, 1f)
            val showBack = if (flipOpening) p >= 0.5f else p < 0.5f
            backArt?.invoke()?.let { if (showBack) { b = it; onBack = true } }
            flipX = abs(cos(p * PI.toFloat()))
            if (!flipOpening && p >= 1f) { backIndex = -1; flipX = 1f }
        }
        // a cased disc: fit the disc (not the case) to the box, so the case stands out round it
        val cased = items[i].cased && !onBack
        val fw = if (cased) dev.imadedis.art.ShelfLook.JEWEL_W else 1f
        val fh = if (cased) dev.imadedis.art.ShelfLook.JEWEL_H else 1f
        val k = min(boxW * fw / b.width, boxH * fh / b.height) // contain
        val dw = b.width * k; val dh = b.height * k
        val drop = if (cased) dh * (1f - 1f / fh) / 2f else 0f // disc bottom stays on the shelf line
        // Inserting: the cart goes all the way down into the slot. The front leather is open in
        // the middle down to its mouth (row 44 of 58 in slot_front_dark.png); the cart is clipped
        // there so it disappears into the opening rather than over the leather.
        val depth = seatDepth(i, now)
        if (!slotted) { drawCartAway(c, b, i, cx, bottom + drop, dw, dh, flipX, depth, fade, now); return }
        val slotTop = h * (1 - 0.125f)
        val mouth = slotTop + h * 0.125f * mouthShare
        val sink = depth * (mouth - (bottom + drop - dh) + 2f)
        // soft contact shadow on the shelf
        if (sink < 1f && fade == 255) {
            dst.set(cx - dw * 0.45f, bottom - h * 0.012f, cx + dw * 0.45f, bottom + h * 0.012f)
            c.drawOval(dst, shadowPaint)
        }
        dst.set(cx - dw / 2 * flipX, bottom + drop - dh + sink, cx + dw / 2 * flipX, bottom + drop + sink)
        if (fade < 255) { imgPaint.alpha = fade; c.drawBitmap(b, null, dst, imgPaint); imgPaint.alpha = 255; return }
        if (depth > 0f) {
            c.save()
            c.clipRect(0f, 0f, w, mouth)
            if (items[i].round) c.rotate(depth * 540f, dst.centerX(), dst.centerY())
            c.drawBitmap(b, null, dst, imgPaint)
            c.restore()
        } else c.drawBitmap(b, null, dst, imgPaint)
        if (i == shineIndex) drawShine(c, RectF(dst), now)
        tear?.takeIf { it.index == i }?.let { t ->
            dst.set(cx - dw / 2, bottom + drop - dh, cx + dw / 2, bottom + drop)
            drawTear(c, t, RectF(dst), now)
        }
    }

    /** Grid / list: no slot, so going in = shrinking toward its middle and fading; discs still turn. */
    private fun drawCartAway(c: Canvas, b: Bitmap, i: Int, cx: Float, bottom: Float, dw: Float, dh: Float, flipX: Float, depth: Float, fade: Int, now: Long) {
        val k = 1f - 0.85f * depth
        val cy = bottom - dh / 2
        dst.set(cx - dw / 2 * flipX * k, cy - dh / 2 * k, cx + dw / 2 * flipX * k, cy + dh / 2 * k)
        val alpha = (fade * (1f - depth)).roundToInt().coerceIn(0, 255)
        if (alpha <= 0) return
        imgPaint.alpha = alpha
        if (depth > 0f && items[i].round) { c.save(); c.rotate(depth * 540f, dst.centerX(), dst.centerY()); c.drawBitmap(b, null, dst, imgPaint); c.restore() }
        else c.drawBitmap(b, null, dst, imgPaint)
        imgPaint.alpha = 255
        if (fade < 255) return
        if (i == shineIndex) drawShine(c, RectF(dst), now)
        tear?.takeIf { it.index == i }?.let { t -> dst.set(cx - dw / 2, bottom - dh, cx + dw / 2, bottom); drawTear(c, t, RectF(dst), now) }
    }

    // ------------------------------------------------------------------ grid and list
    private val gridGlow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val listPanel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val listText = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun gridCols(w: Float, h: Float) = if (w > h * 1.4f) 5 else if (w > h) 4 else 3

    /** Eases `cur` toward `to` (frame-rate independent); -1 = jump. Keeps drawing while it moves. */
    private fun ease(cur: Float, to: Float): Float {
        if (cur < 0f || abs(to - cur) < 0.002f) return to
        postInvalidateOnAnimation()
        return cur + (to - cur) * 0.22f
    }

    /** The info panel (aside) takes the right of the screen: the selected cart slides to the left part, the rest fade. */
    private fun asideTarget(w: Float, h: Float) = floatArrayOf(w * 0.215f, h * shelfLine, w * 0.33f * 1.28f * 0.82f, h * 0.44f * 1.28f * 0.82f)

    private fun drawGrid(c: Canvas, w: Float, h: Float) {
        val cols = gridCols(w, h)
        val top = h * 0.2f; val bottomEdge = h * 0.985f
        val cellW = w * 0.94f / cols; val cellH = cellW * 0.86f
        val x0 = (w - cellW * cols) / 2
        val rows = (items.size + cols - 1) / cols
        val visible = (bottomEdge - top) / cellH
        val selRow = selected / cols
        val want = (selRow - (visible - 1f) / 2f).coerceIn(0f, max(0f, rows - visible))
        gridScroll = ease(gridScroll, want)
        val a = asideAmount(SystemClock.uptimeMillis())
        val firstRow = floor(gridScroll).toInt().coerceAtLeast(0)
        val lastRow = min(rows - 1, (gridScroll + visible).toInt() + 1)
        val idx = ArrayList<Int>()
        for (r in firstRow..lastRow) for (col in 0 until cols) { val i = r * cols + col; if (i < items.size) idx += i }
        // pictures nearest the selection first
        if (artHint != null) for (i in idx.sortedBy { abs(it - selected) }) { artHint?.invoke(abs(i - selected) / cols.toFloat()); items[i].art() }
        artHint?.invoke(0f)
        c.save(); c.clipRect(0f, top - cellH * 0.12f, w, h)
        for (i in idx.sortedBy { if (it == selected) 1 else 0 }) { // the selected one last, on top
            val r = i / cols; val col = i % cols
            var cx = x0 + (col + 0.5f) * cellW
            var bottom = top + (r - gridScroll + 1f) * cellH - cellH * 0.08f
            val sel = i == selected
            var bw = cellW * 0.84f * (if (sel) 1.12f else 1f); var bh = cellH * 0.84f * (if (sel) 1.12f else 1f)
            if (sel && a > 0f) { val t = asideTarget(w, h); cx += (t[0] - cx) * a; bottom += (t[1] - bottom) * a; bw += (t[2] - bw) * a; bh += (t[3] - bh) * a }
            val fade = if (!sel && a > 0f) ((1f - a) * 255).roundToInt() else 255
            if (fade <= 0) continue
            if (sel && a < 1f) { // a soft glow behind the selection, in the menu colour
                gridGlow.color = menuTheme.row; gridGlow.alpha = ((1f - a) * 170).roundToInt()
                val g = RectF(cx - cellW * 0.5f, bottom - cellH * 0.98f, cx + cellW * 0.5f, bottom + cellH * 0.06f)
                c.drawRoundRect(g, h * 0.02f, h * 0.02f, gridGlow)
            }
            drawCart(c, i, cx, bottom, bw, bh, fade, w, h)
            hitRects += i to RectF(x0 + col * cellW, bottom - cellH * 0.92f, x0 + (col + 1) * cellW, bottom + cellH * 0.08f)
        }
        c.restore()
    }

    private fun drawList(c: Canvas, w: Float, h: Float) {
        val a = asideAmount(SystemClock.uptimeMillis())
        val rowH = h * 0.072f
        val px = w * 0.04f; val pw = w * 0.5f; val top = h * 0.06f; val bot = h * 0.94f
        // the selection stays in the middle, except near the ends: the list starts at the top and stops at the bottom
        val half = ((bot - top) / rowH - 1f) / 2f
        val wantRow = if (items.size <= half * 2 + 1) half else selected.toFloat().coerceIn(half, max(half, items.size - 1 - half))
        listScroll = ease(listScroll, wantRow)
        val listAlpha = ((1f - a) * 255).roundToInt()
        if (listAlpha > 0) {
            listPanel.color = menuTheme.panel; listPanel.alpha = (listAlpha * 0.82f).roundToInt()
            c.drawRoundRect(RectF(px, top, px + pw, bot), h * 0.02f, h * 0.02f, listPanel)
            c.save(); c.clipRect(px, top + h * 0.01f, px + pw, bot - h * 0.01f)
            val mid = (top + bot) / 2
            val first = max(0, floor(listScroll - (mid - top) / rowH).toInt() - 1)
            val last = min(items.size - 1, (listScroll + (bot - mid) / rowH).toInt() + 1)
            listText.textSize = rowH * 0.46f; listText.typeface = font
            for (i in first..last) {
                val y = mid + (i - listScroll) * rowH
                val r = RectF(px + h * 0.012f, y - rowH / 2 + 2, px + pw - h * 0.012f, y + rowH / 2 - 2)
                if (i == selected) { listPanel.color = menuTheme.row; listPanel.alpha = listAlpha; c.drawRoundRect(r, h * 0.012f, h * 0.012f, listPanel) }
                listText.color = if (i == selected) menuTheme.sel else menuTheme.text; listText.alpha = listAlpha
                val mark = if (items[i].favorite) "\u2665 " else ""
                val t = TextUtils.ellipsize(mark + items[i].title, TextPaint(listText), pw - h * 0.06f, TextUtils.TruncateAt.END)
                c.drawText(t, 0, t.length, px + h * 0.03f, y + listText.textSize * 0.36f, listText)
                hitRects += i to r
            }
            c.restore()
        }
        // the selected cart, big, on the right (its art is asked for first)
        artHint?.invoke(0f)
        val sel = selected
        var cx = w * 0.775f; var bottom = h * 0.8f; var bw = w * 0.38f; var bh = h * 0.6f
        if (a > 0f) { val t = asideTarget(w, h); cx += (t[0] - cx) * a; bottom += (t[1] - bottom) * a; bw += (t[2] - bw) * a; bh += (t[3] - bh) * a }
        drawCart(c, sel, cx, bottom, bw, bh, 255, w, h)
        hitRects += sel to RectF(cx - bw / 2, bottom - bh, cx + bw / 2, bottom)
        items.getOrNull(sel)?.subtitle?.takeIf { a < 1f }?.let { sub ->
            subPaint.textSize = h * 0.033f; subPaint.alpha = ((1f - a) * 255).roundToInt()
            val t = TextUtils.ellipsize(sub, subPaint, w * 0.42f, TextUtils.TruncateAt.END)
            c.drawText(t, 0, t.length, cx, bottom + h * 0.075f, subPaint)
            subPaint.alpha = 255
        }
        // nearby pictures load next, so moving through the list stays quick
        if (artHint != null) for (d in 1..4) for (i in listOf(sel - d, sel + d)) if (i in items.indices) { artHint?.invoke(d.toFloat()); items[i].art() }
        artHint?.invoke(0f)
    }

    /** Fragile's draw_wipe: three soft white bands sweep left to right over the cart. */
    private fun drawShine(c: Canvas, r: RectF, now: Long) {
        val t = ((now - shineStart).toFloat() / WIPE_SHINE_MS).coerceIn(0f, 1f)
        if (t >= 1f) { shineIndex = -1; return }
        fun ease(x: Float) = x * x * x * (x * (x * 6f - 15f) + 10f)
        val w = r.width(); val h = r.height()
        val band = w * 0.16f; val inset = h * 0.06f
        val centre = r.left - band + (w + 2 * band) * ease(t)
        val fade = min(1f - t, t * 4f).coerceIn(0f, 1f)
        for ((k, alpha) in listOf(-1f to 0.10f, 0f to 0.28f, 1f to 0.10f)) {
            val left = max(centre + k * band / 3 - band / 6, r.left + inset)
            val right = min(centre + k * band / 3 + band / 6, r.right - inset)
            if (right <= left) continue
            shinePaint.color = Color.argb((alpha * fade * 255).roundToInt(), 255, 255, 255)
            c.drawRect(left, r.top + inset, right, r.bottom - inset, shinePaint)
        }
    }

    private val tearPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val tearPath = android.graphics.Path()

    /** Fragile's draw_tear: two halves of film swing out from the bottom corners, drift and fade. */
    private fun drawTear(c: Canvas, t: Tear, r: RectF, now: Long) {
        val u = ((now - t.start).toFloat() / TEAR_MS).coerceIn(0f, 1f)
        fun ease(x: Float) = x * x * x * (x * (x * 6f - 15f) + 10f)
        fun jag(i: Int): Float {
            val n = java.lang.Long.rotateLeft(t.seed, i * 7) xor (i.toLong() * -0x61c8864680b583ebL)
            return 0.5f + java.lang.Long.remainderUnsigned(n ushr 20, 1000L) / 1000f * 0.10f - 0.05f
        }
        val open = ease(min(u / 0.75f, 1f))
        val away = ease(((u - 0.2f) / 0.8f).coerceIn(0f, 1f))
        val alpha = (1f - ((u - 0.45f) / 0.55f).coerceIn(0f, 1f).pow(2)).coerceIn(0f, 1f)
        val w = r.width(); val h = r.height()
        tearPaint.alpha = (alpha * 255).roundToInt()
        for (side in floatArrayOf(-1f, 1f)) {
            val px = if (side < 0) r.left else r.right
            val py = r.bottom
            tearPath.reset()
            // this half's outline: its outer edge, then the jagged seam strip by strip
            val outer = if (side < 0) r.left else r.right
            tearPath.moveTo(outer, r.top)
            for (i in 0 until TEAR_STRIPS) {
                val x = r.left + w * jag(i)
                tearPath.lineTo(x, r.top + h * i / TEAR_STRIPS)
                tearPath.lineTo(x, r.top + h * (i + 1) / TEAR_STRIPS)
            }
            tearPath.lineTo(outer, r.bottom)
            tearPath.close()
            c.save()
            c.translate(side * away * w * 0.22f, away * away * h * 0.10f)
            c.rotate(Math.toDegrees((side * open * 0.62f).toDouble()).toFloat(), px, py)
            c.clipPath(tearPath)
            c.drawBitmap(t.film, null, r, tearPaint)
            c.restore()
        }
        if (u >= 1f) { tear = null; t.done() }
    }

    /** At rest, bring the virtual position back onto the real items (numbers stay small). */
    private fun normalise() {
        if (!looping) return
        val shift = target.roundToInt() - selected
        if (shift != 0) { target -= shift; pos -= shift }
    }

    /** Frame-rate independent ease toward the selection. */
    private fun animateStep() {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 16f else (now - lastFrame).coerceIn(1, 64).toFloat()
        lastFrame = now
        val d = target - pos
        if (abs(d) < 0.002f) { pos = target; normalise(); return }
        // keep up during fast scrolling: never trail more than 1.5 items
        if (d > 1.5f) pos = target - 1.5f else if (d < -1.5f) pos = target + 1.5f
        pos += (target - pos) * (1f - exp(-dt / 70f))
    }

    // ------------------------------------------------------------------ input
    private fun stepValue(m: Menu, dir: Int) {
        val it = m.items[m.index]
        val v = it.values ?: return
        if (!it.enabled || v.isEmpty()) return
        it.valueIndex = (it.valueIndex + dir + v.size) % v.size
        invalidate()
        listener?.onMenuValue(m, m.index)
    }

    private var startHeld = false
    private var startCombo = false

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_START && startHeld) {
            startHeld = false
            if (!startCombo && menu == null) { if (backIndex >= 0 && flipOpening) closeBack(); listener?.onStartMenu() }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            wipeHold?.let { removeCallbacks(it); wipeHold = null; listener?.onBack(); return true }
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        menu?.let { m ->
            when (keyCode) {
                // menus wrap: down on the last row goes to the top, up on the first to the bottom
                KeyEvent.KEYCODE_DPAD_UP -> { m.index = if (m.index <= 0) m.items.size - 1 else m.index - 1; invalidate() }
                KeyEvent.KEYCODE_DPAD_DOWN -> { m.index = if (m.index >= m.items.size - 1) 0 else m.index + 1; invalidate() }
                KeyEvent.KEYCODE_DPAD_LEFT -> stepValue(m, -1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> stepValue(m, 1)
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                    if (event.repeatCount == 0) { if (m.items[m.index].values != null) stepValue(m, 1) else listener?.onMenuPick(m, m.index) }
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE ->
                    if (event.repeatCount == 0) { val b = m.back; menu = null; b?.invoke() }
                KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_START ->
                    if (event.repeatCount == 0) menu = null
                KeyEvent.KEYCODE_HOME -> return super.onKeyDown(keyCode, event)
            }
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_X -> {
                if (event.repeatCount == 0 && items.isNotEmpty()) listener?.onOptions(selected); return true
            }
            // Shelf: left/right move, up/down jump by letter, L2/R2 by 10. Grid: the d-pad moves in
            // two directions, L2/R2 jump by letter. List: up/down move, left/right jump by letter, L2/R2 by 10.
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val d = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                if (layout == Layout.LIST) { if (items.isNotEmpty() && backIndex < 0) listener?.onLetter(d) } else selectBy(d)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val dir = if (keyCode == KeyEvent.KEYCODE_DPAD_UP) 1 else -1
                when {
                    startHeld -> { startCombo = true; listener?.onBrightness(dir) }
                    layout == Layout.GRID -> { val n = selected - dir * gridCols(width.toFloat(), height.toFloat()); if (n in items.indices) select(n) }
                    layout == Layout.LIST -> selectBy(-dir)
                    items.isNotEmpty() && backIndex < 0 -> listener?.onLetter(dir)
                }
                return true
            }
            KeyEvent.KEYCODE_BUTTON_L1 -> { listener?.onJump(-1); return true }
            KeyEvent.KEYCODE_BUTTON_R1 -> { listener?.onJump(1); return true }
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_PAGE_UP -> { if (layout == Layout.GRID) listener?.onLetter(-1) else selectBy(-10); return true }
            KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_PAGE_DOWN -> { if (layout == Layout.GRID) listener?.onLetter(1) else selectBy(10); return true }
            KeyEvent.KEYCODE_MOVE_HOME -> { select(0); return true }
            KeyEvent.KEYCODE_MOVE_END -> { select(items.size - 1); return true }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount == 0 && items.isNotEmpty()) listener?.onActivate(selected); return true
            }
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (event.repeatCount != 0) return true
                when {
                    backIndex >= 0 && flipOpening -> closeBack()
                    keyCode == KeyEvent.KEYCODE_BUTTON_B && items.isNotEmpty() && listener?.canWipe(selected) == true -> {
                        // hold to wipe; a short press still means back (decided on release)
                        val idx = selected
                        val r = Runnable { wipeHold = null; listener?.onWipe(idx) }
                        wipeHold = r
                        postDelayed(r, WIPE_HOLD_MS)
                    }
                    else -> listener?.onBack()
                }
                return true
            }
            KeyEvent.KEYCODE_BUTTON_Y -> {
                if (event.repeatCount == 0 && items.isNotEmpty()) listener?.onFavorite(selected); return true
            }
            KeyEvent.KEYCODE_BUTTON_START -> {
                // held with up/down it changes the brightness; the menu opens on release otherwise
                if (event.repeatCount == 0) { startHeld = true; startCombo = false }
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (event.repeatCount == 0) { if (backIndex >= 0 && flipOpening) closeBack(); listener?.onStartMenu() }
                return true
            }
            KeyEvent.KEYCODE_BUTTON_SELECT -> {
                if (event.repeatCount == 0) {
                    if (backIndex >= 0 && flipOpening) closeBack() else listener?.onSelectButton(if (items.isEmpty()) -1 else selected)
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private var dragStartPos = 0f
    private var dragging = false
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { dragStartPos = pos; dragging = false; return true }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (items.isEmpty() || e1 == null || !slotted) return false
            dragging = true
            val spacing = width / 2.5f
            pos = dragStartPos - (e2.x - e1.x) / spacing
            if (!looping) pos = pos.coerceIn(0f, (items.size - 1).toFloat())
            target = pos.roundToInt().toFloat()
            val near = if (looping) ring(pos.roundToInt()) else pos.roundToInt()
            if (near != selected) { selected = near; listener?.onSelectionChanged(near) }
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (items.isEmpty()) return false
            if (!slotted) { // grid / list: a flick up or down moves a few rows
                val rows = (-vy / (height * 0.9f)).roundToInt().coerceIn(-6, 6)
                if (rows != 0) select(selected + rows * (if (layout == Layout.GRID) gridCols(width.toFloat(), height.toFloat()) else 3))
                return true
            }
            val spacing = width / 2.5f
            val extra = (-vx / spacing * 0.25f)
            selectBy((pos + extra).roundToInt() - target.roundToInt())
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!slotted) { hitAt(e.x, e.y)?.let { if (it == selected) listener?.onFavorite(selected) }; return }
            if (items.isEmpty() || dragging || e.y > height * 0.875f || e.y < height * 0.2f) return
            val k = (pos + (e.x - width / 2f) / (width / 2.5f)).roundToInt()
            if (k == target.roundToInt()) listener?.onFavorite(selected)
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (items.isEmpty()) { listener?.onMenu(); return true }
            if (!slotted) { // grid / list: tap picks, tap again plays
                val i = hitAt(e.x, e.y) ?: return false
                if (i == selected) listener?.onActivate(selected) else select(i)
                return true
            }
            if (e.y > height * 0.875f || e.y < height * 0.2f) return false
            val spacing = width / 2.5f
            val k = (pos + (e.x - width / 2f) / spacing).roundToInt()
            val d = k - target.roundToInt()
            if (d == 0) listener?.onActivate(selected) else selectBy(d)
            return true
        }
    })

    private fun hitAt(x: Float, y: Float): Int? = hitRects.lastOrNull { it.second.contains(x, y) }?.first

    override fun onTouchEvent(e: MotionEvent): Boolean {
        menu?.let { m ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                if (!menuRect.contains(e.x, e.y)) menu = null
                else {
                    val r = ((e.y - menuRowTop) / menuRowH).toInt()
                    if (e.y >= menuRowTop && r in 0 until menuRows) {
                        m.index = menuFirst + r; invalidate()
                        if (m.items[m.index].values != null) stepValue(m, 1) else listener?.onMenuPick(m, m.index)
                    }
                }
            }
            return true
        }
        val handled = gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (dragging) { dragging = false; lastFrame = 0L; invalidate() } // ease into the nearest slot
        }
        return handled || super.onTouchEvent(e)
    }
}
