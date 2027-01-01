package dev.imadedis.baseos

import dev.imadedis.launcher.LoadingScreen
import dev.imadedis.art.ShellArt
import dev.imadedis.baseos.WebServer.HttpError
import dev.imadedis.baseos.WebServer.Request
import dev.imadedis.baseos.WebServer.Response
import dev.imadedis.i18n.Tr
import dev.imadedis.i18n.tr
import dev.imadedis.image.Image
import dev.imadedis.image.Png
import dev.imadedis.image.Scale
import dev.imadedis.image.jpegEncode
import dev.imadedis.io.File
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.library.Game
import dev.imadedis.library.Library
import dev.imadedis.library.ShelfLife
import dev.imadedis.scrape.MediaKind
import dev.imadedis.scrape.Regions
import dev.imadedis.scrape.ScrapeOptions
import dev.imadedis.scrape.ScrapeTables
import dev.imadedis.scrape.Scraper
import dev.imadedis.scrape.ScreenScraperParse
import dev.imadedis.scrape.Url
import platform.posix.chmod

/**
 * IMadeDis Web's routes on BaseOS: the same page (assets/web/index.html) and the same answers as
 * Android's companion/Routes for the Games list and details editor, Shelf Life, Wallpapers and
 * Consoles, slots, Cart Studio (labels, box art, manuals) and the scraper. Anything else answers 501
 * with a plain message, so the page says so instead of failing.
 */
class WebRoutes(private val app: WebApp) {
    private val library get() = app.library
    private val data get() = app.data
    private val shelf get() = app.shelfStore
    private val studio get() = app.studio

    fun handle(r: Request): Response {
        if (r.method != "GET") checkOrigin(r)
        return when (r.method) {
            "GET" -> get(r.path, r.query)
            "POST" -> { post(r.path, r.query, r.body)?.let { return it }; app.changed(); ok(JSONObject().put("ok", true)) }
            "DELETE" -> { delete(r.path, r.query); app.changed(); ok(JSONObject().put("ok", true)) }
            else -> throw HttpError(404, tr("err.not_found"))
        }
    }

