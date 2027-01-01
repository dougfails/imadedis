package dev.imadedis.baseos

import dev.imadedis.art.Fonts
import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import freetype.*
import kotlinx.cinterop.*

/**
 * Text with BaseOS's own FreeType (libfreetype.so.6): fonts from System/imadedis/assets/theme
 * ("label" = label.ttf, "hand" = NoSmear.ttf). Characters the font lacks (Japanese, Chinese) come
 * from Noto Sans CJK in assets/fonts: the Japanese subset when the language is Japanese, else the
 * Simplified Chinese one, so Han characters take the right regional shapes. Glyph bitmaps are
 * cached per font, size and character. FreeType objects are not thread-safe, so everything runs
 * under one lock.
 */
class FreeTypeFonts(private val dir: File = File("System/imadedis/assets/theme"),
                    private val cjkDir: File = File("System/imadedis/assets/fonts"),
                    /** "ja" for Japanese shapes, anything else for Simplified Chinese. */
                    private val lang: () -> String = { "en" }) : Fonts {
    private val lock = Lock()
    private val lib: FT_Library
    private val faces = HashMap<String, FT_Face?>()

    private class Glyph(val w: Int, val h: Int, val left: Int, val top: Int, val advance: Float, val pixels: ByteArray)
    private val glyphs = HashMap<String, Glyph?>()

    init {
        lib = memScoped {
            val p = alloc<FT_LibraryVar>()
            check(FT_Init_FreeType(p.ptr) == 0) { "FreeType did not start" }
            p.value!!
        }
    }

    /** Whether the CJK fonts are on the card (Japanese and Chinese can be offered). */
    val hasCjk get() = File(cjkDir, CJK_JA).isFile && File(cjkDir, CJK_ZH).isFile

    private fun face(font: String): FT_Face? = faces.getOrPut(font) {
        val file = when (font) {
            "hand" -> File(dir, "NoSmear.ttf")
            "cjk-ja" -> File(cjkDir, CJK_JA)
            "cjk-zh" -> File(cjkDir, CJK_ZH)
            else -> File(dir, "label.ttf")
        }
        memScoped {
            val f = alloc<FT_FaceVar>()
            if (FT_New_Face(lib, file.path, 0, f.ptr) != 0) null else f.value
        }
    }

    /** Sizes in 1/64 px (FreeType's 26.6), so fractional sizes work. */
    private fun size(face: FT_Face, px: Float) { FT_Set_Char_Size(face, 0, (px * 64).toLong(), 72u, 72u) }

    private fun glyph(font: String, px: Float, ch: Int): Glyph? {
        val cjk = if (lang() == "ja") "cjk-ja" else "cjk-zh"
        val key = "$font:${(px * 64).toInt()}:$ch:$cjk"
        return glyphs.getOrPut(key) {
            val own = face(font) ?: return@getOrPut null
            // not in this font: the CJK one (when it has it), so names and menus in Japanese / Chinese show
            val f = if (ch > 0x7f && FT_Get_Char_Index(own, ch.toULong()) == 0u) face(cjk)?.takeIf { FT_Get_Char_Index(it, ch.toULong()) != 0u } ?: own else own
            size(f, px)
            if (FT_Load_Char(f, ch.toULong(), FT_LOAD_RENDER.toInt()) != 0) return@getOrPut null
            val slot = f.pointed.glyph!!.pointed
            val bm = slot.bitmap
            val w = bm.width.toInt(); val h = bm.rows.toInt(); val pitch = bm.pitch
            val px8 = ByteArray(w * h)
            val buf = bm.buffer
            if (buf != null) for (y in 0 until h) for (x in 0 until w) px8[y * w + x] = buf[y * pitch + x].toByte()
            Glyph(w, h, slot.bitmap_left, slot.bitmap_top, slot.advance.x / 64f, px8)
        }
    }

    override fun metrics(font: String, px: Float): Pair<Float, Float> = lock.withLock {
        val f = face(font) ?: return px * 0.8f to px * 0.2f
        size(f, px)
        val m = f.pointed.size!!.pointed.metrics
        (m.ascender / 64f) to (-m.descender / 64f)
    }

    override fun measure(font: String, text: String, px: Float): Float = lock.withLock {
        var x = 0f
        for (cp in codePoints(text)) x += glyph(font, px, cp)?.advance ?: 0f
        x
    }

    override fun draw(font: String, text: String, px: Float, x: Float, y: Float, into: IntArray, w: Int, h: Int) = lock.withLock {
        var pen = x
        for (cp in codePoints(text)) {
            val g = glyph(font, px, cp) ?: continue
            val ox = (pen + 0.5f).toInt() + g.left; val oy = (y + 0.5f).toInt() - g.top
            for (gy in 0 until g.h) {
                val ty = oy + gy
                if (ty < 0 || ty >= h) continue
                for (gx in 0 until g.w) {
                    val tx = ox + gx
                    if (tx < 0 || tx >= w) continue
                    val a = g.pixels[gy * g.w + gx].toInt() and 0xff
                    if (a > into[ty * w + tx]) into[ty * w + tx] = a
                }
            }
            pen += g.advance
        }
    }

    private fun codePoints(s: String): List<Int> {
        val out = ArrayList<Int>(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                out += ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00) + 0x10000; i += 2
            } else { out += c.code; i++ }
        }
        return out
    }

    companion object {
        const val CJK_JA = "NotoSansJP-Regular.otf"
        const val CJK_ZH = "NotoSansSC-Regular.otf"
    }
}
