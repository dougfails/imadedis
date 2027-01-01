package dev.imadedis.io

import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.fail
import kotlin.test.Test

/** The official test vectors of each RFC. */
class CryptoCommonTest {
    private fun hex(s: String) = s.replace(Regex("[^0-9a-fA-F]"), "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hx() = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    @Test fun sha256() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.of("abc".encodeToByteArray()).hx())
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.of(ByteArray(0)).hx())
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.of("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()).hx())
        val d = Sha256(); val a = ByteArray(1000) { 'a'.code.toByte() }; repeat(1000) { d.update(a) }
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", d.digest().hx())
    }

    @Test fun hmacAndHkdf() {
        assertEquals("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7", Hmac.sha256(ByteArray(20) { 0x0b }, "Hi There".encodeToByteArray()).hx())
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            Hkdf.sha256(ByteArray(22) { 0x0b }, hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42).hx())
    }

    @Test fun chacha20Block() {
        val out = ChaChaPoly.block(ByteArray(32) { it.toByte() }, hex("000000090000004a00000000"), 1)
        assertEquals("10f1e7e4d13b5915500fdd1fa32071c4c7d1f4c733c068030422aa9ac3d46c4e", out.copyOf(32).hx())
    }

    @Test fun poly1305() {
        val key = hex("85d6be7857556d337f4452fe42d506a80103808afb0db2fd4abff6af4149f51b")
        assertEquals("a8061dc1305136c6c22b8baf0c0127a9", ChaChaPoly.poly1305(key, "Cryptographic Forum Research Group".encodeToByteArray()).hx())
    }

    @Test fun aead() {
        val plain = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.".encodeToByteArray()
        val key = ByteArray(32) { (0x80 + it).toByte() }
        val nonce = hex("070000004041424344454647"); val aad = hex("50515253c0c1c2c3c4c5c6c7")
        val sealed = ChaChaPoly.seal(key, nonce, plain, aad)
        assertEquals("d31a8d34648e60db7b86afbc53ef7ec2", sealed.copyOf(16).hx())
        assertEquals("1ae10b594f09e26a7e902ecbd0600691", sealed.copyOfRange(sealed.size - 16, sealed.size).hx())
        assertContentEquals(plain, ChaChaPoly.open(key, nonce, sealed, aad))
        sealed[3] = (sealed[3].toInt() xor 1).toByte()
        try { ChaChaPoly.open(key, nonce, sealed, aad); fail("tampered message opened") } catch (_: ChaChaPoly.BadMessage) {}
        // every length up to a few blocks round-trips (partial Poly1305 blocks, partial keystream blocks)
        for (n in 0..200) { val p = ByteArray(n) { (it * 7).toByte() }; assertContentEquals(p, ChaChaPoly.open(key, nonce, ChaChaPoly.seal(key, nonce, p))) }
    }

    @Test fun x25519() {
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552",
            X25519.scalarMult(hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"), hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")).hx())
        val alice = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bob = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", X25519.publicKey(alice).hx())
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", X25519.publicKey(bob).hx())
        val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(shared, X25519.scalarMult(alice, X25519.publicKey(bob)).hx())
        assertEquals(shared, X25519.scalarMult(bob, X25519.publicKey(alice)).hx())
        // fresh secrets agree too
        val a = X25519.newSecret(); val b = X25519.newSecret()
        assertContentEquals(X25519.scalarMult(a, X25519.publicKey(b)), X25519.scalarMult(b, X25519.publicKey(a)))
    }
}
