package dev.imadedis.companion

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Test

class QrTest {
    private fun decode(px: IntArray, w: Int, h: Int) =
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, px)))).text

    @Test fun signInLinkRoundTrips() {
        val url = "http://192.0.2.10:8123/?key=abcdefghijkmnpqrstuvwxyz"
        val g = Qr.grid(url)
        val n = g.size * 4
        assertEquals(url, decode(Qr.pixels(g, 4), n, n))
    }

}
