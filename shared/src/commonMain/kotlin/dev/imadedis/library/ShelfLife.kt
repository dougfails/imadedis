package dev.imadedis.library

import dev.imadedis.i18n.tr

import dev.imadedis.io.File
import dev.imadedis.io.Time

/*
 * Stage 4, Shelf Life: a cart shows how it has been kept. A game never played comes in shrink
 * wrap, a cart left on the shelf gathers dust, a well-played one shows its wear.
 *
 * Ported from Fragile (fragilesilver/slot-fragile, GPL-3.0-or-later):
 * crates/slot-store/src/play_log.rs and the level rules in crates/slot-ui/src/shelf_life.rs.
 * Same file format as Fragile's play_log.txt, keyed "<system>/<game id>" here.
 */

/** One game's record. Times are Unix seconds. */
data class PlayRecord(
    /** Seconds spent in the game (IMadeDis: launch to return, so approximate). */
    var seconds: Long = 0,
    /** When the game was last played, if ever. */
    var last: Long? = null,
    /** When IMadeDis first saw the game on a shelf, so dust starts from then. */
    var seen: Long? = null,
    /** When the cart was last cleaned. */
    var cleaned: Long? = null,
    /** `seconds` when the cart was last cleaned, so wear builds again only with more play. */
    var wornFrom: Long = 0,
    /** When Clean All Carts took the cart out of its shrink wrap, if it did. */
    var opened: Long? = null,
    /** Fields this version doesn't know, kept as they were. */
    val other: MutableList<Pair<String, String>> = ArrayList(),
) {
    fun played() = seconds > 0 || last != null
    fun unwrapped() = played() || opened != null
    /** Since when the cart has sat untouched: the last of being played, cleaned or first seen. */
    fun idleSince(): Long? = listOfNotNull(last, cleaned, seen).maxOrNull()
    fun wornSeconds() = (seconds - wornFrom).coerceAtLeast(0)
}

object ShelfLife {
    const val MAX_DUST = ShelfLevels.MAX_DUST
    /** Wear goes one further than dust (Fragile leaves the last level out of its docs). */
    const val MAX_WEAR = ShelfLevels.MAX_WEAR
    /** Days on the shelf, untouched, before each level of dust. */
    val DUST_DAYS = longArrayOf(14, 45, 90)
    /** Hours of play since the last clean before each level of wear. */
    val WEAR_HOURS = longArrayOf(3, 8, 25, 100)

    fun dustLevel(idleSecs: Long) = DUST_DAYS.count { idleSecs >= it * 86_400 }
    fun wearLevel(playedSecs: Long) = WEAR_HOURS.count { playedSecs >= it * 3_600 }

    /** FNV-1a over the stem's bytes, as Fragile's seed_of, so a cart always looks the same. */
    fun seedOf(stem: String): Long {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (b in stem.encodeToByteArray()) {
            h = h xor (b.toLong() and 0xff)
            h *= 0x100000001b3L
        }
        return h
    }

    /** ES-DE's "20261119T150232" (local time) as Unix seconds. */
    fun esdeTime(s: String?): Long? {
        if (s.isNullOrBlank() || s.startsWith("1970")) return null
        return Time.parseEsde(s)
    }

    /** Play time for menus and IMadeDis Web, in the chosen language. */
    fun playTimeText(seconds: Long): String {
        val minutes = seconds / 60
        val h = minutes / 60; val m = minutes % 60
        return when {
            h == 0L && m == 0L -> tr("time.under_minute")
            h == 0L -> tr("time.m", "m" to m)
            else -> tr("time.hm", "h" to h, "m" to m.toString().padStart(2, '0'))
        }
    }

    /** Play time as written on the cart's sticker: part of the art, so always this short form (the hand-written font is Latin only). */
    fun stickerTimeText(seconds: Long): String {
        val minutes = seconds / 60
        val h = minutes / 60; val m = minutes % 60
        return when {
            h == 0L && m == 0L -> "< 1 m"
            h == 0L -> "$m m"
            else -> "$h h ${m.toString().padStart(2, '0')} m"
        }
    }
}

/** What both logs know about a game: IMadeDis's record merged with ES-DE's own play history. */
data class KeptState(val seconds: Long, val last: Long?, val record: PlayRecord?, val esdePlayed: Boolean)

/**
 * Fragile's PlayLog. One line per game: "<system>/<id>", then tab-separated key=value fields.
 * ES-DE's gamelist history (playtime, lastplayed, playcount) also counts, because games are
 * still played from ES-DE. The two never time the same session (ES-DE does not see games
 * IMadeDis launches), so play times add up; the later last-played wins.
 */
class ShelfLog(private val games: MutableMap<String, PlayRecord> = HashMap()) {

    fun get(system: String, id: String): PlayRecord? = games[key(system, id)]

    /** Every record by "<system>/<id>" (sync). */
    fun all(): Map<String, PlayRecord> = games

    /** The record for a "<system>/<id>" key, made when missing (sync). */
    fun record(key: String): PlayRecord = games.getOrPut(key) { PlayRecord() }
    private fun entry(system: String, id: String) = games.getOrPut(key(system, id)) { PlayRecord() }

    /** A stretch of play that ended at `now`. */
    fun addPlay(system: String, id: String, seconds: Long, now: Long) {
        val r = entry(system, id)
        r.seconds += seconds.coerceAtLeast(0)
        r.last = now
        if (r.seen == null) r.seen = now
    }

    /** Note games not seen before. True when any was new. */
    fun see(games: Iterable<Pair<String, String>>, now: Long): Boolean {
        var new = false
        for ((s, id) in games) {
            val r = entry(s, id)
            if (r.seen == null) { r.seen = now; new = true }
        }
        return new
    }

