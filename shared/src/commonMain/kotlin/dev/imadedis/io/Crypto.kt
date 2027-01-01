package dev.imadedis.io

/**
 * The cryptography built-in sync needs, in common Kotlin so every build runs the same code:
 * SHA-256, HMAC-SHA-256 and HKDF (RFC 6234 / 2104 / 5869), ChaCha20-Poly1305 (RFC 8439) and
 * X25519 (RFC 7748, after TweetNaCl's field arithmetic). Checked against the RFCs' test vectors
 * (CryptoTest). Secrets come from [secureRandomBytes] (the system's cryptographic source).
 */
class Sha256 : Digest() {
    private val h = intArrayOf(0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19)
    private val block = ByteArray(64)
    private var fill = 0
    private var total = 0L
    private val w = IntArray(64)

    override fun update(b: ByteArray, off: Int, len: Int) {
        var i = off
        val end = off + len
        total += len
        while (i < end) {
            val n = minOf(64 - fill, end - i)
            b.copyInto(block, fill, i, i + n)
            fill += n; i += n
            if (fill == 64) { compress(); fill = 0 }
        }
    }

    override fun digest(): ByteArray {
        val bits = total * 8
        update(byteArrayOf(0x80.toByte()))
        while (fill != 56) update(byteArrayOf(0))
        val len = ByteArray(8) { (bits ushr (56 - 8 * it)).toByte() }
        update(len)
        return ByteArray(32) { (h[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
    }

    private fun compress() {
        for (t in 0 until 16) w[t] = ((block[4 * t].toInt() and 0xff) shl 24) or ((block[4 * t + 1].toInt() and 0xff) shl 16) or
            ((block[4 * t + 2].toInt() and 0xff) shl 8) or (block[4 * t + 3].toInt() and 0xff)
        for (t in 16 until 64) {
            val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
            val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
            w[t] = w[t - 16] + s0 + w[t - 7] + s1
        }
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
        for (t in 0 until 64) {
            val t1 = hh + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) + ((e and f) xor (e.inv() and g)) + K[t] + w[t]
            val t2 = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) + ((a and b) xor (a and c) xor (b and c))
            hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }

    companion object {
        private val K = intArrayOf(
            0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
            -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
            -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
            -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
            0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
            -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0xbf1ca7b, 0x106aa070,
            0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
            0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e)

        fun of(b: ByteArray): ByteArray = Sha256().apply { update(b) }.digest()
    }
}

object Hmac {
    fun sha256(key: ByteArray, msg: ByteArray): ByteArray {
        val k = (if (key.size > 64) Sha256.of(key) else key).copyOf(64)
        val inner = Sha256().apply { update(ByteArray(64) { (k[it].toInt() xor 0x36).toByte() }); update(msg) }.digest()
        return Sha256().apply { update(ByteArray(64) { (k[it].toInt() xor 0x5c).toByte() }); update(inner) }.digest()
    }
}

object Hkdf {
    /** HKDF-SHA-256: `len` bytes of key from the input key material. */
    fun sha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val prk = Hmac.sha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(len)
        var t = ByteArray(0); var pos = 0; var n = 1
        while (pos < len) {
            t = Hmac.sha256(prk, t + info + byteArrayOf(n.toByte()))
            val k = minOf(32, len - pos); t.copyInto(out, pos, 0, k); pos += k; n++
        }
        return out
    }
}

/** ChaCha20-Poly1305 AEAD (RFC 8439): 32-byte key, 12-byte nonce, 16-byte tag appended. */
object ChaChaPoly {
    class BadMessage : Exception("message failed authentication")

    fun seal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        val ct = plain.copyOf(); xor(key, nonce, 1, ct)
        return ct + tag(key, nonce, aad, ct)
    }

    fun open(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        if (sealed.size < 16) throw BadMessage()
        val ct = sealed.copyOf(sealed.size - 16)
        val want = tag(key, nonce, aad, ct)
        var d = 0
        for (i in 0 until 16) d = d or (want[i].toInt() xor sealed[ct.size + i].toInt())
        if (d != 0) throw BadMessage()
        xor(key, nonce, 1, ct)
        return ct
    }

