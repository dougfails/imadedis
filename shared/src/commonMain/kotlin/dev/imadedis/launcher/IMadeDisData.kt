package dev.imadedis.launcher

import dev.imadedis.io.Lock
import dev.imadedis.io.withLock

import dev.imadedis.json.JSONObject
import dev.imadedis.io.File

/**
 * IMadeDis's own data folder on shared storage (/storage/emulated/0/IMadeDis). Kept outside the
 * app's private storage so it survives reinstalls and can be reached from the desktop.
 *   settings.json        launcher settings (active wallpaper, per-system wallpapers)
 *   fit_defaults.json    per-system label fitting (IMadeDis Web)
 *   wallpapers/          user wallpapers (<name>.jpg) and wallpapers.json (labels)
 */
class IMadeDisData(private val storage: File) {
    val root = File(storage, "IMadeDis")

    /**
     * Before the rename the folder was "IndSlot": move it to "IMadeDis" once (a rename on the same
     * storage; if that fails it is copied and the old folder left as it is). Needs file access, so
     * it runs whenever access is there and does nothing once the new folder exists.
     */
    fun moveOldFolder() = lock.withLock {
        val old = File(storage, OLD_NAME)
        if (!old.isDirectory || root.exists()) return@withLock
        if (!old.renameTo(root)) old.copyRecursively(root)
    }
    val wallpapersDir = File(root, "wallpapers")
    val fitDefaultsFile = File(root, "fit_defaults.json")
    private val settingsFile = File(root, "settings.json")
    private val lock = Lock()

    fun settings(): JSONObject = lock.withLock { readJson(settingsFile) }

    fun updateSettings(change: (JSONObject) -> Unit) = lock.withLock {
        val s = readJson(settingsFile)
        change(s)
        writeJson(settingsFile, s)
    }

    companion object {
        private const val OLD_NAME = "IndSlot"
        fun readJson(f: File): JSONObject =
            try { if (f.isFile) JSONObject(f.readText()) else JSONObject() } catch (_: Exception) { JSONObject() }

        /** Write via temp file + rename so a crash never leaves half a file. */
        fun writeJson(f: File, o: JSONObject) {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, ".${f.name}.tmp")
            tmp.writeText(o.toString(2))
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }
}