    private fun get(path: String, q: Map<String, String>): Response = when (path) {
        "/" -> Response(200, File(app.assetDir, "web/index.html").readBytes(), "text/html; charset=utf-8")
        "/i18n.js" -> {
            fun read(code: String) = File(app.assetDir, "i18n/$code.json").takeIf { it.isFile }?.readText() ?: "{}"
            Response(200, "window.LANG=${JSONObject.quote(Tr.lang)};window.L=${read(Tr.lang)};window.LE=${read("en")};".encodeToByteArray(), "application/javascript; charset=utf-8")
        }
        "/api/info" -> ok(JSONObject().put("app", "IMadeDis for BaseOS").put("version", app.version).put("device", "BaseOS")
            .put("media", File(data.root, "media").path).put("roms", library.esde.romsDir?.path ?: JSONObject.NULL).put("data", data.root.path).put("fileAccess", true)
            .put("addresses", JSONArray().apply { Wifi.status().ip?.let { put(JSONObject().put("kind", "Wi-Fi").put("ip", it)) } }))
        "/api/library/systems" -> ok(JSONArray(library.systems().filter { q["all"] == "1" || it.gameCount > 0 }.map { s ->
            JSONObject().put("name", s.def.name).put("fullName", s.def.fullName).put("games", s.gameCount).put("source", s.def.source)
        }))
        // -- Games tab
        "/api/systems" -> ok(JSONArray(library.systems().filter { it.gameCount > 0 }.map { s ->
            JSONObject().put("id", s.def.name).put("name", ShellArt.NAMES[s.def.name] ?: s.def.fullName.uppercase()).put("kind", ShellArt.shellFor(s.def.name).first)
        }))
        "/api/games" -> ok(JSONArray(games(q["system"]).map { g ->
            JSONObject().put("stem", stem(g)).put("label", studio.hasLabel(g.system, stem(g))).put("cart", g.media["physicalmedia"] != null || g.media[Library.LABELS] != null)
        }))
        "/api/defaults" -> studio.settingsFor(q["system"]).let { f -> ok(JSONObject().put("fit", f.mode).put("fx", f.fx).put("fy", f.fy)) }
        "/api/cart" -> Response(200, Png.encode(app.cartImage(gameFor(q), plain = true) ?: throw HttpError(404, tr("err.no_cart_image"))), "image/png")
        "/api/game/details" -> ok(details(gameFor(q)))
        // -- Cart Studio preview: the blank shell, where its label goes, and a stored label to refit
        "/api/shell" -> Response(200, studio.shellPng(q["system"], q["stem"]), "image/png")
        "/api/shell-info" -> ok(studio.shellInfo(q["system"]))
        "/api/label" -> Response(200, studio.labelBytes(q["system"], q["stem"]), "image/png")
        // -- Shelf Life tab
        "/api/shelf" -> ok(shelfJson(q["system"].orEmpty()))
        "/api/shelf/cart" -> {
            val g = findGame(q["system"], q["id"])
            val img = if (q["back"] == "1") app.boardImage(g) ?: throw HttpError(404, tr("err.no_board_for_this_kind_of")) else app.cartImage(g, plain = false)
            Response(200, Png.encode(img ?: throw HttpError(404, tr("err.no_cart_image"))), "image/png")
        }
        // -- wallpapers and console pictures
        "/api/wallpapers" -> ok(JSONObject().put("wallpapers", JSONArray(app.wallpapers.list().map { JSONObject().put("name", it.first).put("label", it.second).put("builtin", it.first == Wallpapers.DEFAULT) }))
            .put("active", app.wallpapers.active(null)).put("systems", data.settings().optJSONObject("systemWallpapers") ?: JSONObject()))
        "/wallpaper" -> {
            val name = q["name"].let { if (it.isNullOrEmpty() || it == "active") app.wallpapers.active(q["system"]) else it }
            Response(200, app.wallpapers.bytes(name) ?: throw HttpError(404, tr("err.not_found")), "image/jpeg")
        }
        // -- loading screen: IMadeDis / YouMadeDis / the user's picture
        "/api/loading" -> ok(LoadingScreen.info(data))
        "/api/bug-report" -> Response(200, app.bugReport().encodeToByteArray(), "text/plain; charset=utf-8",
            mapOf("Content-Disposition" to "attachment; filename=\"${dev.imadedis.launcher.BugReport.fileName()}\"", "Cache-Control" to "no-store"))
        "/loading-picture" -> LoadingScreen.pictureFile(data).takeIf { it.isFile }?.let { Response(200, it.readBytes(), "image/png") }
            ?: throw HttpError(404, tr("err.not_found"))
        "/api/consoles" -> ok(JSONObject().put("mode", if (app.consolesMode()) "consoles" else "carts").put("systems", JSONArray(library.systems().filter { it.gameCount > 0 }.map { s ->
            val t = s.def.theme ?: s.def.name
            JSONObject().put("system", s.def.name).put("fullName", s.def.fullName).put("theme", t)
                .put("source", tr("console.source." + app.consoles.source(t))).put("custom", app.consoles.custom(t) != null)
        })))
        "/console" -> {
            val s = library.systemDefs()[q["system"]] ?: throw HttpError(404, tr("err.no_such_system"))
            val f = app.consoles.picture(s.theme ?: s.name)
            if (f != null) Response(200, f.readBytes(), "image/png")
            else Response(200, Png.encode(app.cartImage(null, plain = true, system = s.name) ?: throw HttpError(404, tr("err.not_found"))), "image/png")
        }
        // -- scraper
        "/api/scrape" -> ok(scrapeInfo())
        "/api/menu" -> ok(dev.imadedis.launcher.MenuLayout.describe(dev.imadedis.launcher.MenuLayout.load(data), menuBuild))
        "/api/scrape/status" -> ok(statusJson(app.scraper.status))
        // -- slots along the bottom
        // -- boot logo (BaseOS only: the page shows the section when this answers)
        "/api/bootlogo" -> ok(JSONObject().put("installed", app.bootLogos.installed() ?: JSONObject.NULL)
            .put("choices", JSONArray(app.bootLogos.choices().map { JSONObject().put("id", it.id).put("label", it.label) })))
        "/bootlogo" -> {
            val bmp = app.bootLogos.bytes(q["name"].orEmpty()) ?: throw HttpError(404, tr("err.not_found"))
            val img = dev.imadedis.image.Bmp.decode(bmp) ?: throw HttpError(500, "BMP")
            Response(200, Png.encode(Scale.to(img, img.w / 2, img.h / 2)), "image/png")
        }
        "/api/bezels" -> ok(JSONObject()
            .put("bezels", JSONArray(app.slotStore.list().map { JSONObject().put("name", it.name).put("label", it.label).put("builtin", it.builtin).put("mouth", it.mouth.toDouble()) }))
            .put("global", app.slotStore.global()).put("top", app.slotStore.top()).put("systems", app.slotStore.systemOverrides()))
        "/bezel" -> {
            val b = app.slotStore.list().firstOrNull { it.name == q["name"] } ?: throw HttpError(404, tr("err.no_slot_called_that"))
            val mouth = q["mouth"]?.toFloatOrNull()?.let { Slots.clampMouth(it) } ?: b.mouth
            val w = q["w"]?.toIntOrNull()?.coerceIn(64, 4096) ?: 1920; val h = q["h"]?.toIntOrNull()?.coerceIn(8, 512) ?: 135
            Response(200, Png.encode(app.slotStore.preview(b.copy(mouth = mouth), w, h, q["line"] == "1")), "image/png")
        }
        else -> throw HttpError(404, tr("err.not_found"))
    }

