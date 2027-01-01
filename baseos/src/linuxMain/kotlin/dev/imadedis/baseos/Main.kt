package dev.imadedis.baseos

import dev.imadedis.launcher.LoadingScreen
import dev.imadedis.launcher.MenuLayout
import dev.imadedis.launcher.MenuTree
import dev.imadedis.scrape.Scraper
import dev.imadedis.scrape.MediaKind
import dev.imadedis.scrape.Regions
import dev.imadedis.scrape.ScrapeOptions
import dev.imadedis.scrape.SsCreds
import dev.imadedis.scrape.ssSoftName

import dev.imadedis.art.CartArt
import dev.imadedis.art.CartStore
import dev.imadedis.art.CartText
import dev.imadedis.art.ShelfLook
import dev.imadedis.art.ShellArt
import dev.imadedis.art.toFace
import dev.imadedis.art.toImage
import dev.imadedis.i18n.Tr
import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn
import dev.imadedis.image.Image
import dev.imadedis.image.Png
import dev.imadedis.image.QrCode
import dev.imadedis.image.Scale
import dev.imadedis.io.File
import dev.imadedis.launcher.BugReport
import dev.imadedis.launcher.Updates
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.launcher.CartColourStore
import dev.imadedis.library.CartColours
import dev.imadedis.library.Esde
import dev.imadedis.library.EsdeTables
import dev.imadedis.library.Game
import dev.imadedis.library.GamesFolder
import dev.imadedis.library.LetterJump
import dev.imadedis.library.Library
import dev.imadedis.library.Look
import dev.imadedis.library.Money
import dev.imadedis.library.ShelfLife
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import platform.posix.exit
import platform.posix.sleep

/**
 * IMadeDis for BaseOS (Anbernic H700 handhelds; first the RG SP). BaseOS starts it as
 * System/frontend from the card root (/mnt/sdcard). Reads the card's library with the shared code
 * (ES-DE's layout, or Slot / Fragile's Games/ and Labels/, or NextUI's Roms/), and shows the
 * systems shelf and games shelves in IMadeDis's look: carts with real colours and Shelf Life,
 * prepared in the background and kept in the disk store.
 *
 * Testing over SSH: `echo N > /tmp/imadedis-goto` selects item N on the current shelf, and
 * `echo a > /tmp/imadedis-key` (a, b, l1, r1, up, down, left, right) presses a button.
 */
/** Starts the front end (each platform's main() calls this after its own early steps). */
fun runApp() {
    val t0 = nowMs()
    Log.i("IMadeDis for ${Platform.name} starting (rss ${rssKb()} kB)")
    try { App(t0).run() } catch (e: Throwable) {
        Log.i("failed: $e\n${e.stackTraceToString()}")
        Platform.failed()
    }
}

/** The layout's size: 720 x 480 on BaseOS; on desktop 480 high and as wide as the window's shape (drawn scaled up). */
private val W get() = Platform.layoutW
private val H get() = Platform.layoutH
private val ASSETS get() = Platform.assets
private const val VERSION = BuildConfig.VERSION
private const val SEATED_MS = 450.0
/** The slot strip: the bottom eighth of the screen, as on Android; carts stand at 0.76 of the height above it. */
private const val SLOT_H = 60
/** Screensaver choices, as Android's. */
private val SAVER_MINUTES = listOf(0, 1, 2, 3, 5, 10, 15, 20, 30)
private val SAVER_MAX = listOf(10, 30, 60, 120)
/** Desktop: minimise IMadeDis if no game window has taken the focus this long after a start. */
private const val HIDE_FALLBACK_MS = 15_000.0
private const val SHELF_LINE = 0.76f
/** With no slot, carts stand lower (Android's SHELF_LINE_NO_SLOT). */
private const val SHELF_LINE_NO_SLOT = 0.93f
/** Start Menu > System > Power-off feedback (settings.json `shutdownFeedback`, default vibrate as Slot / Fragile). */
private val SHUTDOWN_FEEDBACK = listOf("off", "vibrate", "chime", "both")
/** Controls > Select button (settings.json selectButton, Android's values): turn the cart over, IMadeDis Web, nothing. */
private val SELECT_MODES = listOf("back", "companion", "none")
private val LAYOUTS = listOf("shelf", "grid", "list")
/** How a shelf is laid out (Display > Systems / Games shown as), as on Android. */
enum class ShelfLayout { SHELF, GRID, LIST }
/** The tear-off: 20 strips per half as Fragile's, a little quicker (Fragile and Android take 480 ms; it felt slow here). */
private const val TEAR_MS = 400.0
private const val TEAR_STRIPS = 20
/** Turning a cart over (Android's FLIP_MS), the wipe's hold and its three-band sweep (Fragile's). */
private const val FLIP_MS = 320.0
private const val WIPE_HOLD_MS = 500.0
private const val SHINE_MS = 380.0
/** The Favorites shelf's key in the systems list (not a real system). */
private const val FAV = "@favorites"
private const val INSERT_MS = 730.0
private const val EJECT_MS = 450.0
/** About how long ALSA takes to play a sound once asked (its 40 ms buffer). */

/** One thing on a shelf: a system or a game. */
/** One picture on the shelf. `look`: its Shelf Life when drawn; `round`: a disc (it spins going into the slot). */
internal class Item(val title: String, val subtitle: String, val key: String, val game: Game? = null, val look: Look = Look(),
                   val round: Boolean = false, val make: () -> Image?) {
    /** A wrapped disc: its picture is on the jewel case canvas (ShelfLook.caseCanvas), so the disc, not the case, is fitted to the shelf. */
    val cased get() = round && look.wrap
}

internal class App(val t0: Double) : WebApp {
    val screen = Platform.openScreen()
    val gfx = Gfx(screen, W, H)
    val input = Input()
    /** Development cards: the original Slot / Fragile art when settings.json `legacyArt` is true (no menu row; unset = IMadeDis's own). */
    val legacyArt by lazy { File("$ASSETS/legacy").isDirectory && data.settings().optBoolean("legacyArt", false) }
    val assets = BaseosAssets(File(ASSETS)) { legacyArt }
    val fonts = FreeTypeFonts(File("$ASSETS/theme"), File("$ASSETS/fonts")) { Tr.lang }
    val text = TextTex(gfx, fonts)
    val carts by lazy { Carts(gfx, CartStore(File(Platform.cache, "carts" + (if (legacyArt) "-L" else "")))) }

    // the card is the storage root: IMadeDis/ for settings and play logs, the games where other front ends keep them
    val storage = Platform.storage
    override val data = IMadeDisData(Platform.dataBase)
    val esde = Esde(Platform.esdeBase).also { e ->
        e.chosen = {
            data.settings().optString("romsDir", "").ifEmpty { null }
                ?: Platform.gamesCandidates.firstOrNull { it.isDirectory }?.path
        }
    }
    val tables = EsdeTables(File("$ASSETS/esde/es_systems.xml").takeIf { it.isFile }?.readText(),
        File("$ASSETS/esde/es_find_rules.xml").takeIf { it.isFile }?.readText())
    /** ES-DE's files are read-only unless the user turns these on (Start Menu > ES-DE), as on Android. */
    fun writeEsdeGamelists() = data.settings().optBoolean("writeEsdeGamelists", false)
    fun shareArtWithEsde() = data.settings().optBoolean("shareArtWithEsde", false)
    override val library = Library(esde, tables, data.root, ::writeEsdeGamelists, mergeRegions = { data.settings().optBoolean("mergeRegions", true) })
    override val shelfStore = ShelfStore(data)
    override val assetDir = File(ASSETS)
    override val version get() = VERSION
    override val wallpapers = Wallpapers(data, assets.file("wallpapers/default.jpg"))
    override val consoles = Consoles(data, esde)
    override val slotStore = Slots(data, File(ASSETS))
    override val bootLogos by lazy { BootLogos(data, device, File("$ASSETS/bootlogo.bmp")) }
    override val studio by lazy { CartStudio(data, library, assets, File("$ASSETS/fit_defaults.json"), cartColours, { esde.mediaDir }, ::shareArtWithEsde)
        .also { it.onUpload = { sys, stem, kind, present -> sync.markUpload(sys, stem, kind, present) } } }
    /** Folder sync with IMadeDis on other devices (shared with Android: settings.json syncMode / syncFolder). */
    val sync by lazy { dev.imadedis.launcher.Sync(LinuxSyncHost(this)) }
    @kotlin.concurrent.Volatile var syncing = false
    var autoSyncAt = -1e9

    /** One sync on a thread of its own (`wait`: here and now, before IMadeDis leaves); the shelf is built again when something arrived. */
    fun syncNow(manual: Boolean, wait: Boolean = false) {
        if (syncing) return
        syncing = true
        val work = {
            val r = try { sync.syncNow() } finally { syncing = false }
            if (r.received > 0) Log.i("sync: ${r.received} received, ${r.sent} sent")
            if (!wait) post {
                if (r.changed) { Tr.use(data.settings().optString("language", "").ifEmpty { "en" }); wallName = null; updateWall(); rebuild() }
                if (manual) { toast(syncStatusText()); if (menu?.items?.any { it.id == "syncNow" } == true && menu?.tag?.startsWith("page:") == true) refreshPage() }
            }
        }
        if (wait) work() else dev.imadedis.io.startThread("sync") { work() }
    }

    /** "Always": when IMadeDis starts or comes back from a game (at most every 20 s) and before it leaves (every 5 s). */
    fun autoSync(leaving: Boolean = false, wait: Boolean = false) {
        if (sync.mode() != dev.imadedis.launcher.Sync.ALWAYS || sync.folder() == null) return
        if (nowMs() - autoSyncAt < (if (leaving) 5_000 else 20_000)) return
        autoSyncAt = nowMs()
        syncNow(manual = false, wait = wait)
    }

    fun syncStatusText(): String {
        val r = sync.last ?: return tr("sync.never")
        if (!r.ok) return when (r.message) { "no-folder" -> tr("sync.no_folder"); "folder-missing" -> tr("sync.folder_missing"); else -> tr("sync.failed", "reason" to r.message) }
        val at = dev.imadedis.i18n.Dates.time(sync.lastAt)
        return trn("sync.result", r.devices, "time" to at, "sent" to r.sent, "received" to r.received) +
            if (r.waiting > 0) " " + tr("sync.waiting", "n" to r.waiting) else ""
    }

    // ------------------------------------------------------------------ built-in sync (LinkSync over LinkNet)
    /** IMADEDIS_LINK_PORT: another port, for two copies on one machine (tests). */
    /** Where the test hooks live (/tmp/imadedis-key, -goto, -shot ...); IMADEDIS_HOOK moves them (two copies in one test). */
    val hook = LinkNet.env("IMADEDIS_HOOK") ?: "/tmp/imadedis"
    val linkPort = LinkNet.env("IMADEDIS_LINK_PORT")?.toIntOrNull() ?: dev.imadedis.launcher.LinkSync.PORT
    val link by lazy {
        dev.imadedis.launcher.LinkSync(sync, Platform.secrets, LinkNet.client).also { l ->
            l.port = linkPort
            // a peer just gave us new files: merge them here, off the request thread, then show them
            l.onApplied = { post { linkArrived() } }
            l.afterPeerSync = { dev.imadedis.io.startThread("link-merge") { val r = sync.syncFolder(l.folder, "link_state.json"); if (r.received > 0) post { linkArrived() } } }
        }
    }
    val linkServer by lazy { LinkNet.Server(linkPort) { op, from, body, remote -> link.handle(op, from, body, remote) } }
    val discovery by lazy { LinkNet.Discovery({ sync.deviceId }, { sync.deviceName }, linkPort) }
    fun linkOn() = data.settings().optString("linkMode", "off") == "open"
    private var linkShown = false
    private var linkTickAt = 0.0
    private val linkTried = HashMap<String, Double>()
    @kotlin.concurrent.Volatile var linkBusy = false
    var pendingLink: dev.imadedis.launcher.LinkSync.Pending? = null
    private val LINK_TAGS = setOf("page:link", "linkWait", "linkCode", "linkPeer")

    /** Listening and announcing while "When both are open" is on, or while the Devices nearby pages show. */
    fun linkUpdate() {
        val want = linkOn() || linkShown
        if (want) { linkServer.start(); discovery.start() } else { linkServer.stop(); discovery.stop() }
    }

    /** Things another device sent were applied: show them (language, wallpaper, shelves). */
    fun linkArrived() {
        Tr.use(data.settings().optString("language", "").ifEmpty { "en" })
        wallName = null; updateWall(); rebuild()
        if (menu?.tag == "page:link") refreshPage()
    }

    /** Called from the loop: pages in and out, pairing requests, and syncing with paired devices nearby. */
    fun linkLoop() {
        val shown = menu?.tag in LINK_TAGS
        if (shown != linkShown) { linkShown = shown; linkUpdate(); if (!shown) link.pairingOpen = false }
        if (menu?.tag == "linkWait") link.incoming?.let { p -> pendingLink = p; menu = linkCodeMenu(p) }
        if (nowMs() - linkTickAt < 3000) return
        linkTickAt = nowMs()
        if (menu?.tag == "page:link") refreshPage()
        if (linkOn()) linkSyncDue(null)
    }

    /** Sync with paired devices that are nearby (each at most every 5 min, unless `only` names one to do now). */
    fun linkSyncDue(only: String?) {
        if (linkBusy) return
        val peers = link.peers().filter { only == null || it.id == only }
        if (peers.isEmpty()) return
        val near = discovery.nearby().associateBy { it.id }
        val due = peers.filter { p -> only != null || (near.containsKey(p.id) && nowMs() - (linkTried[p.id] ?: -1e9) > 300_000) }
        if (due.isEmpty()) return
        due.forEach { linkTried[it.id] = nowMs() }
        linkBusy = true
        dev.imadedis.io.startThread("link-sync") {
            var changed = false; var note: String? = null
            for (p in due) {
                val addr = near[p.id]?.address ?: p.address
                val r = if (addr == null) dev.imadedis.launcher.LinkSync.Report(false, "no-address") else link.syncWith(p, addr)
                Log.i("link: ${p.name} ${r.message} got ${r.got} gave ${r.gave} applied ${r.applied}")
                if (r.ok && r.applied > 0) changed = true
                // the other side hasn't confirmed the pairing yet: try again soon
                if (!r.ok) post { linkTried[p.id] = nowMs() - 300_000 + 15_000 }
                if (only != null) note = if (r.ok) tr("link.synced", "name" to p.name, "got" to r.got, "gave" to r.gave)
                    else if (r.message == "not-paired") tr("link.not_paired_there", "name" to p.name)
                    else tr("link.sync_failed", "name" to p.name, "reason" to r.message)
            }
            linkBusy = false
            post { if (changed) linkArrived(); note?.let { toast(it) } }
        }
    }

    fun linkPage(): Menu {
        val near = discovery.nearby(); val peers = link.peers(); val paired = peers.map { it.id }.toSet()
        val rows = ArrayList<MenuItem>()
        rows += MenuItem(tr("link.mode"), values = listOf(tr("ui.off"), tr("link.mode_on")), index = if (linkOn()) 1 else 0, id = "linkMode")
        rows += MenuItem(tr("link.wait"), tr("link.wait_note"), id = "linkWait")
        for (p in peers) {
            val seen = if (near.any { it.id == p.id }) tr("link.nearby") else tr("link.away")
            val last = if (p.lastSync > 0) tr("link.last_synced", "time" to dev.imadedis.i18n.Dates.time(p.lastSync)) else tr("link.never")
            rows += MenuItem(p.name, "$seen · $last", id = "linkPeer:" + p.id)
        }
        for (f in near) if (f.id !in paired) rows += MenuItem(f.name, tr("link.nearby_unpaired"), id = "linkPair:" + f.address + "|" + f.name)
        rows += MenuItem(tr("link.address"), tr("link.address_note"), id = "linkAddress")
        return Menu(tr("link.title"), rows, foot = if (peers.isEmpty() && near.isEmpty()) tr("link.none_yet") else tr("link.note"), tag = "page:link", back = ::backPage)
    }

    fun linkCodeMenu(p: dev.imadedis.launcher.LinkSync.Pending) = Menu(tr("link.code_title", "code" to p.code.chunked(3).joinToString(" ")), listOf(
        MenuItem(tr("ui.cancel"), id = "linkNo"), MenuItem(tr("link.matches"), p.peerName, id = "linkYes"),
    ), foot = tr("link.code_foot", "name" to p.peerName), tag = "linkCode", back = { pendingLink?.let { link.reject(it) }; pendingLink = null; showTop() })

    /** Pairs with the device at `address` (from the list, or typed): the code to compare comes up when it answers. */
    fun linkPairWith(address: String, name: String) {
        toast(tr("link.pairing", "name" to name))
        dev.imadedis.io.startThread("link-pair") {
            try { val p = link.pair(address); post { pendingLink = p; menu = linkCodeMenu(p) } }
            catch (e: Exception) { post { toast(tr("link.failed", "reason" to (e.message ?: "?"))) } }
        }
    }

