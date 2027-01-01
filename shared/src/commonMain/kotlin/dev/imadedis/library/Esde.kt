package dev.imadedis.library

import kotlin.concurrent.Volatile

import dev.imadedis.io.XmlDocument
import dev.imadedis.io.XmlElement
import dev.imadedis.io.XmlReader
import dev.imadedis.io.File

/**
 * Where ES-DE keeps things on this device. Pure JVM (no android.*) so it can be unit-tested.
 * `storage` is the shared-storage root (/storage/emulated/0 on Android).
 */
class Esde(val storage: File) {
    val root = File(storage, "ES-DE")

    fun setting(name: String): String? {
        val text = try { File(root, "settings/es_settings.xml").readText() } catch (_: Exception) { return null }
        val m = Regex("""<(?:string|bool|int|float) name="${Regex.escape(name)}" value="([^"]*)"""").find(text) ?: return null
        return m.groupValues[1].ifBlank { null }
    }

    val mediaDir: File get() = setting("MediaDirectory")?.let { File(it) } ?: File(root, "downloaded_media")

    /**
     * IMadeDis's own choice of games folder (settings.json `romsDir`). Once chosen it alone counts:
     * null when it is not there (an SD card taken out), so the launcher can say so.
     */
    @Volatile var chosen: () -> String? = { null }

    val romsDir: File?
        get() {
            chosen()?.let { return File(it).takeIf { f -> f.isDirectory } }
            return listOfNotNull(setting("ROMDirectory")?.let { File(it) }, File(storage, "ROMs")).firstOrNull { it.isDirectory }
        }

    fun gamelistFile(system: String) = File(root, "gamelists/$system/gamelist.xml")
    val customSystemsFile get() = File(root, "custom_systems/es_systems.xml")
    val customFindRulesFile get() = File(root, "custom_systems/es_find_rules.xml")
}

/**
 * ES-DE's own Android tables (es_systems.xml, es_find_rules.xml), bundled with IMadeDis because
 * ES-DE keeps them inside its APK. Text, so the library stays pure JVM.
 */
class EsdeTables(val systemsXml: String?, val findRulesXml: String?) {
    companion object { val NONE = EsdeTables(null, null) }
}

/** XML helpers tolerant of ES-DE's files (gamelists can have two root elements). */
internal object Xml {
    fun parseLenient(text: String): XmlDocument = XmlReader.parseLenient(text)

    fun children(e: XmlElement, tag: String? = null): List<XmlElement> = e.children.filter { tag == null || it.tagName == tag }

    fun text(e: XmlElement, tag: String): String? = children(e, tag).firstOrNull()?.textContent?.trim()
}
