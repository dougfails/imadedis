package dev.imadedis.image

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BmpTest {
    @Test fun roundTripKeepsPixelsAndUsesBaseOsLayout() {
        // an odd width, so rows need padding
        val w = 7; val h = 3
        val img = Image(w, h, IntArray(w * h) { i -> (0xff shl 24) or ((i * 11 and 0xff) shl 16) or ((i * 23 and 0xff) shl 8) or (i * 37 and 0xff) })
        val b = Bmp.encode(img)
        assertEquals(54 + ((w * 3 + 3) and 3.inv()) * h, b.size)
        assertEquals(24, b[28].toInt()) // 24 bits per pixel, as BaseOS's boot logo
        val back = Bmp.decode(b)!!
        assertEquals(w, back.w); assertEquals(h, back.h)
        assertContentEquals(img.p, back.p)
    }
}
