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
