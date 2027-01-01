package dev.imadedis.launcher

import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.io.currentTimeMillis

import dev.imadedis.library.Game
import dev.imadedis.library.Look
import dev.imadedis.library.ShelfLog
import dev.imadedis.io.File

/**
 * Shelf Life state on disk: IMadeDis/play_log.txt (Fragile's format). Read once and kept,
 * re-read if the file changes underneath (e.g. edited from the desktop).
 * Switches live in settings.json: shelfWrap, shelfDust, shelfWear (all on by default).
 */
class ShelfStore(private val data: IMadeDisData) {
    private val lock = Lock()
    val file = File(data.root, "play_log.txt")
    private var log: ShelfLog? = null
    private var stamp = -1L

    private fun current(): ShelfLog {
        val m = file.lastModified()
        if (log == null || m != stamp) { log = ShelfLog.read(file); stamp = m }
        return log!!
    }

    fun <T> read(f: (ShelfLog) -> T): T = lock.withLock { f(current()) }

    /** Change and save (only when `change` returns true). */
    fun update(change: (ShelfLog) -> Boolean) = lock.withLock {
        val l = current()
        if (change(l)) { ShelfLog.write(file, l); stamp = file.lastModified() }
    }

    data class Switches(val wrap: Boolean, val dust: Boolean, val wear: Boolean)

    fun switches(): Switches {
        val s = data.settings()
        return Switches(s.optBoolean("shelfWrap", true), s.optBoolean("shelfDust", true), s.optBoolean("shelfWear", true))
    }

    fun setSwitch(name: String, on: Boolean) = data.updateSettings { it.put(name, on) }

    fun look(game: Game, now: Long = nowSecs(), sw: Switches = switches()): Look =
        read { it.look(game, now, sw.wrap, sw.dust, sw.wear) }

    companion object { fun nowSecs() = currentTimeMillis() / 1000 }
}
