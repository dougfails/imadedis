package dev.imadedis.launcher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.imadedis.BuildConfig
import dev.imadedis.Log
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import dev.imadedis.scrape.RealHttp

/**
 * Android's half of the updater ([Updates] has the shared half): this build's file in a release is
 * "IMadeDis-<version>-Android.apk"; it is downloaded into the app's cache and handed to Android's
 * package installer, which asks the user to confirm and refuses an APK not signed with the same key
 * as the installed IMadeDis (checked here first, for a clear message). Installing needs "Install
 * unknown apps" for IMadeDis, granted once on Android's own screen.
 */
object AppUpdates {
    private const val TAG = "IMadeDisUpdate"
    const val ACTION_STATUS = "dev.imadedis.UPDATE_STATUS"

    fun assetFor(r: Updates.Release): Updates.Asset? = r.assets.firstOrNull { it.name.endsWith("-Android.apk") }

    private fun http() = RealHttp("IMadeDis/${BuildConfig.VERSION_NAME} (Android)")

    fun check(data: IMadeDisData): Updates.Checked = Updates.check(http(), data, BuildConfig.VERSION_NAME, ::assetFor)

    fun download(ctx: Context, found: Updates.Found): Updates.Download {
        val dir = java.io.File(ctx.cacheDir, "updates")
        dir.listFiles()?.forEach { it.delete() } // one download at a time; old ones are of no use
        // Android checks the APK's own signature; the signed checksum list is checked too once releases carry one
        return Updates.download(http(), found, dir.toShared(), BuildConfig.UPDATE_KEY, requireSignature = false)
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun allowIntent(ctx: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))

    /** Whether the APK is signed with the same certificate(s) as the running IMadeDis. */
    fun sameSigner(ctx: Context, apk: java.io.File): Boolean = try {
        val pm = ctx.packageManager
        val mine = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.map { it.toByteArray().contentHashCode() }?.toSet()
        val theirs = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
        val theirSet = theirs?.signingInfo?.apkContentsSigners?.map { it.toByteArray().contentHashCode() }?.toSet()
        theirs?.packageName == ctx.packageName && mine != null && mine == theirSet
    } catch (e: Exception) { Log.w(TAG, "signer check", e); false }

    /** Hands the APK to Android's installer; [StatusReceiver] gets the outcome (and shows the confirmation screen). */
    fun install(ctx: Context, apk: java.io.File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { input -> s.openWrite("imadedis.apk", 0, apk.length()).use { out -> input.copyTo(out, 1 shl 16); s.fsync(out) } }
            val intent = Intent(ctx, StatusReceiver::class.java).setAction(ACTION_STATUS)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
        Log.i(TAG, "install session $id committed (${apk.length()} bytes)")
    }

    /** The last failure the installer reported (shown by the launcher on its next resume). */
    @Volatile var lastFailure: String? = null

    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            Log.i(TAG, "installer status $status $msg")
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { ctx.startActivity(it) }
                }
                PackageInstaller.STATUS_SUCCESS -> lastFailure = null
                PackageInstaller.STATUS_FAILURE_ABORTED -> lastFailure = null // the user said no
                else -> lastFailure = msg ?: "error $status"
            }
        }
    }
}
