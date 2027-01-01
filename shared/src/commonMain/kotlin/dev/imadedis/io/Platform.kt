package dev.imadedis.io

/** A re-entrant lock (JVM ReentrantLock, a recursive pthread mutex on BaseOS). */
expect class Lock() {
    fun lock()
    fun unlock()
}

inline fun <T> Lock.withLock(block: () -> T): T {
    lock()
    try { return block() } finally { unlock() }
}

/** Milliseconds since 1970 (UTC). */
expect fun currentTimeMillis(): Long

/** The local time zone's offset from UTC at that moment, in seconds (summer time included). */
expect fun localOffsetSeconds(epochMs: Long): Int

/** An environment variable, or null. */
expect fun env(name: String): String?

/** Wait this many milliseconds (the calling thread). */
expect fun sleepMs(ms: Long)

/** Run `block` on a new background thread (a daemon thread on the JVM, a Worker on BaseOS). */
expect fun startThread(name: String, block: () -> Unit)
