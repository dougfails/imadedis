package dev.imadedis.image

/**
 * JPEG decoder in common Kotlin (BaseOS has no libjpeg): baseline and progressive Huffman
 * JPEGs, greyscale or YCbCr with any sampling factors, restart markers. All scans are decoded
 * into coefficient blocks first (as progressive needs), then dequantised, inverse-DCT'd,
 * upsampled and converted to RGB. Arithmetic coding, lossless and 12-bit JPEGs are refused.
 */
object Jpeg {
    fun isJpeg(b: ByteArray) = b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()

    private class Component(val id: Int, val h: Int, val v: Int, val tq: Int) {
        var bw = 0; var bh = 0          // blocks per line / column, padded to whole MCUs
        lateinit var coef: ShortArray   // bw * bh * 64
        var pred = 0
        var dcTable = 0; var acTable = 0
        fun at(row: Int, col: Int) = (row * bw + col) * 64
    }

    private class Huff(lengths: IntArray, val symbols: IntArray) {
        // canonical decoding: maxCode[len], valPtr[len], minCode[len]
        val maxCode = IntArray(18) { -1 }; val valPtr = IntArray(17); val minCode = IntArray(17)
        // 9-bit look-up: (length shl 8) or symbol, 0 when longer than 9 bits
        val fast = IntArray(512)
        init {
            var code = 0; var k = 0
            for (len in 1..16) {
                valPtr[len] = k; minCode[len] = code
                code += lengths[len - 1]; k += lengths[len - 1]
                maxCode[len] = if (lengths[len - 1] > 0) code - 1 else -1
                code = code shl 1
            }
            maxCode[17] = Int.MAX_VALUE
            var c = 0; k = 0
            for (len in 1..16) {
                for (i in 0 until lengths[len - 1]) {
                    if (len <= 9) {
                        val shift = 9 - len
                        for (j in 0 until (1 shl shift)) fast[(c shl shift) or j] = (len shl 8) or symbols[k]
                    }
                    c++; k++
                }
                c = c shl 1
            }
        }
    }

    private class Bits(val b: ByteArray, var pos: Int) {
        var acc = 0; var n = 0
        var marker = -1
        fun fill() {
            while (n <= 24) {
                var byte = 0
                if (marker < 0 && pos < b.size) {
                    byte = b[pos].toInt() and 0xff
                    if (byte == 0xFF) {
                        val next = if (pos + 1 < b.size) b[pos + 1].toInt() and 0xff else 0
                        if (next == 0) pos += 2
                        else { marker = next; byte = 0 } // a marker: feed zeros from here
                    } else pos++
                }
                acc = acc or (byte shl (24 - n)); n += 8
            }
        }
        fun bit(): Int { if (n < 1) fill(); val v = (acc ushr 31) and 1; acc = acc shl 1; n--; return v }
        fun bits(k: Int): Int { if (k == 0) return 0; if (n < k) fill(); val v = acc ushr (32 - k); acc = acc shl k; n -= k; return v }
        fun peek9(): Int { if (n < 9) fill(); return acc ushr 23 }
        fun skip(k: Int) { acc = acc shl k; n -= k }
        /** At a restart marker: drop leftover bits and step over the marker. */
        fun reset() {
            acc = 0; n = 0
            if (marker in 0xD0..0xD7) { pos += 2; marker = -1 }
            else {
                // find the marker ourselves (some encoders pad with junk)
                while (pos + 1 < b.size && !((b[pos].toInt() and 0xff) == 0xFF && (b[pos + 1].toInt() and 0xff) in 0xD0..0xD7)) pos++
                if (pos + 1 < b.size) pos += 2
                marker = -1
            }
        }
        fun decode(h: Huff): Int {
            val f = h.fast[peek9()]
            if (f != 0) { skip(f shr 8); return f and 0xff }
            var code = 0
            for (len in 1..16) {
                code = (code shl 1) or bit()
                if (code <= h.maxCode[len]) return h.symbols[h.valPtr[len] + code - h.minCode[len]]
            }
            throw IllegalStateException("bad Huffman code")
        }
        /** The JPEG "receive and extend" of `s` bits. */
        fun extend(s: Int): Int { if (s == 0) return 0; val v = bits(s); return if (v < (1 shl (s - 1))) v - (1 shl s) + 1 else v }
    }

