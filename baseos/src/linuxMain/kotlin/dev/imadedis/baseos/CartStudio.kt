package dev.imadedis.baseos

import dev.imadedis.art.ArtAssets
import dev.imadedis.art.ShellArt
import dev.imadedis.art.toJson
import dev.imadedis.baseos.WebServer.HttpError
import dev.imadedis.i18n.tr
import dev.imadedis.image.Image
import dev.imadedis.image.Png
import dev.imadedis.image.Scale
import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.json.JSONObject
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.library.CartColours
import dev.imadedis.library.Game
import dev.imadedis.library.Library
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * IMadeDis Web's Cart Studio on BaseOS: Android's ArtLibrary with IMadeDis's own media folder on
 * the card (no ES-DE there, and Fragile's Labels/ folders are left alone):
 *   IMadeDis/media/<system>/slotlabels/<stem>.png          the uploaded label picture (max 1000 px)
 *   IMadeDis/media/<system>/slotlabels/_backup/<stem>.png  a cart picture we replaced (kept once)
 *   IMadeDis/media/<system>/physicalmedia/<stem>.png       the composited cart the shelf shows
 *   IMadeDis/media/<system>/covers|manuals/<stem>.png|pdf  box art and manuals (Details)
 * The shelf takes physicalmedia before Fragile's labels, so an upload wins over them.
 */
class CartStudio(private val data: IMadeDisData, private val library: Library, private val assets: ArtAssets, private val builtinDefaults: File,
                 private val colours: dev.imadedis.launcher.CartColourStore,
                 /** ES-DE's downloaded_media (its scraped art is a source for Build carts too, as on Android); null where there is none. */
                 private val esdeMedia: () -> File? = { null },
                 /** Start Menu > ES-DE > Share new art: built carts go into ES-DE's physicalmedia when ES-DE has none for the game. */
                 private val share: () -> Boolean = { false }) {
    private val lock = Lock()
    private val media get() = File(data.root, "media")

    private fun labelPath(sys: String, stem: String) = File(media, "$sys/slotlabels/$stem.png")
    private fun cartPath(sys: String, stem: String) = File(media, "$sys/physicalmedia/$stem.png")
    fun hasLabel(sys: String, stem: String) = labelPath(sys, stem).isFile

    private fun need(system: String?, stem: String? = "x"): Pair<String, String> {
        val ok = system != null && SYS_RE.matches(system) && stem != null && stem.isNotEmpty() && stem.length <= 200 &&
            !stem.contains('/') && !stem.contains('\\') && !stem.contains('\u0000') && !stem.startsWith(".")
        if (!ok) throw HttpError(400, tr("err.bad_system_or_game_name"))
        return system!! to stem!!
    }

    /** The game's real cart colour (read from the ROM header, as the shelf does); null = the system's. */
    private fun plastic(sys: String, stem: String): CartColours.Plastic? {
        val (kind, _) = ShellArt.shellFor(sys)
        val g = library.games(sys, includeHidden = true)?.firstOrNull { File(it.id).nameWithoutExtension == stem }
        return if (kind == "disc" || g == null) null else try { colours.plastic(sys, stem, g.name, g.file.takeIf { it.isFile }) } catch (_: Exception) { null }
    }

    // ---------------------------------------------------------------- Cart Studio preview
    fun shellPng(system: String?, stem: String?): ByteArray {
        val (sys, st) = need(system, stem?.ifEmpty { null } ?: "x")
        return Png.encode(ShellArt.blankShell(assets, sys, if (stem.isNullOrEmpty()) null else plastic(sys, st)))
    }
    fun shellInfo(system: String?): JSONObject { val (sys, _) = need(system); return ShellArt.labelArea(assets, sys).toJson() }
    fun labelBytes(system: String?, stem: String?): ByteArray {
        val (sys, st) = need(system, stem)
        return labelPath(sys, st).takeIf { it.isFile }?.readBytes() ?: throw HttpError(404, tr("err.no_stored_label_picture_for_that"))
    }

    /** The game's cart in its real colour (read from the ROM header, as the shelf does) with `art` on it. */
    private fun composite(sys: String, stem: String, art: Image, fit: Fit): Image {
        val (kind, tint) = ShellArt.shellFor(sys)
        val p = plastic(sys, stem)
        return ShellArt.composite(assets, kind, p?.rgb?.let { it or (0xff shl 24) } ?: tint, art, fit.mode, fit.fx, fit.fy, p?.finish ?: CartColours.Finish.SOLID)
    }

    // ---------------------------------------------------------------- fit defaults
    data class Fit(val mode: String, val fx: Double, val fy: Double)

    private fun loadDefaults(): JSONObject = try {
        JSONObject((if (data.fitDefaultsFile.isFile) data.fitDefaultsFile else builtinDefaults).readText())
    } catch (_: Exception) { JSONObject() }

    fun settingsFor(system: String?): Fit {
        val (sys, _) = need(system)
        val d = loadDefaults().optJSONObject(sys) ?: JSONObject()
        return Fit(d.optString("fit", "cover").let { if (it in ShellArt.FIT_MODES) it else "cover" }, d.optDouble("fx", 0.5).clamp01(), d.optDouble("fy", 0.5).clamp01())
    }

    fun saveDefault(system: String?, fit: Fit) {
        val (sys, _) = need(system)
        lock.withLock {
            val all = loadDefaults()
            all.put(sys, JSONObject().put("fit", fit.mode).put("fx", round3(fit.fx)).put("fy", round3(fit.fy)))
            IMadeDisData.writeJson(data.fitDefaultsFile, all)
        }
    }

    fun fit(mode: String?, fx: Double, fy: Double) = Fit(if (mode in ShellArt.FIT_MODES) mode!! else "cover", fx.clamp01(), fy.clamp01())

    // ---------------------------------------------------------------- Cart Studio
    fun saveLabelAndCart(system: String?, stem: String?, body: ByteArray, fit: Fit) {
        val (sys, st) = need(system, stem)
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val art = ShellArt.flatten(thumbnail(decode(body), 1000))
        val cart = composite(sys, st, art, fit)
        val lp = labelPath(sys, st); val cp = cartPath(sys, st)
        lock.withLock {
            lp.parentFile!!.mkdirs(); cp.parentFile!!.mkdirs()
            if (cp.exists() && !lp.exists()) cp.copyTo(File(lp.parentFile!!, "_backup/$st.png").also { it.parentFile!!.mkdirs() }, overwrite = true)
            writePng(art, lp)
            writePng(cart, cp)
        }
    }

    fun refit(system: String?, stem: String?, fit: Fit) {
        val (sys, st) = need(system, stem)
        val lp = labelPath(sys, st)
        if (!lp.isFile) throw HttpError(404, tr("err.no_stored_label_picture_for_that"))
        val art = Image.decode(lp.readBytes()) ?: throw HttpError(500, tr("err.stored_label_picture_is_unreadable"))
        lock.withLock { writePng(composite(sys, st, art, fit), cartPath(sys, st)) }
    }

    fun deleteArt(system: String?, stem: String?) {
        val (sys, st) = need(system, stem)
        val lp = labelPath(sys, st); val cp = cartPath(sys, st)
        lock.withLock {
            val backup = File(lp.parentFile!!, "_backup/$st.png")
            when {
                backup.exists() -> { backup.copyTo(cp, overwrite = true); backup.delete() }
                lp.exists() && cp.exists() -> cp.delete()
            }
            if (lp.exists()) lp.delete()
        }
    }

    /**
     * Carts for every game of a system from scraped art in IMadeDis's media folder (titlescreens
     * first); existing carts are kept unless `force`. With `force`, carts from the user's own
     * labels are repainted from that label (never replaced by scraped art). Games with a Fragile
     * label are left alone: the shelf draws those in their real colour already.
     */
    fun rebuild(system: String?, force: Boolean): JSONObject {
        val (sys, _) = need(system)
        val fit = settingsFor(sys)
        val dir = File(media, sys)
        val esdeDir = esdeMedia()?.let { File(it, sys) }?.takeIf { it.isDirectory }
        val shareNow = esdeDir != null && share()
        fun esdeCart(st: String) = esdeDir?.let { File(it, "physicalmedia/$st.png") }
        val labelled = File(dir, "slotlabels").listFiles()?.filter { it.isFile && it.name.endsWith(".png") }?.map { it.name.removeSuffix(".png") }?.toSet().orEmpty()
        val sources = LinkedHashMap<String, File>()
        // earlier folders win, IMadeDis's own before ES-DE's
        for (folder in ART_SOURCES) for (d in listOfNotNull(dir, esdeDir)) File(d, folder).listFiles()?.sortedBy { it.name }?.forEach { f ->
            val ext = f.name.substringAfterLast('.', "").lowercase()
            if (ext in IMG_EXTS) sources.getOrPut(f.name.substringBeforeLast('.')) { f }
        }
        // games with a Fragile label already get a label cart on the shelf: scraped art doesn't replace it
        val fragile = library.games(sys, includeHidden = true).orEmpty().filter { it.media[Library.LABELS] != null }.map { File(it.id).nameWithoutExtension }.toSet()
        var made = 0; var skipped = 0; var failed = 0
        if (force) for (st in labelled) if (try { refit(sys, st, fit); true } catch (_: Exception) { false }) made++ else failed++
        for ((st, src) in sources.entries.sortedBy { it.key }) {
            if (st in labelled || st in fragile) { if (!force) skipped++; continue }
            val esdeCart = esdeCart(st)
            if (!force && (cartPath(sys, st).isFile || esdeCart?.isFile == true)) { skipped++; continue }
            // an ES-DE file is never replaced
            val target = if (shareNow && esdeCart != null && !esdeCart.exists()) esdeCart else cartPath(sys, st)
            try {
                val art = Image.decode(src.readBytes(), 1000) ?: error("unreadable")
                val cart = composite(sys, st, art, fit)
                lock.withLock { target.parentFile!!.mkdirs(); writePng(cart, target) }
                made++
            } catch (_: Exception) { failed++ }
        }
        return JSONObject().put("made", made).put("skipped", skipped).put("failed", failed)
    }

    // ---------------------------------------------------------------- box art and manuals (Details)
    fun ownMedia(g: Game, kind: String): File? = File(media, "${g.system}/$kind").listFiles()?.firstOrNull { it.isFile && it.name.substringBeforeLast('.') == File(g.id).nameWithoutExtension }

    fun putGameMedia(g: Game, kind: String?, body: ByteArray) {
        if (kind != "covers" && kind != "manuals") throw HttpError(400, tr("err.not_found"))
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val stem = File(g.id).nameWithoutExtension
        // check the upload first: a bad file must not cost the one already there
        val png = if (kind == "manuals") {
            if (body.size < 5 || body.copyOf(5).decodeToString() != "%PDF-") throw HttpError(400, tr("err.not_a_pdf"))
            null
        } else Png.encode(thumbnail(decode(body), 1000))
        val dir = File(media, "${g.system}/$kind").apply { mkdirs() }
        lock.withLock {
            dir.listFiles()?.filter { it.name.substringBeforeLast('.') == stem }?.forEach { it.delete() }
            if (png == null) write(body, File(dir, "$stem.pdf")) else write(png, File(dir, "$stem.png"))
        }
        onUpload(g.system, stem, kind, true)
    }

    /** IMadeDis Web's own uploads, for sync (scraped files are not synced). */
    var onUpload: (system: String, stem: String, kind: String, present: Boolean) -> Unit = { _, _, _, _ -> }

    fun deleteGameMedia(g: Game, kind: String?) {
        if (kind != "covers" && kind != "manuals") throw HttpError(400, tr("err.not_found"))
        ownMedia(g, kind)?.delete() ?: throw HttpError(404, tr("err.not_found"))
        onUpload(g.system, File(g.id).nameWithoutExtension, kind, false)
    }

    // ---------------------------------------------------------------- pictures
    private fun decode(body: ByteArray): Image {
        val img = Image.decode(body, 1000) ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (img.w.toLong() * img.h > 60_000_000L) throw HttpError(400, tr("err.that_picture_is_too_large"))
        return img
    }

    /** Shrink only, keep the shape (Pillow's thumbnail). */
    private fun thumbnail(b: Image, box: Int): Image {
        if (b.w <= box && b.h <= box) return b
        val s = min(box.toDouble() / b.w, box.toDouble() / b.h)
        return Scale.to(b, max(1, (b.w * s).roundToInt()), max(1, (b.h * s).roundToInt()))
    }

    private fun writePng(img: Image, target: File) = write(Png.encode(img), target)

    /** Through a temp file and a rename, so the shelf never reads half a file. */
    private fun write(bytes: ByteArray, target: File) {
        val tmp = File(target.parentFile!!, ".${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    companion object {
        private val SYS_RE = Regex("^[a-z0-9][a-z0-9_-]{0,40}$")
        private val IMG_EXTS = setOf("png", "jpg", "jpeg")
        private val ART_SOURCES = listOf("titlescreens", "screenshots", "covers", "miximages")
        private fun Double.clamp01() = if (isNaN()) 0.5 else coerceIn(0.0, 1.0)
        private fun round3(v: Double) = (v * 1000).roundToInt() / 1000.0
    }
}