    private fun tag(key: ByteArray, nonce: ByteArray, aad: ByteArray, ct: ByteArray): ByteArray {
        val otk = block(key, nonce, 0).copyOf(32)
        fun pad(n: Int) = ByteArray((16 - n % 16) % 16)
        fun le64(v: Long) = ByteArray(8) { (v ushr (8 * it)).toByte() }
        return poly1305(otk, aad + pad(aad.size) + ct + pad(ct.size) + le64(aad.size.toLong()) + le64(ct.size.toLong()))
    }

    private fun xor(key: ByteArray, nonce: ByteArray, counter0: Int, data: ByteArray) {
        var c = counter0; var off = 0
        while (off < data.size) {
            val ks = block(key, nonce, c++)
            val n = minOf(64, data.size - off)
            for (i in 0 until n) data[off + i] = (data[off + i].toInt() xor ks[i].toInt()).toByte()
            off += n
        }
    }

    private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)

    fun block(key: ByteArray, nonce: ByteArray, counter: Int): ByteArray {
        val s = IntArray(16)
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = le32(key, 4 * i)
        s[12] = counter
        for (i in 0 until 3) s[13 + i] = le32(nonce, 4 * i)
        val x = s.copyOf()
        fun qr(a: Int, b: Int, c: Int, d: Int) {
            x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(16)
            x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(12)
            x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(8)
            x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(7)
        }
        repeat(10) {
            qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15)
            qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14)
        }
        val out = ByteArray(64)
        for (i in 0 until 16) { val v = x[i] + s[i]; for (k in 0 until 4) out[4 * i + k] = (v ushr (8 * k)).toByte() }
        return out
    }

    /** Poly1305 (poly1305-donna's 26-bit limbs). */
    fun poly1305(key: ByteArray, msg: ByteArray): ByteArray {
        val m26 = 0x3ffffffL
        fun u32(b: ByteArray, o: Int) = le32(b, o).toLong() and 0xffffffffL
        val r0 = u32(key, 0) and 0x3ffffff; val r1 = (u32(key, 3) ushr 2) and 0x3ffff03
        val r2 = (u32(key, 6) ushr 4) and 0x3ffc0ff; val r3 = (u32(key, 9) ushr 6) and 0x3f03fff
        val r4 = (u32(key, 12) ushr 8) and 0x00fffff
        val s1 = r1 * 5; val s2 = r2 * 5; val s3 = r3 * 5; val s4 = r4 * 5
        var h0 = 0L; var h1 = 0L; var h2 = 0L; var h3 = 0L; var h4 = 0L
        var off = 0
        val blk = ByteArray(17)
        while (off < msg.size) {
            val n = minOf(16, msg.size - off)
            blk.fill(0); msg.copyInto(blk, 0, off, off + n)
            val hibit = if (n == 16) 1L shl 24 else { blk[n] = 1; 0L }
            h0 += u32(blk, 0) and m26; h1 += (u32(blk, 3) ushr 2) and m26; h2 += (u32(blk, 6) ushr 4) and m26
            h3 += (u32(blk, 9) ushr 6) and m26; h4 += (u32(blk, 12) ushr 8) or hibit
            val d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            var d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
            var d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
            var d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
            var d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0
            var c = d0 ushr 26; h0 = d0 and m26
            d1 += c; c = d1 ushr 26; h1 = d1 and m26
            d2 += c; c = d2 ushr 26; h2 = d2 and m26
            d3 += c; c = d3 ushr 26; h3 = d3 and m26
            d4 += c; c = d4 ushr 26; h4 = d4 and m26
            h0 += c * 5; c = h0 ushr 26; h0 = h0 and m26; h1 += c
            off += n
        }
        var c = h1 ushr 26; h1 = h1 and m26; h2 += c; c = h2 ushr 26; h2 = h2 and m26
        h3 += c; c = h3 ushr 26; h3 = h3 and m26; h4 += c; c = h4 ushr 26; h4 = h4 and m26
        h0 += c * 5; c = h0 ushr 26; h0 = h0 and m26; h1 += c
        var g0 = h0 + 5; c = g0 ushr 26; g0 = g0 and m26
        var g1 = h1 + c; c = g1 ushr 26; g1 = g1 and m26
        var g2 = h2 + c; c = g2 ushr 26; g2 = g2 and m26
        var g3 = h3 + c; c = g3 ushr 26; g3 = g3 and m26
        val g4 = h4 + c - (1L shl 26)
        // h >= p when g4 did not go negative: then take g (h - p)
        if (g4 >= 0) { h0 = g0; h1 = g1; h2 = g2; h3 = g3; h4 = g4 }
        val w0 = (h0 or (h1 shl 26)) and 0xffffffffL
        val w1 = ((h1 ushr 6) or (h2 shl 20)) and 0xffffffffL
        val w2 = ((h2 ushr 12) or (h3 shl 14)) and 0xffffffffL
        val w3 = ((h3 ushr 18) or (h4 shl 8)) and 0xffffffffL
        var f = w0 + u32(key, 16); val o0 = f and 0xffffffffL
        f = w1 + u32(key, 20) + (f ushr 32); val o1 = f and 0xffffffffL
        f = w2 + u32(key, 24) + (f ushr 32); val o2 = f and 0xffffffffL
        f = w3 + u32(key, 28) + (f ushr 32); val o3 = f and 0xffffffffL
        val out = ByteArray(16)
        for ((i, v) in longArrayOf(o0, o1, o2, o3).withIndex()) for (k in 0 until 4) out[4 * i + k] = (v ushr (8 * k)).toByte()
        return out
    }
}

