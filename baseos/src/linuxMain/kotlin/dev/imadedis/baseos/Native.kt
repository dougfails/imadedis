package dev.imadedis.baseos

import kotlinx.cinterop.*
import platform.posix.*

/** A shared library opened with dlopen; `fn` looks up a function in it. */
class Lib(val name: String) {
    val handle: COpaquePointer = dlopen(name, RTLD_NOW or RTLD_GLOBAL)
        ?: throw IllegalStateException("dlopen $name: ${dlerror()?.toKString()}")

    fun sym(s: String): COpaquePointer = dlsym(handle, s) ?: throw IllegalStateException("$name has no $s")

    inline fun <reified F : Function<*>> fn(s: String): CPointer<CFunction<F>> = sym(s).reinterpret()
}

/** Milliseconds on the monotonic clock. */
fun nowMs(): Double = memScoped {
    val ts = alloc<timespec>()
    clock_gettime(CLOCK_MONOTONIC, ts.ptr)
    ts.tv_sec * 1000.0 + ts.tv_nsec / 1_000_000.0
}

fun readFile(path: String): ByteArray? {
    // read in chunks: /proc files report a size of 0
    val f = fopen(path, "rb") ?: return null
    try {
        var buf = ByteArray(65536)
        var len = 0
        while (true) {
            if (len == buf.size) buf = buf.copyOf(buf.size * 2)
            val n = buf.usePinned { fread(it.addressOf(len), 1u, (buf.size - len).toULong(), f).toInt() }
            if (n <= 0) break
            len += n
        }
        return buf.copyOf(len)
    } finally { fclose(f) }
}

/** IMadeDis's log: stdout (BaseOS keeps it in /tmp/generic.log) and imadedis.log at the card root (desktop: the cache folder); past ~512 KB it becomes imadedis.log.1. */
object Log {
    private val file = run { dev.imadedis.launcher.BugReport.rotate(dev.imadedis.io.File(Platform.logPath)); fopen(Platform.logPath, "a") }
    fun i(s: String) {
        val line = "[${clock()}] $s"
        println(line)
        file?.let { fputs(line + "\n", it); fflush(it) }
    }
}

/** The local time for log lines: "01-01 14:03:07.123". */
private fun clock(): String {
    val ms = dev.imadedis.io.currentTimeMillis()
    val p = dev.imadedis.io.Time.localParts(ms)
    fun two(v: Int) = v.toString().padStart(2, '0')
    return "${two(p[1])}-${two(p[2])} ${two(p[3])}:${two(p[4])}:${two(p[5])}.${(ms % 1000).toString().padStart(3, '0')}"
}

/** A small system file's text (device-tree strings end in NUL), trimmed; null when missing or empty. */
fun readSmall(path: String): String? = readFile(path)?.decodeToString()?.replace("\u0000", "")?.trim()?.ifEmpty { null }

/** /etc/os-release's PRETTY_NAME. */
fun osPrettyName(): String? = readSmall("/etc/os-release")?.lineSequence()?.firstOrNull { it.startsWith("PRETTY_NAME=") }
    ?.substringAfter('=')?.trim('"')

/** This process's resident memory in kB (VmRSS). */
fun rssKb(): Int = readFile("/proc/self/status")?.decodeToString()?.lineSequence()
    ?.firstOrNull { it.startsWith("VmRSS:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toIntOrNull() ?: -1

/** A picture made by tools/make_spike_assets.py: width, height (int32 LE), then RGBA bytes. */
class Picture(val w: Int, val h: Int, val rgba: ByteArray) {
    companion object {
        fun load(path: String): Picture? {
            val b = readFile(path) ?: return null
            fun i32(o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or
                ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
            val w = i32(0); val h = i32(4)
            if (b.size < 8 + w * h * 4) return null
            return Picture(w, h, b.copyOfRange(8, 8 + w * h * 4))
        }
    }
}
