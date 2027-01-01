package dev.imadedis.art

import dev.imadedis.image.Image
import dev.imadedis.image.zlibDeflate
import dev.imadedis.image.zlibInflate
import dev.imadedis.io.Digest
import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock

/**
 * Finished cart pictures kept on disk, so a cart is drawn (decode, composite, Shelf Life) once
 * and then read back in a few milliseconds. One file per cart under `dir`, named by the SHA-1 of
 * its key (the key holds everything that changes how it looks: game, picture file time, colour,
 * look, art set ...): 8 bytes w, h (int32 LE), then the ARGB pixels zlib-compressed. Files are
 * written to a temporary name and renamed, so a half-written file is never read. Trimmed to
 * `trimTo` bytes, oldest first, when over `limit`.
 */
class CartStore(private val dir: File, private val limit: Long = 200L shl 20, private val trimTo: Long = 150L shl 20) {
    private val lock = Lock()
    private var checked = false

    private fun file(key: String) = File(dir, Digest.sha1().also { it.update(key.encodeToByteArray()) }.hex() + ".zz")

    fun has(key: String) = file(key).isFile

    fun get(key: String): Image? {
        val f = file(key)
        val b = try { if (f.isFile) f.readBytes() else return null } catch (_: Exception) { return null }
        if (b.size < 8) return null
        val w = i32(b, 0); val h = i32(b, 4)
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null
        val raw = zlibInflate(b.copyOfRange(8, b.size), w * h * 4) ?: return null
        val p = IntArray(w * h)
        for (i in 0 until w * h) p[i] = (raw[i * 4].toInt() and 0xff) or ((raw[i * 4 + 1].toInt() and 0xff) shl 8) or
            ((raw[i * 4 + 2].toInt() and 0xff) shl 16) or ((raw[i * 4 + 3].toInt() and 0xff) shl 24)
        return Image(w, h, p)
    }

    fun put(key: String, img: Image) {
        lock.withLock { if (!checked) { checked = true; dir.mkdirs(); trim() } }
        val raw = ByteArray(img.w * img.h * 4)
        for (i in 0 until img.w * img.h) {
            val c = img.p[i]
            raw[i * 4] = c.toByte(); raw[i * 4 + 1] = (c shr 8).toByte(); raw[i * 4 + 2] = (c shr 16).toByte(); raw[i * 4 + 3] = (c ushr 24).toByte()
        }
        val z = zlibDeflate(raw) ?: return
        val head = ByteArray(8).also { put32(it, 0, img.w); put32(it, 4, img.h) }
        val f = file(key)
        val tmp = File(dir, "." + f.name + ".tmp")
        try { tmp.writeBytes(head + z); if (!tmp.renameTo(f)) tmp.delete() } catch (_: Exception) { tmp.delete() }
    }

    /** Get it from disk, or make it and keep it. */
    fun getOrMake(key: String, make: () -> Image?): Image? = get(key) ?: make()?.also { put(key, it) }

    private fun trim() {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".zz") }.orEmpty()
        var total = files.sumOf { it.length() }
        if (total <= limit) return
        for (f in files.sortedBy { it.lastModified() }) { if (total <= trimTo) break; total -= f.length(); f.delete() }
    }

    private fun i32(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
    private fun put32(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte(); b[o + 2] = (v shr 16).toByte(); b[o + 3] = (v shr 24).toByte() }
}
