package dev.imadedis.io

/**
 * Just enough zip for IMadeDis: the first file inside a zipped ROM (cart colours read a few
 * header bytes from it). Reads the local file header, then stored or deflated data, stopping
 * once enough bytes have come out. Inflate is a plain RFC 1951 decoder in common Kotlin.
 */
object Zip {
    /** The first `want` bytes of the first file in the zip (fewer if it is shorter), or null. */
    fun firstEntryStart(zip: File, want: Int): ByteArray? {
        val head = zip.readRange(0, 30) ?: return null
        if (head.size < 30 || u32(head, 0) != 0x04034b50L) return null
        val flags = u16(head, 6); val method = u16(head, 8)
        val compSize = u32(head, 18); val nameLen = u16(head, 26); val extraLen = u16(head, 28)
        val dataAt = 30L + nameLen + extraLen
        // with a data descriptor (flag 8) the size is unknown here: read a generous amount
        val readLen = if (flags and 8 != 0 || compSize == 0L) (want * 4 + 65536) else minOf(compSize, (want * 4 + 65536).toLong()).toInt()
        val data = zip.readRange(dataAt, readLen) ?: return null
        return when (method) {
            0 -> data.copyOf(minOf(want, data.size))
            8 -> Inflater(data).inflate(want)
            else -> null
        }
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong()) or (u16(b, o + 2).toLong() shl 16)
}

/** Raw deflate (no zlib header) decoder that stops after `limit` output bytes. */
class Inflater(private val src: ByteArray) {
    private var pos = 0
    private var bitBuf = 0
    private var bitCnt = 0
    private var out = ByteArray(4096)
    private var outLen = 0

    private fun bit(): Int {
        if (bitCnt == 0) {
            if (pos >= src.size) throw IOException("deflate data ends early")
            bitBuf = src[pos++].toInt() and 0xff; bitCnt = 8
        }
        val b = bitBuf and 1
        bitBuf = bitBuf ushr 1; bitCnt--
        return b
    }

    private fun bits(n: Int): Int { var v = 0; for (i in 0 until n) v = v or (bit() shl i); return v }

    private fun put(b: Int) {
        if (outLen == out.size) out = out.copyOf(out.size * 2)
        out[outLen++] = b.toByte()
    }

    private class Huffman(lengths: IntArray, n: Int) {
        val counts = IntArray(16)
        val symbols = IntArray(n)
        init {
            for (i in 0 until n) counts[lengths[i]]++
            counts[0] = 0
            val offs = IntArray(16)
            for (i in 1 until 16) offs[i] = offs[i - 1] + counts[i - 1]
            for (i in 0 until n) if (lengths[i] != 0) symbols[offs[lengths[i]]++] = i
        }
    }

    private fun decode(h: Huffman): Int {
        var code = 0; var first = 0; var index = 0
        for (len in 1 until 16) {
            code = code or bit()
            val count = h.counts[len]
            if (code - count < first) return h.symbols[index + (code - first)]
            index += count; first += count
            first = first shl 1; code = code shl 1
        }
        throw IOException("bad deflate code")
    }

    fun inflate(limit: Int): ByteArray {
        while (outLen < limit) {
            val last = bit()
            when (bits(2)) {
                0 -> stored()
                1 -> codes(FIXED_LIT, FIXED_DIST, limit)
                2 -> dynamic(limit)
                else -> throw IOException("bad deflate block")
            }
            if (last == 1) break
        }
        return out.copyOf(minOf(outLen, limit))
    }

    private fun stored() {
        bitBuf = 0; bitCnt = 0
        if (pos + 4 > src.size) throw IOException("deflate data ends early")
        val len = (src[pos].toInt() and 0xff) or ((src[pos + 1].toInt() and 0xff) shl 8)
        pos += 4
        for (i in 0 until len) { if (pos >= src.size) throw IOException("deflate data ends early"); put(src[pos++].toInt()) }
    }

    private fun codes(lit: Huffman, dist: Huffman, limit: Int) {
        while (true) {
            val sym = decode(lit)
            when {
                sym < 256 -> put(sym)
                sym == 256 -> return
                else -> {
                    val s = sym - 257
                    if (s >= 29) throw IOException("bad length code")
                    val len = LBASE[s] + bits(LEXT[s])
                    val ds = decode(dist)
                    if (ds >= 30) throw IOException("bad distance code")
                    val d = DBASE[ds] + bits(DEXT[ds])
                    if (d > outLen) throw IOException("distance too far back")
                    for (i in 0 until len) put(out[outLen - d].toInt())
                }
            }
            if (outLen >= limit) return
        }
    }

    private fun dynamic(limit: Int) {
        val nlen = bits(5) + 257; val ndist = bits(5) + 1; val ncode = bits(4) + 4
        val lengths = IntArray(320)
        for (i in 0 until ncode) lengths[ORDER[i]] = bits(3)
        for (i in ncode until 19) lengths[ORDER[i]] = 0
        val lencode = Huffman(lengths, 19)
        var i = 0
        val ls = IntArray(320)
        while (i < nlen + ndist) {
            val sym = decode(lencode)
            if (sym < 16) ls[i++] = sym
            else {
                var len = 0
                val rep = when (sym) {
                    16 -> { if (i == 0) throw IOException("bad repeat"); len = ls[i - 1]; 3 + bits(2) }
                    17 -> 3 + bits(3)
                    else -> 11 + bits(7)
                }
                repeat(rep) { ls[i++] = len }
            }
        }
        codes(Huffman(ls.copyOfRange(0, nlen), nlen), Huffman(ls.copyOfRange(nlen, nlen + ndist), ndist), limit)
    }

    companion object {
        private val ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
        private val LBASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
        private val LEXT = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
        private val DBASE = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
        private val DEXT = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
        private val FIXED_LIT = Huffman(IntArray(288) { when { it < 144 -> 8; it < 256 -> 9; it < 280 -> 7; else -> 8 } }, 288)
        private val FIXED_DIST = Huffman(IntArray(30) { 5 }, 30)
    }
}