    /** Choose the sync folder: a folder's sub-folders, use it, up one level. */
    fun syncBrowse(dir: File): Menu {
        val subs = dir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }
        val rows = ArrayList<MenuItem>()
        rows += MenuItem(tr("sync.use_this"), dir.path, id = "syncUse:" + dir.path)
        dir.parentFile?.takeIf { it.path != dir.path }?.let { rows += MenuItem(tr("setup.up"), it.path, id = "syncBrowse:" + it.path) }
        subs.forEach { rows += MenuItem(it.name + "/", id = "syncBrowse:" + it.path) }
        val title = if (dir.path.length > 36) "\u2026/" + dir.path.trimEnd('/').split('/').takeLast(2).joinToString("/") else dir.path
        return Menu(title, rows, foot = tr("sync.browse_note"), tag = "browse", back = {
            val p = dir.parentFile
            if (p != null && dir.path != storage.path && dir.path.startsWith(storage.path)) menu = syncBrowse(p) else showTop()
        })
    }
    /** Cart colours: each game's choice (IMadeDis/cart_colours.json, shared with Android) over the ROM header's. */
    val cartColours by lazy { CartColourStore(data, { ShellArt.shellFor(it).first }) { esde.romsDir } }
    override val http = Https("IMadeDis/$VERSION")
    override val ssAccount = SsAccount()
    override fun ssCreds() = SsCreds(dev.imadedis.scrape.Obscured.reveal("devid", BuildConfig.SS_DEVID_X), dev.imadedis.scrape.Obscured.reveal("devpassword", BuildConfig.SS_DEVPASSWORD_X), ssSoftName(BuildConfig.SS_SOFTNAME, VERSION, "BaseOS"), ssAccount.user, ssAccount.password)
    /** One scraper (IMadeDis Web > Scraper): art into IMadeDis/media on the card, details into IMadeDis's own records. */
    override val scraper by lazy {
        Scraper(library, http, ::ssCreds, File(data.root, "backups/gamelists"),
            afterSystem = { sys, opts -> if (opts.buildCarts) try { studio.rebuild(sys, false) } catch (_: Exception) {}; changed() },
            shareMedia = ::shareArtWithEsde,
            ownConsolePicture = { t -> try { consoles.custom(t) != null || consoles.themeFile(t) != null } catch (_: Exception) { false } },
            // BaseOS has no video decoder (no screensaver), so it never fetches videos
            offered = MediaKind.values().filter { Platform.name != "BaseOS" || it != MediaKind.VIDEOS })
            .also { sc -> if (File(data.root, ".scrape-trace").isFile) sc.trace = { Log.i(it) } }
            .also { dev.imadedis.scrape.ScrapeFiles.fastMd5 = CryptoMd5::of }
    }
    /** IMadeDis Web for a phone or computer (Start Menu > IMadeDis Web). */
    val web = WebServer { WebRoutes(this).handle(it) }
    /** The sign-in QR code, while it is shown. */
    var qr: Gfx.Texture? = null
    val retroArch = RetroArch(storage, data, shelfStore).also { it.attach(library, tables, esde) }
    val volume = Volume(data, storage)
    val device = Device(storage, data)
    /** Lid closed (or Power pressed): backlight off, nothing drawn, the lid timer running. */
    var dozing = false
    var batteryNow: Pair<Int, Boolean>? = null
    var keyboard: Keyboard? = null
    /** Work finished on other threads, run on the main loop (results of a Wi-Fi scan ...). */
    val posts = ArrayList<() -> Unit>()
    val postLock = dev.imadedis.io.Lock()
    fun post(f: () -> Unit) = postLock.withLock2 { posts += f }
    @OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
    val background = kotlin.native.concurrent.Worker.start(name = "background")
    var batteryAt = -1e9
    var lidClosedAt = -1.0
    val menuView = MenuView(gfx, text).also { it.large = data.settings().optBoolean("largeText", false) }
    val sounds = Sounds(assets.file("sfx/insert.pcm").parentFile!!, { volume.soundsGain }, { data.settings().optBoolean("sounds", true) }, legacyArt)
    /** A cart going into the slot (A) or coming back out (after a game): Android's timings. */
    inner class Seat(val index: Int, var start: Double, val inserting: Boolean, val game: Game?) {
        var clicked = false; var done = false
        /** An eject after a game waits (cart hidden in the slot) until the cart's picture is on the GPU, else it would play unseen. */
        var waitingSince = -1.0
    }
    var seat: Seat? = null
    var menu: Menu? = null
    var theme = MenuTheme.byId(data.settings().optString("menuTheme", "default"))
    /** Something changed since the last frame (input, a note, a menu): draw one. */
    var dirty = true
    var note: String? = null
    var noteUntil = 0.0
    fun toast(s: String) { note = s; noteUntil = nowMs() + 3000; dirty = true }
    /** The video screensaver (desktop). */
    val saver by lazy { Saver(this) }
    /** A on the screensaver: that game's system opens on it and it goes in, as A on the shelf. */
    fun playFromSaver(g: Game) {
        menu = null
        openSystem(library.shelfOf(g.system))
        val i = items.indexOfFirst { it.game?.id == g.id && it.game.system == g.system }
        if (i < 0) return
        sel = i; pos = i.toFloat()
        press(Input.Button.A)
    }

    var wall: Gfx.Texture? = null

    /** The slot along the bottom: the picture (behind the carts), its part below the mouth (over them), the mouth (0..1 of the strip). */
    inner class Slot(val back: Gfx.Texture, val front: Gfx.Texture, val mouth: Float)
    /** Slot textures by name, slot line and picture time (a changed slot makes a new entry). */
    val slots = HashMap<String, Slot?>()
    fun slot(s: Slots.Slot): Slot? {
        val f = slotStore.file(s.name) ?: return null // "none": nothing drawn
        val key = "${s.name}:${s.mouth}:${f.lastModified()}"
        return slots.getOrPut(key) {
            val img = try { Image.decode(f.readBytes(), W) } catch (_: Exception) { null } ?: return@getOrPut null
            val strip = Scale.to(img, W, SLOT_H)
            val front = strip.copy().also { fr -> val cut = (SLOT_H * s.mouth).toInt(); for (i in 0 until W * cut) fr.p[i] = 0 }
            Slot(gfx.texture(strip), gfx.texture(front), s.mouth)
        }
    }
    /** Bumped when slot settings or pictures change (Start Menu, IMadeDis Web). */
    var slotsVersion = 0
    private var slotKey = ""
    private var slotNow: Slot? = null
    /**
     * The slot for what's showing: a system's own, else the all-systems choice (automatic: the
     * console slot for carts, the car CD for discs); on the systems shelf its own choice, else the
     * selected system's. Worked out again only when one of those changes.
     */
    fun currentSlot(): Slot? {
        val selSys = (if (system == null) systems.getOrNull(if (systems.isEmpty()) 0 else ring(sel, systems.size))?.first else system)?.takeIf { it != FAV }
        val top = system == null || system == FAV // the Favorites shelf has the main shelves' slot, as on Android
        val key = "$top|$selSys|$slotsVersion"
        if (key != slotKey) {
            slotKey = key
            slotNow = try { slot(slotStore.active(selSys, top = top)) } catch (e: Exception) { Log.i("slot: $e"); null }
        }
        return slotNow
    }
    /** Where carts stand: eased towards the line for the current slot (lower with no slot). */
    var shelfLine = SHELF_LINE
    val scrim = assets.image("theme/title_scrim.png")?.let { gfx.texture(it) }

    // what's showing
    var system: String? = null   // null = the systems shelf
    var items: List<Item> = emptyList()
    var groups: List<String> = emptyList()
    var sel = 0
    var pos = 0f
    val systemSel = HashMap<String?, Int>()
    var systems: List<Pair<String, String>> = emptyList() // name, full name
    val wrap get() = data.settings().optBoolean("wrapShelves", false)

    fun run() {
        // after a game the eject click plays as the shelf appears: have the sound device open by then
        sounds.hold(true)
        Tr.init { p -> File("$ASSETS/$p").takeIf { it.isFile }?.readText() }
        Tr.use(data.settings().optString("language", "").ifEmpty { "en" })
        updateWall()
        loadKeys()
        Log.i("ready to draw at ${(nowMs() - t0).toInt()} ms; games folder ${esde.romsDir?.path}")
        val back = retroArch.returned()
        if (Platform.name == "BaseOS") device.setBacklight(device.brightness())
        if (data.settings().optBoolean("wifi", true)) device.wifi(true)
        if (data.settings().optBoolean("ssh", false)) device.ssh(true)
        if (data.settings().optBoolean("web", false)) web.start()
        if (back == null) drawLoading()
        showSystems()
        back?.let { cameBack(it) }
        beforeExit = { autoSync(leaving = true, wait = true) }
        linkUpdate()
        autoSync()
        // desktop, no games folder found: the Games folder page (make one, or choose one), as Android's setup
        if (Platform.name != "BaseOS" && esde.romsDir == null) openAlone("games")
        Log.i("shelf at ${(nowMs() - t0).toInt()} ms: ${systems.size} systems")
        loop()
    }

    /**
     * The loading screen while the library loads (one frame: the load runs on this thread): the
     * wordmark, IMadeDis or YouMadeDis, or the user's picture, on the boot logo's near-black.
     * Not after a game (the shelf comes straight back with the cart ejecting).
     */
    fun drawLoading() {
        val bg = LoadingScreen.BACKGROUND
        gfx.clear(((bg shr 16) and 0xff) / 255f, ((bg shr 8) and 0xff) / 255f, (bg and 0xff) / 255f)
        val ch = LoadingScreen.choose(data)
        val pic = ch.picture?.let { f -> try { Image.decode(f.readBytes(), max(W, H)) } catch (_: Exception) { null } }
        val tex = pic?.let { gfx.texture(it) }
        if (pic != null && tex != null) {
            val k = min(W.toFloat() / pic.w, H.toFloat() / pic.h)
            gfx.draw(tex, (W - pic.w * k) / 2f, (H - pic.h * k) / 2f, pic.w * k, pic.h * k)
        } else {
            text.get(ch.word ?: LoadingScreen.I_MADE_DIS, 72f, color = LoadingScreen.INK, shadow = false)?.let { t ->
                gfx.draw(t, (W - t.w) / 2f, (H - t.h) / 2f, t.w.toFloat(), t.h.toFloat())
            }
        }
        // remote testing: a -shot hook file present at start saves this frame (as the shelf's frames)
        if (File("$hook-shot").exists()) { platform.posix.remove("$hook-shot"); try { File("$hook-shot.png").writeBytes(Png.encode(gfx.readPixels())) } catch (e: Exception) { Log.i("shot: $e") } }
        gfx.swap()
        tex?.let { gfx.delete(it) }
    }

    var wallName: String? = null
    /** The wallpaper chosen for what's showing (IMadeDis Web > Wallpapers: all systems or one). */
    fun updateWall() {
        val n = wallpapers.active(system)
        if (n == wallName && wall != null) return
        wallName = n
        wall?.let { gfx.delete(it) }
        wall = wallpaper(n)
    }

    fun wallLabel(w: Pair<String, String>) = if (w.first == Wallpapers.DEFAULT) tr("wallpaper.default") else w.second

    fun wallpaper(name: String = Wallpapers.DEFAULT): Gfx.Texture? = (wallpapers.bytes(name)?.let { Image.decode(it, 1000) } ?: assets.image("wallpapers/default.jpg"))?.let { wp ->
        val k = max(W.toFloat() / wp.w, H.toFloat() / wp.h)
        val s = Scale.to(wp, max(W, (wp.w * k + 0.5f).toInt()), max(H, (wp.h * k + 0.5f).toInt()))
        gfx.texture(s.crop((s.w - W) / 2, (s.h - H) / 2, W, H))
    }

    // ------------------------------------------------------------------ shelves
    fun showSystems() {
        clearBare()
        val defs = library.shelves().filter { it.gameCount > 0 }
        systems = defs.map { it.def.name to it.def.fullName }
        // Shelf Life: games seen for the first time start gathering dust now
        val now = ShelfStore.nowSecs()
        shelfStore.update { log -> log.see(defs.flatMap { s -> library.shelfGames(s.def.name).orEmpty().map { g -> g.system to g.id } } +
            defs.map { it.def.name to dev.imadedis.library.ShelfLog.CONSOLE }, now) }
        // a Favorites shelf leads when there are any (as on Android)
        val favCount = favoriteGames().size
        if (favCount > 0) systems = listOf(FAV to tr("ui.favorites")) + systems
        // console dust (as on Android): from the system's last play, its last wipe, or when it was first seen
        val dustOn = shelfStore.switches().dust
        val consoleLooks = shelfStore.read { log -> defs.associate { s -> s.def.name to log.consoleLook(s.def.name, library.shelfGames(s.def.name).orEmpty(), now, dustOn) } }
        items = (if (favCount > 0) listOf(Item(tr("ui.favorites"), trn("ui.count_games", favCount), "sys:$FAV:${Tr.lang}") {
            CartArt.nameCart(assets, fonts, "", tr("ui.favorites"))
        }) else emptyList()) + defs.map { s ->
            val pic = if (consolesMode()) consolePicture(s.def.theme ?: s.def.name) else null
            val look = consoleLooks[s.def.name] ?: Look()
            Item(s.def.fullName, trn("ui.count_games", s.gameCount), "sys:${s.def.name}:${Tr.lang}:${pic?.path?.hashCode() ?: 0}:${pic?.lastModified() ?: 0}:${look.key}", look = look) {
                systemPicture(s.def.name, s.def.fullName, pic).let { img ->
                    if (look.plain) img else img.toFace().also { f ->
                        // at the picture's own size (consoles are shown larger than carts), no label, no price tag
                        ShelfLook.apply(f, look, ShelfLife.seedOf("console ${s.def.name}"), null, Money.DOLLAR,
                            text = { w, h, t, px -> CartText.priceCoverage(fonts, w, h, t, px) }, jewel = false)
                    }.toImage()
                }
            }
        }
        groups = items.mapIndexed { i, it -> if (favCount > 0 && i == 0) "\u2665" else LetterJump.group(it.title) }
        layout = layoutFor(true); gridScroll = -1f; listScroll = -1f
        system = null
        updateWall()
        // back on the system last opened (by name: the Favorites tile coming or going shifts the places)
        sel = (systems.indexOfFirst { it.first == lastSystem }.takeIf { it >= 0 } ?: systemSel[null] ?: 0).coerceIn(0, max(0, items.size - 1)); pos = sel.toFloat()
    }

    /** The system (or Favorites) last opened, for the systems shelf to come back to. */
    var lastSystem: String? = null

    fun openSystem(name: String) {
        clearBare()
        lastSystem = name
        val games = if (name == FAV) favoriteGames() else library.shelfGames(name).orEmpty()
        val now = ShelfStore.nowSecs()
        val sw = shelfStore.switches()
        val looks = shelfStore.read { log -> games.associate { g -> "${g.system}/${g.id}" to log.look(g, now, sw.wrap, sw.dust, sw.wear) } }
        val secs = shelfStore.read { log -> games.associate { g -> "${g.system}/${g.id}" to log.kept(g).seconds } }
        val favFirst = esde.setting("FavoritesFirst")?.let { it != "false" } ?: true
        val list = if (favFirst && name != FAV) games.sortedByDescending { it.favorite } else games
        val sysNames = library.systems().associate { it.def.name to it.def.fullName }
        items = list.mapIndexed { i, g ->
            val look = looks["${g.system}/${g.id}"] ?: Look()
            val played = secs["${g.system}/${g.id}"] ?: 0L
            // on the Favorites shelf the subtitle says which system the game is from
            val base = if (name == FAV) sysNames[g.system] ?: g.system else tr("ui.i_of_total", "i" to i + 1, "total" to list.size)
            val sub = base + if (played >= 60) "  ·  ${ShelfLife.playTimeText(played)}" else ""
            Item(g.name, sub, cartKey(g, look), g, look, ShellArt.shellFor(g.system).first == "disc") { makeCart(g, look) }
        }
        groups = list.map { LetterJump.group(it.sortName, favFirst && it.favorite && name != FAV) }
        layout = layoutFor(false); gridScroll = -1f; listScroll = -1f
        systemSel[system] = sel
        system = name
        updateWall()
        sel = (systemSel[name] ?: 0).coerceIn(0, max(0, items.size - 1)); pos = sel.toFloat()
    }

    fun cartKey(g: Game, look: Look): String {
        val pic = g.media["physicalmedia"] ?: g.media[Library.LABELS]
        val cased = look.wrap && ShellArt.shellFor(g.system).first == "disc" // drawn in its jewel case (new pictures)
        val colour = cartColours.choice(g.system, File(g.id).nameWithoutExtension) + ":" + data.settings().optString("cartColours", "real")
        return "v2:${g.system}/${g.id}:${g.name}:${pic?.path}:${pic?.lastModified() ?: 0}:${look.key}:$colour" + (if (cased) ":case" else "")
    }

    /** A game's cart: its cart picture, else its label on its shell (real colour), else its name; then Shelf Life. */
    fun makeCart(g: Game, look: Look): Image? {
        val stem = File(g.id).nameWithoutExtension
        val base = baseCart(g)
        // an unplayed disc sits in a jewel case: on the case's canvas, case drawn under the film (as on Android)
        val cased = look.wrap && ShellArt.shellFor(g.system).first == "disc"
        if (look.plain && !cased) return base
        val face = if (cased) ShelfLook.caseCanvas(base.toFace()) else base.toFace()
        ShelfLook.apply(face, look, ShelfLife.seedOf(stem), if (cased) null else ShellArt.labelRectFor(assets, g.system, face.w, face.h), Money.of(stem),
            text = { w, h, t, px -> CartText.priceCoverage(fonts, w, h, t, px) }, jewel = cased)
        return face.toImage()
    }

    /** The cart before Shelf Life. */
    fun baseCart(g: Game): Image {
        val (kind, sysTint) = ShellArt.shellFor(g.system)
        // the game's colour: its own choice (X menu > Cart colour), else read from the ROM, unless Display says system colours
        val plastic = if (kind == "disc") null else cartColours.plastic(g.system, File(g.id).nameWithoutExtension, g.name, g.file.takeIf { it.isFile })
        val base = g.media["physicalmedia"]?.let { f -> Image.decode(f.readBytes(), 600)?.let { fitTo600(it) } }
            ?: g.media[Library.LABELS]?.let { f ->
                Image.decode(f.readBytes(), 600)?.let { label ->
                    ShellArt.composite(assets, kind, plastic?.rgb?.let { it or (0xff shl 24) } ?: sysTint, label,
                        finish = plastic?.finish ?: CartColours.Finish.SOLID)
                }
            }
            ?: CartArt.nameCart(assets, fonts, g.system, g.name, plastic)
        return base
    }

    // ------------------------------------------------------------------ film tear-off
    /** Fragile's tear: the film's two halves swing out from the bottom corners, drift and fade (480 ms). */
    inner class Tear(val index: Int, val bare: Gfx.Texture, val film: Gfx.Texture, val seed: Long, val start: Double, val game: Game)
    var tear: Tear? = null
    /** Waiting for the bare cart and the film (drawn on the background worker), or tearing: A does nothing meanwhile. */
    var tearBusy = false
    /** The cart stays bare after its film came off, while it goes into the slot. */
    var bareTex: Pair<Int, Gfx.Texture>? = null
    // ---- turning a cart over (Select / X menu): its board and play-time sticker, as on Android
    var backIndex = -1
    var backOpening = false
    var flipStart = 0.0
    var backTex: Gfx.Texture? = null
    val backOpen get() = backIndex >= 0 && backOpening

    fun openBack(i: Int) {
        val g = items.getOrNull(i)?.game ?: return
        closeBackNow()
        backIndex = i; backOpening = true; flipStart = nowMs()
        background.executeAfter(0L) {
            val img = try { boardImage(g) } catch (e: Throwable) { Log.i("board: $e"); null }
            post {
                if (backIndex != i) return@post
                if (img == null) { closeBackNow(); note = tr("ui.no_board_for_this_kind_of"); noteUntil = nowMs() + 2000 }
                else { backTex?.let { gfx.delete(it) }; backTex = gfx.texture(img); flipStart = nowMs() } // flip once the board is there
            }
        }
    }
    fun closeBack() { if (backIndex >= 0 && backOpening) { backOpening = false; flipStart = nowMs() } }
    fun closeBackNow() { backTex?.let { gfx.delete(it) }; backTex = null; backIndex = -1 }

    // ---- game info beside the cart, and the manual viewer
    var info: GameInfoView? = null
    var infoStart = 0.0
    var infoClosing = false
    var manualView: ManualView? = null

    /** How far the info panel is in (0..1), eased; it slides in and out over FLIP_MS. */
    fun infoAmount(): Float {
        if (info == null) return 0f
        val t = ((nowMs() - infoStart) / (FLIP_MS * slowMo)).toFloat().coerceIn(0f, 1f)
        val e = t * t * (3 - 2 * t)
        if (infoClosing && t >= 1f) { info?.release(); info = null; infoClosing = false; return 0f }
        return if (infoClosing) 1f - e else e
    }

    /** Game info for the cart at `i`; `flip`: turn it over too (Controls > Turning a cart over shows: board and game info). */
    fun openInfo(i: Int, flip: Boolean) {
        val g = items.getOrNull(i)?.game ?: return
        info?.release()
        info = GameInfoView(g, gfx, text, shelfStore.read { it.kept(g).seconds }, { job -> background.executeAfter(0L) { job() } }, ::post) { theme }
        infoStart = nowMs(); infoClosing = false
        if (flip) openBack(i)
    }
    fun closeInfo() { if (info != null && !infoClosing) { infoClosing = true; infoStart = nowMs(); closeBack() } }

    fun openManual(g: Game) {
        val f = g.media["manuals"]?.takeIf { it.isFile } ?: run { note = tr("manual.none"); noteUntil = nowMs() + 3000; return }
        if (!Pdf.available) { note = tr("manual.unreadable"); noteUntil = nowMs() + 3000; return }
        manualView?.release()
        manualView = ManualView(f, gfx, text, { job -> background.executeAfter(0L) { job() } }, ::post)
    }

    // ---- hold B to wipe a dusty or worn cart (a short press is still "back"), then Fragile's sweep
    var bHeldAt = -1.0
    var bIndex = -1
    var shineIndex = -1
    var shineStart = 0.0
    /** While a cart's new picture loads (after a wipe, a favourite, a colour), its old one stays on screen. */
    val keepKey = HashMap<Int, String>()

    /** Controls > Turning a cart over shows: "board" (and play time) or "info" (board and game info), Android's setting. */
    fun turnOverInfo() = data.settings().optString("turnOver", "board").let { it == "info" || it == "both" }

    fun canWipe(i: Int) = items.getOrNull(i)?.let { (it.game != null || (system == null && systems.getOrNull(i)?.first != FAV)) && (it.look.dust > 0 || it.look.wear > 0) } == true

    fun wipe(i: Int) {
        if (system == null) { // a console picture on the systems shelf
            val sys = systems.getOrNull(i)?.first?.takeIf { it != FAV } ?: return
            val old = items[i].key
            shelfStore.update { it.cleanConsole(sys, ShelfStore.nowSecs()); true }
            shineIndex = i; shineStart = nowMs()
            rebuild(); keepKey[i] = old
            return
        }
        val g = items.getOrNull(i)?.game ?: return
        shelfStore.update { it.clean(g.system, g.id, ShelfStore.nowSecs(), it.kept(g).seconds); true }
        shineIndex = i; shineStart = nowMs()
        refreshKeeping(g)
    }

    /** Build the shelf again after a change to one game, staying on that game, its old picture shown until the new one is ready. */
    fun refreshKeeping(g: Game) {
        val old = items.associate { (it.game?.let { gg -> gg.system + "/" + gg.id } ?: "") to it.key }
        library.reload()
        rebuild()
        items.indexOfFirst { it.game?.system == g.system && it.game.id == g.id }.takeIf { it >= 0 }?.let { sel = it; pos = it.toFloat() }
        keepKey.clear()
        items.forEachIndexed { i, it -> it.game?.let { gg -> old[gg.system + "/" + gg.id]?.takeIf { k -> k != it.key }?.let { k -> keepKey[i] = k } } }
    }

    fun toggleFavorite(i: Int) {
        val g = items.getOrNull(i)?.game ?: return
        library.setFavorite(g, !g.favorite, File(data.root, "backups/gamelists"))
        note = tr(if (g.favorite) "ui.removed_from_favorites" else "ui.added_to_favorites"); noteUntil = nowMs() + 1800
        refreshKeeping(g)
    }

    /** Fragile's draw_wipe: three soft white bands sweep left to right over the cart. */
    fun drawShine(x: Float, y: Float, w: Float, h: Float): Boolean {
        val t = ((nowMs() - shineStart) / (SHINE_MS * slowMo)).toFloat().coerceIn(0f, 1f)
        if (t >= 1f) return false
        fun ease(v: Float) = v * v * v * (v * (v * 6f - 15f) + 10f)
        val band = w * 0.16f; val inset = h * 0.06f
        val centre = x - band + (w + 2 * band) * ease(t)
        val fade = min(1f - t, t * 4f).coerceIn(0f, 1f)
        for ((k, alpha) in listOf(-1f to 0.10f, 0f to 0.28f, 1f to 0.10f)) {
            val l = max(centre + k * band / 3 - band / 6, x + inset); val r = min(centre + k * band / 3 + band / 6, x + w - inset)
            if (r > l) gfx.rect(l, y + inset, r - l, h - 2 * inset, ((alpha * fade * 255).toInt() shl 24) or 0xffffff)
        }
        return true
    }

    /** All favourites, for the Favorites shelf at the head of the systems shelf. */
    fun favoriteGames(): List<Game> = library.systems().flatMap { s -> library.games(s.def.name).orEmpty().filter { it.favorite } }.sortedBy { it.sortName.lowercase() }

    fun clearBare() { bareTex?.let { gfx.delete(it.second) }; bareTex = null; if (tear == null) { tearWanted = null; tearBusy = false } }

    /** A wrapped cart's bare picture and its film alone, drawn ahead of A (about half a second of work here). */
    class TearArt(val key: String, val bare: Image, val film: Image, val seed: Long)
    @kotlin.concurrent.Volatile var tearArt: TearArt? = null
    /** The key being drawn now (main thread only). */
    var tearArtFor: String? = null
    /** Waiting for that drawing to start the tear: index and game. */
    var tearWanted: Pair<Int, Game>? = null

    private fun drawTearArt(g: Game, look: Look): TearArt? = try {
        val stem = File(g.id).nameWithoutExtension
        val seed = ShelfLife.seedOf(stem)
        val base = baseCart(g)
        val disc = ShellArt.shellFor(g.system).first == "disc"
        // under the film: no dust (it settled on the film) and no wear yet; a disc keeps the case's canvas
        // so the bare disc and the case + film torn off it line up exactly
        val bare = if (disc) ShelfLook.caseCanvas(base.toFace()).also { f ->
            ShelfLook.apply(f, Look(false, 0, look.wear, look.heart), seed, null, Money.of(stem), { w, h, t, px -> CartText.priceCoverage(fonts, w, h, t, px) }, jewel = true)
        }.toImage() else makeCart(g, Look(false, 0, look.wear, look.heart))!!
        val film = ShelfLook.filmOf(if (disc) ShelfLook.caseCanvas(base.toFace()) else base.toFace(), seed, Money.of(stem),
            { w, h, t, px -> CartText.priceCoverage(fonts, w, h, t, px) }, jewel = disc).toImage()
        TearArt("", bare, film, seed)
    } catch (e: Throwable) { Log.i("tear: $e"); null }

    /** Draw the tear art for a cart on the background worker; when A is waiting for it, the tear starts. */
    private fun prepareTear(key: String, g: Game, look: Look) {
        if (tearArtFor == key || tearArt?.key == key) return
        tearArtFor = key
        background.executeAfter(0L) {
            val a = drawTearArt(g, look)
            post {
                if (tearArtFor == key) tearArtFor = null
                tearArt = a?.let { TearArt(key, it.bare, it.film, it.seed) }
                tearWanted?.let { (i, wg) -> if (items.getOrNull(i)?.key == key) { tearWanted = null; beginTear(i, wg) } }
            }
        }
    }

    /** While a wrapped cart sits selected, its tear is made ready, so A starts it at once. */
    fun prepareSelectedTear() {
        if (system == null || seat != null || tear != null || tearArtFor != null) return
        val item = items.getOrNull(sel) ?: return
        val g = item.game ?: return
        if (item.look.wrap && tearArt?.key != item.key) prepareTear(item.key, g, item.look)
    }

    /** A wrapped cart: tear as soon as its art is ready (normally already). */
    fun startTear(index: Int, g: Game, look: Look) {
        tearBusy = true
        val key = items.getOrNull(index)?.key ?: ""
        if (tearArt?.key == key) { beginTear(index, g); return }
        tearWanted = index to g
        prepareTear(key, g, look)
    }

    private fun beginTear(index: Int, g: Game) {
        val a = tearArt?.takeIf { it.key == items.getOrNull(index)?.key }
        if (a == null) { tearBusy = false; seat = Seat(index, nowMs(), true, g); return }
        tearArt = null
        sounds.play(Sounds.Sfx.WRAP_TEAR)
        tear = Tear(index, gfx.texture(a.bare), gfx.texture(a.film), a.seed, nowMs(), g)
    }

    private val tearQuads = FloatArray(TEAR_STRIPS * 16)

    /** Draws the film over the cart at x, y, w, h; true while it is still going. */
    fun drawTear(t: Tear, x: Float, y: Float, w: Float, h: Float): Boolean {
        val u = ((nowMs() - t.start) / (TEAR_MS * slowMo)).toFloat().coerceIn(0f, 1f)
        fun ease(v: Float) = v * v * v * (v * (v * 6f - 15f) + 10f)
        fun jag(i: Int): Float {
            val n = t.seed.rotateLeft(i * 7) xor (i.toLong() * -0x61c8864680b583ebL)
            return 0.5f + ((n ushr 20) % 1000L) / 1000f * 0.10f - 0.05f
        }
        val open = ease(min(u / 0.75f, 1f))
        val away = ease(((u - 0.2f) / 0.8f).coerceIn(0f, 1f))
        val alpha = (1f - ((u - 0.45f) / 0.55f).coerceIn(0f, 1f).let { it * it }).coerceIn(0f, 1f)
        for (side in floatArrayOf(-1f, 1f)) {
            // this half: strip by strip from its outer edge to the jagged seam, turned about its bottom corner, then moved off
            val px = if (side < 0) x else x + w; val py = y + h
            val a = side * open * 0.62f
            val ca = cos(a); val sa = sin(a)
            val dx = side * away * w * 0.22f; val dy = away * away * h * 0.10f
            var k = 0
            for (i in 0 until TEAR_STRIPS) {
                val seam = x + w * jag(i)
                val x0 = min(px, seam); val x1 = max(px, seam)
                val y0 = y + h * i / TEAR_STRIPS; val y1 = y + h * (i + 1) / TEAR_STRIPS
                for ((c, pt) in listOf(x0 to y0, x1 to y0, x0 to y1, x1 to y1).withIndex()) {
                    val (qx, qy) = pt
                    val o = k * 16 + c * 4
                    tearQuads[o] = px + (qx - px) * ca - (qy - py) * sa + dx
                    tearQuads[o + 1] = py + (qx - px) * sa + (qy - py) * ca + dy
                    tearQuads[o + 2] = (qx - x) / w; tearQuads[o + 3] = (qy - y) / h
                }
                k++
            }
            gfx.quads(t.film, tearQuads, k, alpha)
        }
        return u < 1f
    }

    /** `t` at x, y, w, h turned by `deg` degrees about its centre (a disc going into the slot). */
    private val spinQuad = FloatArray(16)
    fun drawTurned(t: Gfx.Texture, x: Float, y: Float, w: Float, h: Float, deg: Float) {
        val a = deg * (PI.toFloat() / 180f); val ca = cos(a); val sa = sin(a)
        val cx = x + w / 2; val cy = y + h / 2
        for ((c, pt) in listOf(x to y, x + w to y, x to y + h, x + w to y + h).withIndex()) {
            val (qx, qy) = pt
            spinQuad[c * 4] = cx + (qx - cx) * ca - (qy - cy) * sa
            spinQuad[c * 4 + 1] = cy + (qx - cx) * sa + (qy - cy) * ca
            spinQuad[c * 4 + 2] = if (c % 2 == 0) 0f else 1f; spinQuad[c * 4 + 3] = if (c < 2) 0f else 1f
        }
        gfx.quads(t, spinQuad, 1)
    }

    /** The emulators This system > Emulator offers (installed, labelled, in ES-DE's order); empty on BaseOS (cores are per game there). */
    fun systemEmulators(sys: String): List<String> {
        if (Platform.name == "BaseOS") return emptyList()
        val installed = retroArch.cores(sys).toSet()
        return library.systemDefs()[sys]?.commands?.mapNotNull { it.label?.takeIf { l -> l.isNotBlank() && l in installed } }?.distinct().orEmpty()
    }

    /** This system > Emulator (desktop, as Android): "Follow ES-DE (its choice)" or an installed emulator, kept in IMadeDis's own file. */
    fun systemEmulatorRow(sys: String): MenuItem? {
        val labels = systemEmulators(sys)
        if (labels.isEmpty()) return null
        val esdeChoice = library.esdeSystemEmulator(sys) ?: library.systemDefs()[sys]?.commands?.firstOrNull()?.label
        val own = library.ownSystemEmulator(sys)
        return MenuItem(tr("ui.emulator"), tr("ui.system_emulator_note"),
            values = listOf(tr("ui.follow_es_de") + (esdeChoice?.let { " ($it)" } ?: "")) + labels,
            index = own?.let { labels.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0, id = "sysEmu")
    }

    /** Display > System pictures: "consoles" or "carts" (the name on the system's cart). Until set: BaseOS consoles;
     *  desktop follows ES-DE's theme variant, as Android. */
    override fun consolesMode(): Boolean {
        val s = data.settings()
        if (s.has("systemArt")) return s.optString("systemArt") != "carts"
        return Platform.name == "BaseOS" || esde.setting("ThemeVariant") == "consoles"
    }

    /** A system's console picture: the user's, the ES-DE theme's, a scraped one, else none (Consoles.picture). */
    fun consolePicture(theme: String): File? = consoles.picture(theme)

    /** A system's picture: the user's console picture (IMadeDis Web > Consoles), else its name on its cart. */
    fun systemPicture(system: String, fullName: String, pic: File?): Image =
        pic?.let { f -> Image.decode(f.readBytes(), 600)?.let { fitTo600(it) } } ?: CartArt.nameCart(assets, fonts, system, fullName)

    override fun cartImage(g: Game?, plain: Boolean, system: String?): Image? {
        if (g == null) {
            val s = library.systemDefs()[system ?: return null] ?: return null
            return systemPicture(s.name, s.fullName, null)
        }
        val look = if (plain) Look() else shelfStore.look(g)
        return makeCart(g, look)
    }

    override fun boardImage(g: Game): Image? {
        val secs = shelfStore.read { it.kept(g).seconds }
        return CartArt.board(assets, fonts, g.system, ShelfLook.cleanLabel(g.name), if (secs > 0) ShelfLife.stickerTimeText(secs) else null,
            ShelfLife.seedOf(File(g.id).nameWithoutExtension))
    }

    /** From IMadeDis Web's thread: the shelf shows the change on the main loop. */
    /** About > Make a bug report: the text (also IMadeDis Web's download). */
    override fun bugReport(): String {
        val f = Platform.reportFacts()
        val extra = f.drop(2) + listOf("Screen" to "${screen.pixelW}x${screen.pixelH} (layout ${W}x${H})", "Language" to Tr.lang)
        val games = try {
            BugReport.GamesShape(esde.romsDir?.path, library.shelves().filter { it.gameCount > 0 }.map { it.def.name to it.gameCount }, esde.root.exists())
        } catch (e: Exception) { BugReport.GamesShape("(could not read: ${e.message})", emptyList(), esde.root.exists()) }
        return BugReport.make(BugReport.Facts(VERSION, f.getOrNull(0)?.second ?: Platform.name, f.getOrNull(1)?.second ?: "unknown", extra),
            data, games, BugReport.readLog(File(Platform.logPath)), listOfNotNull(dev.imadedis.io.env("HOME")))
    }

    /** Where the last report went (IMadeDis/bug-reports/...), shown on the About row. */
    @kotlin.concurrent.Volatile var bugReportSaved: String? = null
    private var bugReportBusy = false

    fun makeBugReport() {
        if (bugReportBusy) return
        bugReportBusy = true
        toast(tr("ui.bug_report_making"))
        dev.imadedis.io.startThread("bug-report") {
            val result = try {
                val f = BugReport.save(data, bugReport())
                Log.i("bug report made: ${f.name}")
                Result.success(f.path.removePrefix(storage.path).trimStart('/'))
            } catch (e: Exception) { Result.failure(e) }
            post {
                bugReportBusy = false
                result.onSuccess { bugReportSaved = it; toast(tr("ui.bug_report_saved", "path" to it)) }
                    .onFailure { toast(tr("ui.bug_report_failed", "reason" to (it.message ?: "?"))) }
                if (menu?.items?.any { it.id == "bugReport" } == true) refreshPage()
            }
        }
    }

    // ------------------------------------------------------------------ updates
    /** About > Check for updates' note: the outcome of the last check. */
    @kotlin.concurrent.Volatile var updateStatus: String? = null
    @kotlin.concurrent.Volatile var updateFound: Updates.Found? = null
    private var updateBusy = false
    private var updateFromPage = false
    private var updatesAsked = false

    private fun updateAsset(r: Updates.Release) = r.assets.firstOrNull { it.name.endsWith(Platform.updateSuffix) }
    private fun updateHttp() = Https("IMadeDis/$VERSION (${Platform.name})")

    /** After the first frame (and after a game): the one-time question, or the daily check when it's due. */
    fun afterStartUpdates() {
        dev.imadedis.io.env("IMADEDIS_UPDATE_URL")?.let { Updates.apiUrl = it } // tests: a stand-in server
        if (menu != null || keyboard != null) return
        val st = data.settings()
        if (Updates.notAsked(st)) {
            if (updatesAsked) return // once a run (B leaves it unanswered until the next start)
            updatesAsked = true
            menu = Menu(tr("ui.updates_ask_title"), listOf(MenuItem(tr("ui.updates_ask_yes"), id = "updAskYes"), MenuItem(tr("ui.updates_ask_no"), id = "updAskNo")),
                tr("ui.updates_auto_note") + "\n" + tr("ui.updates_ask_later"), tag = "updateAsk", back = { menu = null })
        } else if (Updates.due(st)) checkUpdates(manual = false)
    }

    fun checkUpdates(manual: Boolean) {
        if (updateBusy) return
        updateBusy = true
        if (manual) { updateStatus = tr("ui.updates_checking"); refreshPage() }
        dev.imadedis.io.startThread("update-check") {
            val r = Updates.check(updateHttp(), data, VERSION, ::updateAsset)
            post {
                updateBusy = false
                val f = r.found
                updateFound = f
                updateStatus = when {
                    r.error != null -> tr("ui.updates_failed", "reason" to r.error)
                    f != null -> tr("ui.updates_available", "version" to f.release.version)
                    else -> tr("ui.updates_none", "version" to VERSION)
                }
                Log.i("update check: ${r.error ?: f?.release?.version ?: "none"}")
                if (manual) {
                    if (f != null) { saveSel(); offerUpdate(f, fromPage = true) } else if (menu?.tag?.startsWith("page:") == true) refreshPage()
                } else if (f != null && !Updates.skipped(data.settings(), f.release.version) && menu == null && keyboard == null && !gameRunning) offerUpdate(f, fromPage = false)
            }
        }
    }

    private fun updateBack() { if (updateFromPage) showTop() else menu = null }

    private fun offerUpdate(f: Updates.Found, fromPage: Boolean) {
        updateFromPage = fromPage
        val kind = if (f.release.prerelease) tr("ui.updates_experimental") else tr("ui.updates_stable")
        val canHere = Platform.updateDir() != null
        val items = listOfNotNull(
            if (canHere) MenuItem(tr("ui.updates_install"), "${f.asset.size / 1_048_576 + 1} MB", id = "updInstall") else null,
            MenuItem(tr("ui.updates_later"), id = "updLater"),
            MenuItem(tr("ui.updates_skip"), id = "updSkip"),
        )
        val foot = listOfNotNull("$kind · ${tr("ui.updates_you_have", "version" to VERSION)}", Updates.shortNotes(f.release.notes, 4).takeIf { it.isNotBlank() },
            if (canHere) null else tr("ui.updates_cant_install_here", "url" to Updates.PAGE.removePrefix("https://"))).joinToString("\n")
        menu = Menu(tr("ui.updates_available", "version" to f.release.version), items, foot, tag = "updateOffer", back = ::updateBack)
    }

    private fun installUpdate(f: Updates.Found) {
        val dir = Platform.updateDir() ?: run { toast(tr("ui.updates_cant_install_here", "url" to Updates.PAGE.removePrefix("https://"))); return }
        menu = null
        note = tr("ui.updates_downloading", "version" to f.release.version); noteUntil = nowMs() + 600_000; dirty = true
        dev.imadedis.io.startThread("update-install") {
            val d = Updates.download(updateHttp(), f, dir, BuildConfig.UPDATE_KEY, requireSignature = true)
            val file = d.file
            if (file == null) { Log.i("update ${f.release.version} not installed: ${d.error}"); post { note = tr("ui.updates_download_failed", "reason" to (d.error ?: "?")); noteUntil = nowMs() + 8000; dirty = true }; return@startThread }
            post { note = tr("ui.updates_installing"); noteUntil = nowMs() + 600_000; dirty = true }
            val err = Platform.installUpdate(file)
            post {
                if (err != null) { Log.i("update ${f.release.version} not installed: $err"); note = tr("ui.updates_download_failed", "reason" to err); noteUntil = nowMs() + 8000; dirty = true; return@post }
                Log.i("update ${f.release.version} installed: starting it")
                try { beforeExit() } catch (_: Exception) {}
                web.stop(); sounds.stop()
                Platform.restartUpdated()
            }
        }
    }

    override fun changed() = post { library.reload(); wallName = null; slotsVersion++; rebuild(); updateWall() }

    /** Cart photos can be large; Shelf Life works at about Fragile's 360 px. */
    fun fitTo600(img: Image): Image {
        val k = 360f / max(img.w, img.h)
        return if (k >= 1f) img else Scale.to(img, max(1, (img.w * k).toInt()), max(1, (img.h * k).toInt()))
    }

    // ------------------------------------------------------------------ input
    fun move(d: Int) {
        if (items.isEmpty()) return
        val n = sel + d
        sel = if (wrap && items.size >= 3) ((n % items.size) + items.size) % items.size else n.coerceIn(0, items.size - 1)
        if (wrap && items.size >= 3) {
            // keep pos continuous across the wrap
            if (abs(sel - pos) > items.size / 2f) pos += if (sel < pos) -items.size else items.size
        }
    }

    fun press(b: Input.Button) {
        dirty = true
        lastInputAt = nowMs()
        // dark after being left alone: any button wakes it (and does nothing else)
        if (idleDozed && dozing) { idleDozed = false; wake(); return }
        saver.input()
        if (saver.active) { saver.key(b); return }
        if (b == Input.Button.POWER) { if (dozing) wake() else doze(); return }
        if (dozing) return // asleep: only Power (or opening the lid) wakes it
        if (seat?.inserting == true) return // the cart is going in
        keyboard?.let { it.key(b); return }
        // Start held: up / down change the brightness (as on Android); Start alone opens the Start Menu when let go
        if (startHeldAt >= 0 && (b == Input.Button.UP || b == Input.Button.DOWN)) { brightnessStep(if (b == Input.Button.UP) 1 else -1); return }
        qr?.let { gfx.delete(it); qr = null; return }
        menu?.let { menuKey(it, b); return }
        manualView?.let { m -> m.key(b) { m.release(); manualView = null }; return }
        info?.let { v -> if (!infoClosing) v.key(b, close = { closeInfo() }, manual = { openManual(v.game) }); return }
        // the cart is turned over: B / Select turn it back; anything that moves turns it back at once
        if (backOpen && (b == Input.Button.B || b == Input.Button.SELECT)) { closeBack(); return }
        if (backIndex >= 0 && b != Input.Button.VOL_UP && b != Input.Button.VOL_DOWN) closeBackNow()
        when (b) {
            Input.Button.MENU -> { startMenu(); return }
            Input.Button.START -> { startHeldAt = nowMs(); startUsed = false; return }
            Input.Button.SELECT -> when (data.settings().optString("selectButton", "back")) {
                "companion" -> openAlone("web") // Controls > Select button: IMadeDis Web
                "none" -> {}
                else -> if (system != null) { if (turnOverInfo()) openInfo(sel, flip = true) else openBack(sel) }
            }
            Input.Button.X -> if (system != null) gameMenu(sel) else openAlone("shelf")
            Input.Button.Y -> if (system != null) toggleFavorite(sel)
            // shelf: left/right move, up/down by letter, L2/R2 by 10; grid: the d-pad in two directions, L2/R2 by letter;
            // list: up/down move, left/right by letter, L2/R2 by 10
            Input.Button.LEFT, Input.Button.RIGHT -> { val d = if (b == Input.Button.LEFT) -1 else 1; if (layout == ShelfLayout.LIST) letterJump(d) else move(d) }
            Input.Button.L2, Input.Button.R2 -> { val d = if (b == Input.Button.L2) -1 else 1; if (layout == ShelfLayout.GRID) letterJump(d) else move(d * 10) }
            Input.Button.UP, Input.Button.DOWN -> {
                val up = b == Input.Button.UP
                when (layout) {
                    ShelfLayout.GRID -> { val t = sel + (if (up) -gridCols() else gridCols()); if (t in items.indices) { sel = t; pos = t.toFloat() } }
                    ShelfLayout.LIST -> move(if (up) -1 else 1)
                    else -> if (data.settings().optBoolean("letterJump", true)) letterJump(if (up) 1 else -1)
                }
            }
            Input.Button.L1, Input.Button.R1 -> {
                val d = if (b == Input.Button.L1) -1 else 1
                val cur = system
                if (cur == null) move(d * 5)
                else {
                    val i = systems.indexOfFirst { it.first == cur }
                    if (i >= 0 && systems.size > 1) {
                        val n = if (wrap) (i + d + systems.size) % systems.size else (i + d).coerceIn(0, systems.size - 1)
                        if (n != i) { systemSel[cur] = sel; openSystem(systems[n].first) }
                    }
                }
            }
            Input.Button.A -> {
                if (system == null) systems.getOrNull(sel)?.let { systemSel[null] = sel; openSystem(it.first) }
                else if (seat == null && !tearBusy) items.getOrNull(sel)?.let { item ->
                    val g = item.game ?: return@let
                    // a wrapped cart loses its film first (a fresh look: the shelf may be older than a switch)
                    val look = try { shelfStore.look(g) } catch (_: Exception) { item.look }
                    if (look.wrap) startTear(sel, g, look) else seat = Seat(sel, nowMs(), true, g)
                }
            }
            Input.Button.B -> when {
                canWipe(sel) -> { bHeldAt = nowMs(); bIndex = sel; bKeyboard = b in input.fromKeyboard } // decided on release (short = back) or after the hold
                system != null -> { systemSel[system] = sel; showSystems() }
                // Esc on the systems shelf (nothing to go back to): the Start Menu with Exit, as a right-click there
                b in input.fromKeyboard -> startMenu()
                else -> {}
            }
            Input.Button.VOL_UP, Input.Button.VOL_DOWN -> {
                val v = volume.step(if (b == Input.Button.VOL_UP) 1 else -1)
                note = "${tr("ui.volume")}  $v"; noteUntil = nowMs() + 1500
            }
            else -> {}
        }
    }

    /** Start went down on the shelf (-1 = not held), and whether up / down used it for the brightness. */
    var startHeldAt = -1.0
    var startUsed = false
    fun releaseStart() {
        if (startHeldAt < 0) return
        startHeldAt = -1.0
        if (!startUsed && menu == null) startMenu()
    }
    fun brightnessStep(d: Int) {
        startUsed = true
        val cur = device.brightness()
        if (cur <= 0) return
        val v = (cur + d).coerceIn(1, 9)
        data.updateSettings { it.put("brightness", v) }
        device.setBacklight(v)
        note = "${tr("ui.brightness")}  " + "|".repeat(v) + "  $v/9"; noteUntil = nowMs() + 1500; dirty = true
    }

    /** B let go: a short press (no wipe yet) goes back to the systems shelf. */
    /** The B press being timed for a wipe came from a keyboard key (Esc): short on the systems shelf = Start Menu. */
    var bKeyboard = false
    fun releaseB() {
        if (bHeldAt < 0) return
        bHeldAt = -1.0
        if (system != null) { systemSel[system] = sel; showSystems(); dirty = true }
        else if (bKeyboard && menu == null) startMenu()
    }

    /** Selects item i (a click): on a looping shelf the short way round. */
    fun selectIndex(i: Int) {
        if (i !in items.indices || i == sel) return
        if (layout == ShelfLayout.SHELF) {
            var d = i - sel
            if (wrap && items.size >= 3) { val n = items.size; d = ((d % n) + n) % n; if (d > n / 2) d -= n }
            move(d)
        } else { sel = i; pos = i.toFloat() }
    }

    // ------------------------------------------------------------------ mouse and touch (desktop)
    /** Where the last frame drew each cart, list row and keyboard key (x, y, w, h), for clicks. Later = on top. */
    val cartHits = ArrayList<Pair<Int, FloatArray>>()
    val rowHits = ArrayList<Pair<Int, FloatArray>>()
    val keyHits = ArrayList<Pair<Pair<Int, Int>, FloatArray>>()
    private fun FloatArray.has(x: Float, y: Float) = x >= this[0] && y >= this[1] && x < this[0] + this[2] && y < this[1] + this[3]
    /** Right button held on the systems shelf over a dusty console: a short click opens the Start Menu instead of nothing. */
    var rightOnSystems = false

    /**
     * Mouse: left click selects a cart (or menu row), a click on the selected one plays it / chooses it;
     * the wheel moves; right click is B (hold it on a dusty cart to wipe; on the systems shelf it opens
     * the Start Menu); middle click is X (game menu); the side buttons are L1 / R1. Touch taps are left
     * clicks. Menus follow the pointer.
     */
    fun pointer(p: Pointer) {
        val k = p.kind
        saver.input()
        if (saver.active) { if (k != Pointer.Kind.LEFT_UP && k != Pointer.Kind.RIGHT_UP) { saver.key(Input.Button.B); dirty = true }; return }
        if (k == Pointer.Kind.MOVE) {
            if (p.touch) return
            menu?.let { m -> menuView.rowAt(p.x, p.y)?.let { r -> if (r != m.sel) { m.sel = r; dirty = true } } }
            return
        }
        if (captureUntil >= 0) { if (k != Pointer.Kind.LEFT_UP && k != Pointer.Kind.RIGHT_UP) input.keys?.cancelCapture(); return }
        dirty = true
        if (k == Pointer.Kind.RIGHT_UP) {
            val short = bHeldAt >= 0
            releaseB()
            if (short && rightOnSystems && system == null && menu == null) startMenu()
            rightOnSystems = false
            return
        }
        if (k == Pointer.Kind.LEFT_UP) return
        if (dozing || seat?.inserting == true) return
        val up = p.wheel > 0
        keyboard?.let { kb ->
            when (k) {
                Pointer.Kind.LEFT -> keyHits.lastOrNull { it.second.has(p.x, p.y) }?.let { (rc, _) -> kb.row = rc.first; kb.col = rc.second; press(Input.Button.A) }
                Pointer.Kind.RIGHT -> press(Input.Button.B)
                else -> {}
            }
            return
        }
        if (qr != null) { if (k != Pointer.Kind.WHEEL) press(Input.Button.B); return }
        menu?.let { m ->
            when (k) {
                Pointer.Kind.WHEEL -> press(if (up) Input.Button.UP else Input.Button.DOWN)
                Pointer.Kind.LEFT -> {
                    val r = menuView.rowAt(p.x, p.y)
                    if (r == null) { if (!menuView.inPanel(p.x, p.y)) press(Input.Button.B) }
                    else {
                        m.sel = r
                        val step = if (m.items[r].values != null) menuView.valueStep(p.x) else null
                        press(when (step) { -1 -> Input.Button.LEFT; 1 -> Input.Button.RIGHT; else -> Input.Button.A })
                    }
                }
                Pointer.Kind.RIGHT -> press(Input.Button.B)
                else -> {}
            }
            return
        }
        manualView?.let {
            when (k) {
                Pointer.Kind.WHEEL -> press(if (up) Input.Button.UP else Input.Button.DOWN)
                Pointer.Kind.LEFT -> press(if (p.x < W / 3f) Input.Button.LEFT else if (p.x > W * 2f / 3f) Input.Button.RIGHT else Input.Button.A)
                Pointer.Kind.RIGHT -> press(Input.Button.B)
                else -> {}
            }
            return
        }
        info?.let {
            when (k) {
                Pointer.Kind.WHEEL -> press(if (up) Input.Button.UP else Input.Button.DOWN)
                // on the panel: the next picture; beside it: close
                Pointer.Kind.LEFT -> press(if (p.x >= W * 0.42f) Input.Button.RIGHT else Input.Button.B)
                Pointer.Kind.RIGHT -> press(Input.Button.B)
                Pointer.Kind.MIDDLE -> press(Input.Button.A)
                else -> {}
            }
            return
        }
        when (k) {
            Pointer.Kind.WHEEL -> repeat(min(abs(p.wheel), 3)) {
                press(if (layout == ShelfLayout.SHELF) (if (up) Input.Button.LEFT else Input.Button.RIGHT) else (if (up) Input.Button.UP else Input.Button.DOWN))
            }
            Pointer.Kind.LEFT -> {
                if (backIndex >= 0) { press(Input.Button.B); return }
                val hit = rowHits.lastOrNull { it.second.has(p.x, p.y) }?.first ?: cartHits.lastOrNull { it.second.has(p.x, p.y) }?.first ?: return
                if (hit == ring(sel, items.size.coerceAtLeast(1))) press(Input.Button.A) else selectIndex(hit)
            }
            Pointer.Kind.RIGHT -> if (system == null && backIndex < 0) {
                if (canWipe(sel)) { rightOnSystems = true; press(Input.Button.B) } else startMenu()
            } else press(Input.Button.B)
            Pointer.Kind.MIDDLE -> press(Input.Button.X)
            Pointer.Kind.BACK -> press(Input.Button.L1)
            Pointer.Kind.FORWARD -> press(Input.Button.R1)
            else -> {}
        }
    }

    // ------------------------------------------------------------------ keyboard keys (desktop: Controls > Keyboard keys)
    /** Waiting for a key (Keyboard keys page) until this time; -1 = not waiting. */
    var captureUntil = -1.0
    /** Buttons that must keep a key, or a keyboard-only user could get stuck. */
    val essential = setOf(Input.Button.UP, Input.Button.DOWN, Input.Button.LEFT, Input.Button.RIGHT, Input.Button.A, Input.Button.B, Input.Button.START)
    fun buttonLabel(b: Input.Button) = tr("ui.btn_${b.name.lowercase()}")

    fun loadKeys() {
        val km = input.keys ?: return
        val o = data.settings().optJSONObject("keyboardKeys") ?: return
        val map = HashMap<Input.Button, List<String>>()
        for (b in km.buttons) o.optJSONArray(b.name)?.let { a -> map[b] = (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() } }
        km.use(map)
    }

    fun saveKeys(km: KeyMap) {
        val d = km.defaults()
        val o = dev.imadedis.json.JSONObject()
        for ((b, ks) in km.current()) if (ks != d[b]) o.put(b.name, dev.imadedis.json.JSONArray(ks))
        data.updateSettings { if (o.length() == 0) it.remove("keyboardKeys") else it.put("keyboardKeys", o) }
    }

    fun keysMenu(sel: Int = 0, foot: String? = null): Menu? {
        val km = input.keys ?: return null
        val cur = km.current()
        val rows = km.buttons.map { b -> MenuItem(buttonLabel(b), note = cur[b].orEmpty().joinToString(", ").ifEmpty { tr("ui.no_key") }, id = "key:${b.name}") } +
            MenuItem(tr("ui.keys_reset"), id = "keysReset")
        return Menu(tr("ui.keyboard_keys"), rows, foot = foot ?: tr("ui.keyboard_keys_foot"), sel = sel, tag = "page:keys", back = ::backPage).also { nm -> menu?.takeIf { it.tag == "page:keys" }?.let { nm.top = it.top } } // the same rows stay in view
    }

    /** A on a key row: the next key replaces that button's keys (X: is added to them). */
    fun startCapture(b: Input.Button, add: Boolean, row: Int) {
        val km = input.keys ?: return
        menu = keysMenu(row, tr("ui.press_a_key_for", "button" to buttonLabel(b)))
        captureUntil = nowMs() + 5000
        km.capture { name -> captureUntil = -1.0; post { keyChosen(b, add, row, name) } }
    }

    fun keyChosen(b: Input.Button, add: Boolean, row: Int, name: String?) {
        val km = input.keys ?: return
        if (name == null) { menu = keysMenu(row); return }
        val cur = km.current().mapValues { it.value.toMutableList() }.toMutableMap()
        // the key leaves any other button; refused when it is the last key of a button nobody can do without
        cur.entries.firstOrNull { (o, ks) -> o != b && o in essential && ks == listOf(name) }?.let { (o, _) ->
            menu = keysMenu(row, tr("ui.key_only_one", "key" to name, "button" to buttonLabel(o))); return
        }
        for ((o, ks) in cur) if (o != b) ks.remove(name)
        val mine = cur.getOrPut(b) { mutableListOf() }
        if (add) { mine.remove(name); mine += name } else { mine.clear(); mine += name }
        km.use(cur); saveKeys(km)
        Log.i("keyboard: ${b.name} = $mine")
        menu = keysMenu(row)
    }

    fun letterJump(dir: Int) { LetterJump.target(groups, sel, dir, wrap && items.size >= 3)?.let { sel = it; if (layout != ShelfLayout.SHELF) pos = it.toFloat() } }

    fun doze() { if (dozing) return; dozing = true; device.setBacklight(0); sounds.hold(false); Log.i("doze") }
    fun wake() { if (!dozing) return; dozing = false; device.setBacklight(device.brightness()); sounds.hold(true); dirty = true; Log.i("wake") }

    var lastInputAt = nowMs()
    var idleDozed = false
    /**
     * Left alone (BaseOS; System > Nothing pressed: power off after): no button for the set minutes
     * -> the screen goes dark (any button wakes it); a minute more -> it powers off, as a closed lid
     * does. Dark by the Power button counts too. Not while a cart is going in, the lid is closed (the
     * lid's own timer), the scraper runs or IMadeDis Web was used in the last minutes.
     */
    fun checkIdle() {
        if (Platform.name != "BaseOS" || lidClosedAt >= 0) return
        val min = idleOffMinutes(data.settings())
        if (min <= 0) return
        val now = nowMs()
        if (seat != null || scraper.status.running || now - web.lastRequestAt < min * 60_000.0) { lastInputAt = maxOf(lastInputAt, now - 1); return }
        val idle = now - lastInputAt
        if (!dozing && idle >= min * 60_000.0) { idleDozed = true; doze(); Log.i("left alone $min min: dark") }
        else if (dozing && idle >= (min + 1) * 60_000.0) { Log.i("left alone: power off"); sounds.hold(true); device.powerOff(sounds) }
    }

    /** Every half second: the lid. Closed dozes; closed past the set minutes (plus a minute) powers off. */
    fun checkLid() {
        val closed = device.lidClosed()
        if (closed) {
            if (lidClosedAt < 0) { lidClosedAt = nowMs(); doze() }
            else if (nowMs() - lidClosedAt >= (device.lidOffMinutes() * 60 + 60) * 1000.0) { sounds.hold(true); device.powerOff(sounds) }
        } else if (lidClosedAt >= 0) { lidClosedAt = -1.0; lastInputAt = nowMs(); idleDozed = false; wake() }
    }

    // ------------------------------------------------------------------ Start Menu (M)
    /** The languages offered: Japanese and Chinese when their font (Noto Sans CJK, assets/fonts) is on the card. */
    val languages = listOf("en", "es", "pt-BR", "de", "ru") + (if (fonts.hasCjk) listOf("ja", "zh-CN") else emptyList())
    fun languageName(code: String) = Tr.languageName(code)
    val HOLDS = listOf(0, 500, 1000, 2000)

    // ------------------------------------------------------------------ Start Menu (the shared layout: MenuLayout / MenuTree)
    val build = if (Platform.name == "BaseOS") MenuTree.BASEOS else MenuTree.DESKTOP
    var menuLayout = MenuLayout.default()
    /** A Start Menu page on the way in, with the row it had chosen (B goes back down this list). */
    class Frame(val id: String, var sel: Int)
    val pageStack = ArrayList<Frame>()

    fun startMenu(select: Int = 0) {
        menuLayout = MenuLayout.load(data)
        pageStack.clear(); pageStack += Frame(MenuTree.START, select); showTop()
    }
    /** Opens a page from the one showing (or from the Start Menu when none is). */
    fun openPage(id: String) {
        if (pageStack.isEmpty()) { menuLayout = MenuLayout.load(data); pageStack += Frame(MenuTree.START, 0) }
        saveSel(); pageStack += Frame(id, 0); showTop()
    }
    /** A page opened straight from the shelf (X on the systems shelf, Select, no games folder): B closes it. */
    fun openAlone(id: String) { menuLayout = MenuLayout.load(data); pageStack.clear(); pageStack += Frame(id, 0); showTop() }
    private fun saveSel() { val f = pageStack.lastOrNull() ?: return; val m = menu ?: return; if (m.tag == "page:" + f.id) f.sel = m.sel }
    /** The page showing, built again (a value changed what it shows). */
    fun refreshPage() { saveSel(); showTop() }
    fun backPage() { pageStack.removeLastOrNull(); showTop() }
    /** Shows the top page again (after a dialog: confirm, keyboard, folder browser), on its row. */
    fun showTop() {
        while (true) {
            val f = pageStack.lastOrNull() ?: run { menu = null; return }
            val keepTop = menu?.takeIf { it.tag == "page:" + f.id }?.top
            val m = buildPage(f.id)
            if (m == null) { pageStack.removeAt(pageStack.size - 1); continue }
            m.sel = f.sel.coerceIn(0, max(0, m.items.size - 1)); keepTop?.let { m.top = it }
            menu = m; return
        }
    }

    fun pageTitle(id: String): String {
        menuLayout.page(id)?.title?.let { return it }
        if (id == "here") return tr("ui.this_system", "system" to (hereName() ?: ""))
        val t = MenuTree.pageById[id]?.title ?: return id
        return if (t.startsWith("=")) t.substring(1) else tr(t)
    }
    private fun hereName(): String? = system?.takeIf { it != FAV }?.let { n -> systems.firstOrNull { it.first == n }?.second ?: n }

    /** Whether a page shows on this build now (its link is left out otherwise). */
    fun pageShown(id: String): Boolean {
        if (!MenuTree.on("page:$id", build)) return false
        return when (id) {
            "here" -> hereName() != null
            "esde" -> Platform.name != "BaseOS" || esde.root.isDirectory
            "saver" -> saver.available
            "keys" -> input.keys != null
            else -> MenuTree.pageById[id]?.fixed == true || menuLayout.page(id)?.custom == true || menuLayout.rows(id).any { r -> rowShown(r) }
        }
    }
    private fun rowShown(id: String): Boolean = if (MenuTree.isPageLink(id)) pageShown(MenuTree.pageOf(id)) else MenuTree.on(id, build)

    /** A page link's second line. */
    private fun pageNote(id: String): String? = when (id) {
        "here" -> (if (Platform.name == "BaseOS") "" else tr("ui.emulator").lowercase() + ", ") + tr("ui.wallpaper").lowercase()
        "display" -> tr("ui.language") + ", " + tr("ui.menu_colours").lowercase()
        "sound" -> tr("ui.volume") + " ${volume.level()}"
        "controls" -> (if (Platform.name == "BaseOS") tr("ui.hold_m_to_quit") else tr("ui.keyboard_keys")) + ", " + tr("ui.turn_over_shows").lowercase()
        "shelf" -> tr("ui.dust_wear_shrink_wrap_sounds")
        "scrape" -> tr("ui.fetch_box_art_screenshots_details")
        "esde" -> tr("ui.what_imadedis_may_change_in_es")
        "system" -> if (Platform.name == "BaseOS") tr("ui.wifi") + ", SSH, " + tr("ui.battery").lowercase() else tr("ui.network_address") + ", " + tr("ui.battery").lowercase()
        "web" -> if (web.running) tr("ui.on") else tr("ui.off")
        "sync" -> tr("sync.menu_note")
        "link" -> if (linkOn()) tr("link.mode_on") else link.peers().size.let { n -> if (n == 0) tr("link.wait_note") else tr("ui.off") }
        "games" -> esde.romsDir?.path ?: tr("setup.not_set")
        "about" -> "IMadeDis $VERSION"
        "saver" -> tr("ui.game_videos_after_a_while")
        "scrapeMedia" -> scrapeOpts().let { o -> scraper.offered.filter { it in o.media && (o.source == "screenscraper" || it.libretro != null) } }
            .joinToString(", ") { it.label }.ifEmpty { tr("ui.nothing_chosen") }
        else -> if (menuLayout.page(id)?.custom == true) menuLayout.rows(id).filter { rowShown(it) }.take(3).joinToString(", ") { rowLabel(it) }.ifEmpty { null } else null
    }
    private fun rowLabel(id: String): String =
        if (MenuTree.isPageLink(id)) pageTitle(MenuTree.pageOf(id))
        else MenuTree.rowById[id]?.label?.let { if (it.startsWith("=")) it.substring(1) else tr(it) } ?: id

    /** The note under a page (setting rows' own notes show there while chosen when a page has none). */
    private fun pageFoot(id: String): String? = when (id) {
        "controls" -> if (Platform.name == "BaseOS") tr("ui.hold_m_note") else tr("ui.mouse_note")
        "system" -> if (Platform.name == "BaseOS") tr("ui.system_note") else null
        "saver" -> tr("ui.game_videos_come_from_the_scraper")
        "web" -> tr("ui.web_note_baseos")
        "sync" -> tr("sync.footer")
        "scrape" -> scraper.status.quota?.let { tr("ui.ss_today", "used" to it.requestsToday, "max" to it.maxPerDay) } ?: tr("ui.it_keeps_going_if_you_close")
        else -> null
    }

    fun buildPage(id: String): Menu? {
        if (id != MenuTree.START && !pageShown(id)) return null
        val tag = "page:$id"
        when (id) {
            "games" -> return gamesPage()
            "link" -> return linkPage()
            "scrapeMedia" -> {
                val o = scrapeOpts(); val ss = o.source == "screenscraper"; val offOn = listOf(tr("ui.off"), tr("ui.on"))
                return Menu(tr("ui.what_to_fetch"), scraper.offered.map { k ->
                    val usable = ss || k.libretro != null
                    MenuItem(k.label, if (usable) null else tr("ui.screenscraper_only"), values = if (usable) offOn else null, index = if (k in o.media) 1 else 0, id = "kind:${k.folder}", enabled = usable)
                }, foot = tr("ui.a_switches_a_kind_on_or"), tag = tag, back = ::backPage)
            }
            "keys" -> return keysMenu()
        }
        val rows = menuLayout.rows(id).mapNotNull { r -> if (MenuTree.isPageLink(r)) MenuTree.pageOf(r).takeIf { pageShown(it) }?.let { p -> MenuItem(pageTitle(p), pageNote(p), id = r) } else row(r) }
        return Menu(pageTitle(id), rows, foot = pageFoot(id), tag = tag, back = ::backPage)
    }

    /** One Start Menu row by its id (MenuTree), wherever the layout puts it; null where it doesn't apply. */
    fun row(id: String): MenuItem? {
        if (!MenuTree.on(id, build)) return null
        val s = data.settings()
        fun onOff(on: Boolean) = if (on) 1 else 0
        val offOn = listOf(tr("ui.off"), tr("ui.on"))
        return when (id) {
            "close" -> MenuItem(tr("ui.close"), id = "close")
            "exitApp" -> MenuItem(tr("ui.exit_app"), id = "exitApp")
            // This system (only inside one)
            "sysEmu" -> system?.takeIf { it != FAV }?.let { systemEmulatorRow(it) }
            "sysWall" -> system?.takeIf { it != FAV }?.let { sys ->
                val w = wallpapers.list(); val own = s.optJSONObject("systemWallpapers")?.optString(sys, "").orEmpty()
                MenuItem(tr("ui.wallpaper") + " (" + (hereName() ?: sys) + ")", values = listOf(tr("ui.same_as_all_systems")) + w.map { wallLabel(it) }, index = w.indexOfFirst { it.first == own } + 1, id = "sysWall")
            }
            "sysSlot" -> system?.takeIf { it != FAV }?.let { sys -> slotStore.list().let { l -> MenuItem(tr("ui.slot") + " (" + (hereName() ?: sys) + ")", values = listOf(tr("ui.same_as_all_systems")) + l.map { it.label },
                index = (l.indexOfFirst { it.name == slotStore.systemOverrides().optString(sys, "") } + 1).coerceAtLeast(0), id = "sysSlot") } }
            // Display
            "language" -> MenuItem(tr("ui.language"), values = languages.map { languageName(it) }, index = languages.indexOf(Tr.lang).coerceAtLeast(0), id = "language")
            "theme" -> MenuItem(tr("ui.menu_colours"), values = MenuTheme.ALL.map { it.label }, index = MenuTheme.ALL.indexOf(theme), id = "theme")
            "large" -> MenuItem(tr("ui.menu_text_size"), values = listOf(tr("ui.normal"), tr("ui.large")), index = if (menuView.large) 1 else 0, id = "large")
            "wall" -> wallpapers.list().let { w -> MenuItem(tr("ui.wallpaper"), values = w.map { wallLabel(it) }, index = w.indexOfFirst { it.first == wallpapers.active(null) }.coerceAtLeast(0), id = "wall") }
            "slot" -> slotStore.list().let { l -> MenuItem(tr("ui.slot"), values = listOf(tr("ui.automatic_carts_leather_discs_car_cd")) + l.map { it.label },
                index = slotStore.global().let { g -> if (g == Slots.AUTO) 0 else l.indexOfFirst { it.name == g } + 1 }.coerceAtLeast(0), id = "slot") }
            "topSlot" -> slotStore.list().let { l -> MenuItem(tr("ui.slot_on_the_main_shelves"), values = listOf(tr("ui.same_as_the_selected_system")) + l.map { it.label },
                index = (l.indexOfFirst { it.name == slotStore.top() } + 1).coerceAtLeast(0), id = "topSlot") }
            "loading" -> LoadingScreen.info(data).let { li -> LoadingScreen.choices(li).let { ch ->
                MenuItem(tr("ui.loading_screen"), tr("ui.loading_note"), values = ch.map { it.second }, index = ch.indexOfFirst { it.first == li.optString("mode") }.coerceAtLeast(0), id = "loading") } }
            "sysArt" -> MenuItem(tr("ui.system_pictures"), values = listOf(tr("ui.carts_and_discs"), tr("ui.consoles")), index = if (consolesMode()) 1 else 0, id = "sysArt")
            "cartColours" -> MenuItem(tr("ui.cart_colours"), values = listOf(tr("ui.cart_colours_real"), tr("ui.cart_colours_system")),
                index = if (s.optString("cartColours", "real") == "system") 1 else 0, id = "cartColours")
            "layoutSystems" -> MenuItem(tr("ui.systems_shown_as"), values = LAYOUTS.map { tr("ui.layout_$it") }, index = LAYOUTS.indexOf(s.optString("layoutSystems", "shelf")).coerceAtLeast(0), id = "layoutSystems")
            "layoutGames" -> MenuItem(tr("ui.games_shown_as"), values = LAYOUTS.map { tr("ui.layout_$it") }, index = LAYOUTS.indexOf(s.optString("layoutGames", "shelf")).coerceAtLeast(0), id = "layoutGames")
            "mergeRegions" -> MenuItem(tr("ui.region_systems"), tr("ui.region_systems_note"), values = listOf(tr("ui.region_systems_merged"), tr("ui.region_systems_separate")),
                index = if (s.optBoolean("mergeRegions", true)) 0 else 1, id = "mergeRegions")
            "brightness" -> device.brightness().takeIf { it > 0 }?.let { br -> MenuItem(tr("ui.brightness"), values = (1..9).map { "$it" }, index = br - 1, id = "brightness") }
            // Screensaver (desktop)
            "saverMinutes", "saverStretch", "saverSound", "saverFavorites", "saverMax", "saverNow" -> if (!saver.available) null else {
                val st = saver.settings()
                when (id) {
                    "saverMinutes" -> SAVER_MINUTES.let { mins -> MenuItem(tr("ui.start_after"), values = mins.map { if (it == 0) tr("ui.off") else tr("ui.min_without_input", "n" to it) },
                        index = mins.indexOf(st.minutes).let { if (it < 0) mins.indexOfFirst { m -> m >= st.minutes }.coerceAtLeast(0) else it }, id = "saverMinutes") }
                    "saverStretch" -> MenuItem(tr("ui.videos"), values = listOf(tr("ui.original_shape"), tr("ui.stretch_to_the_screen")), index = onOff(st.stretch), id = "saverStretch")
                    "saverSound" -> MenuItem(tr("ui.sound"), values = offOn, index = onOff(st.sound), id = "saverSound")
                    "saverFavorites" -> MenuItem(tr("ui.games"), values = listOf(tr("ui.all_with_a_video"), tr("ui.favorites_only")), index = onOff(st.favoritesOnly), id = "saverFavorites")
                    "saverMax" -> MenuItem(tr("ui.keep_screen_on_for"), values = SAVER_MAX.map { if (it < 60) tr("ui.n_min", "n" to it) else tr("ui.n_h", "n" to it / 60) },
                        index = SAVER_MAX.indexOf(st.maxMinutes).coerceAtLeast(0), id = "saverMax")
                    else -> MenuItem(tr("ui.start_it_now"), tr("ui.a_plays_the_game_shown"), id = "saverNow")
                }
            }
            // Sounds
            "volume" -> MenuItem(tr("ui.volume"), values = (0..100 step VOLUME_STEP).map { "$it" }, index = volume.level() / VOLUME_STEP, id = "volume")
            "sounds" -> MenuItem(tr("ui.sounds"), values = offOn, index = onOff(s.optBoolean("sounds", true)), id = "sounds")
            "shutdownFeedback" -> SHUTDOWN_FEEDBACK.let { f -> MenuItem(tr("ui.power_off_feedback"), values = f.map { tr("ui.feedback_$it") },
                index = f.indexOf(s.optString("shutdownFeedback", "vibrate")).coerceAtLeast(0), id = "shutdownFeedback") }
            // Controls
            "wrap" -> MenuItem(tr("ui.shelf_ends"), values = listOf(tr("ui.stop_at_the_ends"), tr("ui.wrap_around")), index = onOff(s.optBoolean("wrapShelves", false)), id = "wrap")
            "letter" -> MenuItem(tr("ui.up_down_on_the_shelf"), values = listOf(tr("ui.jump_by_letter"), tr("ui.nothing")), index = if (s.optBoolean("letterJump", true)) 0 else 1, id = "letter")
            "turnOverMode" -> MenuItem(tr("ui.turn_over_shows"), values = listOf(tr("ui.turn_over_board"), tr("ui.turn_over_info")), index = if (turnOverInfo()) 1 else 0, id = "turnOverMode")
            "selectButton" -> MenuItem(tr("ui.select_button"), values = listOf(tr("ui.turn_the_cart_over"), tr("ui.imadedis_web"), tr("ui.nothing")),
                index = SELECT_MODES.indexOf(s.optString("selectButton", "back")).coerceAtLeast(0), id = "selectButton")
            "hold" -> MenuItem(tr("ui.hold_m_to_quit"), values = HOLDS.map { if (it == 0) tr("ui.off") else if (it < 1000) tr("ui.half_second") else trn("ui.n_seconds", it / 1000) },
                index = HOLDS.indexOf(s.optInt("quitHoldMs", 1000)).let { if (it < 0) 2 else it }, id = "hold")
            // Shelf Life
            "shelfWrap", "shelfDust", "shelfWear" -> shelfStore.switches().let { sw ->
                val (label, on) = when (id) { "shelfWrap" -> "ui.shrink_wrap" to sw.wrap; "shelfDust" -> "ui.dust" to sw.dust; else -> "ui.wear" to sw.wear }
                MenuItem(tr(label), values = offOn, index = onOff(on), id = id)
            }
            "cleanAll" -> MenuItem(tr("ui.clean_all_carts"), id = "cleanAll")
            // Scraper
            "scrapeGo", "scrapeSrc", "scrapeSys", "scrapeMeta", "scrapeRegion", "scrapeOver", "scrapeCarts", "scrapeConsoles", "scrapeAccount" -> scrapeRow(id)
            // IMadeDis Web
            "web" -> MenuItem(tr("ui.imadedis_web"), values = offOn, index = onOff(web.running), id = "web")
            "webAddress" -> MenuItem(tr("ui.web_address"), Wifi.status().ip?.let { "http://$it:8123" } ?: tr("ui.web_needs_wifi"), enabled = false)
            "webUser" -> MenuItem(tr("ui.user"), "imadedis", enabled = false)
            "webPassword" -> MenuItem(tr("ui.password"), web.password, enabled = false)
            "qr" -> MenuItem(tr("ui.sign_in_qr"), id = "qr", enabled = web.running && Wifi.status().ip != null)
            "renew" -> MenuItem(tr("ui.new_password"), id = "renew")
            // Sync
            "syncMode" -> MenuItem(tr("sync.when"), values = listOf(tr("sync.off"), tr("sync.manual"), tr("sync.always")),
                index = dev.imadedis.launcher.Sync.MODES.indexOf(sync.mode()).coerceAtLeast(0), id = "syncMode")
            "syncFolder" -> MenuItem(tr("sync.folder"), sync.folder()?.path ?: tr("sync.no_folder"), id = "syncFolder")
            "syncNow" -> MenuItem(tr("sync.now"), if (syncing) tr("sync.syncing") else syncStatusText(), id = "syncNow", enabled = sync.folder() != null)
            "syncDevice" -> MenuItem(tr("sync.this_device"), "${sync.deviceName} (${sync.deviceId})", enabled = false)
            // ES-DE
            "esdeWrite" -> MenuItem(tr("ui.write_changes_to_es_des_gamelists"), tr("ui.favourites_emulators_details_close_es_de"),
                values = listOf(tr("ui.off_imadedis_keeps_its_own"), tr("ui.on")), index = onOff(writeEsdeGamelists()), id = "esdeWrite")
            "esdeArt" -> MenuItem(tr("ui.share_new_art_with_es_de"), tr("ui.scraped_art_and_carts_es_des"),
                values = listOf(tr("ui.off_imadediss_folder"), tr("ui.on")), index = onOff(shareArtWithEsde()), id = "esdeArt")
            // System
            "wifi" -> MenuItem(tr("ui.wifi"), values = offOn, index = onOff(s.optBoolean("wifi", true)), id = "wifi")
            "wifiNetworks" -> MenuItem(tr("ui.wifi_network"), Wifi.status().let { st -> st.ssid?.let { n -> n + (st.ip?.let { "  ($it)" } ?: "") } ?: tr("ui.not_connected") }, id = "wifiNetworks")
            "network" -> MenuItem(tr("ui.network_address"), Wifi.status().ip ?: tr("ui.not_connected"), enabled = false)
            "ssh" -> MenuItem(tr("ui.ssh"), values = offOn, index = onOff(s.optBoolean("ssh", false)), id = "ssh")
            "lid" -> MenuItem(tr("ui.lid_power_off"), values = LID_MINUTES.map { trn("ui.n_min", it) }, index = LID_MINUTES.indexOf(device.lidOffMinutes()), id = "lid")
            "idleOff" -> MenuItem(tr("ui.idle_power_off"), tr("ui.idle_power_off_note"), values = IDLE_MINUTES.map { if (it == 0) tr("ui.never") else trn("ui.n_min", it) },
                index = IDLE_MINUTES.indexOf(idleOffMinutes(data.settings())), id = "idleOff")
            "bootlogo" -> bootLogos.choices().let { c ->
                // shows the logo installed now (read from the boot partition); cycling installs the one shown
                val now = bootLogos.installed()
                val labels = c.map { it.label } + (if (now == BootLogos.OTHER) listOf(tr("ui.boot_logo_other")) else emptyList())
                MenuItem(tr("ui.boot_logo"), values = labels, index = c.indexOfFirst { it.id == now }.let { if (it < 0) labels.size - 1 else it }, id = "bootlogo")
            }
            "battery" -> device.battery()?.let { (pc, ch) -> MenuItem(tr("ui.battery"), if (ch) tr("ui.battery_charging", "n" to pc) else "$pc%", enabled = false) }
                ?: if (Platform.name == "BaseOS") MenuItem(tr("ui.battery"), "-", enabled = false) else null
            "version" -> MenuItem("IMadeDis $VERSION", Platform.name, enabled = false)
            "bugReport" -> MenuItem(tr("ui.make_bug_report"), (bugReportSaved?.let { tr("ui.bug_report_saved", "path" to it) } ?: tr("ui.bug_report_note")) + " " +
                tr("ui.bug_report_where", "url" to BugReport.ISSUES_SHORT), id = "bugReport", noteBelow = true)
            "updateCheck" -> MenuItem(tr("ui.updates_check"), updateStatus, id = "updateCheck", noteBelow = (updateStatus?.length ?: 0) > 28)
            "updateAuto" -> MenuItem(tr("ui.updates_auto"), tr("ui.updates_auto_note"), values = listOf(tr("ui.off"), tr("ui.updates_daily")),
                index = if (s.optString(Updates.KEY_CHECK, "") == Updates.AUTO) 1 else 0, id = "updateAuto")
            "updateChannel" -> MenuItem(tr("ui.updates_channel"), tr("ui.updates_channel_note"), values = listOf(tr("ui.updates_stable"), tr("ui.updates_experimental")),
                index = if (Updates.channel(s, VERSION) == Updates.EXPERIMENTAL) 1 else 0, id = "updateChannel")
            else -> null
        }
    }

    /** The games folders on the card / disk with how many system folders hold games; desktop: make one or choose one. */
    fun gamesPage(): Menu {
        val cur = esde.romsDir?.path
        val found = gamesFolders()
        val desk = Platform.name != "BaseOS"
        return Menu(tr("setup.title"), found.map { (dir, n) ->
            MenuItem(dir.path.removePrefix(storage.path + "/"), trn("setup.n_systems_with_games", n) + if (dir.path == cur) "  ✓" else "", id = "games:" + dir.path)
        } + (if (desk) listOf(MenuItem(tr("setup.make"), tr("setup.make_note"), id = "gamesMake"),
                MenuItem(tr("setup.choose"), tr("setup.choose_note"), id = "gamesBrowse:" + storage.path)) else emptyList()),
            foot = if (desk) (if (found.isEmpty()) tr("setup.none_found") else tr("setup.pick_one")) else tr("setup.choose_note_baseos"),
            tag = "page:games", back = ::backPage)
    }

    /**
     * X on a game (as Android's game menu): turn the cart over, wipe it, reset it to unplayed, favourite,
     * its cart colour, and which core it starts in when the card has more than one for its system.
     */
    fun gameMenu(i: Int, select: Int = 0) {
        val item = items.getOrNull(i) ?: return
        val g = item.game ?: return
        val look = item.look
        val played = shelfStore.read { val k = it.kept(g); k.esdePlayed || k.record?.unwrapped() == true }
        val secs = shelfStore.read { it.kept(g).seconds }
        val kind = ShellArt.shellFor(g.system).first
        val stem = File(g.id).nameWithoutExtension
        val rows = ArrayList<MenuItem>()
        rows += MenuItem(tr("ui.turn_the_cart_over"), id = "turnOver")
        rows += MenuItem(tr("ui.clean_cart"), when {
            look.dust > 0 && look.wear > 0 -> tr("ui.dust_and_wear"); look.dust > 0 -> tr("ui.dust_lower"); look.wear > 0 -> tr("ui.wear_lower")
            else -> tr("ui.nothing_to_wipe")
        }, id = "clean", enabled = look.dust > 0 || look.wear > 0)
        rows += MenuItem(tr("ui.reset_to_unplayed"), if (played) tr("ui.forget_play_time_back_in_its") else tr("ui.never_played"), id = "reset", enabled = played)
        rows += MenuItem(tr("ui.favorites"), values = listOf(tr("ui.off"), tr("ui.on")), index = if (g.favorite) 1 else 0, id = "fav")
        rows += MenuItem(tr("info.title"), tr("info.title_note"), id = "info")
        val hasManual = g.media["manuals"]?.isFile == true
        rows += MenuItem(tr("manual.title"), if (hasManual) null else tr("manual.none_short"), id = "manual", enabled = hasManual)
        if (kind != "disc") CartColourStore.CHOICES.let { c ->
            rows += MenuItem(tr("ui.cart_colour"), values = c.map { tr("colour.$it") }, index = c.indexOf(cartColours.choice(g.system, stem)).coerceAtLeast(0), id = "cartColour")
        }
        val cores = retroArch.cores(g.system)
        if (cores.size > 1) {
            val cur = g.meta[retroArch.choiceField]?.takeIf { it in cores } ?: cores.first()
            rows += MenuItem(tr("ui.emulator"), values = cores, index = cores.indexOf(cur), id = "core")
        }
        menuGame = g; menuGameIndex = i
        menu = Menu(g.name, rows, foot = if (secs > 0) tr("ui.played_time", "time" to ShelfLife.playTimeText(secs)) else tr("ui.never_played_2"),
            sel = select, tag = "game")
    }
    var menuGame: Game? = null
    var menuGameIndex = -1

    // ------------------------------------------------------------------ Scraper (on the handheld, as Android's panel)
    fun scrapeOpts() = ScrapeOptions.fromJson(data.settings().optJSONObject("scraper"))
    fun saveScrapeOpts(o: ScrapeOptions) = data.updateSettings { it.put("scraper", o.toJson()) }
    var scrapeSystems: List<String> = emptyList()
    var scrapeWatching = false

    /** One Scraper row (same options as IMadeDis Web's Scraper tab, settings.json `scraper`). */
    fun scrapeRow(id: String): MenuItem? {
        val o = scrapeOpts(); val st = scraper.status
        val ss = o.source == "screenscraper"
        val offOn = listOf(tr("ui.off"), tr("ui.on"))
        return when (id) {
            "scrapeGo" -> {
                val status = when {
                    st.running -> tr("ui.scrape_progress", "system" to st.system.ifEmpty { tr("ui.starting") }, "done" to st.gamesDone, "total" to st.gamesTotal, "files" to st.files)
                    st.stopReason != null && st.stopReason != tr("scrape.done") -> st.stopReason!!
                    st.gamesTotal > 0 -> tr("ui.last_run", "files" to st.files, "details" to st.details, "missing" to st.notFound)
                    else -> tr("ui.only_missing_art_unless_replace_is")
                }
                MenuItem(if (st.running) tr("ui.stop_scraping") else tr("ui.start_scraping"), status, id = "scrapeGo")
            }
            "scrapeSrc" -> MenuItem(tr("ui.source"), values = listOf(tr("ui.libretro_thumbnails_no_account"), tr("ui.screenscraper")), index = if (ss) 1 else 0, id = "scrapeSrc")
            "scrapeSys" -> {
                val systemsNow = library.systems().filter { it.gameCount > 0 && it.def.name != "androidapps" }
                scrapeSystems = systemsNow.map { it.def.name }
                val sysValues = listOf(tr("ui.all_systems")) + systemsNow.map { it.def.fullName } +
                    (if (o.systems.size > 1) listOf(tr("ui.n_systems_chosen_in_web", "n" to o.systems.size)) else emptyList())
                val sysIndex = when (o.systems.size) { 0 -> 0; 1 -> (scrapeSystems.indexOf(o.systems.first()) + 1).coerceAtLeast(0); else -> sysValues.size - 1 }
                MenuItem(tr("ui.systems"), values = sysValues, index = sysIndex, id = "scrapeSys")
            }
            "scrapeMeta" -> MenuItem(tr("ui.game_details"), if (ss) null else tr("ui.screenscraper_only"), values = if (ss) offOn else null, index = if (o.metadata) 1 else 0, id = "scrapeMeta", enabled = ss)
            "scrapeRegion" -> MenuItem(tr("ui.region"), values = Regions.choices.map { Regions.labels[it] ?: it }, index = Regions.choices.indexOf(o.region).coerceAtLeast(0), id = "scrapeRegion")
            "scrapeOver" -> MenuItem(tr("ui.art_already_there"), values = listOf(tr("ui.keep_it_fill_gaps_only"), tr("ui.replace_it")), index = if (o.overwrite) 1 else 0, id = "scrapeOver")
            "scrapeCarts" -> MenuItem(tr("ui.build_carts_afterwards"), values = offOn, index = if (o.buildCarts) 1 else 0, id = "scrapeCarts")
            "scrapeConsoles" -> MenuItem(tr("ui.console_pictures"), values = listOf(tr("ui.off"), tr("ui.console_photos"), tr("ui.console_drawings")),
                index = if (!o.consoles) 0 else if (o.consoleStyle == "illustration") 2 else 1, id = "scrapeConsoles")
            "scrapeAccount" -> MenuItem(tr("ui.screenscraper_account"), ssAccount.user ?: tr("ui.none_optional_raises_your_limits"), id = "scrapeAccount")
            else -> null
        }
    }

    /** While the Scraper page shows a run, its status line refreshes every second (keeping the row chosen). */
    private var scrapeTickAt = 0.0
    fun scrapeTick() {
        val m = menu ?: return
        if (!m.tag.startsWith("page:") || m.items.none { it.id == "scrapeGo" } || nowMs() - scrapeTickAt < 1000) return
        scrapeTickAt = nowMs()
        if (scraper.status.running || scrapeWatching) { refreshPage(); dirty = true }
        if (!scraper.status.running) scrapeWatching = false
    }

    fun scrapeAccount() {
        keyboard = Keyboard(tr("ui.screenscraper_user")) { user ->
            if (user == null) { keyboard = null; showTop(); return@Keyboard }
            keyboard = Keyboard(tr("ui.password"), masked = true) { pw ->
                keyboard = null
                // an empty password keeps the one saved; an empty user forgets the account
                if (pw != null) ssAccount.set(user, pw.ifEmpty { null })
                showTop()
            }
        }
    }

    /** Folders on the card that look like games folders, with how many of their sub-folders hold files. */
    fun gamesFolders(): List<Pair<File, Int>> {
        val names = listOf("Games", "Roms", "ROMs", "roms", "Emulation/roms")
        val dirs = (names.map { File(storage, it) } + listOfNotNull(esde.romsDir)).filter { it.isDirectory }.distinctBy { it.path.lowercase() }
        // a system folder holds games when it has files, or folders with files (PS1 discs each in a folder of their own)
        fun hasGames(dir: File) = dir.listFiles()?.any { f -> !f.name.startsWith(".") && (f.isFile || (f.isDirectory && f.listFiles()?.any { it.isFile && !it.name.startsWith(".") } == true)) } == true
        return dirs.map { d -> d to (d.listFiles()?.count { sub -> sub.isDirectory && !sub.name.startsWith(".") && hasGames(sub) } ?: 0) }
    }

    /** ES-DE's systems for this build (the bundled es_systems.xml): the folders a new games folder gets. */
    fun folderSystems(): List<GamesFolder.SystemInfo> =
        try { GamesFolder.systemsOf(File("$ASSETS/esde/es_systems.xml").readText()) } catch (_: Exception) { emptyList() }

    /** Choose a folder (desktop): a folder's sub-folders, use it, make the system folders in it, up one level. */
    fun browseMenu(dir: File): Menu {
        val systems = folderSystems().map { it.folder.lowercase() }.toSet()
        val here = GamesFolder.examine(dir, systems)
        val subs = dir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }
        val rows = ArrayList<MenuItem>()
        rows += MenuItem(tr("setup.use_this"), when {
            here.systemFolders == 0 -> tr("setup.no_system_folders")
            here.systemsWithGames == 0 -> tr("setup.no_games_in_it")
            else -> trn("setup.n_systems_with_games", here.systemsWithGames)
        }, id = "games:" + dir.path)
        if (here.systemFolders == 0) rows += MenuItem(tr("setup.make_here"), tr("setup.make_here_note"), id = "gamesMakeAt:" + dir.path)
        dir.parentFile?.takeIf { it.path != dir.path }?.let { rows += MenuItem(tr("setup.up"), it.path, id = "gamesBrowse:" + it.path) }
        subs.forEach { rows += MenuItem(it.name + "/", id = "gamesBrowse:" + it.path) }
        // a long path's end is what tells folders apart
        val title = if (dir.path.length > 36) "\u2026/" + dir.path.trimEnd('/').split('/').takeLast(2).joinToString("/") else dir.path
        return Menu(title, rows, foot = tr("setup.browse_note"), tag = "browse", back = {
            val p = dir.parentFile
            if (p != null && dir.path != storage.path && dir.path.startsWith(storage.path)) menu = browseMenu(p) else showTop()
        })
    }

    /** Makes `root` and one folder per system with ES-DE's systeminfo.txt (existing ones kept), then uses it. */
    fun makeGamesFolder(root: File) {
        try {
            val made = GamesFolder.create(root, folderSystems())
            Log.i("games folder ${root.path}: $made system folders made")
            useGamesFolder(root.path)
        } catch (e: Exception) { note = tr("setup.make_failed", "reason" to (e.message ?: "?")); noteUntil = nowMs() + 4000 }
    }

    fun useGamesFolder(path: String) {
        data.updateSettings { it.put("romsDir", path) }
        library.reload(); menu = null; lastSystem = null; showSystems()
        note = tr("setup.chosen", "path" to path); noteUntil = nowMs() + 2500
    }


    fun menuKey(m: Menu, b: Input.Button) {
        val item = m.items.getOrNull(m.sel)
        when (b) {
            Input.Button.UP -> m.sel = (m.sel - 1 + m.items.size) % m.items.size
            Input.Button.DOWN -> m.sel = (m.sel + 1) % m.items.size
            Input.Button.LEFT, Input.Button.RIGHT -> if (item?.values != null && item.enabled) {
                item.index = (item.index + (if (b == Input.Button.LEFT) -1 else 1) + item.values.size) % item.values.size
                setting(item)
            }
            Input.Button.A -> if (item != null && item.enabled) {
                if (item.values != null) { item.index = (item.index + 1) % item.values.size; setting(item) }
                else choose(m, item)
            }
            Input.Button.B -> m.back?.invoke() ?: run { menu = null }
            Input.Button.MENU -> menu = null
            Input.Button.X -> if (m.tag == "page:keys" && item?.id?.startsWith("key:") == true)
                Input.Button.valueOf(item.id.removePrefix("key:")).let { startCapture(it, true, m.sel) }
            Input.Button.VOL_UP, Input.Button.VOL_DOWN -> {
                volume.step(if (b == Input.Button.VOL_UP) 1 else -1)
                if (m.tag.startsWith("page:") && m.items.any { it.id == "volume" }) refreshPage()
            }
            else -> {}
        }
    }

    fun choose(m: Menu, item: MenuItem) {
        when {
            item.id.startsWith("page:") -> openPage(item.id.removePrefix("page:"))
            item.id == "close" -> menu = null
            item.id.startsWith("key:") -> startCapture(Input.Button.valueOf(item.id.removePrefix("key:")), false, m.sel)
            item.id == "keysReset" -> input.keys?.let { km -> km.use(emptyMap()); saveKeys(km); menu = keysMenu(m.sel) }
            item.id == "saverNow" -> { menu = null; saver.start() }
            item.id == "exitApp" -> { Log.i("exit from the Start Menu"); web.stop(); sounds.stop(); Platform.exitApp() }
            item.id == "linkWait" -> { link.pairingOpen = true; menu = Menu(tr("link.waiting_title"), listOf(MenuItem(tr("ui.cancel"), id = "linkWaitCancel")),
                foot = tr("link.waiting_foot", "name" to sync.deviceName), tag = "linkWait", back = { link.pairingOpen = false; showTop() }) }
            item.id == "linkWaitCancel" -> { link.pairingOpen = false; showTop() }
            item.id == "linkYes" -> pendingLink?.let { p -> link.accept(p); link.pairingOpen = false; pendingLink = null; linkTried.remove(p.peerId); toast(tr("link.paired", "name" to p.peerName)); showTop() }
            item.id == "linkNo" -> { pendingLink?.let { link.reject(it) }; pendingLink = null; link.pairingOpen = false; showTop() }
            item.id.startsWith("linkPair:") -> item.id.removePrefix("linkPair:").let { linkPairWith(it.substringBefore('|'), it.substringAfter('|')) }
            item.id == "linkAddress" -> keyboard = Keyboard(tr("link.address_prompt")) { text ->
                keyboard = null
                val t = text?.trim().orEmpty()
                if (t.isEmpty()) showTop() else { showTop(); linkPairWith(if (':' in t) t else "$t:${dev.imadedis.launcher.LinkSync.PORT}", t) }
            }
            item.id.startsWith("linkPeer:") -> link.peers().firstOrNull { it.id == item.id.removePrefix("linkPeer:") }?.let { p ->
                menu = Menu(p.name, listOf(MenuItem(tr("link.sync_now"), id = "linkSyncOne:" + p.id), MenuItem(tr("link.forget"), id = "linkForget:" + p.id)), tag = "linkPeer", back = ::showTop)
            }
            item.id.startsWith("linkSyncOne:") -> { toast(tr("sync.syncing")); linkSyncDue(item.id.removePrefix("linkSyncOne:")); showTop() }
            item.id.startsWith("linkForget:") -> { val id = item.id.removePrefix("linkForget:"); val n = link.peers().firstOrNull { it.id == id }?.name ?: id; link.forget(id); toast(tr("link.forgotten", "name" to n)); showTop() }
            item.id == "syncFolder" -> menu = syncBrowse(sync.folder()?.takeIf { it.isDirectory } ?: storage)
            item.id.startsWith("syncBrowse:") -> menu = syncBrowse(File(item.id.removePrefix("syncBrowse:")))
            item.id.startsWith("syncUse:") -> {
                val path = item.id.removePrefix("syncUse:")
                data.updateSettings { it.put("syncFolder", path) }
                toast(tr("sync.folder_set", "path" to path)); showTop()
            }
            item.id == "syncNow" -> { toast(tr("sync.syncing")); syncNow(manual = true) }
            item.id == "bugReport" -> makeBugReport()
            item.id == "updateCheck" -> checkUpdates(manual = true)
            item.id == "updAskYes" || item.id == "updAskNo" -> {
                data.updateSettings { it.put(Updates.KEY_CHECK, if (item.id == "updAskYes") Updates.AUTO else Updates.MANUAL) }
                menu = null
                if (item.id == "updAskYes") checkUpdates(manual = false)
            }
            item.id == "updInstall" -> updateFound?.let { installUpdate(it) }
            item.id == "updSkip" -> { updateFound?.let { f -> data.updateSettings { it.put(Updates.KEY_SKIP, f.release.version) } }; updateBack() }
            item.id == "updLater" -> updateBack()
            item.id.startsWith("games:") -> useGamesFolder(item.id.removePrefix("games:"))
            item.id.startsWith("gamesBrowse:") -> menu = browseMenu(File(item.id.removePrefix("gamesBrowse:")))
            item.id == "gamesMake" -> {
                val target = File(storage, "ROMs")
                menu = Menu(tr("setup.make_q"), listOf(
                    MenuItem(tr("ui.cancel"), id = "gamesMakeNo"),
                    MenuItem(tr("setup.make_go"), target.path, id = "gamesMakeAt:" + target.path),
                ), foot = tr("setup.make_where_note"), tag = "confirm", back = ::showTop)
            }
            item.id == "gamesMakeNo" -> showTop()
            item.id.startsWith("gamesMakeAt:") -> {
                note = tr("setup.making"); noteUntil = nowMs() + 2000; frame()
                makeGamesFolder(File(item.id.removePrefix("gamesMakeAt:")))
            }
            item.id == "scrapeGo" -> {
                if (scraper.status.running) { scraper.cancel(); note = tr("ui.stopping_after_the_current_game"); noteUntil = nowMs() + 2000 }
                else scraper.start(scrapeOpts())?.let { err -> note = err; noteUntil = nowMs() + 3000 } ?: run { scrapeWatching = true }
                refreshPage()
            }
            item.id == "scrapeAccount" -> { menu = null; scrapeAccount() }
            item.id == "turnOver" -> { menu = null; openBack(menuGameIndex) }
            item.id == "info" -> { menu = null; openInfo(menuGameIndex, flip = false) }
            item.id == "manual" -> { menu = null; menuGame?.let { openManual(it) } }
            item.id == "clean" -> { menu = null; wipe(menuGameIndex) }
            item.id == "reset" -> menuGame?.let { g -> menu = Menu(tr("ui.reset_game_q", "game" to g.name), listOf(
                MenuItem(tr("ui.cancel"), id = "resetNo"), MenuItem(tr("ui.reset_to_unplayed"), tr("ui.play_time_play_count_and_last"), id = "resetGo"),
            ), foot = if (writeEsdeGamelists()) tr("ui.also_removed_from_es_des_gamelist") else tr("ui.es_de_keeps_its_own_record"), tag = "confirm", back = { gameMenu(menuGameIndex, 2) }) }
            item.id == "resetNo" -> gameMenu(menuGameIndex, 2)
            item.id == "resetGo" -> menuGame?.let { g ->
                library.resetPlayed(g, File(data.root, "backups/gamelists"))
                shelfStore.update { it.resetUnplayed(g.system, g.id, ShelfStore.nowSecs()); true }
                menu = null; refreshKeeping(g)
            }
            item.id == "back" -> m.back?.invoke()
            item.id == "cleanAll" -> menu = Menu(tr("ui.clean_all_carts_2"), listOf(
                MenuItem(tr("ui.cancel"), id = "cancel"), MenuItem(tr("ui.clean_every_cart"), id = "cleanGo"),
            ), tag = "confirm", back = ::showTop)
            item.id == "cancel" -> showTop()
            item.id == "wifiNetworks" || item.id == "rescan" -> wifiMenu()
            item.id == "qr" -> Wifi.status().ip?.let { ip ->
                val img = QrCode.encode("http://$ip:8123/?key=${web.key}").let { c -> c.image(maxOf(2, 360 / (c.size + 8))) }
                qr = gfx.texture(img)
            }
            item.id == "renew" -> { web.renew(); note = tr("ui.new_password_made"); noteUntil = nowMs() + 2500; refreshPage() }
            item.id.startsWith("net:") -> {
                val (ssid, secured, known) = item.id.removePrefix("net:").let { r -> Triple(r.substringAfter('|').substringAfter('|'), r[0] == '1', r[2] == '1') }
                if (!secured || known) joinWifi(ssid, null)
                else keyboard = Keyboard(tr("ui.password_for", "name" to ssid), masked = true) { pass ->
                    keyboard = null
                    if (pass != null) joinWifi(ssid, pass) else wifiMenu()
                }
            }
            item.id == "cleanGo" -> {
                val all = library.systems().flatMap { s -> library.games(s.def.name).orEmpty() }
                val now = ShelfStore.nowSecs()
                shelfStore.update { log ->
                    log.cleanAll(all.map { Triple(it.system, it.id, log.kept(it)) }, now)
                    library.systems().forEach { s -> log.cleanConsole(s.def.name, now) }
                    true
                }
                menu = null; rebuild()
                note = trn("ui.all_carts_cleaned", all.size); noteUntil = nowMs() + 2500
            }
        }
    }

    fun setting(item: MenuItem) {
        val v = item.index
        if (item.id.startsWith("kind:")) {
            val k = MediaKind.byFolder(item.id.removePrefix("kind:")) ?: return
            val o = scrapeOpts()
            saveScrapeOpts(o.copy(media = if (v == 1) o.media + k else o.media - k))
            return
        }
        when (item.id) {
            "language" -> { val code = languages[v]; data.updateSettings { it.put("language", code) }; Tr.use(code); rebuild(); refreshPage() }
            "slot" -> { slotStore.setActive(if (v == 0) Slots.AUTO else slotStore.list().getOrNull(v - 1)?.name, null); slotsVersion++ }
            "topSlot" -> { slotStore.setActive(if (v == 0) "" else slotStore.list().getOrNull(v - 1)?.name, Slots.TOP); slotsVersion++ }
            "sysSlot" -> system?.let { sys -> slotStore.setActive(if (v == 0) "" else slotStore.list().getOrNull(v - 1)?.name, sys); slotsVersion++ }
            "wall" -> { wallpapers.list().getOrNull(v)?.let { wallpapers.setActive(it.first, null) }; updateWall() }
            "sysWall" -> system?.let { sys -> wallpapers.setActive(if (v == 0) null else wallpapers.list().getOrNull(v - 1)?.first, sys); updateWall() }
            "theme" -> { theme = MenuTheme.ALL[v]; data.updateSettings { it.put("menuTheme", theme.id) } }
            "wrap" -> data.updateSettings { it.put("wrapShelves", v == 1) }
            "letter" -> data.updateSettings { it.put("letterJump", v == 0) }
            "volume" -> volume.set(v * VOLUME_STEP)
            "saverMinutes" -> data.updateSettings { it.put("screensaverMinutes", SAVER_MINUTES[v]) }
            "saverStretch" -> data.updateSettings { it.put("screensaverStretch", v == 1) }
            "esdeWrite" -> data.updateSettings { it.put("writeEsdeGamelists", v == 1) }
            "esdeArt" -> data.updateSettings { it.put("shareArtWithEsde", v == 1) }
            "saverSound" -> data.updateSettings { it.put("screensaverSound", v == 1) }
            "saverFavorites" -> data.updateSettings { it.put("screensaverFavorites", v == 1) }
            "saverMax" -> data.updateSettings { it.put("screensaverMax", SAVER_MAX[v]) }
            "hold" -> data.updateSettings { it.put("quitHoldMs", HOLDS[v]) }
            "sounds" -> { data.updateSettings { it.put("sounds", v == 1) }; sounds.hold(v == 1) }
            "brightness" -> { data.updateSettings { it.put("brightness", v + 1) }; device.setBacklight(v + 1) }
            "wifi" -> { data.updateSettings { it.put("wifi", v == 1) }; device.wifi(v == 1) }
            "ssh" -> { data.updateSettings { it.put("ssh", v == 1) }; device.ssh(v == 1) }
            "lid" -> data.updateSettings { it.put("lidOffMin", LID_MINUTES[v]) }
            "idleOff" -> data.updateSettings { it.put("idleOffMin", IDLE_MINUTES[v]) }
            "updateAuto" -> data.updateSettings { it.put(Updates.KEY_CHECK, if (v == 1) Updates.AUTO else Updates.MANUAL) }
            "updateChannel" -> data.updateSettings { it.put(Updates.KEY_CHANNEL, if (v == 1) Updates.EXPERIMENTAL else Updates.STABLE) }
            "web" -> {
                data.updateSettings { it.put("web", v == 1) }
                if (v == 1) { if (!web.start()) { note = tr("ui.imadedis_web_could_not_start"); noteUntil = nowMs() + 3000 } } else web.stop()
                refreshPage()
            }
            "bootlogo" -> bootLogos.choices().getOrNull(v)?.let { c ->
                val ok = bootLogos.install(c.id)
                note = tr(if (ok) "ui.boot_logo_set" else "ui.boot_logo_failed"); noteUntil = nowMs() + 3000
            }
            "fav" -> { menu = null; toggleFavorite(menuGameIndex) }
            "scrapeConsoles" -> scrapeOpts().let { o -> saveScrapeOpts(o.copy(consoles = v > 0, consoleStyle = if (v == 2) "illustration" else "photo")) }
            "scrapeSrc", "scrapeSys", "scrapeMeta", "scrapeRegion", "scrapeOver", "scrapeCarts" -> {
                val o = scrapeOpts()
                saveScrapeOpts(when (item.id) {
                    "scrapeSrc" -> o.copy(source = if (v == 1) "screenscraper" else "libretro")
                    "scrapeSys" -> when { v == 0 -> o.copy(systems = emptySet()); v - 1 < scrapeSystems.size -> o.copy(systems = setOf(scrapeSystems[v - 1])); else -> o }
                    "scrapeMeta" -> o.copy(metadata = v == 1)
                    "scrapeRegion" -> o.copy(region = Regions.choices.getOrElse(v) { "us" })
                    "scrapeOver" -> o.copy(overwrite = v == 1)
                    else -> o.copy(buildCarts = v == 1)
                })
                if (item.id == "scrapeSrc") refreshPage()
            }
            "turnOverMode" -> data.updateSettings { it.put("turnOver", if (v == 1) "info" else "board") }
            "selectButton" -> data.updateSettings { it.put("selectButton", SELECT_MODES[v]) }
            "layoutSystems", "layoutGames" -> { data.updateSettings { it.put(item.id, LAYOUTS[v]) }; rebuild() }
            "large" -> { menuView.large = v == 1; data.updateSettings { it.put("largeText", v == 1) }; refreshPage() }
            "sysEmu" -> system?.let { sys ->
                val labels = systemEmulators(sys)
                library.setShelfEmulator(sys, if (v == 0) null else labels.getOrNull(v - 1))
            }
            "sysArt" -> { data.updateSettings { it.put("systemArt", if (v == 1) "consoles" else "carts") }; rebuild() }
            "mergeRegions" -> { data.updateSettings { it.put("mergeRegions", v == 0) }; rebuild() }
            "syncMode" -> data.updateSettings { it.put("syncMode", dev.imadedis.launcher.Sync.MODES[v]) }
            "linkMode" -> { data.updateSettings { it.put("linkMode", if (v == 1) "open" else "off") }; linkUpdate() }
            "cartColours" -> { data.updateSettings { it.put("cartColours", if (v == 1) "system" else "real") }; rebuild() }
            "loading" -> LoadingScreen.setMode(data, LoadingScreen.choices(LoadingScreen.info(data)).getOrNull(v)?.first ?: LoadingScreen.AUTO)
            "cartColour" -> menuGame?.let { g ->
                cartColours.setChoice(g.system, File(g.id).nameWithoutExtension, CartColourStore.CHOICES[v])
                refreshKeeping(g); gameMenu(sel, 4)
            }
            "core" -> menuGame?.let { g ->
                val cores = retroArch.cores(g.system)
                // the system's first core = no choice of the game's own (follows the system)
                library.setGameFields(g, mapOf(retroArch.choiceField to (if (v == 0) null else cores.getOrNull(v))), File(data.root, "backups/gamelists"))
                library.reload(); rebuild()
            }
            "shutdownFeedback" -> {
                val f = SHUTDOWN_FEEDBACK[v]
                data.updateSettings { it.put("shutdownFeedback", f) }
                // a taste of it now (off the main loop: the buzz waits for itself)
                if (f == "vibrate" || f == "both") background.executeAfter(0L) { Haptics.buzz(300) }
                if (f == "chime" || f == "both") sounds.playPcm(Haptics.chime(volume.level() / 100f * volume.level() / 100f))
            }
            "shelfWrap", "shelfDust", "shelfWear" -> { shelfStore.setSwitch(item.id, v == 1); rebuild() }
        }
    }

    /** Wi-Fi networks nearby: "looking..." at once, the list when the scan is done (on a worker). */
    @OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
    fun wifiMenu() {
        val back = ::showTop
        menu = Menu(tr("ui.wifi_network"), listOf(MenuItem(tr("ui.scanning"), enabled = false)), tag = "wifi", back = back)
        background.executeAfter(0L) {
            val nets = try { Wifi.scan() } catch (_: Throwable) { emptyList() }
            val known = try { Wifi.known() } catch (_: Throwable) { emptyMap() }
            val cur = try { Wifi.status().ssid } catch (_: Throwable) { null }
            post {
                if (menu?.tag != "wifi") return@post
                val rows = nets.map { n ->
                    // words, not symbols: the label font has no check mark, padlock or bar characters
                    val strength = ((n.signal + 100) * 2).coerceIn(0, 100)
                    val noteText = listOfNotNull(if (n.ssid == cur) tr("ui.connected") else if (n.ssid in known) tr("ui.saved_network") else null,
                        if (n.secured) tr("ui.secured") else null, "$strength%").joinToString(" · ")
                    MenuItem(n.ssid, noteText, id = "net:${if (n.secured) 1 else 0}|${if (n.ssid in known) 1 else 0}|${n.ssid}")
                }
                menu = Menu(tr("ui.wifi_network"), (if (rows.isEmpty()) listOf(MenuItem(tr("ui.no_networks"), enabled = false)) else rows) +
                    MenuItem(tr("ui.scan_again"), id = "rescan"), tag = "wifi", back = back)
            }
        }
    }

    @OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
    fun joinWifi(ssid: String, password: String?) {
        menu = null
        note = tr("ui.joining", "name" to ssid); noteUntil = nowMs() + 8000
        background.executeAfter(0L) {
            if (!data.settings().optBoolean("wifi", true)) data.updateSettings { it.put("wifi", true) }
            Wifi.join(ssid, password)
            // a lease follows from wifi.sh's watcher; say where it ended up after a moment
            platform.posix.usleep(6_000_000u)
            val st = Wifi.status()
            post { note = st.ip?.let { "${st.ssid}  $it" } ?: tr("ui.not_connected"); noteUntil = nowMs() + 4000 }
        }
    }

    /** Build the shelf again (a setting changed how it looks), keeping the place. */
    fun rebuild() {
        val keep = sel
        val sys = system
        if (sys == null) showSystems() else { systemSel[sys] = keep; openSystem(sys) }
        sel = keep.coerceIn(0, max(0, items.size - 1)); pos = sel.toFloat()
    }

    // ------------------------------------------------------------------ drawing
    fun frame() {
        cartHits.clear(); rowHits.clear(); keyHits.clear()
        gfx.clear(0.17f, 0.10f, 0.07f)
        if (saver.active) {
            saver.draw()
            if (shotWanted) { shotWanted = false; try { File("$hook-shot.png").writeBytes(Png.encode(gfx.readPixels())) } catch (e: Exception) { Log.i("shot: $e") } }
            val swapAt = nowMs(); gfx.swap(); saver.drawn(nowMs() - swapAt); return
        }
        // the manual covers the screen (the note still shows over it, e.g. a page that could not be read)
        manualView?.let { it.draw(theme); note?.takeIf { nowMs() < noteUntil }?.let { n -> text.get(n, 17f, maxW = W - 40)?.let { t -> gfx.draw(t, (W - t.w) / 2f, H * 0.86f, t.w.toFloat(), t.h.toFloat()) } }; gfx.swap(); return }
        wall?.let { gfx.draw(it, 0f, 0f, W.toFloat(), H.toFloat()) }
        scrim?.let { gfx.draw(it, 0f, 0f, W.toFloat(), H * 0.26f) }
        val n = items.size
        val slot = if (layout == ShelfLayout.SHELF) currentSlot() else null
        val lineTo = if (slot == null) SHELF_LINE_NO_SLOT else SHELF_LINE
        if (abs(lineTo - shelfLine) < 0.001f) shelfLine = lineTo else { shelfLine += (lineTo - shelfLine) * 0.22f; dirty = true }
        val slotTop = (H - SLOT_H).toFloat()
        val mouthY = slot?.let { slotTop + SLOT_H * it.mouth } ?: H.toFloat()
        slot?.let { gfx.draw(it.back, 0f, slotTop, W.toFloat(), SLOT_H.toFloat()) }
        val ia = infoAmount()
        if (n > 0) {
            val spacing = W / 2.5f
            val looping = wrap && n >= 3
            val first = floor(pos).toInt() - 3; val last = floor(pos).toInt() + 4
            val ks = (first..last).filter { looping || it in 0 until n }
            // ask for the pictures nearest first, so the selected cart comes first
            for (k in ks.sortedBy { abs(it - pos) }) items[ring(k, n)].let { carts.want(it.key, it.make) }
            if (layout == ShelfLayout.SHELF) for (k in ks.sortedByDescending { abs(it - pos) }) {
                val off = k - pos
                if (abs(off) > 2.6f) continue
                val idx = ring(k, n)
                var scale = 1f + 0.28f * max(0f, 1f - abs(off))
                // game info open: the other carts fade, the selected one moves to the left part and shrinks a little
                var alpha = 1f
                if (ia > 0f) { if (idx != ring(sel, n)) { alpha = 1f - ia; if (alpha <= 0.01f) continue } else scale *= 1f - 0.18f * ia }
                var cx = W / 2f + off * spacing
                if (ia > 0f && idx == ring(sel, n)) cx += (W * 0.215f - cx) * ia
                drawCart(idx, cx, H * shelfLine, W * 0.33f * scale, H * 0.44f * scale, alpha, mouthY)
            }
            if (layout == ShelfLayout.GRID) drawGrid(n, ia)
            if (layout == ShelfLayout.LIST) drawList(n, ia)
            slot?.let { gfx.draw(it.front, 0f, slotTop, W.toFloat(), SLOT_H.toFloat()) }
            items.getOrNull(ring(sel, n))?.takeIf { ia < 1f && layout != ShelfLayout.LIST }?.let { it ->
                text.get(it.title, 27f, maxW = (W * 0.86f).toInt())?.let { t -> gfx.draw(t, (W - t.w) / 2f, H * 0.08f - t.h / 2f, t.w.toFloat(), t.h.toFloat(), 1f - ia) }
                text.get(it.subtitle, 16f, color = 0xffd9d4ca.toInt(), maxW = (W * 0.9f).toInt())?.let { t -> gfx.draw(t, (W - t.w) / 2f, H * 0.155f - t.h / 2f, t.w.toFloat(), t.h.toFloat(), 1f - ia) }
            }
            // the info panel slides in from the right over the right 58%
            info?.takeIf { ia > 0f }?.draw(W * 0.42f + (1f - ia) * W * 0.6f, 8f, W * 0.58f - 8f, H - 16f, ia)
        } else {
            // its own lines (the text has line breaks), each wrapped to the screen, centred
            val lines = tr("setup.no_games_yet", "path" to (esde.romsDir?.path ?: storage.path)).split('\n').flatMap { text.wrap(it, 18f, W - 60, 3) }
            lines.forEachIndexed { i, l ->
                text.get(l, 18f, maxW = W - 40)?.let { t -> gfx.draw(t, (W - t.w) / 2f, H * 0.42f - lines.size * 13f + i * 26f, t.w.toFloat(), t.h.toFloat()) }
            }
        }
        note?.takeIf { nowMs() < noteUntil }?.let { n ->
            text.get(n, 17f, maxW = W - 40)?.let { t -> gfx.draw(t, (W - t.w) / 2f, H * 0.86f, t.w.toFloat(), t.h.toFloat()) }
        }
        drawBattery()
        menu?.let { menuView.draw(it, theme, W, H) }
        keyboard?.let { drawKeyboard(it) }
        qr?.let { q ->
            gfx.rect(0f, 0f, W.toFloat(), H.toFloat(), 0xee000000.toInt())
            val side = q.w.toFloat() // drawn 1:1, every module a whole number of pixels
            gfx.draw(q, (W - side) / 2, (400 - side) / 2 + 10, side, side)
            text.get(tr("ui.qr_scan_hint"), 15f, color = 0xfff6f4ef.toInt(), maxW = W - 60)?.let { gfx.draw(it, (W - it.w) / 2f, 410f, it.w.toFloat(), it.h.toFloat()) }
        }
        // remote testing: `touch /tmp/imadedis-shot` saves this frame as /tmp/imadedis-shot.png
        if (shotWanted) { shotWanted = false; try { File("$hook-shot.png").writeBytes(Png.encode(gfx.readPixels())) } catch (e: Exception) { Log.i("shot: $e") } }
        gfx.swap()
    }


    // ------------------------------------------------------------------ one cart, anywhere (shelf, grid, list)
    /**
     * The cart at `idx` standing at (cx, bottomLine) in a boxW x boxH box: its picture (bare after a
     * tear, the old one while a new one loads), turned over, jewel-case sizing, insert / eject (into the
     * slot on the shelf; shrinking away in the grid and list), disc spin, wipe sweep and film tear.
     */
    fun drawCart(idx: Int, cx: Float, bottomLine: Float, boxW: Float, boxH: Float, alpha: Float, mouthY: Float) {
        val item = items[idx]
        val fresh = carts.want(item.key, item.make)
        if (fresh != null) keepKey.remove(idx)
        var t = bareTex?.takeIf { it.first == idx }?.second ?: tear?.takeIf { it.index == idx }?.bare
            ?: fresh ?: keepKey[idx]?.let { carts.peek(it) } ?: return
        // turned over: squeezed to nothing and back, the board showing for the second half
        var flipX = 1f; var onBack = false
        if (idx == backIndex) {
            val p = if (backTex == null && backOpening) 0f else ((nowMs() - flipStart) / (FLIP_MS * slowMo)).toFloat().coerceIn(0f, 1f)
            val showBack = if (backOpening) p >= 0.5f else p < 0.5f
            backTex?.takeIf { showBack }?.let { t = it; onBack = true }
            flipX = abs(kotlin.math.cos(p * PI.toFloat()))
            if (!backOpening && p >= 1f) { closeBackNow(); flipX = 1f; onBack = false }
        }
        // a cased disc: the disc (not the case) fills the box, so the case stands out round it,
        // and the picture drops so the disc's bottom stays on the line (Android's Item.cased)
        val cased = item.cased && !onBack
        val fw = if (cased) ShelfLook.JEWEL_W else 1f; val fh = if (cased) ShelfLook.JEWEL_H else 1f
        val kk = min(boxW * fw / t.w, boxH * fh / t.h)
        val dw = t.w * kk; val dh = t.h * kk
        val bottom = bottomLine + (if (cased) dh * (1f - 1f / fh) / 2f else 0f)
        if (alpha > 0.5f) cartHits += idx to floatArrayOf(cx - dw / 2, bottom - dh, dw, dh)
        val depth = seatDepth(idx)
        if (depth > 0f && layout == ShelfLayout.SHELF) {
            // going into the slot: down until its top passes the slot's mouth, clipped there
            gfx.clipAbove(mouthY)
            val yy = bottom - dh + depth * (mouthY - (bottom - dh) + 2f)
            // discs turn 1.5 times on the way in (and out), as on Android
            if (item.round) drawTurned(t, cx - dw / 2, yy, dw, dh, depth * 540f) else gfx.draw(t, cx - dw / 2, yy, dw, dh)
            gfx.unclip()
        } else if (depth > 0f) {
            // grid / list: no slot, so it shrinks toward its middle and fades (discs still turn)
            val k = 1f - 0.85f * depth; val cy = bottom - dh / 2
            if (item.round) drawTurned(t, cx - dw * k / 2, cy - dh * k / 2, dw * k, dh * k, depth * 540f)
            else gfx.draw(t, cx - dw * k / 2, cy - dh * k / 2, dw * k, dh * k, alpha * (1f - depth))
        } else gfx.draw(t, cx - dw * flipX / 2, bottom - dh, dw * flipX, dh, alpha)
        if (idx == shineIndex && !drawShine(cx - dw / 2, bottom - dh, dw, dh)) shineIndex = -1
        tear?.takeIf { it.index == idx }?.let { tr0 ->
            if (!drawTear(tr0, cx - dw / 2, bottom - dh, dw, dh)) {
                // film gone: the bare cart goes in
                gfx.delete(tr0.film); tear = null; tearBusy = false
                bareTex?.let { gfx.delete(it.second) }
                bareTex = tr0.index to tr0.bare
                seat = Seat(tr0.index, nowMs(), true, tr0.game)
            }
        }
    }

    // ------------------------------------------------------------------ grid and list (Display > Systems / Games shown as)
    var layout = ShelfLayout.SHELF
    var gridScroll = -1f
    var listScroll = -1f
    fun gridCols() = 5
    /** Eases toward `to` (-1 = jump there); keeps drawing while it moves. */
    fun easeTo(cur: Float, to: Float): Float { if (cur < 0f || abs(to - cur) < 0.002f) return to; dirty = true; return cur + (to - cur) * 0.22f }
    fun layoutFor(systemsShelf: Boolean) = when (data.settings().optString(if (systemsShelf) "layoutSystems" else "layoutGames", "shelf")) {
        "grid" -> ShelfLayout.GRID; "list" -> ShelfLayout.LIST; else -> ShelfLayout.SHELF
    }

    fun drawGrid(n: Int, ia: Float) {
        val cols = gridCols()
        val top = H * 0.2f; val bottomEdge = H - 6f
        val cellW = W * 0.94f / cols; val cellH = cellW * 0.86f
        val x0 = (W - cellW * cols) / 2
        val rows = (n + cols - 1) / cols
        val visible = (bottomEdge - top) / cellH
        val want = (sel / cols - (visible - 1f) / 2f).coerceIn(0f, max(0f, rows - visible))
        gridScroll = easeTo(gridScroll, want)
        val firstRow = floor(gridScroll).toInt().coerceAtLeast(0); val lastRow = min(rows - 1, (gridScroll + visible).toInt() + 1)
        val idx = ArrayList<Int>()
        for (r in firstRow..lastRow) for (c in 0 until cols) { val i = r * cols + c; if (i < n) idx += i }
        for (i in idx.sortedBy { abs(it - sel) }) carts.want(items[i].key, items[i].make) // nearest first
        gfx.clipBelow(top - cellH * 0.12f)
        for (i in idx.sortedBy { if (it == sel) 1 else 0 }) {
            val r = i / cols; val c = i % cols
            var cx = x0 + (c + 0.5f) * cellW
            var bottom = top + (r - gridScroll + 1f) * cellH - cellH * 0.08f
            val selected = i == sel
            var bw = cellW * 0.84f * (if (selected) 1.12f else 1f); var bh = cellH * 0.84f * (if (selected) 1.12f else 1f)
            var alpha = 1f
            if (ia > 0f) { if (!selected) { alpha = 1f - ia; if (alpha <= 0.01f) continue } else { cx += (W * 0.215f - cx) * ia; bottom += (H * shelfLine - bottom) * ia; bw += (W * 0.29f - bw) * ia; bh += (H * 0.4f - bh) * ia } }
            if (selected && ia < 1f) gfx.rect(cx - cellW * 0.5f, bottom - cellH * 0.98f, cellW, cellH * 1.04f, (((1f - ia) * 150).toInt() shl 24) or (theme.row and 0xffffff))
            drawCart(i, cx, bottom, bw, bh, alpha, H.toFloat())
        }
        gfx.unclip()
    }

    fun drawList(n: Int, ia: Float) {
        val rowH = H * 0.072f
        val px = W * 0.04f; val pw = W * 0.5f; val top = H * 0.06f; val bot = H * 0.94f
        val half = ((bot - top) / rowH - 1f) / 2f
        val wantRow = if (n <= half * 2 + 1) half else sel.toFloat().coerceIn(half, max(half, n - 1 - half))
        listScroll = easeTo(listScroll, wantRow)
        val la = 1f - ia
        if (la > 0.01f) {
            gfx.rect(px, top, pw, bot - top, ((la * 0.82f * 255).toInt() shl 24) or (theme.panel and 0xffffff))
            gfx.clipBetween(top + 4, bot - 4)
            val mid = (top + bot) / 2
            val first = max(0, floor(listScroll - (mid - top) / rowH).toInt() - 1); val last = min(n - 1, (listScroll + (bot - mid) / rowH).toInt() + 1)
            for (i in first..last) {
                val y = mid + (i - listScroll) * rowH
                if (y > top && y < bot) rowHits += i to floatArrayOf(px, y - rowH / 2, pw, rowH)
                if (i == sel) gfx.rect(px + 6, y - rowH / 2 + 2, pw - 12, rowH - 4, ((la * 255).toInt() shl 24) or (theme.row and 0xffffff))
                val mark = if (items[i].game?.favorite == true) "\u2665 " else ""
                text.get(mark + items[i].title, rowH * 0.46f, color = if (i == sel) theme.sel else theme.text, shadow = false, maxW = (pw - 30).toInt())
                    ?.let { t -> gfx.draw(t, px + 14, y - t.h / 2f, t.w.toFloat(), t.h.toFloat(), la) }
            }
            gfx.unclip()
        }
        // the selected cart big on the right, its subtitle below; neighbours load next
        var cx = W * 0.775f; var bottom = H * 0.8f; var bw = W * 0.38f; var bh = H * 0.6f
        if (ia > 0f) { cx += (W * 0.215f - cx) * ia; bottom += (H * shelfLine - bottom) * ia; bw += (W * 0.29f - bw) * ia; bh += (H * 0.4f - bh) * ia }
        drawCart(sel, cx, bottom, bw, bh, 1f, H.toFloat())
        for (d in 1..3) for (i in listOf(sel - d, sel + d)) if (i in 0 until n) carts.want(items[i].key, items[i].make)
        items.getOrNull(sel)?.subtitle?.takeIf { la > 0.01f }?.let { sub ->
            text.get(sub, 15f, color = 0xffd9d4ca.toInt(), maxW = (W * 0.42f).toInt())?.let { t -> gfx.draw(t, cx - t.w / 2f, bottom + 14, t.w.toFloat(), t.h.toFloat(), la) }
        }
    }

    private fun ring(k: Int, n: Int) = ((k % n) + n) % n

    /** The on-screen keyboard: title, what's typed (masked but for the last letter), the keys. */
    fun drawKeyboard(k: Keyboard) {
        val t = theme
        gfx.rect(0f, 0f, W.toFloat(), H.toFloat(), 0xaa000000.toInt())
        val pw = 640f; val ph = 300f; val px = (W - pw) / 2; val py = (H - ph) / 2
        gfx.rect(px, py, pw, ph, (t.panel and 0x00FFFFFF) or 0xF4000000.toInt())
        text.get(k.title, 19f, color = t.text, shadow = false, maxW = (pw - 30).toInt())?.let { gfx.draw(it, (W - it.w) / 2f, py + 12, it.w.toFloat(), it.h.toFloat()) }
        gfx.rect(px + 20, py + 46, pw - 40, 34f, t.row)
        val shown = if (k.masked && k.text.isNotEmpty()) "•".repeat(k.text.length - 1) + k.text.last() else k.text
        text.get(shown, 18f, color = t.sel, shadow = false, maxW = (pw - 60).toInt())?.let { gfx.draw(it, px + 30, py + 46 + (34 - it.h) / 2f, it.w.toFloat(), it.h.toFloat()) }
        val keyW = (pw - 40) / 10; val keyH = 38f
        for (r in k.keys.indices) for (c in 0 until 10) {
            val kx = px + 20 + c * keyW; val ky = py + 92 + r * (keyH + 4)
            val sel = r == k.row && c == k.col
            keyHits += (r to c) to floatArrayOf(kx, ky, keyW, keyH)
            gfx.rect(kx + 2, ky, keyW - 4, keyH, if (sel) t.row else (t.panel and 0x00FFFFFF) or 0xFF000000.toInt() or 0x00202020)
            val ch = k.keys[r][c].toString()
            text.get(ch, 18f, color = if (sel) t.sel else t.text, shadow = false)?.let { gfx.draw(it, kx + (keyW - it.w) / 2f, ky + (keyH - it.h) / 2f, it.w.toFloat(), it.h.toFloat()) }
        }
        text.get(tr("ui.keyboard_hint"), 13f, color = t.dim, shadow = false, maxW = (pw - 30).toInt())?.let { gfx.draw(it, (W - it.w) / 2f, py + ph - 26, it.w.toFloat(), it.h.toFloat()) }
    }

    /** Top right: a small battery, filled to its level (red under 15%, green while charging), and the percent. */
    fun drawBattery() {
        val (pc, charging) = batteryNow ?: return
        val x = W - 54f; val y = 12f; val w = 30f; val h = 14f
        val ink = 0xddf6f4ef.toInt()
        gfx.rect(x, y, w, h, ink); gfx.rect(x + 1.5f, y + 1.5f, w - 3, h - 3, 0xcc000000.toInt())
        gfx.rect(x + w, y + 4, 3f, h - 8, ink)
        val fill = if (charging) 0xff6fcf6f.toInt() else if (pc < 15) 0xffe05050.toInt() else ink
        gfx.rect(x + 3, y + 3, (w - 6) * pc.coerceIn(0, 100) / 100f, h - 6, fill)
        text.get("$pc%", 13f, color = ink)?.let { t -> gfx.draw(t, x - t.w - 4, y + (h - t.h) / 2f, t.w.toFloat(), t.h.toFloat()) }
    }

    /** 0 = on the shelf, 1 = all the way into the slot (smootherstep, as Android's). */
    fun seatDepth(index: Int): Float {
        val st = seat ?: return 0f
        if (index != st.index) return 0f
        if (st.waitingSince >= 0) return 1f
        val t = ((nowMs() - st.start) / slowMo).toFloat()
        fun ease(x: Float) = x * x * x * (x * (x * 6f - 15f) + 10f)
        return if (st.inserting) ease((t / SEATED_MS.toFloat()).coerceIn(0f, 1f)) else 1f - ease((t / EJECT_MS.toFloat()).coerceIn(0f, 1f))
    }

    fun stepSeat(st: Seat) {
        if (st.waitingSince >= 0) {
            val ready = items.getOrNull(st.index)?.let { carts.ready(it.key) } == true
            if (!ready && nowMs() - st.waitingSince < 3000) return
            st.waitingSince = -1.0
            sounds.play(Sounds.Sfx.EJECT)
            st.start = nowMs() + sounds.clickMs(Sounds.Sfx.EJECT) + sounds.latencyMs
            return
        }
        val t = (nowMs() - st.start) / slowMo
        if (st.inserting) {
            // the click lands when the cart looks seated (97% in at 85% of the way), allowing for the clip's lead and ALSA's delay
            if (!st.clicked && t >= SEATED_MS * 0.85 - sounds.clickMs(Sounds.Sfx.INSERT) - sounds.latencyMs) { st.clicked = true; sounds.play(Sounds.Sfx.INSERT) }
            if (!st.done && t >= INSERT_MS) {
                st.done = true
                val g = st.game ?: return
                autoSync(leaving = true, wait = Platform.name == "BaseOS")
                val why = retroArch.launch(g) { web.stop(); sounds.stop(); gfx.release(); input.close() }
                if (why == null) { gameStarted(); return } // desktop: running beside IMadeDis, the cart stays in the slot
                // could not start: the cart comes back out
                Log.i("could not start ${g.name}: $why")
                note = why; noteUntil = nowMs() + 4000
                seat = Seat(st.index, nowMs(), false, null)
            }
        } else if (t >= EJECT_MS) seat = null
    }

    /** Back from a game: the shelf it was started from, on that game; the cart comes back out of the slot. */
    fun cameBack(rec: dev.imadedis.json.JSONObject) {
        post { afterStartUpdates() }
        val gameSys = rec.optString("system")
        val sys = library.shelfOf(gameSys)
        if (systems.any { it.first == sys }) {
            systemSel[null] = systems.indexOfFirst { it.first == sys }
            openSystem(sys)
            items.indexOfFirst { it.game?.id == rec.optString("id") && it.game.system == gameSys }.takeIf { it >= 0 }?.let {
                sel = it; pos = it.toFloat()
                // the cart comes back out of the slot, on its click, once its picture is ready (stepSeat)
                seat = Seat(it, 0.0, false, null).apply { waitingSince = nowMs() }
            }
        }
        autoSync()
    }

    /** Desktop: the game runs beside IMadeDis, which steps aside and only waits (no drawing, no sound, buttons ignored). */
    var gameRunning = false
    var ignoreInputUntil = 0.0
    /** IMadeDis steps aside this long after the start: the shelf (cart in the slot) stays up while the emulator loads, not the bare desktop. */
    var hideAt = -1.0
    var hidden = false
    /** When the game started, and whether its window has taken over (IMadeDis's window lost the focus). */
    var gameStartedAt = 0.0
    var gameInFront = false
    /**
     * IMadeDis stays on screen (the cart in the slot) until the emulator's window takes the focus, as
     * ES-DE does: EmuDeck's launcher scripts take a few seconds (Dolphin's runs git pull twice) and a
     * timed step aside left the bare desktop showing. Only if no window has taken over after
     * [HIDE_FALLBACK_MS] does IMadeDis minimise itself, in case the emulator opened behind it.
     */
    fun gameStarted() {
        saver.stop()
        gameRunning = true
        gameStartedAt = nowMs(); gameInFront = false
        sounds.stop()
        hideAt = nowMs() + HIDE_FALLBACK_MS
    }
    fun gameEnded(rec: dev.imadedis.json.JSONObject) {
        gameRunning = false
        saver.input() // the time away was not idle time on the shelf
        hideAt = -1.0
        gfx.show(); hidden = false // in front again (also when it was never minimised)
        sounds.hold(true)
        ignoreInputUntil = nowMs() + 600 // the press that quit the game must not act here
        // no library reload: only the play log changed, and the shelves read it as they are built
        if (system != null) systemSel[system] = sel
        showSystems()
        cameBack(rec)
        rec.optString("error").takeIf { it.isNotEmpty() }?.let { note = it; noteUntil = nowMs() + 8000 }
        dirty = true
    }

    // ------------------------------------------------------------------ main loop
    fun loop() {
        var frames = 0; var windowStart = nowMs(); var worst = 0.0; var last = nowMs()
        val times = ArrayList<Double>()
        var firstFrame = true
        var noteShown = false
        var loops = 0
        while (true) {
            if (gameRunning) {
                input.poll(); input.released // dropped
                postLock.withLock2 { val p = ArrayList(posts); posts.clear(); p }.forEach { it() }
                val rec = retroArch.poll()
                if (rec == null) {
                    if (!gameInFront && !input.focused) {
                        gameInFront = true; hideAt = -1.0
                        Log.i("the game's window took over after ${(nowMs() - gameStartedAt).toInt()} ms")
                    }
                    if (hideAt >= 0 && nowMs() >= hideAt) { hideAt = -1.0; hidden = true; gfx.hide(); Log.i("no game window in front after ${(HIDE_FALLBACK_MS / 1000).toInt()} s: IMadeDis minimised") }
                    platform.posix.usleep(50_000u); continue
                }
                gameEnded(rec)
            }
            input.textMode = keyboard != null
            if (nowMs() < ignoreInputUntil) { input.poll(); input.released } else {
                for (b in input.poll()) press(b)
                input.typed.takeIf { it.isNotEmpty() }?.let { t -> keyboard?.let { it.text += t; dirty = true } }
                for (p in input.pointer) pointer(p)
            }
            for (b in input.released) { if (b == Input.Button.B) releaseB(); if (b == Input.Button.START) releaseStart() }
            if (captureUntil >= 0 && nowMs() > captureUntil) input.keys?.cancelCapture()
            if (bHeldAt >= 0 && nowMs() - bHeldAt >= WIPE_HOLD_MS) { bHeldAt = -1.0; if (bIndex == sel) wipe(bIndex); dirty = true }
            postLock.withLock2 { val p = ArrayList(posts); posts.clear(); p }.forEach { it(); dirty = true }
            if (loops++ % 20 == 0) remoteControl()
            if (loops % 30 == 0) { checkLid(); checkIdle() }
            scrapeTick()
            linkLoop()
            if (nowMs() - batteryAt > 2_000) { // cheap sysfs reads; charging shows within 2 s
                batteryAt = nowMs()
                device.battery().let { if (it != batteryNow) { batteryNow = it; dirty = true } }
            }
            if (dozing) { platform.posix.usleep(16_000u); continue }
            if (carts.frame()) dirty = true // finished carts went up to the GPU
            val target = sel.toFloat()
            var moving = abs(target - pos) > 0.0005f
            if (moving) { pos += (target - pos) * 0.25f; if (abs(target - pos) < 0.002f) pos = target }
            seat?.let { st -> stepSeat(st); moving = true }
            val canSave = menu == null && keyboard == null && info == null && manualView == null && seat == null && tear == null &&
                backIndex < 0 && qr == null && items.isNotEmpty()
            if (saver.tick(canSave)) moving = true
            if (tear != null || shineIndex >= 0 || backIndex >= 0 || keepKey.isNotEmpty() || info != null || manualView != null) moving = true
            else if (!moving && loops % 10 == 0) prepareSelectedTear()
            val noteNow = note != null && nowMs() < noteUntil
            if (noteNow != noteShown) { dirty = true; noteShown = noteNow }
            // nothing changed: don't draw (the shelf is still), sleep a little and look again
            // the screensaver's pictures fall due every 16-40 ms: look often (2 ms) so each goes up on the next refresh,
            // not a 16 ms nap later (that dropped and delayed frames unevenly: choppy video on the Deck)
            if (!dirty && !moving) { platform.posix.usleep(if (saver.active) 2_000u else 16_000u); last = nowMs(); continue }
            dirty = false
            frame()
            if (firstFrame) { Log.i("first frame at ${(nowMs() - t0).toInt()} ms"); firstFrame = false; post { afterStartUpdates() } }
            val now = nowMs()
            worst = max(worst, now - last); times += now - last; last = now
            frames++
            if (now - windowStart >= 30000 && frames > 0) {
                Log.i("$frames frames in ${((now - windowStart) / 1000).toInt()} s, worst ${worst.toInt()} ms, rss ${rssKb()} kB")
                times.clear(); frames = 0; windowStart = now; worst = 0.0
            }
        }
    }

    /** Testing over SSH: select an item or press a button from a file in /tmp. */
    /** Remote testing: animations this many times slower while /tmp/imadedis-slow holds a number (screen grabs take ~1 s here). */
    var slowMo = 1.0
    var shotWanted = false
    fun remoteControl() {
        if (File("$hook-shot").exists()) { platform.posix.remove("$hook-shot"); shotWanted = true; dirty = true }
        slowMo = readFile("$hook-slow")?.decodeToString()?.trim()?.toDoubleOrNull()?.coerceIn(1.0, 100.0) ?: 1.0
        readFile("$hook-goto")?.decodeToString()?.trim()?.toIntOrNull()?.let {
            platform.posix.remove("$hook-goto"); sel = it.coerceIn(0, max(0, items.size - 1))
        }
        readFile("$hook-key")?.decodeToString()?.trim()?.let { k ->
            platform.posix.remove("$hook-key")
            Input.Button.values().firstOrNull { it.name.equals(k, ignoreCase = true) }?.let { Log.i("remote $it"); press(it); if (it == Input.Button.START) releaseStart() }
        }
    }
}

/** withLock without the import clash in this file. */
inline fun <T> dev.imadedis.io.Lock.withLock2(block: () -> T): T { lock(); try { return block() } finally { unlock() } }
