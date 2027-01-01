package dev.imadedis.library

import dev.imadedis.io.sortedByKey

import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.io.Time
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.json.JSONObject
import kotlin.concurrent.Volatile

import dev.imadedis.io.File

/** A launchable entry as the launcher shows it. */
data class Game(
    val system: String,
    /** Primary launch file, relative to the ROM folder ("Silent Hill (USA)/Silent Hill (USA).cue"). Stable id. */
    val id: String,
    val name: String,
    val sortName: String,
    /** Sub-folder this entry sits in when it was not collapsed (null = top level). */
    val folder: String?,
    val file: File,
    /** All discs for a multi-disc game (relative paths), else just the primary file. */
    val discs: List<String>,
    /** Gamelist fields (desc, rating, releasedate, developer, publisher, genre, players, ...). */
    val meta: Map<String, String>,
    val favorite: Boolean,
    val hidden: Boolean,
    val playCount: Int,
    /** ES-DE timestamp "20261119T150232", or null. */
    val lastPlayed: String?,
    /** Seconds, as ES-DE records it. */
    val playTime: Long,
    /** Media type ("covers", "physicalmedia", "videos", ...) -> file. */
    val media: Map<String, File>,
    /** For .app entries (ES-DE androidapps): the package name stored in the file. */
    val androidPackage: String?,
    /** The folder this entry was collapsed from (its gamelist <folder> entry also applies). */
    val collapsedFrom: String? = null,
)

/** An installed app with a launcher icon (on Android, from the package manager). */
data class InstalledApp(val label: String, val pkg: String, val activity: String)

data class SystemSummary(val def: SystemDef, val gameCount: Int, val alternativeEmulator: String?)

/**
 * Stage 2 library layer: ES-DE systems + gamelists + downloaded_media.
 *
 * ES-DE's files are read-only by default. What IMadeDis changes (favourites, emulator choice,
 * scraped details, "reset to unplayed") goes in its own file per system, `own`/gamelists/<system>.json
 * ({"games": {"<game id>": {"<field>": "<value>"}}}, "" = cleared), laid over ES-DE's gamelist:
 * a field IMadeDis never set keeps following ES-DE. `writeEsde` (the user's "Write changes to
 * ES-DE's gamelists") sends changes to ES-DE's gamelist instead, and drops IMadeDis's own value for
 * that field so ES-DE's shows. Media: `own`/media/<system>/<type>/ first, then ES-DE's. Without
 * `own` (tests of the ES-DE writer) everything goes to ES-DE's files as before.
 *
 * ES-DE lists every matching file. A launcher wants one entry per game, so on top of that
 * these rules apply (ours, not ES-DE's):
 *  - a .bin/.img next to a .cue/.ccd/.toc/.mds of the same name is hidden;
 *  - files referenced by an .m3u in the same folder are hidden;
 *  - a folder holding one game, or only the discs of one title ("(Disc 1)", "(Disc 2)"),
 *    becomes a single entry that uses the folder's gamelist name and media first.
 * Other sub-folders are flattened; their games carry `folder`.
 */
