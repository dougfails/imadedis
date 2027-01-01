package dev.imadedis.companion

import dev.imadedis.io.inputStream
import dev.imadedis.io.outputStream
import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import dev.imadedis.art.ArtLibrary
import dev.imadedis.companion.HttpServer.HttpError
import dev.imadedis.companion.HttpServer.Request
import dev.imadedis.companion.HttpServer.Response
import dev.imadedis.launcher.AppState
import dev.imadedis.launcher.Bezels
import dev.imadedis.launcher.ConsolePictures
import dev.imadedis.launcher.LoadingScreen
import dev.imadedis.scrape.MediaKind
import dev.imadedis.scrape.RealHttp
import dev.imadedis.scrape.Regions
import dev.imadedis.scrape.ScrapeOptions
import dev.imadedis.scrape.ScrapeTables
import dev.imadedis.scrape.Scraper
import dev.imadedis.scrape.ScreenScraperParse
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.launcher.ui.ArtCache
import dev.imadedis.art.ShelfLook
import dev.imadedis.library.Money
import dev.imadedis.library.ShelfLife
import android.graphics.Bitmap
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import dev.imadedis.library.Game
import dev.imadedis.library.LaunchError
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * Request routing. Game art is ported from slot_web.py; wallpapers are IMadeDis launcher
 * assets (IMadeDis/wallpapers); /api/library/... exposes the stage 2 library read-only.
 * Console pictures and restart-esde are not ported and answer 501.
 */
