package dev.imadedis.launcher

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.imadedis.art.Shells
import dev.imadedis.companion.HttpServer.HttpError
import dev.imadedis.library.Esde
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * System pictures for "System pictures: Consoles". Users can put their own in
 * IMadeDis/consoles/<theme>.png (kept as PNG with transparency, at most 600 px). The launcher
 * looks for: the user's picture, the installed ES-DE theme's systems/consoles/<theme>.png,
 * the bundled slot-es-de picture, then the system's cart tile.
 */
class ConsolePictures(private val assets: AssetManager, private val data: IMadeDisData, private val esde: Esde) {

    val dir get() = File(data.root, "consoles")

    enum class Source(private val key: String) {
        USER("user"), THEME("theme"), SCRAPED("scraped"), BUILTIN("builtin"), CART("cart");
        val label: String get() = tr("console.source.$key")
    }

    fun custom(theme: String): File? = File(dir, "${safe(theme)}.png").takeIf { it.isFile }
    fun themeFile(theme: String): File? =
        File(esde.root, "themes/${esde.setting("Theme") ?: "slot-es-de"}/systems/consoles/${safe(theme)}.png").takeIf { it.isFile }

    /** Fetched by the scraper (IMadeDis/media/consoles/<theme>.png); after the user's and the theme's. */
    fun scraped(theme: String): File? = File(data.root, "media/consoles/${safe(theme)}.png").takeIf { it.isFile }

    fun source(theme: String): Source = when {
        custom(theme) != null -> Source.USER
        themeFile(theme) != null -> Source.THEME
        scraped(theme) != null -> Source.SCRAPED
        assetExists("theme/consoles/${safe(theme)}.png") -> Source.BUILTIN
        else -> Source.CART
    }

    /** The picture in use, as PNG bytes (for IMadeDis Web). */
    fun bytes(theme: String): ByteArray {
        val t = safe(theme)
        custom(t)?.let { return it.readBytes() }
        themeFile(t)?.let { return it.readBytes() }
        scraped(t)?.let { return it.readBytes() }
        for (a in listOf("theme/consoles/$t.png", "theme/systems/$t.png", "theme/systems/generic.png"))
            if (assetExists(a)) return assets.open(dev.imadedis.art.ArtSet.path(a)).use { it.readBytes() }
        throw HttpError(404, tr("err.no_picture"))
    }

    fun add(theme: String, body: ByteArray) {
        val t = safe(theme)
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(body, 0, body.size, b)
        if (b.outWidth <= 0 || b.outHeight <= 0) throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (b.outWidth.toLong() * b.outHeight > 60_000_000L) throw HttpError(400, tr("err.that_picture_is_too_large"))
        var sample = 1
        while (max(b.outWidth, b.outHeight) / (sample * 2) >= MAX) sample *= 2
        var pic = BitmapFactory.decodeByteArray(body, 0, body.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (max(pic.width, pic.height) > MAX) {
            val k = MAX.toDouble() / max(pic.width, pic.height)
            pic = Shells.resize(pic, max(1, (pic.width * k).roundToInt()), max(1, (pic.height * k).roundToInt()))
        }
        synchronized(this) {
            dir.mkdirs()
            val target = File(dir, "$t.png")
            val tmp = File(dir, ".$t.png.tmp")
            FileOutputStream(tmp.toJava()).use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        }
    }

    fun remove(theme: String) {
        val f = custom(theme) ?: throw HttpError(400, tr("err.there_is_no_picture_of_yours"))
        f.delete()
    }

    private fun assetExists(name: String) = try { assets.open(dev.imadedis.art.ArtSet.path(name)).close(); true } catch (_: Exception) { false }

    companion object {
        /** Art stays at 600 px or less (big PNGs made the GPU strobe). */
        const val MAX = 600
        private val SAFE = Regex("^[a-z0-9][a-z0-9_.-]{0,60}$")
        fun safe(theme: String): String = theme.lowercase().takeIf { SAFE.matches(it) && !it.contains("..") } ?: throw HttpError(400, tr("err.bad_system_name"))
    }
}
