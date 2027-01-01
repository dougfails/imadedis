package dev.imadedis.launcher

import dev.imadedis.i18n.tr
import dev.imadedis.io.File

/**
 * The loading screen (white wordmark on near-black, as the RG SP's boot logo): "IMadeDis", or
 * "YouMadeDis" once the user has made IMadeDis their own (changed a setting, added a wallpaper,
 * slot or console picture, rearranged the menu, picked a cart colour), or a picture of the user's.
 * settings.json `loadingScreen`: auto (default) | imadedis | youmadedis | picture;
 * the picture is IMadeDis/loading/picture.png (IMadeDis Web upload, saved again as a fresh PNG).
 */
object LoadingScreen {
    const val AUTO = "auto"
    const val IMADEDIS = "imadedis"
    const val YOUMADEDIS = "youmadedis"
    const val PICTURE = "picture"
    val MODES = listOf(AUTO, IMADEDIS, YOUMADEDIS, PICTURE)

    const val I_MADE_DIS = "IMadeDis"
    const val YOU_MADE_DIS = "YouMadeDis"

    /** Background and text colours (the boot logo's). */
    const val BACKGROUND = 0xff120e0c.toInt()
    const val INK = 0xfff6f4ef.toInt()

    /** Settings IMadeDis writes by itself, or everyday use rather than making it your own. */
    private val NOT_CUSTOM = setOf("romsDir", "legacyArt", "volume", "brightness", "loadingScreen")
    /** Folders whose files are the user's own uploads (a .json beside them is only labels). */
    private val UPLOAD_DIRS = listOf("wallpapers", "bezels", "consoles")
    private val OWN_FILES = listOf("menu_layout.json", "cart_colours.json")

    fun pictureFile(data: IMadeDisData) = File(data.root, "loading/picture.png")

    /** The chosen mode; "picture" without a picture falls back to automatic. */
    fun mode(data: IMadeDisData): String {
        val m = data.settings().optString("loadingScreen", AUTO).takeIf { it in MODES } ?: AUTO
        return if (m == PICTURE && !pictureFile(data).isFile) AUTO else m
    }

    /** Has the user changed anything from how IMadeDis comes? */
    fun customised(data: IMadeDisData): Boolean {
        val s = data.settings()
        if (s.keys().asSequence().any { it !in NOT_CUSTOM }) return true
        for (d in UPLOAD_DIRS) {
            if (File(data.root, d).listFiles()?.any { it.isFile && !it.name.startsWith(".") && !it.name.endsWith(".json") } == true) return true
        }
        return OWN_FILES.any { File(data.root, it).isFile }
    }

    /** What to show: a wordmark, or the picture file (word = null). */
    class Choice(val word: String?, val picture: File?)

    fun choose(data: IMadeDisData): Choice = try {
        when (mode(data)) {
            PICTURE -> Choice(null, pictureFile(data))
            IMADEDIS -> Choice(I_MADE_DIS, null)
            YOUMADEDIS -> Choice(YOU_MADE_DIS, null)
            else -> Choice(if (customised(data)) YOU_MADE_DIS else I_MADE_DIS, null)
        }
    } catch (_: Exception) { Choice(I_MADE_DIS, null) }

    /** For IMadeDis Web: the mode, what automatic would show now, whether there is a picture. */
    fun info(data: IMadeDisData): dev.imadedis.json.JSONObject {
        val own = customised(data)
        return dev.imadedis.json.JSONObject()
            .put("mode", mode(data))
            .put("customised", own)
            .put("autoWord", if (own) YOU_MADE_DIS else I_MADE_DIS)
            .put("hasPicture", pictureFile(data).isFile)
    }

    /** The choices a menu offers (mode, label): automatic, the two wordmarks, the picture when there is one. */
    fun choices(info: dev.imadedis.json.JSONObject): List<Pair<String, String>> =
        listOf(AUTO to tr("ui.loading_auto", "word" to info.optString("autoWord")), IMADEDIS to I_MADE_DIS, YOUMADEDIS to YOU_MADE_DIS) +
            (if (info.optBoolean("hasPicture")) listOf(PICTURE to tr("ui.loading_picture")) else emptyList())

    fun setMode(data: IMadeDisData, mode: String) {
        require(mode in MODES) { "mode" }
        data.updateSettings { if (mode == AUTO) it.remove("loadingScreen") else it.put("loadingScreen", mode) }
    }

    /** Keeps a picture already re-encoded as PNG, and switches to it. */
    fun savePicture(data: IMadeDisData, png: ByteArray) {
        val f = pictureFile(data)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".picture.png.tmp")
        tmp.writeBytes(png)
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        setMode(data, PICTURE)
    }

    fun removePicture(data: IMadeDisData) {
        pictureFile(data).delete()
        if (data.settings().optString("loadingScreen") == PICTURE) setMode(data, AUTO)
    }
}
