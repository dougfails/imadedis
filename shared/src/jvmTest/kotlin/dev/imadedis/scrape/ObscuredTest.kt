package dev.imadedis.scrape

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ObscuredTest {
    /** The build scripts' formula (app/ and baseos/build.gradle.kts), copied. */
    private fun obscure(name: String, value: String): String {
        if (value.isEmpty()) return ""
        val pad = java.security.MessageDigest.getInstance("SHA-256").digest("imadedis:$name".toByteArray())
        return value.toByteArray(Charsets.UTF_8).mapIndexed { i, b -> "%02x".format((b.toInt() xor pad[i % pad.size].toInt()) and 0xff) }.joinToString("")
    }

    @Test fun roundTrips() {
        for (v in listOf("a", "someDev", "p@ss w0rd \"quoted\" \\ $ é", "x".repeat(70))) {
            for (n in listOf("devid", "devpassword")) {
                val h = obscure(n, v)
                assertFalse(h.contains(v), "the value must not show in the build")
                assertEquals(v, Obscured.reveal(n, h))
            }
        }
        assertEquals("", Obscured.reveal("devid", ""))
    }
}
