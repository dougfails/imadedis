package dev.imadedis.art

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.library.Esde
import dev.imadedis.companion.HttpServer.HttpError
import dev.imadedis.json.JSONObject
import dev.imadedis.io.File
import dev.imadedis.art.toJson
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Port of the game-art half of slot_web.py. Files land exactly where the Python tool put them,
 * so ES-DE and the desktop scripts see the same thing:
 *   <media>/<system>/slotlabels/<stem>.png           stored label picture (max 1000 px)
 *   <media>/<system>/slotlabels/_backup/<stem>.png   a pre-existing cart we replaced (kept once)
 *   <media>/<system>/physicalmedia/<stem>.png        the composited cart/disc ES-DE shows
 * Per-system fit defaults live in IMadeDis/fit_defaults.json (seeded from the theme's fit_defaults.json).
 */
class ArtLibrary(private val ctx: Context, private val esde: Esde, private val data: IMadeDisData) {
    private val lock = Any()
    private val assets = ctx.assets

    val media: File get() = esde.mediaDir

    /** The cart's real colour (AppState sets it: the game's choice, else read from its ROM); null = the system's. */
    @Volatile var plasticFor: (system: String, stem: String) -> dev.imadedis.library.CartColours.Plastic? = { _, _ -> null }

    private fun composite(sys: String, stem: String, art: Bitmap, mode: String, fx: Double, fy: Double): Bitmap {
        val (kind, tint) = Shells.shellFor(sys)
        val p = try { plasticFor(sys, stem) } catch (_: Exception) { null }
        return Shells.composite(assets, kind, p?.rgb ?: tint, art, mode, fx, fy, p?.finish ?: dev.imadedis.library.CartColours.Finish.SOLID)
    }

    /**
     * Rebuild one game's cart in its (new) colour: from its stored label if it has one (written
     * where Slot Web carts live), else from scraped art into IMadeDis's media folder (an ES-DE
     * cart is never replaced; IMadeDis reads its own first). False if there is nothing to build from.
     */
    fun recolour(system: String, stem: String): Boolean {
        val (sys, st) = need(system, stem)
        val fit = settingsFor(sys)
        val lp = labelPath(sys, st)
        if (lp.isFile) {
            val art = BitmapFactory.decodeFile(lp.path) ?: return false
            synchronized(lock) { writePng(composite(sys, st, art, fit.mode, fit.fx, fit.fy), cartPath(sys, st)) }
            return true
        }
        for (folder in ART_SOURCES) for (dir in listOf(File(ownMedia, sys), File(media, sys))) {
            val src = File(dir, folder).listFiles()?.firstOrNull { it.nameWithoutExtension == st && ("." + it.extension.lowercase()) in IMG_EXTS } ?: continue
            val art = try { decodeFile(src) } catch (_: Exception) { continue }
            synchronized(lock) { ownCartPath(sys, st).parentFile!!.mkdirs(); writePng(composite(sys, st, art, fit.mode, fit.fx, fit.fy), ownCartPath(sys, st)) }
            return true
        }
        return false
    }
    val roms: File? get() = esde.romsDir

    private fun labelPath(system: String, stem: String) = File(media, "$system/slotlabels/$stem.png")
    private fun cartPath(system: String, stem: String) = File(media, "$system/physicalmedia/$stem.png")
    /** IMadeDis's own media folder: carts built from scraped art go here unless shared with ES-DE. */
    private val ownMedia get() = File(data.root, "media")
    private fun ownCartPath(system: String, stem: String) = File(ownMedia, "$system/physicalmedia/$stem.png")
    private fun shareWithEsde() = data.settings().optBoolean("shareArtWithEsde", false)
    private fun anyCart(system: String, stem: String) = ownCartPath(system, stem).takeIf { it.isFile } ?: cartPath(system, stem).takeIf { it.isFile }

    fun checkAccess() {
        if (!Environment.isExternalStorageManager())
            throw HttpError(503, tr("err.imadedis_has_no_file_access_yet"))
    }

    // ------------------------------------------------------------------ validation
    fun validSystem(s: String?) = s != null && SYS_RE.matches(s)
    fun validStem(s: String?) = s != null && s.isNotEmpty() && s.length <= 200 &&
        !s.contains('/') && !s.contains('\\') && !s.contains('\u0000') && !s.startsWith(".")

    private fun need(system: String?, stem: String? = "x"): Pair<String, String> {
        if (!validSystem(system) || !validStem(stem)) throw HttpError(400, tr("err.bad_system_or_game_name"))
        return system!! to stem!!
    }

    // ------------------------------------------------------------------ listings
    fun systems(): List<JSONObject> {
        val ids = Shells.SYSTEMS.keys.toSortedSet()
        for (root in listOfNotNull(roms, media)) {
            root.listFiles()?.filter { it.isDirectory && validSystem(it.name) }?.forEach { ids += it.name }
        }
        return ids.map { id ->
            JSONObject().put("id", id).put("name", Shells.NAMES[id] ?: id.uppercase()).put("kind", Shells.shellFor(id).first)
        }
    }

    fun games(system: String): List<JSONObject> {
        val (sys, _) = need(system)
        val stems = HashSet<String>()
        roms?.let { File(it, sys) }?.listFiles()?.forEach { f ->
            if (f.isFile && !f.name.startsWith(".") && f.extension.lowercase().let { "." + it } !in SKIP_EXT)
                stems += f.nameWithoutExtension
        }
        File(media, "$sys/slotlabels").listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".png")) stems += f.nameWithoutExtension
        }
        return stems.sortedWith(String.CASE_INSENSITIVE_ORDER).map { s ->
            JSONObject().put("stem", s).put("label", labelPath(sys, s).isFile).put("cart", anyCart(sys, s) != null)
        }
    }

    // ------------------------------------------------------------------ Cart Studio preview
    /** The blank shell this game's cart is built on (its real colour), as PNG. */
    fun shellPng(system: String?, stem: String?): ByteArray {
        val (sys, st) = need(system, stem?.ifEmpty { null } ?: "x")
        val p = if (stem.isNullOrEmpty()) null else try { plasticFor(sys, st) } catch (_: Exception) { null }
        return dev.imadedis.image.Png.encode(Shells.blankShell(assets, sys, p))
    }
    fun shellInfo(system: String?): JSONObject { val (sys, _) = need(system); return Shells.labelArea(assets, sys).toJson() }
    /** The stored label picture (for refitting in the preview). */
    fun labelBytes(system: String?, stem: String?): ByteArray {
        val (sys, st) = need(system, stem)
        return labelPath(sys, st).takeIf { it.isFile }?.readBytes() ?: throw HttpError(404, tr("err.no_stored_label_picture_for_that"))
    }

    fun cart(system: String?, stem: String?): ByteArray {
        val (sys, st) = need(system, stem)
        val p = anyCart(sys, st) ?: throw HttpError(404, tr("err.no_cart_image"))
        return p.readBytes()
    }

    // ------------------------------------------------------------------ defaults
    private val defaultsFile get() = data.fitDefaultsFile

    private fun loadDefaults(): JSONObject {
        val text = try {
            if (defaultsFile.isFile) defaultsFile.readText()
            else assets.open("fit_defaults.json").bufferedReader().use { it.readText() }
        } catch (_: Exception) { "{}" }
        return try { JSONObject(text) } catch (_: Exception) { JSONObject() }
    }

    data class Fit(val mode: String, val fx: Double, val fy: Double)

    fun settingsFor(system: String): Fit {
        val d = loadDefaults().optJSONObject(system) ?: JSONObject()
        val mode = d.optString("fit", "cover").let { if (it in Shells.FIT_MODES) it else "cover" }
        return Fit(mode, d.optDouble("fx", 0.5).clamp01(), d.optDouble("fy", 0.5).clamp01())
    }

    fun saveDefault(system: String?, mode: String?, fx: Double, fy: Double) {
        val (sys, _) = need(system)
        synchronized(lock) {
            val all = loadDefaults()
            all.put(sys, JSONObject()
                .put("fit", if (mode in Shells.FIT_MODES) mode else "cover")
                .put("fx", round3(fx.clamp01())).put("fy", round3(fy.clamp01())))
            IMadeDisData.writeJson(defaultsFile, all)
        }
    }

    // ------------------------------------------------------------------ actions
    fun saveLabelAndCart(system: String?, stem: String?, data: ByteArray, fit: String?, fx: Double, fy: Double) {
        val (sys, st) = need(system, stem)
        checkAccess()
        if (data.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val mode = if (fit in Shells.FIT_MODES) fit!! else "cover"
        val art = Shells.flatten(decode(data))
        val cart = composite(sys, st, art, mode, fx, fy)
        val lp = labelPath(sys, st); val cp = cartPath(sys, st)
        synchronized(lock) {
            lp.parentFile!!.mkdirs(); cp.parentFile!!.mkdirs()
            if (cp.exists() && !lp.exists()) { // a cart we did not make: keep it once
                val bdir = File(lp.parentFile, "_backup").apply { mkdirs() }
                cp.copyTo(File(bdir, "$st.png"), overwrite = true)
            }
            writePng(thumbnail(art, 1000), lp)
            writePng(cart, cp)
        }
    }

    fun refit(system: String?, stem: String?, fit: String?, fx: Double, fy: Double) {
        val (sys, st) = need(system, stem)
        checkAccess()
        val mode = if (fit in Shells.FIT_MODES) fit!! else "cover"
        val lp = labelPath(sys, st)
        if (!lp.isFile) throw HttpError(404, tr("err.no_stored_label_picture_for_that"))
        val art = BitmapFactory.decodeFile(lp.path) ?: throw HttpError(500, tr("err.stored_label_picture_is_unreadable"))
        val cart = composite(sys, st, art, mode, fx, fy)
        synchronized(lock) { writePng(cart, cartPath(sys, st)) }
    }

    fun deleteArt(system: String?, stem: String?) {
        val (sys, st) = need(system, stem)
        checkAccess()
        val lp = labelPath(sys, st); val cp = cartPath(sys, st)
        synchronized(lock) {
            val backup = File(lp.parentFile, "_backup/$st.png")
            when {
                backup.exists() -> { backup.copyTo(cp, overwrite = true); backup.delete() } // put the original back
                lp.exists() && cp.exists() -> cp.delete()
            }
            if (lp.exists()) lp.delete()
        }
    }

    /**
     * Build carts for every game of a system that has scraped art (IMadeDis's media folder, then
     * ES-DE's). New carts go to IMadeDis's folder, or with sharing on to ES-DE's physicalmedia; an
     * ES-DE cart is never replaced.
     */
    fun rebuild(system: String?, force: Boolean): JSONObject {
        val (sys, _) = need(system)
        checkAccess()
        val sdir = File(media, sys)
        val odir = File(ownMedia, sys)
        if (!sdir.isDirectory && !odir.isDirectory) throw HttpError(404, tr("err.there_is_no_art_for_that"))
        val share = shareWithEsde()
        val fit = settingsFor(sys)
        val sources = LinkedHashMap<String, File>()
        for (folder in ART_SOURCES) for (dir in listOf(odir, sdir)) { // earlier folders win, IMadeDis's before ES-DE's
            File(dir, folder).listFiles()?.sortedBy { it.name }?.forEach { f ->
                if (("." + f.extension.lowercase()) in IMG_EXTS && validStem(f.nameWithoutExtension))
                    sources.putIfAbsent(f.nameWithoutExtension, f)
            }
        }
        var made = 0; var skipped = 0; var failed = 0
        // carts from the user's own label pictures: repainted from that picture, never replaced by scraped art
        val labelled = File(media, "$sys/slotlabels").listFiles()?.filter { it.isFile && it.name.endsWith(".png") }?.map { it.nameWithoutExtension }?.toSet().orEmpty()
        if (force) for (stem in labelled) if (try { recolour(sys, stem) } catch (_: Exception) { false }) made++ else failed++
        for ((stem, src) in sources.toSortedMap()) {
            if (stem in labelled) { if (!force) skipped++; continue }
            val esdeCart = cartPath(sys, stem)
            if (!force && anyCart(sys, stem) != null) { skipped++; continue }
            val target = if (share && !esdeCart.exists()) esdeCart else ownCartPath(sys, stem)
            val out = target.parentFile!!
            try {
                val art = decodeFile(src)
                val cart = composite(sys, stem, art, fit.mode, fit.fx, fit.fy)
                out.mkdirs()
                writePng(cart, target)
                made++
            } catch (e: Exception) {
                failed++
            }
        }
        return JSONObject().put("made", made).put("skipped", skipped).put("failed", failed)
    }

    // ------------------------------------------------------------------ images
    /** Decode an upload, subsampling huge pictures so the shorter side stays >= 1000 px. */
    private fun decode(data: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
            throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (bounds.outWidth.toLong() * bounds.outHeight > 60_000_000L)
            throw HttpError(400, tr("err.that_picture_is_too_large"))
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, opts)
            ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
    }

    private fun decodeFile(f: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight) }
        return BitmapFactory.decodeFile(f.path, opts) ?: error("unreadable ${f.name}")
    }

    private fun sampleFor(w: Int, h: Int): Int {
        var s = 1
        while (min(w, h) / (s * 2) >= 1000) s *= 2
        return s
    }

    /** Pillow Image.thumbnail: shrink only, keep aspect. */
    private fun thumbnail(b: Bitmap, box: Int): Bitmap {
        if (b.width <= box && b.height <= box) return b
        val s = min(box.toDouble() / b.width, box.toDouble() / b.height)
        return Shells.resize(b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()))
    }

    /** Write via a temp file and rename, so ES-DE never reads a half-written PNG. */
    private fun writePng(b: Bitmap, target: File) {
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        FileOutputStream(tmp.toJava()).use { if (!b.compress(Bitmap.CompressFormat.PNG, 100, it)) error("PNG encode failed") }
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    companion object {
        private val SYS_RE = Regex("^[a-z0-9][a-z0-9_-]{0,40}$")
        private val IMG_EXTS = setOf(".png", ".jpg", ".jpeg", ".webp")
        private val ART_SOURCES = listOf("titlescreens", "screenshots", "covers", "miximages")
        private val SKIP_EXT = setOf(".srm", ".sav", ".state", ".txt", ".xml", ".jpg", ".jpeg", ".png", ".gif",
            ".cfg", ".ini", ".db", ".bak", ".nfo", ".pdf", ".log")

        private fun Double.clamp01() = if (isNaN()) 0.5 else coerceIn(0.0, 1.0)
        private fun round3(v: Double) = (v * 1000).roundToInt() / 1000.0
    }
}
