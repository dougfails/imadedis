package dev.imadedis.baseos

import dev.imadedis.i18n.tr
import dev.imadedis.image.Image
import dev.imadedis.image.Scale
import dev.imadedis.io.File
import dev.imadedis.library.Game
import dev.imadedis.library.ShelfLife
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Game info beside the cart (as Android's GameInfo): the name, a picture (box art, screenshots ...;
 * left / right, L1 / R1), the facts (released, developer, publisher, genre, players, rating, play
 * time) and the description (up / down scrolls). A opens the manual, B / X / Select close.
 * Pictures are decoded on the background worker; `post` hands the texture back to the main loop.
 */
class GameInfoView(
    val game: Game, private val gfx: Gfx, private val text: TextTex, private val playSecs: Long,
    private val runInBackground: (() -> Unit) -> Unit, private val post: (() -> Unit) -> Unit,
    private val theme: () -> MenuTheme,
) {
    private val pictures: List<Pair<String, File>> = KINDS.mapNotNull { k -> game.media[k]?.takeIf { it.isFile }?.let { k to it } }
    private var at = 0
    private var pic: Gfx.Texture? = null
    private var picFor = -1
    private var scroll = 0
    private val facts: List<String>
    private val descText: String
    /** The description wrapped to the panel's width (worked out again if the width changes: the desktop's panel is narrower than the RG SP's). */
    private var desc: List<String> = emptyList()
    private var descW = -1
    private fun wrapDesc(w: Float) {
        val px = (w - 28).toInt()
        if (px == descW) return
        descW = px
        desc = descText.split('\n').flatMap { p -> if (p.isBlank()) listOf("") else text.wrap(p.trim(), DESC_PX, px, 99) }
    }

    init {
        val m = game.meta
        val date = dev.imadedis.i18n.Dates.esde(m["releasedate"])
        val rating = m["rating"]?.toDoubleOrNull()?.let { r -> val stars = (r * 5).roundToInt().coerceIn(0, 5); "★".repeat(stars) + "☆".repeat(5 - stars) }
        facts = listOfNotNull(
            date?.let { tr("info.released", "v" to it) }, m["developer"]?.let { tr("info.developer", "v" to it) },
            m["publisher"]?.let { tr("info.publisher", "v" to it) }, m["genre"]?.let { tr("info.genre", "v" to it) },
            m["players"]?.let { tr("info.players", "v" to it) }, rating?.let { tr("info.rating", "v" to it) },
            if (playSecs > 0) tr("ui.played_time", "time" to ShelfLife.playTimeText(playSecs)) else null,
        )
        descText = (m["desc"]?.takeIf { it.isNotBlank() } ?: if (facts.isEmpty()) tr("info.no_details") else "")
            .replace("&quot;", "\"").replace("&amp;", "&").replace("&#039;", "'")
        wrapDesc(W_PANEL)
        loadPicture()
    }

    val hasManual get() = game.media["manuals"]?.isFile == true

    private fun loadPicture() {
        val i = at; val f = pictures.getOrNull(i)?.second ?: return
        runInBackground {
            val img = try { Image.decode(f.readBytes(), 400)?.let { fit(it, 400) } } catch (_: Throwable) { null }
            post { if (at == i && img != null) { pic?.let { gfx.delete(it) }; pic = gfx.texture(img); picFor = i } }
        }
    }

    private fun fit(img: Image, side: Int): Image {
        val k = side.toFloat() / max(img.w, img.h)
        return if (k >= 1f) img else Scale.to(img, max(1, (img.w * k).toInt()), max(1, (img.h * k).toInt()))
    }

    /** True when the key was used; `close` / `manual` are asked for through the callbacks. */
    fun key(b: Input.Button, close: () -> Unit, manual: () -> Unit) {
        when (b) {
            Input.Button.LEFT, Input.Button.L1 -> if (pictures.size > 1) { at = (at - 1 + pictures.size) % pictures.size; loadPicture() }
            Input.Button.RIGHT, Input.Button.R1 -> if (pictures.size > 1) { at = (at + 1) % pictures.size; loadPicture() }
            Input.Button.UP -> scroll = max(0, scroll - 3)
            Input.Button.DOWN -> scroll = min(max(0, desc.size - 6), scroll + 3)
            Input.Button.A -> if (hasManual) manual()
            Input.Button.B, Input.Button.X, Input.Button.SELECT -> close()
            else -> {}
        }
    }

    /** The panel at (x, y), `alpha` while it slides in or out. */
    fun draw(x: Float, y: Float, w: Float, h: Float, alpha: Float) {
        val t = theme()
        wrapDesc(w)
        gfx.rect(x, y, w, h, ((alpha * 0.93f * 255).toInt() shl 24) or (t.panel and 0xffffff))
        var cy = y + 12
        text.get(game.name, 20f, color = t.text, shadow = false, maxW = (w - 24).toInt())?.let { gfx.draw(it, x + 12, cy, it.w.toFloat(), it.h.toFloat(), alpha); cy += it.h + 8 }
        // the picture on the left, the facts beside it
        val ps = 150f
        val p = pic?.takeIf { picFor == at }
        if (pictures.isNotEmpty()) {
            if (p != null) { val k = min(ps / p.w, ps / p.h); gfx.draw(p, x + 12 + (ps - p.w * k) / 2, cy + (ps - p.h * k) / 2, p.w * k, p.h * k, alpha) }
            if (pictures.size > 1) text.get("${at + 1}/${pictures.size}  ${tr("media." + pictures[at].first)}", 12f, color = t.dim, shadow = false, maxW = ps.toInt())
                ?.let { gfx.draw(it, x + 12, cy + ps + 2, it.w.toFloat(), it.h.toFloat(), alpha) }
        }
        val fx = x + (if (pictures.isNotEmpty()) 12 + ps + 12 else 12f)
        var fy = cy
        for (f in facts) text.get(f, 14.5f, color = t.text, shadow = false, maxW = (x + w - fx - 10).toInt())?.let { gfx.draw(it, fx, fy, it.w.toFloat(), it.h.toFloat(), alpha); fy += it.h + 3 }
        cy = max(fy, if (pictures.isNotEmpty()) cy + ps + 18 else cy) + 6
        // the description, scrolled
        val lineH = DESC_PX * 1.35f
        val bottom = y + h - 30
        var ly = cy
        for (line in desc.drop(scroll)) {
            if (ly + lineH > bottom) break
            if (line.isNotEmpty()) text.get(line, DESC_PX, color = t.text, shadow = false)?.let { gfx.draw(it, x + 14, ly, it.w.toFloat(), it.h.toFloat(), alpha) }
            ly += lineH
        }
        val hints = listOfNotNull(if (hasManual) tr("info.hint_manual") else null, if (pictures.size > 1) tr("info.hint_pictures") else null,
            if (desc.size > 6) tr("info.hint_scroll") else null, tr("info.hint_back")).joinToString("   ")
        text.get(hints, 12.5f, color = t.dim, shadow = false, maxW = (w - 20).toInt())?.let { gfx.draw(it, x + (w - it.w) / 2, y + h - 22, it.w.toFloat(), it.h.toFloat(), alpha) }
    }

    fun release() { pic?.let { gfx.delete(it) }; pic = null }

    companion object {
        val KINDS = listOf("covers", "backcovers", "3dboxes", "miximages", "titlescreens", "screenshots", "fanart", "physicalmedia")
        const val DESC_PX = 13.5f
        /** The panel's width on the 720 px screen (the right 58%). */
        const val W_PANEL = 720 * 0.58f
    }
}

