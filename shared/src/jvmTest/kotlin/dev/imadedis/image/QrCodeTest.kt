package dev.imadedis.image

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals

class QrCodeTest {
    private fun read(img: Image): String =
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(img.w, img.h, img.p)))).text

    @Test fun zxingReadsWhatWeWrite() {
        val texts = listOf("a", "http://192.0.2.20:8123/?key=abcdefghijkmnpqrstuvwxyz",
            "http://192.0.2.10:8123/?key=" + "x".repeat(24) + "&more=" + "y".repeat(60), "é ✓ 日本".repeat(5), "z".repeat(200))
        for (t in texts) assertEquals(t, read(QrCode.encode(t).image(4)), "text of ${t.length}")
    }
}
