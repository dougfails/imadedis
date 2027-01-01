package dev.imadedis.launcher

import dev.imadedis.io.File
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject

/**
 * The Start Menu's shape, shared by every build: pages, and the rows on each page, by id. The
 * default ([MenuTree]) can be rearranged by the user (IMadeDis Web > Advanced): rows moved between
 * pages and reordered, sub-menus made, renamed and deleted. Kept in IMadeDis/menu_layout.json:
 *
 *   {"v": 1, "pages": [{"id": "start", "rows": ["page:display", "scrapeGo", ...]},
 *                      {"id": "custom-1", "title": "My things", "rows": [...]}]}
 *
 * Laid over the default by [resolve], which always gives a usable menu: unknown ids and repeats are
 * dropped, rows the file doesn't place (new in an update) go to their default page, a page nothing
 * links to gets its link back on its default parent, Close / Exit stay last on the main page, and
 * pages whose rows are made on the spot (games folders, what to fetch, keyboard keys) keep theirs.
 * Each build draws a row by id and leaves out the ones that don't apply to it ([MenuTree.Row.on])
 * or to the moment ("This system" outside a system); B is always the way back.
 */
object MenuTree {
    const val ANDROID = 'A'; const val BASEOS = 'B'; const val DESKTOP = 'D'
    private const val ALL = "ABD"

    /** A row: its label (a translation key, or "=" + literal), and the builds it is on. A row "page:<id>" opens that page. */
    class Row(val id: String, val label: String, val on: String = ALL)
    /** `fixed`: its rows are made when it opens (not rearrangeable). */
    class Page(val id: String, val title: String, val rows: List<String>, val fixed: Boolean = false, val on: String = ALL)

    const val START = "start"
    /** Always on the main page, last, in this order (only where the build has them). */
    val PINNED = listOf("exitApp", "close")

    val pages: List<Page> = listOf(
        Page(START, "ui.menu", listOf("page:here", "page:display", "page:sound", "page:controls", "page:shelf", "page:scrape",
            "page:web", "page:sync", "page:games", "page:esde", "page:system", "page:about") + PINNED),
        Page("here", "ui.this_system_page", listOf("sysEmu", "sysWall", "sysSlot")),
        Page("display", "ui.display", listOf("language", "theme", "large", "wall", "loading", "slot", "topSlot", "sysArt", "cartColours",
            "layoutSystems", "layoutGames", "mergeRegions", "brightness", "page:saver")),
        Page("saver", "ui.screensaver", listOf("saverMinutes", "saverStretch", "saverSound", "saverFavorites", "saverMax", "saverResume", "saverNow"), on = "AD"),
        Page("sound", "ui.sounds", listOf("volume", "sounds", "shutdownFeedback")),
        Page("controls", "ui.controls", listOf("wrap", "letter", "turnOverMode", "selectButton", "hold", "page:keys", "buttons")),
        Page("keys", "ui.keyboard_keys", emptyList(), fixed = true, on = "D"),
        Page("shelf", "ui.shelf_life", listOf("shelfWrap", "shelfDust", "shelfWear", "cleanAll", "rewrap")),
        Page("scrape", "ui.scraper", listOf("scrapeGo", "scrapeSrc", "scrapeSys", "page:scrapeMedia", "scrapeMeta", "scrapeRegion",
            "scrapeOver", "scrapeCarts", "scrapeConsoles", "scrapeAccount")),
        Page("scrapeMedia", "ui.what_to_fetch", emptyList(), fixed = true),
        Page("web", "ui.imadedis_web", listOf("web", "webOpen", "webAddress", "webName", "webUser", "webPassword", "qr", "webAlways", "renew")),
        Page("sync", "sync.title", listOf("page:link", "syncMode", "syncFolder", "syncNow", "syncDevice")),
        Page("link", "link.title", emptyList(), fixed = true),
        Page("games", "setup.title", emptyList(), fixed = true),
        Page("esde", "=ES-DE", listOf("esdeWrite", "esdeArt")),
        Page("system", "ui.system", listOf("wifi", "wifiNetworks", "network", "ssh", "lid", "idleOff", "bootlogo", "android", "home", "battery")),
        Page("about", "ui.about", listOf("version", "updateCheck", "updateAuto", "updateChannel", "bugReport")),
    )

