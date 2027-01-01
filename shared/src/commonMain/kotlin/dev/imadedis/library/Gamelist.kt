package dev.imadedis.library

import dev.imadedis.io.File

/** One <game> or <folder> entry. `path` is relative to the system's ROM folder, no "./". */
class GamelistEntry(val path: String, val folder: Boolean, val fields: Map<String, String>)

class Gamelist(val entries: Map<String, GamelistEntry>, val alternativeEmulator: String?) {
    companion object {
        val EMPTY = Gamelist(emptyMap(), null)

        fun load(file: File, romDir: File): Gamelist =
            if (!file.isFile) EMPTY else try { parse(file.readText(), romDir) } catch (_: Exception) { EMPTY }

        fun parse(text: String, romDir: File): Gamelist {
            val doc = Xml.parseLenient(text)
            val root = doc.documentElement
            val alt = Xml.children(root, "alternativeEmulator").firstOrNull()?.let { Xml.text(it, "label") }
            val out = LinkedHashMap<String, GamelistEntry>()
            for (list in Xml.children(root, "gameList")) {
                for (e in Xml.children(list)) {
                    if (e.tagName != "game" && e.tagName != "folder") continue
                    val raw = Xml.text(e, "path") ?: continue
                    val rel = normalize(raw, romDir) ?: continue
                    val fields = LinkedHashMap<String, String>()
                    for (c in Xml.children(e)) if (c.tagName != "path") fields[c.tagName] = c.textContent.trim()
                    out[rel] = GamelistEntry(rel, e.tagName == "folder", fields)
                }
            }
            return Gamelist(out, alt)
        }

        /** "./a/b.gba" -> "a/b.gba"; absolute paths inside romDir are made relative. */
        fun normalize(raw: String, romDir: File): String? {
            var p = raw.replace('\\', '/').trim()
            val base = romDir.path.trimEnd('/') + "/"
            if (p.startsWith(base)) p = p.removePrefix(base)
            else if (p.startsWith("/")) return null
            while (p.startsWith("./")) p = p.substring(2)
            return p.trimEnd('/').ifEmpty { null }
        }
    }
}