    /** Null = a plain OK. */
    private fun post(path: String, q: Map<String, String>, body: ByteArray): Response? {
        when (path) {
            "/api/game/details" -> saveDetails(gameFor(q), try { JSONObject(body.decodeToString()) } catch (_: Exception) { throw HttpError(400, tr("err.not_found")) })
            "/api/shelf/clean" -> { val g = findGame(q["system"], q["id"]); shelf.update { it.clean(g.system, g.id, ShelfStore.nowSecs(), it.kept(g).seconds); true } }
            "/api/shelf/reset" -> { val g = findGame(q["system"], q["id"]); library.resetPlayed(g, File(data.root, "backups/gamelists")); shelf.update { it.resetUnplayed(g.system, g.id, ShelfStore.nowSecs()); true } }
            "/api/shelf/clean-all" -> {
                val all = library.systems().flatMap { s -> library.games(s.def.name).orEmpty() }
                val now = ShelfStore.nowSecs()
                shelf.update { log -> log.cleanAll(all.map { Triple(it.system, it.id, log.kept(it)) }, now); library.systems().forEach { s -> log.cleanConsole(s.def.name, now) }; true }
            }
            "/api/shelf/rewrap" -> shelf.update { it.rewrapUnplayed(); true }
            "/api/shelf/switch" -> {
                val name = q["name"].orEmpty()
                if (name !in setOf("shelfWrap", "shelfDust", "shelfWear", "sounds")) throw HttpError(400, tr("err.no_such_switch"))
                shelf.setSwitch(name, q["on"] == "1")
            }
            "/api/wallpaper" -> return ok(JSONObject().put("ok", true).put("name", app.wallpapers.add(q["label"], body)))
            "/api/bezel" -> return ok(JSONObject().put("ok", true).put("name", app.slotStore.add(q["label"], q["mouth"]?.toFloatOrNull() ?: Slots.DEFAULT_MOUTH, body)))
                .also { app.changed() }
            "/api/bezel-active" -> app.slotStore.setActive(q["name"], q["system"])
            "/api/bootlogo" -> { app.bootLogos.upload(body); if (q["install"] == "1" && !app.bootLogos.install(BootLogos.CUSTOM)) throw HttpError(500, tr("ui.boot_logo_failed")) }
            "/api/bootlogo-active" -> if (!app.bootLogos.install(q["name"].orEmpty())) throw HttpError(500, tr("ui.boot_logo_failed"))
            "/api/bezel-mouth" -> app.slotStore.setMouth(q["name"].orEmpty(), q["mouth"]?.toFloatOrNull() ?: Slots.DEFAULT_MOUTH)
            "/api/wallpaper-active" -> app.wallpapers.setActive(q["name"], q["system"]?.ifEmpty { null })
            "/api/loading" -> LoadingScreen.setMode(data, q["mode"]?.takeIf { it in LoadingScreen.MODES } ?: throw HttpError(400, tr("err.pick_a_loading_screen")))
            "/api/loading-picture" -> {
                // decoded and saved again as a fresh PNG, at most 1920 px on the long side
                val img = Image.decode(body, 1920) ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
                val k = minOf(1f, 1920f / maxOf(img.w, img.h))
                LoadingScreen.savePicture(data, Png.encode(if (k < 1f) Scale.to(img, maxOf(1, (img.w * k).toInt()), maxOf(1, (img.h * k).toInt())) else img))
            }
            "/api/console" -> { val s = library.systemDefs()[q["system"]] ?: throw HttpError(404, tr("err.no_such_system")); app.consoles.add(s.theme ?: s.name, body) }
            "/api/library/reload" -> library.reload()
            // -- Cart Studio
            "/api/art" -> studio.saveLabelAndCart(q["system"], q["stem"], body, fitOf(q))
            "/api/refit" -> studio.refit(q["system"], q["stem"], fitOf(q))
            "/api/rebuild" -> { val r = studio.rebuild(q["system"], q["force"] == "1"); app.changed(); return ok(r) }
            "/api/defaults" -> studio.saveDefault(q["system"], fitOf(q))
            "/api/game/media" -> studio.putGameMedia(gameFor(q), q["kind"], body)
            // -- scraper (runs on its own thread; the shelf reloads after each system that got something)
            "/api/scrape/start" -> {
                val opts = ScrapeOptions.fromJson(bodyJson(body))
                data.updateSettings { it.put("scraper", opts.toJson()) }
                app.scraper.start(opts)?.let { throw HttpError(409, it) }
                return ok(JSONObject().put("ok", true))
            }
            "/api/menu" -> return ok(dev.imadedis.launcher.MenuLayout.describe(dev.imadedis.launcher.MenuLayout.save(data, bodyJson(body)), menuBuild))
            "/api/menu/reset" -> return ok(dev.imadedis.launcher.MenuLayout.describe(dev.imadedis.launcher.MenuLayout.save(data, null), menuBuild))
            "/api/scrape/options" -> { data.updateSettings { it.put("scraper", ScrapeOptions.fromJson(bodyJson(body)).toJson()) }; return ok(JSONObject().put("ok", true)) }
            "/api/scrape/cancel" -> { app.scraper.cancel(); return ok(JSONObject().put("ok", true)) }
            "/api/scrape/forget" -> return ok(JSONObject().put("forgot", app.scraper.forgetMisses()))
            "/api/scrape/account" -> { val o = bodyJson(body); app.ssAccount.set(o.optString("user"), if (o.has("password")) o.optString("password") else null); return ok(JSONObject().put("ok", true)) }
            "/api/scrape/test" -> return ok(testAccount())
            else -> return notYet()
        }
        return null
    }

