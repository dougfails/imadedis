package dev.imadedis.image

import kotlinx.cinterop.*
import platform.posix.*

/** zlib's uncompress() from the system's libz.so.1 (BaseOS ships it), found once with dlopen. */
private val uncompress: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ULongVar>?, CPointer<ByteVar>?, ULong) -> Int>>? by lazy {
    val h = dlopen("libz.so.1", RTLD_NOW) ?: return@lazy null
    dlsym(h, "uncompress")?.reinterpret()
}

actual fun zlibInflate(data: ByteArray, size: Int): ByteArray? {
    val f = uncompress ?: return null
    val out = ByteArray(size)
    if (size == 0) return out
    val rc = memScoped {
        val len = alloc<ULongVar>(); len.value = size.toULong()
        out.usePinned { o -> data.usePinned { i -> f(o.addressOf(0), len.ptr, i.addressOf(0), data.size.toULong()).also { if (len.value.toInt() != size) return null } } }
    }
    return if (rc == 0) out else null
}

private val compress2: CPointer<CFunction<(CPointer<ByteVar>?, CPointer<ULongVar>?, CPointer<ByteVar>?, ULong, Int) -> Int>>? by lazy {
    val h = dlopen("libz.so.1", RTLD_NOW) ?: return@lazy null
    dlsym(h, "compress2")?.reinterpret()
}
private val compressBound: CPointer<CFunction<(ULong) -> ULong>>? by lazy {
    val h = dlopen("libz.so.1", RTLD_NOW) ?: return@lazy null
    dlsym(h, "compressBound")?.reinterpret()
}

actual fun zlibDeflate(data: ByteArray): ByteArray? {
    val f = compress2 ?: return null
    val bound = compressBound?.invoke(data.size.toULong())?.toInt() ?: (data.size + data.size / 1000 + 64)
    val out = ByteArray(bound)
    if (data.isEmpty()) return null
    return memScoped {
        val len = alloc<ULongVar>(); len.value = bound.toULong()
        val rc = out.usePinned { o -> data.usePinned { i -> f(o.addressOf(0), len.ptr, i.addressOf(0), data.size.toULong(), 1) } }
        if (rc == 0) out.copyOf(len.value.toInt()) else null
    }
}

// inflateInit2_ / inflate / inflateEnd for raw deflate (zip entries). z_stream on 64-bit Linux:
// next_in 0, avail_in 8, total_in 16, next_out 24, avail_out 32, total_out 40, msg 48, state 56,
// zalloc 64, zfree 72, opaque 80, data_type 88, adler 96, reserved 104; 112 bytes.
private const val Z_STREAM_SIZE = 112
private class ZInflate(val init2: CPointer<CFunction<(COpaquePointer?, Int, CPointer<ByteVar>?, Int) -> Int>>,
                       val inflate: CPointer<CFunction<(COpaquePointer?, Int) -> Int>>,
                       val end: CPointer<CFunction<(COpaquePointer?) -> Int>>,
                       val version: CPointer<CFunction<() -> CPointer<ByteVar>?>>)
private val zInflate: ZInflate? by lazy {
    val h = dlopen("libz.so.1", RTLD_NOW) ?: return@lazy null
    ZInflate(dlsym(h, "inflateInit2_")?.reinterpret() ?: return@lazy null, dlsym(h, "inflate")?.reinterpret() ?: return@lazy null,
        dlsym(h, "inflateEnd")?.reinterpret() ?: return@lazy null, dlsym(h, "zlibVersion")?.reinterpret() ?: return@lazy null)
}

actual fun rawInflate(data: ByteArray, size: Int): ByteArray? {
    val z = zInflate ?: return try { dev.imadedis.io.Inflater(data).inflate(size).takeIf { it.size == size } } catch (_: Exception) { null }
    val out = ByteArray(size)
    if (size == 0) return out
    return memScoped {
        val strm = allocArray<ByteVar>(Z_STREAM_SIZE)
        memset(strm, 0, Z_STREAM_SIZE.convert())
        if (z.init2(strm, -15, z.version(), Z_STREAM_SIZE) != 0) return@memScoped null
        try {
            data.usePinned { i -> out.usePinned { o ->
                (strm + 0)!!.reinterpret<CPointerVar<ByteVar>>().pointed.value = i.addressOf(0)
                (strm + 8)!!.reinterpret<UIntVar>().pointed.value = data.size.toUInt()
                (strm + 24)!!.reinterpret<CPointerVar<ByteVar>>().pointed.value = o.addressOf(0)
                (strm + 32)!!.reinterpret<UIntVar>().pointed.value = size.toUInt()
                val rc = z.inflate(strm, 4 /* Z_FINISH */)
                val total = (strm + 40)!!.reinterpret<ULongVar>().pointed.value.toLong()
                if (rc == 1 /* Z_STREAM_END */ && total == size.toLong()) out else null
            } }
        } finally { z.end(strm) }
    }
}