    /** One scan's entropy decoding (a class, not a local function: captured locals are slow on Kotlin/Native). */
    private class ScanDecoder(private val bits: Bits, private val progressive: Boolean, private val ss: Int, private val se: Int,
                              private val ah: Int, private val al: Int, private val dc: Array<Huff?>, private val ac: Array<Huff?>) {
        var eobrun = 0
        private val zz = ZIGZAG

        fun block(c: Component, at: Int) {
            val co = c.coef
            val bits = bits
            if (!progressive) {
                val t = bits.decode(dc[c.dcTable]!!)
                c.pred += bits.extend(t)
                co[at] = c.pred.toShort()
                var k = 1
                val act = ac[c.acTable]!!
                while (k < 64) {
                    val rs = bits.decode(act); val r = rs shr 4; val sz = rs and 15
                    if (sz == 0) { if (r != 15) break; k += 16; continue }
                    k += r
                    if (k > 63) break
                    co[at + zz[k]] = bits.extend(sz).toShort(); k++
                }
                return
            }
            if (ss == 0) { // DC scans
                if (ah == 0) {
                    val t = bits.decode(dc[c.dcTable]!!)
                    c.pred += bits.extend(t)
                    co[at] = (c.pred shl al).toShort()
                } else if (bits.bit() == 1) co[at] = (co[at].toInt() or (1 shl al)).toShort()
                return
            }
            val act = ac[c.acTable]!!
            if (ah == 0) { // AC first pass
                if (eobrun > 0) { eobrun--; return }
                var k = ss
                while (k <= se) {
                    val rs = bits.decode(act); val r = rs shr 4; val sz = rs and 15
                    if (sz == 0) {
                        if (r < 15) { eobrun = (1 shl r) - 1 + bits.bits(r); break }
                        k += 16; continue
                    }
                    k += r
                    if (k > 63) break
                    co[at + zz[k]] = (bits.extend(sz) * (1 shl al)).toShort(); k++
                }
                return
            }
            // AC refinement (libjpeg's decode_mcu_AC_refine)
            val p1 = 1 shl al; val m1 = -1 shl al
            var k = ss
            if (eobrun <= 0) {
                while (k <= se) {
                    val rs = bits.decode(act); var r = rs shr 4; val sz = rs and 15
                    var value = 0
                    if (sz == 0) {
                        if (r < 15) { eobrun = (1 shl r) + bits.bits(r); break }
                    } else value = if (bits.bit() == 1) p1 else m1
                    while (k <= se) {
                        val z = at + zz[k]
                        val cur = co[z].toInt()
                        if (cur != 0) {
                            if (bits.bit() == 1 && (cur and p1) == 0) co[z] = (cur + if (cur >= 0) p1 else m1).toShort()
                        } else {
                            if (r == 0) { if (value != 0) co[z] = value.toShort(); k++; break }
                            r--
                        }
                        k++
                    }
                }
            }
            if (eobrun > 0) {
                while (k <= se) {
                    val z = at + zz[k]
                    val cur = co[z].toInt()
                    if (cur != 0 && bits.bit() == 1 && (cur and p1) == 0) co[z] = (cur + if (cur >= 0) p1 else m1).toShort()
                    k++
                }
                eobrun--
            }
        }
    }

