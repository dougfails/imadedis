package dev.imadedis.launcher

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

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
import kotlin.math.roundToInt

/**
 * The slot bezel along the bottom of the shelf. Built in: the Slot leather slot and a car CD
 * player slit (drawn in code). Users can add their own pictures: the part above the picture's
 * slot line sits behind the cart, the part below in front of it, so the cart sinks in at that line.
 *
 * settings.json: `bezel` (all systems; "auto" = leather for carts, car CD for discs) and
 * `systemBezels` {system: name}. Pictures in IMadeDis/bezels/<name>.png, labels and slot lines
 * in bezels.json {name: {label, mouth}}.
 */
class Bezels(private val data: IMadeDisData, private val hasLeather: () -> Boolean = { true }) {

    data class Bezel(val name: String, val label: String, val builtin: Boolean, val mouth: Float)

    val dir get() = File(data.root, "bezels")
    private val infoFile get() = File(dir, "bezels.json")

    fun list(): List<Bezel> {
        val info = IMadeDisData.readJson(infoFile)
        val user = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png") && !it.name.startsWith(".") }
            ?.map { it.name.removeSuffix(".png") }
            ?.filter { it !in BUILTIN && NAME_RE.matches(it) }
            ?.sorted().orEmpty()
        return builtin().values.toList() + user.map { n ->
            val o = info.optJSONObject(n)
            Bezel(n, o?.optString("label", n) ?: n, false, (o?.optDouble("mouth", DEFAULT_MOUTH.toDouble()) ?: DEFAULT_MOUTH.toDouble()).toFloat())
        }
    }

    /** The all-systems choice: "auto" or a bezel name. */
    fun global(): String {
        val g = data.settings().optString("bezel", AUTO)
        return if (g == AUTO || list().any { it.name == g }) g else AUTO
    }

    fun systemOverrides(): JSONObject = data.settings().optJSONObject("systemBezels") ?: JSONObject()

    /** The main shelves' own choice (systems shelf, Favorites, All Apps); "" = follow the selected system. */
    fun top(): String = data.settings().optString("topBezel", "").takeIf { n -> list().any { it.name == n } }.orEmpty()

    /** The bezel a shelf shows. `top`: one of the main shelves, which can have their own. */
    fun active(system: String?, top: Boolean = false): Bezel {
        if (top) top().takeIf { it.isNotEmpty() }?.let { n -> return list().first { it.name == n } }
        return active(system)
    }

    /** The bezel for a system's shelf. `system` null = Favorites / All Apps (no system of their own). */
    fun active(system: String?): Bezel {
        val all = list().associateBy { it.name }
        system?.let { s -> systemOverrides().optString(s, "").takeIf { it in all }?.let { return all.getValue(it) } }
        val g = global()
        if (g != AUTO) all[g]?.let { return it }
        val disc = system != null && Shells.shellFor(system).first == "disc"
        return all.getValue(if (disc) CD else DECK)
    }

    /** Set the all-systems bezel ("auto" allowed) or a system's; an empty name clears the system's. */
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

    fun file(name: String): File {
        if (name in BUILTIN || !NAME_RE.matches(name)) throw HttpError(404, tr("err.not_found"))
        return File(dir, "$name.png").takeIf { it.isFile } ?: throw HttpError(404, tr("err.not_found"))
    }

