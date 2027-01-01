package dev.imadedis.io

import kotlinx.cinterop.*
import platform.posix.*

actual object Fs {
    actual fun stat(path: String): Stat? = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) != 0) return null
        val mode = st.st_mode.toInt() and S_IFMT
        Stat(mode == S_IFREG, mode == S_IFDIR, st.st_size, st.st_mtim.tv_sec * 1000L + st.st_mtim.tv_nsec / 1_000_000L)
    }

    actual fun list(path: String): List<String>? {
        val d = opendir(path) ?: return null
        try {
            val out = ArrayList<String>()
            while (true) {
                val e = readdir(d) ?: break
                val n = e.pointed.d_name.toKString()
                if (n != "." && n != "..") out += n
            }
            return out
        } finally { closedir(d) }
    }

    actual fun readBytes(path: String): ByteArray? {
        val f = fopen(path, "rb") ?: return null
        try {
            var buf = ByteArray(65536); var len = 0
            while (true) {
                if (len == buf.size) buf = buf.copyOf(buf.size * 2)
                val n = buf.usePinned { fread(it.addressOf(len), 1u, (buf.size - len).toULong(), f).toInt() }
                if (n <= 0) break
                len += n
            }
            return buf.copyOf(len)
        } finally { fclose(f) }
    }

    actual fun readRange(path: String, offset: Long, len: Int): ByteArray? {
        val f = fopen(path, "rb") ?: return null
        try {
            if (fseeko(f, offset, SEEK_SET) != 0) return null
            val buf = ByteArray(len)
            val n = if (len == 0) 0 else buf.usePinned { fread(it.addressOf(0), 1u, len.toULong(), f).toInt() }
            return buf.copyOf(maxOf(0, n))
        } finally { fclose(f) }
    }

    actual fun writeBytes(path: String, bytes: ByteArray, append: Boolean): Boolean {
        val f = fopen(path, if (append) "ab" else "wb") ?: return false
        try {
            if (bytes.isEmpty()) return true
            return bytes.usePinned { fwrite(it.addressOf(0), 1u, bytes.size.toULong(), f).toInt() } == bytes.size
        } finally { fclose(f) }
    }

    actual fun mkdir(path: String): Boolean = mkdir(path, "755".toUInt(8)) == 0
    actual fun delete(path: String): Boolean = remove(path) == 0
    actual fun rename(from: String, to: String): Boolean = platform.posix.rename(from, to) == 0
    /** utimes (not utimensat: the x86-64 headers both Linux builds share lack it); the access time is set to the same moment. */
    actual fun setModified(path: String, ms: Long): Boolean = memScoped {
        val t = allocArray<timeval>(2)
        for (i in 0..1) { t[i].tv_sec = (ms / 1000).convert(); t[i].tv_usec = ((ms % 1000) * 1000).convert() }
        utimes(path, t) == 0
    }
    actual fun realPath(path: String): String? = memScoped {
        val buf = allocArray<ByteVar>(PATH_MAX)
        realpath(path, buf)?.toKString()
    }
    actual fun cwd(): String = memScoped { getcwd(allocArray<ByteVar>(PATH_MAX), PATH_MAX.toULong())?.toKString() ?: "/" }
    actual fun makeTempDir(prefix: String): String = memScoped {
        val tmpl = "/tmp/${prefix}XXXXXX".cstr.getPointer(this)
        mkdtemp(tmpl)?.toKString() ?: error("mkdtemp failed")
    }
}
