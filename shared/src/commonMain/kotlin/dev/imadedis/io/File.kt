package dev.imadedis.io

/**
 * A file path, with the parts of java.io.File (and Kotlin's kotlin.io extensions) that IMadeDis
 * uses, in common Kotlin so the same library code runs on Android, BaseOS and desktop. Paths use
 * '/' (Windows will need a look when the desktop build gets there). The platform work is in [Fs].
 */
class File(path: String) : Comparable<File> {
    val path: String = normalise(path)

    constructor(parent: File?, child: String) : this(join(parent?.path, child))
    constructor(parent: String?, child: String) : this(join(parent, child))

    val name: String get() = path.substringAfterLast('/')
    val parent: String? get() = path.lastIndexOf('/').let { i -> if (i < 0) null else if (i == 0) (if (path.length > 1) "/" else null) else path.substring(0, i) }
    val parentFile: File? get() = parent?.let { File(it) }
    val extension: String get() = name.substringAfterLast('.', "")
    val nameWithoutExtension: String get() = name.substringBeforeLast('.')
    val isAbsolute: Boolean get() = path.startsWith("/")
    val absolutePath: String get() = if (isAbsolute) path else join(Fs.cwd(), path)
    val absoluteFile: File get() = File(absolutePath)
    val canonicalPath: String get() = Fs.realPath(absolutePath) ?: absolutePath
    val canonicalFile: File get() = File(canonicalPath)

    val isFile: Boolean get() = Fs.stat(path)?.isFile == true
    val isDirectory: Boolean get() = Fs.stat(path)?.isDirectory == true
    fun exists(): Boolean = Fs.stat(path) != null
    fun length(): Long = Fs.stat(path)?.size ?: 0L
    /** Milliseconds since 1970, or 0 when missing (like java.io.File). */
    fun lastModified(): Long = Fs.stat(path)?.modifiedMs ?: 0L
    fun setLastModified(ms: Long): Boolean = Fs.setModified(path, ms)

    fun list(): Array<String>? = Fs.list(path)?.toTypedArray()
    fun listFiles(): Array<File>? = Fs.list(path)?.map { File(this, it) }?.toTypedArray()
    fun listFiles(filter: (File) -> Boolean): Array<File>? = listFiles()?.filter(filter)?.toTypedArray()

    fun mkdir(): Boolean = Fs.mkdir(path)
    fun mkdirs(): Boolean {
        if (isDirectory) return false
        parentFile?.let { if (!it.exists()) it.mkdirs() }
        return Fs.mkdir(path)
    }
    fun delete(): Boolean = Fs.delete(path)
    fun deleteRecursively(): Boolean {
        if (isDirectory) listFiles()?.forEach { it.deleteRecursively() }
        return delete() || !exists()
    }
    fun renameTo(dest: File): Boolean = Fs.rename(path, dest.path)

    fun readBytes(): ByteArray = Fs.readBytes(path) ?: throw IOException("cannot read $path")
    fun readText(): String = readBytes().decodeToString()
    fun readLines(): List<String> = readText().lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    fun forEachLine(action: (String) -> Unit) = readLines().forEach(action)
    fun <T> useLines(block: (Sequence<String>) -> T): T = block(readLines().asSequence())
    /** `len` bytes from `offset` (fewer at the end of the file), or null when unreadable. */
    fun readRange(offset: Long, len: Int): ByteArray? = Fs.readRange(path, offset, len)

    fun writeBytes(b: ByteArray) { if (!Fs.writeBytes(path, b, append = false)) throw IOException("cannot write $path") }
    fun writeText(s: String) = writeBytes(s.encodeToByteArray())
    fun appendBytes(b: ByteArray) { if (!Fs.writeBytes(path, b, append = true)) throw IOException("cannot write $path") }
    fun appendText(s: String) = appendBytes(s.encodeToByteArray())

    fun copyTo(target: File, overwrite: Boolean = false): File {
        if (target.exists() && !overwrite) throw IOException("${target.path} exists")
        if (isDirectory) { target.mkdirs(); return target }
        target.parentFile?.mkdirs()
        target.writeBytes(readBytes())
        return target
    }

    /** A copy of this folder's whole tree at `target` (files already there are kept). */
    fun copyRecursively(target: File): Boolean {
        if (isDirectory) { target.mkdirs(); listFiles()?.forEach { it.copyRecursively(File(target, it.name)) }; return true }
        if (!target.exists()) copyTo(target)
        return true
    }

    /** Every file and folder under this one (this one first), depth first. */
    fun walk(): Sequence<File> = sequence {
        yield(this@File)
        if (isDirectory) listFiles()?.sortedBy { it.name }?.forEach { yieldAll(it.walk()) }
    }

    fun resolve(child: String): File = File(this, child)
    fun relativeTo(base: File): File = File(path.removePrefix(base.path).removePrefix("/"))
    fun toRelativeString(base: File): String = relativeTo(base).path

    override fun equals(other: Any?) = other is File && other.path == path
    override fun hashCode() = path.hashCode()
    override fun toString() = path
    override fun compareTo(other: File) = path.compareTo(other.path)

    companion object {
        const val separator = "/"
        const val separatorChar = '/'

        private fun join(parent: String?, child: String): String = when {
            parent.isNullOrEmpty() -> child
            child.startsWith("/") -> parent.trimEnd('/') + child
            else -> parent.trimEnd('/') + "/" + child
        }

        /** Backslashes to slashes (paths from Windows-made files), doubled slashes and a trailing one removed. */
        private fun normalise(p: String): String {
            var s = p.replace('\\', '/')
            while (s.contains("//")) s = s.replace("//", "/")
            if (s.length > 1 && s.endsWith("/")) s = s.dropLast(1)
            return s
        }

        /** A file that does not exist yet in the system's temporary folder (tests). */
        fun createTempDir(prefix: String = "imadedis"): File = File(Fs.makeTempDir(prefix))
    }
}

class IOException(message: String) : Exception(message)

/** What [Fs.stat] knows about a path. */
class Stat(val isFile: Boolean, val isDirectory: Boolean, val size: Long, val modifiedMs: Long)

/** The platform's file system, as few operations as File needs. */
expect object Fs {
    fun stat(path: String): Stat?
    /** Names in a folder (no "." or ".."), or null when it is not a readable folder. */
    fun list(path: String): List<String>?
    fun readBytes(path: String): ByteArray?
    fun readRange(path: String, offset: Long, len: Int): ByteArray?
    fun writeBytes(path: String, bytes: ByteArray, append: Boolean): Boolean
    fun mkdir(path: String): Boolean
    /** A file, or an empty folder. */
    fun delete(path: String): Boolean
    fun rename(from: String, to: String): Boolean
    fun setModified(path: String, ms: Long): Boolean
    fun realPath(path: String): String?
    fun cwd(): String
    fun makeTempDir(prefix: String): String
}
