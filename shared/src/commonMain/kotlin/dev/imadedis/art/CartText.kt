package dev.imadedis.art

import dev.imadedis.image.Image
import kotlin.math.max

/**
 * Text drawing the platform supplies (FreeType on BaseOS; Android has its own Canvas code).
 * Fonts by name: "label" (theme/label.ttf, carts and menus) and "hand" (theme/NoSmear.ttf,
 * the hand-written play-time sticker). Sizes in pixels.
 */
interface Fonts {
    /** Ascent (above the baseline, positive) and descent (below, positive) at this size. */
    fun metrics(font: String, px: Float): Pair<Float, Float>
    fun measure(font: String, text: String, px: Float): Float
    /** Adds the text's coverage (0..255, max-blended) into `into` (w x h), left edge `x`, baseline `y`. */
    fun draw(font: String, text: String, px: Float, x: Float, y: Float, into: IntArray, w: Int, h: Int)
}

/** The texts drawn on carts and boards, shared by every platform that uses [Fonts]. */
object CartText {
    /** Price-sticker text for ShelfLook: centred in the box, in the label font, as coverage 0..255. */
    fun priceCoverage(fonts: Fonts, w: Int, h: Int, text: String, px: Float): IntArray {
        if (w <= 0 || h <= 0) return IntArray(0)
        val out = IntArray(w * h)
        val (asc, desc) = fonts.metrics("label", px)
        val tw = fonts.measure("label", text, px)
        fonts.draw("label", text, px, (w - tw) / 2f, (h - (asc + desc)) / 2f + asc, out, w, h)
        return out
    }

    /**
     * The label for a game without a picture: its name in light capitals-or-not on dark paper,
     * word-wrapped and centred, shrunk until the longest word fits and the lines fit (up to 4,
     * the last ending in "..." when it doesn't). 320 x 320, the margin wider for discs.
     */
    fun nameLabel(fonts: Fonts, name: String, disc: Boolean): Image {
        val size = 320
        val img = Image(size, size)
        img.p.fill(Image.argb(255, 0x22, 0x22, 0x26))
        val margin = if (disc) 62 else 18
        val width = (size - margin * 2).toFloat()
        var px = if (disc) 34f else 40f
        val words = name.split(' ').filter { it.isNotEmpty() }
        val longest = words.maxByOrNull { fonts.measure("label", it, px) } ?: name
        while (px > 22f && fonts.measure("label", longest, px) > width) px -= 2f
        var lines: List<String>
        while (true) {
            lines = wrap(fonts, words, px, width, 4)
            val lineH = lineHeight(fonts, px)
            val fits = if (disc) (minOf(lines.size, 2) * lineH <= size * 0.21f) else lines.size * lineH <= size - margin * 2
            if (fits || px <= 22f) break
            px -= 4f
        }
        val (asc, desc) = fonts.metrics("label", px)
        val lineH = lineHeight(fonts, px)
        val cov = IntArray(size * size)
        fun block(ls: List<String>, centreY: Float) {
            var y = centreY - ls.size * lineH / 2f
            for (l in ls) {
                val tw = fonts.measure("label", l, px)
                fonts.draw("label", l, px, margin + (width - tw) / 2f, y + (lineH - asc - desc) / 2f + asc, cov, size, size)
                y += lineH
            }
        }
        if (!disc) block(lines, size / 2f)
        else {
            // a disc's printing goes round the hole: up to two lines above it, the rest below
            val top = lines.take(if (lines.size <= 2) lines.size else (lines.size + 1) / 2)
            // bands between the rim and the hub (the hub reaches about 0.31 of the size from the centre)
            block(top, size * 0.195f)
            if (lines.size > top.size) block(lines.drop(top.size), size * 0.805f)
        }
        paint(img, cov, Image.argb(255, 0xf6, 0xf4, 0xef))
        return img
    }

    /** The chip's printing: light grey lines, centred, each shrunk to fit (Fragile's marking_sized). */
    fun markChip(fonts: Fonts, board: Image, lines: List<String>, r: IntArray) {
        val cov = IntArray(board.w * board.h)
        val lineH = 13f
        var top = r[1] + max(0f, (r[3] - lineH * lines.size) / 2f)
        for (line in lines) {
            var px = 10f
            while (px > 6f && fonts.measure("label", line, px) > r[2] - 8) px -= 0.5f
            val (asc, desc) = fonts.metrics("label", px)
            val tw = fonts.measure("label", line, px)
            fonts.draw("label", line, px, r[0] + (r[2] - tw) / 2f, top + (lineH - (asc + desc)) / 2f + asc, cov, board.w, board.h)
            top += lineH
        }
        paint(board, cov, Image.argb(255, 0xbd, 0xbd, 0xbd))
    }

    /** The hand-written play-time sticker's text: one line, or two when it is long, as big as fits. */
    fun handCoverage(fonts: Fonts, w: Int, h: Int, text: String): IntArray {
        val maxW = w - 6f; val maxH = h - 2f
        fun lineH(px: Float) = px * 1.02f
        var lines = listOf(text); var px = 17f
        while (px >= 11f) { if (fonts.measure("hand", text, px) <= maxW && lineH(px) <= maxH) break; px -= 1f }
        if (px < 11f) {
            val words = text.split(' ').filter { it.isNotEmpty() }
            if (words.size >= 2) {
                lines = (1 until words.size).map { k -> listOf(words.take(k).joinToString(" "), words.drop(k).joinToString(" ")) }
                    .minBy { pair -> pair.maxOf { l -> fonts.measure("hand", l, 12f) } }
                px = 13f
                while (px > 8f) { if (lines.all { fonts.measure("hand", it, px) <= maxW } && lineH(px) * 2 <= maxH) break; px -= 1f }
            } else {
                px = 10f
                while (px > 8f) { if (fonts.measure("hand", text, px) <= maxW) break; px -= 1f }
            }
        }
        val out = IntArray(w * h)
        val (asc, desc) = fonts.metrics("hand", px)
        val lh = lineH(px)
        var y = (h - lh * lines.size) / 2f
        for (l in lines) {
            val tw = fonts.measure("hand", l, px)
            fonts.draw("hand", l, px, (w - tw) / 2f, y + (lh - (asc + desc)) / 2f + asc, out, w, h)
            y += lh
        }
        return out
    }

