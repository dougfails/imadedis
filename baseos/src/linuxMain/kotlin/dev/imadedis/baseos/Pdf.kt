package dev.imadedis.baseos

import dev.imadedis.image.Image
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import kotlinx.cinterop.*
import platform.posix.*

/**
 * Manuals: PDF pages drawn by PDFium (Chrome's PDF engine, BSD; the prebuilt libpdfium.so from
 * bblanchon/pdfium-binaries in System/imadedis/lib, found with dlopen like libjpeg-turbo). PDFium
 * is not thread-safe, so every call goes through one lock.
 */
object Pdf {
    private val lock = Lock()
    private val lib: COpaquePointer? by lazy {
        listOfNotNull(env("IMADEDIS_LIB")?.let { "$it/libpdfium.so" }, "System/imadedis/lib/libpdfium.so", "libpdfium.so")
            .firstNotNullOfOrNull { dlopen(it, RTLD_NOW) }?.also { l ->
                l.fn<() -> Unit>("FPDF_InitLibrary")?.invoke()
            }
    }
    private fun env(n: String) = getenv(n)?.toKString()
    private fun <F : Function<*>> COpaquePointer.fn(name: String): CPointer<CFunction<F>>? = dlsym(this, name)?.reinterpret()
    private fun <F : Function<*>> f(name: String): CPointer<CFunction<F>>? = lib?.fn(name)

    private val loadDoc by lazy { f<(CPointer<ByteVar>?, CPointer<ByteVar>?) -> COpaquePointer?>("FPDF_LoadDocument") }
    private val closeDoc by lazy { f<(COpaquePointer?) -> Unit>("FPDF_CloseDocument") }
    private val pageCount by lazy { f<(COpaquePointer?) -> Int>("FPDF_GetPageCount") }
    private val loadPage by lazy { f<(COpaquePointer?, Int) -> COpaquePointer?>("FPDF_LoadPage") }
    private val closePage by lazy { f<(COpaquePointer?) -> Unit>("FPDF_ClosePage") }
    private val pageW by lazy { f<(COpaquePointer?) -> Float>("FPDF_GetPageWidthF") }
    private val pageH by lazy { f<(COpaquePointer?) -> Float>("FPDF_GetPageHeightF") }
    private val bmpCreate by lazy { f<(Int, Int, Int) -> COpaquePointer?>("FPDFBitmap_Create") }
    private val bmpFill by lazy { f<(COpaquePointer?, Int, Int, Int, Int, UInt) -> Int>("FPDFBitmap_FillRect") }
    private val bmpBuffer by lazy { f<(COpaquePointer?) -> COpaquePointer?>("FPDFBitmap_GetBuffer") }
    private val bmpStride by lazy { f<(COpaquePointer?) -> Int>("FPDFBitmap_GetStride") }
    private val bmpDestroy by lazy { f<(COpaquePointer?) -> Unit>("FPDFBitmap_Destroy") }
    private val render by lazy { f<(COpaquePointer?, COpaquePointer?, Int, Int, Int, Int, Int, Int) -> Unit>("FPDF_RenderPageBitmap") }

    val available get() = lib != null

    class Doc internal constructor(internal val h: COpaquePointer, val pages: Int)

    fun open(path: String): Doc? = lock.withLock {
        val l = loadDoc ?: return@withLock null
        val d = memScoped { l(path.cstr.ptr, null) } ?: return@withLock null
        Doc(d, pageCount?.invoke(d) ?: 0)
    }

    fun close(d: Doc) = lock.withLock { closeDoc?.invoke(d.h) }

    /** A page's size in points (width, height). */
    fun size(d: Doc, page: Int): Pair<Float, Float>? = lock.withLock {
        val p = loadPage?.invoke(d.h, page) ?: return@withLock null
        try { (pageW?.invoke(p) ?: 0f) to (pageH?.invoke(p) ?: 0f) } finally { closePage?.invoke(p) }
    }

    /** Page `page` drawn at w x h on white (FPDF_ANNOT: form fields and notes too). */
    fun draw(d: Doc, page: Int, w: Int, h: Int): Image? = lock.withLock {
        if (w <= 0 || h <= 0) return@withLock null
        val p = loadPage?.invoke(d.h, page) ?: return@withLock null
        val bmp = bmpCreate?.invoke(w, h, 0)
        try {
            if (bmp == null) return@withLock null
            bmpFill?.invoke(bmp, 0, 0, w, h, 0xFFFFFFFFu)
            render?.invoke(bmp, p, 0, 0, w, h, 0, 0x01)
            val buf = bmpBuffer?.invoke(bmp)?.reinterpret<ByteVar>() ?: return@withLock null
            val stride = bmpStride?.invoke(bmp) ?: (w * 4)
            val out = IntArray(w * h)
            for (y in 0 until h) {
                val row = y * stride
                for (x in 0 until w) {
                    val o = row + x * 4 // BGRx
                    out[y * w + x] = (0xff shl 24) or ((buf[o + 2].toInt() and 0xff) shl 16) or ((buf[o + 1].toInt() and 0xff) shl 8) or (buf[o].toInt() and 0xff)
                }
            }
            Image(w, h, out)
        } finally { bmp?.let { bmpDestroy?.invoke(it) }; closePage?.invoke(p) }
    }
}
