package dev.imadedis.scrape

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import dev.imadedis.library.Game
import dev.imadedis.library.Library
import dev.imadedis.library.SystemDef
import dev.imadedis.json.JSONObject
import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.io.sleepMs
import dev.imadedis.io.startThread

/** The network, behind an interface so tests can fake it. */
interface Http {
    class Resp(val code: Int, val body: ByteArray) { val text get() = body.decodeToString() }
    fun get(url: String): Resp
    /** Download to `to` (via a temp file). Returns the HTTP code. */
    fun download(url: String, to: File): Int
}

/** ScreenScraper developer credentials (from local.properties via BuildConfig) and the user's own account. */
/** ScreenScraper's softname: the app, the platform and the version (one dev account for every
 *  IMadeDis build; ScreenScraper tells builds apart by this). */
fun ssSoftName(base: String, version: String, platform: String = "Android") = "${base.ifBlank { "IMadeDis" }}-$platform-$version"

data class SsCreds(val devId: String, val devPassword: String, val softName: String, val user: String?, val password: String?) {
    val usable get() = devId.isNotBlank() && devPassword.isNotBlank()
}

/**
 * Fills IMadeDis's media folder (or ES-DE's downloaded_media when shared) (and, with ScreenScraper, gamelist details) for games that are
 * missing them. One request at a time; ScreenScraper requests are paced under the account's own
 * per-minute limit and the run stops before the daily quota or on any quota/closed reply.
 */
