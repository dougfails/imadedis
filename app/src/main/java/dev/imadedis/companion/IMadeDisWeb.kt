package dev.imadedis.companion

import android.content.Context
import dev.imadedis.Log
import dev.imadedis.launcher.AppState

/**
 * IMadeDis Web's server, built into IMadeDis.
 * Default: on demand. It runs while something holds it (the IMadeDis Web panel, the in-app browser)
 * and stops when nothing does: no background service, no notification.
 * "Keep IMadeDis Web running" (settings.json `webAlways`): the foreground service runs it instead,
 * so it keeps serving while IMadeDis is in the background (e.g. a game is running).
 */
object IMadeDisWeb {
    private const val TAG = "IMadeDisWeb"
    private var server: HttpServer? = null
    private val holders = HashSet<String>()
    @Volatile var lastError: String? = null
        private set

    fun alwaysOn(ctx: Context) = AppState.get(ctx).data.settings().optBoolean("webAlways", false)

    val running: Boolean get() = server != null || CompanionService.running

    @Synchronized fun acquire(ctx: Context, who: String) { holders += who; apply(ctx) }
    @Synchronized fun release(ctx: Context, who: String) { holders -= who; apply(ctx) }

    @Synchronized fun setAlwaysOn(ctx: Context, on: Boolean) {
        AppState.get(ctx).data.updateSettings { it.put("webAlways", on) }
        apply(ctx)
    }

    /** Bring the server in line with the setting and the holders. Safe to call often. */
    @Synchronized fun apply(ctx: Context) {
        val app = ctx.applicationContext
        if (alwaysOn(app)) {
            stopLocal()
            CompanionService.start(app)
        } else {
            if (CompanionService.running) CompanionService.stop(app)
            if (holders.isEmpty()) stopLocal() else startLocal(app)
        }
    }

    private fun startLocal(ctx: Context) {
        if (server != null) return
        val s = HttpServer(Prefs.PORT, Prefs.USER, { Prefs.password(ctx) }, Routes(ctx)::handle, { Prefs.loginKey(ctx) })
        // the service may still be letting go of the port: try a few times
        for (attempt in 0 until 10) {
            try { s.start(); server = s; lastError = null; Log.i(TAG, "IMadeDis Web on (on demand)"); return }
            catch (e: Exception) { lastError = e.message; Thread.sleep(150) }
        }
        Log.e(TAG, "could not start IMadeDis Web: $lastError")
    }

    private fun stopLocal() {
        server?.let { it.stop(); Log.i(TAG, "IMadeDis Web off") }
        server = null
    }
}
