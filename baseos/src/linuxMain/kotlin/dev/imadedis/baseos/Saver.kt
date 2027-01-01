package dev.imadedis.baseos

import dev.imadedis.i18n.tr
import dev.imadedis.library.Game
import kotlin.random.Random

/**
 * The video screensaver (desktop; BaseOS has no video decoder), as Android's: after some minutes
 * without input it plays random games' videos full screen with the game's name and system bottom
 * left, the hint for six seconds; A plays that game, anything else goes back. A new video after
 * ES-DE's swap time or at the end; five failures in a row end it. It keeps the screen awake only
 * while it plays and for at most "Keep the screen on for", then stops until the next input, so the
 * system's own dimming and sleep work as usual. Settings are Android's (settings.json
 * screensaverMinutes / Stretch / Sound / Favorites / Max), following ES-DE's until set.
 */
internal class Saver(private val app: App) {
    val player = VideoPlayer()
    val available get() = player.available

    class Settings(val minutes: Int, val stretch: Boolean, val sound: Boolean, val favoritesOnly: Boolean, val swapSeconds: Int, val maxMinutes: Int)

    fun settings(): Settings {
        val s = app.data.settings()
        fun esBool(n: String) = app.esde.setting(n)?.let { it == "true" }
        val esMinutes = app.esde.setting("ScreensaverTimer")?.toIntOrNull()?.let { it / 60_000 }
        val esVideo = app.esde.setting("ScreensaverType")?.let { it == "video" }
        val minutes = if (s.has("screensaverMinutes")) s.optInt("screensaverMinutes") else if (esVideo == false) 0 else esMinutes ?: 5
        return Settings(
            minutes = minutes.coerceAtLeast(0),
            stretch = if (s.has("screensaverStretch")) s.optBoolean("screensaverStretch") else esBool("ScreensaverStretchVideos") ?: false,
            sound = if (s.has("screensaverSound")) s.optBoolean("screensaverSound") else esBool("ScreensaverVideoAudio") ?: false,
            favoritesOnly = if (s.has("screensaverFavorites")) s.optBoolean("screensaverFavorites") else esBool("ScreensaverVideoOnlyFavorites") ?: false,
            swapSeconds = (app.esde.setting("ScreensaverSwapVideoTimeout")?.toIntOrNull()?.div(1000) ?: 80).coerceIn(10, 600),
            maxMinutes = s.optInt("screensaverMax", 30).coerceAtLeast(1),
        )
    }

    var active = false; private set
    /** Last button, key, click or mouse move. */
    var lastInput = nowMs()
    /** It stopped by its time limit: no new one until the next input. */
    private var spent = false
    private var st: Settings? = null
    private var game: Game? = null
    private var tex: Gfx.Texture? = null
    private var aspect = 1f
    private var startedAt = 0.0
    private var videoAt = 0.0
    private var shownFrame = false
    private var failures = 0
    private var settingsAt = -1e9
    /** The screen's refresh interval, measured from the draws while it plays (60 Hz until known). */
    private var refreshMs = 1000.0 / 60
    private var lastDrawAt = -1.0
    /** For the log: how many refreshes each picture stayed up (index = refreshes, 5 = five or more). */
    private val held = IntArray(6)
    private var heldNow = 0
    private fun logCadence() {
        if (held.sum() > 0) Log.i("screensaver: pictures held for 1/2/3/4/5+ refreshes: ${held.drop(1).joinToString("/")} (refresh ${(refreshMs * 10).toInt() / 10.0} ms)")
        // whether the screen's sync (vsync) really holds each frame to a refresh: with it, swaps wait ~a refresh
        // and no pacing nap is needed; without it, swaps return at once and the frames drift against the screen
        if (draws > 0) Log.i("screensaver: $draws draws, swap waited ${(swapTotal / draws * 10).toInt() / 10.0} ms on average, paced by sleeping $paced times, ${missed} gaps over 1.5 refreshes")
        held.fill(0); heldNow = 0; draws = 0; swapTotal = 0.0; paced = 0; missed = 0
    }
    /** Called after each draw while it plays: keeps the refresh measured, and paces a screen without vsync. */
    private var draws = 0
    private var swapTotal = 0.0
    private var paced = 0
    private var missed = 0
    fun drawn(swapMs: Double) {
        heldNow++
        draws++; swapTotal += swapMs
        val now = nowMs()
        if (lastDrawAt > 0) {
            val dt = now - lastDrawAt
            if (dt > refreshMs * 1.5) missed++
            if (dt in 5.0..50.0) refreshMs += (dt - refreshMs) * 0.05
            // no vsync (offscreen tests, some drivers): don't spin
            if (dt < 6.0) { paced++; platform.posix.usleep(((refreshMs - dt).coerceIn(1.0, 16.0) * 1000).toUInt()) }
        }
        lastDrawAt = nowMs()
    }
    private var cached: Settings? = null

    fun input() { lastInput = nowMs(); spent = false }

