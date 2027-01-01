package dev.imadedis.launcher

import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.io.withLock
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import dev.imadedis.library.Library
import dev.imadedis.library.SyncEngine
import dev.imadedis.library.SystemGroups
import kotlin.concurrent.Volatile
import kotlin.random.Random

/**
 * Sync with IMadeDis on other devices through a folder that something else copies between them
 * (Syncthing, a cloud drive's folder app, an SD card moved over...). IMadeDis only reads and writes
 * the folder; when it does so is the user's choice (settings.json `syncMode`: off / manual = only
 * "Sync now" / always = when IMadeDis comes to the front and when it leaves). See [SyncEngine] for
 * the folder format and the merge rule (newest change per item wins). Shared by every build; what
 * differs (where wallpapers, slots, consoles and Cart Studio labels live) comes from [Host].
 *
 * Items (key -> value):
 *   set:<name>                     a setting that belongs to the user (not the device), as JSON
 *   own:<system>|<field>|<id>      IMadeDis's own game records (favourite, emulator, edited details,
 *                                  reset-to-unplayed); "" = cleared
 *   colour:<system>/<stem>         cart colour choice
 *   shelf:<system>/<id>            Shelf Life wipes and opened carts ("c=..;w=..;o=..")
 *   play:<device>:<start>          one play session (never changes; time played adds up)
 *   wallpaper:<name>               "<blob>|<label>"
 *   bezel:<name>                   {"b": blob, "l": label, "m": slot line}
 *   console:<theme>                the user's console picture (blob)
 *   upload:<system>|<kind>|<stem>  box art / manual added in IMadeDis Web (blob)
 *   label:<system>|<stem>          a Cart Studio label picture (blob; the cart is rebuilt from it)
 * <system> is the region group's first system ([SystemGroups.canonical]): the same game in snesna on
 * one device and in snes on another is one item; arrivals go to the system that has the game here.
 * Not synced: ROMs, saves, ES-DE's files, scraped media, device-only settings.
 */
class Sync(private val host: Host) {

    /** What a build provides. */
    interface Host {
        val data: IMadeDisData
        val library: Library
        val shelf: ShelfStore
        val cartColours: CartColourStore
        /** Where the device id and sync state live (not in IMadeDis/, which may itself be synced or shared). */
        val stateDir: File
        val deviceName: String
        /** The user's wallpapers (not built in): name -> label; files are data.wallpapersDir/<name>.jpg. */
        fun wallpapers(): List<Pair<String, String>>
        /** The user's slots: (name, label, slot line); files are bezelDir/<name>.png, labels in bezels.json. */
        fun bezels(): List<Triple<String, String, Float>>
        val bezelDir: File
        /** The user's console pictures (IMadeDis/consoles/<theme>.png). */
        val consoleDir: File
        /** The folder holding <system>/slotlabels/<stem>.png (Android: ES-DE's media; Linux: IMadeDis/media). */
        val labelMedia: File?
        /** A cart colour choice arrived: rebuild that cart's picture where one was made from a label. */
        fun recolour(system: String, stem: String) {}
        /** A Cart Studio label arrived: store it and build the cart. */
        fun saveLabel(system: String, stem: String, bytes: ByteArray)
        fun deleteLabel(system: String, stem: String)
        /** Runs with the play log held (the launcher appends to it too). */
        fun <T> playLogLocked(block: () -> T): T = block()
    }

    data class Report(val ok: Boolean, val message: String, val sent: Int = 0, val received: Int = 0,
                      val devices: Int = 0, val waiting: Int = 0, val changed: Boolean = false)

    private val data get() = host.data
    private val library: Library get() = host.library
    private val stateFile get() = File(host.stateDir, "sync_state.json")
    private val hashFile get() = File(host.stateDir, "sync_hashes.json")
    private val uploadsFile get() = File(data.root, "uploads.json")
    private val lock = Lock()

    @Volatile var last: Report? = null; private set
    @Volatile var lastAt: Long = 0; private set

