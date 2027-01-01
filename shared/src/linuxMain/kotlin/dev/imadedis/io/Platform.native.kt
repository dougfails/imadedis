package dev.imadedis.io

import kotlinx.cinterop.*
import platform.posix.*

actual class Lock actual constructor() {
    // allocated once and kept: locks live as long as the objects they guard
    private val m = nativeHeap.alloc<pthread_mutex_t>().also { mx ->
        memScoped {
            val a = alloc<pthread_mutexattr_t>()
            pthread_mutexattr_init(a.ptr)
            pthread_mutexattr_settype(a.ptr, PTHREAD_MUTEX_RECURSIVE.toInt())
            pthread_mutex_init(mx.ptr, a.ptr)
            pthread_mutexattr_destroy(a.ptr)
        }
    }
    actual fun lock() { pthread_mutex_lock(m.ptr) }
    actual fun unlock() { pthread_mutex_unlock(m.ptr) }
}

actual fun currentTimeMillis(): Long = memScoped {
    val ts = alloc<timespec>()
    clock_gettime(CLOCK_REALTIME, ts.ptr)
    ts.tv_sec * 1000L + ts.tv_nsec / 1_000_000L
}

actual fun localOffsetSeconds(epochMs: Long): Int = memScoped {
    val t = alloc<LongVar>(); t.value = epochMs / 1000
    val tm = alloc<tm>()
    if (localtime_r(t.ptr, tm.ptr) == null) 0 else tm.tm_gmtoff.toInt()
}

actual fun env(name: String): String? = getenv(name)?.toKString()

actual fun sleepMs(ms: Long) { if (ms > 0) platform.posix.usleep((ms * 1000).toUInt()) }

@OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
actual fun startThread(name: String, block: () -> Unit) {
    val w = kotlin.native.concurrent.Worker.start(name = name)
    w.executeAfter(0L) { try { block() } finally { w.requestTermination(processScheduledJobs = false) } }
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
actual fun secureRandomBytes(n: Int): ByteArray {
    val out = ByteArray(n)
    val f = platform.posix.fopen("/dev/urandom", "rb") ?: throw IllegalStateException("no /dev/urandom")
    try {
        var got = 0
        out.usePinned { p -> while (got < n) { val k = platform.posix.fread(p.addressOf(got), 1u, (n - got).toULong(), f).toInt(); if (k <= 0) throw IllegalStateException("/dev/urandom read failed"); got += k } }
    } finally { platform.posix.fclose(f) }
    return out
}