    private fun delete(path: String, q: Map<String, String>) {
        when (path) {
            "/api/wallpaper" -> app.wallpapers.remove(q["name"])
            "/api/loading-picture" -> LoadingScreen.removePicture(data)
            "/api/bezel" -> app.slotStore.remove(q["name"])
            "/api/bootlogo" -> app.bootLogos.removeCustom()
            "/api/art" -> studio.deleteArt(q["system"], q["stem"])
            "/api/game/media" -> studio.deleteGameMedia(gameFor(q), q["kind"])
            "/api/console" -> { val s = library.systemDefs()[q["system"]] ?: throw HttpError(404, tr("err.no_such_system")); app.consoles.remove(s.theme ?: s.name) }
            else -> throw HttpError(501, NOT_YET)
        }
    }

    // ---------------------------------------------------------------- helpers (as Android's Routes)
    private fun games(system: String?): List<Game> = library.games(system.orEmpty(), includeHidden = true) ?: throw HttpError(400, tr("err.bad_system"))
    private fun stem(g: Game) = File(g.id).nameWithoutExtension
    private fun gameFor(q: Map<String, String>): Game {
        val stem = q["stem"] ?: throw HttpError(400, tr("err.no_such_game"))
        return games(q["system"]).firstOrNull { stem(it) == stem } ?: throw HttpError(404, tr("err.no_such_game"))
    }
    private fun findGame(system: String?, id: String?): Game = games(system).firstOrNull { it.id == id } ?: throw HttpError(404, tr("err.no_such_game"))

    private fun details(g: Game): JSONObject {
        val m = g.meta
        val own = library.ownFields(g.system)[g.id].orEmpty()
        val date = m["releasedate"]?.let { Regex("^(\\d{4})(\\d{2})(\\d{2})").find(it)?.destructured?.let { (y, mo, d) -> "$y-$mo-$d" } }
        return JSONObject().put("name", g.name).put("desc", m["desc"].orEmpty()).put("releasedate", date.orEmpty())
            .put("developer", m["developer"].orEmpty()).put("publisher", m["publisher"].orEmpty())
            .put("genre", m["genre"].orEmpty()).put("players", m["players"].orEmpty())
            .put("rating", m["rating"]?.toDoubleOrNull()?.let { kotlin.math.round(it * 10) / 2.0 } ?: JSONObject.NULL)
            .put("edited", JSONArray(own.keys.filter { !it.startsWith("@") && it in DETAIL_FIELDS }))
            .put("cover", g.media["covers"]?.isFile == true).put("manual", g.media["manuals"]?.isFile == true)
            .put("ownCover", studio.ownMedia(g, "covers") != null).put("ownManual", studio.ownMedia(g, "manuals") != null)
    }