    fun add(label: String?, mouth: Float, body: ByteArray): String {
        val l = label.orEmpty().replace(Regex("[<>&\"]"), "").trim().take(40)
        if (l.isEmpty()) throw HttpError(400, tr("err.give_the_slot_a_name"))
        val name = Wallpapers.slug(l)
        if (name in BUILTIN || name == AUTO) throw HttpError(400, tr("err.that_name_is_taken_by_a"))
        val pic = decode(body)
        synchronized(this) {
            dir.mkdirs()
            val target = File(dir, "$name.png")
            val tmp = File(dir, ".$name.png.tmp")
            FileOutputStream(tmp.toJava()).use { pic.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            writeInfo(name) { it.put("label", l).put("mouth", clampMouth(mouth).toDouble()) }
        }
        return name
    }

    fun setMouth(name: String, mouth: Float) {
        file(name) // must be a user bezel
        synchronized(this) { writeInfo(name) { it.put("mouth", clampMouth(mouth).toDouble()) } }
    }

    fun remove(name: String?) {
        val n = name.orEmpty()
        if (n in BUILTIN) throw HttpError(400, tr("err.the_built_in_slots_stay"))
        val f = file(n)
        synchronized(this) {
            f.delete()
            IMadeDisData.writeJson(infoFile, IMadeDisData.readJson(infoFile).apply { remove(n) })
        }
        data.updateSettings { s -> // anything pointing at it falls back to automatic
            if (s.optString("bezel") == n) s.remove("bezel")
            if (s.optString("topBezel") == n) s.remove("topBezel")
            s.optJSONObject("systemBezels")?.let { m ->
                m.keys().asSequence().toList().filter { m.optString(it) == n }.forEach { m.remove(it) }
            }
        }
    }

    private fun writeInfo(name: String, change: (JSONObject) -> Unit) {
        val all = IMadeDisData.readJson(infoFile)
        val o = all.optJSONObject(name) ?: JSONObject()
        change(o)
        IMadeDisData.writeJson(infoFile, all.put(name, o))
    }

    private fun decode(body: ByteArray): Bitmap {
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(body, 0, body.size, b)
        if (b.outWidth <= 0 || b.outHeight <= 0) throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (b.outWidth.toLong() * b.outHeight > 40_000_000L) throw HttpError(400, tr("err.that_picture_is_too_large"))
        var sample = 1
        while (b.outWidth / (sample * 2) >= MAX_W) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(body, 0, body.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (bmp.width <= MAX_W) return bmp
        val k = MAX_W.toDouble() / bmp.width
        return Shells.resize(bmp, MAX_W, max(1, (bmp.height * k).roundToInt()))
    }

    /** The built-in slots on this build: the leather is Slot's art and only in debug builds (docs/ASSETS.md). */
    fun builtin() = BUILTIN.filterKeys { it != LEATHER || hasLeather() }

    companion object {
        const val AUTO = "auto"
        const val LEATHER = "leather"
        /** IMadeDis's own cart slot, drawn in code (BezelArt.consoleSlot): the automatic choice for cart systems. */
        const val DECK = "console"
        /** Where the console slot's front lip starts, as a share of the strip's height. */
        const val DECK_MOUTH = 0.56f
        const val CD = "car-cd"
        const val NONE = "none"
        /** setActive's "system" for the main shelves (systems shelf, Favorites, All Apps). */
        const val TOP = "@top"
        /** Where the leather front's opening ends (row 44 of 58 in slot_front_dark.png). */
        const val LEATHER_MOUTH = 44f / 58f
        /** The car CD slit, as a share of the bezel's height. */
        const val CD_MOUTH = 0.40f
        const val DEFAULT_MOUTH = 0.5f
        private const val MAX_W = 1920
        /** A getter: the labels follow the language. */
        val BUILTIN get() = linkedMapOf(
            DECK to Bezel(DECK, tr("bezel.console"), true, DECK_MOUTH),
            LEATHER to Bezel(LEATHER, tr("bezel.leather"), true, LEATHER_MOUTH),
            CD to Bezel(CD, tr("bezel.car_cd"), true, CD_MOUTH),
            // nothing drawn; carts sink off the bottom of the screen
            NONE to Bezel(NONE, tr("bezel.none"), true, 1f),
        )
        private val NAME_RE = Regex("^[a-z0-9][a-z0-9-]{0,60}$")
        fun clampMouth(m: Float) = if (m.isNaN()) DEFAULT_MOUTH else m.coerceIn(0.05f, 0.95f)
    }
}
