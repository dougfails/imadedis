package dev.imadedis.image

import dev.imadedis.io.Lock
import dev.imadedis.io.env
import dev.imadedis.io.withLock
import kotlinx.cinterop.*
import platform.posix.*

/**
 * libjpeg-turbo's TurboJPEG API, loaded with dlopen from the copy IMadeDis ships (BaseOS has no
 * libjpeg): IMADEDIS_LIB, then System/imadedis/lib/ on the card, then the system's. About ten
 * times faster than the Kotlin decoder on the H700 (NEON). Absent or failing: null.
 */
private object Turbo {
    val lock = Lock()
    private val lib: COpaquePointer? by lazy {
        val dirs = listOfNotNull(env("IMADEDIS_LIB"), "System/imadedis/lib", "/mnt/sdcard/System/imadedis/lib")
        dirs.firstNotNullOfOrNull { dlopen("$it/libturbojpeg.so.0", RTLD_NOW) } ?: dlopen("libturbojpeg.so.0", RTLD_NOW)
    }
    val init by lazy { lib?.let { dlsym(it, "tjInitDecompress")?.reinterpret<CFunction<() -> COpaquePointer?>>() } }
    val header by lazy { lib?.let { dlsym(it, "tjDecompressHeader3")?.reinterpret<CFunction<(COpaquePointer?, CPointer<UByteVar>?, ULong, CPointer<IntVar>?, CPointer<IntVar>?, CPointer<IntVar>?, CPointer<IntVar>?) -> Int>>() } }
    val decompress by lazy { lib?.let { dlsym(it, "tjDecompress2")?.reinterpret<CFunction<(COpaquePointer?, CPointer<UByteVar>?, ULong, CPointer<UByteVar>?, Int, Int, Int, Int, Int) -> Int>>() } }
    /** One handle, used under the lock (decoding is done one at a time per handle). */
    val handle: COpaquePointer? by lazy { init?.invoke() }
}

actual fun platformJpeg(bytes: ByteArray, maxSide: Int): Image? = Turbo.lock.withLock {
    val h = Turbo.handle ?: return null
    val header = Turbo.header ?: return null
    val decompress = Turbo.decompress ?: return null
    memScoped {
        val w = alloc<IntVar>(); val ht = alloc<IntVar>(); val sub = alloc<IntVar>(); val cs = alloc<IntVar>()
        val ok = bytes.usePinned { b -> header(h, b.addressOf(0).reinterpret(), bytes.size.toULong(), w.ptr, ht.ptr, sub.ptr, cs.ptr) }
        if (ok != 0 || w.value <= 0 || ht.value <= 0) return null
        var n = 8 // eighths, as Jpeg.decode chooses
        if (maxSide > 0) while (n > 1 && maxOf(w.value, ht.value) * (n / 2) / 8 >= maxSide) n /= 2
        val ow = (w.value * n + 7) / 8; val oh = (ht.value * n + 7) / 8
        val img = Image(ow, oh)
        // TJPF_BGRA = 8: bytes B, G, R, A = one little-endian 0xAARRGGBB Int per pixel
        val rc = bytes.usePinned { b -> img.p.usePinned { px ->
            decompress(h, b.addressOf(0).reinterpret(), bytes.size.toULong(), px.addressOf(0).reinterpret(), ow, ow * 4, oh, 8, 0)
        } }
        if (rc != 0) null else img
    }
}

private object TurboEnc {
    val lock = Lock()
    private val lib: COpaquePointer? by lazy {
        val dirs = listOfNotNull(env("IMADEDIS_LIB"), "System/imadedis/lib", "/mnt/sdcard/System/imadedis/lib")
        dirs.firstNotNullOfOrNull { dlopen("$it/libturbojpeg.so.0", RTLD_NOW) } ?: dlopen("libturbojpeg.so.0", RTLD_NOW)
    }
    val handle: COpaquePointer? by lazy { lib?.let { dlsym(it, "tjInitCompress")?.reinterpret<CFunction<() -> COpaquePointer?>>()?.invoke() } }
    val compress by lazy { lib?.let { dlsym(it, "tjCompress2")?.reinterpret<CFunction<(COpaquePointer?, CPointer<UByteVar>?, Int, Int, Int, Int, CPointer<CPointerVar<UByteVar>>?, CPointer<ULongVar>?, Int, Int, Int) -> Int>>() } }
    val free by lazy { lib?.let { dlsym(it, "tjFree")?.reinterpret<CFunction<(CPointer<UByteVar>?) -> Unit>>() } }
}

/** A JPEG of the picture (4:2:0, quality 0..100) with libjpeg-turbo, or null when it isn't there. */
fun jpegEncode(img: Image, quality: Int = 90): ByteArray? = TurboEnc.lock.withLock {
    val h = TurboEnc.handle ?: return null
    val c = TurboEnc.compress ?: return null
    memScoped {
        val out = alloc<CPointerVar<UByteVar>>(); val size = alloc<ULongVar>()
        // TJPF_BGRA = 8 (one little-endian ARGB Int per pixel), TJSAMP_420 = 2
        val rc = img.p.usePinned { px -> c(h, px.addressOf(0).reinterpret(), img.w, img.w * 4, img.h, 8, out.ptr, size.ptr, 2, quality, 0) }
        val p = out.value
        if (rc != 0 || p == null) return null
        val n = size.value.toInt()
        val bytes = ByteArray(n) { p[it].toByte() }
        TurboEnc.free?.invoke(p)
        bytes
    }
}
