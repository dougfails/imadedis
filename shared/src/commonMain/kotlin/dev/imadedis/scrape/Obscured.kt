package dev.imadedis.scrape

import dev.imadedis.io.Sha256

/**
 * The ScreenScraper developer login is built into release binaries (every open-source ScreenScraper
 * client has to). It is kept out of plain sight: the build stores each value XORed with a SHA-256
 * keystream of "imadedis:<name>" as hex, so it does not show up in `strings` or a text search of the
 * APK / binary. This only stops casual finding, not someone who reads this code; if the login is
 * ever abused, ScreenScraper can reset it. The same formula is in app/ and baseos/build.gradle.kts.
 */
object Obscured {
    fun reveal(name: String, hex: String): String {
        if (hex.isEmpty()) return ""
        val pad = Sha256().also { val b = "imadedis:$name".encodeToByteArray(); it.update(b, 0, b.size) }.digest()
        val out = ByteArray(hex.length / 2) { i ->
            (hex.substring(i * 2, i * 2 + 2).toInt(16) xor (pad[i % pad.size].toInt() and 0xff)).toByte()
        }
        return out.decodeToString()
    }
}
