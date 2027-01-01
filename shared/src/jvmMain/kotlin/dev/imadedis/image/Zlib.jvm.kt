package dev.imadedis.image

actual fun zlibInflate(data: ByteArray, size: Int): ByteArray? = try {
    val inf = java.util.zip.Inflater()
    inf.setInput(data)
    val out = ByteArray(size)
    var n = 0
    while (n < size && !inf.finished()) { val k = inf.inflate(out, n, size - n); if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break; n += k }
    inf.end()
    if (n == size) out else null
} catch (_: Exception) { null }

actual fun platformJpeg(bytes: ByteArray, maxSide: Int): Image? = null

actual fun zlibDeflate(data: ByteArray): ByteArray? = try {
    val d = java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)
    d.setInput(data); d.finish()
    val out = java.io.ByteArrayOutputStream(data.size / 2 + 64)
    val buf = ByteArray(65536)
    while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
    d.end(); out.toByteArray()
} catch (_: Exception) { null }

actual fun rawInflate(data: ByteArray, size: Int): ByteArray? = try {
    val inf = java.util.zip.Inflater(true)
    inf.setInput(data)
    val out = ByteArray(size)
    var n = 0
    while (n < size && !inf.finished()) { val k = inf.inflate(out, n, size - n); if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break; n += k }
    inf.end()
    if (n == size) out else null
} catch (_: Exception) { null }
