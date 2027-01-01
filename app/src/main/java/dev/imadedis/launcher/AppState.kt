package dev.imadedis.launcher

import dev.imadedis.io.toShared
import android.content.Context
import android.os.Environment
import dev.imadedis.library.Esde
import dev.imadedis.library.Library

/** One library/data/wallpaper set per process, shared by the launcher and the companion server. */
object AppState {
    @Volatile private var inst: Inst? = null

    class Inst(ctx: Context) {
        val storage = Environment.getExternalStorageDirectory().toShared()
        val esde = Esde(storage)
        val data = IMadeDisData(storage).also {
            // before anything reads or writes it: bring the pre-rename "IndSlot" folder over
            if (Environment.isExternalStorageManager()) try { it.moveOldFolder() } catch (_: Exception) {}
        }
        /** ES-DE's files are read-only unless the user turns these on (Start Menu > ES-DE). */
        fun writeEsdeGamelists() = data.settings().optBoolean("writeEsdeGamelists", false)
        fun shareArtWithEsde() = data.settings().optBoolean("shareArtWithEsde", false)
        val library = Library(esde, Launcher.tables(ctx), data.root, ::writeEsdeGamelists,
            installedApps = { Apps.list(ctx).map { dev.imadedis.library.InstalledApp(it.label, it.pkg, it.activity) } },
            mergeRegions = { data.settings().optBoolean("mergeRegions", true) }).also {
            esde.chosen = { data.settings().optString("romsDir", "").ifEmpty { null } }
        }
        val wallpapers = Wallpapers(ctx.assets, data)
        val launcher = Launcher(ctx, library)
        val shelf = ShelfStore(data)
        val bezels = Bezels(data, hasLeather = { try { ctx.assets.open(dev.imadedis.art.ArtSet.path("theme/slot_back_dark.png")).close(); true } catch (_: Exception) { false } })
        val consoles = ConsolePictures(ctx.assets, data, esde)

        /** Reset a game to unplayed: ES-DE's play history is ignored from now (or removed, when writing to ES-DE) and IMadeDis's play record cleared. */
        fun resetUnplayed(g: dev.imadedis.library.Game) {
            library.resetPlayed(g, dev.imadedis.io.File(data.root, "backups/gamelists"))
            shelf.update { it.resetUnplayed(g.system, g.id, ShelfStore.nowSecs()); true }
        }
        val cartColours = CartColourStore(data, { dev.imadedis.art.Shells.shellFor(it).first }) { esde.romsDir }
        val art = dev.imadedis.art.ArtLibrary(ctx, esde, data).also { a ->
            a.plasticFor = { sys, stem -> cartColours.plastic(sys, stem, stem) }
        }
        /** One scraper for the app: IMadeDis Web starts it and shows its progress. */
        init {
            // the scraper's ROM checksum with Java's native MD5 (the shared one is plain Kotlin)
            dev.imadedis.scrape.ScrapeFiles.fastMd5 = { f ->
                try {
                    val md = java.security.MessageDigest.getInstance("MD5")
                    java.io.FileInputStream(f.path).use { input -> val buf = ByteArray(1 shl 16); while (true) { val n = input.read(buf); if (n <= 0) break; md.update(buf, 0, n) } }
                    md.digest().joinToString("") { "%02x".format(it) }
                } catch (_: Exception) { null }
            }
        }
        val scraper = dev.imadedis.scrape.Scraper(library, dev.imadedis.scrape.RealHttp("IMadeDis/" + dev.imadedis.BuildConfig.VERSION_NAME),
            { dev.imadedis.scrape.SsCreds(dev.imadedis.scrape.Obscured.reveal("devid", dev.imadedis.BuildConfig.SS_DEVID_X), dev.imadedis.scrape.Obscured.reveal("devpassword", dev.imadedis.BuildConfig.SS_DEVPASSWORD_X),
                dev.imadedis.scrape.ssSoftName(dev.imadedis.BuildConfig.SS_SOFTNAME, dev.imadedis.BuildConfig.VERSION_NAME), dev.imadedis.companion.Prefs.ssUser(ctx), dev.imadedis.companion.Prefs.ssPassword(ctx)) },
            dev.imadedis.io.File(data.root, "backups/gamelists"),
            afterSystem = { sys, opts -> if (opts.buildCarts) art.rebuild(sys, false) },
            shareMedia = ::shareArtWithEsde,
            ownConsolePicture = { t -> try { consoles.custom(t) != null || consoles.themeFile(t) != null } catch (_: Exception) { false } })
        val playLog = PlayLog(ctx, data, shelf)
        /** Sync with other devices through a shared folder (Start Menu > Sync). */
        val sync = Sync(AndroidSyncHost(ctx, this))
        /** Built-in sync with paired devices (LinkSync over LinkNet); runs while the launcher is in front and it is on. */
        val link = LinkSync(sync, ctx.filesDir.toShared(), LinkNet.client)
        val linkServer = LinkNet.Server(LinkSync.PORT) { op, from, body, remote -> link.handle(op, from, body, remote) }
        val discovery = LinkNet.Discovery(ctx, { sync.deviceId }, { sync.deviceName }, LinkSync.PORT)
        /** Set by the launcher: things another device sent were applied (reload what shows). */
        @Volatile var onLinkArrived: (() -> Unit)? = null
        init {
            link.onApplied = { onLinkArrived?.invoke() }
            link.afterPeerSync = { kotlin.concurrent.thread(name = "link-merge") { val r = sync.syncFolder(link.folder, "link_state.json"); if (r.received > 0) onLinkArrived?.invoke() } }
        }
    }

    fun get(ctx: Context): Inst = inst ?: synchronized(this) {
        inst ?: Inst(ctx.applicationContext).also { inst = it }
    }
}
