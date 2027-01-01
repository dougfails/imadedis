package dev.imadedis.io

/** SHA-512 (FIPS 180-4); constants generated from their definition (cube / square roots of primes). */
class Sha512 : Digest() {
    private val h = H0.copyOf()
    private val buf = ByteArray(128)
    private var bufLen = 0
    private var total = 0L
    private val w = ULongArray(80)

    override fun update(b: ByteArray, off: Int, len: Int) {
        var o = off; var n = len
        total += len
        while (n > 0) {
            val take = minOf(n, 128 - bufLen)
            b.copyInto(buf, bufLen, o, o + take)
            bufLen += take; o += take; n -= take
            if (bufLen == 128) { compress(); bufLen = 0 }
        }
    }

    override fun digest(): ByteArray {
        val bits = total * 8
        update(byteArrayOf(0x80.toByte()))
        while (bufLen != 112) update(byteArrayOf(0))
        update(ByteArray(8))
        update(ByteArray(8) { (bits ushr (56 - 8 * it)).toByte() })
        return ByteArray(64) { (h[it / 8] shr (56 - 8 * (it % 8))).toByte() }
    }

    private fun rotr(x: ULong, n: Int) = (x shr n) or (x shl (64 - n))

    private fun compress() {
        for (i in 0 until 16) {
            var v = 0UL
            for (j in 0 until 8) v = (v shl 8) or (buf[i * 8 + j].toULong() and 0xffUL)
            w[i] = v
        }
        for (i in 16 until 80) {
            val s0 = rotr(w[i - 15], 1) xor rotr(w[i - 15], 8) xor (w[i - 15] shr 7)
            val s1 = rotr(w[i - 2], 19) xor rotr(w[i - 2], 61) xor (w[i - 2] shr 6)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
        for (i in 0 until 80) {
            val t1 = hh + (rotr(e, 14) xor rotr(e, 18) xor rotr(e, 41)) + ((e and f) xor (e.inv() and g)) + K[i] + w[i]
            val t2 = (rotr(a, 28) xor rotr(a, 34) xor rotr(a, 39)) + ((a and b) xor (a and c) xor (b and c))
            hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }

    companion object {
        private val K = ulongArrayOf(0x428a2f98d728ae22UL,0x7137449123ef65cdUL,0xb5c0fbcfec4d3b2fUL,0xe9b5dba58189dbbcUL,0x3956c25bf348b538UL,0x59f111f1b605d019UL,0x923f82a4af194f9bUL,0xab1c5ed5da6d8118UL,0xd807aa98a3030242UL,0x12835b0145706fbeUL,0x243185be4ee4b28cUL,0x550c7dc3d5ffb4e2UL,0x72be5d74f27b896fUL,0x80deb1fe3b1696b1UL,0x9bdc06a725c71235UL,0xc19bf174cf692694UL,0xe49b69c19ef14ad2UL,0xefbe4786384f25e3UL,0x0fc19dc68b8cd5b5UL,0x240ca1cc77ac9c65UL,0x2de92c6f592b0275UL,0x4a7484aa6ea6e483UL,0x5cb0a9dcbd41fbd4UL,0x76f988da831153b5UL,0x983e5152ee66dfabUL,0xa831c66d2db43210UL,0xb00327c898fb213fUL,0xbf597fc7beef0ee4UL,0xc6e00bf33da88fc2UL,0xd5a79147930aa725UL,0x06ca6351e003826fUL,0x142929670a0e6e70UL,0x27b70a8546d22ffcUL,0x2e1b21385c26c926UL,0x4d2c6dfc5ac42aedUL,0x53380d139d95b3dfUL,0x650a73548baf63deUL,0x766a0abb3c77b2a8UL,0x81c2c92e47edaee6UL,0x92722c851482353bUL,0xa2bfe8a14cf10364UL,0xa81a664bbc423001UL,0xc24b8b70d0f89791UL,0xc76c51a30654be30UL,0xd192e819d6ef5218UL,0xd69906245565a910UL,0xf40e35855771202aUL,0x106aa07032bbd1b8UL,0x19a4c116b8d2d0c8UL,0x1e376c085141ab53UL,0x2748774cdf8eeb99UL,0x34b0bcb5e19b48a8UL,0x391c0cb3c5c95a63UL,0x4ed8aa4ae3418acbUL,0x5b9cca4f7763e373UL,0x682e6ff3d6b2b8a3UL,0x748f82ee5defb2fcUL,0x78a5636f43172f60UL,0x84c87814a1f0ab72UL,0x8cc702081a6439ecUL,0x90befffa23631e28UL,0xa4506cebde82bde9UL,0xbef9a3f7b2c67915UL,0xc67178f2e372532bUL,0xca273eceea26619cUL,0xd186b8c721c0c207UL,0xeada7dd6cde0eb1eUL,0xf57d4f7fee6ed178UL,0x06f067aa72176fbaUL,0x0a637dc5a2c898a6UL,0x113f9804bef90daeUL,0x1b710b35131c471bUL,0x28db77f523047d84UL,0x32caab7b40c72493UL,0x3c9ebe0a15c9bebcUL,0x431d67c49c100d4cUL,0x4cc5d4becb3e42b6UL,0x597f299cfc657e2aUL,0x5fcb6fab3ad6faecUL,0x6c44198c4a475817UL)
        private val H0 = ulongArrayOf(0x6a09e667f3bcc908UL,0xbb67ae8584caa73bUL,0x3c6ef372fe94f82bUL,0xa54ff53a5f1d36f1UL,0x510e527fade682d1UL,0x9b05688c2b3e6c1fUL,0x1f83d9abfb41bd6bUL,0x5be0cd19137e2179UL)
        fun of(b: ByteArray): ByteArray = Sha512().apply { update(b) }.digest()
    }
}

/**
 * Ed25519 signature checking (RFC 8032), after TweetNaCl's crypto_sign_open (16-limb field
 * elements like [X25519]). Only verification: IMadeDis checks its update files against the
 * project's public key; signing happens on the developer's machine with OpenSSL.
 */
object Ed25519 {
    private fun gf(vararg v: Int) = LongArray(16).also { for (i in v.indices) it[i] = v[i].toLong() }
    private val D = gf(0x78a3, 0x1359, 0x4dca, 0x75eb, 0xd8ab, 0x4141, 0x0a4d, 0x0070, 0xe898, 0x7779, 0x4079, 0x8cc7, 0xfe73, 0x2b6f, 0x6cee, 0x5203)
    private val D2 = gf(0xf159, 0x26b2, 0x9b94, 0xebd6, 0xb156, 0x8283, 0x149a, 0x00e0, 0xd130, 0xeef3, 0x80f2, 0x198e, 0xfce7, 0x56df, 0xd9dc, 0x2406)
    private val X = gf(0xd51a, 0x8f25, 0x2d60, 0xc956, 0xa7b2, 0x9525, 0xc760, 0x692c, 0xdc5c, 0xfdd6, 0xe231, 0xc0a4, 0x53fe, 0xcd6e, 0x36d3, 0x2169)
    private val Y = gf(0x6658, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666)
    private val I = gf(0xa0b0, 0x4a0e, 0x1b27, 0xc4ee, 0xe478, 0xad2f, 0x1806, 0x2f43, 0xd7a7, 0x3dfb, 0x0099, 0x2b4d, 0xdf0b, 0x4fc1, 0x2480, 0x2b83)
    private val L = longArrayOf(0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x10)

    private fun car(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) o[i + 1] += c - 1 else o[0] += 38 * (c - 1)
            o[i] -= c shl 16
        }
    }
    private fun sel(p: LongArray, q: LongArray, b: Int) {
        val c = (b - 1).toLong().inv()
        for (i in 0 until 16) { val t = c and (p[i] xor q[i]); p[i] = p[i] xor t; q[i] = q[i] xor t }
    }
    private fun pack25519(o: ByteArray, n: LongArray) {
        val t = n.copyOf(); val m = LongArray(16)
        car(t); car(t); car(t)
        repeat(2) {
            m[0] = t[0] - 0xffed
            for (i in 1 until 15) { m[i] = t[i] - 0xffff - ((m[i - 1] shr 16) and 1); m[i - 1] = m[i - 1] and 0xffff }
            m[15] = t[15] - 0x7fff - ((m[14] shr 16) and 1)
            val b = ((m[15] shr 16) and 1).toInt()
            m[14] = m[14] and 0xffff
            sel(t, m, 1 - b)
        }
        for (i in 0 until 16) { o[2 * i] = (t[i] and 0xff).toByte(); o[2 * i + 1] = (t[i] shr 8).toByte() }
    }
    private fun unpack25519(o: LongArray, n: ByteArray) {
        for (i in 0 until 16) o[i] = (n[2 * i].toLong() and 0xff) + ((n[2 * i + 1].toLong() and 0xff) shl 8)
        o[15] = o[15] and 0x7fff
    }
    private fun neq(a: LongArray, b: LongArray): Boolean {
        val c = ByteArray(32); val d = ByteArray(32); pack25519(c, a); pack25519(d, b)
        return !c.contentEquals(d)
    }
    private fun par(a: LongArray): Int { val d = ByteArray(32); pack25519(d, a); return d[0].toInt() and 1 }
    private fun A(o: LongArray, a: LongArray, b: LongArray) { for (i in 0 until 16) o[i] = a[i] + b[i] }
    private fun Z(o: LongArray, a: LongArray, b: LongArray) { for (i in 0 until 16) o[i] = a[i] - b[i] }
    private fun M(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0 until 16) for (j in 0 until 16) t[i + j] += a[i] * b[j]
        for (i in 0 until 15) t[i] += 38 * t[i + 16]
        for (i in 0 until 16) o[i] = t[i]
        car(o); car(o)
    }
    private fun S(o: LongArray, a: LongArray) = M(o, a, a)
    private fun inv(o: LongArray, i: LongArray) {
        val c = i.copyOf()
        for (a in 253 downTo 0) { S(c, c); if (a != 2 && a != 4) M(c, c, i) }
        c.copyInto(o)
    }
    private fun pow2523(o: LongArray, i: LongArray) {
        val c = i.copyOf()
        for (a in 250 downTo 0) { S(c, c); if (a != 1) M(c, c, i) }
        c.copyInto(o)
    }

    private fun point() = Array(4) { LongArray(16) }

    private fun add(p: Array<LongArray>, q: Array<LongArray>) {
        val a = LongArray(16); val b = LongArray(16); val c = LongArray(16); val d = LongArray(16); val t = LongArray(16)
        val e = LongArray(16); val f = LongArray(16); val g = LongArray(16); val h = LongArray(16)
        Z(a, p[1], p[0]); Z(t, q[1], q[0]); M(a, a, t)
        A(b, p[0], p[1]); A(t, q[0], q[1]); M(b, b, t)
        M(c, p[3], q[3]); M(c, c, D2)
        M(d, p[2], q[2]); A(d, d, d)
        Z(e, b, a); Z(f, d, c); A(g, d, c); A(h, b, a)
        M(p[0], e, f); M(p[1], h, g); M(p[2], g, f); M(p[3], e, h)
    }
    private fun cswap(p: Array<LongArray>, q: Array<LongArray>, b: Int) { for (i in 0 until 4) sel(p[i], q[i], b) }
    private fun pack(r: ByteArray, p: Array<LongArray>) {
        val tx = LongArray(16); val ty = LongArray(16); val zi = LongArray(16)
        inv(zi, p[2]); M(tx, p[0], zi); M(ty, p[1], zi)
        pack25519(r, ty)
        r[31] = (r[31].toInt() xor (par(tx) shl 7)).toByte()
    }
    private fun scalarmult(p: Array<LongArray>, q: Array<LongArray>, s: ByteArray) {
        p[0].fill(0); p[1].fill(0); p[1][0] = 1; p[2].fill(0); p[2][0] = 1; p[3].fill(0)
        for (i in 255 downTo 0) {
            val b = (s[i / 8].toInt() shr (i and 7)) and 1
            cswap(p, q, b); add(q, p); add(p, p); cswap(p, q, b)
        }
    }
    private fun scalarbase(p: Array<LongArray>, s: ByteArray) {
        val q = point()
        X.copyInto(q[0]); Y.copyInto(q[1]); q[2][0] = 1; M(q[3], X, Y)
        scalarmult(p, q, s)
    }

    /** x (64 bytes, little-endian) mod the group order L, into 32 bytes. */
    private fun modL(r: ByteArray, x: LongArray) {
        for (i in 63 downTo 32) {
            var carry = 0L
            var j = i - 32
            while (j < i - 12) {
                x[j] += carry - 16 * x[i] * L[j - (i - 32)]
                carry = (x[j] + 128) shr 8
                x[j] -= carry shl 8
                j++
            }
            x[j] += carry
            x[i] = 0
        }
        var carry = 0L
        for (j in 0 until 32) { x[j] += carry - (x[31] shr 4) * L[j]; carry = x[j] shr 8; x[j] = x[j] and 255 }
        for (j in 0 until 32) x[j] -= carry * L[j]
        for (i in 0 until 32) { x[i + 1] += x[i] shr 8; r[i] = (x[i] and 255).toByte() }
    }
    private fun reduce(h: ByteArray): ByteArray {
        val x = LongArray(64) { h[it].toLong() and 0xff }
        return ByteArray(32).also { modL(it, x) }
    }

    /** -A for the public key A (so h * (-A) + s * B == R for a good signature); null if not a curve point. */
    private fun unpackneg(r: Array<LongArray>, p: ByteArray): Boolean {
        val t = LongArray(16); val chk = LongArray(16); val num = LongArray(16); val den = LongArray(16)
        val den2 = LongArray(16); val den4 = LongArray(16); val den6 = LongArray(16)
        r[2].fill(0); r[2][0] = 1
        unpack25519(r[1], p)
        S(num, r[1]); M(den, num, D); Z(num, num, r[2]); A(den, r[2], den)
        S(den2, den); S(den4, den2); M(den6, den4, den2)
        M(t, den6, num); M(t, t, den)
        pow2523(t, t)
        M(t, t, num); M(t, t, den); M(t, t, den); M(r[0], t, den)
        S(chk, r[0]); M(chk, chk, den)
        if (neq(chk, num)) M(r[0], r[0], I)
        S(chk, r[0]); M(chk, chk, den)
        if (neq(chk, num)) return false
        if (par(r[0]) == ((p[31].toInt() and 0xff) shr 7)) Z(r[0], LongArray(16), r[0])
        M(r[3], r[0], r[1])
        return true
    }

    /** Whether `sig` (64 bytes) is `publicKey`'s (32 bytes) signature of `message`. */
    fun verify(publicKey: ByteArray, message: ByteArray, sig: ByteArray): Boolean {
        if (publicKey.size != 32 || sig.size != 64) return false
        // S must be below L (RFC 8032 5.1.7), so a signature can't be altered into another valid one
        for (i in 31 downTo 0) {
            val s = sig[32 + i].toLong() and 0xff
            if (s < L[i]) break
            if (s > L[i]) return false
            if (i == 0) return false
        }
        val q = point()
        if (!unpackneg(q, publicKey)) return false
        val h = reduce(Sha512().apply { update(sig, 0, 32); update(publicKey); update(message) }.digest())
        val p = point()
        scalarmult(p, q, h)
        val b = point()
        scalarbase(b, sig.copyOfRange(32, 64))
        add(p, b)
        val t = ByteArray(32)
        pack(t, p)
        return t.contentEquals(sig.copyOfRange(0, 32))
    }
}