    private fun saveDetails(g: Game, o: JSONObject) {
        val fields = LinkedHashMap<String, String?>()
        fun text(k: String, max: Int) = o.optString(k, "").trim().take(max)
        for (k in listOf("name", "developer", "publisher", "genre", "players")) if (o.has(k)) fields[k] = text(k, 200)
        if (o.has("desc")) fields["desc"] = text("desc", 8000)
        if (o.has("releasedate")) fields["releasedate"] = text("releasedate", 10).let { d ->
            Regex("^(\\d{4})(?:-(\\d{1,2}))?(?:-(\\d{1,2}))?$").find(d)?.destructured?.let { (y, mo, da) ->
                y + (mo.toIntOrNull() ?: 1).toString().padStart(2, '0') + (da.toIntOrNull() ?: 1).toString().padStart(2, '0') + "T000000"
            } ?: if (d.isEmpty()) "" else throw HttpError(400, tr("err.bad_date"))
        }
        if (o.has("rating")) fields["rating"] = o.optString("rating", "").trim().let { r ->
            if (r.isEmpty()) "" else r.toDoubleOrNull()?.coerceIn(0.0, 5.0)?.let { v -> ((v / 5 * 100).toLong() / 100.0).toString() } ?: throw HttpError(400, tr("err.bad_rating"))
        }
        val set = fields.filterValues { !it.isNullOrEmpty() }
        val cleared = fields.filterValues { it.isNullOrEmpty() }.keys
        if (set.isNotEmpty()) library.setGameFields(g, set, File(data.root, "backups/gamelists"))
        if (cleared.isNotEmpty()) library.dropOwnFields(g, cleared, File(data.root, "backups/gamelists"))
    }

    private fun shelfJson(system: String): JSONObject {
        val sw = shelf.switches()
        val out = JSONObject()
            .put("switches", JSONObject().put("shelfWrap", sw.wrap).put("shelfDust", sw.dust).put("shelfWear", sw.wear).put("sounds", data.settings().optBoolean("sounds", true)))
            .put("anyOpened", shelf.read { it.anyOpened() })
            .put("systems", JSONArray(library.systems().filter { it.gameCount > 0 }.map { JSONObject().put("name", it.def.name).put("fullName", it.def.fullName) }))
        if (system.isEmpty()) return out
        val games = library.games(system) ?: throw HttpError(404, tr("err.no_such_system"))
        val now = ShelfStore.nowSecs()
        out.put("games", JSONArray(shelf.read { log ->
            games.map { g ->
                val k = log.kept(g)
                val look = log.look(g, now, sw.wrap, sw.dust, sw.wear)
                val idle = listOfNotNull(k.last, k.record?.cleaned, k.record?.seen).maxOrNull()
                JSONObject().put("id", g.id).put("name", g.name).put("wrap", look.wrap).put("dust", look.dust).put("wear", look.wear)
                    .put("seconds", k.seconds).put("playTime", if (k.seconds > 0) ShelfLife.playTimeText(k.seconds) else JSONObject.NULL)
                    .put("lastPlayed", k.last ?: JSONObject.NULL).put("idleDays", idle?.let { (now - it) / 86_400 } ?: JSONObject.NULL)
                    .put("hasBack", ShellArt.shellFor(g.system).first != "generic").put("key", look.key)
                    .put("played", k.esdePlayed || k.record?.unwrapped() == true)
            }
        }))
        return out
    }

    /** Changes only from the page itself (cross-site requests can't send this IMadeDis Web's Origin). */
    private fun checkOrigin(r: Request) {
        val origin = r.headers["origin"] ?: return
        val host = r.headers["host"] ?: throw HttpError(403, "Forbidden")
        if (origin.substringAfter("://") != host) throw HttpError(403, "Forbidden")
    }