    /** Called every loop: starts it when idle long enough, moves it on; true when the screen needs drawing again. */
    fun tick(canStart: Boolean): Boolean {
        if (!available) return false
        if (!active) {
            if (spent || !canStart) return false
            // settings read at most every 5 s (settings.json and ES-DE's file)
            if (nowMs() - settingsAt > 5000) { cached = settings(); settingsAt = nowMs() }
            val s = cached ?: return false
            if (s.minutes <= 0 || nowMs() - lastInput < s.minutes * 60_000.0) return false
            start(s)
            return active
        }
        val s = st ?: return false
        if (nowMs() - startedAt > s.maxMinutes * 60_000.0) { Log.i("screensaver: time limit"); stop(); spent = true; return false }
        // drawn on every refresh while it plays (the swap waits for the screen), each time with the picture due
        // when that refresh shows - half a refresh ahead - so a 30 fps video gets an even two refreshes a picture
        player.frame(refreshMs / 2)?.let { f ->
            if (shownFrame && heldNow > 0) held[minOf(heldNow, 5)]++
            heldNow = 0
            shownFrame = true; aspect = f.aspect
            val t = tex
            if (t != null && t.w == f.w && t.h == f.h) app.gfx.update(t, f.rgba)
            else { t?.let { app.gfx.delete(it) }; tex = app.gfx.texture(f.w, f.h, f.rgba) }
            player.recycle(f)
        }
        val tooLong = nowMs() - videoAt > s.swapSeconds * 1000.0
        if (player.ended || tooLong) {
            if (player.ended && !shownFrame) failures++ else failures = 0
            if (failures >= 5) { Log.i("screensaver: 5 videos failed in a row"); stop(); spent = true; return false }
            next()
        }
        return true
    }

    /** Games with a video, favourites only if so set. */
    private fun pool(s: Settings): List<Game> = try {
        app.library.systems().flatMap { sys -> app.library.games(sys.def.name).orEmpty() }
            .filter { !it.hidden && (!s.favoritesOnly || it.favorite) && it.media["videos"]?.isFile == true }
    } catch (_: Exception) { emptyList() }

    fun start(s: Settings = settings()) {
        if (!available) return
        if (pool(s).isEmpty()) { app.toast(tr(if (s.favoritesOnly) "ui.none_of_your_favorites_has_a" else "ui.no_game_videos_yet_the_scraper")); return }
        st = s; active = true; startedAt = nowMs(); failures = 0; lastDrawAt = -1.0
        app.screen.keepAwake(true)
        Log.i("screensaver: start")
        next()
    }

    private fun next() {
        val s = st ?: return
        logCadence()
        player.close()
        val games = pool(s)
        if (games.isEmpty()) { stop(); return }
        val g = games[Random.nextInt(games.size)]
        game = g; videoAt = nowMs(); shownFrame = false
        if (!player.open(g.media["videos"]!!.path, app.screen.pixelW, app.screen.pixelH, if (s.sound) app.sounds else null)) failures++
    }

    fun stop() {
        if (!active) return
        active = false
        logCadence()
        player.close()
        tex?.let { app.gfx.delete(it) }; tex = null
        app.screen.keepAwake(false)
        lastInput = nowMs()
        Log.i("screensaver: stop")
    }

    /** A button while it shows: A plays the game on screen, anything else goes back. */
    fun key(b: Input.Button) {
        val g = game
        stop()
        if (b == Input.Button.A && g != null) app.playFromSaver(g)
    }

    fun draw() {
        val w = app.gfx.width.toFloat(); val h = app.gfx.height.toFloat()
        app.gfx.rect(0f, 0f, w, h, 0xff000000.toInt())
        val s = st ?: return
        tex?.let { t ->
            if (s.stretch) app.gfx.draw(t, 0f, 0f, w, h)
            else {
                val k = minOf(w / aspect, h); val dw = k * aspect; val dh = k
                app.gfx.draw(t, (w - dw) / 2, (h - dh) / 2, dw, dh)
            }
        }
        val g = game ?: return
        // the name and system bottom left over a dark fade
        // bands meeting edge to edge (an overlap doubled the dark and showed as lines)
        val top = h * 0.72f; val bands = 14
        for (i in 0 until bands) {
            val y0 = kotlin.math.floor(top + (h - top) * i / bands); val y1 = kotlin.math.floor(top + (h - top) * (i + 1) / bands)
            app.gfx.rect(0f, y0, w, y1 - y0, ((i * 170 / (bands - 1)) shl 24))
        }
        val sys = app.systems.firstOrNull { it.first == g.system }?.second ?: g.system
        app.text.get(g.name, 24f, maxW = (w * 0.8f).toInt())?.let { t -> app.gfx.draw(t, 24f, h - 70f, t.w.toFloat(), t.h.toFloat()) }
        app.text.get(sys, 15f, color = 0xffd9d4ca.toInt(), maxW = (w * 0.8f).toInt())?.let { t -> app.gfx.draw(t, 24f, h - 38f, t.w.toFloat(), t.h.toFloat()) }
        val hintFor = nowMs() - startedAt
        if (hintFor < 6000) {
            val a = if (hintFor > 5000) ((6000 - hintFor) / 1000).toFloat() else 1f
            app.text.get(tr("saver.hint"), 14f, color = 0xfff6f4ef.toInt())?.let { t -> app.gfx.draw(t, w - t.w - 24f, h - 34f, t.w.toFloat(), t.h.toFloat(), a) }
        }
    }
}
