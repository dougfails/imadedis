package dev.imadedis.image

/**
 * Uncompressed Windows bitmaps, as BaseOS's boot logo uses (24-bit, bottom-up, rows padded to 4
 * bytes). Reads 24- and 32-bit uncompressed files (either row order); writes 24-bit.
 */
object Bmp {
    fun encode(img: Image): ByteArray {
        val stride = (img.w * 3 + 3) and 3.inv()
        val size = 54 + stride * img.h
        val out = ByteArray(size)
        fun le32(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte(); out[o + 2] = (v shr 16).toByte(); out[o + 3] = (v shr 24).toByte() }
        fun le16(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v shr 8).toByte() }
        out[0] = 'B'.code.toByte(); out[1] = 'M'.code.toByte()
        le32(2, size); le32(10, 54)
        le32(14, 40); le32(18, img.w); le32(22, img.h); le16(26, 1); le16(28, 24)
        le32(34, stride * img.h); le32(38, 3780); le32(42, 3780)
        for (y in 0 until img.h) {
            val row = 54 + (img.h - 1 - y) * stride
            for (x in 0 until img.w) {
                val c = img.p[y * img.w + x]
                // over black where the picture is see-through
                val a = (c ushr 24) and 0xff
                val r = ((c shr 16) and 0xff) * a / 255; val g = ((c shr 8) and 0xff) * a / 255; val b = (c and 0xff) * a / 255
                out[row + x * 3] = b.toByte(); out[row + x * 3 + 1] = g.toByte(); out[row + x * 3 + 2] = r.toByte()
            }
        }
        return out
    }

    fun decode(b: ByteArray): Image? {
        if (b.size < 54 || b[0] != 'B'.code.toByte() || b[1] != 'M'.code.toByte()) return null
        fun le32(o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or (b[o + 3].toInt() shl 24)
        fun le16(o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
        val off = le32(10); val w = le32(18); val hRaw = le32(22); val bpp = le16(28); val comp = le32(30)
        if (w <= 0 || hRaw == 0 || (bpp != 24 && bpp != 32) || (comp != 0 && comp != 3)) return null
        val h = if (hRaw < 0) -hRaw else hRaw
        val bytesPer = bpp / 8
        val stride = (w * bytesPer + 3) and 3.inv()
        if (off + stride.toLong() * h > b.size) return null
        val p = IntArray(w * h)
        for (y in 0 until h) {
            val row = off + (if (hRaw > 0) h - 1 - y else y) * stride
            for (x in 0 until w) {
                val o = row + x * bytesPer
                p[y * w + x] = (0xff shl 24) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 1].toInt() and 0xff) shl 8) or (b[o].toInt() and 0xff)
            }
        }
        return Image(w, h, p)
    }
}
