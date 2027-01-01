package dev.imadedis.launcher

import dev.imadedis.io.Lock
import dev.imadedis.io.withLock

import dev.imadedis.library.CartColours
import dev.imadedis.library.CartColours.Plastic
import dev.imadedis.io.File

/**
 * Cart colours: what each game's cart is moulded in. Automatic by default (read from the ROM's
 * header by [CartColours]); a game can be set to the system's usual colour or a named one in
 * IMadeDis/cart_colours.json ({"<system>/<rom stem>": "auto" | "system" | "gold" | "#rrggbb[:clear]"}).
 * settings.json `cartColours` = "system" turns the automatic part off (one colour per system).
 */
/** `kindOf`: a system's shell kind (gb, gba, n64 ...), from the platform's art tables. */
class CartColourStore(private val data: IMadeDisData, private val kindOf: (String) -> String, private val romsDir: () -> File?) {
    private val lock = Lock()
    private val file get() = File(data.root, "cart_colours.json")
    private val detected = HashMap<String, Any>() // path:mtime -> Plastic or NONE
    private object NONE

    fun choice(system: String, stem: String): String = IMadeDisData.readJson(file).optString("$system/$stem", AUTO)

    fun setChoice(system: String, stem: String, code: String) = lock.withLock {
        val all = IMadeDisData.readJson(file)
        if (code == AUTO) all.remove("$system/$stem") else all.put("$system/$stem", code)
        IMadeDisData.writeJson(file, all)
    }

    /** The plastic for a cart, or null for the system's usual colour. `rom` if known, else found by stem. */
    fun plastic(system: String, stem: String, name: String, rom: File? = null): Plastic? {
        when (val c = choice(system, stem)) {
            SYSTEM -> return null
            AUTO -> {}
            else -> return Plastic.parse(c)
        }
        if (data.settings().optString("cartColours", "real") == "system") return null
        val f = rom ?: romFor(system, stem) ?: return detectByName(system, name)
        val key = "${f.path}:${f.lastModified()}"
        // detect outside the lock (it reads the ROM); a second thread may do the same once, harmlessly
        val hit = lock.withLock { detected[key] }
            ?: (CartColours.detect(kindOf(system), f, name) ?: NONE).also { lock.withLock { detected[key] = it } }
        return hit as? Plastic
    }

    private fun detectByName(system: String, name: String) = CartColours.detect(kindOf(system), null, name)

    private fun romFor(system: String, stem: String): File? =
        romsDir()?.let { File(it, system) }?.listFiles()?.firstOrNull { it.isFile && it.nameWithoutExtension == stem }

    companion object {
        const val AUTO = "auto"
        const val SYSTEM = "system"
        /** The choices offered in the game menu, in order: Automatic, the system's colour, then the named ones. */
        val CHOICES: List<String> = listOf(AUTO, SYSTEM) + CartColours.NAMED.keys
    }
}
