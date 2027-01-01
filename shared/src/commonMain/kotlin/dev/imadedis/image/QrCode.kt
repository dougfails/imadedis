package dev.imadedis.image

/**
 * A QR code for short text (the IMadeDis Web sign-in link): byte mode, error correction level M,
 * versions 1-10 (up to 213 bytes). After Project Nayuki's QR Code generator (MIT): function
 * patterns, Reed-Solomon over GF(256), interleaving, zigzag placement, and the mask with the
 * lowest penalty (runs, 2x2 blocks, finder-like patterns, balance).
 */
class QrCode private constructor(val size: Int, private val dark: Array<BooleanArray>) {
    operator fun get(x: Int, y: Int) = dark[y][x]

    /** The code as a picture: `scale` px per module, a 4-module white border. */
    fun image(scale: Int): Image {
        val n = (size + 8) * scale
        val img = Image(n, n, IntArray(n * n) { -1 })
        for (y in 0 until size) for (x in 0 until size) if (dark[y][x])
            for (dy in 0 until scale) for (dx in 0 until scale) img.p[((y + 4) * scale + dy) * n + (x + 4) * scale + dx] = 0xff000000.toInt()
        return img
    }

    companion object {
        private val ECC = intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
        private val BLOCKS = intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)

        fun encode(text: String): QrCode {
            val data = text.encodeToByteArray()
            for (ver in 1..10) {
                val capBits = dataCodewords(ver) * 8
                val countBits = if (ver <= 9) 8 else 16
                if (4 + countBits + data.size * 8 > capBits) continue
                val bits = Bits()
                bits.add(4, 4); bits.add(data.size, countBits)
                for (b in data) bits.add(b.toInt() and 0xff, 8)
                bits.add(0, minOf(4, capBits - bits.size))
                bits.add(0, (8 - bits.size % 8) % 8)
                var pad = 0xEC
                while (bits.size < capBits) { bits.add(pad, 8); pad = pad xor (0xEC xor 0x11) }
                return build(ver, interleave(ver, bits.bytes()))
            }
            throw IllegalArgumentException("Text too long for a QR code")
        }

        private fun rawModules(ver: Int): Int {
            var r = (16 * ver + 128) * ver + 64
            if (ver >= 2) { val na = ver / 7 + 2; r -= (25 * na - 10) * na - 55; if (ver >= 7) r -= 36 }
            return r
        }
        private fun dataCodewords(ver: Int) = rawModules(ver) / 8 - ECC[ver] * BLOCKS[ver]

        private fun interleave(ver: Int, data: IntArray): IntArray {
            val nb = BLOCKS[ver]; val eccLen = ECC[ver]; val raw = rawModules(ver) / 8
            val shortBlocks = nb - raw % nb; val shortLen = raw / nb
            val div = rsDivisor(eccLen)
            val blocks = ArrayList<IntArray>()
            var k = 0
            for (i in 0 until nb) {
                val n = shortLen - eccLen + if (i < shortBlocks) 0 else 1
                val dat = data.copyOfRange(k, k + n); k += n
                val ecc = rsRemainder(dat, div)
                val padded = if (i < shortBlocks) dat + intArrayOf(0) else dat
                blocks += padded + ecc
            }
            val out = ArrayList<Int>()
            for (i in blocks[0].indices) for (j in blocks.indices)
                if (i != shortLen - eccLen || j >= shortBlocks) out += blocks[j][i]
            return out.toIntArray()
        }