    val rows: List<Row> = listOf(
        Row("exitApp", "ui.exit_app", "D"), Row("close", "ui.close"),
        Row("sysEmu", "ui.emulator", "AD"), Row("sysWall", "ui.wallpaper"), Row("sysSlot", "ui.slot"),
        Row("language", "ui.language"), Row("theme", "ui.menu_colours"), Row("large", "ui.menu_text_size"),
        Row("wall", "ui.wallpaper"), Row("loading", "ui.loading_screen"), Row("slot", "ui.slot"), Row("topSlot", "ui.slot_on_the_main_shelves"),
        Row("sysArt", "ui.system_pictures"), Row("cartColours", "ui.cart_colours"), Row("layoutSystems", "ui.systems_shown_as"),
        Row("layoutGames", "ui.games_shown_as"), Row("mergeRegions", "ui.region_systems"), Row("brightness", "ui.brightness", "AB"),
        Row("saverMinutes", "ui.start_after", "AD"), Row("saverStretch", "ui.videos", "AD"), Row("saverSound", "ui.sound", "AD"),
        Row("saverFavorites", "ui.games", "AD"), Row("saverMax", "ui.keep_screen_on_for", "AD"),
        Row("saverResume", "ui.when_the_screen_comes_back_on", "A"), Row("saverNow", "ui.start_it_now", "AD"),
        Row("volume", "ui.volume", "BD"), Row("sounds", "ui.sounds"), Row("shutdownFeedback", "ui.power_off_feedback", "B"),
        Row("wrap", "ui.shelf_ends"), Row("letter", "ui.up_down_on_the_shelf"), Row("turnOverMode", "ui.turn_over_shows"),
        Row("selectButton", "ui.select_button"), Row("hold", "ui.hold_m_to_quit", "B"), Row("buttons", "ui.all_buttons", "A"),
        Row("shelfWrap", "ui.shrink_wrap"), Row("shelfDust", "ui.dust"), Row("shelfWear", "ui.wear"),
        Row("cleanAll", "ui.clean_all_carts"), Row("rewrap", "ui.re_wrap_unplayed_carts", "A"),
        Row("scrapeGo", "ui.start_scraping"), Row("scrapeSrc", "ui.source"), Row("scrapeSys", "ui.systems"),
        Row("scrapeMeta", "ui.game_details"), Row("scrapeRegion", "ui.region"), Row("scrapeOver", "ui.art_already_there"),
        Row("scrapeCarts", "ui.build_carts_afterwards"), Row("scrapeConsoles", "ui.console_pictures"), Row("scrapeAccount", "ui.screenscraper_account"),
        Row("web", "ui.imadedis_web"), Row("webOpen", "ui.open_here", "A"), Row("webAddress", "ui.web_address"),
        Row("webName", "ui.tailscale_name", "A"), Row("webUser", "ui.user"), Row("webPassword", "ui.password"),
        Row("qr", "ui.sign_in_qr"), Row("webAlways", "ui.keep_imadedis_web_running", "A"), Row("renew", "ui.new_password"),
        Row("syncMode", "sync.when"), Row("syncFolder", "sync.folder"), Row("syncNow", "sync.now"), Row("syncDevice", "sync.this_device"),
        Row("esdeWrite", "ui.write_changes_to_es_des_gamelists"), Row("esdeArt", "ui.share_new_art_with_es_de"),
        Row("wifi", "ui.wifi", "B"), Row("wifiNetworks", "ui.wifi_network", "B"), Row("network", "ui.network_address", "D"),
        Row("ssh", "ui.ssh", "B"), Row("lid", "ui.lid_power_off", "B"), Row("idleOff", "ui.idle_power_off", "B"), Row("bootlogo", "ui.boot_logo", "B"),
        Row("android", "ui.android_settings", "A"), Row("home", "ui.home_app", "A"),
        Row("battery", "ui.battery", "BD"), Row("version", "ui.version"), Row("bugReport", "ui.make_bug_report"),
        Row("updateCheck", "ui.updates_check"), Row("updateAuto", "ui.updates_auto"), Row("updateChannel", "ui.updates_channel"),
    )