    val deviceId: String get() = lock.withLock {
        val f = File(host.stateDir, "sync_device")
        f.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.matches(Regex("[0-9a-f]{12}")) }
            ?: Random.nextBytes(6).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
                .also { host.stateDir.mkdirs(); f.writeText(it) }
    }
    val deviceName: String get() = host.deviceName

    fun mode(): String = data.settings().optString("syncMode", OFF).takeIf { it in MODES } ?: OFF
    fun folder(): File? = data.settings().optString("syncFolder", "").ifEmpty { null }?.let(::File)

    /** IMadeDis Web uploads (box art, manuals) are remembered so they sync; scraped files are not. */
    fun markUpload(system: String, stem: String, kind: String, present: Boolean) = lock.withLock {
        val all = IMadeDisData.readJson(uploadsFile)
        val k = "$system|$kind|$stem"
        if (present) all.put(k, true) else all.remove(k)
        IMadeDisData.writeJson(uploadsFile, all)
    }

    // ------------------------------------------------------------------ region groups
    private fun pub(system: String) = SystemGroups.canonical(system)

    /**
     * Where an item for `system` (a group's first system) goes here: the member that has the game
     * (by id, else by file stem), else the first member with games, else the first one with a folder.
     */
    private fun localSystem(system: String, id: String? = null, stem: String? = null): String {
        val members = SystemGroups.groupOf(system)?.members ?: return system
        val defs = library.systemDefs()
        if (id != null || stem != null) for (m in members) {
            if (m !in defs) continue
            val gs = library.games(m, includeHidden = true).orEmpty()
            if (gs.any { (id != null && it.id == id) || (stem != null && File(it.id).nameWithoutExtension == stem) }) return m
        }
        members.firstOrNull { m -> m in defs && library.games(m).orEmpty().isNotEmpty() }?.let { return it }
        return members.firstOrNull { m -> defs[m]?.romDir?.isDirectory == true } ?: system
    }

    /** Per-system settings are keyed by shelf: published by group, applied to the shelf here. */
    private val PER_SYSTEM = setOf("systemWallpapers", "systemBezels")

    private fun pubSetting(name: String, v: Any?): Any? {
        if (name !in PER_SYSTEM || v !is JSONObject) return v
        val o = JSONObject(); for (k in v.keys()) o.put(if (k.startsWith("@")) k else pub(k), v.get(k)); return o
    }
    private fun localSetting(name: String, v: Any?): Any? {
        if (name !in PER_SYSTEM || v !is JSONObject) return v
        val o = JSONObject(); for (k in v.keys()) o.put(if (k.startsWith("@")) k else library.shelfOf(localSystem(k)), v.get(k)); return o
    }

    // ------------------------------------------------------------------ local items
    private val hashes = HashMap<String, String>() // path -> "size:mtime:value"

    /** The sync value of a local file: its blob name, from a cache unless the file changed. */
    private fun blobValue(f: File): String {
        val stamp = "${f.length()}:${f.lastModified()}"
        hashes[f.path]?.let { if (it.substringBeforeLast(':') == stamp) return it.substringAfterLast(':') }
        val v = SyncEngine.sha1(f) + (f.extension.takeIf { it.isNotEmpty() }?.let { ".${it.lowercase()}" } ?: "")
        hashes[f.path] = "$stamp:$v"
        return v
    }

    /** After writing a file from a blob: it counts as that blob (even if re-encoded on the way). */
    private fun alias(f: File, blob: String) { hashes[f.path] = "${f.length()}:${f.lastModified()}:$blob" }

    private val ownMedia get() = File(data.root, "media")

    private fun local(blobFiles: MutableMap<String, File>): Map<String, String?> {
        val out = HashMap<String, String?>()
        val s = data.settings()
        for (k in SYNCED_SETTINGS) if (s.has(k)) out["set:$k"] = JSONArray().put(pubSetting(k, s.get(k))).toString()
        for (sys in library.ownSystems()) for ((id, fields) in library.ownFields(sys)) for ((f, v) in fields) out["own:${pub(sys)}|$f|$id"] = v
        IMadeDisData.readJson(File(data.root, "cart_colours.json")).let { c ->
            for (k in c.keys()) out["colour:${pub(k.substringBefore('/'))}/${k.substringAfter('/')}"] = c.optString(k)
        }
        host.shelf.read { log ->
            for ((k, r) in log.all()) {
                val v = listOfNotNull(r.cleaned?.let { "c=$it" }, r.wornFrom.takeIf { it > 0 }?.let { "w=$it" }, r.opened?.let { "o=$it" })
                if (v.isNotEmpty()) out["shelf:${pub(k.substringBefore('/'))}/${k.substringAfter('/')}"] = v.joinToString(";")
            }
        }
        val me = deviceId
        File(data.root, "playlog.jsonl").takeIf { it.isFile }?.forEachLine { line ->
            val o = try { JSONObject(line) } catch (_: Exception) { null } ?: return@forEachLine
            if (!o.has("end")) return@forEachLine
            val dev = o.optString("device", me)
            // a session that came from another device keeps the exact text it came with
            out["play:$dev:${o.optLong("start")}"] = o.optString("sync").ifEmpty { playValue(o) }
        }
        for ((name, label) in host.wallpapers()) {
            val f = File(data.wallpapersDir, "$name.jpg")
            if (f.isFile) { val b = blobValue(f); blobFiles[b] = f; out["wallpaper:$name"] = "$b|$label" }
        }
        for ((name, label, mouth) in host.bezels()) {
            val f = File(host.bezelDir, "$name.png")
            if (f.isFile) { val v = blobValue(f); blobFiles[v] = f; out["bezel:$name"] = JSONObject().put("b", v).put("l", label).put("m", mouth.toDouble()).toString() }
        }
        host.consoleDir.listFiles()?.filter { it.isFile && it.name.endsWith(".png") && !it.name.startsWith(".") }?.forEach { f ->
            val v = blobValue(f); blobFiles[v] = f; out["console:${f.nameWithoutExtension}"] = v
        }
        val ups = IMadeDisData.readJson(uploadsFile)
        for (k in ups.keys()) {
            val parts = k.split('|', limit = 3).takeIf { it.size == 3 } ?: continue
            val (sys, kind, stem) = parts
            val f = File(ownMedia, "$sys/$kind").listFiles()?.firstOrNull { it.isFile && it.nameWithoutExtension == stem } ?: continue
            val v = blobValue(f); blobFiles[v] = f; out["upload:${pub(sys)}|$kind|$stem"] = v
        }
        host.labelMedia?.listFiles()?.filter { it.isDirectory }?.forEach { sysDir ->
            File(sysDir, "slotlabels").listFiles()?.filter { it.isFile && it.name.endsWith(".png") }?.forEach { f ->
                val v = blobValue(f); blobFiles[v] = f; out["label:${pub(sysDir.name)}|${f.nameWithoutExtension}"] = v
            }
        }
        return out
    }

    private fun playValue(o: JSONObject) = JSONObject().put("system", pub(o.optString("system"))).put("id", o.optString("id"))
        .put("name", o.optString("name")).put("start", o.optLong("start")).put("end", o.optLong("end")).toString()

    // ------------------------------------------------------------------ applying arrivals
    /** Applies one arrived item. False = not possible yet (its file hasn't arrived): try next time. */
    private fun apply(engine: SyncEngine, key: String, v: String?): Boolean {
        val type = key.substringBefore(':'); val rest = key.substringAfter(':')
        return when (type) {
            "set" -> {
                if (rest !in SYNCED_SETTINGS) return true
                data.updateSettings { s -> if (v == null) s.remove(rest) else s.put(rest, localSetting(rest, JSONArray(v).get(0))) }; true
            }
            "own" -> {
                val p = rest.split('|', limit = 3).takeIf { it.size == 3 } ?: return true
                val (field, id) = p[1] to p[2]
                val sys = localSystem(p[0], id = id)
                library.setOwnRaw(sys, id, field, v)
                if (field == Library.RESET_PLAYED && v != null) host.shelf.update { it.resetUnplayed(sys, id, ShelfStore.nowSecs()); true }
                true
            }
            "colour" -> {
                val stem = rest.substringAfter('/')
                val sys = localSystem(rest.substringBefore('/'), stem = stem)
                host.cartColours.setChoice(sys, stem, v ?: CartColourStore.AUTO)
                try { host.recolour(sys, stem) } catch (_: Exception) {}
                true
            }
            "shelf" -> {
                val id = rest.substringAfter('/')
                val sys = localSystem(rest.substringBefore('/'), id = id)
                host.shelf.update { log ->
                    val r = log.record("$sys/$id")
                    val m = v?.split(';')?.associate { it.substringBefore('=') to (it.substringAfter('=').toLongOrNull() ?: 0L) }.orEmpty()
                    r.cleaned = m["c"]; r.wornFrom = m["w"] ?: 0; r.opened = m["o"]
                    true
                }; true
            }
            "play" -> {
                if (v == null) return true
                val o = JSONObject(v)
                val f = File(data.root, "playlog.jsonl")
                val dev = rest.substringBefore(':'); val start = rest.substringAfter(':').toLongOrNull() ?: return true
                val id = o.optString("id")
                val sys = localSystem(o.optString("system"), id = id)
                val added = host.playLogLocked {
                    // already here (the same session sent again in other words): never count it twice
                    val known = f.takeIf { it.isFile }?.useLines { lines -> lines.any { l ->
                        try { JSONObject(l).let { it.optLong("start") == start && it.optString("device", deviceId) == dev } } catch (_: Exception) { false }
                    } } == true
                    if (!known) f.appendText(JSONObject(v).put("system", sys).put("device", dev).put("sync", v).toString() + "\n")
                    !known
                }
                if (!added) return true
                val secs = ((o.optLong("end") - o.optLong("start")) / 1000).coerceAtLeast(0)
                host.shelf.update { log ->
                    val r = log.record("$sys/$id")
                    r.seconds += secs
                    val end = o.optLong("end") / 1000
                    if ((r.last ?: 0) < end) r.last = end
                    if (r.seen == null) r.seen = end
                    true
                }; true
            }
            "wallpaper" -> {
                if (!NAME.matches(rest)) return true
                val target = File(data.wallpapersDir, "$rest.jpg")
                val labels = File(data.wallpapersDir, "wallpapers.json")
                if (v == null) { target.delete(); IMadeDisData.writeJson(labels, IMadeDisData.readJson(labels).apply { remove(rest) }); return true }
                val blob = engine.blob(v.substringBefore('|')) ?: return false
                place(blob, target)
                IMadeDisData.writeJson(labels, IMadeDisData.readJson(labels).put(rest, v.substringAfter('|')))
                true
            }
            "bezel" -> {
                if (!NAME.matches(rest)) return true
                val target = File(host.bezelDir, "$rest.png")
                val info = File(host.bezelDir, "bezels.json")
                if (v == null) { target.delete(); IMadeDisData.writeJson(info, IMadeDisData.readJson(info).apply { remove(rest) }); return true }
                val o = JSONObject(v)
                val blob = engine.blob(o.optString("b")) ?: return false
                place(blob, target)
                IMadeDisData.writeJson(info, IMadeDisData.readJson(info).put(rest, JSONObject().put("label", o.optString("l")).put("mouth", o.optDouble("m", 0.5))))
                true
            }
            "console" -> {
                val t = rest.lowercase().takeIf { SAFE_PART.matches(it) && !it.contains("..") } ?: return true
                val target = File(host.consoleDir, "$t.png")
                if (v == null) { target.delete(); return true }
                place(engine.blob(v) ?: return false, target); true
            }
            "upload" -> {
                val p = rest.split('|', limit = 3).takeIf { it.size == 3 } ?: return true
                val (kind, stem) = p[1] to p[2]
                if (kind !in setOf("covers", "manuals") || !SAFE_PART.matches(p[0]) || stem.contains('/') || stem.contains("..")) return true
                val sys = localSystem(p[0], stem = stem)
                val dir = File(ownMedia, "$sys/$kind")
                dir.listFiles()?.filter { it.isFile && it.nameWithoutExtension == stem }?.forEach { it.delete() }
                if (v == null) { markUpload(sys, stem, kind, false); return true }
                val blob = engine.blob(v) ?: return false
                place(blob, File(dir, "$stem.${blob.extension}"))
                markUpload(sys, stem, kind, true); true
            }
            "label" -> {
                val p = rest.split('|', limit = 2).takeIf { it.size == 2 } ?: return true
                val stem = p[1]
                if (!SAFE_PART.matches(p[0]) || stem.contains('/') || stem.contains("..")) return true
                val sys = localSystem(p[0], stem = stem)
                if (v == null) { try { host.deleteLabel(sys, stem) } catch (_: Exception) {}; return true }
                val blob = engine.blob(v) ?: return false
                host.saveLabel(sys, stem, blob.readBytes())
                host.labelMedia?.let { alias(File(it, "$sys/slotlabels/$stem.png"), v) }
                true
            }
            else -> true
        }
    }

    private fun place(blob: File, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        blob.copyTo(tmp, overwrite = true)
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        alias(target, blob.name)
    }

    // ------------------------------------------------------------------ one sync
    /** One sync now (any thread; callers keep it off the UI thread). */
    fun syncNow(): Report = lock.withLock {
        val r = try { run(folder(), stateFile) } catch (e: Exception) { Report(false, e.message ?: e::class.simpleName ?: "error") }
        last = r; lastAt = currentTimeMillis()
        r
    }

    /**
     * One sync through a folder other than the user's sync folder (built-in sync's private copy,
     * [LinkSync]), with its own saved state. Doesn't change [last].
     */
    fun syncFolder(dir: File, stateName: String): Report = lock.withLock {
        try { run(dir, File(host.stateDir, stateName)) } catch (e: Exception) { Report(false, e.message ?: e::class.simpleName ?: "error") }
    }

    private fun run(dir0: File?, stateFile: File): Report {
        val dir = dir0 ?: return Report(false, "no-folder")
        if (!dir.isDirectory) return Report(false, "folder-missing")
        loadHashes()
        val engine = SyncEngine(dir, deviceId, deviceName)
        val blobs = HashMap<String, File>()
        val local = local(blobs)
        val state = SyncEngine.stateFromJson(IMadeDisData.readJson(stateFile))
        // this device's files go into the folder before its list mentions them
        for ((name, f) in blobs) if (!File(engine.blobsDir, name).isFile) engine.putBlob(f)
        var waiting = 0
        val result = engine.sync(local, state) { arrived ->
            val failed = HashSet<String>()
            for ((k, v) in arrived) {
                val ok = try { apply(engine, k, v) } catch (_: Exception) { false }
                if (!ok) failed += k
            }
            waiting = failed.size
            failed
        }
        host.stateDir.mkdirs()
        IMadeDisData.writeJson(stateFile, SyncEngine.stateToJson(result.merged))
        saveHashes()
        if (result.received > 0) library.reload()
        return Report(true, "ok", result.sent, result.received, result.devices, waiting, result.received > 0)
    }

    private fun loadHashes() {
        if (hashes.isNotEmpty()) return
        val o = IMadeDisData.readJson(hashFile)
        for (k in o.keys()) hashes[k] = o.optString(k)
    }

    private fun saveHashes() {
        val o = JSONObject(); for ((k, v) in hashes) if (File(k).exists()) o.put(k, v)
        IMadeDisData.writeJson(hashFile, o)
    }

    companion object {
        const val OFF = "off"; const val MANUAL = "manual"; const val ALWAYS = "always"
        val MODES = listOf(OFF, MANUAL, ALWAYS)
        /** Settings that are the user's everywhere. Not: games folder, sync, IMadeDis Web, ES-DE writing, art set. */
        val SYNCED_SETTINGS = listOf("wallpaper", "systemWallpapers", "systemArt", "menuTheme", "largeText", "language",
            "shelfWrap", "shelfDust", "shelfWear", "sounds", "bezel", "systemBezels", "topBezel", "wrapShelves", "letterJump",
            "selectButton", "turnOver", "cartColours", "scraper", "screensaverMinutes", "screensaverStretch", "screensaverSound",
            "screensaverFavorites", "screensaverMax", "screensaverResume", "mergeRegions", "layoutSystems", "layoutGames")
        private val NAME = Regex("^[a-z0-9][a-z0-9-]{0,60}$")
        private val SAFE_PART = Regex("^[A-Za-z0-9_.-]{1,40}$")
    }
}
