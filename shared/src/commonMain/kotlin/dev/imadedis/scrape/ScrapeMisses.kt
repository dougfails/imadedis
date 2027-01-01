package dev.imadedis.scrape

import dev.imadedis.library.Game
import dev.imadedis.json.JSONObject
import dev.imadedis.io.File
import dev.imadedis.io.currentTimeMillis

/**
 * What ScreenScraper did not have, so the scraper does not ask again on every run (its rules
 * ask apps not to repeat requests, and it limits unrecognised lookups per day). Per game:
 * "not found" and, for a found game, which kinds of media (and "details") it had nothing for,
 * each with the time it was asked. A miss counts for [days]; it is forgotten sooner when the ROM
 * file changes (size or time), and ignored when the user ticks Replace.
 *
 * Stored in IMadeDis/scrape_misses.json: {"<system>/<game id>": {"rom": "<size>:<mtime>",
 * "game": <secs>, "kinds": {"covers": <secs>, ...}}}. In memory only when `file` is null.
 */
class ScrapeMisses(private val file: File?, private val now: () -> Long = { currentTimeMillis() / 1000 }, val days: Int = 30) {
    private val all: JSONObject = file?.takeIf { it.isFile }?.let { f -> try { JSONObject(f.readText()) } catch (_: Exception) { null } } ?: JSONObject()
    private var dirty = false

    private fun key(system: String, g: Game) = "$system/${g.id}"
    private fun stamp(g: Game) = "${g.file.length()}:${g.file.lastModified()}"

    /** The entry for a game, if it is about this very ROM file (else it is dropped). */
    private fun entry(system: String, g: Game): JSONObject? {
        val e = all.optJSONObject(key(system, g)) ?: return null
        if (e.optString("rom") != stamp(g)) { all.remove(key(system, g)); dirty = true; return null }
        return e
    }

    private fun fresh(secs: Long) = secs > 0 && now() - secs < days * 86_400L

    fun gameNotFound(system: String, g: Game): Boolean = entry(system, g)?.optLong("game", 0)?.let(::fresh) == true

    fun kindMissing(system: String, g: Game, kind: String): Boolean =
        entry(system, g)?.optJSONObject("kinds")?.optLong(kind, 0)?.let(::fresh) == true

    private fun touch(system: String, g: Game): JSONObject {
        val e = entry(system, g) ?: JSONObject().put("rom", stamp(g)).also { all.put(key(system, g), it) }
        dirty = true
        return e
    }

    fun markGameNotFound(system: String, g: Game) { touch(system, g).put("game", now()) }

    fun markKindMissing(system: String, g: Game, kind: String) {
        val e = touch(system, g)
        (e.optJSONObject("kinds") ?: JSONObject().also { e.put("kinds", it) }).put(kind, now())
    }

    /** The game was found and had this after all (e.g. after Replace): forget older misses for it. */
    fun found(system: String, g: Game, kind: String? = null) {
        val e = entry(system, g) ?: return
        if (kind == null) e.remove("game") else e.optJSONObject("kinds")?.remove(kind)
        dirty = true
    }

    fun forgetAll() { all.keys().asSequence().toList().forEach { all.remove(it) }; dirty = true; save() }

    val size get() = all.length()

    fun save() {
        val f = file ?: return
        if (!dirty) return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, ".${f.name}.tmp")
            tmp.writeText(all.toString())
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            dirty = false
        } catch (_: Exception) {}
    }
}