    private val menuBuild get() = if (Platform.name == "BaseOS") dev.imadedis.launcher.MenuTree.BASEOS else dev.imadedis.launcher.MenuTree.DESKTOP
    private fun bodyJson(body: ByteArray): JSONObject =
        try { JSONObject(body.decodeToString().ifBlank { "{}" }) } catch (_: Exception) { throw HttpError(400, tr("err.expected_json")) }

    // ---------------------------------------------------------------- scraper (as Android's Routes)
    private fun scrapeInfo(): JSONObject {
        val opts = ScrapeOptions.fromJson(data.settings().optJSONObject("scraper"))
        return JSONObject()
            .put("options", opts.toJson())
            .put("account", JSONObject().put("user", app.ssAccount.user ?: JSONObject.NULL).put("hasPassword", app.ssAccount.password != null))
            .put("devCredentials", BuildConfig.SS_DEVID_X.isNotEmpty())
            .put("media", JSONArray(app.scraper.offered.map { JSONObject().put("id", it.folder).put("label", it.label).put("libretro", it.libretro != null) }))
            .put("regions", JSONArray(Regions.choices.map { JSONObject().put("id", it).put("label", Regions.labels[it]) }))
            .put("languages", JSONArray(Regions.languages))
            .put("systems", JSONArray(library.systems().filter { it.gameCount > 0 && it.def.name != "androidapps" }.map { s ->
                val plats = s.def.platform.orEmpty().split(',').map { it.trim() }.ifEmpty { listOf(s.def.name) }
                JSONObject().put("name", s.def.name).put("fullName", s.def.fullName).put("games", s.gameCount)
                    .put("libretro", plats.any { ScrapeTables.libretro.containsKey(it) })
                    .put("screenscraper", plats.any { ScrapeTables.screenScraper.containsKey(it) })
            }))
            .put("status", statusJson(app.scraper.status))
    }

    private fun statusJson(st: Scraper.Status) = JSONObject().put("running", st.running).put("source", st.source)
        .put("system", st.system).put("game", st.game).put("systemsDone", st.systemsDone).put("systemsTotal", st.systemsTotal)
        .put("gamesDone", st.gamesDone).put("gamesTotal", st.gamesTotal).put("files", st.files).put("details", st.details)
        .put("notFound", st.notFound).put("skipped", st.skipped).put("failed", st.failed).put("remembered", st.remembered)
        .put("stopReason", st.stopReason ?: JSONObject.NULL).put("log", JSONArray(st.log.takeLast(60)))
        .put("quota", st.quota?.let { JSONObject().put("today", it.requestsToday).put("perDay", it.maxPerDay).put("perMin", it.maxPerMin) } ?: JSONObject.NULL)

    /** Check the developer + user login with ScreenScraper and report the account's limits. */
    private fun testAccount(): JSONObject {
        val c = app.ssCreds()
        val u = c.user; val p = c.password
        val url = StringBuilder("https://api.screenscraper.fr/api2/ssuserInfos.php?devid=").append(Url.encode(c.devId))
            .append("&devpassword=").append(Url.encode(c.devPassword)).append("&softname=").append(Url.encode(c.softName)).append("&output=json")
        if (u != null && p != null) url.append("&ssid=").append(Url.encode(u)).append("&sspassword=").append(Url.encode(p))
        else {
            // no user account: ssuserInfos needs one, so check the developer login with the server-info call
            val infra = url.toString().replace("/ssuserInfos.php?", "/ssinfraInfos.php?")
            val r = try { app.http.get(infra) } catch (ex: Exception) { throw HttpError(502, tr("err.ss_unreachable", "reason" to ex.message)) }
            return if (r.code == 200 && r.text.trimStart().startsWith("{"))
                JSONObject().put("ok", true).put("devOnly", true).put("message", tr("err.the_developer_login_works_without_your"))
            else JSONObject().put("ok", false).put("error", tr("err.ss_answered", "code" to r.code, "text" to r.text.trim().take(120)))
        }
        val r = try { app.http.get(url.toString()) } catch (ex: Exception) { throw HttpError(502, tr("err.ss_unreachable", "reason" to ex.message)) }
        if (r.code != 200) return JSONObject().put("ok", false).put("error", tr("err.ss_answered", "code" to r.code, "text" to r.text.take(120)))
        val q = try { ScreenScraperParse.quota(JSONObject(r.text)) } catch (_: Exception) { null }
            ?: return JSONObject().put("ok", false).put("error", r.text.take(120))
        return JSONObject().put("ok", true).put("user", u ?: JSONObject.NULL).put("perDay", q.maxPerDay).put("today", q.requestsToday)
            .put("perMin", q.maxPerMin).put("threads", q.maxThreads)
    }

