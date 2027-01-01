package dev.imadedis.companion

import dev.imadedis.i18n.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import dev.imadedis.Log
import dev.imadedis.R

/**
 * Only for "Keep IMadeDis Web running": a foreground service that keeps the server up while IMadeDis
 * is in the background. The notification lists the addresses (Tailscale first); its Stop turns
 * the setting off. Normally IMadeDis Web runs on demand instead (see [IMadeDisWeb]).
 */
class CompanionService : Service() {

    private var server: HttpServer? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            dev.imadedis.launcher.AppState.get(this).data.updateSettings { it.put("webAlways", false) }
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (server == null) {
            val s = HttpServer(Prefs.PORT, Prefs.USER, { Prefs.password(this) }, Routes(applicationContext)::handle,
                { Prefs.loginKey(this) })
            try {
                s.start()
                server = s
                running = true
            } catch (e: Exception) {
                Log.e(TAG, "could not start server on port ${Prefs.PORT}", e)
                lastError = e.message
                stopSelf()
                return START_NOT_STICKY
            }
            watchNetworks()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        netCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        netCallback = null
        server?.stop()
        server = null
        running = false
        super.onDestroy()
    }

    private fun watchNetworks() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) = refresh()
        }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    private fun refresh() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, tr("notify.channel"), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val addrs = Net.addresses()
        val lines = if (addrs.isEmpty()) listOf(tr("notify.no_address"))
        else addrs.map { "${it.kind}: http://${it.ip}:${Prefs.PORT}" }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, dev.imadedis.launcher.ui.LauncherActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CompanionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_slot)
            .setContentTitle(tr("notify.running"))
            .setContentText(lines.first())
            .setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n") + "\n" + tr("notify.user", "user" to Prefs.USER)))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, tr("notify.stop"), stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val TAG = "IMadeDisService"
        private const val CHANNEL = "slot_web"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "dev.imadedis.STOP"

        @Volatile var running = false
            private set
        @Volatile var lastError: String? = null

        /** Used by [IMadeDisWeb] when "Keep IMadeDis Web running" is on. Safe to call often. */
        fun start(ctx: Context) {
            if (running) return
            lastError = null
            ctx.startForegroundService(Intent(ctx, CompanionService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CompanionService::class.java))
        }
    }
}
