package dev.imadedis.baseos

import dev.imadedis.art.ShellArt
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
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The slot along the bottom of the shelf, as Android's Bezels: the same settings (`bezel` for all
 * systems, "auto" = the console slot for carts and the car CD for discs; `systemBezels`; `topBezel`
 * for the systems shelf) and the same folder (IMadeDis/bezels/<name>.png + bezels.json {name:
 * {label, mouth}}), so a card moved between devices keeps its slots. Built in on BaseOS: the console
 * slot, the car CD and no slot (the leather slot is Slot's art and only in Android debug builds).
 * A picture's part above the slot line (`mouth`, share of its height) sits behind the carts, the
 * part below in front, so carts sink in at that line.
 */
class Slots(private val data: IMadeDisData, private val assetDir: File) {
    data class Slot(val name: String, val label: String, val builtin: Boolean, val mouth: Float)

    private val lock = Lock()
    val dir get() = File(data.root, "bezels")
    private val infoFile get() = File(dir, "bezels.json")

    fun list(): List<Slot> {
        val info = IMadeDisData.readJson(infoFile)
        val user = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png") && !it.name.startsWith(".") }
            ?.map { it.name.removeSuffix(".png") }
            ?.filter { it !in BUILTIN_NAMES && NAME_RE.matches(it) }
            ?.sorted().orEmpty()
        return builtin() + user.map { n ->
            val o = info.optJSONObject(n)
            Slot(n, o?.optString("label", n) ?: n, false, (o?.optDouble("mouth", DEFAULT_MOUTH.toDouble()) ?: DEFAULT_MOUTH.toDouble()).toFloat())
        }
    }

    /** The all-systems choice: "auto" or a slot's name. */
    fun global(): String {
        val g = data.settings().optString("bezel", AUTO)
        return if (g == AUTO || list().any { it.name == g }) g else AUTO
    }

    fun systemOverrides(): JSONObject = data.settings().optJSONObject("systemBezels") ?: JSONObject()

    /** The systems shelf's own choice; "" = follow the selected system. */
    fun top(): String = data.settings().optString("topBezel", "").takeIf { n -> list().any { it.name == n } }.orEmpty()

    /** The slot a shelf shows: a system's shelf, or (`top`) the systems shelf with `system` selected. */
    fun active(system: String?, top: Boolean): Slot {
        val all = list().associateBy { it.name }
        if (top) top().takeIf { it.isNotEmpty() }?.let { return all.getValue(it) }
        system?.let { s -> systemOverrides().optString(s, "").takeIf { it in all }?.let { return all.getValue(it) } }
        val g = global()
        if (g != AUTO) all[g]?.let { return it }
        return all.getValue(if (system != null && ShellArt.shellFor(system).first == "disc") CD else DECK)
    }

    /** Set the all-systems slot ("auto" allowed), a system's, or the systems shelf's ([TOP]); an empty name clears it. */
    fun setActive(name: String?, system: String?) {
        val n = name.orEmpty()
        if (n.isNotEmpty() && n != AUTO && list().none { it.name == n }) throw HttpError(400, tr("err.no_slot_called_that"))
        data.updateSettings { s ->
            if (system == TOP) {
                if (n == AUTO) throw HttpError(400, tr("err.pick_a_slot_for_the_main"))
                if (n.isEmpty()) s.remove("topBezel") else s.put("topBezel", n)
            } else if (system.isNullOrEmpty()) {
                if (n.isEmpty()) throw HttpError(400, tr("err.pick_a_slot"))
                s.put("bezel", n)
            } else {
                if (n == AUTO) throw HttpError(400, tr("err.pick_a_slot_for_the_system"))
                val m = s.optJSONObject("systemBezels") ?: JSONObject()
                if (n.isEmpty()) m.remove(system) else m.put(system, n)
                s.put("systemBezels", m)
            }
        }
    }

    /** The slot's whole picture file (built-in ones from the assets); null for "none". */
    fun file(name: String): File? = when {
        name == NONE -> null
        name in BUILTIN_NAMES -> File(assetDir, "slots/$name.png").takeIf { it.isFile }
        NAME_RE.matches(name) -> File(dir, "$name.png").takeIf { it.isFile }
        else -> null
    }

    /** The slot's picture at w x h; with `line`, the slot line drawn in red (IMadeDis Web's preview). */
    fun preview(s: Slot, w: Int, h: Int, line: Boolean): Image {
        val img = file(s.name)?.let { Image.decode(it.readBytes()) } ?: throw HttpError(404, tr("err.that_slot_has_no_picture"))
        val out = Scale.to(img, w, h)
        if (line) {
            val y0 = (h * s.mouth - 1.5f).roundToInt().coerceIn(0, h - 1); val y1 = (h * s.mouth + 1.5f).roundToInt().coerceIn(y0 + 1, h)
            for (y in y0 until y1) for (x in 0 until w) out.p[y * w + x] = (0xff shl 24) or (255 shl 16) or (60 shl 8) or 60
        }
        return out
    }

    fun add(label: String?, mouth: Float, body: ByteArray): String {
        val l = label.orEmpty().replace(Regex("[<>&\"]"), "").trim().take(40)
        if (l.isEmpty()) throw HttpError(400, tr("err.give_the_slot_a_name"))
        val name = l.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "slot" }.take(60)
        if (name in BUILTIN_NAMES || name == AUTO || name == LEATHER) throw HttpError(400, tr("err.that_name_is_taken_by_a"))
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val img = Image.decode(body, MAX_W) ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        val pic = if (img.w > MAX_W) Scale.to(img, MAX_W, max(1, (img.h * MAX_W.toDouble() / img.w).roundToInt())) else img
        val png = Png.encode(pic)
        lock.withLock {
            dir.mkdirs()
            val tmp = File(dir, ".$name.png.tmp"); tmp.writeBytes(png)
            if (!tmp.renameTo(File(dir, "$name.png"))) { tmp.copyTo(File(dir, "$name.png"), overwrite = true); tmp.delete() }
            writeInfo(name) { it.put("label", l).put("mouth", clampMouth(mouth).toDouble()) }
        }
        return name
    }

    fun setMouth(name: String, mouth: Float) {
        if (name in BUILTIN_NAMES || file(name) == null) throw HttpError(404, tr("err.not_found"))
        lock.withLock { writeInfo(name) { it.put("mouth", clampMouth(mouth).toDouble()) } }
    }

    fun remove(name: String?) {
        val n = name.orEmpty()
        if (n in BUILTIN_NAMES) throw HttpError(400, tr("err.the_built_in_slots_stay"))
        val f = file(n) ?: throw HttpError(404, tr("err.not_found"))
        lock.withLock {
            f.delete()
            IMadeDisData.writeJson(infoFile, IMadeDisData.readJson(infoFile).apply { remove(n) })
        }
        data.updateSettings { s -> // anything pointing at it falls back to automatic
            if (s.optString("bezel") == n) s.remove("bezel")
            if (s.optString("topBezel") == n) s.remove("topBezel")
            s.optJSONObject("systemBezels")?.let { m -> m.keys().asSequence().toList().filter { m.optString(it) == n }.forEach { m.remove(it) } }
        }
    }

    private fun writeInfo(name: String, change: (JSONObject) -> Unit) {
        val all = IMadeDisData.readJson(infoFile)
        val o = all.optJSONObject(name) ?: JSONObject()
        change(o)
        IMadeDisData.writeJson(infoFile, all.put(name, o))
    }

    /** A getter: the labels follow the language. */
    private fun builtin() = listOf(
        Slot(DECK, tr("bezel.console"), true, DECK_MOUTH),
        Slot(CD, tr("bezel.car_cd"), true, CD_MOUTH),
        Slot(NONE, tr("bezel.none"), true, 1f), // nothing drawn; carts sink off the bottom of the screen
    )

    companion object {
        const val AUTO = "auto"
        const val DECK = "console"
        const val CD = "car-cd"
        const val NONE = "none"
        /** Android's leather slot: not on BaseOS (a card coming from Android with it chosen falls back to automatic). */
        const val LEATHER = "leather"
        const val TOP = "@top"
        const val DECK_MOUTH = 0.56f
        const val CD_MOUTH = 0.40f
        const val DEFAULT_MOUTH = 0.5f
        private const val MAX_W = 1920
        private val BUILTIN_NAMES = setOf(DECK, CD, NONE)
        private val NAME_RE = Regex("^[a-z0-9][a-z0-9-]{0,60}$")
        fun clampMouth(m: Float) = if (m.isNaN()) DEFAULT_MOUTH else m.coerceIn(0.05f, 0.95f)
    }
}
