package dev.imadedis.library

import dev.imadedis.io.sortedByKey

import dev.imadedis.io.File

data class Command(val label: String?, val template: String)

data class SystemDef(
    val name: String,
    val fullName: String,
    val romDir: File,
    /** Lower-case, with the dot: ".gba". ES-DE lists both cases; we match case-insensitively. */
    val extensions: Set<String>,
    /** First is the default; the rest are ES-DE's alternative emulators. */
    val commands: List<Command>,
    val platform: String?,
    val theme: String?,
    /** "custom" (custom_systems/es_systems.xml), "bundled" (ES-DE's table shipped with IMadeDis)
     *  or "systeminfo" (the systeminfo.txt ES-DE writes into each ROM folder). */
    val source: String,
)

/**
 * System definitions, first match wins:
 *  1. custom_systems/es_systems.xml on the device (as in ES-DE);
 *  2. ES-DE's built-in Android table, bundled with IMadeDis (it has the command labels that
 *     gamelists' <alternativeEmulator> refers to);
 *  3. the systeminfo.txt ES-DE writes into each ROM folder (no labels), for anything else.
 * Only systems whose ROM folder exists are returned.
 */
object Systems {
    fun load(esde: Esde, bundledXml: String? = null): Map<String, SystemDef> {
        val roms = esde.romsDir ?: return emptyMap()
        val out = LinkedHashMap<String, SystemDef>()
        val claimed = HashSet<String>()
        val custom = try {
            if (esde.customSystemsFile.isFile) parseCustom(esde.customSystemsFile.readText(), roms) else emptyList()
        } catch (_: Exception) { emptyList() }
        for (d in custom) {
            if (d.romDir.isDirectory) { out[d.name] = d; claimed += d.romDir.canonicalPath }
        }
        val bundled = try {
            if (bundledXml != null) parseCustom(bundledXml, roms, "bundled") else emptyList()
        } catch (_: Exception) { emptyList() }
        for (d in bundled) {
            if (d.name in out || d.romDir.canonicalPath in claimed || !d.romDir.isDirectory) continue
            out[d.name] = d; claimed += d.romDir.canonicalPath
        }
        roms.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name }?.forEach { dir ->
            if (dir.canonicalPath in claimed || dir.name in out) return@forEach
            val info = File(dir, "systeminfo.txt")
            if (!info.isFile) return@forEach
            parseSystemInfo(info.readText(), dir)?.let { out[it.name] = it }
        }
        // folders named the way other front ends name them ("GB", "PS", "Game Boy Advance (GBA)")
        val byName = bundled.associateBy { it.name } + custom.associateBy { it.name }
        roms.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name }?.forEach { dir ->
            if (dir.canonicalPath in claimed) return@forEach
            val sys = FolderNames.systemFor(dir.name) ?: return@forEach
            if (sys in out) return@forEach
            val def = byName[sys] ?: return@forEach
            out[sys] = def.copy(romDir = dir); claimed += dir.canonicalPath
        }
        return out.sortedByKey()
    }

    fun parseCustom(text: String, roms: File, source: String = "custom"): List<SystemDef> {
        val doc = Xml.parseLenient(text)
        val out = ArrayList<SystemDef>()
        for (list in Xml.children(doc.documentElement, "systemList")) {
            for (s in Xml.children(list, "system")) {
                val name = Xml.text(s, "name") ?: continue
                val path = Xml.text(s, "path") ?: "%ROMPATH%/$name"
                out += SystemDef(
                    name = name,
                    fullName = Xml.text(s, "fullname") ?: name,
                    romDir = resolvePath(path, roms),
                    extensions = splitExtensions(Xml.text(s, "extension") ?: ""),
                    commands = Xml.children(s, "command").map {
                        Command(it.getAttribute("label").ifBlank { null }, it.textContent.trim())
                    },
                    platform = Xml.text(s, "platform"),
                    theme = Xml.text(s, "theme"),
                    source = source,
                )
            }
        }
        return out
    }

    /** Format: "Header:" line, value line(s), blank line. */
    fun parseSystemInfo(text: String, dir: File): SystemDef? {
        val blocks = LinkedHashMap<String, MutableList<String>>()
        var key: String? = null
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            when {
                line.isEmpty() -> key = null
                key == null && line.endsWith(":") -> { key = line.dropLast(1); blocks[key] = ArrayList() }
                key != null -> blocks.getValue(key) += line.trim()
            }
        }
        val name = blocks["System name"]?.firstOrNull() ?: return null
        val cmds = (blocks["Launch command"].orEmpty() + blocks["Alternative launch commands"].orEmpty())
            .filter { it.isNotBlank() }.map { Command(null, it) }
        return SystemDef(
            name = name,
            fullName = blocks["Full system name"]?.firstOrNull() ?: name,
            romDir = dir,
            extensions = splitExtensions(blocks["Supported file extensions"]?.joinToString(" ") ?: ""),
            commands = cmds,
            platform = blocks["Platform (for scraping)"]?.firstOrNull(),
            theme = blocks["Theme folder"]?.firstOrNull(),
            source = "systeminfo",
        )
    }

    private fun splitExtensions(s: String) =
        s.split(Regex("\\s+")).filter { it.startsWith(".") }.map { it.lowercase() }.toSet()

    private fun resolvePath(p: String, roms: File): File {
        val r = p.replace("%ROMPATH%", roms.path).replace('\\', '/')
        return File(r)
    }
}
