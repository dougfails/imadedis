package dev.imadedis.launcher.ui

import dev.imadedis.io.toJava
import dev.imadedis.i18n.tr

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.imadedis.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.VideoView
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.library.Esde
import dev.imadedis.library.Game
import dev.imadedis.json.JSONObject

/**
 * ES-DE's video screensaver: after a while without input, scraped game videos play one after
 * another (a new one when a video ends or after the swap time) with the game's name. A plays
 * the game shown; any other button or a tap ends it. It keeps the screen awake only for
 * [Settings.maxMinutes]; after that it stops and Android's own sleep takes over.
 *
 * The screen is kept awake with a wake lock of its own, not the window's "keep screen on" flag
 * (nor VideoView's): Android treats letting go of those as user activity (the window manager's
 * lock has ON_AFTER_RELEASE), so its screen timeout started again from the end of the screensaver
 * and the screen stayed on a whole timeout longer. Letting go of this one leaves Android's timer
 * where the last real input put it, so the screen goes off as soon as that has run out.
 */
class Screensaver(ctx: Context, font: Typeface) : FrameLayout(ctx) {

    /** IMadeDis's settings (settings.json), defaulting to ES-DE's own screensaver settings. */
    data class Settings(val minutes: Int, val stretch: Boolean, val sound: Boolean, val favoritesOnly: Boolean,
                        val swapSeconds: Int, val maxMinutes: Int,
                        /** When the screen comes back on: true = carry on with the screensaver, false = back to the shelf. */
                        val resumeAfterWake: Boolean = false) {
        companion object {
            val MINUTES = listOf(0, 1, 2, 3, 5, 10, 15, 20, 30)
            val MAX = listOf(10, 30, 60, 120)

            fun read(data: IMadeDisData, esde: Esde): Settings {
                val s: JSONObject = data.settings()
                fun esBool(n: String) = esde.setting(n)?.let { it == "true" }
                val esMinutes = esde.setting("ScreensaverTimer")?.toIntOrNull()?.let { it / 60_000 }
                val esVideo = esde.setting("ScreensaverType")?.let { it == "video" }
                val minutes = if (s.has("screensaverMinutes")) s.optInt("screensaverMinutes")
                    else if (esVideo == false) 0 else esMinutes ?: 5
                return Settings(
                    minutes = minutes.coerceAtLeast(0),
                    stretch = if (s.has("screensaverStretch")) s.optBoolean("screensaverStretch") else esBool("ScreensaverStretchVideos") ?: false,
                    sound = if (s.has("screensaverSound")) s.optBoolean("screensaverSound") else esBool("ScreensaverVideoAudio") ?: false,
                    favoritesOnly = if (s.has("screensaverFavorites")) s.optBoolean("screensaverFavorites") else esBool("ScreensaverVideoOnlyFavorites") ?: false,
                    swapSeconds = (esde.setting("ScreensaverSwapVideoTimeout")?.toIntOrNull()?.div(1000) ?: 80).coerceIn(10, 600),
                    maxMinutes = s.optInt("screensaverMax", 30).coerceAtLeast(1),
                    resumeAfterWake = s.optBoolean("screensaverResume", false),
                )
            }
        }
    }

    interface Listener {
        /** A pressed on the video of this game. */
        fun onScreensaverPlay(g: Game)
        /** `timedOut`: it stopped by itself after [Settings.maxMinutes], not because of input. */
        fun onScreensaverEnded(timedOut: Boolean)
    }

    var listener: Listener? = null
    var settings: Settings? = null
    var titleOf: (Game) -> String = { it.name }

    private val main = Handler(Looper.getMainLooper())
    private val video = object : VideoView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Stretched: fill the screen whatever the video's shape (the picture follows the surface).
            if (settings?.stretch == true) setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
            else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val name = TextView(ctx).apply {
        setTextColor(Color.WHITE); typeface = font; textSize = 26f
        setShadowLayer(8f, 0f, 2f, Color.BLACK)
    }
    private val system = TextView(ctx).apply {
        setTextColor(Color.rgb(220, 220, 220)); typeface = font; textSize = 17f
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }
    private val hint = TextView(ctx).apply {
        setTextColor(Color.argb(170, 255, 255, 255)); textSize = 14f; setShadowLayer(4f, 0f, 1f, Color.BLACK)
        text = tr("saver.hint")
    }

