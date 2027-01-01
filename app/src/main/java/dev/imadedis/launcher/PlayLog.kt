package dev.imadedis.launcher

import android.content.Context
import dev.imadedis.json.JSONObject
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/**
 * Launch/return timestamps for stage 4 (shelf life). Playtime is approximate: it runs from the
 * launch until IMadeDis is back in front. The pending launch is kept in SharedPreferences so it
 * survives Android killing IMadeDis while the emulator runs.
 * File: IMadeDis/playlog.jsonl, one JSON object per line (session history). Each finished
 * session is also added to the Shelf Life log, IMadeDis/play_log.txt.
 */
class PlayLog(ctx: Context, private val data: IMadeDisData, private val shelf: ShelfStore) {
    private val prefs = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    private val file get() = File(data.root, "playlog.jsonl")

    fun started(system: String, id: String, name: String, emulator: String?) {
        prefs.edit().putString("pending", JSONObject()
            .put("system", system).put("id", id).put("name", name)
            .put("emulator", emulator ?: JSONObject.NULL)
            .put("start", System.currentTimeMillis()).toString()).apply()
    }

    /** Call when IMadeDis is in front again. Returns the finished record, if there was one. */
    fun returned(): JSONObject? {
        val raw = prefs.getString("pending", null) ?: return null
        prefs.edit().remove("pending").apply()
        val rec = try { JSONObject(raw) } catch (_: Exception) { return null }
        val end = System.currentTimeMillis()
        rec.put("end", end)
        // Shelf Life: the stretch of play counts towards wear and resets the dust clock.
        val secs = (end - rec.optLong("start", end)) / 1000
        try { shelf.update { it.addPlay(rec.getString("system"), rec.getString("id"), secs, end / 1000); true } } catch (_: Exception) {}
        try {
            synchronized(this) {
                data.root.mkdirs()
                file.appendText(rec.toString() + "\n")
            }
        } catch (_: Exception) {}
        return rec
    }
}
