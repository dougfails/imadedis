package dev.imadedis.image

/** PNG decoder: every colour type, bit depths 1-16, palette transparency, Adam7 interlacing. */
object Png {
    fun isPng(b: ByteArray) = b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()

    fun decode(b: ByteArray): Image {
        var pos = 8
        var w = 0; var h = 0; var depth = 0; var type = 0; var interlace = 0
        var palette: IntArray? = null
        var trns: ByteArray? = null
        val idat = ArrayList<ByteArray>()
        while (pos + 8 <= b.size) {
            val len = be32(b, pos); val tag = b.decodeToString(pos + 4, pos + 8)
            val d = pos + 8
            if (d + len > b.size) break
            when (tag) {
                "IHDR" -> { w = be32(b, d); h = be32(b, d + 4); depth = b[d + 8].toInt() and 0xff; type = b[d + 9].toInt() and 0xff; interlace = b[d + 12].toInt() and 0xff }
                "PLTE" -> palette = IntArray(len / 3) { i -> Image.argb(255, b[d + i * 3].toInt() and 0xff, b[d + i * 3 + 1].toInt() and 0xff, b[d + i * 3 + 2].toInt() and 0xff) }
                "tRNS" -> trns = b.copyOfRange(d, d + len)
                "IDAT" -> idat += b.copyOfRange(d, d + len)
                "IEND" -> break
            }
            pos = d + len + 4
        }
        require(w > 0 && h > 0) { "no PNG header" }
        val channels = when (type) { 0 -> 1; 2 -> 3; 3 -> 1; 4 -> 2; 6 -> 4; else -> error("PNG colour type $type") }
        val bpp = maxOf(1, channels * depth / 8)
        val passes = if (interlace == 1) ADAM7 else listOf(intArrayOf(0, 0, 1, 1))
        // exact size of the filtered data, so libz can inflate in one call
        var total = 0
        for (pz in passes) {
            val pw = (w - pz[0] + pz[2] - 1) / pz[2]; val ph = (h - pz[1] + pz[3] - 1) / pz[3]
            if (pw > 0 && ph > 0) total += ph * (1 + (pw * channels * depth + 7) / 8)
        }
        val compressed = ByteArray(idat.sumOf { it.size }).also { var o = 0; for (c in idat) { c.copyInto(it, o); o += c.size } }
        val raw = zlibInflate(compressed, total) ?: error("PNG data won't inflate")
        val img = Image(w, h)
        var off = 0
        val trnsKey = trns?.let { t -> when (type) { 0 -> be16(t, 0); 2 -> -1; else -> -2 } }
        for (pz in passes) {
            val pw = (w - pz[0] + pz[2] - 1) / pz[2]; val ph = (h - pz[1] + pz[3] - 1) / pz[3]
            if (pw <= 0 || ph <= 0) continue
            val stride = (pw * channels * depth + 7) / 8
            var prev = ByteArray(stride)
            var line = ByteArray(stride)
            for (y in 0 until ph) {
                val filter = raw[off].toInt() and 0xff
                raw.copyInto(line, 0, off + 1, off + 1 + stride)
                unfilter(filter, line, prev, bpp)
                off += 1 + stride
                if (interlace == 0 && depth == 8 && (type == 6 || (type == 2 && trns == null))) {
                    // the common case, straight into the row (no per-pixel calls)
                    val px = img.p; val o = y * w
                    if (type == 6) for (x in 0 until pw) {
                        val i = x * 4
                        px[o + x] = ((line[i + 3].toInt() and 0xff) shl 24) or ((line[i].toInt() and 0xff) shl 16) or ((line[i + 1].toInt() and 0xff) shl 8) or (line[i + 2].toInt() and 0xff)
                    } else for (x in 0 until pw) {
                        val i = x * 3
                        px[o + x] = (0xff shl 24) or ((line[i].toInt() and 0xff) shl 16) or ((line[i + 1].toInt() and 0xff) shl 8) or (line[i + 2].toInt() and 0xff)
                    }
                } else for (x in 0 until pw) {
                    img[pz[0] + x * pz[2], pz[1] + y * pz[3]] = pixel(line, x, type, depth, channels, palette, trns, trnsKey)
                }
                val t = prev; prev = line; line = t
            }
        }
        return img
    }

    private fun sample(line: ByteArray, i: Int, depth: Int): Int = when (depth) {
        8 -> line[i].toInt() and 0xff
        16 -> line[i * 2].toInt() and 0xff // the high byte is plenty
        else -> {
            val perByte = 8 / depth
            val byte = line[i / perByte].toInt() and 0xff
            val shift = 8 - depth * (i % perByte + 1)
            (byte shr shift) and ((1 shl depth) - 1)
        }
    }