/** X25519 (RFC 7748), field arithmetic after TweetNaCl (16 limbs of 16 bits). */
object X25519 {
    private fun gf() = LongArray(16)
    private val A121665 = gf().also { it[0] = 0xDB41; it[1] = 1 }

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
    private fun pack(o: ByteArray, n: LongArray) {
        val t = n.copyOf(); val m = gf()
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
    private fun unpack(o: LongArray, n: ByteArray) {
        for (i in 0 until 16) o[i] = (n[2 * i].toLong() and 0xff) + ((n[2 * i + 1].toLong() and 0xff) shl 8)
        o[15] = o[15] and 0x7fff
    }
    private fun add(o: LongArray, a: LongArray, b: LongArray) { for (i in 0 until 16) o[i] = a[i] + b[i] }
    private fun sub(o: LongArray, a: LongArray, b: LongArray) { for (i in 0 until 16) o[i] = a[i] - b[i] }
    private fun mul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0 until 16) for (j in 0 until 16) t[i + j] += a[i] * b[j]
        for (i in 0 until 15) t[i] += 38 * t[i + 16]
        for (i in 0 until 16) o[i] = t[i]
        car(o); car(o)
    }
    private fun sq(o: LongArray, a: LongArray) = mul(o, a, a)
    private fun inv(o: LongArray, i: LongArray) {
        val c = i.copyOf()
        for (a in 253 downTo 0) { sq(c, c); if (a != 2 && a != 4) mul(c, c, i) }
        c.copyInto(o)
    }

    /** n * p on the curve (both 32 bytes, little-endian u-coordinates). */
    fun scalarMult(n: ByteArray, p: ByteArray): ByteArray {
        val z = n.copyOf(32)
        z[31] = ((n[31].toInt() and 127) or 64).toByte(); z[0] = (z[0].toInt() and 248).toByte()
        val x = gf(); unpack(x, p)
        val a = gf(); val b = x.copyOf(); val c = gf(); val d = gf(); val e = gf(); val f = gf()
        a[0] = 1; d[0] = 1
        for (i in 254 downTo 0) {
            val r = (z[i shr 3].toInt() shr (i and 7)) and 1
            sel(a, b, r); sel(c, d, r)
            add(e, a, c); sub(a, a, c); add(c, b, d); sub(b, b, d); sq(d, e); sq(f, a)
            mul(a, c, a); mul(c, b, e); add(e, a, c); sub(a, a, c); sq(b, a); sub(c, d, f)
            mul(a, c, A121665); add(a, a, d); mul(c, c, a); mul(a, d, f); mul(d, b, x); sq(b, e)
            sel(a, b, r); sel(c, d, r)
        }
        inv(c, c); mul(a, a, c)
        return ByteArray(32).also { pack(it, a) }
    }

    private val BASE = ByteArray(32).also { it[0] = 9 }
    fun publicKey(secret: ByteArray): ByteArray = scalarMult(secret, BASE)
    fun newSecret(): ByteArray = secureRandomBytes(32)
}

/** Bytes from the system's cryptographic random source (JVM: SecureRandom; Linux: /dev/urandom). */
expect fun secureRandomBytes(n: Int): ByteArray