    val pageById: Map<String, Page> = pages.associateBy { it.id }
    val rowById: Map<String, Row> = rows.associateBy { it.id }

    /** The default page each row is on ("page:x" rows included). */
    val homeOf: Map<String, String> = pages.flatMap { p -> p.rows.map { it to p.id } }.toMap()

    fun isPageLink(id: String) = id.startsWith("page:")
    fun pageOf(link: String) = link.removePrefix("page:")

    /** Whether a row exists on this build (`build` = A, B or D); page links follow their page. */
    fun on(id: String, build: Char): Boolean =
        if (isPageLink(id)) pageById[pageOf(id)]?.on?.contains(build) ?: true
        else rowById[id]?.on?.contains(build) ?: false
}

class MenuLayout private constructor(val pages: LinkedHashMap<String, Page>) {
    /** `title`: the user's name for it (null = the default title); `custom`: made by the user. */
    class Page(val id: String, val title: String?, val rows: List<String>, val custom: Boolean)

    fun page(id: String): Page? = pages[id]
    fun rows(id: String): List<String> = pages[id]?.rows.orEmpty()
    /** The page a row is on in this layout. */
    fun pageHolding(id: String): String? = pages.values.firstOrNull { id in it.rows }?.id

    fun toJson(): JSONObject = JSONObject().put("v", 1).put("pages", JSONArray().also { a ->
        for (p in pages.values) a.put(JSONObject().put("id", p.id).put("rows", JSONArray(p.rows)).also { o ->
            if (p.title != null) o.put("title", p.title)
        })
    })