class Library(val esde: Esde, val tables: EsdeTables = EsdeTables.NONE, val own: File? = null,
              val writeEsde: () -> Boolean = { false },
              /** Installed apps: they join the Android Apps system (see [withApps]). */
              val installedApps: () -> List<InstalledApp> = { emptyList() },
              /** Region groups (snes / snesna / sfc ...) shown as one shelf: see [SystemGroups]. */
              val mergeRegions: () -> Boolean = { false }) {
    /** IMadeDis's own media folder (scraped art when not shared with ES-DE). */
    val ownMediaDir: File? get() = own?.let { File(it, "media") }
    private fun ownGamelist(system: String) = own?.let { File(it, "gamelists/$system.json") }

    /** `alt`: the system's emulator choice in effect (IMadeDis's own, else ES-DE's); `esdeAlt`: ES-DE's alone. */
    private class Cached(val stamp: String, val games: List<Game>, val alt: String?, val esdeAlt: String?)

    private val cache = HashMap<String, Cached>()
    private val cacheLock = Lock()
    @Volatile private var systemsCache: Pair<String, Map<String, SystemDef>>? = null

    fun systemDefs(): Map<String, SystemDef> {
        val roms = esde.romsDir
        val stamp = "${roms?.path}:${roms?.lastModified()}:${esde.customSystemsFile.lastModified()}"
        systemsCache?.let { if (it.first == stamp) return it.second }
        var defs = Systems.load(esde, tables.systemsXml)
        // Android Apps shows the installed apps even without an androidapps folder
        if (ANDROID_APPS !in defs && roms != null && apps().isNotEmpty()) {
            val def = try { tables.systemsXml?.let { Systems.parseCustom(it, roms, "bundled") }?.firstOrNull { it.name == ANDROID_APPS } } catch (_: Exception) { null }
            if (def != null) defs = (defs + (ANDROID_APPS to def)).sortedByKey()
        }
        return defs.also { systemsCache = stamp to it }
    }

    @Volatile private var appsCache: Pair<Long, List<InstalledApp>>? = null

    /** The installed apps, asked for at most every few seconds (a shelf load asks many times). */
    private fun apps(): List<InstalledApp> {
        val now = currentTimeMillis()
        appsCache?.let { if (now - it.first < 3000) return it.second }
        val a = try { installedApps() } catch (_: Exception) { emptyList() }
        appsCache = now to a
        return a
    }

    /**
     * Every system with its game count. Checking all of them against the disk (~195 systems, a few
     * folder times each) is slow on Android's shared storage, and one shelf load asks many times
     * (shelves, then each shelf's members and games), so the answer is kept for a moment; any change
     * IMadeDis makes itself ([forget], [reload]) drops it at once.
     */
    fun systems(): List<SystemSummary> {
        val now = currentTimeMillis()
        summaryMemo?.let { if (now - it.first in 0 until SUMMARY_MS) return it.second }
        val out = systemDefs().values.map { def ->
            val c = load(def)
            SystemSummary(def, c.games.count { !it.hidden }, c.alt)
        }
        summaryMemo = now to out
        return out
    }
    @Volatile private var summaryMemo: Pair<Long, List<SystemSummary>>? = null

    private fun forget(system: String) { cacheLock.withLock { cache.remove(system) }; summaryMemo = null }

    fun games(system: String, includeHidden: Boolean = false): List<Game>? {
        val def = systemDefs()[system] ?: return null
        val all = load(def).games
        return if (includeHidden) all else all.filter { !it.hidden }
    }

    /**
     * The systems shelf: [systems] with each region group that has games in two or more of its
     * systems shown as one (key = its first member with games, name = the group's, count summed).
     * Every other system, and a group with games in only one system, is unchanged.
     */
    fun shelves(): List<SystemSummary> {
        val all = systems()
        if (!mergeRegions()) return all
        val byName = all.associateBy { it.def.name }
        val out = ArrayList<SystemSummary>()
        val done = HashSet<String>()
        for (s in all) {
            val name = s.def.name
            if (name in done) continue
            val members = membersOf(name, byName)
            if (members.size < 2) { out += s; continue }
            done += members
            val head = byName.getValue(members[0])
            out += SystemSummary(head.def.copy(fullName = SystemGroups.groupOf(name)!!.fullName),
                members.sumOf { byName.getValue(it).gameCount }, head.alternativeEmulator)
        }
        return out
    }

    /** The group's systems that have games, in the group's order (just `system` when it isn't merged). */
    private fun membersOf(system: String, byName: Map<String, SystemSummary>): List<String> {
        val g = SystemGroups.groupOf(system) ?: return listOf(system)
        val m = g.members.filter { (byName[it]?.gameCount ?: 0) > 0 }
        return if (system in m && m.size >= 2) m else listOf(system)
    }

    /** The systems a shelf shows (its key alone unless it is a merged group). */
    fun shelfMembers(key: String): List<String> =
        if (!mergeRegions() || SystemGroups.groupOf(key) == null) listOf(key)
        else membersOf(key, systems().associateBy { it.def.name }).let { if (it.first() == key) it else listOf(key) }

    /** The shelf a system's games are on. */
    fun shelfOf(system: String): String =
        if (!mergeRegions() || SystemGroups.groupOf(system) == null) system
        else membersOf(system, systems().associateBy { it.def.name }).first()

    /** A shelf's games: one system's, or a merged group's together in name order (each keeps its own system). */
    fun shelfGames(key: String, includeHidden: Boolean = false): List<Game>? {
        val members = shelfMembers(key)
        if (members.size == 1) return games(key, includeHidden)
        return members.flatMap { games(it, includeHidden).orEmpty() }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortName })
    }

    fun reload() { cacheLock.withLock { cache.clear(); systemsCache = null }; summaryMemo = null }

    /**
     * Mark or unmark a favorite in ES-DE's gamelist, as ES-DE does (<favorite>true</favorite>,
     * removed when false). See [setGameField] for where it is written.
     */
    fun setFavorite(game: Game, favorite: Boolean, backupDir: File?) =
        setGameField(game, "favorite", if (favorite) "true" else null, backupDir)

    /**
     * Per-game emulator, as ES-DE stores it: <altemulator> holding the command's label.
     * null (or the label the game would get anyway) removes it, so the system choice applies.
     */
    fun setEmulator(game: Game, label: String?, backupDir: File?) =
        setGameField(game, "altemulator", label?.ifBlank { null }, backupDir)

    /**
     * Set or clear a gamelist field for a game. A collapsed folder's <folder> entry gets it if one
     * exists, else the game's own entry (created if missing); clearing clears both. The first
     * time IMadeDis edits a system's gamelist, the original is copied to `backupDir/<system>.xml`.
     */
    fun setGameField(game: Game, field: String, value: String?, backupDir: File?) =
        setGameFields(game, mapOf(field to value), backupDir)

    /** Several fields in one write (scraped metadata). Same entry rules as [setGameField]. */
    fun setGameFields(game: Game, fields: Map<String, String?>, backupDir: File?) {
        if (fields.isEmpty()) return
        if (own != null && !writeEsde()) { setOwnFields(game, fields); return }
        writeEsdeFields(game, fields, backupDir)
        // ES-DE now holds these: IMadeDis's own values would hide them
        if (own != null) setOwnFields(game, fields.mapValues { NOT_SET })
    }

    /**
     * "Reset to unplayed": in IMadeDis's own file, a time before which ES-DE's play count, play
     * time and last played are ignored (ES-DE keeps its history); playing in ES-DE after it shows
     * again. Writing to ES-DE: those three fields are removed from its gamelist.
     */
    fun resetPlayed(game: Game, backupDir: File?, now: String = esdeTime()) {
        if (own != null && !writeEsde())
            setOwnFields(game, mapOf(RESET_PLAYED to now, "playcount" to NOT_SET, "playtime" to NOT_SET, "lastplayed" to NOT_SET))
        else setGameFields(game, mapOf("playcount" to null, "playtime" to null, "lastplayed" to null), backupDir)
    }

    /**
     * Forget IMadeDis's own values for these fields, so ES-DE's (or the scraper's) show again.
     * Writing to ES-DE: the fields are removed from its gamelist instead.
     */
    fun dropOwnFields(game: Game, fields: Collection<String>, backupDir: File?) {
        if (fields.isEmpty()) return
        if (own != null && !writeEsde()) setOwnFields(game, fields.associateWith { NOT_SET })
        else setGameFields(game, fields.associateWith { null }, backupDir)
    }

    /**
     * The emulator for a whole system (Start Menu > This system > Emulator): a command label kept in
     * IMadeDis's own file ({"system": {"altemulator": label}}), which wins over ES-DE's own system choice
     * (<alternativeEmulator> in its gamelist). null = follow ES-DE again. ES-DE's gamelist is never
     * written for this; per-game choices still win over it.
     */
    /** [setSystemEmulator] for a shelf: every system of a merged group that has that emulator gets it (the rest follow ES-DE). */
    fun setShelfEmulator(key: String, label: String?) {
        for (m in shelfMembers(key)) setSystemEmulator(m, label?.takeIf { l -> systemDefs()[m]?.commands?.any { it.label == l } == true })
    }

    fun setSystemEmulator(system: String, label: String?) {
        val file = ownGamelist(system) ?: return
        writeLock.withLock {
            val root = try { if (file.isFile) JSONObject(file.readText()) else JSONObject() } catch (_: Exception) { JSONObject() }
            val sys = root.optJSONObject("system") ?: JSONObject()
            if (label.isNullOrBlank()) sys.remove("altemulator") else sys.put("altemulator", label)
            if (sys.length() == 0) root.remove("system") else root.put("system", sys)
            // nothing of IMadeDis's own left for this system: no file
            if (root.length() == 0 || (root.length() == 1 && root.optJSONObject("games")?.length() == 0)) {
                file.delete(); forget(system); return@withLock
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, ".${file.name}.tmp")
            tmp.writeText(root.toString(1))
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            forget(system)
        }
    }

    /** IMadeDis's own emulator choice for a system, or null. */
    fun ownSystemEmulator(system: String): String? = ownGamelist(system)?.takeIf { it.isFile }?.let { f ->
        try { JSONObject(f.readText()).optJSONObject("system")?.optString("altemulator")?.ifBlank { null } } catch (_: Exception) { null }
    }

    /** ES-DE's own system emulator choice (its gamelist's <alternativeEmulator>), or null. */
    fun esdeSystemEmulator(system: String): String? {
        val def = systemDefs()[system] ?: return null
        return load(def).esdeAlt
    }

    /** Systems that have a file of IMadeDis's own values (for sync). */
    fun ownSystems(): List<String> =
        own?.let { File(it, "gamelists") }?.listFiles()?.filter { it.isFile && it.name.endsWith(".json") && !it.name.startsWith(".") }
            ?.map { it.nameWithoutExtension }.orEmpty()

    /**
     * Sets one of IMadeDis's own values directly, by system and game id (sync from another
     * device): `value` as stored ("" = cleared), null = not set (follow ES-DE).
     */
    fun setOwnRaw(system: String, id: String, field: String, value: String?) {
        val file = ownGamelist(system) ?: return
        writeLock.withLock {
            val root = try { if (file.isFile) JSONObject(file.readText()) else JSONObject() } catch (_: Exception) { JSONObject() }
            val games = root.optJSONObject("games") ?: JSONObject().also { root.put("games", it) }
            val entry = games.optJSONObject(id) ?: JSONObject()
            if (value == null) entry.remove(field) else entry.put(field, value)
            if (entry.length() == 0) games.remove(id) else games.put(id, entry)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, ".${file.name}.tmp")
            tmp.writeText(root.toString(1))
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            forget(system)
        }
    }

    /** IMadeDis's own values for a system: game id -> field -> value ("" = cleared). */
    fun ownFields(system: String): Map<String, Map<String, String>> {
        val f = ownGamelist(system) ?: return emptyMap()
        if (!f.isFile) return emptyMap()
        val games = try { JSONObject(f.readText()).optJSONObject("games") } catch (_: Exception) { null } ?: return emptyMap()
        val out = HashMap<String, Map<String, String>>()
        for (id in games.keys()) {
            val o = games.optJSONObject(id) ?: continue
            out[id] = o.keys().asSequence().associateWith { o.optString(it) }
        }
        return out
    }

    /**
     * Set fields in IMadeDis's own file. null = cleared (hides ES-DE's value), [NOT_SET] = follow
     * ES-DE again. A value equal to what ES-DE already has is not kept.
     */
    private fun setOwnFields(game: Game, fields: Map<String, String?>) {
        val file = ownGamelist(game.system) ?: return
        val def = systemDefs()[game.system] ?: return
        writeLock.withLock {
            val root = try { if (file.isFile) JSONObject(file.readText()) else JSONObject() } catch (_: Exception) { JSONObject() }
            val games = root.optJSONObject("games") ?: JSONObject().also { root.put("games", it) }
            val entry = games.optJSONObject(game.id) ?: JSONObject()
            val base = esdeFields(def, game)
            for ((k, v) in fields) {
                when {
                    v === NOT_SET -> entry.remove(k)
                    k != RESET_PLAYED && (v ?: "") == (base[k] ?: "") -> entry.remove(k) // same as ES-DE: nothing to keep
                    else -> entry.put(k, v ?: "")
                }
            }
            if (entry.length() == 0) games.remove(game.id) else games.put(game.id, entry)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, ".${file.name}.tmp")
            tmp.writeText(root.toString(1))
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            forget(game.system)
        }
    }

    /** The game's fields as ES-DE's gamelist alone has them (folder entry over the file's, as in a scan). */
    private fun esdeFields(def: SystemDef, game: Game): Map<String, String> {
        val gl = Gamelist.load(esde.gamelistFile(def.name), def.romDir)
        val out = LinkedHashMap<String, String>()
        gl.entries[game.id]?.fields?.let { out.putAll(it) }
        game.collapsedFrom?.let { c -> gl.entries[c]?.fields?.forEach { (k, v) -> if (v.isNotEmpty()) out[k] = v } }
        return out
    }

    private fun writeEsdeFields(game: Game, fields: Map<String, String?>, backupDir: File?) {
        val def = systemDefs()[game.system] ?: return
        val file = esde.gamelistFile(game.system)
        writeLock.withLock {
            var text: String? = if (file.isFile) file.readText() else null
            if (text != null && backupDir != null) {
                val b = File(backupDir, "${game.system}.xml")
                if (!b.exists()) { backupDir.mkdirs(); file.copyTo(b) }
            }
            val existing = text?.let { Gamelist.parse(it, def.romDir) }
            val folderEntry = game.collapsedFrom?.takeIf { existing?.entries?.get(it)?.folder == true }
            var changed = false
            for ((field, value) in fields) {
                fun apply(rel: String, folder: Boolean, v: String?) {
                    GamelistWriter.setField(text, def.romDir, rel, folder, field, v, game.name)?.let { text = it; changed = true }
                }
                if (value != null) {
                    apply(folderEntry ?: game.id, folderEntry != null, value)
                    // a stale value on the other entry would win or confuse; clear it
                    if (folderEntry != null) apply(game.id, false, null)
                } else {
                    apply(game.id, false, null)
                    game.collapsedFrom?.let { apply(it, true, null) }
                }
            }
            if (!changed) return
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, ".${file.name}.imadedis.tmp")
            tmp.writeText(text!!)
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            forget(game.system)
        }
    }

    private val writeLock = Lock()

    private fun load(def: SystemDef): Cached {
        val gl = esde.gamelistFile(def.name)
        val md = File(esde.mediaDir, def.name)
        // media types live in sub-folders (covers/, videos/ ...): adding or removing a file only
        // changes that sub-folder's time, so include each one
        val mediaStamp = md.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.joinToString(",") { "${it.name}=${it.lastModified()}" }.orEmpty()
        val om = ownMediaDir?.let { File(it, def.name) }
        val ownMediaStamp = om?.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.joinToString(",") { "${it.name}=${it.lastModified()}" }.orEmpty()
        val og = ownGamelist(def.name)
        val appsStamp = if (def.name == ANDROID_APPS) apps().hashCode().toString() else ""
        // Slot / Fragile keep label art beside the games folder: Labels/<same folder name>/<rom stem>.png
        val labels = def.romDir.parentFile?.parentFile?.let { File(it, "Labels/${def.romDir.name}") }?.takeIf { it.isDirectory }
        val stamp = "${gl.lastModified()}:${def.romDir.lastModified()}:${md.lastModified()}:$mediaStamp:${og?.lastModified()}:$ownMediaStamp:$appsStamp:${labels?.lastModified()}"
        cacheLock.withLock { cache[def.name]?.let { if (it.stamp == stamp) return it } }
        val gamelist = Gamelist.load(gl, def.romDir)
        val media = MediaIndex.build(md).let { esdeMedia -> om?.let { MediaIndex.build(it).over(esdeMedia) } ?: esdeMedia }
            .let { m -> labels?.let { m.over(MediaIndex.ofType(LABELS, it)) } ?: m }
        val overlay = ownFields(def.name)
        val scanned = scan(def, gamelist, media).let { if (def.name == ANDROID_APPS) withApps(def, it, media) else it }
        val games = scanned.map { g -> overlay[g.id]?.let { applyOwn(g, it) } ?: g }
        val c = Cached(stamp, games, ownSystemEmulator(def.name) ?: gamelist.alternativeEmulator, gamelist.alternativeEmulator)
        cacheLock.withLock { cache[def.name] = c }
        return c
    }

    // ---------------------------------------------------------------- scanning

    private sealed class Node(val rel: String) {
        class Launch(rel: String, val file: File) : Node(rel)
        class Folder(rel: String, val children: List<Node>) : Node(rel)
    }

    private fun walk(dir: File, rel: String, exts: Set<String>, depth: Int): List<Node> {
        if (depth > MAX_DEPTH) return emptyList()
        val kids = dir.listFiles() ?: return emptyList()
        if (kids.any { it.name == "noload.txt" }) return emptyList() // ES-DE: skip this folder
        val out = ArrayList<Node>()
        for (f in kids.sortedBy { it.name.lowercase() }) {
            if (f.name.startsWith(".")) continue
            val r = if (rel.isEmpty()) f.name else "$rel/${f.name}"
            val ext = extOf(f.name)
            if (f.isDirectory) {
                // ES-DE "directories interpreted as files": a folder named like a ROM ("Game.m3u").
                if (ext != null && ext in exts) out += Node.Launch(r, f)
                else out += Node.Folder(r, walk(f, r, exts, depth + 1))
            } else if (ext != null && ext in exts) {
                out += Node.Launch(r, f)
            }
        }
        return dedupe(out)
    }

    /** Hide data tracks a .cue/.gdi lists (or a same-name .bin), and discs an .m3u lists. */
    private fun dedupe(nodes: List<Node>): List<Node> {
        val launches = nodes.filterIsInstance<Node.Launch>()
        val stems = launches.groupBy { stemOf(it.file.name).lowercase() }
        val hidden = HashSet<String>()
        for (n in launches) {
            val ext = extOf(n.file.name)
            if (ext in DATA_TRACKS && stems[stemOf(n.file.name).lowercase()].orEmpty().any { extOf(it.file.name) in CUE_SHEETS })
                hidden += n.rel
            if (ext in INDEX_FILES && n.file.isFile) {
                val parent = n.rel.substringBeforeLast('/', "")
                for (ref in referencedFiles(ext!!, safeLines(n.file))) {
                    hidden += if (parent.isEmpty()) ref else "$parent/$ref"
                }
            }
        }
        if (hidden.isEmpty()) return nodes
        return nodes.mapNotNull { n ->
            when (n) {
                is Node.Launch -> if (n.rel in hidden) null else n
                is Node.Folder -> {
                    // an .m3u at this level can reference discs inside sub-folders
                    val kept = n.children.filter { it !is Node.Launch || it.rel !in hidden }
                    if (allLaunches(Node.Folder(n.rel, kept)).isEmpty() && n.children.isNotEmpty()) null
                    else Node.Folder(n.rel, kept)
                }
            }
        }
    }

    private fun allLaunches(n: Node): List<Node.Launch> = when (n) {
        is Node.Launch -> listOf(n)
        is Node.Folder -> n.children.flatMap { allLaunches(it) }
    }

    private fun scan(def: SystemDef, gl: Gamelist, media: MediaIndex): List<Game> {
        val out = ArrayList<Game>()
        fun emit(nodes: List<Node>, parent: String?) {
            for (n in nodes) when (n) {
                is Node.Launch -> out += makeGame(def, gl, media, n, listOf(n), folder = parent, collapsedFrom = null)
                is Node.Folder -> {
                    val ls = allLaunches(n)
                    when {
                        ls.isEmpty() -> {}
                        ls.size == 1 -> out += makeGame(def, gl, media, ls[0], ls, parent, collapsedFrom = n.rel)
                        isMultiDisc(ls) -> {
                            val sorted = ls.sortedBy { discNumber(it.file.name) }
                            out += makeGame(def, gl, media, sorted[0], sorted, parent, collapsedFrom = n.rel)
                        }
                        else -> emit(n.children, n.rel)
                    }
                }
            }
        }
        emit(walk(def.romDir, "", def.extensions, 0), null)
        return out.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortName })
    }

    private fun makeGame(def: SystemDef, gl: Gamelist, media: MediaIndex, primary: Node.Launch,
                         discs: List<Node.Launch>, folder: String?, collapsedFrom: String?): Game {
        val fields = LinkedHashMap<String, String>()
        gl.entries[primary.rel]?.fields?.let { fields.putAll(it) }
        if (collapsedFrom != null) gl.entries[collapsedFrom]?.fields?.forEach { (k, v) -> if (v.isNotEmpty()) fields[k] = v }
        val fallbackName = stemOf((collapsedFrom ?: primary.rel).substringAfterLast('/'))
        val name = fields["name"]?.ifBlank { null } ?: fallbackName
        // Media lookup order: the collapsed folder, each folder level below it, then the file itself.
        val keys = ArrayList<String>()
        if (collapsedFrom != null) {
            var p = primary.rel.substringBeforeLast('/', "")
            val levels = ArrayList<String>()
            while (p.length >= collapsedFrom.length && p.isNotEmpty()) { levels += p; p = p.substringBeforeLast('/', "") }
            // Folders: ES-DE keeps the full name (seen with "Game.m3u" folders); the stripped form is a fallback.
            levels.reversed().forEach { keys += it; if (mediaKey(it) != it) keys += mediaKey(it) }
        }
        // A folder treated as a file ("Game (USA).m3u/") keeps its full name for media, like other folders.
        if (primary.file.isDirectory) keys += primary.rel
        keys += mediaKey(primary.rel)
        val pkg = if (extOf(primary.file.name) == ".app" && primary.file.isFile)
            safeLines(primary.file).firstOrNull()?.trim()?.ifBlank { null } else null
        return Game(
            system = def.name,
            id = primary.rel,
            name = name,
            sortName = fields["sortname"]?.ifBlank { null } ?: name,
            folder = folder,
            file = primary.file,
            discs = discs.map { it.rel },
            meta = fields.filterKeys { it !in RESERVED },
            favorite = fields["favorite"] == "true",
            hidden = fields["hidden"] == "true",
            playCount = fields["playcount"]?.toIntOrNull() ?: 0,
            lastPlayed = fields["lastplayed"]?.ifBlank { null },
            playTime = fields["playtime"]?.toLongOrNull() ?: 0L,
            media = media.lookup(keys),
            androidPackage = pkg,
            collapsedFrom = collapsedFrom,
        )
    }

    /** IMadeDis's own values over a scanned game (fields re-derived as [makeGame] does). */
    private fun applyOwn(g: Game, own: Map<String, String>): Game {
        val fields = LinkedHashMap<String, String>()
        fields.putAll(g.meta)
        fields["favorite"] = if (g.favorite) "true" else ""; fields["hidden"] = if (g.hidden) "true" else ""
        if (g.playCount > 0) fields["playcount"] = g.playCount.toString()
        g.lastPlayed?.let { fields["lastplayed"] = it }
        if (g.playTime > 0) fields["playtime"] = g.playTime.toString()
        val stemName = stemOf((g.collapsedFrom ?: g.id).substringAfterLast('/'))
        if (g.name != stemName) fields["name"] = g.name
        if (g.sortName != g.name) fields["sortname"] = g.sortName
        for ((k, v) in own) if (k != RESET_PLAYED) { if (v.isEmpty()) fields.remove(k) else fields[k] = v }
        own[RESET_PLAYED]?.let { reset ->
            val last = fields["lastplayed"]
            if (last == null || last <= reset) { fields.remove("playcount"); fields.remove("playtime"); fields.remove("lastplayed") }
        }
        val name = fields["name"]?.ifBlank { null } ?: stemName
        return g.copy(
            name = name,
            sortName = fields["sortname"]?.ifBlank { null } ?: name,
            meta = fields.filterKeys { it !in RESERVED && !it.startsWith("@") }.filterValues { it.isNotEmpty() },
            favorite = fields["favorite"] == "true",
            hidden = fields["hidden"] == "true",
            playCount = fields["playcount"]?.toIntOrNull() ?: 0,
            lastPlayed = fields["lastplayed"]?.ifBlank { null },
            playTime = fields["playtime"]?.toLongOrNull() ?: 0L,
        )
    }

    /**
     * Android Apps: ES-DE's .app files plus every installed app no .app file names, so nobody has
     * to make files for their apps. Such an app's entry has no file: its id is "<label>.app" (or
     * "<package>.app" if that name is taken), its `androidPackage` "<package>/<activity>", and it
     * looks up media like a file of that name would. Not hidden by uninstalling: .app files whose
     * app is gone stay, as in ES-DE.
     */
    private fun withApps(def: SystemDef, games: List<Game>, media: MediaIndex): List<Game> {
        val covered = games.mapNotNull { it.androidPackage?.substringBefore('/')?.trim() }.toSet()
        val ids = games.map { it.id.lowercase() }.toHashSet()
        val extra = apps().filter { it.pkg !in covered }.distinctBy { it.pkg + "/" + it.activity }.map { a ->
            var id = a.label.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { a.pkg } + ".app"
            if (id.lowercase() in ids) id = a.pkg + ".app"
            if (id.lowercase() in ids) id = a.pkg + "_" + a.activity.substringAfterLast('.') + ".app"
            ids += id.lowercase()
            Game(system = def.name, id = id, name = a.label, sortName = a.label, folder = null, file = File(def.romDir, id),
                discs = listOf(id), meta = emptyMap(), favorite = false, hidden = false, playCount = 0, lastPlayed = null,
                playTime = 0L, media = media.lookup(listOf(mediaKey(id))), androidPackage = a.pkg + "/" + a.activity)
        }
        if (extra.isEmpty()) return games
        return (games + extra).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortName })
    }

    private fun isMultiDisc(ls: List<Node.Launch>): Boolean {
        if (ls.any { discNumber(it.file.name) == null }) return false
        return ls.map { titleWithoutDisc(stemOf(it.file.name)) }.distinct().size == 1
    }

    // ---------------------------------------------------------------- media

    /** One walk per media type folder; keys are ROM-relative paths without extension. */
    class MediaIndex(private val byType: Map<String, Map<String, File>>) {
        /** This index first, `under` for what this one lacks (per media type and key). */
        fun over(under: MediaIndex): MediaIndex {
            val types = LinkedHashMap<String, Map<String, File>>()
            for (t in (under.byType.keys + byType.keys).sorted()) types[t] = under.byType[t].orEmpty() + byType[t].orEmpty()
            return MediaIndex(types)
        }

        fun lookup(keys: List<String>): Map<String, File> {
            val out = LinkedHashMap<String, File>()
            for ((type, files) in byType) {
                for (k in keys) { val f = files[k]; if (f != null) { out[type] = f; break } }
            }
            return out
        }

        companion object {
            /** One media type from one folder (Slot's Labels/<SYS>). */
            fun ofType(type: String, dir: File): MediaIndex = MediaIndex(walk(dir).let { if (it.isEmpty()) emptyMap() else mapOf(type to it) })

            fun build(systemMedia: File): MediaIndex {
                val types = systemMedia.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty()
                val map = LinkedHashMap<String, Map<String, File>>()
                for (t in types.sortedBy { it.name }) {
                    val files = walk(t)
                    if (files.isNotEmpty()) map[t.name] = files
                }
                return MediaIndex(map)
            }

            private fun walk(top: File): Map<String, File> {
                    val files = HashMap<String, File>()
                    fun go(d: File, rel: String, depth: Int) {
                        if (depth > MAX_DEPTH) return
                        for (f in d.listFiles().orEmpty()) {
                            if (f.name.startsWith(".") || f.name == "_backup") continue
                            val r = if (rel.isEmpty()) f.name else "$rel/${f.name}"
                            if (f.isDirectory) go(f, r, depth + 1)
                            else {
                                val ext = extOf(f.name) ?: continue
                                val prio = MEDIA_EXTS.indexOf(ext)
                                if (prio < 0) continue
                                val key = mediaKey(r)
                                val prev = files[key]
                                if (prev == null || prio < MEDIA_EXTS.indexOf(extOf(prev.name))) files[key] = f
                            }
                        }
                    }
                    go(top, "", 0)
                    return files
            }
        }
    }

    companion object {
        /** How long one check of every system is reused (a shelf load asks many times in a row). */
        const val SUMMARY_MS = 1500L
        /** In IMadeDis's own file: ES-DE play history up to this ES-DE time is ignored. */
        const val RESET_PLAYED = "@resetplayed"
        /** ES-DE's system for Android apps; installed apps join it. */
        const val ANDROID_APPS = "androidapps"
        /** Media type of Slot / Fragile label art (Labels/<SYS>/), composited into a cart. */
        const val LABELS = "labels"
        /** setOwnFields: drop IMadeDis's value so ES-DE's shows. */
        private val NOT_SET: String? = charArrayOf('\u0000').concatToString()

        /** Now as ES-DE writes times (local, "20261207T153000"). */
        fun esdeTime(): String = Time.esde()
        private const val MAX_DEPTH = 8
        private val DATA_TRACKS = setOf(".bin", ".img")
        private val CUE_SHEETS = setOf(".cue", ".ccd", ".toc", ".mds")
        private val INDEX_FILES = setOf(".m3u", ".cue", ".gdi")
        private val CUE_FILE_RE = Regex("""^\s*FILE\s+(?:"([^"]+)"|(\S+))""", RegexOption.IGNORE_CASE)

        /** File names an index file points at: m3u lines, cue FILE entries, gdi track names. */
        fun referencedFiles(ext: String, lines: List<String>): List<String> = lines.mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
            when (ext) {
                ".m3u" -> line
                ".cue" -> CUE_FILE_RE.find(line)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
                ".gdi" -> Regex("""^\d+\s+\d+\s+\d+\s+\d+\s+(?:"([^"]+)"|(\S+))""").find(line)
                    ?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
                else -> null
            }?.replace('\\', '/')
        }
        private val MEDIA_EXTS = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".mp4", ".mkv", ".webm", ".avi", ".pdf")
        private val RESERVED = setOf("name", "sortname", "favorite", "hidden", "playcount", "lastplayed", "playtime")
        private val DISC_RE = Regex("""\s*[(\[](?:disc|disk|cd)\s*(\d+)(?:\s*of\s*\d+)?[)\]]""", RegexOption.IGNORE_CASE)

        fun extOf(name: String): String? {
            val i = name.lastIndexOf('.')
            return if (i <= 0) null else name.substring(i).lowercase()
        }

        fun stemOf(name: String): String {
            val i = name.lastIndexOf('.')
            return if (i <= 0) name else name.substring(0, i)
        }

        /** ES-DE media name: the ROM-relative path with the extension of its last part removed. */
        fun mediaKey(rel: String): String {
            val slash = rel.lastIndexOf('/')
            return rel.substring(0, slash + 1) + stemOf(rel.substring(slash + 1))
        }

        fun discNumber(name: String): Int? = DISC_RE.find(name)?.groupValues?.get(1)?.toIntOrNull()
        fun titleWithoutDisc(stem: String) = stem.replace(DISC_RE, "").trim()

        private fun safeLines(f: File): List<String> =
            try { if (f.length() > 64 * 1024) emptyList() else f.readLines() } catch (_: Exception) { emptyList() }
    }
}