    private fun pixel(line: ByteArray, x: Int, type: Int, depth: Int, ch: Int, pal: IntArray?, trns: ByteArray?, key: Int?): Int {
        fun s(c: Int) = sample(line, x * ch + c, depth)
        fun scale(v: Int) = if (depth >= 8) v else v * 255 / ((1 shl depth) - 1)
        return when (type) {
            0 -> {
                val raw = if (depth == 16) be16(line, x * 2) else s(0)
                val v = scale(s(0))
                val a = if (key != null && key >= 0 && raw == key) 0 else 255
                Image.argb(a, v, v, v)
            }
            2 -> {
                val r = s(0); val g = s(1); val b = s(2)
                val a = if (trns != null && trns.size >= 6) {
                    val tr = be16(trns, 0); val tg = be16(trns, 2); val tb = be16(trns, 4)
                    val rr = if (depth == 16) be16(line, x * 6) else r; val gg = if (depth == 16) be16(line, x * 6 + 2) else g; val bb = if (depth == 16) be16(line, x * 6 + 4) else b
                    if (rr == tr && gg == tg && bb == tb) 0 else 255
                } else 255
                Image.argb(a, r, g, b)
            }
            3 -> {
                val i = s(0)
                val c = pal?.getOrNull(i) ?: 0xff000000.toInt()
                val a = trns?.getOrNull(i)?.let { it.toInt() and 0xff } ?: 255
                (c and 0xffffff) or (a shl 24)
            }
            4 -> { val v = s(0); Image.argb(s(1), v, v, v) }
            else -> Image.argb(s(3), s(0), s(1), s(2))
        }
    }

    private fun unfilter(f: Int, line: ByteArray, prev: ByteArray, bpp: Int) {
        val n = line.size
        when (f) {
            0 -> {}
            1 -> for (i in bpp until n) line[i] = (line[i] + line[i - bpp]).toByte()
            2 -> for (i in 0 until n) line[i] = (line[i] + prev[i]).toByte()
            3 -> for (i in 0 until n) {
                val a = if (i >= bpp) line[i - bpp].toInt() and 0xff else 0
                line[i] = (line[i] + ((a + (prev[i].toInt() and 0xff)) shr 1)).toByte()
            }
            4 -> for (i in 0 until n) {
                val a = if (i >= bpp) line[i - bpp].toInt() and 0xff else 0
                val b = prev[i].toInt() and 0xff
                val c = if (i >= bpp) prev[i - bpp].toInt() and 0xff else 0
                val p = a + b - c
                val pa = if (p > a) p - a else a - p; val pb = if (p > b) p - b else b - p; val pc = if (p > c) p - c else c - p
                line[i] = (line[i] + (if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c)).toByte()
            }
            else -> error("PNG filter $f")
        }
    }

    /** A PNG of the picture (RGBA 8-bit; "up" filter on each row, which suits pictures and carts). */
    fun encode(img: Image): ByteArray {
        val w = img.w; val h = img.h; val stride = w * 4
        val raw = ByteArray(h * (stride + 1))
        var prev = ByteArray(stride); var line = ByteArray(stride)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = img.p[y * w + x]; val o = x * 4
                line[o] = (c shr 16).toByte(); line[o + 1] = (c shr 8).toByte(); line[o + 2] = c.toByte(); line[o + 3] = (c ushr 24).toByte()
            }
            val ro = y * (stride + 1)
            raw[ro] = 2 // up
            for (i in 0 until stride) raw[ro + 1 + i] = (line[i] - prev[i]).toByte()
            val t = prev; prev = line; line = t
        }
        val z = zlibDeflate(raw) ?: error("deflate failed")
        val out = ArrayList<ByteArray>()
        out += byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        fun chunk(tag: String, data: ByteArray) {
            val t = tag.encodeToByteArray()
            out += be(data.size); out += t; out += data
            out += be(dev.imadedis.io.Crc32.update(dev.imadedis.io.Crc32.update(0, t), data))
        }
        chunk("IHDR", be(w) + be(h) + byteArrayOf(8, 6, 0, 0, 0))
        chunk("IDAT", z)
        chunk("IEND", ByteArray(0))
        val total = out.sumOf { it.size }
        return ByteArray(total).also { var o = 0; for (b in out) { b.copyInto(it, o); o += b.size } }
    }

    private fun be(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private val ADAM7 = listOf(intArrayOf(0, 0, 8, 8), intArrayOf(4, 0, 8, 8), intArrayOf(0, 4, 4, 8), intArrayOf(2, 0, 4, 4),
        intArrayOf(0, 2, 2, 4), intArrayOf(1, 0, 2, 2), intArrayOf(0, 1, 1, 2))

    private fun be32(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)
    private fun be16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
}