class Routes(private val ctx: Context) {
    private val startedAt = SystemClock.elapsedRealtime()
    private val state = AppState.get(ctx)
    private val data = state.data
    private val art = state.art
    private val scraper = state.scraper
    private val walls = state.wallpapers
    private val library = state.library
    /** Draws carts exactly as the launcher does (Shelf Life included), for the web page. */
    private val carts by lazy {
        val font = try { Typeface.createFromAsset(ctx.assets, "theme/label.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        ArtCache(ctx.assets, font) {}
    }

    fun handle(req: Request): Response {
        if (req.method != "GET") checkOrigin(req)
        val q = req.query
        return when (req.method) {
            "GET" -> get(req.path, q)
            "POST" -> post(req.path, q, req.body)
            "DELETE" -> delete(req.path, q)
            else -> throw HttpError(404, tr("err.not_found"))
        }
    }

    private fun get(path: String, q: Map<String, String>): Response = when (path) {
        "/" -> asset("web/index.html", "text/html; charset=utf-8")
        // the page's text in the chosen language (Start Menu > Display > Language), English for anything missing
        "/i18n.js" -> {
            fun read(code: String) = try { ctx.assets.open("i18n/$code.json").bufferedReader().use { it.readText() } } catch (_: Exception) { "{}" }
            val lang = dev.imadedis.i18n.Tr.lang
            val js = "window.LANG=${JSONObject.quote(lang)};window.L=${read(lang)};window.LE=${read("en")};"
            Response(200, js.toByteArray(), "application/javascript; charset=utf-8")
        }
        "/api/info" -> ok(info())
        "/api/game/details" -> ok(gameDetails(gameFor(q)))
        // -- game art (slot_web.py)
        "/api/systems" -> ok(JSONArray(art.systems()))
        "/api/games" -> {
            if (!art.validSystem(q["system"])) throw HttpError(400, tr("err.bad_system"))
            ok(JSONArray(art.games(q.getValue("system"))))
        }
        "/api/defaults" -> {
            if (!art.validSystem(q["system"])) throw HttpError(400, tr("err.bad_system"))
            val f = art.settingsFor(q.getValue("system"))
            ok(JSONObject().put("fit", f.mode).put("fx", f.fx).put("fy", f.fy))
        }
        "/api/cart" -> Response(200, art.cart(q["system"], q["stem"]), "image/png")
        // -- Cart Studio preview: the blank shell, where its label goes, and a stored label to refit
        "/api/shell" -> Response(200, art.shellPng(q["system"], q["stem"]), "image/png")
        "/api/shell-info" -> ok(art.shellInfo(q["system"]))
        "/api/label" -> Response(200, art.labelBytes(q["system"], q["stem"]), "image/png")
        // -- wallpapers (IMadeDis launcher assets)
        "/api/wallpapers" -> ok(JSONObject()
            .put("wallpapers", JSONArray(walls.list().map {
                JSONObject().put("name", it.name).put("label", it.label).put("builtin", it.builtin)
            }))
            .put("active", walls.active())
            .put("systems", walls.systemOverrides()))
        "/wallpaper" -> {
            val name = q["name"].let { if (it.isNullOrEmpty() || it == "active") walls.active(q["system"]) else it }
            Response(200, walls.bytes(name), "image/jpeg")
        }
        // -- loading screen: IMadeDis / YouMadeDis / the user's picture
        "/api/loading" -> ok(LoadingScreen.info(data))
        "/api/bug-report" -> Response(200, dev.imadedis.launcher.BugReports.text(ctx).toByteArray(), "text/plain; charset=utf-8",
            mapOf("Content-Disposition" to "attachment; filename=\"${dev.imadedis.launcher.BugReport.fileName()}\"", "Cache-Control" to "no-store"))
        "/loading-picture" -> LoadingScreen.pictureFile(data).takeIf { it.isFile }?.let { Response(200, it.readBytes(), "image/png") }
            ?: throw HttpError(404, tr("err.not_found"))
        // -- slot bezels (IMadeDis launcher assets)
        "/api/bezels" -> ok(JSONObject()
            .put("bezels", JSONArray(state.bezels.list().map {
                JSONObject().put("name", it.name).put("label", it.label).put("builtin", it.builtin).put("mouth", it.mouth.toDouble())
            }))
            .put("global", state.bezels.global())
            .put("top", state.bezels.top())
            .put("systems", state.bezels.systemOverrides()))
        "/bezel" -> {
            val b = state.bezels.list().firstOrNull { it.name == q["name"] } ?: throw HttpError(404, tr("err.no_slot_called_that"))
            val mouth = q["mouth"]?.toFloatOrNull()?.let { Bezels.clampMouth(it) } ?: b.mouth
            // w, h: another screen's strip (the BaseOS build takes its slots at 1440 x 120)
            val w = q["w"]?.toIntOrNull()?.coerceIn(64, 4096) ?: 1920; val h = q["h"]?.toIntOrNull()?.coerceIn(8, 512) ?: 135
            Response(200, png(bezelPreview(b.copy(mouth = mouth), q["line"] == "1", w, h)), "image/png")
        }
        // -- library (stage 2)
        "/api/library/systems" -> ok(JSONArray(library.systems()
            .filter { q["all"] == "1" || it.gameCount > 0 }
            .map { s ->
                JSONObject().put("name", s.def.name).put("fullName", s.def.fullName).put("games", s.gameCount)
                    .put("source", s.def.source).put("platform", s.def.platform ?: JSONObject.NULL)
                    .put("extensions", JSONArray(s.def.extensions.sorted()))
                    .put("commands", JSONArray(s.def.commands.map {
                        JSONObject().put("label", it.label ?: JSONObject.NULL).put("command", it.template)
                    }))
                    .put("alternativeEmulator", s.alternativeEmulator ?: JSONObject.NULL)
            }))
        "/api/library/games" -> {
            val sys = q["system"].orEmpty()
            val games = library.games(sys, includeHidden = q["hidden"] == "1") ?: throw HttpError(404, tr("err.no_such_system"))
            ok(JSONArray(games.map { gameJson(it) }))
        }
        "/api/library/media" -> {
            val game = library.games(q["system"].orEmpty(), includeHidden = true)
                ?.firstOrNull { it.id == q["id"] } ?: throw HttpError(404, tr("err.no_such_game"))
            val f = game.media[q["type"].orEmpty()] ?: throw HttpError(404, tr("err.no_such_media"))
            Response(200, ByteArray(0), contentType(f.name), file = f.toJava())
        }
        // What the launcher would send for this game (does not launch anything).
        "/api/library/launch-plan" -> {
            val game = library.games(q["system"].orEmpty(), includeHidden = true)
                ?.firstOrNull { it.id == q["id"] } ?: throw HttpError(404, tr("err.no_such_game"))
            try {
                val p = state.launcher.plan(game)
                ok(JSONObject().put("ok", true).put("label", p.label ?: JSONObject.NULL).put("package", p.pkg)
                    .put("activity", p.activity ?: JSONObject.NULL).put("action", p.action ?: JSONObject.NULL)
                    .put("category", p.category ?: JSONObject.NULL).put("data", p.data ?: JSONObject.NULL)
                    .put("extras", JSONObject(p.extras as Map<String, Any?>)).put("boolExtras", JSONObject(p.boolExtras as Map<String, Any?>))
                    .put("intExtras", JSONObject(p.intExtras as Map<String, Any?>))
                    .put("intent", state.launcher.intentFor(p).toString()))
            } catch (e: LaunchError) {
                ok(JSONObject().put("ok", false).put("error", e.message))
            }
        }
        // -- Scraper
        "/api/scrape" -> ok(scrapeInfo())
        "/api/menu" -> ok(dev.imadedis.launcher.MenuLayout.describe(dev.imadedis.launcher.MenuLayout.load(data), dev.imadedis.launcher.MenuTree.ANDROID))
        "/api/sync" -> ok(JSONObject().put("mode", state.sync.mode()).put("folder", state.sync.folder()?.path ?: JSONObject.NULL)
            .put("device", state.sync.deviceId).put("name", state.sync.deviceName).put("lastAt", state.sync.lastAt)
            .put("last", state.sync.last?.let { syncJson(it) } ?: JSONObject.NULL))
        "/api/scrape/status" -> ok(statusJson(scraper.status))
        // -- Shelf Life (stage 4)
        "/api/shelf" -> ok(shelfJson(q["system"].orEmpty()))
        "/api/shelf/cart" -> {
            val g = findGame(q["system"], q["id"])
            Response(200, png(shelfCart(g, q["back"] == "1")), "image/png")
        }
        "/api/wallpaper-slot" -> notYet()
        // -- console pictures (System pictures: Consoles)
        "/api/consoles" -> ok(JSONObject()
            .put("mode", if (data.settings().let { s -> if (s.has("systemArt")) s.optString("systemArt") else if (state.esde.setting("ThemeVariant") == "consoles") "consoles" else "carts" } == "consoles") "consoles" else "carts")
            .put("systems", JSONArray(library.systems().filter { it.gameCount > 0 }.map { s ->
                val t = s.def.theme ?: s.def.name
                JSONObject().put("system", s.def.name).put("fullName", s.def.fullName).put("theme", t)
                    .put("source", state.consoles.source(t).label).put("custom", state.consoles.source(t) == ConsolePictures.Source.USER)
            })))
        "/console" -> {
            val s = library.systemDefs()[q["system"]] ?: throw HttpError(404, tr("err.no_such_system"))
            Response(200, state.consoles.bytes(s.theme ?: s.name), "image/png")
        }
        else -> throw HttpError(404, tr("err.not_found"))
    }

    private fun post(path: String, q: Map<String, String>, body: ByteArray): Response {
        when (path) {
            "/api/art" -> art.saveLabelAndCart(q["system"], q["stem"], body, q["fit"], num(q, "fx"), num(q, "fy"))
            "/api/refit" -> art.refit(q["system"], q["stem"], q["fit"], num(q, "fx"), num(q, "fy"))
            "/api/rebuild" -> return ok(art.rebuild(q["system"], q["force"] == "1"))
            "/api/defaults" -> { art.checkAccess(); art.saveDefault(q["system"], q["fit"], num(q, "fx"), num(q, "fy")) }
            "/api/wallpaper" -> { art.checkAccess(); return ok(JSONObject().put("ok", true).put("name", walls.add(q["label"], body))) }
            "/api/loading" -> { art.checkAccess(); LoadingScreen.setMode(data, q["mode"]?.takeIf { it in LoadingScreen.MODES } ?: throw HttpError(400, tr("err.pick_a_loading_screen"))) }
            "/api/loading-picture" -> { art.checkAccess(); LoadingScreen.savePicture(data, loadingPicture(body)) }
            "/api/bezel" -> { art.checkAccess(); return ok(JSONObject().put("ok", true)
                .put("name", state.bezels.add(q["label"], q["mouth"]?.toFloatOrNull() ?: Bezels.DEFAULT_MOUTH, body))) }
            "/api/bezel-active" -> { art.checkAccess(); state.bezels.setActive(q["name"], q["system"]) }
            "/api/bezel-mouth" -> { art.checkAccess(); state.bezels.setMouth(q["name"].orEmpty(), q["mouth"]?.toFloatOrNull() ?: Bezels.DEFAULT_MOUTH) }
            "/api/wallpaper-active" -> {
                art.checkAccess()
                val sys = q["system"]?.ifEmpty { null }
                if (sys != null && !art.validSystem(sys)) throw HttpError(400, tr("err.bad_system"))
                walls.setActive(q["name"], sys)
            }
            "/api/library/reload" -> library.reload()
            "/api/game/details" -> { art.checkAccess(); saveDetails(gameFor(q), bodyJson(body)) }
            "/api/game/media" -> { art.checkAccess(); putGameMedia(gameFor(q), q["kind"], body) }
            "/api/scrape/start" -> {
                art.checkAccess()
                val opts = ScrapeOptions.fromJson(bodyJson(body))
                data.updateSettings { it.put("scraper", opts.toJson()) }
                scraper.start(opts)?.let { throw HttpError(409, it) }
            }
            "/api/menu" -> return ok(dev.imadedis.launcher.MenuLayout.describe(dev.imadedis.launcher.MenuLayout.save(data, bodyJson(body)), dev.imadedis.launcher.MenuTree.ANDROID))
            "/api/menu/reset" -> return ok(dev.imadedis.launcher.MenuLayout.describe(dev.imadedis.launcher.MenuLayout.save(data, null), dev.imadedis.launcher.MenuTree.ANDROID))
            "/api/scrape/options" -> data.updateSettings { it.put("scraper", ScrapeOptions.fromJson(bodyJson(body)).toJson()) }
            "/api/scrape/cancel" -> scraper.cancel()
            "/api/scrape/forget" -> return ok(JSONObject().put("forgot", scraper.forgetMisses()))
            "/api/sync/now" -> return ok(syncJson(state.sync.syncNow()))
            "/api/scrape/account" -> {
                val o = bodyJson(body)
                Prefs.setSsAccount(ctx, o.optString("user"), if (o.has("password")) o.optString("password") else null)
            }
            "/api/scrape/test" -> return ok(testAccount())
            "/api/shelf/clean" -> {
                art.checkAccess()
                val g = findGame(q["system"], q["id"])
                state.shelf.update { it.clean(g.system, g.id, ShelfStore.nowSecs(), it.kept(g).seconds); true }
            }
            "/api/shelf/reset" -> {
                art.checkAccess()
                state.resetUnplayed(findGame(q["system"], q["id"]))
            }
            "/api/shelf/clean-all" -> {
                art.checkAccess()
                val all = library.systems().flatMap { s -> library.games(s.def.name).orEmpty() }
                val now = ShelfStore.nowSecs()
                state.shelf.update { log ->
                    log.cleanAll(all.map { Triple(it.system, it.id, log.kept(it)) }, now)
                    library.systems().forEach { s -> log.cleanConsole(s.def.name, now) } // and the consoles
                    true
                }
                return ok(JSONObject().put("ok", true).put("cleaned", all.size))
            }
            "/api/shelf/rewrap" -> { art.checkAccess(); state.shelf.update { it.rewrapUnplayed(); true } }
            "/api/shelf/switch" -> {
                art.checkAccess()
                val name = q["name"].orEmpty()
                if (name !in setOf("shelfWrap", "shelfDust", "shelfWear", "sounds")) throw HttpError(400, tr("err.no_such_switch"))
                state.shelf.setSwitch(name, q["on"] == "1")
            }
            "/api/console" -> {
                art.checkAccess()
                val s = library.systemDefs()[q["system"]] ?: throw HttpError(404, tr("err.no_such_system"))
                state.consoles.add(s.theme ?: s.name, body)
            }
            "/api/wallpaper-slot", "/api/restart-esde" -> return notYet()
            else -> throw HttpError(404, tr("err.not_found"))
        }
        return ok(JSONObject().put("ok", true))
    }

    private fun delete(path: String, q: Map<String, String>): Response {
        when (path) {
            "/api/art" -> art.deleteArt(q["system"], q["stem"])
            "/api/game/media" -> { art.checkAccess(); deleteGameMedia(gameFor(q), q["kind"]) }
            "/api/wallpaper" -> { art.checkAccess(); walls.remove(q["name"]) }
            "/api/loading-picture" -> { art.checkAccess(); LoadingScreen.removePicture(data) }
            "/api/bezel" -> { art.checkAccess(); state.bezels.remove(q["name"]) }
            "/api/console" -> {
                art.checkAccess()
                val s = library.systemDefs()[q["system"]] ?: throw HttpError(404, tr("err.no_such_system"))
                state.consoles.remove(s.theme ?: s.name)
            }
            else -> throw HttpError(404, tr("err.not_found"))
        }
        return ok(JSONObject().put("ok", true))
    }

    // ------------------------------------------------------------------ scraper
    // ------------------------------------------------------------------ game details (editable)
    /** The game a Games-tab row (system + ROM file stem) is about. */
    private fun gameFor(q: Map<String, String>): Game {
        val sys = q["system"] ?: throw HttpError(400, tr("err.bad_system"))
        val stem = q["stem"] ?: throw HttpError(400, tr("err.no_such_game"))
        return library.games(sys, includeHidden = true)?.firstOrNull { File(it.id).nameWithoutExtension == stem }
            ?: throw HttpError(404, tr("err.no_such_game"))
    }

    /** What the info screen shows, in form-friendly units: date as yyyy-mm-dd, rating out of 5. */
    private fun gameDetails(g: Game): JSONObject {
        val m = g.meta
        val own = library.ownFields(g.system)[g.id].orEmpty()
        val date = m["releasedate"]?.let { Regex("^(\\d{4})(\\d{2})(\\d{2})").find(it)?.destructured?.let { (y, mo, d) -> "$y-$mo-$d" } }
        return JSONObject().put("name", g.name).put("desc", m["desc"].orEmpty()).put("releasedate", date.orEmpty())
            .put("developer", m["developer"].orEmpty()).put("publisher", m["publisher"].orEmpty())
            .put("genre", m["genre"].orEmpty()).put("players", m["players"].orEmpty())
            .put("rating", m["rating"]?.toDoubleOrNull()?.let { Math.round(it * 10) / 2.0 } ?: JSONObject.NULL)
            .put("edited", dev.imadedis.json.JSONArray(own.keys.filter { !it.startsWith("@") && it in DETAIL_FIELDS }))
            .put("cover", g.media["covers"]?.isFile == true).put("manual", g.media["manuals"]?.isFile == true)
            .put("ownCover", ownMedia(g, "covers") != null).put("ownManual", ownMedia(g, "manuals") != null)
    }

    private val DETAIL_FIELDS = setOf("name", "desc", "releasedate", "developer", "publisher", "genre", "players", "rating")

    /**
     * Saves edited details for ROM hacks, fan games and anything the scraper got wrong. They go
     * where IMadeDis keeps its changes (its own records, or ES-DE's gamelist when the user chose
     * that), so ES-DE's own values stay underneath and an emptied field falls back to them.
     */
    private fun saveDetails(g: Game, o: JSONObject) {
        val fields = LinkedHashMap<String, String?>()
        fun text(k: String, max: Int) = o.optString(k, "").trim().take(max)
        for (k in listOf("name", "developer", "publisher", "genre", "players")) if (o.has(k)) fields[k] = text(k, 200)
        if (o.has("desc")) fields["desc"] = text("desc", 8000)
        if (o.has("releasedate")) fields["releasedate"] = text("releasedate", 10).let { d ->
            Regex("^(\\d{4})(?:-(\\d{1,2}))?(?:-(\\d{1,2}))?$").find(d)?.destructured?.let { (y, mo, da) ->
                "%s%02d%02dT000000".format(y, mo.toIntOrNull() ?: 1, da.toIntOrNull() ?: 1)
            } ?: if (d.isEmpty()) "" else throw HttpError(400, tr("err.bad_date"))
        }
        if (o.has("rating")) fields["rating"] = o.optString("rating", "").trim().let { r ->
            if (r.isEmpty()) "" else r.toDoubleOrNull()?.coerceIn(0.0, 5.0)?.let { "%.2f".format(java.util.Locale.ROOT, it / 5) } ?: throw HttpError(400, tr("err.bad_rating"))
        }
        // an emptied field means "nothing of mine": back to what ES-DE or the scraper has
        val set = fields.filterValues { !it.isNullOrEmpty() }
        if (set.isNotEmpty()) library.setGameFields(g, set, File(data.root, "backups/gamelists"))
        val emptied = fields.filterValues { it.isNullOrEmpty() }.keys
        if (emptied.isNotEmpty()) library.dropOwnFields(g, emptied, File(data.root, "backups/gamelists"))
    }

    private fun ownMedia(g: Game, kind: String): File? {
        val dir = library.ownMediaDir?.let { File(it, "${g.system}/$kind") } ?: return null
        val stem = File(g.id).nameWithoutExtension
        return dir.listFiles()?.firstOrNull { it.isFile && it.nameWithoutExtension == stem }
    }

    /** Box art (any picture, kept as PNG of at most 1000 px) or a PDF manual, into IMadeDis's media folder. */
    private fun putGameMedia(g: Game, kind: String?, body: ByteArray) {
        if (kind != "covers" && kind != "manuals") throw HttpError(400, tr("err.not_found"))
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val dir = File(library.ownMediaDir ?: throw HttpError(503, tr("err.not_found")), "${g.system}/$kind").apply { mkdirs() }
        val stem = File(g.id).nameWithoutExtension
        // check the upload first: a bad file must not cost the one already there
        val picture = if (kind == "manuals") {
            if (body.size < 5 || String(body, 0, 5, Charsets.ISO_8859_1) != "%PDF-") throw HttpError(400, tr("err.not_a_pdf"))
            null
        } else {
            val b = android.graphics.BitmapFactory.decodeByteArray(body, 0, body.size) ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
            val k = minOf(1.0, 1000.0 / maxOf(b.width, b.height))
            if (k < 1) android.graphics.Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) else b
        }
        dir.listFiles()?.filter { it.nameWithoutExtension == stem }?.forEach { it.delete() }
        if (picture == null) File(dir, "$stem.pdf").writeBytes(body)
        else File(dir, "$stem.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        state.sync.markUpload(g.system, stem, kind, true)
        library.reload()
    }

    private fun deleteGameMedia(g: Game, kind: String?) {
        if (kind != "covers" && kind != "manuals") throw HttpError(400, tr("err.not_found"))
        ownMedia(g, kind)?.delete() ?: throw HttpError(404, tr("err.not_found"))
        state.sync.markUpload(g.system, File(g.id).nameWithoutExtension, kind, false)
        library.reload()
    }

    private fun bodyJson(body: ByteArray): JSONObject =
        try { JSONObject(String(body, Charsets.UTF_8).ifBlank { "{}" }) } catch (_: Exception) { throw HttpError(400, tr("err.expected_json")) }

    private fun scrapeInfo(): JSONObject {
        val opts = ScrapeOptions.fromJson(data.settings().optJSONObject("scraper"))
        return JSONObject()
            .put("options", opts.toJson())
            .put("account", JSONObject().put("user", Prefs.ssUser(ctx) ?: JSONObject.NULL).put("hasPassword", Prefs.ssPassword(ctx) != null))
            .put("devCredentials", dev.imadedis.BuildConfig.SS_DEVID_X.isNotEmpty())
            .put("media", JSONArray(MediaKind.values().map {
                JSONObject().put("id", it.folder).put("label", it.label).put("libretro", it.libretro != null)
            }))
            .put("regions", JSONArray(Regions.choices.map { JSONObject().put("id", it).put("label", Regions.labels[it]) }))
            .put("languages", JSONArray(Regions.languages))
            .put("systems", JSONArray(library.systems().filter { it.gameCount > 0 && it.def.name != "androidapps" }.map { s ->
                val plats = s.def.platform.orEmpty().split(',').map { it.trim() }.ifEmpty { listOf(s.def.name) }
                JSONObject().put("name", s.def.name).put("fullName", s.def.fullName).put("games", s.gameCount)
                    .put("libretro", plats.any { ScrapeTables.libretro.containsKey(it) })
                    .put("screenscraper", plats.any { ScrapeTables.screenScraper.containsKey(it) })
            }))
            .put("status", statusJson(scraper.status))
    }

    private fun syncJson(r: dev.imadedis.launcher.Sync.Report) = JSONObject().put("ok", r.ok).put("message", r.message)
        .put("sent", r.sent).put("received", r.received).put("devices", r.devices).put("waiting", r.waiting)

    private fun statusJson(st: Scraper.Status) = JSONObject().put("running", st.running).put("source", st.source)
        .put("system", st.system).put("game", st.game).put("systemsDone", st.systemsDone).put("systemsTotal", st.systemsTotal)
        .put("gamesDone", st.gamesDone).put("gamesTotal", st.gamesTotal).put("files", st.files).put("details", st.details)
        .put("notFound", st.notFound).put("skipped", st.skipped).put("failed", st.failed).put("remembered", st.remembered)
        .put("stopReason", st.stopReason ?: JSONObject.NULL).put("log", JSONArray(st.log.takeLast(60)))
        .put("quota", st.quota?.let { JSONObject().put("today", it.requestsToday).put("perDay", it.maxPerDay).put("perMin", it.maxPerMin) } ?: JSONObject.NULL)

    /** Check the developer + user login with ScreenScraper and report the account's limits. */
    private fun testAccount(): JSONObject {
        val u = Prefs.ssUser(ctx); val p = Prefs.ssPassword(ctx)
        fun e(x: String) = URLEncoder.encode(x, "UTF-8")
        val url = StringBuilder("https://api.screenscraper.fr/api2/ssuserInfos.php?devid=").append(e(dev.imadedis.scrape.Obscured.reveal("devid", dev.imadedis.BuildConfig.SS_DEVID_X)))
            .append("&devpassword=").append(e(dev.imadedis.scrape.Obscured.reveal("devpassword", dev.imadedis.BuildConfig.SS_DEVPASSWORD_X))).append("&softname=").append(e(dev.imadedis.scrape.ssSoftName(dev.imadedis.BuildConfig.SS_SOFTNAME, dev.imadedis.BuildConfig.VERSION_NAME)))
            .append("&output=json")
        if (u != null && p != null) url.append("&ssid=").append(e(u)).append("&sspassword=").append(e(p))
        else {
            // no user account: ssuserInfos needs one, so check the developer login with the server-info call
            val infra = url.toString().replace("/ssuserInfos.php?", "/ssinfraInfos.php?")
            val r = try { RealHttp().get(infra) } catch (ex: Exception) { throw HttpError(502, tr("err.ss_unreachable", "reason" to ex.message)) }
            return if (r.code == 200 && r.text.trimStart().startsWith("{"))
                JSONObject().put("ok", true).put("devOnly", true)
                    .put("message", tr("err.the_developer_login_works_without_your"))
            else JSONObject().put("ok", false).put("error", tr("err.ss_answered", "code" to r.code, "text" to r.text.trim().take(120)))
        }
        val r = try { RealHttp().get(url.toString()) } catch (ex: Exception) { throw HttpError(502, tr("err.ss_unreachable", "reason" to ex.message)) }
        if (r.code != 200) return JSONObject().put("ok", false).put("error", tr("err.ss_answered", "code" to r.code, "text" to r.text.take(120)))
        val q = try { ScreenScraperParse.quota(JSONObject(r.text)) } catch (_: Exception) { null }
            ?: return JSONObject().put("ok", false).put("error", r.text.take(120))
        return JSONObject().put("ok", true).put("user", u ?: JSONObject.NULL).put("perDay", q.maxPerDay).put("today", q.requestsToday)
            .put("perMin", q.maxPerMin).put("threads", q.maxThreads)
    }

    private fun findGame(system: String?, id: String?): Game =
        library.games(system.orEmpty(), includeHidden = true)?.firstOrNull { it.id == id } ?: throw HttpError(404, tr("err.no_such_game"))

    private fun shelfJson(system: String): JSONObject {
        val sw = state.shelf.switches()
        val out = JSONObject()
            .put("switches", JSONObject().put("shelfWrap", sw.wrap).put("shelfDust", sw.dust).put("shelfWear", sw.wear)
                .put("sounds", data.settings().optBoolean("sounds", true)))
            .put("anyOpened", state.shelf.read { it.anyOpened() })
            .put("systems", JSONArray(library.systems().filter { it.gameCount > 0 }.map {
                JSONObject().put("name", it.def.name).put("fullName", it.def.fullName)
            }))
        if (system.isEmpty()) return out
        val games = library.games(system) ?: throw HttpError(404, tr("err.no_such_system"))
        val now = ShelfStore.nowSecs()
        out.put("games", JSONArray(state.shelf.read { log ->
            games.map { g ->
                val k = log.kept(g)
                val look = log.look(g, now, sw.wrap, sw.dust, sw.wear)
                val idle = listOfNotNull(k.last, k.record?.cleaned, k.record?.seen).maxOrNull()
                JSONObject().put("id", g.id).put("name", g.name)
                    .put("wrap", look.wrap).put("dust", look.dust).put("wear", look.wear)
                    .put("seconds", k.seconds).put("playTime", if (k.seconds > 0) ShelfLife.playTimeText(k.seconds) else JSONObject.NULL)
                    .put("lastPlayed", k.last ?: JSONObject.NULL)
                    .put("idleDays", idle?.let { (now - it) / 86_400 } ?: JSONObject.NULL)
                    .put("hasBack", dev.imadedis.art.Shells.shellFor(g.system).first != "generic")
                    .put("key", look.key)
                    .put("played", k.esdePlayed || k.record?.unwrapped() == true)
            }
        }))
        return out
    }

    private fun shelfCart(g: Game, back: Boolean): Bitmap {
        val stem = File(g.id).nameWithoutExtension
        val seed = ShelfLife.seedOf(stem)
        val secs = state.shelf.read { it.kept(g).seconds }
        if (back) {
            return carts.board(g.system, ShelfLook.cleanLabel(g.name), if (secs > 0) ShelfLife.stickerTimeText(secs) else null, seed)
                ?: throw HttpError(404, tr("err.no_board_for_this_kind_of"))
        }
        val base = g.media["physicalmedia"]?.let { carts.file(it) } ?: carts.nameCart(g.system, g.name)
        return carts.kept(base, g.system, state.shelf.look(g), seed, Money.of(stem))
    }

    /** The bezel as the launcher draws it on a 1920 x 1080 screen; `line` marks the slot line in red. */
    private fun bezelPreview(b: Bezels.Bezel, line: Boolean, w: Int = 1920, h: Int = 135): Bitmap {
        val sb = dev.imadedis.launcher.ui.BezelArt.make(ctx.assets, state.bezels, b, w, h) ?: throw HttpError(404, tr("err.that_slot_has_no_picture"))
        val out = dev.imadedis.launcher.ui.BezelArt.preview(sb, w, h)
        if (line) android.graphics.Canvas(out).drawRect(0f, h * b.mouth - 1.5f, w.toFloat(), h * b.mouth + 1.5f,
            android.graphics.Paint().apply { color = android.graphics.Color.rgb(255, 60, 60) })
        return out
    }

    /** A loading screen upload: decoded and saved again as a fresh PNG (alpha kept), at most 1920 px on the long side. */
    private fun loadingPicture(body: ByteArray): ByteArray {
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(body, 0, body.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        if (o.outWidth.toLong() * o.outHeight > 60_000_000L) throw HttpError(400, tr("err.that_picture_is_too_large"))
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1920) sample *= 2
        var b = android.graphics.BitmapFactory.decodeByteArray(body, 0, body.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        val k = 1920f / maxOf(b.width, b.height)
        if (k < 1f) b = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
        return png(b)
    }

    private fun png(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun gameJson(g: Game) = JSONObject().apply {
        put("id", g.id)
        put("name", g.name)
        if (g.sortName != g.name) put("sortName", g.sortName)
        put("folder", g.folder ?: JSONObject.NULL)
        put("file", g.file.path)
        if (g.discs.size > 1) put("discs", JSONArray(g.discs))
        put("favorite", g.favorite)
        if (g.hidden) put("hidden", true)
        put("playCount", g.playCount)
        put("playTime", g.playTime)
        put("lastPlayed", g.lastPlayed ?: JSONObject.NULL)
        put("meta", JSONObject(g.meta))
        put("media", JSONObject().apply {
            for (type in g.media.keys) put(type, "/api/library/media?system=${enc(g.system)}&type=${enc(type)}&id=${enc(g.id)}")
        })
        g.androidPackage?.let { put("androidPackage", it) }
    }

    /** Same rule as slot_web.py: refuse cross-site writes (Origin host must match Host). */
    private fun checkOrigin(req: Request) {
        val origin = req.headers["origin"] ?: return
        val originHost = try { URI(origin).rawAuthority } catch (_: Exception) { null }
        if (originHost != req.headers["host"]) throw HttpError(403, tr("err.cross_site_request_refused"))
    }

    private fun info() = JSONObject().apply {
        put("app", "IMadeDis companion")
        put("version", dev.imadedis.BuildConfig.VERSION_NAME)
        put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        put("android", Build.VERSION.RELEASE)
        put("sdk", Build.VERSION.SDK_INT)
        put("uptimeSeconds", (SystemClock.elapsedRealtime() - startedAt) / 1000)
        put("media", art.media.path)
        put("roms", art.roms?.path ?: JSONObject.NULL)
        put("data", data.root.path)
        put("fileAccess", Environment.isExternalStorageManager())
        put("addresses", JSONArray().apply {
            Net.addresses().forEach { put(JSONObject().put("kind", it.kind).put("ip", it.ip)) }
        })
    }

    private fun num(q: Map<String, String>, key: String): Double {
        val v = q[key]?.toDoubleOrNull() ?: return 0.5
        return if (v.isNaN()) 0.5 else v.coerceIn(0.0, 1.0)
    }

    private fun contentType(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"; "gif" -> "image/gif"
        "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "avi" -> "video/x-msvideo"
        "pdf" -> "application/pdf"; else -> "application/octet-stream"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun ok(o: Any) = HttpServer.json(200, o.toString())
    private fun notYet(): Nothing = throw HttpError(501, tr("err.not_ported_to_the_imadedis_companion"))
    private fun asset(name: String, type: String) =
        Response(200, ctx.assets.open(name).use { it.readBytes() }, type)
}