    private fun fitOf(q: Map<String, String>) = studio.fit(q["fit"], q["fx"]?.toDoubleOrNull() ?: 0.5, q["fy"]?.toDoubleOrNull() ?: 0.5)
    private fun ok(o: Any) = Response(200, o.toString().encodeToByteArray())
    private fun notYet() = Response(501, ("{\"error\":" + JSONObject.quote(NOT_YET) + "}").encodeToByteArray())

    companion object {
        private val DETAIL_FIELDS = setOf("name", "desc", "releasedate", "developer", "publisher", "genre", "players", "rating")
        val NOT_YET get() = tr("err.not_on_this_device_yet")
    }
}

/** What the routes need from the app. */
interface WebApp {
    val assetDir: File
    val version: String
    val library: Library
    val data: IMadeDisData
    val shelfStore: ShelfStore
    val wallpapers: Wallpapers
    val consoles: Consoles
    fun consolesMode(): Boolean
    val studio: CartStudio
    val slotStore: Slots
    val bootLogos: BootLogos
    val scraper: Scraper
    val http: dev.imadedis.scrape.Http
    val ssAccount: SsAccount
    fun ssCreds(): dev.imadedis.scrape.SsCreds
    /** A game's cart (plain = no Shelf Life), or a system's tile when `g` is null. */
    fun cartImage(g: Game?, plain: Boolean, system: String? = null): Image?
    fun boardImage(g: Game): Image?
    /** Something changed from the web: the shelf reloads. */
    fun changed()
    /** About > Make a bug report's text (IMadeDis Web downloads it). */
    fun bugReport(): String
}

/** Wallpapers on the card, in Android's layout (IMadeDis/wallpapers/<name>.jpg + wallpapers.json; settings wallpaper / systemWallpapers). */
class Wallpapers(private val data: IMadeDisData, private val builtin: File) {
    private val dir get() = File(data.root, "wallpapers")
    private val labels get() = File(dir, "wallpapers.json")
    fun list(): List<Pair<String, String>> {
        val l = IMadeDisData.readJson(labels)
        val user = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") && !it.name.startsWith(".") }?.map { it.name.removeSuffix(".jpg") }
            ?.filter { it != DEFAULT }?.sorted().orEmpty()
        return listOf(DEFAULT to tr("wallpaper.default")) + user.map { it to l.optString(it, it) }
    }
    fun active(system: String?): String {
        val s = data.settings(); val names = list().map { it.first }.toSet()
        system?.let { s.optJSONObject("systemWallpapers")?.optString(it, "") }?.takeIf { it in names }?.let { return it }
        return s.optString("wallpaper", DEFAULT).takeIf { it in names } ?: DEFAULT
    }
    fun bytes(name: String): ByteArray? = (if (name == DEFAULT) builtin else File(dir, "$name.jpg")).takeIf { it.isFile }?.readBytes()
    fun setActive(name: String?, system: String?) {
        val n = name.orEmpty()
        if (n.isNotEmpty() && list().none { it.first == n }) throw HttpError(400, tr("err.no_wallpaper_called_that"))
        data.updateSettings { s ->
            if (system == null) { if (n.isEmpty()) throw HttpError(400, tr("err.pick_a_wallpaper")); s.put("wallpaper", n) }
            else { val o = s.optJSONObject("systemWallpapers") ?: JSONObject().also { s.put("systemWallpapers", it) }; if (n.isEmpty()) o.remove(system) else o.put(system, n) }
        }
    }
    fun add(label: String?, body: ByteArray): String {
        val l = label.orEmpty().replace(Regex("[<>&\"]"), "").trim().take(40)
        if (l.isEmpty()) throw HttpError(400, tr("err.give_the_wallpaper_a_name"))
        val name = l.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "wallpaper" }
        if (name == DEFAULT) throw HttpError(400, tr("err.that_name_is_taken_by_a_2"))
        val img = Image.decode(body, 1920) ?: throw HttpError(400, tr("err.not_found"))
        val k = minOf(1f, 1920f / maxOf(img.w, img.h))
        val pic = if (k < 1f) Scale.to(img, (img.w * k).toInt(), (img.h * k).toInt()) else img
        val jpg = jpegEncode(pic, 90) ?: throw HttpError(500, "JPEG")
        dir.mkdirs()
        val tmp = File(dir, ".$name.jpg.tmp"); tmp.writeBytes(jpg); tmp.renameTo(File(dir, "$name.jpg"))
        IMadeDisData.writeJson(labels, IMadeDisData.readJson(labels).put(name, l))
        return name
    }
    fun remove(name: String?) {
        val n = name.orEmpty()
        if (n == DEFAULT) throw HttpError(400, tr("err.the_built_in_wallpaper_stays"))
        File(dir, "$n.jpg").delete()
        IMadeDisData.readJson(labels).let { o -> if (o.has(n)) { o.remove(n); IMadeDisData.writeJson(labels, o) } }
        data.updateSettings { s ->
            if (s.optString("wallpaper") == n) s.remove("wallpaper")
            s.optJSONObject("systemWallpapers")?.let { o -> o.keys().asSequence().toList().forEach { k -> if (o.optString(k) == n) o.remove(k) } }
        }
    }
    companion object { const val DEFAULT = "default" }
}

