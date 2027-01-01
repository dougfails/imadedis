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

    class Entry(val name: String, val method: Int, val crc: Int, val compSize: Long, val size: Long, val localAt: Long, val mode: Int)

    /** The zip's entries from its central directory (no zip64, no encryption: what `zip -r` makes). */
    fun entries(zip: File): List<Entry> {
        val len = zip.length()
        val tailLen = minOf(len, 65_557L).toInt()
        val tail = zip.readRange(len - tailLen, tailLen) ?: throw IOException("can't read the zip")
        var e = tail.size - 22
        while (e >= 0 && u32(tail, e) != 0x06054b50L) e--
        if (e < 0) throw IOException("not a zip file")
        val count = u16(tail, e + 10); val cdSize = u32(tail, e + 12); val cdAt = u32(tail, e + 16)
        val cd = zip.readRange(cdAt, cdSize.toInt()) ?: throw IOException("can't read the zip's directory")
        val out = ArrayList<Entry>(count)
        var p = 0
        repeat(count) {
            if (u32(cd, p) != 0x02014b50L) throw IOException("damaged zip directory")
            val flags = u16(cd, p + 8)
            if (flags and 1 != 0) throw IOException("encrypted zip")
            val nameLen = u16(cd, p + 28); val extraLen = u16(cd, p + 30); val commentLen = u16(cd, p + 32)
            val attrs = u32(cd, p + 38)
            val name = cd.decodeToString(p + 46, p + 46 + nameLen)
            out += Entry(name, u16(cd, p + 10), u32(cd, p + 16).toInt(), u32(cd, p + 20), u32(cd, p + 24), u32(cd, p + 42),
                ((attrs ushr 16) and 0xffff).toInt() and 0x1ff)
            p += 46 + nameLen + extraLen + commentLen
        }
        return out
    }

    /** One entry's bytes, checked against its CRC-32. */
    fun read(zip: File, e: Entry): ByteArray {
        val head = zip.readRange(e.localAt, 30) ?: throw IOException("can't read ${e.name}")
        if (u32(head, 0) != 0x04034b50L) throw IOException("damaged zip entry ${e.name}")
        val dataAt = e.localAt + 30 + u16(head, 26) + u16(head, 28)
        val raw = zip.readRange(dataAt, e.compSize.toInt()) ?: throw IOException("can't read ${e.name}")
        val data = when (e.method) {
            0 -> raw
            8 -> dev.imadedis.image.rawInflate(raw, e.size.toInt()) ?: throw IOException("can't unpack ${e.name}")
            else -> throw IOException("unsupported zip method ${e.method} in ${e.name}")
        }
        if (Crc32.update(0, data) != e.crc) throw IOException("${e.name} is damaged (CRC)")
        return data
    }

    /**
     * Unpacks the entries under `prefix` into `dest` (names keep their path below dest). Every entry
     * is read and checked first; then each file is written beside its target and renamed over it, so a
     * running program's file is replaced rather than overwritten. Names with ".." or a leading "/" are
     * refused. Returns the number of files written.
     */
    fun extract(zip: File, dest: File, prefix: String = "", setMode: (File, Int) -> Unit = { _, _ -> }): Int {
        val all = entries(zip).filter { it.name.startsWith(prefix) && !it.name.endsWith("/") }
        for (e in all) if (e.name.startsWith("/") || e.name.split('/').any { it == ".." }) throw IOException("unsafe name in zip: ${e.name}")
        for (e in all) read(zip, e) // check everything before changing anything
        var n = 0
        for (e in all) {
            val target = File(dest, e.name)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile!!, ".${target.name}.new")
            tmp.writeBytes(read(zip, e))
            if (e.mode != 0) setMode(tmp, e.mode)
            if (!tmp.renameTo(target)) { tmp.delete(); throw IOException("can't replace ${target.path}") }
            n++
        }
        return n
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
