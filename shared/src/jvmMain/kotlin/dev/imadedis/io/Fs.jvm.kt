package dev.imadedis.io

import java.io.RandomAccessFile

actual object Fs {
    private fun f(p: String) = java.io.File(p)

    actual fun stat(path: String): Stat? {
        val f = f(path)
        if (!f.exists()) return null
        return Stat(f.isFile, f.isDirectory, if (f.isFile) f.length() else 0L, f.lastModified())
    }
    actual fun list(path: String): List<String>? = f(path).list()?.toList()
    actual fun readBytes(path: String): ByteArray? = try { f(path).readBytes() } catch (_: Exception) { null }
    actual fun readRange(path: String, offset: Long, len: Int): ByteArray? = try {
        RandomAccessFile(path, "r").use { r ->
            if (offset >= r.length()) ByteArray(0) else {
                r.seek(offset)
                val b = ByteArray(minOf(len.toLong(), r.length() - offset).toInt())
                r.readFully(b); b
            }
        }
    } catch (_: Exception) { null }
    actual fun writeBytes(path: String, bytes: ByteArray, append: Boolean): Boolean = try {
        if (append) f(path).appendBytes(bytes) else f(path).writeBytes(bytes); true
    } catch (_: Exception) { false }
    actual fun mkdir(path: String): Boolean = f(path).mkdir()
    actual fun delete(path: String): Boolean = f(path).delete()
    actual fun rename(from: String, to: String): Boolean = f(from).renameTo(f(to))
    actual fun setModified(path: String, ms: Long): Boolean = f(path).setLastModified(ms)
    actual fun realPath(path: String): String? = try { f(path).canonicalPath } catch (_: Exception) { null }
    actual fun cwd(): String = System.getProperty("user.dir") ?: "/"
    actual fun makeTempDir(prefix: String): String = java.nio.file.Files.createTempDirectory(prefix).toString()
}

/** The same path as a java.io.File (Android APIs) and back. */
fun File.toJava(): java.io.File = java.io.File(path)
fun java.io.File.toShared(): File = File(path)

/** Streams on a shared File (Android and JVM code only). */
fun File.inputStream(): java.io.InputStream = toJava().inputStream()
fun File.outputStream(): java.io.OutputStream = toJava().outputStream()
