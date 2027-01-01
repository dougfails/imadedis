package dev.imadedis.io

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ed25519 and SHA-512 checked against OpenSSL (signatures made with `openssl pkeyutl -sign -rawin`) and hashlib. */
class Ed25519Test {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    private val pub = hex("bb80d3cd73a66a18bf3818ff6b91f5667e35b69ab92908ab7331e90bfb1d2c5b")
    private val vectors = listOf(
        Triple(hex(""), hex("f0bf495a86c8669f1a272e587c1239056147c8ea979891c4efbe6b34d5ca399124a96174f1ffeb9517c898de84ac179a1de6761b28040d7ab0d9f6d8300e1b01"), true),
        Triple(hex("616263"), hex("beb07bf8ec1d715f494873f64da5080bfd341b85b47ecefa6c43ade4110c0591248783718540889fd4a31287dbb83e8fa0fb98b00d991db4bfa25a1cddf7860c"), true),
        Triple(ByteArray(300) { 'x'.code.toByte() }, hex("145c81db73a92ad06a7fd5cea30f19060ee186780262fc29f71ab61f164bb9f13cd6ed16992ca5b831effeb748ba30db21147d1dc2e2f4e3045312d2413ddd00"), true),
    )

    @Test fun sha512() {
        assertEquals("cf83e1357eefb8bdf1542850d66d8007d620e4050b5715dc83f4a921d36ce9ce47d0d13c5d85f2b0ff8318d2877eec2f63b931bd47417a81a538327af927da3e", Sha512.of(ByteArray(0)).hex())
        assertEquals("ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f", Sha512.of("abc".encodeToByteArray()).hex())
        assertEquals("0dc240ae43b18eeacef4d7d8d64b945ade43c989b724d7c7062a8029f3343caa322b9fbf42d9ff0cda98f3d7ac5a560ca219b2e73cc041f37052dfa4e84ae624", Sha512.of(ByteArray(300) { 'x'.code.toByte() }).hex())
    }

    @Test fun goodSignaturesPass() {
        for ((m, s, _) in vectors) assertTrue(Ed25519.verify(pub, m, s))
    }

    @Test fun anythingChangedFails() {
        for ((m, s, _) in vectors) {
            assertFalse(Ed25519.verify(pub, m + byteArrayOf(1), s), "message changed")
            for (i in listOf(0, 31, 32, 63)) {
                val bad = s.copyOf(); bad[i] = (bad[i].toInt() xor 1).toByte()
                assertFalse(Ed25519.verify(pub, m, bad), "signature byte $i changed")
            }
            val otherKey = pub.copyOf(); otherKey[5] = (otherKey[5].toInt() xor 4).toByte()
            assertFalse(Ed25519.verify(otherKey, m, s), "other key")
        }
        assertFalse(Ed25519.verify(pub, ByteArray(0), ByteArray(63)))
    }
}
