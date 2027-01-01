package dev.imadedis.launcher.ui

import dev.imadedis.launcher.LoadingScreen
import dev.imadedis.i18n.locale
import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.os.Environment
import android.os.Handler
import android.os.Looper
import dev.imadedis.Log
import dev.imadedis.launcher.AppUpdates
import dev.imadedis.launcher.Updates
import android.view.WindowInsets
import android.view.WindowInsetsController
import dev.imadedis.launcher.AppState
import dev.imadedis.launcher.Apps
import dev.imadedis.launcher.MenuLayout
import dev.imadedis.launcher.MenuTree
import dev.imadedis.launcher.Bezels
import dev.imadedis.library.Game
import dev.imadedis.library.LaunchError
import dev.imadedis.library.Look
import dev.imadedis.library.Money
import dev.imadedis.library.ShelfLife
import dev.imadedis.library.ShelfLog
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.art.ShelfLook
import java.util.concurrent.ConcurrentHashMap
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.util.concurrent.Executors

/**
 * Stage 3 launcher (also the Home app): systems shelf -> games shelf -> launch by Intent.
 * A/tap = open or play, B/back = up, Y/long-press = favorite, L1/R1 = previous/next shelf,
 * Select/Start = companion screen, Home while in front = back to the systems shelf.
 */
class LauncherActivity : Activity(), ShelfView.Listener, Screensaver.Listener, GameInfo.Listener {
    private lateinit var shelf: ShelfView
    private lateinit var art: ArtCache
    private val state by lazy { AppState.get(this) }
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** One entry on the systems shelf: a system, or the Favorites collection. */
    private class Row(val key: String, val title: String, val count: Int, val theme: String?)