    /** Wipe a cart: dust starts again from now, wear from the play so far (`playedSecs`). */
    fun clean(system: String, id: String, now: Long, playedSecs: Long) {
        val r = entry(system, id)
        r.cleaned = now
        if (r.seen == null) r.seen = now
        r.wornFrom = playedSecs
    }

    /** Clean All Carts: every cart wiped of dust and wear, and unwrapped ones opened. */
    fun cleanAll(games: Iterable<Triple<String, String, KeptState>>, now: Long) {
        for ((s, id, kept) in games) {
            clean(s, id, now, kept.seconds)
            val r = entry(s, id)
            if (!r.unwrapped() && !kept.esdePlayed) r.opened = now
        }
    }

    /**
     * A system's console picture: dust from the last play of any of its games (IMadeDis's or
     * ES-DE's), from its last wipe, or from when IMadeDis first saw it, whichever is latest.
     */
    fun consoleLook(system: String, games: Iterable<Game>, now: Long, dustOn: Boolean = true): Look {
        if (!dustOn) return Look()
        val r = get(system, CONSOLE)
        val lastPlay = games.mapNotNull { kept(it).last }.maxOrNull()
        val idle = listOfNotNull(lastPlay, r?.cleaned, r?.seen).maxOrNull() ?: return Look()
        return Look(dust = ShelfLife.dustLevel(now - idle))
    }

    /** Wipe a console picture: its dust starts again from now. */
    fun cleanConsole(system: String, now: Long) {
        val r = entry(system, CONSOLE)
        r.cleaned = now
        if (r.seen == null) r.seen = now
    }

    /**
     * Reset to unplayed: IMadeDis's play time, last play, wear and opening are forgotten, and the
     * cart counts as new on the shelf from `now` (fresh, no dust). ES-DE's own history must be
     * cleared from the gamelist too, or the game still counts as played.
     */
    fun resetUnplayed(system: String, id: String, now: Long) {
        val r = entry(system, id)
        r.seconds = 0; r.last = null; r.opened = null; r.cleaned = null; r.wornFrom = 0
        r.seen = now
    }

    /** Put shrink wrap back on unplayed carts that Clean All Carts opened. */
    fun rewrapUnplayed() { games.values.forEach { it.opened = null } }

    fun anyOpened() = games.values.any { it.opened != null && !it.played() }

    /** Merge with the gamelist's own history. */
    fun kept(game: Game): KeptState {
        val r = get(game.system, game.id)
        val esLast = ShelfLife.esdeTime(game.lastPlayed)
        val seconds = (r?.seconds ?: 0) + game.playTime
        val last = listOfNotNull(r?.last, esLast).maxOrNull()
        val esPlayed = game.playCount > 0 || game.playTime > 0 || esLast != null
        return KeptState(seconds, last, r, esPlayed)
    }

    fun look(game: Game, now: Long, wrapOn: Boolean = true, dustOn: Boolean = true, wearOn: Boolean = true): Look {
        val k = kept(game)
        val r = k.record
        val played = k.esdePlayed || (r?.unwrapped() == true)
        val idle = listOfNotNull(k.last, r?.cleaned, r?.seen).maxOrNull()
        val dust = if (dustOn && idle != null) ShelfLife.dustLevel(now - idle) else 0
        val wear = if (wearOn) ShelfLife.wearLevel((k.seconds - (r?.wornFrom ?: 0)).coerceAtLeast(0)) else 0
        return Look(wrapOn && !played, dust, wear, heart = game.favorite)
    }

    fun text(): String = buildString {
        for (name in games.keys.sorted()) {
            val r = games.getValue(name)
            append(name).append("\tseconds=").append(r.seconds)
            for ((k, v) in listOf("last" to r.last, "seen" to r.seen, "cleaned" to r.cleaned, "opened" to r.opened))
                if (v != null) append('\t').append(k).append('=').append(v)
            if (r.wornFrom > 0) append("\tworn_from=").append(r.wornFrom)
            for ((k, v) in r.other) append('\t').append(k).append('=').append(v)
            append('\n')
        }
    }

    companion object {
        fun key(system: String, id: String) = "$system/$id"
        /** Record id for a system's console picture ("<system>/@console"; no ROM is named that). */
        const val CONSOLE = "@console"

        fun parse(text: String): ShelfLog {
            val games = HashMap<String, PlayRecord>()
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val fields = line.split('\t')
                val name = fields[0]
                if (!name.contains('/')) continue
                val r = PlayRecord()
                for (f in fields.drop(1)) {
                    val eq = f.indexOf('=')
                    if (eq < 0) continue
                    val k = f.substring(0, eq); val v = f.substring(eq + 1)
                    val n = v.toLongOrNull()
                    when {
                        k == "seconds" && n != null -> r.seconds = n
                        k == "last" && n != null -> r.last = n
                        k == "seen" && n != null -> r.seen = n
                        k == "cleaned" && n != null -> r.cleaned = n
                        k == "worn_from" && n != null -> r.wornFrom = n
                        k == "opened" && n != null -> r.opened = n
                        else -> r.other += k to v
                    }
                }
                games[name] = r
            }
            return ShelfLog(games)
        }

        fun read(f: File): ShelfLog = try { if (f.isFile) parse(f.readText()) else ShelfLog() } catch (_: Exception) { ShelfLog() }

        fun write(f: File, log: ShelfLog) {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, ".${f.name}.tmp")
            tmp.writeText(log.text())
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }
}