/**
 * Console pictures, in Android's order: the user's (IMadeDis/consoles/<theme>.png, at most 600 px),
 * the installed ES-DE theme's systems/consoles/<theme>.png (slot-es-de's layout; may be customised),
 * then one the scraper fetched (IMadeDis/media/consoles/<theme>.png); without any, the cart tile.
 */
class Consoles(private val data: IMadeDisData, private val esde: dev.imadedis.library.Esde? = null) {
    private val dir get() = File(data.root, "consoles")
    private fun safe(t: String) = t.lowercase().takeIf { Regex("^[a-z0-9_.-]{1,40}$").matches(it) && !it.contains("..") } ?: throw HttpError(400, tr("err.bad_system_name"))
    fun custom(theme: String): File? = File(dir, "${safe(theme)}.png").takeIf { it.isFile }
    fun themeFile(theme: String): File? = esde?.let { e ->
        val name = e.setting("Theme")?.takeIf { Regex("^[A-Za-z0-9 _.+-]{1,80}$").matches(it) && !it.contains("..") } ?: "slot-es-de"
        File(e.root, "themes/$name/systems/consoles/${safe(theme)}.png").takeIf { it.isFile }
    }
    fun scraped(theme: String): File? = File(data.root, "media/consoles/${safe(theme)}.png").takeIf { it.isFile }
    /** The picture in use, or null (then the system's cart tile). */
    fun picture(theme: String): File? = try { custom(theme) ?: themeFile(theme) ?: scraped(theme) } catch (_: Exception) { null }
    /** "user" / "theme" / "scraped" / "cart" (console.source.* texts). */
    fun source(theme: String): String = try {
        when { custom(theme) != null -> "user"; themeFile(theme) != null -> "theme"; scraped(theme) != null -> "scraped"; else -> "cart" }
    } catch (_: Exception) { "cart" }
    fun add(theme: String, body: ByteArray) {
        val img = Image.decode(body, 600) ?: throw HttpError(400, tr("err.not_found"))
        val k = minOf(1f, 600f / maxOf(img.w, img.h))
        val pic = if (k < 1f) Scale.to(img, (img.w * k).toInt(), (img.h * k).toInt()) else img
        dir.mkdirs()
        val t = safe(theme)
        val tmp = File(dir, ".$t.png.tmp"); tmp.writeBytes(Png.encode(pic)); tmp.renameTo(File(dir, "$t.png"))
    }
    fun remove(theme: String) { File(dir, "${safe(theme)}.png").delete() }
}

/** The user's own ScreenScraper account, in [Platform.secrets] (BaseOS: /data, not the card); the password is never sent back. */
class SsAccount(private val file: File = File(Platform.secrets, "imadedis-scraper.json")) {
    private fun read() = try { JSONObject(file.readText()) } catch (_: Exception) { JSONObject() }
    val user: String? get() = read().optString("user").ifBlank { null }
    val password: String? get() = read().optString("password").ifEmpty { null }
    /** A blank user forgets the account; a null password keeps the one saved. */
    fun set(user: String, password: String?) {
        val o = read()
        if (user.isBlank()) { o.remove("user"); o.remove("password") }
        else { o.put("user", user.trim()); if (password != null) { if (password.isEmpty()) o.remove("password") else o.put("password", password) } }
        try { file.writeText(o.toString()); chmod(file.path, "600".toUInt(8)) } catch (_: Exception) {}
    }
}
