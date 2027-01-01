package dev.imadedis.companion

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR codes for IMadeDis Web sign-in links (ZXing). Pure JVM: modules as a boolean grid. */
object Qr {
    class Grid(val size: Int, private val dark: BooleanArray) { operator fun get(x: Int, y: Int) = dark[y * size + x] }

    fun grid(text: String): Grid {
        val hints = mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        return Grid(m.width, BooleanArray(m.width * m.height) { m.get(it % m.width, it / m.width) })
    }

    /** ARGB pixels, `scale` pixels per module, black on white (for Bitmap.createBitmap). */
    fun pixels(g: Grid, scale: Int): IntArray {
        val n = g.size * scale
        return IntArray(n * n) { i -> if (g[(i % n) / scale, (i / n) / scale]) 0xff000000.toInt() else -1 }
    }
}
