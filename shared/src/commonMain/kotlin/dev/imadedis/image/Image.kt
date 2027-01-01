package dev.imadedis.image

/**
 * A picture in common Kotlin: width, height and unpremultiplied ARGB pixels (0xAARRGGBB), the
 * same layout as Android's Bitmap.getPixels. Used for cart compositing and Shelf Life on every
 * platform; Android converts to and from Bitmap at the edges.
 */
class Image(val w: Int, val h: Int, val p: IntArray = IntArray(w * h)) {
    init { require(p.size >= w * h) { "pixels ${p.size} < $w x $h" } }

    operator fun get(x: Int, y: Int) = p[y * w + x]
    operator fun set(x: Int, y: Int, c: Int) { p[y * w + x] = c }

    fun copy() = Image(w, h, p.copyOf())

    fun crop(x: Int, y: Int, cw: Int, ch: Int): Image {
        val out = Image(cw, ch)
        for (row in 0 until ch) p.copyInto(out.p, row * cw, (y + row) * w + x, (y + row) * w + x + cw)
        return out
    }

    /** RGBA bytes (GL textures). */
    fun toRgbaBytes(): ByteArray {
        val b = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            val c = p[i]
            b[i * 4] = (c shr 16).toByte(); b[i * 4 + 1] = (c shr 8).toByte(); b[i * 4 + 2] = c.toByte(); b[i * 4 + 3] = (c ushr 24).toByte()
        }
        return b
    }

    companion object {
        fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

        /**
         * A PNG or JPEG file's bytes, or null when the format is unknown or broken. `maxSide` > 0:
         * a JPEG may come out smaller (down to that size), which is much faster; scale after.
         */
        fun decode(bytes: ByteArray, maxSide: Int = 0): Image? = try {
            when {
                Png.isPng(bytes) -> Png.decode(bytes)
                Jpeg.isJpeg(bytes) -> platformJpeg(bytes, maxSide) ?: Jpeg.decode(bytes, maxSide)
                else -> null
            }
        } catch (_: Exception) { null }
    }
}

/** Scaling with a box pre-pass for big reductions (like halving repeatedly), then bilinear. */
object Scale {
    fun to(src: Image, w: Int, h: Int): Image {
        if (w == src.w && h == src.h) return src.copy()
        var cur = src
        while (cur.w >= w * 2 && cur.h >= h * 2) cur = half(cur)
        return bilinear(cur, w, h)
    }

    private fun half(s: Image): Image {
        val w = s.w / 2; val h = s.h / 2
        val out = Image(w, h)
        val src = s.p; val sw = s.w; val dst = out.p
        for (y in 0 until h) {
            val r0 = 2 * y * sw; val r1 = r0 + sw
            for (x in 0 until w) {
                val a = src[r0 + 2 * x]; val b = src[r0 + 2 * x + 1]; val c = src[r1 + 2 * x]; val d = src[r1 + 2 * x + 1]
                val aa = a ushr 24; val ba = b ushr 24; val ca = c ushr 24; val da = d ushr 24
                val tot = aa + ba + ca + da
                if (tot == 0) { dst[y * w + x] = 0; continue }
                val half = tot / 2
                val r = (((a shr 16) and 0xff) * aa + ((b shr 16) and 0xff) * ba + ((c shr 16) and 0xff) * ca + ((d shr 16) and 0xff) * da + half) / tot
                val g = (((a shr 8) and 0xff) * aa + ((b shr 8) and 0xff) * ba + ((c shr 8) and 0xff) * ca + ((d shr 8) and 0xff) * da + half) / tot
                val bl = ((a and 0xff) * aa + (b and 0xff) * ba + (c and 0xff) * ca + (d and 0xff) * da + half) / tot
                dst[y * w + x] = (((tot + 2) / 4) shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
        return out
    }

    private fun bilinear(s: Image, w: Int, h: Int): Image {
        val out = Image(w, h)
        val src = s.p; val sw = s.w; val dst = out.p
        val sx = s.w.toFloat() / w; val sy = s.h.toFloat() / h
        val x0s = IntArray(w); val x1s = IntArray(w); val txs = FloatArray(w)
        for (x in 0 until w) {
            val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (s.w - 1).toFloat())
            x0s[x] = fx.toInt(); x1s[x] = minOf(x0s[x] + 1, s.w - 1); txs[x] = fx - x0s[x]
        }
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (s.h - 1).toFloat())
            val y0 = fy.toInt(); val y1 = minOf(y0 + 1, s.h - 1); val ty = fy - y0
            val r0 = y0 * sw; val r1 = y1 * sw
            for (x in 0 until w) {
                val tx = txs[x]
                val c00 = src[r0 + x0s[x]]; val c10 = src[r0 + x1s[x]]; val c01 = src[r1 + x0s[x]]; val c11 = src[r1 + x1s[x]]
                val w00 = (1 - tx) * (1 - ty) * (c00 ushr 24); val w10 = tx * (1 - ty) * (c10 ushr 24)
                val w01 = (1 - tx) * ty * (c01 ushr 24); val w11 = tx * ty * (c11 ushr 24)
                val wa = w00 + w10 + w01 + w11
                if (wa <= 0f) { dst[y * w + x] = 0; continue }
                val inv = 1f / wa
                val r = ((((c00 shr 16) and 0xff) * w00 + ((c10 shr 16) and 0xff) * w10 + ((c01 shr 16) and 0xff) * w01 + ((c11 shr 16) and 0xff) * w11) * inv + 0.5f).toInt()
                val g = ((((c00 shr 8) and 0xff) * w00 + ((c10 shr 8) and 0xff) * w10 + ((c01 shr 8) and 0xff) * w01 + ((c11 shr 8) and 0xff) * w11) * inv + 0.5f).toInt()
                val b = (((c00 and 0xff) * w00 + (c10 and 0xff) * w10 + (c01 and 0xff) * w01 + (c11 and 0xff) * w11) * inv + 0.5f).toInt()
                val a = (wa + 0.5f).toInt()
                dst[y * w + x] = (minOf(a, 255) shl 24) or (minOf(r, 255) shl 16) or (minOf(g, 255) shl 8) or minOf(b, 255)
            }
        }
        return out
    }
}

/**
 * A faster JPEG decoder where the platform has one (BaseOS: libjpeg-turbo shipped with IMadeDis),
 * or null to use [Jpeg]. Same `maxSide` meaning: the size may come out reduced by 1/2, 1/4 or 1/8.
 */
expect fun platformJpeg(bytes: ByteArray, maxSide: Int): Image?

/** zlib-format (RFC 1950) inflate: java.util.zip on the JVM, the system's libz on BaseOS. `size` = exact output size. */
expect fun zlibInflate(data: ByteArray, size: Int): ByteArray?

/** zlib-format deflate (fast level): java.util.zip on the JVM, the system's libz on BaseOS. */
expect fun zlibDeflate(data: ByteArray): ByteArray?

/** Raw deflate data (no zlib header: a zip entry's) inflated to exactly `size` bytes; null if it doesn't decode. */
expect fun rawInflate(data: ByteArray, size: Int): ByteArray?
