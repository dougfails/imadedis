package dev.imadedis.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.io.FileNotFoundException

/**
 * Hands single ROM files to emulators for ES-DE's %ROMPROVIDER% (a FileProvider in ES-DE).
 * Not exported: an emulator can only open a URI we granted it in the launch Intent. Read-only,
 * and only files under shared storage.
 */
class RomProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileFor(uri: Uri): File {
        val rel = uri.path?.removePrefix("/file/") ?: throw FileNotFoundException()
        val root = Environment.getExternalStorageDirectory().toShared().canonicalFile
        val f = File(root, rel).canonicalFile
        if (!f.path.startsWith(root.path + "/") || !f.isFile) throw FileNotFoundException(uri.toString())
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(fileFor(uri).toJava(), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun getType(uri: Uri): String {
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = fileFor(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } })
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "dev.imadedis.roms"
        fun uriFor(file: File, storage: File): Uri {
            val rel = file.path.removePrefix(storage.path).trimStart('/')
            return Uri.Builder().scheme("content").authority(AUTHORITY).path("file/$rel").build()
        }
    }
}