    private fun lineHeight(fonts: Fonts, px: Float) = fonts.metrics("label", px).let { (a, d) -> (a + d) * 1.1f }

    /** Greedy word wrap into at most `max` lines; a word longer than the line goes on its own line. */
    fun wrap(fonts: Fonts, words: List<String>, px: Float, width: Float, max: Int): List<String> {
        val lines = ArrayList<String>()
        var cur = ""
        for (w in words) {
            val t = if (cur.isEmpty()) w else "$cur $w"
            if (cur.isNotEmpty() && fonts.measure("label", t, px) > width) { lines += cur; cur = w } else cur = t
        }
        if (cur.isNotEmpty()) lines += cur
        if (lines.size <= max) return lines
        val kept = lines.take(max).toMutableList()
        var last = kept[max - 1] + " " + lines.drop(max).joinToString(" ")
        while (last.isNotEmpty() && fonts.measure("label", "$last…", px) > width) last = last.dropLast(1)
        kept[max - 1] = last.trimEnd() + "…"
        return kept
    }

    /** Colour `color` laid over `img` through coverage `cov` (same size). */
    fun paint(img: Image, cov: IntArray, color: Int) {
        val cr = (color shr 16) and 0xff; val cg = (color shr 8) and 0xff; val cb = color and 0xff
        for (i in 0 until img.w * img.h) {
            val a = cov[i]
            if (a == 0) continue
            val d = img.p[i]
            fun ov(s: Int, t: Int) = (s * a + t * (255 - a) + 127) / 255
            val da = d ushr 24
            img.p[i] = (max(da, a) shl 24) or (ov(cr, (d shr 16) and 0xff) shl 16) or (ov(cg, (d shr 8) and 0xff) shl 8) or ov(cb, d and 0xff)
        }
    }
}

/** Whole cart pictures built from text and art, for platforms on [Fonts] (BaseOS, desktop). */
object CartArt {
    /** Boards drawn on the shell's whole canvas and cut to its outline (notched paks, cut corners, tabs). */
    val MASKED_BOARDS = setOf("gb", "gbc", "n64", "n3ds", "vita", "switch")

    /** A game without a picture: its name on the label of its system's shell. */
    fun nameCart(assets: ArtAssets, fonts: Fonts, system: String, name: String, plastic: dev.imadedis.library.CartColours.Plastic? = null): Image {
        val (kind, systemTint) = ShellArt.shellFor(system)
        val tint = plastic?.rgb?.let { it or (0xff shl 24) } ?: systemTint
        return ShellArt.composite(assets, kind, tint, CartText.nameLabel(fonts, name, kind == "disc"), "stretch", 0.5, 0.5,
            plastic?.finish ?: dev.imadedis.library.CartColours.Finish.SOLID)
    }

    /**
     * The turned-over cart: Fragile's board for its kind (a GB/GBC board cut to the shell's
     * outline), the title on the ROM chip, and the hand-written play-time sticker when there is
     * play time. Null for kinds without a board.
     */
    fun board(assets: ArtAssets, fonts: Fonts, system: String, stem: String, playText: String?, seed: Long): Image? {
        val kind = ShellArt.shellFor(system).first
        val (file, chip) = when (kind) {
            "gba" -> "board" to intArrayOf(61, 48, 71, 90)
            "gb", "gbc" -> "gb_board_empty" to null
            "nds" -> "nds_board" to intArrayOf(52, 92, 126, 78)
            "nes" -> "nes_board" to intArrayOf(52, 145, 92, 70)
            "snes" -> "snes_board" to intArrayOf(116, 62, 128, 56)
            "disc" -> "disc_board" to null
            "n64" -> "n64_board" to intArrayOf(196, 112, 104, 62)
            "n3ds" -> "n3ds_board" to intArrayOf(56, 104, 200, 104)
            "vita" -> "vita_board" to null
            "switch" -> "switch_board" to null
            else -> return null
        }
        var b = assets.image("boards/$file.png")?.copy() ?: return null
        if (kind in MASKED_BOARDS) assets.image("shells/${kind}_neutral.png")?.let { m ->
            // notched or rounded pak: keep the board only where the shell is (alpha times alpha)
            if (m.w == b.w && m.h == b.h) for (i in 0 until b.w * b.h) {
                val a = ((b.p[i] ushr 24) * (m.p[i] ushr 24) + 127) / 255
                b.p[i] = (b.p[i] and 0xffffff) or (a shl 24)
            }
        }
        if (chip != null) CartText.markChip(fonts, b, ShelfLook.romMarking(stem), chip)
        if (playText == null) return b
        val face = b.toFace()
        ShelfLook.stickerSpot(kind, face.w, face.h)?.let { at ->
            ShelfLook.playSticker(face, at, seed) { w, h -> CartText.handCoverage(fonts, w, h, playText) }
        }
        return face.toImage()
    }
}
