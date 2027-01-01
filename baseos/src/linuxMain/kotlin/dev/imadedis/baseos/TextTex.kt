package dev.imadedis.baseos

import dev.imadedis.art.Fonts
import dev.imadedis.image.Image

/**
 * Lines of text as GPU textures (titles, subtitles, menu rows), drawn by [Fonts] with a soft
 * dark shadow for reading over wallpapers, cached by text, size and colour.
 */
class TextTex(private val gfx: Gfx, private val fonts: Fonts, private val keep: Int = 80) {
    private val cache = LinkedHashMap<String, Gfx.Texture>()

    /** The text broken into lines of at most `maxW` px (at spaces), at most `maxLines` (the last cut with "…"). */
    fun wrap(text: String, px: Float, maxW: Int, maxLines: Int = 4, font: String = "label"): List<String> {
        val lines = ArrayList<String>(); var cur = ""
        for (word in text.split(' ')) {
            val t = if (cur.isEmpty()) word else "$cur $word"
            if (cur.isNotEmpty() && fonts.measure(font, t, px) > maxW) { lines += cur; cur = word } else cur = t
        }
        if (cur.isNotEmpty()) lines += cur
        return if (lines.size <= maxLines) lines else lines.take(maxLines - 1) + lines.drop(maxLines - 1).joinToString(" ")
    }

    /** `maxW` > 0: the text is cut with "…" to fit. */
    fun get(text: String, px: Float, color: Int = 0xfff6f4ef.toInt(), shadow: Boolean = true, maxW: Int = 0, font: String = "label"): Gfx.Texture? {
        if (text.isEmpty()) return null
        val key = "$font|$px|$color|$shadow|$maxW|$text"
        cache.remove(key)?.let { cache[key] = it; return it }
        var s = text
        if (maxW > 0 && fonts.measure(font, s, px) > maxW) {
            while (s.length > 1 && fonts.measure(font, "$s…", px) > maxW) s = s.dropLast(1)
            s = s.trimEnd() + "…"
        }
        val (asc, desc) = fonts.metrics(font, px)
        val pad = if (shadow) 3 else 1
        val w = (fonts.measure(font, s, px) + 0.99f).toInt() + pad * 2
        val h = (asc + desc + 0.99f).toInt() + pad * 2
        val cov = IntArray(w * h)
        fonts.draw(font, s, px, pad.toFloat(), pad + asc, cov, w, h)
        val img = Image(w, h)
        val cr = (color shr 16) and 0xff; val cg = (color shr 8) and 0xff; val cb = color and 0xff
        if (shadow) {
            // shadow: the coverage blurred a little, offset down by one
            for (y in 0 until h) for (x in 0 until w) {
                var sum = 0; var n = 0
                for (dy in -2..1) for (dx in -1..1) {
                    val yy = y + dy; val xx = x + dx
                    if (yy in 0 until h && xx in 0 until w) { sum += cov[yy * w + xx]; n++ }
                }
                val a = sum / n * 7 / 10
                img.p[y * w + x] = a shl 24
            }
        }
        for (i in 0 until w * h) {
            val a = cov[i]
            if (a == 0) continue
            val under = img.p[i] ushr 24
            val outA = a + under * (255 - a) / 255
            // text colour over the black shadow, unpremultiplied
            val k = if (outA == 0) 0 else a * 255 / outA
            img.p[i] = (outA shl 24) or ((cr * k / 255) shl 16) or ((cg * k / 255) shl 8) or (cb * k / 255)
        }
        val t = gfx.texture(img)
        cache[key] = t
        while (cache.size > keep) { val first = cache.keys.first(); gfx.delete(cache.remove(first)!!) }
        return t
    }
}