    companion object {
        const val CUSTOM = "custom-"
        private val CUSTOM_ID = Regex("^custom-[0-9]{1,4}$")

        fun file(data: IMadeDisData) = File(data.root, "menu_layout.json")

        /** The menu in use: the user's layout over the default (the default when there is none). */
        fun load(data: IMadeDisData): MenuLayout = resolve(try { file(data).takeIf { it.isFile }?.let { JSONObject(it.readText()) } } catch (_: Exception) { null })

        /** Saves a layout (cleaned up by [resolve] first); null or "reset" = back to the default. */
        fun save(data: IMadeDisData, json: JSONObject?): MenuLayout {
            val f = file(data)
            if (json == null) { f.delete(); return resolve(null) }
            val l = resolve(json)
            IMadeDisData.writeJson(f, l.toJson())
            return l
        }

        fun default(): MenuLayout = resolve(null)

        fun resolve(json: JSONObject?): MenuLayout {
            // 1. the pages as given: default pages by their id, custom pages with a title; fixed pages keep their own rows
            val given = LinkedHashMap<String, Triple<String?, MutableList<String>, Boolean>>()
            json?.optJSONArray("pages")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val def = MenuTree.pageById[id]
                    val custom = CUSTOM_ID.matches(id)
                    if ((def == null && !custom) || id in given) continue
                    val title = o.optString("title", "").trim().take(40).ifEmpty { null }
                    if (custom && title == null) continue
                    val rows = ArrayList<String>()
                    if (def?.fixed != true) o.optJSONArray("rows")?.let { r -> for (j in 0 until r.length()) rows += r.optString(j) }
                    given[id] = Triple(title, rows, custom)
                }
            }
            for (p in MenuTree.pages) if (p.id !in given) {
                // a page the file leaves out starts empty: its rows not placed elsewhere are added below in their default order
                given[p.id] = Triple(null, if (json == null || p.fixed) p.rows.toMutableList() else ArrayList(), false)
            }
            // 2. known rows only, each once (first place wins); pinned rows come back at the end of the main page
            val placed = HashSet<String>()
            for ((id, t) in given) {
                val keep = t.second.filter { r ->
                    val known = MenuTree.rowById[r] != null || (MenuTree.isPageLink(r) && MenuTree.pageOf(r).let { it in given && it != MenuTree.START && it != id })
                    known && r !in MenuTree.PINNED && placed.add(r)
                }
                t.second.clear(); t.second.addAll(keep)
            }
            // 3. rows the layout doesn't place (new in an update, or dropped above) go to their default page, where its default order puts them
            for (p in MenuTree.pages) for ((i, r) in p.rows.withIndex()) {
                if (r in placed || r in MenuTree.PINNED) continue
                if (MenuTree.isPageLink(r) && MenuTree.pageOf(r) !in given) continue
                val target = given.getValue(p.id).second
                // after the nearest earlier default neighbour that is on the same page, else first
                val before = p.rows.subList(0, i).lastOrNull { it in target }
                target.add(if (before == null) 0 else target.indexOf(before) + 1, r)
                placed += r
            }
            // 4. every page reachable from the main page; a page nothing reaches gets linked again from its default parent (custom: the main page)
            fun reachable(): Set<String> {
                val seen = LinkedHashSet<String>(); val todo = ArrayDeque(listOf(MenuTree.START))
                while (todo.isNotEmpty()) {
                    val p = todo.removeFirst(); if (!seen.add(p)) continue
                    given[p]?.second?.filter { MenuTree.isPageLink(it) }?.forEach { todo += MenuTree.pageOf(it) }
                }
                return seen
            }
            var reach = reachable()
            for (id in given.keys.toList()) {
                if (id in reach) continue
                // its link may sit on a page that is itself cut off: move it
                val link = "page:$id"
                given.values.forEach { it.second.remove(link) }
                val parent = MenuTree.homeOf[link]?.takeIf { it in reach } ?: MenuTree.START
                given.getValue(parent).second.add(link)
                reach = reachable()
            }
            given.getValue(MenuTree.START).second.addAll(MenuTree.PINNED)
            val out = LinkedHashMap<String, Page>()
            for ((id, t) in given) out[id] = Page(id, t.first, t.second.toList(), t.third)
            return MenuLayout(out)
        }

        private fun text(key: String) = if (key.startsWith("=")) key.substring(1) else dev.imadedis.i18n.tr(key)
        fun defaultTitle(id: String): String? = MenuTree.pageById[id]?.title?.let { text(it) }
        fun rowLabel(id: String): String = MenuTree.rowById[id]?.label?.let { text(it) } ?: id

        /**
         * For IMadeDis Web's Advanced tab: the pages (the main page first, then as the links reach them), each
         * with its title, the default title, and its rows labelled in the current language; `on` = shown on
         * this build (`build` = MenuTree.ANDROID / BASEOS / DESKTOP). Close / Exit are left out (they stay put).
         */
        fun describe(l: MenuLayout, build: Char): JSONObject {
            val order = LinkedHashSet<String>(); val todo = ArrayDeque(listOf(MenuTree.START))
            while (todo.isNotEmpty()) { val p = todo.removeFirst(); if (order.add(p)) l.rows(p).filter { MenuTree.isPageLink(it) }.forEach { todo += MenuTree.pageOf(it) } }
            order.addAll(l.pages.keys)
            val pages = JSONArray()
            for (id in order) {
                val p = l.page(id) ?: continue
                val def = MenuTree.pageById[id]
                val dt = if (id == "here") text("ui.this_system_page") else defaultTitle(id) ?: id
                pages.put(JSONObject().put("id", id).put("title", p.title ?: dt).put("defaultTitle", dt).put("custom", p.custom)
                    .put("fixed", def?.fixed == true).put("on", def?.on?.contains(build) ?: true)
                    .put("rows", JSONArray().also { a -> for (r in p.rows) if (r !in MenuTree.PINNED) {
                        val link = MenuTree.isPageLink(r)
                        val label = if (link) MenuTree.pageOf(r).let { t -> l.page(t)?.title ?: if (t == "here") text("ui.this_system_page") else defaultTitle(t) ?: t } else rowLabel(r)
                        a.put(JSONObject().put("id", r).put("label", label).put("link", link).put("on", MenuTree.on(r, build)))
                    } }))
            }
            return JSONObject().put("build", build.toString()).put("pages", pages)
        }

        /** A new custom page's id, not used in `layout`. */
        fun newCustomId(layout: MenuLayout): String {
            var n = 1
            while ("$CUSTOM$n" in layout.pages) n++
            return "$CUSTOM$n"
        }
    }
}
