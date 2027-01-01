package dev.imadedis.library

import dev.imadedis.io.File

/**
 * The games folder (ES-DE calls it the ROM directory): one sub-folder per system, named as ES-DE
 * names them. Pure JVM, shared with the desktop build: finding an existing one, and making a new
 * one the way ES-DE does (every system's folder with a systeminfo.txt), so ES-DE and other front
 * ends that follow its layout find everything where they expect it. No BIOS folder: emulators keep
 * their own BIOS locations.
 */
object GamesFolder {
    /** Where people usually keep it, under each storage root (matched without regard to case). */
    val USUAL = listOf("ROMs", "Emulation/roms", "roms")

    /** A folder that looks like a games folder: how many system folders have games in them. */
    data class Found(val dir: File, val systemsWithGames: Int, val systemFolders: Int)

    /**
     * Games folders that exist: `extra` first (ES-DE's ROM directory setting), then [USUAL] under
     * each storage root. `systems` are known system folder names (lower case).
     */
    fun look(roots: List<File>, extra: List<File>, systems: Set<String>): List<Found> {
        val dirs = LinkedHashMap<String, File>()
        fun add(d: File) { if (d.isDirectory) if (key(d) !in dirs) dirs[key(d)] = d }
        extra.forEach(::add)
        for (root in roots) for (rel in USUAL) resolveNoCase(root, rel)?.let(::add)
        return dirs.values.map { examine(it, systems) }.filter { it.systemFolders > 0 || it.dir.name.equals("roms", true) }
    }

    fun examine(dir: File, systems: Set<String>): Found {
        var folders = 0; var withGames = 0
        for (sub in dir.listFiles().orEmpty()) {
            if (!sub.isDirectory || sub.name.lowercase() !in systems) continue
            folders++
            if (sub.listFiles().orEmpty().any { !it.name.startsWith(".") && it.name !in NOT_GAMES }) withGames++
        }
        return Found(dir, withGames, folders)
    }

    /** `root`/`rel`, each path part matched without regard to case (SD cards are case-sensitive). */
    fun resolveNoCase(root: File, rel: String): File? {
        var cur = root
        for (part in rel.split('/')) {
            cur = cur.listFiles()?.firstOrNull { it.isDirectory && it.name.equals(part, ignoreCase = true) } ?: return null
        }
        return cur
    }

    private fun key(f: File) = try { f.canonicalPath.lowercase() } catch (_: Exception) { f.absolutePath.lowercase() }

    /** One system as ES-DE's es_systems.xml defines it, enough to make its folder and systeminfo.txt. */
    data class SystemInfo(val folder: String, val name: String, val fullName: String, val extensions: String,
                          val commands: List<String>, val platform: String?, val theme: String?)

    /** Systems from an es_systems.xml text whose path is %ROMPATH%/<folder>. */
    fun systemsOf(esSystemsXml: String): List<SystemInfo> {
        val doc = Xml.parseLenient(esSystemsXml)
        val out = ArrayList<SystemInfo>()
        for (list in Xml.children(doc.documentElement, "systemList")) for (s in Xml.children(list, "system")) {
            val name = Xml.text(s, "name") ?: continue
            val path = (Xml.text(s, "path") ?: "%ROMPATH%/$name").replace('\\', '/')
            if (!path.startsWith("%ROMPATH%/")) continue
            val folder = path.removePrefix("%ROMPATH%/").trim('/')
            if (folder.isEmpty() || folder.contains("..")) continue
            out += SystemInfo(folder, name, Xml.text(s, "fullname") ?: name, Xml.text(s, "extension")?.trim().orEmpty(),
                Xml.children(s, "command").map { it.textContent.trim() }.filter { it.isNotEmpty() },
                Xml.text(s, "platform"), Xml.text(s, "theme"))
        }
        return out
    }

    /** systeminfo.txt as ES-DE writes it into each system folder. */
    fun systemInfoText(s: SystemInfo): String = buildString {
        append("System name:\n").append(s.name).append("\n\n")
        append("Full system name:\n").append(s.fullName).append("\n\n")
        append("Supported file extensions:\n").append(s.extensions).append("\n\n")
        append("Launch command:\n").append(s.commands.firstOrNull().orEmpty()).append("\n\n")
        if (s.commands.size > 1) {
            append("Alternative launch commands:\n")
            s.commands.drop(1).forEach { append(it).append('\n') }
            append('\n')
        }
        append("Platform (for scraping):\n").append(s.platform ?: s.name).append("\n\n")
        append("Theme folder:\n").append(s.theme ?: s.name).append('\n')
    }

    /**
     * Make `root` and a folder for every system (existing folders and files are left alone; a
     * systeminfo.txt is only written where there is none). Returns how many folders were new.
     */
    fun create(root: File, systems: List<SystemInfo>): Int {
        if (!root.isDirectory && !root.mkdirs()) throw dev.imadedis.io.IOException("Could not create ${root.path}")
        var made = 0
        for (s in systems.distinctBy { it.folder.lowercase() }) {
            val dir = resolveNoCase(root, s.folder) ?: File(root, s.folder)
            if (!dir.isDirectory) { if (!dir.mkdirs()) continue; made++ }
            val info = File(dir, "systeminfo.txt")
            if (!info.exists()) try { info.writeText(systemInfoText(s)) } catch (_: Exception) {}
        }
        return made
    }

    private val NOT_GAMES = setOf("systeminfo.txt", "noload.txt", "media", "gamelist.xml")
}
