package dev.imadedis.launcher

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.imadedis.art.Shells
import dev.imadedis.companion.HttpServer.HttpError
import dev.imadedis.json.JSONObject
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Launcher wallpapers. One picture per wallpaper, stored at most 1920 px on the long side;
 * the launcher crops it to the screen it is on, so there are no per-aspect copies. One
 * wallpaper is active for all systems, with optional per-system overrides.
 */
class Wallpapers(private val assets: AssetManager, private val data: IMadeDisData) {

    data class Wallpaper(val name: String, val label: String, val builtin: Boolean)

    private val labelsFile get() = File(data.wallpapersDir, "wallpapers.json")

    fun list(): List<Wallpaper> {
        val labels = IMadeDisData.readJson(labelsFile)
        val user = data.wallpapersDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jpg") && !it.name.startsWith(".") }
            ?.map { it.name.removeSuffix(".jpg") }
            ?.filter { it !in BUILTIN && NAME_RE.matches(it) }
            ?.sorted().orEmpty()
        return BUILTIN.map { (n, l) -> Wallpaper(n, l, true) } +
            user.map { Wallpaper(it, labels.optString(it, it), false) }
    }

    fun active(system: String? = null): String {
        val s = data.settings()
        val names = list().map { it.name }.toSet()
        val perSystem = system?.let { s.optJSONObject("systemWallpapers")?.optString(it, "") }.orEmpty()
        if (perSystem in names) return perSystem
        val global = s.optString("wallpaper", DEFAULT)
        return if (global in names) global else DEFAULT
    }

    fun systemOverrides(): JSONObject = data.settings().optJSONObject("systemWallpapers") ?: JSONObject()

    /** Set the global wallpaper, or a per-system one; an empty name clears a system override. */
    fun setActive(name: String?, system: String?) {
        val n = name.orEmpty()
        if (n.isNotEmpty() && list().none { it.name == n }) throw HttpError(400, tr("err.no_wallpaper_called_that"))
        data.updateSettings { s ->
            if (system.isNullOrEmpty()) {
                if (n.isEmpty()) throw HttpError(400, tr("err.pick_a_wallpaper"))
                s.put("wallpaper", n)
            } else {
                val m = s.optJSONObject("systemWallpapers") ?: JSONObject()
                if (n.isEmpty()) m.remove(system) else m.put(system, n)
                s.put("systemWallpapers", m)
            }
        }
    }

    fun bytes(name: String): ByteArray {
        BUILTIN[name]?.let { return assets.open(dev.imadedis.art.ArtSet.path("wallpapers/$name.jpg")).use { it.readBytes() } }
        if (!NAME_RE.matches(name)) throw HttpError(404, tr("err.not_found"))
        val f = File(data.wallpapersDir, "$name.jpg")
        if (!f.isFile) throw HttpError(404, tr("err.not_found"))
        return f.readBytes()
    }

    fun add(label: String?, body: ByteArray): String {
        val l = label.orEmpty().replace(Regex("[<>&\"]"), "").trim().take(40)
        if (l.isEmpty()) throw HttpError(400, tr("err.give_the_wallpaper_a_name"))
        val name = slug(l)
        if (name in BUILTIN) throw HttpError(400, tr("err.that_name_is_taken_by_a_2"))
        val pic = shrink(decode(body), 1920)
        synchronized(this) {
            data.wallpapersDir.mkdirs()
            val target = File(data.wallpapersDir, "$name.jpg")
            val tmp = File(data.wallpapersDir, ".$name.jpg.tmp")
            FileOutputStream(tmp.toJava()).use { pic.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            val labels = IMadeDisData.readJson(labelsFile).put(name, l)
            IMadeDisData.writeJson(labelsFile, labels)
        }
        return name
    }

    fun remove(name: String?) {
        val n = name.orEmpty()
        if (n in BUILTIN) throw HttpError(400, tr("err.the_built_in_wallpaper_stays"))
        if (!NAME_RE.matches(n) || !File(data.wallpapersDir, "$n.jpg").isFile) throw HttpError(400, tr("err.that_wallpaper_cannot_be_removed_here"))
        synchronized(this) {
            File(data.wallpapersDir, "$n.jpg").delete()
            IMadeDisData.writeJson(labelsFile, IMadeDisData.readJson(labelsFile).apply { remove(n) })
        }
        data.updateSettings { s -> // anything pointing at it falls back to the default
            if (s.optString("wallpaper") == n) s.remove("wallpaper")
            s.optJSONObject("systemWallpapers")?.let { m ->
                m.keys().asSequence().toList().filter { m.optString(it) == n }.forEach { m.remove(it) }
            }
        }
    }

    private fun decode(body: ByteArray): Bitmap {
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(body, 0, body.size, b)
        if (b.outWidth <= 0 || b.outHeight <= 0) throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (b.outWidth.toLong() * b.outHeight > 60_000_000L) throw HttpError(400, tr("err.that_picture_is_too_large"))
        var sample = 1
        while (max(b.outWidth, b.outHeight) / (sample * 2) >= 1920) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(body, 0, body.size, opts)
            ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        return Shells.flatten(bmp, 0xff000000.toInt()) // JPEG has no alpha
    }

    private fun shrink(b: Bitmap, longSide: Int): Bitmap {
        if (max(b.width, b.height) <= longSide) return b
        val s = min(longSide.toDouble() / b.width, longSide.toDouble() / b.height)
        return Shells.resize(b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()))
    }

    companion object {
        const val DEFAULT = "default"
        val BUILTIN get() = linkedMapOf(DEFAULT to tr("wallpaper.default"))
        private val NAME_RE = Regex("^[a-z0-9][a-z0-9-]{0,60}$")
        fun slug(text: String) = text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "wallpaper" }
    }
}
