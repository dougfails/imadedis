package dev.imadedis.baseos

import dev.imadedis.io.File
import kotlinx.cinterop.*
import platform.posix.*

/**
 * MD5 of a file with the system's OpenSSL (libcrypto.so.3, by dlopen): the scraper's ROM checksum took
 * ~0.75 s a SNES game in plain Kotlin on the RG SP. Null when libcrypto isn't there (the Kotlin one is used).
 */
object CryptoMd5 {
    private val lib: COpaquePointer? = dlopen("libcrypto.so.3", RTLD_NOW) ?: dlopen("libcrypto.so", RTLD_NOW)
    private fun <F : Function<*>> fn(name: String): CPointer<CFunction<F>>? = lib?.let { dlsym(it, name)?.reinterpret() }
    private val ctxNew = fn<() -> COpaquePointer?>("EVP_MD_CTX_new")
    private val ctxFree = fn<(COpaquePointer?) -> Unit>("EVP_MD_CTX_free")
    private val md5 = fn<() -> COpaquePointer?>("EVP_md5")
    private val init = fn<(COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Int>("EVP_DigestInit_ex")
    private val update = fn<(COpaquePointer?, COpaquePointer?, ULong) -> Int>("EVP_DigestUpdate")
    private val final = fn<(COpaquePointer?, CPointer<UByteVar>?, CPointer<UIntVar>?) -> Int>("EVP_DigestFinal_ex")

    fun of(f: File): String? {
        val ctx = ctxNew?.invoke() ?: return null
        try {
            if (init!!(ctx, md5!!(), null) != 1) return null
            val fp = fopen(f.path, "rb") ?: return null
            try {
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = buf.usePinned { fread(it.addressOf(0), 1u, buf.size.convert(), fp) }.toInt()
                    if (n <= 0) break
                    if (buf.usePinned { update!!(ctx, it.addressOf(0), n.toULong()) } != 1) return null
                }
            } finally { fclose(fp) }
            return memScoped {
                val out = allocArray<UByteVar>(16); val len = alloc<UIntVar>()
                if (final!!(ctx, out, len.ptr) != 1) return@memScoped null
                (0 until 16).joinToString("") { (out[it].toInt() and 0xff).toString(16).padStart(2, '0') }
            }
        } finally { ctxFree?.invoke(ctx) }
    }
}
