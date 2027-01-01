package dev.imadedis.baseos

import dev.imadedis.i18n.tr

/**
 * Menus over the shelf, like Android's (ShelfView.Menu): a title, rows (a row with `values` is a
 * setting: left/right or A step through them), an optional note at the bottom. Up/down move and
 * wrap, A chooses, B goes back (or closes), M closes. Colours from the chosen menu theme.
 */
class MenuItem(val label: String, val note: String? = null, val values: List<String>? = null, var index: Int = 0,
               val id: String = label, val enabled: Boolean = true,
               /** A note too long for the row's right side: shown below the menu while selected, as a setting's. */
               val noteBelow: Boolean = false) {
    val footNote: Boolean get() = values != null || noteBelow
}

class Menu(val title: String, val items: List<MenuItem>, val foot: String? = null, var sel: Int = 0,
           val tag: String = "", val back: (() -> Unit)? = null) {
    /** The first row shown (-1 = not drawn yet): moves only when the selection leaves the rows shown, so a row under the mouse stays put. */
    var top = -1
}

/** Android's five menu themes (ShelfView.MenuTheme), every text/background pair at least 4.5:1. */
class MenuTheme(val id: String, val panel: Int, val row: Int, val text: Int, val dim: Int, val sel: Int, val selDim: Int, val mark: Int) {
    val label get() = tr("theme.$id")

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

/** Draws a menu centred on the 720 x 480 screen. */
class MenuView(private val gfx: Gfx, private val text: TextTex) {
    /** Display > Menu text size: Large = x1.2, seven rows (settings.json largeText, as on Android). */
    var large = false
    /** Where the last draw put the panel and each row (for the mouse): x, y, w, h. */
    private var panel = FloatArray(4)
    private val rowRects = ArrayList<Pair<Int, FloatArray>>()
    fun rowAt(x: Float, y: Float): Int? = rowRects.firstOrNull { (_, r) -> x >= r[0] && x < r[0] + r[2] && y >= r[1] && y < r[1] + r[3] }?.first
    fun inPanel(x: Float, y: Float) = x >= panel[0] && x < panel[0] + panel[2] && y >= panel[1] && y < panel[1] + panel[3]
    /** A click on a setting row's value (the right part): its left half steps back, its right half forward; null = elsewhere on the row. */
    fun valueStep(x: Float): Int? = when {
        x < panel[0] + panel[2] * 0.6f -> null
        x < panel[0] + panel[2] * 0.8f -> -1
        else -> 1
    }
    fun draw(m: Menu, t: MenuTheme, w: Int, h: Int) {
        rowRects.clear()
        gfx.rect(0f, 0f, w.toFloat(), h.toFloat(), 0x99000000.toInt())
        val z = if (large) 1.2f else 1f
        val rowH = 34f * z; val rows = minOf(m.items.size, if (large) 7 else 9)
        val pw = w * 0.80f
        val titleH = 46f * z
        // a setting row's explanation (its note; the value takes the row's right side) shows below while it is selected;
        // room for the longest one, so the panel keeps its size as the selection moves
        // line breaks in the text are kept; five lines at most
        fun wrapFoot(s: String?) = s?.split('\n')?.flatMap { p -> text.wrap(p, 14f, (pw - 40).toInt(), 5) }?.take(5).orEmpty()
        val footLines = wrapFoot(m.foot ?: m.items.getOrNull(m.sel)?.takeIf { it.footNote }?.note)
        val footRoom = if (m.foot != null) footLines.size else m.items.filter { it.footNote && it.note != null }.maxOfOrNull { wrapFoot(it.note).size } ?: 0
        val footH = if (footRoom > 0) 14f + footRoom * 19f else 10f
        val ph = titleH + rows * rowH + footH + 8f
        val px = (w - pw) / 2; val py = (h - ph) / 2
        panel = floatArrayOf(px, py, pw, ph)
        gfx.rect(px, py, pw, ph, (t.panel and 0x00FFFFFF) or 0xF0000000.toInt())
        text.get(m.title, 21f * z, color = t.text, shadow = false, maxW = (pw - 40).toInt())?.let { gfx.draw(it, (w - it.w) / 2f, py + (titleH - it.h) / 2f, it.w.toFloat(), it.h.toFloat()) }
        val maxTop = maxOf(0, m.items.size - rows)
        m.top = when {
            m.top < 0 -> m.sel - rows / 2 // first draw: the selection in the middle
            m.sel < m.top -> m.sel
            m.sel >= m.top + rows -> m.sel - rows + 1
            else -> m.top
        }.coerceIn(0, maxTop)
        val first = m.top
        for (r in 0 until rows) {
            val i = first + r
            val it = m.items.getOrNull(i) ?: break
            val y = py + titleH + r * rowH
            val selected = i == m.sel
            rowRects += i to floatArrayOf(px + 8, y, pw - 16, rowH)
            if (selected) gfx.rect(px + 8, y + 2, pw - 16, rowH - 4, t.row)
            val main = if (!it.enabled) t.dim else if (selected) t.sel else t.text
            val sub = if (selected) t.selDim else t.dim
            val right = it.values?.let { v -> "‹  ${v.getOrNull(it.index) ?: ""}  ›" } ?: it.note?.takeIf { _ -> !it.noteBelow }
            // the value first; the label gets the rest of the row (they overlapped on narrow screens)
            val rightW = right?.let { s ->
                text.get(s, 15f * z, color = sub, shadow = false, maxW = (pw * 0.40f).toInt())?.also { tx -> gfx.draw(tx, px + pw - 24 - tx.w, y + (rowH - tx.h) / 2f, tx.w.toFloat(), tx.h.toFloat()) }?.w
            } ?: 0
            text.get(it.label, 17f * z, color = main, shadow = false, maxW = (pw - 48 - rightW - 16).toInt().coerceAtLeast(40))?.let { tx -> gfx.draw(tx, px + 24, y + (rowH - tx.h) / 2f, tx.w.toFloat(), tx.h.toFloat()) }
        }
        if (m.items.size > rows) text.get("${m.sel + 1}/${m.items.size}", 13f, color = t.dim, shadow = false)?.let { gfx.draw(it, px + pw - 20 - it.w, py + 14, it.w.toFloat(), it.h.toFloat()) }
        footLines.forEachIndexed { i, f ->
            text.get(f, 14f, color = t.dim, shadow = false, maxW = (pw - 40).toInt())?.let { gfx.draw(it, (w - it.w) / 2f, py + ph - footH + 4 + i * 19f, it.w.toFloat(), it.h.toFloat()) }
        }
    }
}