class Scraper(
    private val library: Library,
    private val http: Http,
    private val creds: () -> SsCreds,
    private val backupDir: File?,
    /** After a system is done (and only if something was written): e.g. build Slot carts. */
    private val afterSystem: (system: String, opts: ScrapeOptions) -> Unit = { _, _ -> },
    /** ScreenScraper's API (game lookups). */
    private val pacer: Pacer = Pacer(),
    /** ScreenScraper's pictures and files: lighter than a lookup, still inside the account's per-minute limit. */
    private val mediaPacer: Pacer = Pacer(minGapMs = 100),
    private val libretroPacer: Pacer = Pacer(minGapMs = 150),
    /** The kinds this build fetches (BaseOS: no videos, it has nothing to play them with). */
    val offered: List<MediaKind> = MediaKind.values().toList(),
    /** "Share new art with ES-DE": new files go into ES-DE's downloaded_media when it has none for that game. */
    private val shareMedia: () -> Boolean = { true },
    /** Whether a system (by theme name) already has a console picture of the user's or a theme's (never replaced). */
    private val ownConsolePicture: (String) -> Boolean = { false },
    /** What ScreenScraper did not have (kept in IMadeDis/scrape_misses.json; in memory in tests). */
    private val misses: ScrapeMisses = ScrapeMisses(library.own?.let { File(it, "scrape_misses.json") }),
) {
    /** Forget every remembered miss (IMadeDis Web: "Ask ScreenScraper again"). Returns how many there were. */
    fun forgetMisses(): Int = missLock.withLock { misses.size.also { misses.forgetAll() } }
    private val missLock = Lock()
    private val statusLock = Lock()

    private val DETAILS = "details"

    data class Status(
        val running: Boolean = false, val source: String = "", val system: String = "", val game: String = "",
        val systemsDone: Int = 0, val systemsTotal: Int = 0, val gamesDone: Int = 0, val gamesTotal: Int = 0,
        val files: Int = 0, val details: Int = 0, val notFound: Int = 0, val skipped: Int = 0, val failed: Int = 0,
        /** Games not asked about because ScreenScraper recently had nothing (more) for them. */
        val remembered: Int = 0,
        val quota: Quota? = null, val stopReason: String? = null, val log: List<String> = emptyList(),
        val startedAt: Long = 0, val endedAt: Long = 0,
    )

    @kotlin.concurrent.Volatile var status = Status(); private set
    @kotlin.concurrent.Volatile private var cancel = false

    fun start(opts: ScrapeOptions): String? = statusLock.withLock {
        if (status.running) return@withLock tr("scrape.a_scrape_is_already_running")
        if (opts.source == "screenscraper" && !creds().usable) return@withLock tr("scrape.this_build_has_no_screenscraper_developer")
        if (opts.media.isEmpty() && !(opts.metadata && opts.source == "screenscraper") && !opts.consoles) return@withLock tr("scrape.nothing_selected_to_scrape")
        cancel = false
        status = Status(running = true, source = opts.source, startedAt = currentTimeMillis())
        startThread("IMadeDisScraper") { run(opts) }
        null
    }

    fun cancel() { cancel = true }

    /** Timings for the log, when a build wants them (where a game's seconds go: checksum, lookup, each file). */
    var trace: ((String) -> Unit)? = null
    private inline fun <T> timed(what: String, f: () -> T): T {
        val t = trace ?: return f()
        val t0 = dev.imadedis.io.currentTimeMillis()
        return f().also { t("scrape: $what ${dev.imadedis.io.currentTimeMillis() - t0} ms") }
    }

    /** Blocking run (tests call this directly). */
    fun run(options: ScrapeOptions) {
        val opts = options.copy(media = options.media.filter { it in offered }.toSet())
        if (!status.running) status = Status(running = true, source = opts.source, startedAt = currentTimeMillis())
        var stop: String? = null
        try {
            library.reload() // start from what is on disk now
            val defs = library.systemDefs().values.filter { (opts.systems.isEmpty() || it.name in opts.systems) && it.name != "androidapps" }
            update { it.copy(systemsTotal = defs.size) }
            for (def in defs) {
                if (cancel) { stop = tr("scrape.cancelled"); break }
                val before = status.files + status.details
                stop = scrapeSystem(def, opts)
                update { it.copy(systemsDone = it.systemsDone + 1) }
                library.reload()
                missLock.withLock { misses.save() }
                if (status.files + status.details > before) try { timed("after ${def.name} (build carts)") { afterSystem(def.name, opts) } } catch (e: Exception) { log(tr("scrape.carts_failed", "system" to def.name, "reason" to e.message)) }
                if (stop != null) break
            }
            if (stop == null && opts.consoles && !cancel) stop = consolePictures(defs, opts)
        } catch (e: Exception) {
            stop = tr("scrape.stopped_error", "reason" to e.message)
        }
        missLock.withLock { misses.save() }
        if (status.remembered > 0) log(trn("scrape.remembered", status.remembered, "days" to misses.days))
        val reason = stop
        log(reason ?: tr("scrape.done"))
        update { it.copy(running = false, stopReason = reason, endedAt = currentTimeMillis(), game = "") }
    }

    /** Where scraped console pictures go: IMadeDis/media/consoles/<theme>.png (read by ConsolePictures). */
    val consolesDir: File? get() = library.ownMediaDir?.let { File(it, "consoles") }

    /**
     * Console pictures from ScreenScraper for systems with games that have none: one request for
     * ScreenScraper's system list, then one download per picture. The user's own pictures and a
     * theme's are never replaced; "Replace" re-fetches only pictures scraped before.
     */
    private fun consolePictures(defs: List<SystemDef>, opts: ScrapeOptions): String? {
        val dir = consolesDir ?: return null
        val c = creds()
        if (!c.usable) { log(tr("scrape.this_build_has_no_screenscraper_developer")); return null }
        val want = defs.filter { d ->
            val t = themeOf(d)
            library.games(d.name).orEmpty().isNotEmpty() && !ownConsolePicture(t) && (opts.overwrite || !File(dir, "$t.png").isFile)
        }
        if (want.isEmpty()) return null
        update { it.copy(system = tr("scrape.console_pictures"), game = "") }
        val url = StringBuilder("https://api.screenscraper.fr/api2/systemesListe.php?devid=").append(enc(c.devId))
            .append("&devpassword=").append(enc(c.devPassword)).append("&softname=").append(enc(c.softName)).append("&output=json")
        if (!c.user.isNullOrBlank() && !c.password.isNullOrBlank()) url.append("&ssid=").append(enc(c.user)).append("&sspassword=").append(enc(c.password))
        val (resp, stop) = ssRequest(url.toString())
        if (stop != null) return stop
        val root = resp?.let { try { JSONObject(it.text) } catch (_: Exception) { null } } ?: run { log(tr("scrape.console_list_failed")); return null }
        val pictures = SystemMedia.pictures(root, opts.consoleStyle, opts.region)
        dir.mkdirs()
        var got = 0
        for (d in want) {
            if (cancel) return tr("scrape.cancelled")
            val platforms = d.platform.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(d.name) }
            val pic = platforms.firstNotNullOfOrNull { ScrapeTables.screenScraper[it] }?.let { pictures[it] }
            if (pic == null) { log(tr("scrape.no_console_picture", "system" to d.fullName)); continue }
            val t = themeOf(d)
            val tmp = File(dir, ".$t.png.part")
            pacer.await()
            val code = http.download(pic, tmp)
            if (code == 429 || code == 430 || code == 431) { tmp.delete(); return quotaStop(code) }
            if (code == 200 && tmp.length() >= ScreenScraperParse.MIN_MEDIA_BYTES) {
                val f = File(dir, "$t.png")
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                got++; log(tr("scrape.console_picture_got", "system" to d.fullName))
            } else { tmp.delete(); log(tr("scrape.no_console_picture", "system" to d.fullName)) }
        }
        update { it.copy(files = it.files + got) }
        return null
    }

    private fun themeOf(d: SystemDef) = (d.theme ?: d.name).lowercase().replace(Regex("[^a-z0-9_.-]"), "")

    /** Returns a reason to stop the whole run, or null to carry on. */
    private fun scrapeSystem(def: SystemDef, opts: ScrapeOptions): String? {
        val platforms = def.platform.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(def.name) }
        // installed apps without an .app file have no file to look up
        val games = library.games(def.name, includeHidden = true).orEmpty().filter { it.file.exists() }
        update { it.copy(system = def.fullName, gamesTotal = it.gamesTotal + games.size) }
        if (games.isEmpty()) return null
        return when (opts.source) {
            "libretro" -> {
                val lr = platforms.firstNotNullOfOrNull { ScrapeTables.libretro[it] }
                if (lr == null) { log(tr("scrape.not_in_libretro", "system" to def.fullName)); update { it.copy(gamesDone = it.gamesDone + games.size, skipped = it.skipped + games.size) }; null }
                else libretroSystem(def, lr, games, opts)
            }
            else -> {
                val ss = platforms.firstNotNullOfOrNull { ScrapeTables.screenScraper[it] }
                if (ss == null) log(tr("scrape.no_ss_system", "system" to def.fullName))
                ssSystem(def, ss, games, opts)
            }
        }
    }

    // ------------------------------------------------------------------ what is missing
    private fun wantedMedia(g: Game, opts: ScrapeOptions, kinds: Collection<MediaKind>) =
        kinds.filter { it in opts.media && (opts.overwrite || g.media[it.folder] == null) }

    private val detailFields = listOf("name", "desc", "releasedate", "developer", "publisher", "genre", "players", "rating")

    /** Gamelist fields to write: only empty ones unless overwriting. The name only if the gamelist has none. */
    private fun wantedFields(g: Game, scraped: Map<String, String>, opts: ScrapeOptions): Map<String, String?> {
        val out = LinkedHashMap<String, String?>()
        for (k in detailFields) {
            val v = scraped[k] ?: continue
            val have = if (k == "name") g.meta["name"] ?: (if (g.name != File(g.id).nameWithoutExtension) g.name else null) else g.meta[k]
            if (opts.overwrite || have.isNullOrBlank()) out[k] = v
        }
        return out
    }

    /**
     * Where a downloaded file goes: IMadeDis's own media folder, or with sharing on, ES-DE's
     * downloaded_media - but only when ES-DE has no picture of that kind for the game, so an ES-DE
     * file is never replaced (a replacement goes to IMadeDis's folder, which IMadeDis reads first).
     */
    private fun target(def: SystemDef, g: Game, kind: MediaKind, ext: String): File {
        val rel = "${def.name}/${kind.folder}/${ScrapeFiles.mediaKey(g)}.${ext.lowercase()}"
        val esdeFile = File(library.esde.mediaDir, rel)
        val ownDir = library.ownMediaDir ?: return esdeFile
        if (shareMedia()) {
            val stem = esdeFile.nameWithoutExtension
            if (esdeFile.parentFile?.listFiles()?.none { it.isFile && it.nameWithoutExtension == stem } != false) return esdeFile
        }
        return File(ownDir, rel)
    }

    /** When overwriting, drop the old file of another type so ES-DE/IMadeDis pick the new one. */
    private fun clearOthers(file: File) {
        val stem = file.nameWithoutExtension
        file.parentFile?.listFiles()?.filter { it.isFile && it.nameWithoutExtension == stem && it.name != file.name }?.forEach { it.delete() }
    }

    // ------------------------------------------------------------------ libretro
    private fun libretroSystem(def: SystemDef, lr: String, games: List<Game>, opts: ScrapeOptions): String? {
        val kinds = MediaKind.values().filter { it.libretro != null && it in opts.media }
        if (kinds.isEmpty()) { update { it.copy(gamesDone = it.gamesDone + games.size) }; return null }
        // one listing per system: every folder's names
        libretroPacer.await()
        val listing = http.get(Libretro.treeUrl(lr))
        if (listing.code != 200) {
            val why = if (listing.code == 403) tr("scrape.github_limit_short") else tr("scrape.listing_failed", "code" to listing.code)
            log(tr("scrape.libretro_why", "system" to def.fullName, "why" to why))
            update { it.copy(gamesDone = it.gamesDone + games.size, failed = it.failed + games.size) }
            return if (listing.code == 403) tr("scrape.stopped_githubs_hourly_limit_for_libretro") else null
        }
        val (indexes, truncated) = try { Libretro.parseTree(listing.text) } catch (e: Exception) { emptyMap<String, Set<String>>() to false }
        if (truncated) log(tr("scrape.listing_cut", "system" to def.fullName))
        for (g in games) {
            if (cancel) return tr("scrape.cancelled")
            update { it.copy(game = g.name) }
            val want = wantedMedia(g, opts, kinds)
            if (want.isEmpty()) { update { it.copy(gamesDone = it.gamesDone + 1, skipped = it.skipped + 1) }; continue }
            var got = 0; var missing = 0
            for (kind in want) {
                val index = indexes[kind.libretro].orEmpty()
                val name = Libretro.pick(File(g.id).nameWithoutExtension, g.meta["name"] ?: g.name, index, opts.region)
                if (name == null) { missing++; continue }
                val file = target(def, g, kind, "png")
                libretroPacer.await()
                val code = http.download(Libretro.fileUrl(lr, kind.libretro!!, name, ::enc), file)
                if (code == 200) { if (opts.overwrite) clearOthers(file); got++ } else missing++
            }
            if (got > 0) log(trn("scrape.game_files", got, "game" to g.name))
            update { it.copy(gamesDone = it.gamesDone + 1, files = it.files + got, notFound = it.notFound + (if (got == 0 && missing > 0) 1 else 0)) }
        }
        return null
    }

    // ------------------------------------------------------------------ ScreenScraper
    private fun ssSystem(def: SystemDef, ssId: Int?, games: List<Game>, opts: ScrapeOptions): String? {
        val c = creds()
        for (g in games) {
            if (cancel) return tr("scrape.cancelled")
            status.quota?.let { if (it.exhausted) return tr("scrape.quota_used_n", "used" to it.requestsToday, "max" to it.maxPerDay) }
            update { it.copy(game = g.name) }
            val sys = def.name
            // ScreenScraper did not know this ROM a little while ago: don't ask again (Replace asks anyway)
            if (!opts.overwrite && misses.gameNotFound(sys, g)) {
                update { it.copy(gamesDone = it.gamesDone + 1, skipped = it.skipped + 1, remembered = it.remembered + 1) }; continue
            }
            val missing = wantedMedia(g, opts, MediaKind.values().toList())
            val want = if (opts.overwrite) missing else missing.filter { !misses.kindMissing(sys, g, it.folder) }
            val emptyDetails = opts.metadata && (opts.overwrite || detailFields.any { k -> k != "name" && g.meta[k].isNullOrBlank() })
            val wantDetails = emptyDetails && (opts.overwrite || !misses.kindMissing(sys, g, DETAILS))
            if (want.isEmpty() && !wantDetails) {
                val held = missing.isNotEmpty() || emptyDetails // something is missing, but ScreenScraper had none of it lately
                update { it.copy(gamesDone = it.gamesDone + 1, skipped = it.skipped + 1, remembered = it.remembered + if (held) 1 else 0) }; continue
            }

            val rom = ScrapeFiles.romFile(g)
            val url = StringBuilder("https://api.screenscraper.fr/api2/jeuInfos.php?devid=").append(enc(c.devId))
                .append("&devpassword=").append(enc(c.devPassword)).append("&softname=").append(enc(c.softName)).append("&output=json")
            if (!c.user.isNullOrBlank() && !c.password.isNullOrBlank()) url.append("&ssid=").append(enc(c.user)).append("&sspassword=").append(enc(c.password))
            if (ssId != null) url.append("&systemeid=").append(ssId)
            url.append("&romtype=rom&romnom=").append(enc(rom.name))
            if (rom.isFile) url.append("&romtaille=").append(rom.length())
            timed("md5 ${rom.length() / 1024} KB") { ScrapeFiles.md5(rom) }?.also { trace?.invoke("scrape:   md5 $it ${rom.name}") }?.let { url.append("&md5=").append(it) }

            val (resp, stop) = timed("lookup ${g.name}") { ssRequest(url.toString()) }
            if (stop != null) return stop
            if (resp == null) { update { it.copy(gamesDone = it.gamesDone + 1, failed = it.failed + 1) }; continue }
            if (resp.code == 404 || resp.text.startsWith("Erreur")) {
                misses.markGameNotFound(sys, g)
                update { it.copy(gamesDone = it.gamesDone + 1, notFound = it.notFound + 1) }; continue
            }
            val root = try { JSONObject(resp.text) } catch (_: Exception) { null }
            if (root == null) { log(tr("scrape.unreadable_reply", "game" to g.name)); update { it.copy(gamesDone = it.gamesDone + 1, failed = it.failed + 1) }; continue }
            ScreenScraperParse.quota(root)?.let { q -> pacer.perMinute = q.maxPerMin; mediaPacer.perMinute = q.maxPerMin; update { it.copy(quota = q) } }
            val game = ScreenScraperParse.game(root, opts)
            if (game == null) { misses.markGameNotFound(sys, g); update { it.copy(gamesDone = it.gamesDone + 1, notFound = it.notFound + 1) }; continue }
            misses.found(sys, g)

            var files = 0
            for (kind in want) {
                if (cancel) return tr("scrape.cancelled")
                val m = game.media[kind] ?: run { misses.markKindMissing(sys, g, kind.folder); null } ?: continue
                val file = target(def, g, kind, m.ext)
                timed("wait ${kind.folder}") { mediaPacer.await() }
                val code = timed("download ${kind.folder}") { http.download(m.url, file) }.also { trace?.invoke("scrape:   ${file.length() / 1024} KB") }
                if (code == 200 && file.length() < ScreenScraperParse.MIN_MEDIA_BYTES) {
                    file.delete(); misses.markKindMissing(sys, g, kind.folder); log(tr("scrape.placeholder", "game" to g.name, "kind" to kind.label))
                }
                else if (code == 200) { if (opts.overwrite) clearOthers(file); files++; misses.found(sys, g, kind.folder) }
                else if (code == 429 || code == 430 || code == 431) return quotaStop(code)
            }
            var wrote = 0
            if (wantDetails) {
                val fields = wantedFields(g, game.fields, opts)
                if (fields.isNotEmpty()) { timed("details") { library.setGameFields(g, fields, backupDir) }; wrote = 1; misses.found(sys, g, DETAILS) }
                else if (!opts.overwrite) misses.markKindMissing(sys, g, DETAILS) // nothing for the empty fields
            }
            log((if (wrote > 0) trn("scrape.game_files_details", files, "game" to g.name) else trn("scrape.game_files", files, "game" to g.name)))
            update { it.copy(gamesDone = it.gamesDone + 1, files = it.files + files, details = it.details + wrote) }
        }
        return null
    }

    /** One API request with ES-DE-like retries. Returns (reply or null on failure, reason to stop). */
    private fun ssRequest(url: String): Pair<Http.Resp?, String?> {
        var tries = 0
        while (true) {
            if (cancel) return null to tr("scrape.cancelled")
            pacer.await()
            val r = try { http.get(url) } catch (e: Exception) {
                if (++tries >= 3) { log(tr("scrape.ss_unreachable", "reason" to e.message)); return null to null }
                sleepMs(3000); continue
            }
            when (r.code) {
                200, 404 -> return r to null
                429 -> { if (++tries >= 3) return null to quotaStop(429); sleepMs(5000) }  // too many threads: wait, retry
                430, 431 -> return null to quotaStop(r.code)
                401 -> return null to tr("scrape.stopped_screenscraper_is_only_open_to")
                403 -> return null to tr("scrape.stopped_screenscraper_refused_the_developer_login")
                423 -> return null to tr("scrape.stopped_screenscrapers_api_is_closed_right")
                426 -> return null to tr("scrape.stopped_screenscraper_says_this_software_version")
                400 -> { log(tr("scrape.bad_request", "text" to r.text.take(80))); return null to null }
                in 500..599 -> { if (++tries >= 3) return null to tr("scrape.server_error", "code" to r.code); sleepMs(3000) }
                else -> { log(tr("scrape.reply_code", "code" to r.code)); return null to null }
            }
        }
    }

    private fun quotaStop(code: Int) = when (code) {
        429 -> tr("scrape.stopped_screenscraper_says_too_many_requests")
        430 -> tr("scrape.stopped_todays_screenscraper_allowance_is_used")
        else -> tr("scrape.stopped_too_many_games_screenscraper_did")
    }

    // ------------------------------------------------------------------ status helpers
    private fun update(f: (Status) -> Status) = statusLock.withLock { status = f(status) }
    private fun log(line: String) = update { it.copy(log = (it.log + line).takeLast(200)) }
    private fun enc(s: String) = Url.encode(s)
}