    /**
     * `maxSide`: the size wanted (longest side); JPEG can decode at 1/2, 1/4 or 1/8 for almost
     * nothing, so the largest reduction that still gives at least that much is used. 0 = full size.
     */
    fun decode(b: ByteArray, maxSide: Int = 0): Image {
        val q = Array(4) { IntArray(64) }
        val dc = arrayOfNulls<Huff>(4); val ac = arrayOfNulls<Huff>(4)
        var comps = emptyList<Component>()
        var width = 0; var height = 0; var progressive = false
        var hmax = 1; var vmax = 1; var mcusX = 0; var mcusY = 0
        var restart = 0
        var adobeTransform = -1
        var pos = 2
        loop@ while (pos + 4 <= b.size) {
            if (b[pos] != 0xFF.toByte()) { pos++; continue }
            val m = b[pos + 1].toInt() and 0xff
            if (m == 0xFF) { pos++; continue }
            if (m == 0xD9) break
            if (m in 0xD0..0xD7 || m == 0x01) { pos += 2; continue }
            val len = ((b[pos + 2].toInt() and 0xff) shl 8) or (b[pos + 3].toInt() and 0xff)
            val d = pos + 4
            when (m) {
                0xDB -> { // quantisation tables
                    var o = d
                    while (o < pos + 2 + len) {
                        val pq = (b[o].toInt() and 0xff) shr 4; val tq = b[o].toInt() and 3; o++
                        for (i in 0 until 64) {
                            q[tq][ZIGZAG[i]] = if (pq == 0) b[o++].toInt() and 0xff else (((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)).also { o += 2 }
                        }
                    }
                }
                0xC4 -> { // Huffman tables
                    var o = d
                    while (o < pos + 2 + len) {
                        val tc = (b[o].toInt() and 0xff) shr 4; val th = b[o].toInt() and 3; o++
                        val lengths = IntArray(16) { b[o + it].toInt() and 0xff }; o += 16
                        val n = lengths.sum()
                        val syms = IntArray(n) { b[o + it].toInt() and 0xff }; o += n
                        if (tc == 0) dc[th] = Huff(lengths, syms) else ac[th] = Huff(lengths, syms)
                    }
                }
                0xC0, 0xC1, 0xC2 -> {
                    progressive = m == 0xC2
                    require((b[d].toInt() and 0xff) == 8) { "only 8-bit JPEGs" }
                    height = ((b[d + 1].toInt() and 0xff) shl 8) or (b[d + 2].toInt() and 0xff)
                    width = ((b[d + 3].toInt() and 0xff) shl 8) or (b[d + 4].toInt() and 0xff)
                    val nc = b[d + 5].toInt() and 0xff
                    comps = List(nc) { i ->
                        val o = d + 6 + i * 3
                        Component(b[o].toInt() and 0xff, (b[o + 1].toInt() and 0xff) shr 4, b[o + 1].toInt() and 15, b[o + 2].toInt() and 3)
                    }
                    hmax = comps.maxOf { it.h }; vmax = comps.maxOf { it.v }
                    mcusX = (width + 8 * hmax - 1) / (8 * hmax); mcusY = (height + 8 * vmax - 1) / (8 * vmax)
                    for (c in comps) { c.bw = mcusX * c.h; c.bh = mcusY * c.v; c.coef = ShortArray(c.bw * c.bh * 64) }
                }
                0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> error("unsupported JPEG type 0x${m.toString(16)}")
                0xDD -> restart = ((b[d].toInt() and 0xff) shl 8) or (b[d + 1].toInt() and 0xff)
                0xEE -> if (len >= 12 && b.decodeToString(d, d + 5) == "Adobe") adobeTransform = b[d + 11].toInt() and 0xff
                0xDA -> {
                    val ns = b[d].toInt() and 0xff
                    val scan = List(ns) { i ->
                        val cid = b[d + 1 + i * 2].toInt() and 0xff
                        val t = b[d + 2 + i * 2].toInt() and 0xff
                        comps.first { it.id == cid }.also { it.dcTable = t shr 4; it.acTable = t and 15 }
                    }
                    val o = d + 1 + ns * 2
                    val ss = b[o].toInt() and 0xff; val se = b[o + 1].toInt() and 0xff
                    val ah = (b[o + 2].toInt() and 0xff) shr 4; val al = b[o + 2].toInt() and 15
                    val bits = Bits(b, pos + 2 + len)
                    for (c in scan) c.pred = 0
                    val sd = ScanDecoder(bits, progressive, ss, se, ah, al, dc, ac)
                    var count = 0
                    if (scan.size == 1) {
                        // non-interleaved: the component's own block grid (not padded to MCUs)
                        val c = scan[0]
                        val cw = (((width * c.h + hmax - 1) / hmax) + 7) / 8
                        val chh = (((height * c.v + vmax - 1) / vmax) + 7) / 8
                        for (row in 0 until chh) for (col in 0 until cw) {
                            sd.block(c, c.at(row, col))
                            if (restart > 0 && ++count % restart == 0) { bits.reset(); c.pred = 0; sd.eobrun = 0 }
                        }
                    } else {
                        for (my in 0 until mcusY) for (mx in 0 until mcusX) {
                            for (c in scan) for (v in 0 until c.v) for (h in 0 until c.h) sd.block(c, c.at(my * c.v + v, mx * c.h + h))
                            if (restart > 0 && ++count % restart == 0) { bits.reset(); for (c in scan) c.pred = 0; sd.eobrun = 0 }
                        }
                    }
                    // continue after the scan's data: the next marker
                    var p = bits.pos
                    while (p + 1 < b.size && !(b[p] == 0xFF.toByte() && (b[p + 1].toInt() and 0xff).let { it != 0 && it !in 0xD0..0xD7 })) p++
                    pos = p
                    continue@loop
                }
            }
            pos += 2 + len
        }
        require(width > 0 && comps.isNotEmpty()) { "no JPEG frame" }
        var scale = 8 // pixels per block side: 8 = full size, 4 = half, 2 = quarter, 1 = eighth
        if (maxSide > 0) while (scale > 1 && maxOf(width, height) * (scale / 2) / 8 >= maxSide) scale /= 2
        return render(comps, q, width, height, hmax, vmax, adobeTransform, scale)
    }

    private fun render(comps: List<Component>, q: Array<IntArray>, fullW: Int, fullH: Int, hmax: Int, vmax: Int, adobe: Int, n: Int): Image {
        val w = (fullW * n + 7) / 8; val h = (fullH * n + 7) / 8
        // inverse DCT every block into a plane per component (n x n pixels a block)
        val planes = ArrayList<ByteArray>(); val pws = IntArray(comps.size); val phs = IntArray(comps.size)
        val blk = FloatArray(64); val out = FloatArray(64)
        for ((ci, c) in comps.withIndex()) {
            val pw = c.bw * n; val ph = c.bh * n
            val plane = ByteArray(pw * ph)
            val qt = q[c.tq]
            for (row in 0 until c.bh) for (col in 0 until c.bw) {
                val at = c.at(row, col)
                for (i in 0 until 64) blk[i] = (c.coef[at + i] * qt[i]).toFloat()
                if (n == 8) idct8(blk, out) else idctSmall(blk, out, n)
                val base = row * n * pw + col * n
                for (y in 0 until n) for (x in 0 until n) {
                    val v = (out[y * n + x] + 128.5f).toInt()
                    plane[base + y * pw + x] = (if (v < 0) 0 else if (v > 255) 255 else v).toByte()
                }
            }
            planes += plane; pws[ci] = pw; phs[ci] = ph
        }
        // upsample subsampled planes to the image's size (bilinear, sample centres)
        val full = Array(comps.size) { ci ->
            val c = comps[ci]; val src = planes[ci]; val pw = pws[ci]; val ph = phs[ci]
            if (c.h == hmax && c.v == vmax) {
                if (pw == w) src else ByteArray(w * h).also { d -> for (y in 0 until h) src.copyInto(d, y * w, y * pw, y * pw + w) }
            } else {
                val d = ByteArray(w * h)
                val kx = c.h.toFloat() / hmax; val ky = c.v.toFloat() / vmax
                val x0s = IntArray(w); val x1s = IntArray(w); val txs = FloatArray(w)
                for (x in 0 until w) {
                    val fx = ((x + 0.5f) * kx - 0.5f).coerceAtLeast(0f); val x0 = fx.toInt()
                    x0s[x] = minOf(x0, pw - 1); x1s[x] = minOf(x0 + 1, pw - 1); txs[x] = fx - x0
                }
                for (y in 0 until h) {
                    val fy = ((y + 0.5f) * ky - 0.5f).coerceAtLeast(0f); val y0 = minOf(fy.toInt(), ph - 1); val y1 = minOf(y0 + 1, ph - 1); val ty = fy - fy.toInt()
                    val r0 = y0 * pw; val r1 = y1 * pw; val o = y * w
                    for (x in 0 until w) {
                        val tx = txs[x]
                        val top = (src[r0 + x0s[x]].toInt() and 0xff) * (1 - tx) + (src[r0 + x1s[x]].toInt() and 0xff) * tx
                        val bot = (src[r1 + x0s[x]].toInt() and 0xff) * (1 - tx) + (src[r1 + x1s[x]].toInt() and 0xff) * tx
                        d[o + x] = (top * (1 - ty) + bot * ty + 0.5f).toInt().toByte()
                    }
                }
                d
            }
        }
        val img = Image(w, h)
        val px = img.p
        val nc = comps.size
        val ycc = nc == 3 && adobe != 0 || nc == 4 && adobe == 2
        for (i in 0 until w * h) {
            val a = full[0][i].toInt() and 0xff
            px[i] = when (nc) {
                1 -> (0xff shl 24) or (a shl 16) or (a shl 8) or a
                else -> {
                    val b1 = full[1][i].toInt() and 0xff; val b2 = full[2][i].toInt() and 0xff
                    val rgb = if (ycc) ycbcr(a, b1, b2) else (0xff shl 24) or (a shl 16) or (b1 shl 8) or b2
                    if (nc == 4) {
                        val k = full[3][i].toInt() and 0xff
                        Image.argb(255, ((rgb shr 16) and 0xff) * k / 255, ((rgb shr 8) and 0xff) * k / 255, (rgb and 0xff) * k / 255)
                    } else rgb
                }
            }
        }
        return img
    }

    private fun ycbcr(yy: Int, cb: Int, cr: Int): Int {
        val r = yy + 1.402f * (cr - 128); val g = yy - 0.344136f * (cb - 128) - 0.714136f * (cr - 128); val b = yy + 1.772f * (cb - 128)
        fun c(v: Float) = (v + 0.5f).toInt().coerceIn(0, 255)
        return Image.argb(255, c(r), c(g), c(b))
    }

    /**
     * 8x8 inverse DCT (AAN-style float algorithm, as libjpeg's jidctflt): `inp` in natural order,
     * dequantised; `out` = 64 pixel values around 0. Rows of zeros take a short cut.
     */
    private fun idct8(inp: FloatArray, out: FloatArray) {
        val ws = FloatArray(64)
        for (c in 0 until 8) {
            if (inp[8 + c] == 0f && inp[16 + c] == 0f && inp[24 + c] == 0f && inp[32 + c] == 0f && inp[40 + c] == 0f && inp[48 + c] == 0f && inp[56 + c] == 0f) {
                val dc = inp[c] * S[c] * S[0]
                for (r in 0 until 8) ws[r * 8 + c] = dc
                continue
            }
            var t0 = inp[c] * S[0] * S[c]; var t1 = inp[16 + c] * S[2] * S[c]; var t2 = inp[32 + c] * S[4] * S[c]; var t3 = inp[48 + c] * S[6] * S[c]
            var t10 = t0 + t2; var t11 = t0 - t2; var t13 = t1 + t3; var t12 = (t1 - t3) * 1.414213562f - t13
            t0 = t10 + t13; t3 = t10 - t13; t1 = t11 + t12; t2 = t11 - t12
            var t4 = inp[8 + c] * S[1] * S[c]; var t5 = inp[24 + c] * S[3] * S[c]; var t6 = inp[40 + c] * S[5] * S[c]; var t7 = inp[56 + c] * S[7] * S[c]
            val z13 = t6 + t5; val z10 = t6 - t5; val z11 = t4 + t7; val z12 = t4 - t7
            t7 = z11 + z13; t11 = (z11 - z13) * 1.414213562f
            val z5 = (z10 + z12) * 1.847759065f
            t10 = z5 - z12 * 1.082392200f; t12 = z5 - z10 * 2.613125930f
            t6 = t12 - t7; t5 = t11 - t6; t4 = t10 - t5
            ws[c] = t0 + t7; ws[56 + c] = t0 - t7; ws[8 + c] = t1 + t6; ws[48 + c] = t1 - t6
            ws[16 + c] = t2 + t5; ws[40 + c] = t2 - t5; ws[24 + c] = t3 + t4; ws[32 + c] = t3 - t4
        }
        for (r in 0 until 8) {
            val o = r * 8
            var t10 = ws[o] + ws[o + 4]; var t11 = ws[o] - ws[o + 4]
            var t13 = ws[o + 2] + ws[o + 6]; var t12 = (ws[o + 2] - ws[o + 6]) * 1.414213562f - t13
            val t0 = t10 + t13; val t3 = t10 - t13; val t1 = t11 + t12; val t2 = t11 - t12
            val z13 = ws[o + 5] + ws[o + 3]; val z10 = ws[o + 5] - ws[o + 3]; val z11 = ws[o + 1] + ws[o + 7]; val z12 = ws[o + 1] - ws[o + 7]
            val t7 = z11 + z13; t11 = (z11 - z13) * 1.414213562f
            val z5 = (z10 + z12) * 1.847759065f
            t10 = z5 - z12 * 1.082392200f; t12 = z5 - z10 * 2.613125930f
            val t6 = t12 - t7; val t5 = t11 - t6; val t4 = t10 - t5
            out[o] = (t0 + t7) / 8; out[o + 7] = (t0 - t7) / 8; out[o + 1] = (t1 + t6) / 8; out[o + 6] = (t1 - t6) / 8
            out[o + 2] = (t2 + t5) / 8; out[o + 5] = (t2 - t5) / 8; out[o + 3] = (t3 + t4) / 8; out[o + 4] = (t3 - t4) / 8
        }
    }

    /** AAN scale factors: S[0] = 1, S[k] = cos(k pi / 16) * sqrt(2). */
    private val S = FloatArray(8) { k -> if (k == 0) 1f else (kotlin.math.cos(k * kotlin.math.PI / 16) * kotlin.math.sqrt(2.0)).toFloat() }

    /**
     * Reduced inverse DCT: an n x n picture (n = 4, 2 or 1) from the block's lowest n x n
     * frequencies, the block scaled down by 8 / n (libjpeg's scaled IDCTs do the same).
     */
    private fun idctSmall(inp: FloatArray, out: FloatArray, n: Int) {
        if (n == 1) { out[0] = inp[0] / 8; return }
        val t = SMALL.getValue(n)
        val tmp = FloatArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            var s = 0f
            for (u in 0 until n) s += t[x * n + u] * inp[y * 8 + u]
            tmp[y * n + x] = s
        }
        for (x in 0 until n) for (y in 0 until n) {
            var s = 0f
            for (v in 0 until n) s += t[y * n + v] * tmp[v * n + x]
            out[y * n + x] = s
        }
    }

    /** SMALL[n][x * n + u] = C(u) / 2 * cos((2x+1) u pi / 2n): the 8-point scaling carries over, so a flat block keeps its level. */
    private val SMALL = mapOf(4 to small(4), 2 to small(2))
    private fun small(n: Int) = FloatArray(n * n) { i ->
        val x = i / n; val u = i % n
        val cu = if (u == 0) (1.0 / kotlin.math.sqrt(2.0)) else 1.0
        (cu / 2 * kotlin.math.cos((2 * x + 1) * u * kotlin.math.PI / (2 * n))).toFloat()
    }

    private val ZIGZAG = intArrayOf(0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63)
}