/**
 * A game's manual (PDF, by PDFium): the whole page first; A zooms to the page's width (up / down
 * scroll); left / right turn pages (a two-page scan zoomed in shows each half first), L1 / R1 jump
 * five; B closes. Pages are drawn on the background worker at the size shown.
 */
class ManualView(private val file: File, private val gfx: Gfx, private val text: TextTex,
                 private val runInBackground: (() -> Unit) -> Unit, private val post: (() -> Unit) -> Unit) {
    private var doc: Pdf.Doc? = null
    var failed = false; private set
    private var page = 0
    private var zoom = false
    /** A two-page scan zoomed in: which half (0 left, 1 right). */
    private var half = 0
    private var scrollY = 0f
    private var tex: Gfx.Texture? = null
    private var texFor = ""
    private var wide = false

    init {
        runInBackground {
            val d = try { Pdf.open(file.path) } catch (_: Throwable) { null }
            post { if (d == null || d.pages == 0) failed = true else { doc = d; draw() } }
        }
    }

    private fun want() = "$page:$zoom:$half"

    private fun draw() {
        val d = doc ?: return
        val key = want(); val p = page; val z = zoom; val hf = half
        runInBackground {
            val size = Pdf.size(d, p) ?: return@runInBackground
            val isWide = size.first > size.second * 1.25f
            // the whole page fits 720 x 480; zoomed, the page (or its half) is 720 wide
            val img = if (!z) { val k = min(SW / size.first, SH / size.second); Pdf.draw(d, p, (size.first * k).toInt(), (size.second * k).toInt()) }
                else {
                    val k = SW / (if (isWide) size.first / 2 else size.first)
                    val full = Pdf.draw(d, p, (size.first * k).toInt().coerceAtMost(2048), (size.second * k).toInt().coerceAtMost(2048))
                    if (full != null && isWide) full.crop(if (hf == 0) 0 else full.w / 2, 0, full.w / 2, full.h) else full
                }
            post {
                if (want() != key || img == null) return@post
                wide = isWide
                tex?.let { gfx.delete(it) }; tex = gfx.texture(img); texFor = key; scrollY = 0f
            }
        }
    }

    fun key(b: Input.Button, close: () -> Unit) {
        val n = doc?.pages ?: 0
        when (b) {
            Input.Button.B, Input.Button.SELECT -> close()
            Input.Button.A -> { zoom = !zoom; half = 0; draw() }
            Input.Button.RIGHT -> if (zoom && wide && half == 0) { half = 1; draw() } else if (page < n - 1) { page++; half = 0; draw() }
            Input.Button.LEFT -> if (zoom && wide && half == 1) { half = 0; draw() } else if (page > 0) { page--; half = if (zoom && wide) 1 else 0; draw() }
            Input.Button.R1 -> if (page < n - 1) { page = min(n - 1, page + 5); half = 0; draw() }
            Input.Button.L1 -> if (page > 0) { page = max(0, page - 5); half = 0; draw() }
            Input.Button.UP -> scrollY = max(0f, scrollY - SH / 3)
            Input.Button.DOWN -> tex?.let { t -> scrollY = min(max(0f, t.h - SH), scrollY + SH / 3) }
            else -> {}
        }
    }

    fun draw(theme: MenuTheme) {
        gfx.rect(0f, 0f, SW, SH, 0xff101012.toInt())
        if (failed) {
            text.get(tr("manual.unreadable"), 18f, maxW = 680)?.let { gfx.draw(it, (SW - it.w) / 2, SH / 2 - it.h / 2, it.w.toFloat(), it.h.toFloat()) }
            return
        }
        tex?.let { t -> gfx.draw(t, (SW - t.w) / 2, if (t.h <= SH) (SH - t.h) / 2 else -scrollY, t.w.toFloat(), t.h.toFloat()) }
        doc?.let { d ->
            val status = tr("manual.status", "page" to page + 1, "pages" to d.pages) + "     " + tr("manual.hint")
            text.get(status, 12.5f, color = theme.text, maxW = 700)?.let { s ->
                gfx.rect(0f, SH - s.h - 8, SW, s.h + 8f, 0xb0000000.toInt())
                gfx.draw(s, (SW - s.w) / 2, SH - s.h - 4, s.w.toFloat(), s.h.toFloat())
            }
        }
    }

    fun release() { tex?.let { gfx.delete(it) }; tex = null; doc?.let { Pdf.close(it) }; doc = null }

    companion object { private const val SW = 720f; private const val SH = 480f }
}