    private var rows: List<Row> = emptyList()
    private var games: List<Game> = emptyList()
    /** Shelf Life per game ("system/id"), and play time to show; refreshed with every shelf load. */
    private val looks = ConcurrentHashMap<String, Look>()
    /** Dust on each system's picture, by system name. */
    private val consoleLooks = ConcurrentHashMap<String, Look>()
    /** The last picture shown per game, kept on screen while a new look is drawn. */
    private val lastArt = ConcurrentHashMap<String, Bitmap>()
    private lateinit var sounds: Sounds
    /** Back from a game: eject the cart once the shelf is rebuilt. */
    private var pendingEject = false
    private val playSecs = ConcurrentHashMap<String, Long>()
    /** null = systems shelf, else the row key whose games are shown. */
    private var openKey: String? = null
    private var rowIndex = 0
    private val gameIndex = HashMap<String, Int>()
    private var wallpaperName: String? = null
    @Volatile private var launching = false
    private lateinit var saver: Screensaver
    private lateinit var loading: LoadingView
    /** Last button press or touch (uptime ms), for the screensaver. */
    @Volatile private var lastInput = SystemClock.uptimeMillis()
    /** The key that ended the screensaver: its release must not reach the shelf. */
    private var swallowUp = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val font = try { Typeface.createFromAsset(assets, "theme/label.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }
        art = ArtCache(assets, font, { ArtCache.storeDir(this) }) { shelf.invalidate() }
        sounds = Sounds(assets) { state.data.settings().optBoolean("sounds", true) }
        shelf = ShelfView(this, font)
        shelf.listener = this
        shelf.artFrame = { art.newFrame() }
        shelf.artHint = { art.hint = it }
        saver = Screensaver(this, font)
        saver.listener = this
        saver.systemName = { systemName(it) }
        info = GameInfo(this, font).also { it.listener = this; it.loadPicture = { f -> art.file(f, 1000) } }
        manual = ManualView(this, font).also { it.onClosed = { if (info.showing) info.bringToFront() } }
        loading = LoadingView(this, font).also { it.contentDescription = tr("ui.loading_your_library") }
        setContentView(android.widget.FrameLayout(this).apply { addView(shelf); addView(loading); addView(saver); addView(info); addView(manual) })
        registerReceiver(screenReceiver, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        shelf.requestFocus()
        openKey = savedInstanceState?.getString("open")
        rowIndex = savedInstanceState?.getInt("row") ?: 0
        io.execute {
            val chrome = ShelfView.Chrome(
                art.asset("theme/slot_back_dark.png", 1920), art.asset("theme/slot_front_dark.png", 1920),
                art.asset("theme/title_scrim.png", 1920), art.asset("theme/favorite.png"), art.asset("theme/completed.png"))
            main.post { shelf.chrome = chrome }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("open", openKey)
        out.putInt("row", rowIndex)
    }

    /** Home pressed: when we are already in front, go back to the systems shelf. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shelf.menu = null
        // Android pauses us before delivering this, so "in front" is told by the flag: coming back
        // from another app sets BROUGHT_TO_FRONT, a Home press while IMadeDis is showing does not.
        val alreadyHome = intent.flags and Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT == 0
        if (alreadyHome && intent.hasCategory(Intent.CATEGORY_HOME) && openKey != null) showSystems()
    }

    override fun onResume() {
        super.onResume()
        immersive()
        io.execute { dev.imadedis.App.applyLanguage(state.data) } // the device language may have changed
        io.execute { if (Environment.isExternalStorageManager()) main.post { autoSync() } }
        launching = false
        inFront = true
        lastInput = SystemClock.uptimeMillis(); saverSpent = false
        wakeWarming()
        if (screenOn()) saver.wake()
        io.execute {
            val st = try { Screensaver.Settings.read(state.data, state.esde) } catch (_: Exception) { null }
            main.post { saver.settings = st }
        }
        main.removeCallbacks(idleCheck); main.postDelayed(idleCheck, 5000)
        state.onLinkArrived = { linkArrived() }
        main.removeCallbacks(linkTick); main.post(linkTick); linkUpdate()
        io.execute {
            val st = state.data.settings()
            val theme = ShelfView.MenuTheme.byId(st.optString("menuTheme", "default")); val large = st.optBoolean("largeText", false)
            main.post { shelf.menuTheme = theme; shelf.largeText = large }
        }
        // IMadeDis Web: on demand by default; "Keep IMadeDis Web running" starts the background service
        io.execute { try { dev.imadedis.companion.IMadeDisWeb.apply(this) } catch (e: Exception) { Log.w(TAG, "web", e) } }
        if (isWebMenu(shelf.menu)) io.execute { dev.imadedis.companion.IMadeDisWeb.acquire(this, "panel") }
        state.playLog.returned()?.let {
            Log.i(TAG, "back from ${it.optString("name")} after ${(it.optLong("end") - it.optLong("start")) / 1000}s")
            pendingEject = true
        }
        refresh()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    private fun immersive() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ------------------------------------------------------------------ data (io thread)
    private fun loadRows(): List<Row> {
        consoles = try { systemArtIsConsoles() } catch (_: Exception) { false }
        val sys = try { state.library.shelves().filter { it.gameCount > 0 } } catch (e: Exception) {
            Log.e(TAG, "library", e); emptyList()
        }
        val members = sys.associate { s -> s.def.name to state.library.shelfMembers(s.def.name) }
        val all = sys.flatMap { s -> state.library.shelfGames(s.def.name).orEmpty() }
        val favCount = all.count { it.favorite }
        // Shelf Life: note games seen for the first time (dust starts then), and work out looks
        try {
            val now = ShelfStore.nowSecs()
            state.shelf.update { it.see(all.map { g -> g.system to g.id } + sys.map { s -> s.def.name to ShelfLog.CONSOLE }, now) }
            computeLooks(all, now)
            val dustOn = state.shelf.switches().dust
            state.shelf.read { log ->
                val bySystem = all.groupBy { it.system }
                for (s in sys) consoleLooks[s.def.name] = log.consoleLook(s.def.name, members[s.def.name].orEmpty().flatMap { bySystem[it].orEmpty() }, now, dustOn)
            }
        } catch (e: Exception) { Log.e(TAG, "shelf life", e) }
        for (s in sys) {
            val t = s.def.theme ?: s.def.name
            consoleStamps[t] = try { (state.consoles.custom(t) ?: state.consoles.scraped(t))?.lastModified() ?: 0L } catch (_: Exception) { 0L }
        }
        val out = ArrayList<Row>()
        if (favCount > 0) out += Row(FAVORITES, tr("ui.favorites"), favCount, null)
        sys.forEach { out += Row(it.def.name, it.def.fullName, it.gameCount, it.def.theme ?: it.def.name) }
        return out
    }

    private fun loadGames(key: String): List<Game> {
        val lib = state.library
        if (key == FAVORITES) {
            return lib.systems().flatMap { s -> lib.games(s.def.name).orEmpty().filter { it.favorite } }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortName })
        }
        val g = lib.shelfGames(key).orEmpty()
        // ES-DE's "Sort favorite games above non-favorites" (on by default)
        val favFirst = state.esde.setting("FavoritesFirst")?.let { it != "false" } ?: true
        return if (favFirst) g.sortedByDescending { it.favorite } else g
    }

    private fun gkey(g: Game) = "${g.system}/${g.id}"

    /** For an app's cart key: a new icon comes with a new version. */
    private fun appVersion(g: Game): String = try {
        g.androidPackage?.substringBefore('/')?.trim()?.let { "v" + packageManager.getPackageInfo(it, 0).longVersionCode }.orEmpty()
    } catch (_: Exception) { "" }

    private fun computeLooks(list: List<Game>, now: Long = ShelfStore.nowSecs()) {
        val sw = state.shelf.switches()
        state.shelf.read { log ->
            for (g in list) {
                looks[gkey(g)] = log.look(g, now, sw.wrap, sw.dust, sw.wear)
                if (g.media["physicalmedia"] == null) plastics[gkey(g)] =
                    if (g.system == ANDROID_APPS) appVersion(g) else plasticOf(g)?.code.orEmpty()
                playSecs[gkey(g)] = log.kept(g).seconds
            }
        }
    }

    private fun systemName(key: String) = (state.library.shelves().firstOrNull { it.def.name == key }?.def ?: state.library.systemDefs()[key])?.fullName ?: key

    private fun refresh() {
        if (Environment.isExternalStorageManager()) try { state.data.moveOldFolder() } catch (e: Exception) { Log.w(TAG, "data folder", e) }
        if (!Environment.isExternalStorageManager()) {
            loading.hide()
            shelf.setItems(emptyList(), 0)
            shelf.notice = tr("ui.imadedis_needs_all_files_access_to")
            return
        }
        val firstLoad = rows.isEmpty()
        if (firstLoad) loading.show()
        io.execute {
            if (firstLoad) {
                // IMadeDis or YouMadeDis, or the user's picture (fitted to the screen, so no bigger than it)
                val ch = LoadingScreen.choose(state.data)
                val pic = ch.picture?.let { f -> try { art.file(f, maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)) } catch (_: Exception) { null } }
                main.post { loading.set(ch.word ?: if (pic == null) LoadingScreen.I_MADE_DIS else null, pic) }
            }
            if (!gamesFolderReady()) { main.post { loading.hide() }; return@execute }
            val t0 = System.currentTimeMillis()
            val r = try { loadRows() } catch (e: Exception) { main.post { loading.hide() }; throw e }
            val open = openKey
            val g = if (open != null) loadGames(open) else emptyList()
            Log.i(TAG, "library: ${r.size} shelves in ${System.currentTimeMillis() - t0} ms")
            val wrapOn = state.data.settings().optBoolean("wrapShelves", false)
            main.post {
                loading.hide()
                shelf.wrap = wrapOn
                rows = r
                // the selected system first, then outwards along the shelf
                val sysKeys = r.map { it.key }.filter { it != FAVORITES }
                val here = sysKeys.indexOf(open ?: r.getOrNull(rowIndex)?.key).coerceAtLeast(0)
                startWarming(sysKeys.indices.sortedBy { kotlin.math.abs(it - here) }.map { sysKeys[it] })
                when {
                    open != null && g.isNotEmpty() -> {
                        games = g; showGames(open)
                        if (pendingEject) { sounds.play(Sounds.Sfx.EJECT); shelf.eject(shelf.selected, if (sounds.on()) sounds.heardAfterMs(Sounds.Sfx.EJECT) else 0) }
                    }
                    else -> showSystems()
                }
                pendingEject = false
                afterLoadUpdates()
            }
        }
    }

    // ------------------------------------------------------------------ games folder
    /**
     * The games folder (ES-DE's ROM directory): IMadeDis's own choice (settings.json `romsDir`) once
     * made. Before that: if exactly one usual place has games in it, that is used (and saved);
     * otherwise, or when the chosen folder is gone (SD card out), the setup menu asks: use one of
     * the folders found, make a new one laid out like ES-DE's, or browse to one. Runs on [io].
     */
    private fun gamesFolderReady(): Boolean {
        val chosen = state.data.settings().optString("romsDir", "")
        if (chosen.isNotEmpty() && File(chosen).isDirectory) return true
        val found = findGamesFolders()
        val withGames = found.filter { it.systemsWithGames > 0 }
        if (chosen.isEmpty() && withGames.size == 1) {
            saveGamesFolder(withGames[0].dir)
            return true
        }
        main.post { shelf.setItems(emptyList(), 0); shelf.notice = null; setupMenu(found, missing = chosen.ifEmpty { null }) }
        return false
    }

    private val systemInfos by lazy { dev.imadedis.launcher.Launcher.tables(this).systemsXml?.let { dev.imadedis.library.GamesFolder.systemsOf(it) }.orEmpty() }
    private fun knownFolders() = systemInfos.map { it.folder.lowercase() }.toSet()

    private fun storageRoots(): List<File> =
        (getSystemService(STORAGE_SERVICE) as android.os.storage.StorageManager).storageVolumes.mapNotNull { it.directory?.toShared() }

    private fun volumeLabel(root: File): String {
        val v = (getSystemService(STORAGE_SERVICE) as android.os.storage.StorageManager).storageVolumes.firstOrNull { it.directory == root }
        return if (v == null || v.isPrimary) tr("setup.internal") else tr("setup.sd_card", "name" to (v.getDescription(this) ?: root.name))
    }

    private fun findGamesFolders(): List<dev.imadedis.library.GamesFolder.Found> {
        val esdeDir = state.esde.setting("ROMDirectory")?.let { File(it) }
        return dev.imadedis.library.GamesFolder.look(storageRoots(), listOfNotNull(esdeDir), knownFolders())
    }

    private fun saveGamesFolder(dir: File) {
        state.data.updateSettings { it.put("romsDir", dir.absolutePath) }
        state.library.reload()
    }

    private var setupFound: List<dev.imadedis.library.GamesFolder.Found> = emptyList()
    private var setupBack: (() -> Unit)? = null
    private var browseDir: File? = null
    /** What the folder browser picks: "games" (games folder) or "sync" (the sync folder). */
    private var browseFor = "games"
    private var browseBack: (() -> Unit)? = null

    private fun setupBackOr() { val f = setupFound; setupMenu(f, back = setupBack) }

    private fun setupMenu(found: List<dev.imadedis.library.GamesFolder.Found>, missing: String? = null, back: (() -> Unit)? = setupBack) {
        setupFound = found; setupBack = back
        val items = ArrayList<ShelfView.MenuItem>()
        found.forEachIndexed { i, f ->
            items += ShelfView.MenuItem(f.dir.path, if (f.systemsWithGames > 0) trn("setup.n_systems_with_games", f.systemsWithGames) else tr("setup.no_games_in_it"),
                f.dir.path == state.esde.romsDir?.path, id = "use:$i")
        }
        items += ShelfView.MenuItem(tr("setup.make"), tr("setup.make_note"), false, id = "make")
        items += ShelfView.MenuItem(tr("setup.choose"), tr("setup.choose_note"), false, id = "browse")
        if (back != null) items += ShelfView.MenuItem(tr("ui.back"), null, false, id = "back")
        val foot = when {
            missing != null -> tr("setup.missing", "path" to missing)
            found.isEmpty() -> tr("setup.none_found")
            else -> tr("setup.pick_one")
        }
        shelf.menu = ShelfView.Menu(tr("setup.title"), items, foot, 0, tag = "setup", back = back)
    }

    private fun makeMenu() {
        val roots = storageRoots()
        val items = roots.mapIndexed { i, r ->
            ShelfView.MenuItem(volumeLabel(r), File(r, "ROMs").path, false, id = "vol:$i")
        }
        shelf.menu = ShelfView.Menu(tr("setup.make_where"), items, tr("setup.make_where_note"), 0, tag = "make", back = { setupBackOr() })
    }

    private fun confirmMake(target: File) {
        shelf.menu = ShelfView.Menu(tr("setup.make_q"), listOf(
            ShelfView.MenuItem(tr("ui.cancel"), null, false, id = "cancel"),
            ShelfView.MenuItem(tr("setup.make_go"), target.path, false, id = "go"),
        ), trn("setup.make_confirm", systemInfos.distinctBy { it.folder.lowercase() }.size), 0, tag = "makeConfirm", back = { setupBackOr() })
    }

    private fun makeGamesFolder(target: File) {
        shelf.menu = null
        shelf.toast(tr("setup.making"), 10_000) // about ten seconds for ~200 folders on the Retroid
        io.execute {
            val made = try { dev.imadedis.library.GamesFolder.create(target, systemInfos) } catch (e: Exception) {
                main.post { shelf.toast(tr("setup.make_failed", "reason" to e.message), 3000); setupBackOr() }; return@execute
            }
            saveGamesFolder(target)
            main.post { setupBack = null; shelf.toast(trn("setup.made", made, "path" to target.path), 3000); refresh() }
        }
    }

    private fun browseDone() { browseFor = "games"; val b = browseBack; browseBack = null; b?.invoke() ?: run { shelf.menu = null } }

    // ------------------------------------------------------------------ Updates
    /** About > Check for updates' note: the outcome of the last check (null before one). */
    private var updateStatus: String? = null
    @Volatile private var updateFound: Updates.Found? = null
    private var updateBusy = false
    /** Where B / Later on the offer goes (the About page when it came from there). */
    private var updateBack: (() -> Unit)? = null
    private var updatesAskedThisRun = false

    /** After a library load: ask the one-time question, or run the daily check when it is due. */
    private fun afterLoadUpdates() {
        AppUpdates.lastFailure?.let { AppUpdates.lastFailure = null; shelf.toast(tr("ui.updates_download_failed", "reason" to it), 5000) }
        if (shelf.menu != null || launching) return
        io.execute {
            val st = try { state.data.settings() } catch (_: Exception) { return@execute }
            main.post {
                if (shelf.menu != null || launching) return@post
                if (Updates.notAsked(st)) {
                    if (updatesAskedThisRun) return@post // once a run (B leaves it unanswered until the next start)
                    updatesAskedThisRun = true
                    shelf.menu = ShelfView.Menu(tr("ui.updates_ask_title"), listOf(
                        ShelfView.MenuItem(tr("ui.updates_ask_yes"), null, false, id = "yes"),
                        ShelfView.MenuItem(tr("ui.updates_ask_no"), null, false, id = "no"),
                    ), tr("ui.updates_auto_note") + "\n" + tr("ui.updates_ask_later"), 0, tag = "updateAsk", back = { shelf.menu = null })
                } else if (Updates.due(st)) checkUpdates(manual = false)
            }
        }
    }

    private fun checkUpdates(manual: Boolean) {
        if (updateBusy) return
        updateBusy = true
        if (manual) { updateStatus = tr("ui.updates_checking"); refreshPage() }
        io.execute {
            val r = AppUpdates.check(state.data)
            val skip = try { state.data.settings().optString(Updates.KEY_SKIP, "") } catch (_: Exception) { "" }
            main.post {
                updateBusy = false
                val f = r.found
                updateFound = f
                updateStatus = when {
                    r.error != null -> tr("ui.updates_failed", "reason" to r.error)
                    f != null -> tr("ui.updates_available", "version" to f.release.version)
                    else -> tr("ui.updates_none", "version" to dev.imadedis.BuildConfig.VERSION_NAME)
                }
                Log.i(TAG, "update check: ${r.error ?: f?.release?.version ?: "none"}")
                if (manual) {
                    if (f != null) { saveSel(); offerUpdate(f, back = ::showTop) } else if (shelf.menu?.tag?.startsWith("page:") == true) refreshPage()
                } else if (f != null && f.release.version != skip && shelf.menu == null && !launching) offerUpdate(f, back = { shelf.menu = null })
            }
        }
    }

    private fun offerUpdate(f: Updates.Found, back: () -> Unit) {
        updateBack = back
        val kind = if (f.release.prerelease) tr("ui.updates_experimental") else tr("ui.updates_stable")
        val notes = Updates.shortNotes(f.release.notes)
        shelf.menu = ShelfView.Menu(tr("ui.updates_available", "version" to f.release.version), listOf(
            ShelfView.MenuItem(tr("ui.updates_install"), "${f.asset.size / 1_048_576 + 1} MB", false, id = "install"),
            ShelfView.MenuItem(tr("ui.updates_release_page"), null, false, id = "page"),
            ShelfView.MenuItem(tr("ui.updates_later"), null, false, id = "later"),
            ShelfView.MenuItem(tr("ui.updates_skip"), null, false, id = "skip"),
        ), listOf("$kind · ${tr("ui.updates_you_have", "version" to dev.imadedis.BuildConfig.VERSION_NAME)}", notes).filter { it.isNotBlank() }.joinToString("\n"),
            0, tag = "updateOffer", back = back)
    }

    private fun installUpdate(f: Updates.Found) {
        if (!AppUpdates.canInstall(this)) {
            shelf.toast(tr("ui.updates_allow_install"), 5000)
            startActivity(AppUpdates.allowIntent(this)); return
        }
        updateBack?.invoke() ?: run { shelf.menu = null }
        shelf.toast(tr("ui.updates_downloading", "version" to f.release.version), 60_000)
        io.execute {
            val d = AppUpdates.download(this, f)
            val apk = d.file?.toJava()
            val err = d.error ?: if (apk != null && !AppUpdates.sameSigner(this, apk)) { apk.delete(); tr("ui.updates_wrong_signer") } else null
            main.post {
                if (err != null || apk == null) { Log.i(TAG, "update ${f.release.version} not installed: $err"); shelf.toast(tr("ui.updates_download_failed", "reason" to (err ?: "?")), 6000); return@post }
                shelf.toast(tr("ui.updates_installing"), 4000)
                io.execute { try { AppUpdates.install(this, apk) } catch (e: Exception) {
                    Log.w(TAG, "install", e); main.post { shelf.toast(tr("ui.updates_download_failed", "reason" to (e.message ?: e.javaClass.simpleName)), 6000) } } }
            }
        }
    }

    // ------------------------------------------------------------------ Sync
    @Volatile private var autoSyncAt = -1_000_000L // none yet (uptimeMillis counts from the power-on: 0 would skip the first sync after a boot)

    private fun syncStatusText(): String {
        val sync = state.sync
        val r = sync.last ?: return tr("sync.never")
        if (!r.ok) return when (r.message) { "no-folder" -> tr("sync.no_folder"); "folder-missing" -> tr("sync.folder_missing"); else -> tr("sync.failed", "reason" to r.message) }
        val at = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(sync.lastAt))
        return trn("sync.result", r.devices, "time" to at, "sent" to r.sent, "received" to r.received) +
            if (r.waiting > 0) " " + tr("sync.waiting", "n" to r.waiting) else ""
    }

    /** One sync off the UI thread; reloads the shelf when something arrived. `manual` = Sync now. */
    private fun syncNow(manual: Boolean, row: Int = 0) {
        if (manual) shelf.toast(tr("sync.syncing"), 1500)
        io.execute {
            val r = state.sync.syncNow()
            main.post {
                if (manual && shelf.menu?.items?.any { it.id == "syncNow" } == true && shelf.menu?.tag?.startsWith("page:") == true) refreshPage()
                if (manual) shelf.toast(syncStatusText(), 3000)
                if (r.changed) { dev.imadedis.App.applyLanguage(state.data); reloadShelf() }
            }
        }
    }

    /** "Always": when IMadeDis comes to the front (at most every 20 s) or leaves (every 5 s). */
    private fun autoSync(minGapMs: Long = 20_000) {
        if (state.sync.mode() != dev.imadedis.launcher.Sync.ALWAYS || state.sync.folder() == null) return
        val now = SystemClock.uptimeMillis()
        if (now - autoSyncAt < minGapMs) return
        autoSyncAt = now
        syncNow(manual = false)
    }

    private fun useGamesFolder(dir: File) {
        shelf.menu = null
        io.execute { saveGamesFolder(dir); main.post { setupBack = null; shelf.toast(tr("setup.using", "path" to dir.path), 2500); refresh() } }
    }

    /** A folder browser for the D-pad: `dir` null = the storage roots. */
    private fun browseMenu(dir: File?) {
        browseDir = dir
        io.execute {
            val items = ArrayList<ShelfView.MenuItem>()
            val known = knownFolders()
            if (dir == null) {
                storageRoots().forEach { r -> items += ShelfView.MenuItem(volumeLabel(r), r.path, false, id = "dir:${r.path}") }
            } else if (browseFor == "sync") {
                items += ShelfView.MenuItem(tr("sync.use_this"), null, false, id = "use")
                val atRoot = storageRoots().any { it == dir }
                items += ShelfView.MenuItem(tr("setup.up"), if (atRoot) tr("setup.choose") else dir.parentFile?.path, false, id = "up")
                dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() }?.forEach {
                    items += ShelfView.MenuItem(it.name + "/", null, false, id = "dir:${it.path}")
                }
            } else {
                val looks = dev.imadedis.library.GamesFolder.examine(dir, known)
                items += ShelfView.MenuItem(tr("setup.use_this"),
                    if (looks.systemFolders > 0) trn("setup.n_systems_with_games", looks.systemsWithGames) else tr("setup.no_system_folders"), false, id = "use")
                if (looks.systemFolders == 0) items += ShelfView.MenuItem(tr("setup.make_here"), tr("setup.make_here_note"), false, id = "makeHere")
                val atRoot = storageRoots().any { it == dir }
                items += ShelfView.MenuItem(tr("setup.up"), if (atRoot) tr("setup.choose") else dir.parentFile?.path, false, id = "up")
                dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() }?.forEach {
                    items += ShelfView.MenuItem(it.name + "/", null, false, id = "dir:${it.path}")
                }
            }
            main.post {
                shelf.menu = ShelfView.Menu(dir?.path ?: tr("setup.choose"), items, if (browseFor == "sync") tr("sync.browse_note") else tr("setup.browse_note"), 0, tag = "browse",
                    back = { if (dir == null) { if (browseFor == "sync") browseDone() else setupBackOr() } else browseMenu(dir.parentFile?.takeIf { p -> storageRoots().none { it == dir } }) })
            }
        }
    }

    // ------------------------------------------------------------------ preparing carts
    /**
     * Draws every game's cart onto the disk store in the background, so a system opens with its
     * carts ready the first time too. One low-priority thread, one cart at a time, and only while
     * IMadeDis is in front with the screen on, nothing is launching or playing, the shelf's own
     * pictures are loaded and there has been no input for a moment. Starts again (cheaply: carts
     * already on disk are skipped) whenever the library is reloaded; a newer pass ends an older one.
     */
    @Volatile private var warmPass = 0
    private val warmGate = Object()

    private fun wakeWarming() = synchronized(warmGate) { warmGate.notifyAll() }

    private fun startWarming(order: List<String>) {
        val pass = ++warmPass
        wakeWarming() // an older pass waiting at the gate sees it is outdated and ends
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val t0 = SystemClock.uptimeMillis()
            var made = 0
            try {
                for (sys in order) for (g in state.library.shelfGames(sys).orEmpty()) {
                    while (!mayWarm()) {
                        if (pass != warmPass) return@Thread
                        // in the background or with the screen off: sleep until onResume / screen on wakes us,
                        // instead of checking twice a second for as long as a game runs
                        if (!inFront || !screenOn()) synchronized(warmGate) { if (!inFront || !screenOn()) warmGate.wait() }
                        else Thread.sleep(500)
                    }
                    if (pass != warmPass) return@Thread
                    val look = looks[gkey(g)] ?: continue
                    if (art.prepare(cartKey(g, look)) { makeCart(g, look) }) made++
                }
                if (made > 0) Log.i(TAG, "prepared $made carts in ${(SystemClock.uptimeMillis() - t0) / 1000} s")
            } catch (e: Exception) { Log.w(TAG, "preparing carts", e) }
        }, "IMadeDisPrepare").apply { isDaemon = true }.start()
    }

    private fun mayWarm() = inFront && !launching && !saver.showing && !shelf.tearing && screenOn() &&
        SystemClock.uptimeMillis() - lastInput > WARM_AFTER_INPUT_MS && art.idle

    // ------------------------------------------------------------------ shelves
    /** Display > Systems / Games shown as: settings.json layoutSystems / layoutGames = shelf | grid | list. */
    private fun layoutSetting(key: String) = when (state.data.settings().optString(key, "shelf")) {
        "grid" -> ShelfView.Layout.GRID; "list" -> ShelfView.Layout.LIST; else -> ShelfView.Layout.SHELF
    }

    private fun showSystems() {
        openKey = null
        // no system with games (a new, empty games folder): say where they go, even with Android Apps on the shelf
        shelf.notice = if (rows.none { it.key != ANDROID_APPS }) tr("setup.no_games_yet", "path" to (state.esde.romsDir?.path ?: "")) else null
        shelf.layout = layoutSetting("layoutSystems")
        shelf.setItems(rows.map { r ->
            val sub = if (r.key == ANDROID_APPS) trn("ui.count_apps", r.count) else trn("ui.count_games", r.count)
            ShelfView.Item(r.title, sub, favorite = r.key == FAVORITES) {
                when (r.key) {
                    FAVORITES -> art.get("sys:@favorites:${dev.imadedis.i18n.Tr.lang}") { art.nameCart("favorites", tr("ui.favorites").uppercase(dev.imadedis.i18n.Tr.locale)) }
                    else -> systemTile(r.theme ?: r.key, r.key)
                }
            }
        }, rowIndex)
        loadWallpaper(rows.getOrNull(shelf.selected)?.key)
    }

    private fun showGames(key: String, select: Int? = null) {
        openKey = key
        shelf.notice = null
        val total = games.size
        val favShelf = key == FAVORITES
        shelf.layout = layoutSetting("layoutGames")
        shelf.setItems(games.mapIndexed { i, g ->
            val base = if (favShelf) systemName(g.system) else tr("ui.i_of_total", "i" to i + 1, "total" to total)
            val secs = playSecs[gkey(g)] ?: 0L
            val sub = if (secs >= 60) "$base  ·  ${ShelfLife.playTimeText(secs)}" else base
            ShelfView.Item(g.name, sub, g.favorite, g.meta["completed"] == "true",
                round = dev.imadedis.art.Shells.shellFor(g.system).first == "disc",
                cased = looks[gkey(g)]?.wrap == true && art.isDisc(g.system)) { gameArt(g) }
        }, select ?: gameIndex[key] ?: 0)
        gameIndex[key] = shelf.selected
        loadWallpaper(key)
    }

    private fun openRow(index: Int) {
        val r = rows.getOrNull(index) ?: return
        rowIndex = index
        io.execute {
            val g = loadGames(r.key)
            main.post { games = g; if (g.isNotEmpty()) showGames(r.key) }
        }
    }

    /** Settings that change what the shelf looks like, read once per shelf build. */
    @Volatile private var consoles = false

    /** "Carts and discs" or "Consoles" (the slot-es-de theme's two variants). */
    private fun systemArtIsConsoles(): Boolean {
        val s = state.data.settings()
        if (s.has("systemArt")) return s.optString("systemArt") == "consoles"
        // until chosen in IMadeDis, follow ES-DE's theme variant
        return state.esde.setting("ThemeVariant") == "consoles"
    }

    /** A system's picture, with the dust it has gathered (Shelf Life) drawn in. */
    private fun systemTile(theme: String, system: String): Bitmap? {
        val look = consoleLooks[system] ?: Look()
        val kind = if (consoles) "con${consoleStamps[theme] ?: 0L}" else "sys"
        if (look.plain) return art.get("$kind:$theme") { loadSystemPicture(theme) }
        // loaded here, not through art.get (that is asynchronous and would hand back nothing yet)
        return art.get("$kind:$theme:${look.key}") {
            loadSystemPicture(theme)?.let { art.kept(it, "", look, ShelfLife.seedOf("console $system"), Money.DOLLAR, fragileSize = false) }
        }
    }

    private fun loadSystemPicture(theme: String): Bitmap? {
        if (!consoles) return cartTile(theme)
        // the user's own (IMadeDis Web > Consoles), the installed theme's (it may have been customised), ours, then the cart tile
        val pics = state.consoles
        val custom = try { pics.custom(theme) } catch (_: Exception) { null }
        return custom?.let { art.file(it) }
            ?: (try { pics.themeFile(theme) } catch (_: Exception) { null })?.let { art.file(it) }
            ?: (try { pics.scraped(theme) } catch (_: Exception) { null })?.let { art.file(it) }
            ?: art.asset("theme/consoles/$theme.png") ?: cartTile(theme)
    }

    /** Time of each user console picture, so a new upload replaces the cached one. */
    private val consoleStamps = ConcurrentHashMap<String, Long>()

    /** The system's tile: the original set's picture (debug builds), else a cart with the system's name on its label. */
    private fun cartTile(theme: String) = art.asset("theme/systems/$theme.png")
        ?: art.nameCart(theme, dev.imadedis.art.Shells.NAMES[theme] ?: theme.uppercase())

    private fun cartKey(g: Game, look: Look) =
        "game:${g.system}/${g.id}:${g.media["physicalmedia"]?.lastModified() ?: (g.name + plastics[gkey(g)].orEmpty())}:${look.key}:r${repaints[gkey(g)] ?: 0}"

    /** Carts repainted this run: part of the cache key, because Android's file layer can report a rewritten file's old time for a while. */
    private val repaints = ConcurrentHashMap<String, Int>()

    /** Detected (or chosen) cart colours of games without a cart picture, worked out with the looks (io thread). */
    private val plastics = ConcurrentHashMap<String, String>()

    private fun plasticOf(g: Game) = try {
        state.cartColours.plastic(g.system, File(g.id).nameWithoutExtension, g.name, g.file)
    } catch (_: Exception) { null }

    /** The cart before Shelf Life: its picture; an app's icon on the app shell; else the name on a blank shell. */
    private fun baseCart(g: Game): Bitmap =
        g.media["physicalmedia"]?.let { art.file(it) }
            ?: appComponent(g)?.let { c -> appIcon(c)?.let { art.iconCart(it) } }
            ?: art.nameCart(g.system, g.name, plasticOf(g))

    /** An Android Apps entry's app (ES-DE's .app file or an installed app), if it names one. */
    private fun appComponent(g: Game): android.content.ComponentName? {
        if (g.system != ANDROID_APPS) return null
        val target = g.androidPackage?.trim()?.ifEmpty { null } ?: return null
        val pkg = target.substringBefore('/')
        val act = target.substringAfter('/', "").let { if (it.startsWith(".")) pkg + it else it }
        if (act.isNotEmpty()) return android.content.ComponentName(pkg, act)
        return packageManager.getLaunchIntentForPackage(pkg)?.component
    }

    private fun appIcon(c: android.content.ComponentName): Bitmap? = try {
        val d = packageManager.getActivityIcon(c)
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also { b -> d.setBounds(0, 0, 256, 256); d.draw(android.graphics.Canvas(b)) }
    } catch (_: Exception) { null }

    private fun makeCart(g: Game, look: Look): Bitmap {
        val base = baseCart(g)
        val stem = File(g.id).nameWithoutExtension
        return art.kept(base, g.system, look, ShelfLife.seedOf(stem), Money.of(stem))
    }

    private fun gameArt(g: Game): Bitmap? {
        val look = looks[gkey(g)] ?: Look()
        val key = cartKey(g, look)
        val b = art.get(key) { art.stored(key) { makeCart(g, look) } }
        if (b != null) lastArt[gkey(g)] = b
        return b ?: lastArt[gkey(g)]
    }

    private fun loadWallpaper(key: String?) {
        val system = key?.takeIf { it != FAVORITES }
        loadBezel(system, top = openKey == null || openKey == FAVORITES)
        io.execute {
            val name = try { state.wallpapers.active(system) } catch (_: Exception) { return@execute }
            if (name == wallpaperName) return@execute
            val b = try { art.wallpaper(state.wallpapers.bytes(name), shelf.width.coerceAtLeast(1280), shelf.height.coerceAtLeast(720)) } catch (_: Exception) { null }
            main.post { wallpaperName = name; shelf.wallpaper = b }
        }
    }

    /** The system whose slot and wallpaper show now (null on Favorites / All Apps). */
    private fun currentSystem(): String? =
        (openKey ?: rows.getOrNull(shelf.selected)?.key)?.takeIf { it != FAVORITES }

    /** Built bezels by name + strip size + picture time (a re-upload under the same name shows). */
    private val bezelCache = HashMap<String, SlotBezel>()
    private var bezelKey: String? = null

    /** The slot for this shelf: the system's own, the all-systems one, or automatic (leather / car CD). */
    private fun loadBezel(system: String?, top: Boolean = openKey == null || openKey == FAVORITES) {
        io.execute {
            val b = try { state.bezels.active(system, top) } catch (e: Exception) { Log.e(TAG, "bezel", e); return@execute }
            val w = shelf.width.coerceAtLeast(1280); val h = (shelf.height.coerceAtLeast(720) * 0.125f).toInt()
            val stamp = if (b.builtin) 0L else dev.imadedis.io.File(state.bezels.dir, "${b.name}.png").lastModified()
            val key = "${b.name}:${b.mouth}:${w}x$h:$stamp"
            if (key == bezelKey) return@execute
            val made = synchronized(bezelCache) { bezelCache[key] } ?: try {
                BezelArt.make(assets, state.bezels, b, w, h)
            } catch (e: Exception) { Log.e(TAG, "bezel ${b.name}", e); null }?.also { synchronized(bezelCache) { bezelCache[key] = it } }
            main.post { bezelKey = key; shelf.bezel = made }
        }
    }

    // ------------------------------------------------------------------ input
    override fun onSelectionChanged(index: Int) {
        val open = openKey
        if (open == null) { rowIndex = index; loadWallpaper(rows.getOrNull(index)?.key) }
        else gameIndex[open] = index
    }

    override fun onActivate(index: Int) {
        if (!Environment.isExternalStorageManager()) { onMenu(); return }
        if (openKey == null) { openRow(index); return }
        val g = games.getOrNull(index) ?: return
        if (launching || shelf.tearing) return
        val look = looks[gkey(g)] ?: Look()
        if (!look.wrap) { insertAndLaunch(index, g); return }
        // A wrapped cart: tear the film off first (Fragile's tear-off), then start the game.
        launching = true
        io.execute {
            try {
                val base = baseCart(g)
                val stem = File(g.id).nameWithoutExtension
                val seed = ShelfLife.seedOf(stem)
                // under the film: no dust (it settled on the film) and no wear yet
                val bare = art.kept(base, g.system, Look(false, 0, look.wear, look.heart), seed, Money.of(stem),
                    caseLayout = art.isDisc(g.system))
                val film = art.film(base, g.system, seed, Money.of(stem))
                main.post {
                    sounds.play(Sounds.Sfx.WRAP_TEAR)
                    shelf.startTear(index, bare, film, seed) { launching = false; insertAndLaunch(index, g) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "tear", e)
                main.post { launching = false; insertAndLaunch(index, g) }
            }
        }
    }

    /** Fragile's insert: the cart sinks into the slot, clicks as it seats, then the game starts. */
    private fun insertAndLaunch(index: Int, g: Game) {
        if (launching) return
        launching = true
        shelf.insert(index, sounds.heardAfterMs(Sounds.Sfx.INSERT), { sounds.play(Sounds.Sfx.INSERT) }) {
            launching = false
            launch(g)
        }
    }

    /** The launch failed: bring the cart back up and say why. */
    private fun launchFailed(message: String) {
        launching = false
        shelf.eject(shelf.selected)
        shelf.toast(message)
    }

    private fun launch(g: Game) {
        if (launching) return
        launching = true
        io.execute {
            try {
                val p = state.launcher.plan(g)
                main.post {
                    try {
                        state.launcher.start(this, g, p)
                        state.playLog.started(g.system, g.id, g.name, p.label ?: p.pkg)
                    } catch (e: LaunchError) { launchFailed(e.message ?: tr("ui.could_not_launch")) }
                }
            } catch (e: LaunchError) {
                main.post { launchFailed(e.message ?: tr("ui.could_not_launch")) }
            } catch (e: Exception) {
                Log.e(TAG, "launch", e)
                main.post { launchFailed(tr("ui.could_not_launch_reason", "reason" to e.message)) }
            }
        }
    }

    override fun onFavorite(index: Int) {
        val key = openKey ?: return
        val g = games.getOrNull(index) ?: return
        val now = !g.favorite
        io.execute {
            try {
                state.library.setFavorite(g, now, File(state.data.root, "backups/gamelists"))
            } catch (e: Exception) {
                Log.e(TAG, "favorite", e)
                main.post { shelf.toast(tr("ui.could_not_save_favorite", "reason" to e.message)) }
                return@execute
            }
            val r = loadRows()
            val list = loadGames(key)
            main.post {
                rows = r
                rowIndex = rowIndex.coerceAtMost(maxOf(0, r.size - 1))
                if (list.isEmpty()) { showSystems(); shelf.toast(tr("ui.no_favorites_left")); return@post }
                games = list
                // stay on the same game if it is still here, else on its neighbour
                val same = list.indexOfFirst { it.system == g.system && it.id == g.id }
                showGames(key, if (same >= 0) same else index.coerceAtMost(list.size - 1))
                shelf.toast(if (now) tr("ui.added_to_favorites") else tr("ui.removed_from_favorites"), 2000)
            }
        }
    }

    // ------------------------------------------------------------------ Start Menu (the shared layout: MenuLayout / MenuTree)
    private var menuLayout = MenuLayout.default()
    /** A Start Menu page on the way in, with the row it had chosen (B goes back down this list). */
    private class Frame(val id: String, var sel: Int)
    private val pageStack = ArrayList<Frame>()

    override fun onStartMenu() { startMenu() }

    /** The Start Menu: the layout's main page (IMadeDis Web > Advanced can rearrange it). */
    private fun startMenu(select: Int = 0) {
        menuLayout = try { MenuLayout.load(state.data) } catch (_: Exception) { MenuLayout.default() }
        pageStack.clear(); pageStack += Frame(MenuTree.START, select); showTop()
    }
    /** Opens a page from the one showing (or straight from the shelf: B then goes to the Start Menu). */
    private fun openPage(id: String) {
        if (pageStack.isEmpty()) { menuLayout = try { MenuLayout.load(state.data) } catch (_: Exception) { MenuLayout.default() }; pageStack += Frame(MenuTree.START, 0) }
        saveSel(); pageStack += Frame(id, 0); showTop()
    }
    /** A page opened straight from the shelf (X on the systems shelf, Select, the Menu key): B closes it. */
    private fun openAlone(id: String) {
        menuLayout = try { MenuLayout.load(state.data) } catch (_: Exception) { MenuLayout.default() }
        pageStack.clear(); pageStack += Frame(id, 0); showTop()
    }
    private fun saveSel() { val f = pageStack.lastOrNull() ?: return; val m = shelf.menu ?: return; if (m.tag == "page:" + f.id) f.sel = m.index }
    /** The page showing, built again (a value changed what it shows). */
    private fun refreshPage() { saveSel(); showTop() }
    private fun backPage() { pageStack.removeLastOrNull(); showTop() }

    /** Shows the top page (again, after a dialog), on its row. Pages are put together off the main thread. */
    private fun showTop() {
        val f = pageStack.lastOrNull() ?: run { shelf.menu = null; return }
        when (f.id) {
            "games" -> { io.execute { val found = findGamesFolders(); main.post { setupMenu(found, back = ::backPage) } }; return }
            "scrapeMedia" -> { scrapeMediaMenu(); return }
            "link" -> { linkMenu(f.sel); return }
        }
        val ids = menuLayout.rows(f.id)
        io.execute {
            val c = try { gather(ids) } catch (e: Exception) { Log.e(TAG, "menu", e); null }
            main.post {
                if (pageStack.lastOrNull() !== f || c == null) return@post
                val m = buildPage(f.id, c)
                if (m == null) { pageStack.remove(f); showTop(); return@post }
                if (c.web) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                shelf.menu = m
                main.removeCallbacks(scrapeTick)
                if (m.items.any { it.id == "scrapeGo" } && state.scraper.status.running) main.postDelayed(scrapeTick, 1000)
            }
        }
    }

    /** What the rows of a page need, read off the main thread. */
    private inner class MenuCtx(ids: List<String>) {
        val s = state.data.settings()
        val sysName = openKey?.takeIf { it != FAVORITES }
        val walls = state.wallpapers.list()
        val wallGlobal = state.wallpapers.active(null)
        val wallOwn = sysName?.let { state.wallpapers.systemOverrides().optString(it, "") }.orEmpty()
        val bz = state.bezels.list()
        val bzGlobal = state.bezels.global()
        val bzOwn = sysName?.let { state.bezels.systemOverrides().optString(it, "") }.orEmpty()
        val bzTop = state.bezels.top()
        val cons = systemArtIsConsoles()
        val loading = if ("loading" in ids) try { LoadingScreen.info(state.data) } catch (_: Exception) { null } else null
        val sysEmu = if ("sysEmu" in ids) sysName?.let { n -> try { state.launcher.systemOptions(n).firstOrNull { it.first.isCurrent }?.first?.label } catch (_: Exception) { null } } else null
        val ownEmu = if ("sysEmu" in ids) sysName?.let { state.library.ownSystemEmulator(it) } else null
        val sw = state.shelf.switches()
        val opened = if ("rewrap" in ids) state.shelf.read { it.anyOpened() } else false
        val scrape = ids.any { it.startsWith("scrape") }
        val scrapeOpts = scrapeOpts()
        val scrapeSystems = if ("scrapeSys" in ids) try { state.library.systems().filter { it.gameCount > 0 && it.def.name != "androidapps" } } catch (_: Exception) { emptyList() } else emptyList()
        val ssUser = if ("scrapeAccount" in ids) dev.imadedis.companion.Prefs.ssUser(this@LauncherActivity) else null
        val saver = if (ids.any { it.startsWith("saver") }) Screensaver.Settings.read(state.data, state.esde) else null
        // IMadeDis Web runs while a page with its rows shows (unless it is kept running anyway)
        val web = ids.any { it in WEB_ROWS }
        val webRunning: Boolean; val webAlways: Boolean
        val addrs: List<dev.imadedis.companion.Address>; val tsName: String?; val pw: String?; val qr: Bitmap?
        init {
            if (web) {
                dev.imadedis.companion.IMadeDisWeb.acquire(this@LauncherActivity, "panel")
                webRunning = dev.imadedis.companion.IMadeDisWeb.running
                webAlways = dev.imadedis.companion.IMadeDisWeb.alwaysOn(this@LauncherActivity)
                addrs = dev.imadedis.companion.Net.addresses() // Tailscale first
                val ts = addrs.firstOrNull { it.kind == "Tailscale" }
                // MagicDNS name, if the device's DNS (Tailscale) answers a reverse lookup for its own address
                tsName = if ("webName" in ids) ts?.let { try { java.net.InetAddress.getByName(it.ip).canonicalHostName.takeIf { n -> n != it.ip && n.contains('.') } } catch (_: Exception) { null } } else null
                pw = dev.imadedis.companion.Prefs.password(this@LauncherActivity)
                webQrFor = webQrFor.coerceIn(0, maxOf(0, addrs.size - 1))
                val key = dev.imadedis.companion.Prefs.loginKey(this@LauncherActivity)
                qr = if ("qr" in ids) addrs.getOrNull(webQrFor)?.let { qrBitmap("http://${it.ip}:${dev.imadedis.companion.Prefs.PORT}/?key=$key") } else null
            } else { webRunning = false; webAlways = false; addrs = emptyList(); tsName = null; pw = null; qr = null }
        }
    }
    private fun gather(ids: List<String>) = MenuCtx(ids)

    private fun pageTitle(id: String): String {
        menuLayout.page(id)?.title?.let { return it }
        if (id == "here") return openKey?.takeIf { it != FAVORITES }?.let { systemName(it) } ?: tr("ui.this_system_page")
        return MenuLayout.defaultTitle(id) ?: id
    }
    private fun pageShown(id: String): Boolean {
        if (!MenuTree.on("page:$id", MenuTree.ANDROID)) return false
        return when (id) {
            "here" -> openKey?.let { it != FAVORITES } == true
            else -> MenuTree.pageById[id]?.fixed == true || menuLayout.page(id)?.custom == true || menuLayout.rows(id).any { rowShown(it) }
        }
    }
    private fun rowShown(id: String): Boolean = when {
        MenuTree.isPageLink(id) -> pageShown(MenuTree.pageOf(id))
        else -> MenuTree.on(id, MenuTree.ANDROID)
    }
    private fun pageNote(id: String): String? = when (id) {
        "here" -> tr("ui.its_wallpaper_and_slot")
        "display" -> tr("ui.wallpaper_slot_brightness_colours_screensaver")
        "controls" -> tr("ui.shelf_ends_letter_jump_select_button")
        "shelf" -> tr("ui.dust_wear_shrink_wrap_sounds")
        "sound" -> if (state.data.settings().optBoolean("sounds", true)) tr("ui.on") else tr("ui.off")
        "games" -> state.esde.romsDir?.path ?: tr("setup.not_set")
        "scrape" -> tr("ui.fetch_box_art_screenshots_details")
        "web" -> tr("ui.manage_art_from_a_computer_or")
        "sync" -> tr("sync.menu_note")
        "link" -> if (linkOn()) tr("link.mode_on") else tr("link.wait_note")
        "esde" -> tr("ui.what_imadedis_may_change_in_es")
        "system" -> tr("ui.android_settings") + ", " + tr("ui.home_app").lowercase()
        "about" -> tr("ui.version", "version" to dev.imadedis.BuildConfig.VERSION_NAME)
        "saver" -> tr("ui.game_videos_after_a_while")
        "scrapeMedia" -> scrapeOpts().let { o -> dev.imadedis.scrape.MediaKind.values().filter { it in o.media && (o.source == "screenscraper" || it.libretro != null) } }
            .joinToString(", ") { it.label }.ifEmpty { tr("ui.nothing_chosen") }
        else -> if (menuLayout.page(id)?.custom == true) menuLayout.rows(id).filter { rowShown(it) }.take(3)
            .joinToString(", ") { if (MenuTree.isPageLink(it)) pageTitle(MenuTree.pageOf(it)) else MenuLayout.rowLabel(it) }.ifEmpty { null } else null
    }

    private fun buildPage(id: String, c: MenuCtx): ShelfView.Menu? {
        if (id != MenuTree.START && !pageShown(id)) return null
        val items = ArrayList<ShelfView.MenuItem>()
        for (r in menuLayout.rows(id)) {
            if (MenuTree.isPageLink(r)) { val p = MenuTree.pageOf(r); if (pageShown(p)) items += ShelfView.MenuItem(pageTitle(p), pageNote(p), false, id = r) }
            else if (rowShown(r)) items += row(r, c)
        }
        val quota = state.scraper.status.quota
        val foot = when (id) {
            "sync" -> tr("sync.footer")
            "scrape" -> quota?.let { tr("ui.ss_today", "used" to it.requestsToday, "max" to it.maxPerDay) } ?: tr("ui.it_keeps_going_if_you_close")
            "web" -> if (c.addrs.isEmpty()) tr("ui.no_network_connect_to_wi_fi") else tr("ui.phone_scan_to_sign_in_computer")
            "saver" -> tr("ui.game_videos_come_from_the_scraper")
            "shelf" -> tr("ui.hold_b_on_a_dusty_or")
            else -> if (items.any { it.id == "bugReport" }) ((bugReportSaved?.let { tr("ui.bug_report_saved", "path" to it) } ?: tr("ui.bug_report_note")) + "\n" +
                tr("ui.bug_report_where", "url" to dev.imadedis.launcher.BugReport.ISSUES_SHORT))
                else if (items.any { it.values != null }) tr("ui.left_right_changes_a_setting") else null
        }
        val f = pageStack.lastOrNull()
        return ShelfView.Menu(pageTitle(id), items, foot, (f?.sel ?: 0).coerceIn(0, maxOf(0, items.size - 1)), tag = "page:$id",
            image = c.qr, back = ::backPage)
    }

    /** The row(s) for an id (MenuTree), wherever the layout puts it. */
    private fun row(id: String, c: MenuCtx): List<ShelfView.MenuItem> {
        val s = c.s
        val onOff = listOf(tr("ui.off"), tr("ui.on"))
        fun one(i: ShelfView.MenuItem) = listOf(i)
        fun toggle(label: String, on: Boolean) = one(ShelfView.MenuItem(label, if (on) tr("ui.on") else tr("ui.off"), on, id = id))
        val wallLabels = c.walls.map { it.label }
        return when (id) {
            "close" -> one(ShelfView.MenuItem(tr("ui.close"), null, false, id = "close"))
            "sysWall" -> if (c.sysName == null) emptyList() else one(ShelfView.MenuItem(tr("ui.wallpaper") + " (" + systemName(c.sysName) + ")", null, false,
                values = listOf(tr("ui.same_as_all_systems")) + wallLabels, valueIndex = (c.walls.indexOfFirst { it.name == c.wallOwn } + 1).coerceAtLeast(0), id = id))
            "sysSlot" -> if (c.sysName == null) emptyList() else one(ShelfView.MenuItem(tr("ui.slot") + " (" + systemName(c.sysName) + ")", null, false,
                values = listOf(tr("ui.same_as_all_systems")) + c.bz.map { it.label }, valueIndex = (c.bz.indexOfFirst { it.name == c.bzOwn } + 1).coerceAtLeast(0), id = id))
            // the emulator for every game of this system (a game's own choice in its X menu still wins)
            "sysEmu" -> if (c.sysName == null) emptyList() else one(ShelfView.MenuItem(tr("ui.emulator") + " (" + systemName(c.sysName) + ")",
                (c.sysEmu ?: "-") + if (c.ownEmu == null) "" else "  (" + tr("ui.chosen_here") + ")", false, id = id))
            "language" -> {
                val langCodes = dev.imadedis.i18n.Tr.LANGUAGES.keys.toList()
                val device = dev.imadedis.i18n.Tr.LANGUAGES[dev.imadedis.App.deviceLanguage()]
                one(ShelfView.MenuItem(tr("ui.language"), null, false, values = listOf(tr("ui.language_device", "language" to device)) + dev.imadedis.i18n.Tr.LANGUAGES.values,
                    valueIndex = s.optString("language", "").let { if (it.isEmpty()) 0 else langCodes.indexOf(it) + 1 }.coerceAtLeast(0), id = id))
            }
            "wall" -> one(ShelfView.MenuItem(tr("ui.wallpaper"), null, false, values = wallLabels, valueIndex = c.walls.indexOfFirst { it.name == c.wallGlobal }.coerceAtLeast(0), id = id))
            "slot" -> one(ShelfView.MenuItem(tr("ui.slot"), null, false, values = listOf(tr("ui.automatic_carts_leather_discs_car_cd")) + c.bz.map { it.label },
                valueIndex = if (c.bzGlobal == Bezels.AUTO) 0 else (c.bz.indexOfFirst { it.name == c.bzGlobal } + 1).coerceAtLeast(0), id = id))
            "topSlot" -> one(ShelfView.MenuItem(tr("ui.slot_on_the_main_shelves"), null, false, values = listOf(tr("ui.same_as_the_selected_system")) + c.bz.map { it.label },
                valueIndex = (c.bz.indexOfFirst { it.name == c.bzTop } + 1).coerceAtLeast(0), id = id))
            "sysArt" -> one(ShelfView.MenuItem(tr("ui.system_pictures"), null, false, values = listOf(tr("ui.carts_and_discs"), tr("ui.consoles")), valueIndex = if (c.cons) 1 else 0, id = id))
            "layoutSystems", "layoutGames" -> one(ShelfView.MenuItem(tr(if (id == "layoutSystems") "ui.systems_shown_as" else "ui.games_shown_as"), null, false,
                values = LAYOUTS.map { tr("ui.layout_$it") }, valueIndex = LAYOUTS.indexOf(s.optString(id, "shelf")).coerceAtLeast(0), id = id))
            "brightness" -> if (dev.imadedis.launcher.Brightness.allowed(this)) {
                val lv = dev.imadedis.launcher.Brightness.LEVELS
                one(ShelfView.MenuItem(tr("ui.brightness"), null, false, values = lv.map { "$it%" },
                    valueIndex = lv.indexOf(dev.imadedis.launcher.Brightness.percent(this)).coerceAtLeast(0), id = id))
            } else one(ShelfView.MenuItem(tr("ui.brightness"), tr("ui.allow_imadedis_to_change_it_opens"), false, id = "brightPerm"))
            "loading" -> c.loading?.let { li ->
                val ch = LoadingScreen.choices(li)
                one(ShelfView.MenuItem(tr("ui.loading_screen"), null, false, values = ch.map { it.second },
                    valueIndex = ch.indexOfFirst { it.first == li.optString("mode") }.coerceAtLeast(0), id = id))
            }.orEmpty()
            "cartColours" -> one(ShelfView.MenuItem(tr("ui.cart_colours"), null, false, values = listOf(tr("ui.cart_colours_real"), tr("ui.cart_colours_system")),
                valueIndex = if (s.optString("cartColours", "real") == "system") 1 else 0, id = id))
            "mergeRegions" -> one(ShelfView.MenuItem(tr("ui.region_systems"), null, false, values = listOf(tr("ui.region_systems_merged"), tr("ui.region_systems_separate")),
                valueIndex = if (s.optBoolean("mergeRegions", true)) 0 else 1, id = id))
            "theme" -> one(ShelfView.MenuItem(tr("ui.menu_colours"), null, false, values = ShelfView.MenuTheme.ALL.map { it.label },
                valueIndex = ShelfView.MenuTheme.ALL.indexOf(shelf.menuTheme).coerceAtLeast(0), id = id))
            "large" -> one(ShelfView.MenuItem(tr("ui.menu_text_size"), null, false, values = listOf(tr("ui.normal"), tr("ui.large")), valueIndex = if (shelf.largeText) 1 else 0, id = id))
            // Screensaver
            "saverMinutes" -> c.saver?.let { st -> val mins = Screensaver.Settings.MINUTES
                one(ShelfView.MenuItem(tr("ui.start_after"), null, false, values = mins.map { if (it == 0) tr("ui.off") else tr("ui.min_without_input", "n" to it) },
                    valueIndex = mins.indexOf(st.minutes).let { if (it < 0) mins.indexOfFirst { m -> m >= st.minutes }.coerceAtLeast(0) else it }, id = id)) }.orEmpty()
            "saverStretch" -> c.saver?.let { st -> one(ShelfView.MenuItem(tr("ui.videos"), null, false, values = listOf(tr("ui.original_shape"), tr("ui.stretch_to_the_screen")), valueIndex = if (st.stretch) 1 else 0, id = id)) }.orEmpty()
            "saverSound" -> c.saver?.let { st -> one(ShelfView.MenuItem(tr("ui.sound"), null, false, values = onOff, valueIndex = if (st.sound) 1 else 0, id = id)) }.orEmpty()
            "saverFavorites" -> c.saver?.let { st -> one(ShelfView.MenuItem(tr("ui.games"), null, false, values = listOf(tr("ui.all_with_a_video"), tr("ui.favorites_only")), valueIndex = if (st.favoritesOnly) 1 else 0, id = id)) }.orEmpty()
            "saverMax" -> c.saver?.let { st -> one(ShelfView.MenuItem(tr("ui.keep_screen_on_for"), null, false,
                values = Screensaver.Settings.MAX.map { if (it < 60) tr("ui.n_min", "n" to it) else tr("ui.n_h", "n" to it / 60) },
                valueIndex = Screensaver.Settings.MAX.indexOf(st.maxMinutes).coerceAtLeast(0), id = id)) }.orEmpty()
            "saverResume" -> c.saver?.let { st -> one(ShelfView.MenuItem(tr("ui.when_the_screen_comes_back_on"), null, false,
                values = listOf(tr("ui.back_to_the_shelf"), tr("ui.carry_on_with_the_screensaver")), valueIndex = if (st.resumeAfterWake) 1 else 0, id = id)) }.orEmpty()
            "saverNow" -> one(ShelfView.MenuItem(tr("ui.start_it_now"), tr("ui.a_plays_the_game_shown"), false, id = id))
            // Sounds
            "sounds" -> toggle(tr("ui.sounds"), s.optBoolean("sounds", true))
            // Controls
            "wrap" -> one(ShelfView.MenuItem(tr("ui.shelf_ends"), null, false, values = listOf(tr("ui.stop_at_the_ends"), tr("ui.wrap_around")),
                valueIndex = if (s.optBoolean("wrapShelves", false)) 1 else 0, id = id))
            "letter" -> one(ShelfView.MenuItem(tr("ui.up_down_on_the_shelf"), null, false, values = listOf(tr("ui.jump_by_letter"), tr("ui.nothing")),
                valueIndex = if (s.optBoolean("letterJump", true)) 0 else 1, id = id))
            "turnOverMode" -> one(ShelfView.MenuItem(tr("ui.turn_over_shows"), null, false, values = listOf(tr("ui.turn_over_board"), tr("ui.turn_over_info")),
                valueIndex = TURN_OVER_MODES.indexOf(turnOverMode(s)).coerceAtLeast(0), id = id))
            "selectButton" -> one(ShelfView.MenuItem(tr("ui.select_button"), null, false, values = SELECT_LABELS,
                valueIndex = SELECT_MODES.indexOf(s.optString("selectButton", "back")).coerceAtLeast(0), id = id))
            "buttons" -> one(ShelfView.MenuItem(tr("ui.all_buttons"), tr("ui.what_each_button_does"), false, id = id))
            // Shelf Life
            "cleanAll" -> one(ShelfView.MenuItem(tr("ui.clean_all_carts"), tr("ui.wipes_dust_and_wear_consoles_too"), false, id = id))
            "rewrap" -> one(ShelfView.MenuItem(tr("ui.re_wrap_unplayed_carts"), null, false, c.opened, id = id))
            "shelfWrap" -> toggle(tr("ui.shrink_wrap"), c.sw.wrap)
            "shelfDust" -> toggle(tr("ui.dust"), c.sw.dust)
            "shelfWear" -> toggle(tr("ui.wear"), c.sw.wear)
            // Scraper
            "scrapeGo" -> {
                val st = state.scraper.status
                val status = when {
                    st.running -> tr("ui.scrape_progress", "system" to st.system.ifEmpty { tr("ui.starting") }, "done" to st.gamesDone, "total" to st.gamesTotal, "files" to st.files)
                    st.stopReason != null && st.stopReason != tr("scrape.done") -> st.stopReason
                    st.gamesTotal > 0 -> tr("ui.last_run", "files" to st.files, "details" to st.details, "missing" to st.notFound)
                    else -> tr("ui.only_missing_art_unless_replace_is")
                }
                one(ShelfView.MenuItem(if (st.running) tr("ui.stop_scraping") else tr("ui.start_scraping"), status, st.running, id = id))
            }
            "scrapeSrc" -> one(ShelfView.MenuItem(tr("ui.source"), null, false, values = listOf(tr("ui.libretro_thumbnails_no_account"), tr("ui.screenscraper")),
                valueIndex = if (c.scrapeOpts.source == "screenscraper") 1 else 0, id = id))
            "scrapeSys" -> {
                val o = c.scrapeOpts
                scrapeSystemNames = c.scrapeSystems.map { it.def.name }
                val sysValues = listOf(tr("ui.all_systems")) + c.scrapeSystems.map { it.def.fullName } +
                    (if (o.systems.size > 1) listOf(tr("ui.n_systems_chosen_in_web", "n" to o.systems.size)) else emptyList())
                val sysIndex = when (o.systems.size) { 0 -> 0; 1 -> (scrapeSystemNames.indexOf(o.systems.first()) + 1).coerceAtLeast(0); else -> sysValues.size - 1 }
                one(ShelfView.MenuItem(tr("ui.systems"), null, false, values = sysValues, valueIndex = sysIndex, id = id))
            }
            "scrapeMeta" -> (c.scrapeOpts.source == "screenscraper").let { ss -> one(ShelfView.MenuItem(tr("ui.game_details"), if (ss) null else tr("ui.screenscraper_only"), false, enabled = ss,
                values = if (ss) onOff else null, valueIndex = if (c.scrapeOpts.metadata) 1 else 0, id = id)) }
            "scrapeRegion" -> one(ShelfView.MenuItem(tr("ui.region"), null, false, values = dev.imadedis.scrape.Regions.choices.map { dev.imadedis.scrape.Regions.labels[it] ?: it },
                valueIndex = dev.imadedis.scrape.Regions.choices.indexOf(c.scrapeOpts.region).coerceAtLeast(0), id = id))
            "scrapeOver" -> one(ShelfView.MenuItem(tr("ui.art_already_there"), null, false, values = listOf(tr("ui.keep_it_fill_gaps_only"), tr("ui.replace_it")),
                valueIndex = if (c.scrapeOpts.overwrite) 1 else 0, id = id))
            "scrapeCarts" -> one(ShelfView.MenuItem(tr("ui.build_carts_afterwards"), null, false, values = onOff, valueIndex = if (c.scrapeOpts.buildCarts) 1 else 0, id = id))
            "scrapeConsoles" -> one(ShelfView.MenuItem(tr("ui.console_pictures"), null, false, values = listOf(tr("ui.off"), tr("ui.console_photos"), tr("ui.console_drawings")),
                valueIndex = if (!c.scrapeOpts.consoles) 0 else if (c.scrapeOpts.consoleStyle == "illustration") 2 else 1, id = id))
            "scrapeAccount" -> one(ShelfView.MenuItem(tr("ui.screenscraper_account"), c.ssUser ?: tr("ui.none_optional_raises_your_limits"), false, id = id))
            // IMadeDis Web
            "web" -> one(if (c.webRunning) ShelfView.MenuItem(tr("ui.imadedis_web_is_on"), if (c.webAlways) tr("ui.kept_running") else tr("ui.until_you_leave_this_screen"), true, id = id)
                else ShelfView.MenuItem(tr("ui.imadedis_web_could_not_start"), dev.imadedis.companion.IMadeDisWeb.lastError, false, id = id))
            "webOpen" -> one(ShelfView.MenuItem(tr("ui.open_here"), tr("ui.on_this_device"), false, id = id))
            "webAddress" -> c.addrs.map { a -> ShelfView.MenuItem(a.kind, "http://${a.ip}:${dev.imadedis.companion.Prefs.PORT}", false, id = id) }
            "webName" -> c.tsName?.let { n -> one(ShelfView.MenuItem(tr("ui.tailscale_name"), "http://${n.substringBefore('.')}:${dev.imadedis.companion.Prefs.PORT}", false, id = id)) }.orEmpty()
            "webUser" -> one(ShelfView.MenuItem(tr("ui.user"), dev.imadedis.companion.Prefs.USER, false, id = id))
            "webPassword" -> one(ShelfView.MenuItem(tr("ui.password"), c.pw, false, id = id))
            "qr" -> if (c.addrs.size > 1) one(ShelfView.MenuItem(tr("ui.qr_code_for"), null, false, values = c.addrs.map { it.kind }, valueIndex = webQrFor, id = id)) else emptyList()
            "webAlways" -> one(ShelfView.MenuItem(tr("ui.keep_imadedis_web_running"), null, false,
                values = listOf(tr("ui.off"), tr("ui.on_in_the_background")), valueIndex = if (c.webAlways) 1 else 0, id = id))
            "renew" -> one(ShelfView.MenuItem(tr("ui.new_password"), tr("ui.signs_every_browser_out"), false, id = id))
            // Sync
            "syncMode" -> one(ShelfView.MenuItem(tr("sync.when"), null, false, values = listOf(tr("sync.off"), tr("sync.manual"), tr("sync.always")),
                valueIndex = dev.imadedis.launcher.Sync.MODES.indexOf(state.sync.mode()).coerceAtLeast(0), id = id))
            "syncFolder" -> one(ShelfView.MenuItem(tr("sync.folder"), state.sync.folder()?.path ?: tr("sync.no_folder"), false, id = id))
            "syncNow" -> one(ShelfView.MenuItem(tr("sync.now"), syncStatusText(), false, enabled = state.sync.folder() != null, id = id))
            "syncDevice" -> one(ShelfView.MenuItem(tr("sync.this_device"), "${state.sync.deviceName} (${state.sync.deviceId})", false, enabled = false, id = id))
            // ES-DE
            "esdeWrite" -> one(ShelfView.MenuItem(tr("ui.write_changes_to_es_des_gamelists"), tr("ui.favourites_emulators_details_close_es_de"), false,
                values = listOf(tr("ui.off_imadedis_keeps_its_own"), tr("ui.on")), valueIndex = if (s.optBoolean("writeEsdeGamelists", false)) 1 else 0, id = id))
            "esdeArt" -> one(ShelfView.MenuItem(tr("ui.share_new_art_with_es_de"), tr("ui.scraped_art_and_carts_es_des"), false,
                values = listOf(tr("ui.off_imadediss_folder"), tr("ui.on")), valueIndex = if (s.optBoolean("shareArtWithEsde", false)) 1 else 0, id = id))
            // System / About
            "android" -> one(ShelfView.MenuItem(tr("ui.android_settings"), null, false, id = id))
            "home" -> one(ShelfView.MenuItem(tr("ui.home_app"), tr("ui.choose_imadedis_or_another"), false, id = id))
            "version" -> one(ShelfView.MenuItem(tr("ui.about"), tr("ui.version", "version" to dev.imadedis.BuildConfig.VERSION_NAME), false, enabled = false, id = id))
            "bugReport" -> one(ShelfView.MenuItem(tr("ui.make_bug_report"), null, false, id = id))
            "updateCheck" -> one(ShelfView.MenuItem(tr("ui.updates_check"), updateStatus, false, id = id))
            "updateAuto" -> one(ShelfView.MenuItem(tr("ui.updates_auto"), tr("ui.updates_auto_note"), false,
                values = listOf(tr("ui.off"), tr("ui.updates_daily")), valueIndex = if (s.optString(Updates.KEY_CHECK, "") == Updates.AUTO) 1 else 0, id = id))
            "updateChannel" -> one(ShelfView.MenuItem(tr("ui.updates_channel"), tr("ui.updates_channel_note"), false,
                values = listOf(tr("ui.updates_stable"), tr("ui.updates_experimental")),
                valueIndex = if (Updates.channel(s, dev.imadedis.BuildConfig.VERSION_NAME) == Updates.EXPERIMENTAL) 1 else 0, id = id))
            else -> emptyList()
        }
    }

    /** A setting row changed (left / right, or A on a value row) on a Start Menu page. */
    private fun pageValue(menu: ShelfView.Menu, item: ShelfView.MenuItem) {
        val key = openKey
        val sysName = key?.takeIf { it != FAVORITES }
        val v = item.valueIndex
        fun save(f: (dev.imadedis.json.JSONObject) -> Unit, after: (() -> Unit)? = null) = io.execute { state.data.updateSettings(f); after?.let { main.post(it) } }
        when (item.id) {
            "wall" -> io.execute { state.wallpapers.list().getOrNull(v)?.let { state.wallpapers.setActive(it.name, null) }; main.post { loadWallpaper(key) } }
            "sysWall" -> sysName?.let { sys -> io.execute { val w = state.wallpapers.list(); state.wallpapers.setActive(if (v == 0) "" else w.getOrNull(v - 1)?.name ?: return@execute, sys); main.post { loadWallpaper(key) } } }
            "slot" -> io.execute { val b = state.bezels.list(); state.bezels.setActive(if (v == 0) Bezels.AUTO else b.getOrNull(v - 1)?.name ?: return@execute, null); main.post { loadBezel(currentSystem()) } }
            "topSlot" -> io.execute { val b = state.bezels.list(); state.bezels.setActive(if (v == 0) "" else b.getOrNull(v - 1)?.name ?: return@execute, Bezels.TOP); main.post { loadBezel(currentSystem()) } }
            "sysSlot" -> sysName?.let { sys -> io.execute { val b = state.bezels.list(); state.bezels.setActive(if (v == 0) "" else b.getOrNull(v - 1)?.name ?: return@execute, sys); main.post { loadBezel(currentSystem()) } } }
            "layoutSystems", "layoutGames" -> save({ it.put(item.id, LAYOUTS[v]) }) { reloadShelf() }
            "sysArt" -> save({ it.put("systemArt", if (v == 1) "consoles" else "carts") }) { reloadShelf() }
            "syncMode" -> save({ it.put("syncMode", dev.imadedis.launcher.Sync.MODES[v]) })
            "linkMode" -> save({ it.put("linkMode", if (v == 1) "open" else "off") }) { linkUpdate() }
            "esdeWrite" -> save({ it.put("writeEsdeGamelists", v == 1) })
            "esdeArt" -> save({ it.put("shareArtWithEsde", v == 1) })
            "wrap" -> { shelf.wrap = v == 1; save({ it.put("wrapShelves", v == 1) }) }
            "updateAuto" -> save({ it.put(Updates.KEY_CHECK, if (v == 1) Updates.AUTO else Updates.MANUAL) })
            "updateChannel" -> save({ it.put(Updates.KEY_CHANNEL, if (v == 1) Updates.EXPERIMENTAL else Updates.STABLE) })
            "language" -> {
                val code = if (v == 0) "" else dev.imadedis.i18n.Tr.LANGUAGES.keys.toList()[v - 1]
                io.execute {
                    state.data.updateSettings { if (code.isEmpty()) it.remove("language") else it.put("language", code) }
                    dev.imadedis.App.applyLanguage(state.data)
                    main.post { refreshPage(); reloadShelf() }
                }
            }
            "cartColours" -> save({ it.put("cartColours", if (v == 0) "real" else "system") }) { reloadShelf() }
            "loading" -> io.execute {
                val mode = LoadingScreen.choices(LoadingScreen.info(state.data)).getOrNull(v)?.first ?: LoadingScreen.AUTO
                LoadingScreen.setMode(state.data, mode)
            }
            "mergeRegions" -> save({ it.put("mergeRegions", v == 0) }) { reloadShelf() }
            "turnOverMode" -> save({ it.put("turnOver", TURN_OVER_MODES[v]) })
            "theme" -> { val t = ShelfView.MenuTheme.ALL[v]; shelf.menuTheme = t; save({ it.put("menuTheme", t.id) }) }
            "large" -> { shelf.largeText = v == 1; save({ it.put("largeText", v == 1) }) }
            "brightness" -> dev.imadedis.launcher.Brightness.set(this, dev.imadedis.launcher.Brightness.LEVELS[v])
            "letter" -> save({ it.put("letterJump", v == 0) })
            "selectButton" -> save({ it.put("selectButton", SELECT_MODES[v]) })
            "saverMinutes", "saverStretch", "saverSound", "saverFavorites", "saverMax", "saverResume" -> io.execute {
                state.data.updateSettings { s ->
                    when (item.id) {
                        "saverMinutes" -> s.put("screensaverMinutes", Screensaver.Settings.MINUTES[v])
                        "saverStretch" -> s.put("screensaverStretch", v == 1)
                        "saverSound" -> s.put("screensaverSound", v == 1)
                        "saverFavorites" -> s.put("screensaverFavorites", v == 1)
                        "saverMax" -> s.put("screensaverMax", Screensaver.Settings.MAX[v])
                        else -> s.put("screensaverResume", v == 1)
                    }
                }
                val st = Screensaver.Settings.read(state.data, state.esde)
                main.post { saver.settings = st }
            }
            "scrapeSrc", "scrapeSys", "scrapeMeta", "scrapeRegion", "scrapeOver", "scrapeCarts", "scrapeConsoles" -> io.execute {
                val o = scrapeOpts()
                saveScrapeOpts(when (item.id) {
                    "scrapeSrc" -> o.copy(source = if (v == 1) "screenscraper" else "libretro")
                    "scrapeSys" -> when { v == 0 -> o.copy(systems = emptySet()); v - 1 < scrapeSystemNames.size -> o.copy(systems = setOf(scrapeSystemNames[v - 1])); else -> o }
                    "scrapeMeta" -> o.copy(metadata = v == 1)
                    "scrapeRegion" -> o.copy(region = dev.imadedis.scrape.Regions.choices.getOrElse(v) { "us" })
                    "scrapeOver" -> o.copy(overwrite = v == 1)
                    "scrapeCarts" -> o.copy(buildCarts = v == 1)
                    else -> o.copy(consoles = v > 0, consoleStyle = if (v == 2) "illustration" else "photo")
                })
                if (item.id == "scrapeSrc") main.post { refreshPage() }
            }
            "qr" -> { webQrFor = v; refreshPage() }
            "webAlways" -> {
                val on = v == 1
                if (on && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
                io.execute { dev.imadedis.companion.IMadeDisWeb.setAlwaysOn(this, on); main.postDelayed({ refreshPage() }, 600) }
            }
        }
    }

    /** Where the last bug report was saved (shown below the About page). */
    private var bugReportSaved: String? = null

    /** About > Make a bug report: saved in IMadeDis/bug-reports (with file access) and offered to Android's share sheet. */
    private fun makeBugReport() {
        shelf.toast(tr("ui.bug_report_making"), 5000)
        io.execute {
            val made = try { dev.imadedis.launcher.BugReports.make(this) } catch (e: Exception) {
                Log.w(TAG, "bug report", e); main.post { shelf.toast(tr("ui.bug_report_failed", "reason" to (e.message ?: e.javaClass.simpleName)), 4000) }; return@execute
            }
            main.post {
                bugReportSaved = made.savedIn
                if (shelf.menu?.items?.any { it.id == "bugReport" } == true) refreshPage()
                shelf.toast(made.savedIn?.let { tr("ui.bug_report_saved", "path" to it) } ?: tr("ui.bug_report_made"), 6000)
                try { startActivity(dev.imadedis.launcher.BugReports.shareIntent(made.name)) } catch (e: Exception) { Log.w(TAG, "share", e) }
            }
        }
    }

    /** A row chosen with A (not a value row) on a Start Menu page. */
    private fun pagePick(menu: ShelfView.Menu, item: ShelfView.MenuItem) {
        if (MenuTree.isPageLink(item.id)) { openPage(MenuTree.pageOf(item.id)); return }
        when (item.id) {
            "close" -> shelf.menu = null
            "sysEmu" -> openKey?.takeIf { it != FAVORITES }?.let { saveSel(); systemEmulatorMenu(it) }
            "brightPerm" -> { shelf.menu = null; startActivity(dev.imadedis.launcher.Brightness.permissionIntent(this)) }
            "buttons" -> { saveSel(); controlsMenu(::showTop) }
            "home" -> { shelf.menu = null; startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
            "android" -> { shelf.menu = null; startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            "syncFolder" -> { saveSel(); browseFor = "sync"; browseBack = ::showTop; browseMenu(state.sync.folder()?.takeIf { it.isDirectory }) }
            "syncNow" -> { saveSel(); syncNow(manual = true) }
            "bugReport" -> { saveSel(); makeBugReport() }
            "updateCheck" -> { saveSel(); checkUpdates(manual = true) }
            "saverNow" -> { shelf.menu = null; startScreensaver(quiet = false) }
            "sounds", "shelfWrap", "shelfDust", "shelfWear" -> {
                val on = !item.checked
                io.execute {
                    if (item.id == "sounds") state.data.updateSettings { it.put("sounds", on) } else state.shelf.setSwitch(item.id, on)
                    main.post { refreshPage(); reloadShelf() }
                }
            }
            "cleanAll" -> { saveSel(); shelf.menu = ShelfView.Menu(tr("ui.clean_all_carts_2"), listOf(
                ShelfView.MenuItem(tr("ui.cancel"), null, false),
                ShelfView.MenuItem(tr("ui.clean_every_cart"), tr("ui.dust_and_wear_wiped_wrapped_carts"), false),
            ), tr("ui.re_wrap_undoes_the_opening_not"), 0, tag = "confirmClean", back = ::showTop) }
            "rewrap" -> if (item.enabled) { shelf.menu = null; rewrap() } else shelf.toast(tr("ui.no_carts_were_opened_by_clean"), 2000)
            "scrapeGo" -> {
                if (state.scraper.status.running) { state.scraper.cancel(); shelf.toast(tr("ui.stopping_after_the_current_game"), 2000); refreshPage(); return }
                if (!Environment.isExternalStorageManager()) { shelf.toast(tr("ui.imadedis_needs_all_files_access_first"), 2500); return }
                io.execute {
                    val err = try { state.scraper.start(scrapeOpts()) } catch (e: Exception) { e.message ?: tr("ui.could_not_start") }
                    main.post {
                        if (err != null) shelf.toast(err, 3000) else { main.removeCallbacks(scrapeWatch); main.postDelayed(scrapeWatch, 2000) }
                        refreshPage()
                    }
                }
            }
            "scrapeAccount" -> { saveSel(); scrapeAccountDialog() }
            "webOpen" -> startActivity(Intent(this, dev.imadedis.companion.WebActivity::class.java))
            "renew" -> { saveSel(); shelf.menu = ShelfView.Menu(tr("ui.new_password_2"), listOf(
                ShelfView.MenuItem(tr("ui.cancel"), null, false),
                ShelfView.MenuItem(tr("ui.make_a_new_password"), tr("ui.every_browser_has_to_sign_in"), false),
            ), null, 0, tag = "webNewPw", back = ::showTop) }
        }
    }

    // ------------------------------------------------------------------ IMadeDis Web on another device
    private var webQrFor = 0

    /** Addresses to open IMadeDis Web from a desktop or phone, the login, and a QR code that signs in. */
    /** The IMadeDis Web panel (or a sub-menu of it) went away: let the server go and the screen sleep. */
    override fun onMenuGone(old: ShelfView.Menu) {
        val still = shelf.menu?.tag
        if (isWebMenu(old) && !isWebMenu(shelf.menu)) releasePanel()
    }

    private fun isWebMenu(m: ShelfView.Menu?) = m != null && (m.tag == "webNewPw" || m.items.any { it.id in WEB_ROWS })

    private fun releasePanel() {
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        io.execute { dev.imadedis.companion.IMadeDisWeb.release(this, "panel") }
    }

    /** QR code drawn with hard edges (10 px per module, so scaling stays crisp). */
    private fun qrBitmap(text: String): Bitmap? = try {
        val g = dev.imadedis.companion.Qr.grid(text)
        val scale = 10
        Bitmap.createBitmap(dev.imadedis.companion.Qr.pixels(g, scale), g.size * scale, g.size * scale, Bitmap.Config.ARGB_8888)
    } catch (e: Exception) { Log.w(TAG, "qr", e); null }

    override fun onMenuValue(menu: ShelfView.Menu, index: Int) {
        val item = menu.items.getOrNull(index) ?: return
        if (menu.tag.startsWith("page:")) { pageValue(menu, item); return }
        if (menu.tag == "game" && item.id == "cartColour") menuGame?.let { g ->
            // applied once the choice settles, so stepping through colours doesn't rebuild the cart each time
            val code = dev.imadedis.launcher.CartColourStore.CHOICES[item.valueIndex]
            main.removeCallbacks(pendingColour)
            pendingColour = Runnable { setCartColour(g, code) }
            main.postDelayed(pendingColour, 800)
        }
    }

    /** What every button does (read-only list; Select shows its current mapping). */
    private fun controlsMenu(back: (() -> Unit)? = null) {
        val sel = SELECT_LABELS[SELECT_MODES.indexOf(state.data.settings().optString("selectButton", "back")).coerceAtLeast(0)]
        val rows = listOf(
            tr("ui.d_pad_left_right") to tr("ui.move_along_the_shelf"),
            tr("ui.d_pad_up_down") to tr("ui.next_previous_letter"),
            tr("ui.hold_start_up_down") to tr("ui.screen_brightness"),
            "A" to tr("ui.open_a_system_play_a_game"),
            "B" to "back",
            tr("ui.hold_b") to tr("ui.wipe_a_dusty_or_worn_cart"),
            "X" to tr("ui.game_menu_emulator_turn_over_clean"),
            tr("ui.x_on_the_systems_shelf") to tr("ui.shelf_life"),
            "Y" to tr("ui.add_to_remove_from_favorites"),
            "L1 / R1" to tr("ui.previous_next_system"),
            "L2 / R2" to tr("ui.jump_10"),
            tr("ui.start") to tr("ui.this_menu"),
            tr("ui.select") to sel.lowercase(),
            tr("ui.home") to tr("ui.back_to_the_systems_shelf"),
            tr("ui.touch") to tr("ui.swipe_to_move_tap_to_open"),
            tr("ui.long_press_a_cart") to tr("ui.add_to_remove_from_favorites"),
        )
        shelf.menu = ShelfView.Menu(tr("ui.controls"),
            rows.map { (k, v) -> ShelfView.MenuItem(k, v, false) },
            tr("ui.up_down_to_scroll_b_to"), 0, tag = "controls", back = back)
    }

    /** Select does what the Start menu says: turn the cart over, open the companion, or nothing. */
    override fun onSelectButton(index: Int) {
        when (state.data.settings().optString("selectButton", "back")) {
            "companion" -> { openAlone("web") }
            "none" -> {}
            else -> if (index >= 0) turnOver(index)
        }
    }

    override fun canWipe(index: Int): Boolean {
        val key = openKey ?: return rows.getOrNull(index)?.let { consoleLooks[it.key]?.cleanable } == true
        val g = games.getOrNull(index) ?: return false
        return looks[gkey(g)]?.cleanable == true
    }

    override fun onWipe(index: Int) {
        if (openKey == null) { rows.getOrNull(index)?.let { cleanConsole(it.key) }; return }
        games.getOrNull(index)?.let { cleanCart(it) }
    }

    private fun cleanConsole(system: String) {
        io.execute {
            state.shelf.update { it.cleanConsole(system, ShelfStore.nowSecs()); true }
            main.post { reloadShelf { shelf.shine(shelf.selected) } }
        }
    }

    /** The "Turning a cart over shows" setting ("both", from an earlier version, is now "info"). */
    private fun turnOverMode(s: dev.imadedis.json.JSONObject = state.data.settings()) =
        s.optString("turnOver", "board").let { if (it == "both") "info" else it }

    /**
     * Flip the cart over to its board and play-time sticker (Fragile's opened back). With "Board
     * and game info" it also moves to the left and the game info opens beside it (kinds without a
     * board move over front side out).
     */
    private fun turnOver(index: Int) {
        val key = openKey
        if (key == null) { shelf.toast(tr("ui.open_a_system_to_turn_its"), 2000); return }
        val g = games.getOrNull(index) ?: return
        val withInfo = turnOverMode() == "info"
        val hasBoard = dev.imadedis.art.Shells.shellFor(g.system).first in BOARD_KINDS
        if (!hasBoard) {
            if (withInfo) showInfo(g)
            else shelf.toast(tr("ui.no_board_for_system", "system" to systemName(g.system)), 2000)
            return
        }
        openBoard(index, g)
        if (withInfo) showInfo(g)
    }

    private fun openBoard(index: Int, g: Game) {
        val secs = playSecs[gkey(g)] ?: 0L
        val text = if (secs > 0) ShelfLife.stickerTimeText(secs) else null
        val stem = File(g.id).nameWithoutExtension
        shelf.openBack(index) {
            art.get("board:${g.system}/${g.id}:${text}") { art.board(g.system, ShelfLook.cleanLabel(g.name), text, ShelfLife.seedOf(stem)) }
        }
    }

    // ------------------------------------------------------------------ game info and manual
    private lateinit var info: GameInfo
    private lateinit var manual: ManualView

    /** Box art first, then the rest, as the info screen steps through them. */
    private val INFO_PICTURES = listOf("covers", "backcovers", "3dboxes", "miximages", "titlescreens", "screenshots", "fanart", "physicalmedia")

    /** A game's details and pictures over the shelf (Select / turn over, or X > Game info). */
    private fun showInfo(g: Game) {
        io.execute {
            val m = g.meta
            val lines = ArrayList<String>()
            fun line(key: String, v: String?) { v?.trim()?.takeIf { it.isNotEmpty() }?.let { lines += tr(key, "v" to it) } }
            line("info.released", m["releasedate"]?.let { formatEsdeDate(it) })
            line("info.developer", m["developer"])
            line("info.publisher", m["publisher"])
            line("info.genre", m["genre"])
            line("info.players", m["players"])
            m["rating"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { r ->
                val stars = (r * 5).let { Math.round(it * 2) / 2.0 }
                lines += tr("info.rating", "v" to "★".repeat(stars.toInt()) + (if (stars % 1 != 0.0) "½" else "") + "☆".repeat((5 - Math.ceil(stars)).toInt()))
            }
            (playSecs[gkey(g)] ?: 0L).takeIf { it >= 60 }?.let { lines += tr("ui.played_time", "time" to ShelfLife.playTimeText(it)) }
            val pics = INFO_PICTURES.mapNotNull { k -> g.media[k]?.takeIf { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }?.let { k to it } }
            val pdf = g.media["manuals"]?.takeIf { it.isFile && it.extension.equals("pdf", true) }
            val fallback = lastArt[gkey(g)]
            main.post { info.theme(shelf.menuTheme); shelf.aside(true); info.show(g, pics, lines, m["desc"], pdf, fallback) }
        }
    }

    /** ES-DE's "19980315T000000" as a date in the chosen language (just the year when that is all there is). */
    /** The language's date format, the same on every build (shared Dates). */
    private fun formatEsdeDate(v: String): String? = dev.imadedis.i18n.Dates.esde(v)

    override fun onInfoManual(g: Game, pdf: File) {
        if (!manual.open(pdf)) shelf.toast(tr("manual.unreadable"), 2500)
    }

    override fun onInfoClosed() { shelf.closeBack(); shelf.aside(false); shelf.requestFocus() }

    private fun openManual(g: Game) {
        val pdf = g.media["manuals"]?.takeIf { it.isFile } ?: run { shelf.toast(tr("manual.none"), 2000); return }
        if (!manual.open(pdf)) shelf.toast(tr("manual.unreadable"), 2500)
    }

    // ------------------------------------------------------------------ X menus
    override fun onOptions(index: Int) {
        when (openKey) {
            null -> { openAlone("shelf") }
            else -> games.getOrNull(index)?.let { gameMenu(it) }
        }
    }

    private var menuGame: Game? = null

    /** X on a game: its emulator, and wiping the cart when it has dust or wear. */
    private fun gameMenu(g: Game) {
        io.execute {
            val current = try { state.launcher.options(g).firstOrNull { it.first.isCurrent }?.first?.label } catch (_: Exception) { null }
            val look = looks[gkey(g)] ?: Look()
            val played = try { state.shelf.read { val k = it.kept(g); k.esdePlayed || k.record?.unwrapped() == true } } catch (_: Exception) { false }
            val colourChoice = try { state.cartColours.choice(g.system, File(g.id).nameWithoutExtension) } catch (_: Exception) { "auto" }
            main.post {
                menuGame = g
                val items = ArrayList<ShelfView.MenuItem>()
                items += ShelfView.MenuItem(tr("ui.emulator"), current ?: "-", false)
                items += ShelfView.MenuItem(tr("ui.turn_the_cart_over"), tr(if (turnOverMode() == "info") "ui.board_and_game_info" else "ui.board_and_play_time"), false,
                    dev.imadedis.art.Shells.shellFor(g.system).first in BOARD_KINDS) // kinds with a board
                items += ShelfView.MenuItem(tr("ui.clean_cart"), when {
                    look.cleanable -> when { look.dust > 0 && look.wear > 0 -> tr("ui.dust_and_wear"); look.dust > 0 -> tr("ui.dust_lower"); else -> tr("ui.wear_lower") }
                    else -> tr("ui.nothing_to_wipe")
                }, false, look.cleanable)
                items += ShelfView.MenuItem(tr("ui.reset_to_unplayed"), if (played) tr("ui.forget_play_time_back_in_its") else tr("ui.never_played"), false, played)
                items += ShelfView.MenuItem(tr("info.title"), tr("info.title_note"), false, id = "info")
                val hasManual = g.media["manuals"]?.isFile == true
                items += ShelfView.MenuItem(tr("manual.title"), if (hasManual) null else tr("manual.none_short"), false, hasManual, id = "manual")
                if (colourable(g)) {
                    val choices = dev.imadedis.launcher.CartColourStore.CHOICES
                    items += ShelfView.MenuItem(tr("ui.cart_colour"), null, false, values = choices.map { tr("colour.$it") },
                        valueIndex = choices.indexOf(colourChoice).coerceAtLeast(0), id = "cartColour")
                }
                val secs = playSecs[gkey(g)] ?: 0L
                shelf.menu = ShelfView.Menu(g.name, items,
                    if (secs > 0) tr("ui.played_time", "time" to ShelfLife.playTimeText(secs)) else tr("ui.never_played_2"), 0, tag = "game")
            }
        }
    }

    private var pendingColour = Runnable {}

    /** Carts have a colour to choose; discs and app carts do not. */
    private fun colourable(g: Game) = g.system != "androidapps" &&
        dev.imadedis.art.Shells.shellFor(g.system).first.let { it != "disc" && it != "generic" }

    /** A game's cart colour changed: repaint its cart (from its label or scraped art) and show it. */
    private fun setCartColour(g: Game, code: String) {
        io.execute {
            val stem = File(g.id).nameWithoutExtension
            state.cartColours.setChoice(g.system, stem, code)
            val rebuilt = g.media["physicalmedia"] == null || (try { state.art.recolour(g.system, stem) } catch (_: Exception) { false })
            repaints.merge(gkey(g), 1, Int::plus)
            state.library.reload()
            main.post { shelf.menu = null; reloadShelf(if (rebuilt) tr("ui.cart_repainted") else tr("ui.cart_no_art")) }
        }
    }

    /** X on the systems shelf: Shelf Life for every cart. */
    /** The per-game emulator picker (ES-DE's "alternative emulator"). */
    private fun emulatorMenu(g: Game) {
        io.execute {
            val opts = try { state.launcher.options(g) } catch (e: Exception) { Log.e(TAG, "options", e); emptyList() }
            main.post {
                if (opts.isEmpty()) { shelf.toast(tr("ui.no_emulator_choices", "system" to systemName(g.system))); return@post }
                // installed ones, plus the current/default choice even if it is missing
                val shown = opts.filter { (o, ok) -> ok || o.isCurrent || o.isDefault }
                val hidden = opts.size - shown.size
                pickerGame = g
                pickerOptions = shown.map { it.first }
                shelf.menu = ShelfView.Menu(
                    tr("ui.emulator_for", "game" to g.name),
                    shown.map { (o, ok) ->
                        val note = listOfNotNull(if (o.isDefault) tr("ui.system_default") else null, if (!ok) tr("ui.not_installed") else null)
                        ShelfView.MenuItem(o.label, note.joinToString(", ").ifEmpty { null }, o.isCurrent, ok)
                    },
                    if (hidden > 0) trn("ui.more_not_installed", hidden) else null,
                    shown.indexOfFirst { it.first.isCurrent }.coerceAtLeast(0),
                    tag = "emulator", back = { gameMenu(g) },
                )
            }
        }
    }

    /**
     * Start Menu > This system > Emulator: the emulator every game of the system starts in (a game's
     * own choice in its X menu still wins). First row: follow ES-DE's own setting (or the first
     * command), then the installed emulators. Kept in IMadeDis's own records; ES-DE's files untouched.
     */
    private fun systemEmulatorMenu(system: String) {
        io.execute {
            val opts = try { state.launcher.systemOptions(system) } catch (e: Exception) { Log.e(TAG, "options", e); emptyList() }
            val own = state.library.ownSystemEmulator(system)
            main.post {
                if (opts.isEmpty()) { shelf.toast(tr("ui.no_emulator_choices", "system" to systemName(system))); return@post }
                val shown = opts.filter { (o, ok) -> ok || o.isCurrent || o.isDefault }
                val hidden = opts.size - shown.size
                val base = opts.firstOrNull { it.first.isDefault }?.first?.label ?: "-"
                sysPickerSystem = system
                sysPickerOptions = listOf<String?>(null) + shown.map { it.first.label }
                val items = listOf(ShelfView.MenuItem(tr("ui.follow_es_de"), base, own == null)) + shown.map { (o, ok) ->
                    val note = listOfNotNull(if (o.isDefault) tr("ui.system_default") else null, if (!ok) tr("ui.not_installed") else null)
                    ShelfView.MenuItem(o.label, note.joinToString(", ").ifEmpty { null }, own != null && o.isCurrent, ok)
                }
                shelf.menu = ShelfView.Menu(tr("ui.emulator_for", "game" to systemName(system)), items,
                    listOfNotNull(tr("ui.system_emulator_note"), if (hidden > 0) trn("ui.more_not_installed", hidden) else null).joinToString("  "),
                    (if (own == null) 0 else shown.indexOfFirst { it.first.isCurrent } + 1).coerceAtLeast(0),
                    tag = "sysEmulator", back = ::showTop)
            }
        }
    }
    private var sysPickerSystem: String? = null
    private var sysPickerOptions: List<String?> = emptyList()

    private var pickerGame: Game? = null
    private var pickerOptions: List<dev.imadedis.library.EmulatorOption> = emptyList()

    override fun onMenuPick(menu: ShelfView.Menu, index: Int) {
        val item = menu.items.getOrNull(index) ?: return
        when (menu.tag) {
            "updateAsk" -> {
                val auto = item.id == "yes"
                shelf.menu = null
                io.execute { state.data.updateSettings { it.put(Updates.KEY_CHECK, if (auto) Updates.AUTO else Updates.MANUAL) }; if (auto) main.post { checkUpdates(manual = false) } }
            }
            "updateOffer" -> {
                val f = updateFound ?: run { shelf.menu = null; return }
                when (item.id) {
                    "install" -> installUpdate(f)
                    "page" -> { updateBack?.invoke() ?: run { shelf.menu = null }; startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(f.release.page))) }
                    "skip" -> { io.execute { state.data.updateSettings { it.put(Updates.KEY_SKIP, f.release.version) } }; updateBack?.invoke() ?: run { shelf.menu = null } }
                    else -> updateBack?.invoke() ?: run { shelf.menu = null }
                }
            }
            "game" -> {
                val g = menuGame ?: return
                if (item.id == "info") { shelf.menu = null; showInfo(g); return }
                if (item.id == "manual") { if (item.enabled) { shelf.menu = null; openManual(g) } else shelf.toast(tr("manual.none"), 2000); return }
                when (index) {
                    0 -> emulatorMenu(g)
                    1 -> if (item.enabled) { shelf.menu = null; turnOver(shelf.selected) } else shelf.toast(tr("ui.no_board_for_this_kind_of"), 1500)
                    2 -> if (item.enabled) { shelf.menu = null; cleanCart(g) } else shelf.toast(tr("ui.this_cart_is_clean"), 1500)
                    3 -> if (item.enabled) shelf.menu = ShelfView.Menu(tr("ui.reset_game_q", "game" to g.name), listOf(
                        ShelfView.MenuItem(tr("ui.cancel"), null, false),
                        ShelfView.MenuItem(tr("ui.reset_to_unplayed"), tr("ui.play_time_play_count_and_last"), false),
                    ), if (state.writeEsdeGamelists()) tr("ui.also_removed_from_es_des_gamelist")
                       else tr("ui.es_de_keeps_its_own_record"), 0, tag = "confirmReset", back = { gameMenu(g) })
                    else shelf.toast(tr("ui.this_game_has_never_been_played"), 1500)
                }
            }
            "emulator" -> pickEmulator(menu, index)
            "sysEmulator" -> {
                val sys = sysPickerSystem ?: return
                if (index !in sysPickerOptions.indices || !item.enabled) return
                val label = sysPickerOptions[index]
                io.execute {
                    state.library.setShelfEmulator(sys, label)
                    main.post { shelf.toast(tr("ui.system_emulator_set", "system" to systemName(sys), "emulator" to (label ?: tr("ui.follow_es_de")))); showTop(); reloadShelf() }
                }
            }
            "confirmClean" -> if (index == 1) { shelf.menu = null; cleanAll() } else showTop()
            "confirmReset" -> { val g = menuGame; if (index == 1 && g != null) { shelf.menu = null; resetUnplayed(g) } else menuGame?.let { gameMenu(it) } }
            "webNewPw" -> {
                if (index == 1) io.execute { dev.imadedis.companion.Prefs.resetPassword(this); main.post { showTop(); shelf.toast(tr("ui.new_password_made"), 2000) } }
                else showTop()
            }
            "scrapeMedia" -> {
                val kind = dev.imadedis.scrape.MediaKind.values().getOrNull(index)
                if (kind == null) { backPage(); return }
                io.execute {
                    val o = scrapeOpts()
                    saveScrapeOpts(o.copy(media = if (kind in o.media) o.media - kind else o.media + kind))
                    main.post { scrapeMediaMenu(index) }
                }
            }
            "setup" -> when {
                item.id.startsWith("use:") -> setupFound.getOrNull(item.id.removePrefix("use:").toInt())?.let { useGamesFolder(it.dir) }
                item.id == "make" -> makeMenu()
                item.id == "browse" -> browseMenu(null)
                item.id == "back" -> menu.back?.invoke() ?: run { shelf.menu = null }
            }
            "make" -> if (item.id.startsWith("vol:")) storageRoots().getOrNull(item.id.removePrefix("vol:").toInt())?.let { root ->
                val target = dev.imadedis.library.GamesFolder.resolveNoCase(root, "ROMs") ?: File(root, "ROMs")
                confirmMake(target)
            }
            "makeConfirm" -> if (item.id == "go") makeGamesFolder(File(menu.items[index].note ?: return)) else setupBackOr()
            "browse" -> when {
                item.id == "up" -> browseMenu(browseDir?.parentFile?.takeIf { p -> storageRoots().none { it == browseDir } })
                item.id == "use" && browseFor == "sync" -> browseDir?.let { d ->
                    io.execute { state.data.updateSettings { it.put("syncFolder", d.path) }; main.post { shelf.toast(tr("sync.folder_set", "path" to d.path), 2500); browseDone() } }
                }
                item.id == "use" -> browseDir?.let { useGamesFolder(it) }
                item.id == "makeHere" -> browseDir?.let { confirmMake(it) }
                item.id.startsWith("dir:") -> browseMenu(File(item.id.removePrefix("dir:")))
            }
            "linkWait", "linkCode", "linkPeer" -> linkPick(menu, item, index)
            else -> if (menu.tag == "page:link" && linkPick(menu, item, index)) Unit else if (menu.tag.startsWith("page:")) pagePick(menu, item)
        }
    }

    // ------------------------------------------------------------------ built-in sync (LinkSync over LinkNet)
    private var linkShown = false
    private val linkTried = HashMap<String, Long>()
    @Volatile private var linkBusy = false
    private var pendingLink: dev.imadedis.launcher.LinkSync.Pending? = null
    private val LINK_TAGS = setOf("page:link", "linkWait", "linkCode", "linkPeer")
    private fun linkOn() = state.data.settings().optString("linkMode", "off") == "open"

    /** Listening and announcing while in front and "When both are open" is on, or while the Devices nearby pages show. */
    private fun linkUpdate() {
        val want = inFront && (linkOn() || linkShown)
        io.execute { if (want) { state.linkServer.start(); state.discovery.start() } else { state.linkServer.stop(); state.discovery.stop() } }
    }

    private val linkTick = object : Runnable {
        override fun run() {
            if (!inFront) return
            main.postDelayed(this, 3000)
            val shown = shelf.menu?.tag in LINK_TAGS
            if (shown != linkShown) { linkShown = shown; linkUpdate(); if (!shown) state.link.pairingOpen = false }
            if (shelf.menu?.tag == "page:link") linkMenu(shelf.menu?.index ?: 0)
            if (linkOn()) linkSyncDue(null)
        }
    }
    /** Checked often while the waiting dialog shows: another device's pairing comes up at once. */
    private val linkWaitTick = object : Runnable {
        override fun run() {
            if (shelf.menu?.tag != "linkWait") return
            val p = state.link.incoming
            if (p != null) { pendingLink = p; shelf.menu = linkCodeMenu(p) } else main.postDelayed(this, 400)
        }
    }

    private fun linkArrived() = main.post {
        io.execute { dev.imadedis.App.applyLanguage(state.data) }
        reloadShelf()
        if (shelf.menu?.tag == "page:link") linkMenu(shelf.menu?.index ?: 0)
    }

    /** Sync with paired devices that are nearby (each at most every 5 min, unless `only` names one to do now). */
    private fun linkSyncDue(only: String?) {
        if (linkBusy) return
        io.execute {
            val peers = state.link.peers().filter { only == null || it.id == only }
            val near = state.discovery.nearby().associateBy { it.id }
            val now = SystemClock.uptimeMillis()
            val due = peers.filter { p -> only != null || (near.containsKey(p.id) && now - (linkTried[p.id] ?: -1_000_000L) > 300_000) }
            if (due.isEmpty() || linkBusy) return@execute
            linkBusy = true
            due.forEach { linkTried[it.id] = now }
            var changed = false; var note: String? = null
            for (p in due) {
                val addr = near[p.id]?.address ?: p.address
                val r = if (addr == null) dev.imadedis.launcher.LinkSync.Report(false, "no-address") else state.link.syncWith(p, addr)
                Log.i(TAG, "link: ${p.name} ${r.message} got ${r.got} gave ${r.gave} applied ${r.applied}")
                if (r.ok && r.applied > 0) changed = true
                if (!r.ok) linkTried[p.id] = now - 300_000 + 15_000 // e.g. the other side hasn't confirmed yet: soon again
                if (only != null) note = if (r.ok) tr("link.synced", "name" to p.name, "got" to r.got, "gave" to r.gave)
                    else if (r.message == "not-paired") tr("link.not_paired_there", "name" to p.name)
                    else tr("link.sync_failed", "name" to p.name, "reason" to r.message)
            }
            linkBusy = false
            if (changed) linkArrived()
            note?.let { n -> main.post { shelf.toast(n, 3000) } }
        }
    }

    private fun linkMenu(select: Int = 0) {
        linkShown = true; linkUpdate()
        io.execute {
            val near = state.discovery.nearby(); val peers = state.link.peers(); val paired = peers.map { it.id }.toSet()
            val on = linkOn()
            main.post {
                val rows = ArrayList<ShelfView.MenuItem>()
                rows += ShelfView.MenuItem(tr("link.mode"), null, false, values = listOf(tr("ui.off"), tr("link.mode_on")), valueIndex = if (on) 1 else 0, id = "linkMode")
                rows += ShelfView.MenuItem(tr("link.wait"), tr("link.wait_note"), false, id = "linkWait")
                for (p in peers) {
                    val seen = if (near.any { it.id == p.id }) tr("link.nearby") else tr("link.away")
                    val last = if (p.lastSync > 0) tr("link.last_synced", "time" to android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(p.lastSync))) else tr("link.never")
                    rows += ShelfView.MenuItem(p.name, "$seen · $last", false, id = "linkPeer:" + p.id)
                }
                for (f in near) if (f.id !in paired) rows += ShelfView.MenuItem(f.name, tr("link.nearby_unpaired"), false, id = "linkPair:" + f.address + "|" + f.name)
                rows += ShelfView.MenuItem(tr("link.address"), tr("link.address_note"), false, id = "linkAddress")
                if (pageStack.lastOrNull()?.id != "link" && shelf.menu?.tag != "page:link") return@post // left meanwhile
                shelf.menu = ShelfView.Menu(tr("link.title"), rows, if (peers.isEmpty() && near.isEmpty()) tr("link.none_yet") else tr("link.note"),
                    select.coerceIn(0, rows.size - 1), tag = "page:link", back = ::backPage)
            }
        }
    }

    private fun linkCodeMenu(p: dev.imadedis.launcher.LinkSync.Pending) = ShelfView.Menu(tr("link.code_title", "code" to p.code.chunked(3).joinToString(" ")), listOf(
        ShelfView.MenuItem(tr("ui.cancel"), null, false), ShelfView.MenuItem(tr("link.matches"), p.peerName, false),
    ), tr("link.code_foot", "name" to p.peerName), 0, tag = "linkCode", back = { pendingLink?.let { state.link.reject(it) }; pendingLink = null; showTop() })

    private fun linkPairWith(address: String, name: String) {
        shelf.toast(tr("link.pairing", "name" to name), 2000)
        io.execute {
            try { val p = state.link.pair(address); main.post { pendingLink = p; shelf.menu = linkCodeMenu(p) } }
            catch (e: Exception) { main.post { shelf.toast(tr("link.failed", "reason" to (e.message ?: "?")), 3000) } }
        }
    }

    private fun linkAddressDialog() {
        val pad = (resources.displayMetrics.density * 20).toInt()
        val edit = android.widget.EditText(this).apply { hint = "192.168.1.50 / my-deck"; setSingleLine() }
        val box = android.widget.LinearLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(edit, android.widget.LinearLayout.LayoutParams(-1, -2)) }
        android.app.AlertDialog.Builder(this).setTitle(tr("link.address")).setMessage(tr("link.address_prompt")).setView(box)
            .setPositiveButton(tr("ui.save")) { _, _ -> val t = edit.text.toString().trim(); if (t.isNotEmpty()) linkPairWith(if (':' in t) t else "$t:${dev.imadedis.launcher.LinkSync.PORT}", t) }
            .setNegativeButton(tr("ui.cancel"), null).show()
    }

    /** A row of the Devices nearby page or one of its dialogs. */
    private fun linkPick(menu: ShelfView.Menu, item: ShelfView.MenuItem, index: Int): Boolean {
        when (menu.tag) {
            "linkWait" -> { state.link.pairingOpen = false; showTop(); return true }
            "linkCode" -> {
                val p = pendingLink
                if (index == 1 && p != null) { state.link.accept(p); linkTried.remove(p.peerId); shelf.toast(tr("link.paired", "name" to p.peerName), 2500) }
                else p?.let { state.link.reject(it) }
                pendingLink = null; state.link.pairingOpen = false; showTop(); return true
            }
            "linkPeer" -> {
                val id = linkPeerId ?: return true
                if (index == 0) { shelf.toast(tr("sync.syncing"), 1500); linkSyncDue(id); showTop() }
                else { val n = state.link.peers().firstOrNull { it.id == id }?.name ?: id; io.execute { state.link.forget(id) }; shelf.toast(tr("link.forgotten", "name" to n), 2000); main.postDelayed({ showTop() }, 200) }
                return true
            }
        }
        when {
            item.id == "linkWait" -> {
                state.link.pairingOpen = true
                shelf.menu = ShelfView.Menu(tr("link.waiting_title"), listOf(ShelfView.MenuItem(tr("ui.cancel"), null, false)),
                    tr("link.waiting_foot", "name" to state.sync.deviceName), 0, tag = "linkWait", back = { state.link.pairingOpen = false; showTop() })
                main.removeCallbacks(linkWaitTick); main.postDelayed(linkWaitTick, 400)
            }
            item.id.startsWith("linkPair:") -> item.id.removePrefix("linkPair:").let { linkPairWith(it.substringBefore('|'), it.substringAfter('|')) }
            item.id == "linkAddress" -> linkAddressDialog()
            item.id.startsWith("linkPeer:") -> {
                val id = item.id.removePrefix("linkPeer:"); linkPeerId = id
                val name = state.link.peers().firstOrNull { it.id == id }?.name ?: id
                shelf.menu = ShelfView.Menu(name, listOf(ShelfView.MenuItem(tr("link.sync_now"), null, false), ShelfView.MenuItem(tr("link.forget"), null, false)),
                    null, 0, tag = "linkPeer", back = ::showTop)
            }
            else -> return false
        }
        return true
    }
    private var linkPeerId: String? = null

    // ------------------------------------------------------------------ Scraper (on the handheld)
    private var scrapeBack: (() -> Unit)? = null
    private var scrapeSystemNames: List<String> = emptyList()
    private val scrapeTick = object : Runnable {
        override fun run() {
            val m = shelf.menu
            if (m != null && m.tag.startsWith("page:") && m.items.any { it.id == "scrapeGo" }) { refreshPage(); main.postDelayed(this, 1000) }
        }
    }
    /** Watches a run started here: when it ends, the shelf reloads so the new art shows. */
    private val scrapeWatch = object : Runnable {
        override fun run() {
            val st = state.scraper.status
            if (st.running) { main.postDelayed(this, 2000); return }
            reloadShelf(st.stopReason?.takeIf { it != tr("scrape.done") } ?: tr("ui.scraping_finished", "files" to st.files, "details" to st.details))
        }
    }

    private fun scrapeOpts() = dev.imadedis.scrape.ScrapeOptions.fromJson(state.data.settings().optJSONObject("scraper"))
    private fun saveScrapeOpts(o: dev.imadedis.scrape.ScrapeOptions) = state.data.updateSettings { it.put("scraper", o.toJson()) }

    /** The scraper panel: same options as IMadeDis Web's Scraper tab (settings.json `scraper`). */
    private fun scrapeMediaMenu(select: Int = 0) {
        io.execute {
            val o = scrapeOpts()
            main.post {
                val ss = o.source == "screenscraper"
                val items = dev.imadedis.scrape.MediaKind.values().map {
                    val usable = ss || it.libretro != null
                    ShelfView.MenuItem(it.label, if (usable) (if (it in o.media) "on" else "off") else tr("ui.screenscraper_only"), it in o.media && usable, usable)
                } + ShelfView.MenuItem(tr("ui.done"), null, false)
                shelf.menu = ShelfView.Menu(tr("ui.what_to_fetch"), items, tr("ui.a_switches_a_kind_on_or"), select.coerceIn(0, items.size - 1),
                    tag = "scrapeMedia", back = ::backPage)
            }
        }
    }

    /** The user's own ScreenScraper login, typed with the on-screen keyboard. Kept app-private. */
    private fun scrapeAccountDialog() {
        val pad = (resources.displayMetrics.density * 20).toInt()
        val user = android.widget.EditText(this).apply {
            hint = tr("ui.screenscraper_user"); setSingleLine(); setText(dev.imadedis.companion.Prefs.ssUser(this@LauncherActivity).orEmpty())
        }
        val pw = android.widget.EditText(this).apply {
            hint = if (dev.imadedis.companion.Prefs.ssPassword(this@LauncherActivity) != null) tr("ui.password_saved_leave_empty_to_keep") else tr("ui.password")
            setSingleLine(); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0); addView(user); addView(pw) }
        android.app.AlertDialog.Builder(this)
            .setTitle(tr("ui.screenscraper_account"))
            .setMessage(tr("ui.optional_with_your_own_account_screenscraper"))
            .setView(box)
            .setPositiveButton(tr("ui.save")) { _, _ ->
                dev.imadedis.companion.Prefs.setSsAccount(this, user.text.toString(), pw.text.toString().ifEmpty { null })
                showTop()
            }
            .setNeutralButton(tr("ui.remove")) { _, _ -> dev.imadedis.companion.Prefs.setSsAccount(this, null, null); showTop() }
            .setNegativeButton(tr("ui.cancel"), null)
            .show()
    }

    private fun resetUnplayed(g: Game) {
        io.execute {
            try { state.resetUnplayed(g) } catch (e: Exception) {
                Log.e(TAG, "reset", e); main.post { shelf.toast("Could not reset: ${e.message}") }; return@execute
            }
            main.post { reloadShelf(tr("ui.unplayed_again", "game" to g.name)) }
        }
    }

    private fun cleanCart(g: Game) {
        io.execute {
            state.shelf.update { it.clean(g.system, g.id, ShelfStore.nowSecs(), it.kept(g).seconds); true }
            main.post { reloadShelf { shelf.shine(shelf.selected) } }
        }
    }

    private fun cleanAll() {
        io.execute {
            val lib = state.library
            val all = lib.systems().flatMap { s -> lib.games(s.def.name).orEmpty() }
            val now = ShelfStore.nowSecs()
            state.shelf.update { log ->
                log.cleanAll(all.map { Triple(it.system, it.id, log.kept(it)) }, now)
                lib.systems().forEach { s -> log.cleanConsole(s.def.name, now) }
                true
            }
            main.post { reloadShelf(trn("ui.all_carts_cleaned", all.size)) }
        }
    }

    private fun rewrap() {
        io.execute {
            state.shelf.update { it.rewrapUnplayed(); true }
            main.post { reloadShelf(tr("ui.unplayed_carts_re_wrapped")) }
        }
    }

    /** Recompute looks and redraw whatever shelf is showing, keeping the selection. */
    private fun reloadShelf(message: String? = null, after: (() -> Unit)? = null) {
        val key = openKey
        val sel = shelf.selected
        io.execute {
            val r = loadRows()
            val list = if (key != null) loadGames(key) else emptyList()
            main.post {
                rows = r
                if (key != null && list.isNotEmpty()) { games = list; showGames(key, sel) }
                else if (key == null) { rowIndex = sel; showSystems() }
                message?.let { shelf.toast(it, 2000) }
                after?.invoke()
            }
        }
    }

    private fun pickEmulator(menu: ShelfView.Menu, index: Int) {
        val g = pickerGame ?: return
        val o = pickerOptions.getOrNull(index) ?: return
        if (!menu.items[index].enabled) { shelf.toast(tr("ui.is_not_installed", "app" to o.label)); return }
        shelf.menu = null
        if (o.isCurrent) return
        val key = openKey ?: return
        io.execute {
            try {
                state.library.setEmulator(g, if (o.isDefault) null else o.label, File(state.data.root, "backups/gamelists"))
            } catch (e: Exception) {
                Log.e(TAG, "emulator", e)
                main.post { shelf.toast(tr("ui.could_not_save_choice", "reason" to e.message)) }
                return@execute
            }
            val list = loadGames(key)
            main.post {
                games = list
                val same = list.indexOfFirst { it.system == g.system && it.id == g.id }
                showGames(key, if (same >= 0) same else null)
                shelf.toast("${g.name}: ${o.label}", 2500)
            }
        }
    }

    override fun onBack() {
        if (openKey != null) showSystems()
    }

    override fun onBrightness(direction: Int) {
        val p = dev.imadedis.launcher.Brightness.step(this, direction)
        if (p == null) { shelf.toast(tr("ui.to_change_brightness_here_allow_it"), 3000); return }
        val bars = dev.imadedis.launcher.Brightness.LEVELS.indexOf(p) + 1
        shelf.toast(tr("ui.brightness") + "  " + "\u2588".repeat(bars) + "\u2591".repeat(dev.imadedis.launcher.Brightness.LEVELS.size - bars) + "  $p%", 1200)
    }

    override fun onLetter(direction: Int) {
        if (!state.data.settings().optBoolean("letterJump", true)) return
        val key = openKey
        val groups = when (key) {
            null -> rows.map { r -> when (r.key) { FAVORITES -> dev.imadedis.library.LetterJump.FAVORITES; else -> dev.imadedis.library.LetterJump.group(r.title) } }
            else -> {
                val favBlock = key != FAVORITES && (state.esde.setting("FavoritesFirst")?.let { it != "false" } ?: true)
                games.map { dev.imadedis.library.LetterJump.group(it.sortName, favBlock && it.favorite) }
            }
        }
        val n = groups.size
        val cur = shelf.selected
        val looping = shelf.wrap && n >= 3
        val t = dev.imadedis.library.LetterJump.target(groups, cur, direction, looping) ?: return
        if (looping) shelf.selectBy(if (direction > 0) (t - cur + n) % n else -((cur - t + n) % n))
        else shelf.select(t)
    }

    override fun onJump(direction: Int) {
        val open = openKey
        if (open == null) { shelf.selectBy(direction * 5); return }
        val i = rows.indexOfFirst { it.key == open }
        if (i < 0 || rows.size < 2) return
        // past the last system: round to the first (and back), like the shelves with "Wrap around"
        val next = if (shelf.wrap) (i + direction + rows.size) % rows.size else i + direction
        if (rows.getOrNull(next) != null) openRow(next)
    }

    /** Without file access: Android's "All files access" screen for IMadeDis. Otherwise: the IMadeDis Web panel. */
    override fun onMenu() {
        if (!Environment.isExternalStorageManager()) {
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                android.net.Uri.parse("package:$packageName")))
            return
        }
        openAlone("web")
    }

    /** In front and taking input (between onResume and onPause). */
    @Volatile private var inFront = false

    override fun onPause() {
        stopRepeat()
        inFront = false
        if (Environment.isExternalStorageManager()) autoSync(minGapMs = 5_000) // send what changed while in front
        main.removeCallbacks(idleCheck)
        main.removeCallbacks(linkTick); linkUpdate() // not listening in the background
        // the screen going off pauses us: "carry on" parks the screensaver, otherwise it ends
        if (!screenOn() && saver.settings?.resumeAfterWake == true) saver.sleep() else saver.stop()
        super.onPause()
    }

    // ------------------------------------------------------------------ screensaver
    private val idleCheck = object : Runnable {
        override fun run() {
            main.postDelayed(this, 5000)
            val st = saver.settings ?: return
            if (st.minutes <= 0 || saverSpent || saver.showing || launching || shelf.tearing || shelf.menu != null) return
            if (!hasWindowFocus() || !screenOn()) return // IMadeDis stays "resumed" with the screen off
            if (SystemClock.uptimeMillis() - lastInput >= st.minutes * 60_000L) startScreensaver(quiet = true)
        }
    }

    private fun screenOn() = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive

    /** Screen off: no screensaver in the dark. Screen on: back to the shelf, or carry on (a setting). */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> if (saver.settings?.resumeAfterWake == true) saver.sleep() else saver.stop()
                Intent.ACTION_SCREEN_ON -> { lastInput = SystemClock.uptimeMillis(); saverSpent = false; wakeWarming(); if (inFront) saver.wake() }
            }
        }
    }

    private fun startScreensaver(quiet: Boolean) {
        io.execute {
            val st = try { Screensaver.Settings.read(state.data, state.esde) } catch (_: Exception) { null } ?: return@execute
            val lib = state.library
            val games = try {
                lib.systems().filter { it.gameCount > 0 }.flatMap { s -> lib.games(s.def.name).orEmpty() }
                    .filter { it.media["videos"]?.isFile == true && !it.hidden && (!st.favoritesOnly || it.favorite) }
            } catch (_: Exception) { emptyList() }
            main.post {
                saver.settings = st
                // the screen may have gone off (and IMadeDis paused) while the list was gathered
                if (quiet && (!inFront || !screenOn())) return@post
                if (!saver.start(games)) {
                    if (!quiet) shelf.toast(if (st.favoritesOnly) tr("ui.none_of_your_favorites_has_a") else tr("ui.no_game_videos_yet_the_scraper"), 3000)
                    lastInput = SystemClock.uptimeMillis()
                }
            }
        }
    }

    override fun onScreensaverPlay(g: Game) {
        lastInput = SystemClock.uptimeMillis()
        launch(g)
    }

    /**
     * Ended by input: idle counts from now. Ended by its time limit: no new screensaver until
     * there is input again, so Android's screen timeout can turn the screen off.
     */
    override fun onScreensaverEnded(timedOut: Boolean) {
        if (timedOut) saverSpent = true else lastInput = SystemClock.uptimeMillis()
        shelf.requestFocus()
    }

    /** The screensaver ran its full time since the last input: don't start another one yet. */
    @Volatile private var saverSpent = false

    // ---- held d-pad repeats: Android sends no key repeats for a controller's d-pad (a hat axis), so a
    // held direction is repeated here (after 400 ms, every 75 ms) for the shelf, menus, info and manual.
    // If the device does send its own repeats for the key, those win and ours stop.
    private var repeatKey = -1
    private var repeatCount = 0
    private var repeatDown: KeyEvent? = null
    private val repeater = object : Runnable {
        override fun run() {
            val down = repeatDown ?: return
            repeatCount++
            dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, SystemClock.uptimeMillis(), repeatCount))
            main.postDelayed(this, REPEAT_EVERY_MS)
        }
    }
    private fun stopRepeat() { main.removeCallbacks(repeater); repeatKey = -1; repeatDown = null }

    private fun trackRepeat(event: KeyEvent) {
        val dpad = event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        if (!dpad) return
        when {
            event.action == KeyEvent.ACTION_UP -> if (event.keyCode == repeatKey) stopRepeat()
            event.repeatCount == 0 -> {
                stopRepeat()
                repeatKey = event.keyCode; repeatCount = 0; repeatDown = event
                main.postDelayed(repeater, REPEAT_DELAY_MS)
            }
            // a real repeat from the system (not one of ours): let the system's repeats do the work
            event.keyCode == repeatKey && event.repeatCount != repeatCount -> stopRepeat()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastInput = SystemClock.uptimeMillis(); saverSpent = false
        trackRepeat(event)
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == swallowUp) { swallowUp = -1; return true }
        if (manual.showing) return manual.key(event)
        if (info.showing) return info.key(event)
        if (saver.showing) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                swallowUp = event.keyCode
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> saver.play()
                    else -> saver.stop()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastInput = SystemClock.uptimeMillis(); saverSpent = false
        if (saver.showing) { if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) saver.stop(); return true }
        return super.dispatchTouchEvent(ev)
    }

    /** Start Menu > Screensaver: same choices as ES-DE's video screensaver. */
    private var saverBack: (() -> Unit)? = null
    override fun onStop() {
        if (isWebMenu(shelf.menu)) io.execute { dev.imadedis.companion.IMadeDisWeb.release(this, "panel") }
        super.onStop()
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        sounds.release()
        io.shutdownNow()
        super.onDestroy()
    }

    companion object {
        val LAYOUTS = listOf("shelf", "grid", "list")
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_EVERY_MS = 75L
        /** Background cart preparation waits this long after the last button press or touch. */
        private const val WARM_AFTER_INPUT_MS = 2000L
        private const val TAG = "IMadeDis"
        private const val FAVORITES = "@favorites"
        private const val ANDROID_APPS = dev.imadedis.library.Library.ANDROID_APPS
        private val SELECT_MODES = listOf("back", "companion", "none")
        /** "board": the board and play time; "info": the board (if any) with the game info beside it. */
        private val TURN_OVER_MODES = listOf("board", "info")
        private val BOARD_KINDS = setOf("gba", "gb", "gbc", "nds", "nes", "snes", "disc", "n64", "n3ds", "vita", "switch")
        private val SELECT_LABELS get() = listOf(tr("ui.turn_the_cart_over"), tr("ui.imadedis_web"), tr("ui.nothing"))
        /** Rows that keep IMadeDis Web running while their page shows. */
        private val WEB_ROWS = setOf("web", "webOpen", "webAddress", "webName", "webUser", "webPassword", "qr", "webAlways", "renew")
    }
}