        private fun mul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) { z = (z shl 1) xor ((z ushr 7) * 0x11D); z = z xor (((y ushr i) and 1) * x) }
            return z
        }
        private fun rsDivisor(deg: Int): IntArray {
            val r = IntArray(deg); r[deg - 1] = 1; var root = 1
            repeat(deg) {
                for (j in r.indices) { r[j] = mul(r[j], root); if (j + 1 < r.size) r[j] = r[j] xor r[j + 1] }
                root = mul(root, 2)
            }
            return r
        }
        private fun rsRemainder(data: IntArray, div: IntArray): IntArray {
            val r = IntArray(div.size)
            for (b in data) {
                val f = b xor r[0]
                for (i in 0 until r.size - 1) r[i] = r[i + 1]
                r[r.size - 1] = 0
                for (i in r.indices) r[i] = r[i] xor mul(div[i], f)
            }
            return r
        }

        private fun build(ver: Int, codewords: IntArray): QrCode {
            val size = ver * 4 + 17
            val m = Array(size) { BooleanArray(size) }
            val fn = Array(size) { BooleanArray(size) }
            fun set(x: Int, y: Int, d: Boolean) { m[y][x] = d; fn[y][x] = true }
            for (i in 0 until size) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
            for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4))
                for (dy in -4..4) for (dx in -4..4) {
                    val x = cx + dx; val y = cy + dy
                    if (x in 0 until size && y in 0 until size) { val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)); set(x, y, d != 2 && d != 4) }
                }
            if (ver > 1) {
                val na = ver / 7 + 2
                val step = (ver * 4 + na * 2 + 1) / (na * 2 - 2) * 2
                val pos = IntArray(na); pos[0] = 6
                var p = size - 7
                for (i in na - 1 downTo 1) { pos[i] = p; p -= step }
                for (i in 0 until na) for (j in 0 until na) {
                    if ((i == 0 && j == 0) || (i == 0 && j == na - 1) || (i == na - 1 && j == 0)) continue
                    for (dy in -2..2) for (dx in -2..2) set(pos[i] + dx, pos[j] + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
                }
            }
            fun format(mask: Int) {
                val d = (0 shl 3) or mask // level M = 0
                var rem = d
                repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
                val bits = ((d shl 10) or rem) xor 0x5412
                fun bit(i: Int) = ((bits ushr i) and 1) != 0
                for (i in 0..5) set(8, i, bit(i))
                set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
                for (i in 9..14) set(14 - i, 8, bit(i))
                for (i in 0..7) set(size - 1 - i, 8, bit(i))
                for (i in 8..14) set(8, size - 15 + i, bit(i))
                set(8, size - 8, true)
            }
            format(0)
            if (ver >= 7) {
                var rem = ver
                repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
                val bits = (ver shl 12) or rem
                for (i in 0..17) { val b = ((bits ushr i) and 1) != 0; val a = size - 11 + i % 3; val c = i / 3; set(a, c, b); set(c, a, b) }
            }
            // data, zigzag from the bottom right
            var i = 0; var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) for (j in 0..1) {
                    val x = right - j
                    val up = ((right + 1) and 2) == 0
                    val y = if (up) size - 1 - vert else vert
                    if (!fn[y][x] && i < codewords.size * 8) { m[y][x] = ((codewords[i ushr 3] ushr (7 - (i and 7))) and 1) != 0; i++ }
                }
                right -= 2
            }
            fun applyMask(mask: Int) {
                for (y in 0 until size) for (x in 0 until size) {
                    val inv = when (mask) {
                        0 -> (x + y) % 2 == 0; 1 -> y % 2 == 0; 2 -> x % 3 == 0; 3 -> (x + y) % 3 == 0
                        4 -> (x / 3 + y / 2) % 2 == 0; 5 -> x * y % 2 + x * y % 3 == 0
                        6 -> (x * y % 2 + x * y % 3) % 2 == 0; else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                    }
                    if (inv && !fn[y][x]) m[y][x] = !m[y][x]
                }
            }
            var best = 0; var bestScore = Int.MAX_VALUE
            for (mask in 0..7) {
                applyMask(mask); format(mask)
                val s = penalty(m, size)
                if (s < bestScore) { bestScore = s; best = mask }
                applyMask(mask) // undo
            }
            applyMask(best); format(best)
            return QrCode(size, m)
        }

        private fun penalty(m: Array<BooleanArray>, n: Int): Int {
            var score = 0
            fun line(get: (Int) -> Boolean) {
                var run = 1
                for (i in 1 until n) {
                    if (get(i) == get(i - 1)) { run++; if (run == 5) score += 3 else if (run > 5) score++ } else run = 1
                }
                // finder-like 1:1:3:1:1 with four light on one side
                for (i in 0..n - 11) {
                    val a = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
                    var f = true; var g = true
                    for (k in 0 until 11) { if (get(i + k) != a[k]) f = false; if (get(i + k) != a[10 - k]) g = false }
                    if (f) score += 40; if (g) score += 40
                }
            }
            for (y in 0 until n) line { m[y][it] }
            for (x in 0 until n) line { m[it][x] }
            var dark = 0
            for (y in 0 until n) for (x in 0 until n) {
                if (m[y][x]) dark++
                if (x < n - 1 && y < n - 1 && m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x] && m[y][x] == m[y + 1][x + 1]) score += 3
            }
            val total = n * n
            val k = (kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1
            return score + maxOf(0, k) * 10
        }
    }

    private class Bits {
        private val b = ArrayList<Boolean>()
        val size get() = b.size
        fun add(v: Int, n: Int) { for (i in n - 1 downTo 0) b += ((v ushr i) and 1) != 0 }
        fun bytes() = IntArray(b.size / 8) { i -> var v = 0; for (k in 0 until 8) v = (v shl 1) or (if (b[i * 8 + k]) 1 else 0); v }
    }
}
