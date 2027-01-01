package dev.imadedis.io

actual class Lock actual constructor() {
    private val l = java.util.concurrent.locks.ReentrantLock()
    actual fun lock() = l.lock()
    actual fun unlock() = l.unlock()
}

actual fun currentTimeMillis(): Long = System.currentTimeMillis()
actual fun localOffsetSeconds(epochMs: Long): Int = java.util.TimeZone.getDefault().getOffset(epochMs) / 1000
actual fun env(name: String): String? = System.getenv(name)
actual fun sleepMs(ms: Long) { if (ms > 0) Thread.sleep(ms) }
actual fun startThread(name: String, block: () -> Unit) { Thread(block, name).apply { isDaemon = true; start() } }

private val secureRandom = java.security.SecureRandom()
actual fun secureRandomBytes(n: Int): ByteArray = ByteArray(n).also { secureRandom.nextBytes(it) }