    private var playlist: List<Game> = emptyList()
    private var current: Game? = null
    private var startedAt = 0L
    private var errors = 0
    val showing get() = visibility == View.VISIBLE

    init {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
        addView(video, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val pad = (resources.displayMetrics.density * 28).toInt()
        val info = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(name); addView(system)
        }
        // a soft dark fade along the bottom so the name reads over bright videos
        val fade = View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(170, 0, 0, 0), Color.argb(0, 0, 0, 0)))
        }
        addView(fade, LayoutParams(LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.28f).toInt(), Gravity.BOTTOM))
        addView(info, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(pad, pad, pad, pad) })
        video.setOnCompletionListener { next() }
        video.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "video ${current?.name}: $what/$extra")
            errors++
            if (errors > 5) stop() else next()
            true
        }
        video.setOnPreparedListener { mp: MediaPlayer ->
            mp.setScreenOnWhilePlaying(false) // the wake lock below does that (see the class note)
            errors = 0
            if (settings?.sound != true) mp.setVolume(0f, 0f)
            mp.isLooping = false
        }
    }

    /** Start with these games (each has a video). Returns false when there is nothing to show. */
    fun start(games: List<Game>): Boolean {
        if (games.isEmpty()) return false
        playlist = games
        visibility = View.VISIBLE
        bringToFront()
        startedAt = SystemClock.uptimeMillis()
        awake(true)
        hint.text = tr("saver.hint") // the language may have changed since
        hint.alpha = 1f
        hint.animate().alpha(0f).setStartDelay(6000).setDuration(800).start()
        requestLayout()
        next()
        return true
    }

    fun stop(timedOut: Boolean = false) {
        if (!showing) return
        main.removeCallbacks(swap)
        video.stopPlayback()
        asleep = false
        visibility = View.GONE
        awake(false)
        current = null
        listener?.onScreensaverEnded(timedOut)
    }

    @Suppress("DEPRECATION") // SCREEN_BRIGHT_WAKE_LOCK: the only lock that keeps the screen on without ON_AFTER_RELEASE
    private val lock = (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
        .newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "IMadeDis:screensaver").apply { setReferenceCounted(false) }

    private fun awake(on: Boolean) {
        try { if (on) lock.acquire(4 * 3_600_000L) else if (lock.isHeld) lock.release() } catch (e: Exception) { Log.w(TAG, "wake lock: $e") }
    }

    /** Screen off: the video stops (no playing in the dark); [wake] carries on. */
    private var asleep = false
    fun sleep() {
        if (!showing) return
        asleep = true
        main.removeCallbacks(swap)
        video.stopPlayback()
        awake(false)
    }
    fun wake() {
        if (!showing || !asleep) return
        asleep = false
        startedAt = SystemClock.uptimeMillis()
        awake(true)
        next()
    }

    /** A on the current video. */
    fun play() { val g = current ?: return; stop(); listener?.onScreensaverPlay(g) }

    private val swap = Runnable { next() }

    private fun next() {
        main.removeCallbacks(swap)
        val s = settings ?: return stop()
        // keep the screen awake only so long, then let Android sleep as usual
        if (SystemClock.uptimeMillis() - startedAt > s.maxMinutes * 60_000L) { stop(timedOut = true); return }
        val pick = if (playlist.size == 1) playlist[0] else playlist.filter { it != current }.random()
        current = pick
        val f = pick.media["videos"] ?: return next()
        name.text = titleOf(pick)
        system.text = pick.system.let { sys -> systemName(sys) }
        video.setVideoURI(Uri.fromFile(f.toJava()))
        video.start()
        main.postDelayed(swap, s.swapSeconds * 1000L)
    }

    var systemName: (String) -> String = { it }

    companion object { private const val TAG = "IMadeDisSaver" }
}
