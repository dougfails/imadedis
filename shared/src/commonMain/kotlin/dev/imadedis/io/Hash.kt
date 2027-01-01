package dev.imadedis.io

/** SHA-1, MD5 and CRC-32 in common Kotlin (ROM look-ups, sync blob names), fed in pieces. */
abstract class Digest {
    abstract fun update(b: ByteArray, off: Int = 0, len: Int = b.size)
    abstract fun digest(): ByteArray
    fun hex(): String = digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    companion object {
        fun sha1() = Md(sha = true)
        fun md5() = Md(sha = false)

        /** A whole file through a digest, 1 MB at a time (ROMs can be large). */
        fun ofFile(d: Digest, f: File): Digest {
            var off = 0L
            while (true) {
                val b = f.readRange(off, 1 shl 20) ?: throw IOException("cannot read ${f.path}")
                if (b.isEmpty()) break
                d.update(b); off += b.size
                if (b.size < 1 shl 20) break
            }
            return d
        }
    }
}

/** MD5 and SHA-1 share the 64-byte block framing. */
class Md(private val sha: Boolean) : Digest() {
    private val h = if (sha) intArrayOf(0x67452301, 0xEFCDAB89.toInt(), 0x98BADCFE.toInt(), 0x10325476, 0xC3D2E1F0.toInt())
        else intArrayOf(0x67452301, 0xEFCDAB89.toInt(), 0x98BADCFE.toInt(), 0x10325476)
    private val block = ByteArray(64)
    private var fill = 0
    private var total = 0L
    private val w = IntArray(80)

    override fun update(b: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) {
            block[fill++] = b[i]
            if (fill == 64) { compress(); fill = 0 }
        }
        total += len
    }

    override fun digest(): ByteArray {
        val bits = total * 8
        update(byteArrayOf(0x80.toByte()))
        while (fill != 56) update(byteArrayOf(0))
        val len = ByteArray(8) { i -> (if (sha) bits ushr (56 - 8 * i) else bits ushr (8 * i)).toByte() }
        update(len)
        val out = ByteArray(h.size * 4)
        for (i in h.indices) for (j in 0 until 4)
            out[i * 4 + j] = (if (sha) h[i] ushr (24 - 8 * j) else h[i] ushr (8 * j)).toByte()
        return out
    }

    private fun be(i: Int) = ((block[i].toInt() and 0xff) shl 24) or ((block[i + 1].toInt() and 0xff) shl 16) or
        ((block[i + 2].toInt() and 0xff) shl 8) or (block[i + 3].toInt() and 0xff)
    private fun le(i: Int) = (block[i].toInt() and 0xff) or ((block[i + 1].toInt() and 0xff) shl 8) or
        ((block[i + 2].toInt() and 0xff) shl 16) or ((block[i + 3].toInt() and 0xff) shl 24)

    private fun compress() = if (sha) sha1() else md5()

    private fun sha1() {
        for (i in 0 until 16) w[i] = be(i * 4)
        for (i in 16 until 80) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]
        for (i in 0 until 80) {
            val (f, k) = when (i / 20) {
                0 -> ((b and c) or (b.inv() and d)) to 0x5A827999
                1 -> (b xor c xor d) to 0x6ED9EBA1
                2 -> ((b and c) or (b and d) or (c and d)) to 0x8F1BBCDC.toInt()
                else -> (b xor c xor d) to 0xCA62C1D6.toInt()
            }
            val t = a.rotateLeft(5) + f + e + k + w[i]
            e = d; d = c; c = b.rotateLeft(30); b = a; a = t
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e
    }

    private fun md5() {
        for (i in 0 until 16) w[i] = le(i * 4)
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
        for (i in 0 until 64) {
            val (f, g) = when (i / 16) {
                0 -> ((b and c) or (b.inv() and d)) to i
                1 -> ((d and b) or (d.inv() and c)) to (5 * i + 1) % 16
                2 -> (b xor c xor d) to (3 * i + 5) % 16
                else -> (c xor (b or d.inv())) to (7 * i) % 16
            }
            val t = d; d = c; c = b
            b += (a + f + K[i] + w[g]).rotateLeft(S[i])
            a = t
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d
    }

    companion object {
        private val S = intArrayOf(7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21)
        private val K = IntArray(64) { i -> (kotlin.math.abs(kotlin.math.sin((i + 1).toDouble())) * 4294967296.0).toLong().toInt() }
    }
}

object Crc32 {
    private val table = IntArray(256) { n -> var c = n; repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }; c }
    fun update(crc: Int, b: ByteArray, off: Int = 0, len: Int = b.size): Int {
        var c = crc.inv()
        for (i in off until off + len) c = table[(c xor b[i].toInt()) and 0xff] xor (c ushr 8)
        return c.inv()
    }
    fun of(b: ByteArray) = update(0, b)
    fun ofFile(f: File): Int {
        var crc = 0; var off = 0L
        while (true) {
            val b = f.readRange(off, 1 shl 20) ?: throw IOException("cannot read ${f.path}")
            if (b.isEmpty()) break
            crc = update(crc, b); off += b.size
            if (b.size < 1 shl 20) break
        }
        return crc
    }
}
